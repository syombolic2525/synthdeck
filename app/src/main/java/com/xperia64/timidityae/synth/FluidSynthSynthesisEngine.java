/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.synth;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Process;
import android.util.Log;

import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.SettingsStorage;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * FluidSynth 2.6.3 backend with audiophile soft-knee limiting, DSP wiring,
 * dynamic release-tail detection, proportional MIDI tempo scaling, GUS %font
 * parity, live visualiser telemetry, and idle USB/BT live MIDI audio pump.
 */
public final class FluidSynthSynthesisEngine implements SynthesisEngine {

	private static final String TAG = "FluidSynthEngine";

	/** Frames per render block (~21-23 ms at 44.1/48 kHz). */
	private static final int BLOCK_FRAMES = 1024;
	/** Small low-latency block for live USB/BT MIDI keyboard play (~5.3 ms at 48 kHz). */
	private static final int LIVE_BLOCK_FRAMES = 256;
	/** Silence ceiling (-72 dBFS) for dynamic release-tail detection at EOF. */
	private static final float TAIL_SILENCE_PEAK_FLOAT = 8f / 32768f;
	private static final double MAX_TAIL_SECONDS = 4.0;
	private static final int MAX_CFG_DEPTH = 8;

	private final Object nativeCallLock = new Object();
	private final Object transposeLock = new Object();
	private int activeNativeCalls = 0;

	private volatile long handle;
	private volatile int sampleRate = 44100;
	private volatile boolean stopping;
	private volatile boolean lastRenderFailed;
	private final java.util.concurrent.atomic.AtomicLong seekGeneration = new java.util.concurrent.atomic.AtomicLong();
	private final Object liveTrackLock = new Object();
	private volatile AudioTrack liveAudioTrack;
	private final LiveMidiPumpCoordinator pumpCoord = new LiveMidiPumpCoordinator(
			() -> handle != 0,
			JNIHandler::isActive,
			new LiveMidiPumpCoordinator.PumpFactory() {
				@Override
				public Thread startPump(Runnable stopSignalCheck, Runnable onExit) {
					return launchLiveAudioThread(onExit);
				}
				@Override
				public void unblockPump() {
					synchronized (liveTrackLock) {
						AudioTrack tr = liveAudioTrack;
						if (tr != null) {
							try { tr.pause(); } catch (Exception ignored) {}
							try { tr.flush(); } catch (Exception ignored) {}
							try { tr.stop(); } catch (Exception ignored) {}
						}
					}
				}
			});
	private final Object lifecycleLock = pumpCoord.lock();

	private GusToneMap toneMap = GusToneMap.parse(null);

	private volatile int totalTicks;
	private volatile int bpm = 120;
	private volatile int division = 480;
	private volatile int baseBpm = 120;
	private volatile double tempoFactor = 1.0;
	private volatile double prevTempoFactor = 1.0;
	static final class TempoSegment {
		final long switchFrame;
		final double factor;
		final long songMs;
		TempoSegment(long switchFrame, double factor, long songMs) {
			this.switchFrame = switchFrame;
			this.factor = factor;
			this.songMs = songMs;
		}
	}

	static void compactTempoSegments(java.util.List<TempoSegment> segments, int maxSegments, int sr) {
		while (segments.size() > maxSegments && segments.size() >= 3) {
			int n = segments.size();
			TempoSegment segA = segments.get(n - 3);
			TempoSegment segNext = segments.get(n - 1);
			long spanFrames = segNext.switchFrame - segA.switchFrame;
			double blended = (spanFrames > 0L && sr > 0)
					? ((segNext.songMs - segA.songMs) / (spanFrames * 1000.0 / sr))
					: segA.factor;
			segments.set(n - 3, new TempoSegment(segA.switchFrame, blended, segA.songMs));
			segments.remove(n - 2);
		}
	}
	private final java.util.ArrayList<TempoSegment> tempoSegments = new java.util.ArrayList<>();
	private volatile long renderedFramesSinceFlush = 0L;
	private volatile int transpose;
	private volatile long anchorSongMs = 0L;
	private volatile long anchorPlayedFrames = 0L;
	private volatile int reverbReturnPercent = 100;

	public FluidSynthSynthesisEngine() {
	}

	private long acquireHandle() {
		synchronized (nativeCallLock) {
			long h = handle;
			if (h != 0) {
				activeNativeCalls++;
			}
			return h;
		}
	}

	private void releaseHandle() {
		synchronized (nativeCallLock) {
			if (activeNativeCalls > 0) activeNativeCalls--;
			if (activeNativeCalls == 0) nativeCallLock.notifyAll();
		}
	}

	@Override
	public String id() {
		return EngineManager.ID_FLUIDSYNTH;
	}

	@Override
	public String displayName() {
		return "FluidSynth";
	}

	@Override
	public boolean isAvailable() {
		return FluidSynthJNI.isLoaded();
	}

	@Override
	public boolean supportsLiveMidi() {
		return isAvailable();
	}

	@Override
	public boolean supportsSoundFonts() {
		return true;
	}

	/**
	 * Converts TiMidity++ amplification (default 70, range 0..800) into safe
	 * FluidSynth gain permille. FluidSynth's default gain is 0.2 (200 permille);
	 * mapping volume=70 -> ~280 permille leaves generous headroom for dense
	 * chords while the native float soft-knee limiter prevents hard-clipping.
	 */
	static int volumeToGainPermille(int volume) {
		int v = Math.max(5, Math.min(800, volume));
		int permille = (int) Math.round(360.0 * (v / 70.0));
		return Math.max(40, Math.min(1600, permille));
	}

	@Override
	public int init(String path, String file, int mono, int resamp, int buffer, int rate,
					boolean preserveSilence, boolean reloading, boolean freeInsts,
					int verbosity, int volume) {
		synchronized (lifecycleLock) {
			if (!isAvailable()) return -1;
			boolean wasLiveMidi = pumpCoord.isLiveMidiActive();
			release();
			sampleRate = rate > 0 ? rate : 44100;
			toneMap = loadToneMap(path, file);
			int gainPermille = (volume == 0) ? 0
					: volumeToGainPermille(volume > 0 ? volume : SettingsStorage.volume);
			long created;
			int fonts;
			created = FluidSynthJNI.nativeCreate(sampleRate, gainPermille, 0);
			if (created == 0) {
				Log.e(TAG, "nativeCreate failed (rate " + sampleRate + ")");
				return -1;
			}
			try {
				applyDspSettings(created);
				applyInterpMethod(created, resamp);
			synchronized (loadedSfontIds) {
				loadedSfontIds.clear();
				baseSfontIds.clear();
				overrideSfontIds.clear();
			}
			Map<String, Integer> sfontIds = new HashMap<>();
			fonts = loadSoundfonts(created, path, file, sfontIds);
			synchronized (loadedSfontIds) {
				loadedSfontIds.putAll(sfontIds);
				for (Integer id : sfontIds.values()) {
					if (id != null && id > 0) baseSfontIds.add(id);
				}
			}
			if (fonts <= 0) {
				FluidSynthJNI.nativePlayerClose(created);
				FluidSynthJNI.nativeDelete(created);
				return -1;
			}
			FluidSynthJNI.nativeSetGusMap(created, toneMap.melodicTable(sfontIds), toneMap.drumTable(sfontIds));
			// Publish handle only after SoundFont/DSP/GUS initialization completes so concurrent release() cannot UAF.
			synchronized (nativeCallLock) {
				handle = created;
			}
			} catch (Throwable t) {
				FluidSynthJNI.nativePlayerClose(created);
				FluidSynthJNI.nativeDelete(created);
				throw t;
			}
			Log.i(TAG, "init: rate " + sampleRate + ", gain " + gainPermille + "‰, " + fonts
					+ " soundfont(s), refAmp " + toneMap.maxAmp() + ", fluid " + FluidSynthJNI.nativeVersion());
			if (wasLiveMidi) {
				pumpCoord.setLiveMidiActive(true, null);
			}
			return 0;
		}
	}

	static int clampReverbMode(int mode) { return (mode < 0 || mode > 4) ? 3 : mode; }
	static int defaultReverbSendLevel(int reverbLevel) { return reverbLevel <= 0 ? 40 : Math.min(127, reverbLevel); }
	static int reverbLevelToPermille(int reverbLevel) {
		if (reverbLevel <= 0) return 310;
		int clamped = Math.min(127, reverbLevel);
		return (int) Math.round(Math.sqrt(clamped / 127.0) * 432.0);
	}

	static double effectiveReverbLevel(int reverbLevelPermille, int returnPercent) {
		double base = Math.max(0.0, Math.min(1.0, reverbLevelPermille / 1000.0));
		int pct = Math.max(0, Math.min(100, returnPercent));
		return Math.max(0.0, Math.min(1.0, base * (pct / 100.0)));
	}

	private void applyDspSettings(long h) {
		int poly = SettingsStorage.polyphony > 0 ? SettingsStorage.polyphony : 256;
		int revMode = clampReverbMode(SettingsStorage.reverb);
		// 0 means "engine default" in SettingsStorage / TiMidity++ presets, not muted reverb/chorus.
		int revLevel = Math.max(0, Math.min(127, SettingsStorage.reverbLevel));
		int choOn = SettingsStorage.chorus != 0 ? 1 : 0;
		int choPermille = SettingsStorage.chorusLevel > 0
				? (int) Math.round(SettingsStorage.chorusLevel / 127.0 * 1000.0)
				: 500;
		int actual = FluidSynthJNI.nativeConfigureDsp(h, poly, revMode, revLevel, choOn, choPermille);
		FluidSynthJNI.nativeSetReverbReturn(h, reverbReturnPercent);
		if (actual > 0) JNIHandler.updateMaxVoice(actual);
	}

	@Override
	public void setReverbReturn(int percent) {
		int clamped = Math.max(0, Math.min(100, percent));
		reverbReturnPercent = clamped;
		long h = acquireHandle();
		if (h == 0) return;
		try {
			FluidSynthJNI.nativeSetReverbReturn(h, clamped);
		} finally {
			releaseHandle();
		}
	}

	private final Map<String, Integer> loadedSfontIds = new HashMap<>();
	private final java.util.Set<Integer> baseSfontIds = new java.util.HashSet<>();
	private final Map<String, Integer> overrideSfontIds = new HashMap<>();
	private final Object overrideSfontLock = new Object();

	private int ensureOverrideSoundfontLoaded(long h, String sfPath) {
		if (sfPath == null || sfPath.isEmpty()) return -1;
		synchronized (overrideSfontLock) {
		String canon = sfPath;
		try { canon = new File(sfPath).getCanonicalPath(); } catch (Exception ignored) {}
		synchronized (loadedSfontIds) {
			Integer id = loadedSfontIds.get(sfPath);
			if (id == null) id = loadedSfontIds.get(canon);
			if (id != null && id > 0) return id;
		}
		int loaded = FluidSynthJNI.nativeLoadOverrideSoundfont(h, sfPath);
		if (loaded > 0) {
			synchronized (loadedSfontIds) {
				loadedSfontIds.put(sfPath, loaded);
				loadedSfontIds.put(canon, loaded);
				if (!baseSfontIds.contains(loaded)) {
					overrideSfontIds.put(sfPath, loaded);
					overrideSfontIds.put(canon, loaded);
				}
			}
		}
		return loaded;
		}
	}

	private void unloadOverrideSoundfonts(long h) {
		if (h == 0) return;
		java.util.Set<Integer> toUnload = new java.util.HashSet<>();
		synchronized (overrideSfontLock) {
			synchronized (loadedSfontIds) {
				for (Integer id : overrideSfontIds.values()) {
					if (id != null && id > 0 && !baseSfontIds.contains(id)) {
						toUnload.add(id);
					}
				}
				if (!toUnload.isEmpty()) {
					java.util.Iterator<Map.Entry<String, Integer>> it = loadedSfontIds.entrySet().iterator();
					while (it.hasNext()) {
						Integer id = it.next().getValue();
						if (toUnload.contains(id) && !baseSfontIds.contains(id)) {
							it.remove();
						}
					}
					overrideSfontIds.clear();
				}
			}
			for (Integer id : toUnload) {
				int rc = FluidSynthJNI.nativeUnloadSoundfont(h, id);
				if (rc != 0) {
					Log.w(TAG, "nativeUnloadSoundfont(" + id + ") failed: " + rc);
				}
			}
		}
	}

	private static GusToneMap loadToneMap(String dir, String cfgName) {
		File entry = new File(dir == null ? "" : dir, cfgName == null ? "timidity.cfg" : cfgName);
		return GusToneMap.parse(entry);
	}

	private int loadSoundfonts(long h, String dir, String cfgName, Map<String, Integer> sfontIds) {
		File entry = new File(dir == null ? "" : dir, cfgName == null ? "timidity.cfg" : cfgName);
		List<String> fonts = collectFontLoadOrder(entry);

		int accepted = 0;
		int total = fonts.size();
		for (int i = 0; i < total; i++) {
			String font = fonts.get(i);
			// Reset channel presets on the LAST loaded font so the highest-priority
			// font in the stack provides the default program mapping.
			int reset = (i == total - 1) ? 1 : 0;
			int id = FluidSynthJNI.nativeLoadSoundfont(h, font, reset);
			if (id >= 0) {
				accepted++;
				if (sfontIds != null) {
					sfontIds.put(font, id);
					try {
						sfontIds.put(new File(font).getCanonicalPath(), id);
					} catch (Exception ignored) {
					}
				}
			} else {
				Log.w(TAG, "FluidSynth rejected soundfont " + font);
			}
		}
		if (accepted == 0) {
			Log.w(TAG, "no usable soundfont in " + entry);
		}
		return accepted;
	}

	/**
	 * Resolves FluidSynth soundfont load order so explicit {@code soundfont}
	 * directives always load last (highest fallback priority for unmapped programs),
	 * while {@code %font}-only patch soundfonts load earlier and stay explicitly
	 * bound via {@link GusToneMap}.
	 */
	static List<String> collectFontLoadOrder(File entry) {
		List<String> explicitSoundfonts = new ArrayList<>();
		List<String> patchFonts = new ArrayList<>();
		Set<String> seenExplicit = new HashSet<>();
		Set<String> seenPatch = new HashSet<>();
		Set<String> seenCfgs = new HashSet<>();
		List<File> searchDirs = new ArrayList<>();
		collectFonts(entry, explicitSoundfonts, seenExplicit, patchFonts, seenPatch, seenCfgs, searchDirs, 0);
		List<String> out = new ArrayList<>(patchFonts.size() + explicitSoundfonts.size());
		for (String pf : patchFonts) {
			if (!seenExplicit.contains(pf)) out.add(pf);
		}
		out.addAll(explicitSoundfonts);
		return out;
	}

	private static void collectFonts(File cfg, List<String> explicitOut, Set<String> seenExplicit,
	                                 List<String> patchOut, Set<String> seenPatch,
	                                 Set<String> seenCfgs, List<File> searchDirs, int depth) {
		if (cfg == null || depth > MAX_CFG_DEPTH || !cfg.isFile()) return;
		if (!seenCfgs.add(GusToneMap.canonicalKey(cfg))) return;

		String text = GusToneMap.readCfgText(cfg);
		if (text == null) return;
		File base = cfg.getParentFile();
		File canonicalBase = GusToneMap.canonicalParent(cfg);
		for (String raw : text.split("\r?\n")) {
			if (GusToneMap.stripExtensionPrefix(raw) != null) continue;
			String line = GusToneMap.stripComment(raw);
			String[] tok = GusToneMap.tokenize(line);
			if (tok.length < 2) continue;
			if ("dir".equals(tok[0])) {
				for (int i = 1; i < tok.length; i++) {
					File d = GusToneMap.resolveCfgDir(searchDirs, base, canonicalBase, tok[i]);
					if (d != null && d.isDirectory()) searchDirs.add(0, d);
				}
				continue;
			}
			if ("source".equals(tok[0]) || "trysource".equals(tok[0])) {
				for (int i = 1; i < tok.length; i++) {
					File sub = GusToneMap.resolveCfgFile(searchDirs, base, canonicalBase, tok[i]);
					collectFonts(sub, explicitOut, seenExplicit, patchOut, seenPatch, seenCfgs, searchDirs, depth + 1);
				}
				continue;
			}
			if ("soundfont".equals(tok[0])) {
				addUniqueFont(GusToneMap.resolveCfgFile(searchDirs, base, canonicalBase, tok[1]), explicitOut, seenExplicit);
				continue;
			}
			if ("%font".equals(tok[0])) {
				addUniqueFont(GusToneMap.resolveCfgFile(searchDirs, base, canonicalBase, tok[1]), patchOut, seenPatch);
				continue;
			}
			if (GusToneMap.isNumber(tok[0]) && tok.length >= 3 && "%font".equals(tok[1])) {
				addUniqueFont(GusToneMap.resolveCfgFile(searchDirs, base, canonicalBase, tok[2]), patchOut, seenPatch);
				continue;
			}
			if ("bank".equals(tok[0]) || "drumset".equals(tok[0])) {
				int argIdx = 1;
				if (argIdx < tok.length && !GusToneMap.isNumber(tok[argIdx])) argIdx++;
				if (argIdx + 3 < tok.length && GusToneMap.isNumber(tok[argIdx])
						&& GusToneMap.isNumber(tok[argIdx + 1]) && "%font".equals(tok[argIdx + 2])) {
					addUniqueFont(GusToneMap.resolveCfgFile(searchDirs, base, canonicalBase, tok[argIdx + 3]),
							patchOut, seenPatch);
				}
			}
		}
	}

	private static void addUniqueFont(File resolved, List<String> out, Set<String> seenFonts) {
		if (resolved == null) return;
		String canon = GusToneMap.canonicalKey(resolved);
		if (seenFonts.add(canon)) {
			out.add(canon);
		}
	}

	@Override
	public int play(String song) {
		if (song == null || song.isEmpty()) return -1;
		synchronized (lifecycleLock) {
			if (JNIHandler.state == JNIHandler.PlaybackState.STATE_REQSTOP) return 0;
			if (!pumpCoord.beginSongPlay()) {
				Log.e(TAG, handle == 0
						? "play() before a successful init()"
						: "play() refused: live MIDI pump thread did not stop in time");
				return -1;
			}
			stopping = false;
		}
		long h = acquireHandle();
		if (h == 0) {
			pumpCoord.endSongPlay();
			Log.e(TAG, "play() before a successful init()");
			return -1;
		}
		try {
			unloadOverrideSoundfonts(h);
			if (FluidSynthJNI.nativePlayerOpen(h, song, 0) != 0) {
				pumpCoord.endSongPlay();
				Log.e(TAG, "cannot open " + song);
				return -1;
			}
			if (FluidSynthJNI.nativePlayerStart(h) != 0) {
				Log.e(TAG, "player refused to start for " + song);
				FluidSynthJNI.nativePlayerClose(h);
				pumpCoord.endSongPlay();
				return -1;
			}
			totalTicks = 0;
			bpm = 120;
			baseBpm = 120;
			division = 480;
			// tempoFactor reset inside synchronized (tempoSegments) below
			// prevTempoFactor reset inside synchronized (tempoSegments) below
			synchronized (tempoSegments) { tempoFactor = 1.0; prevTempoFactor = 1.0; tempoSegments.clear(); renderedFramesSinceFlush = 0L; anchorSongMs = 0L; anchorPlayedFrames = 0L; }
			// renderedFramesSinceFlush reset synchronized below
			transpose = 0;
			// anchorSongMs reset inside synchronized (tempoSegments) above
			anchorPlayedFrames = 0L;
			if (stopping || JNIHandler.state == JNIHandler.PlaybackState.STATE_REQSTOP) {
				FluidSynthJNI.nativePlayerClose(h);
				pumpCoord.endSongPlay();
				return 0;
			}
		} finally {
			releaseHandle();
		}
		// nativePlayerOpen() clears native channel mutes; apply any export mixer
		// snapshot after player initialization and before rendering the first frame.
		JNIHandler.onEnginePlayerOpenedBeforeRender();
		try {
			lastRenderFailed = false;
			renderLoop(h);
			if (lastRenderFailed) return -1;
		} finally {
			long closeH = acquireHandle();
			if (closeH != 0) {
				try {
					if (closeH == h) FluidSynthJNI.nativePlayerClose(closeH);
				} finally {
					releaseHandle();
				}
			}
			pumpCoord.endSongPlay();
		}
		return 0;
	}

	private void renderLoop(long h) {
		float[] block = new float[BLOCK_FRAMES * 2];
		int[] stProgs = new int[16];
		int[] stBanks = new int[16];
		int[] stVols = new int[16];
		int[] stDrums = new int[16];
		int maxTailBlocks = Math.max(24, (int) Math.ceil(MAX_TAIL_SECONDS * sampleRate / BLOCK_FRAMES));
		int quietBlocks = 0;
		int tailBlocks = 0;
		int pollCounter = 0;
		boolean metadataPrimed = false;

		while (!stopping && handle == h && JNIHandler.state != JNIHandler.PlaybackState.STATE_REQSTOP) {
			JNIHandler.PlaybackState st = JNIHandler.state;
			if (!metadataPrimed && totalTicks == 0 && !JNIHandler.isReadyToRenderSong()
					&& st != JNIHandler.PlaybackState.STATE_SEEKING) {
				long primeH = acquireHandle();
				if (primeH == 0 || primeH != h) {
					if (primeH != 0) releaseHandle();
					break;
				}
				int total = 0, b = 0, d = 0;
				try {
					FluidSynthJNI.nativeRenderFloat(h, block, 64);
					total = FluidSynthJNI.nativePlayerTotalTicks(h);
					if (total > 0) {
						b = FluidSynthJNI.nativePlayerBpm(h);
						d = FluidSynthJNI.nativePlayerDivision(h);
						FluidSynthJNI.nativePlayerSeek(h, 0);
					}
				} finally {
					releaseHandle();
				}
				metadataPrimed = true;
				if (total > 0) {
					totalTicks = total;
					if (b > 0) {
						bpm = b;
						baseBpm = b;
						JNIHandler.updateTempo(60000000 / b, (int) Math.round(tempoFactor * 100.0));
						JNIHandler.updateKey(transpose);
					}
					if (d > 0) division = d;
					int totalSecs = Math.max(1, tickToSeconds(h, totalTicks));
					JNIHandler.initSeekBar(totalSecs);
					Log.i(TAG, "player (primed): ticks " + totalTicks + ", bpm " + bpm + ", division "
							+ division + ", length " + totalSecs + " s");
				}
				JNIHandler.readyForSeek = true;
				sleep(15);
				continue;
			}
			if (!JNIHandler.isReadyToRenderSong()
					|| st == JNIHandler.PlaybackState.STATE_PAUSED
					|| st == JNIHandler.PlaybackState.STATE_SEEKING) {
				sleep(15);
				continue;
			}
			long sg = seekGeneration.get();
			int ce = JNIHandler.getPlaybackClockEpoch();
			int frames;
			int total = 0;
			int b = 0;
			int d = 0;
			int status;
			int activeVoices = 0;
			int curTick = 0;

			long acquired = acquireHandle();
			if (acquired == 0 || acquired != h) {
				if (acquired != 0) releaseHandle();
				break;
			}
			try {
				frames = FluidSynthJNI.nativeRenderFloat(h, block, BLOCK_FRAMES);
				if (frames <= 0) {
					Log.e(TAG, "render failed, stopping");
					lastRenderFailed = true;
					break;
				}
				if (totalTicks == 0) {
					total = FluidSynthJNI.nativePlayerTotalTicks(h);
					if (total > 0) {
						b = FluidSynthJNI.nativePlayerBpm(h);
						d = FluidSynthJNI.nativePlayerDivision(h);
					}
				}
				status = FluidSynthJNI.nativePlayerStatus(h);
				if (status == FluidSynthJNI.PLAYER_DONE || status == FluidSynthJNI.PLAYER_STOPPED
						|| status < 0) {
					activeVoices = FluidSynthJNI.nativeGetActiveVoiceCount(h);
				} else {
					curTick = FluidSynthJNI.nativePlayerCurrentTick(h);
					if (++pollCounter % 2 == 0) {
						activeVoices = FluidSynthJNI.nativeGetActiveVoiceCount(h);
					} else {
						activeVoices = JNIHandler.voice;
					}
					if (pollCounter == 1 || pollCounter % 4 == 0) {
						FluidSynthJNI.nativeGetChannelState(h, stProgs, stBanks, stVols, stDrums);
						for (int ch = 0; ch < 16; ch++) {
							JNIHandler.updateProgramInfo(ch, stProgs[ch]);
							JNIHandler.updateBankInfo(ch, stBanks[ch]);
							JNIHandler.updateVolInfo(ch, stVols[ch]);
							JNIHandler.updateDrumInfo(ch, stDrums[ch]);
						}
						int liveBpm = FluidSynthJNI.nativePlayerBpm(h);
						if (liveBpm > 0 && liveBpm != bpm) {
							bpm = liveBpm;
							double tf = tempoFactor > 0.0 ? tempoFactor : 1.0;
							int unscaled = Math.max(1, (int) Math.round(liveBpm / tf));
							JNIHandler.updateTempo(60000000 / unscaled, (int) Math.round(tf * 100.0));
						}
					}
				}
			} finally {
				releaseHandle();
			}

			if (seekGeneration.get() != sg || JNIHandler.getPlaybackClockEpoch() != ce) {
				// Discard pre-seek audio block rendered concurrently with seekTo()/flushTrack().
				continue;
			}
			if (!JNIHandler.isReadyToRenderSong()) {
				continue;
			}
			JNIHandler.outputFloat(block, frames, 2);
			if (seekGeneration.get() == sg && JNIHandler.getPlaybackClockEpoch() == ce) {
				synchronized (tempoSegments) { renderedFramesSinceFlush += frames; }
			}

			if (totalTicks == 0 && total > 0) {
				totalTicks = total;
				if (b > 0) {
					bpm = b;
					baseBpm = b;
					JNIHandler.updateTempo(60000000 / b, (int) Math.round(tempoFactor * 100.0));
					JNIHandler.updateKey(transpose);
				}
				if (d > 0) division = d;
				int totalSecs = Math.max(1, tickToSeconds(h, totalTicks));
				JNIHandler.initSeekBar(totalSecs);
				JNIHandler.readyForSeek = true;
				Log.i(TAG, "player: ticks " + totalTicks + ", bpm " + bpm + ", division "
						+ division + ", length " + totalSecs + " s");
			}

			if (status == FluidSynthJNI.PLAYER_DONE || status == FluidSynthJNI.PLAYER_STOPPED
					|| status < 0) {
				tailBlocks++;
				float peak = peakAbsFloat(block, frames * 2);
				if (activeVoices == 0 && peak <= TAIL_SILENCE_PEAK_FLOAT) {
					if (++quietBlocks >= 4) break;
				} else {
					quietBlocks = 0;
				}
				if (tailBlocks >= maxTailBlocks) break;
			} else {
				tailBlocks = 0;
				quietBlocks = 0;
				JNIHandler.updateSeekBar(tickToSeconds(h, curTick), activeVoices);
			}
		}
		if (totalTicks > 0 && !stopping && !lastRenderFailed) {
			JNIHandler.updateSeekBar(tickToSeconds(h, totalTicks), 0);
		}
	}

	private static float peakAbsFloat(float[] buf, int count) {
        float p = 0f;
        for (int i = 0; i < count; i++) {
            float v = buf[i] < 0f ? -buf[i] : buf[i];
            if (v > p) p = v;
        }
        return p;
    }

	private int tickToSeconds(long expectedH, int ticks) {
		return (int) (tickToMs(expectedH, ticks) / 1000L);
	}

	private long tickToMs(long expectedH, int ticks) {
		if (ticks <= 0) return 0L;
		long h = acquireHandle();
		if (h != 0 && h == expectedH) {
			try {
				return FluidSynthJNI.nativePlayerTickToMs(h, ticks);
			} finally {
				releaseHandle();
			}
		}
		if (h != 0) releaseHandle();
		int b = bpm > 0 ? bpm : 120;
		int d = division > 0 ? division : 480;
		return (long) ticks * 60000L / ((long) b * d);
	}

	private long playbackTimeMsAt(long played) {
		int sr = Math.max(8000, sampleRate);
		long baseMs = anchorSongMs;
		long baseFrame = anchorPlayedFrames;
		double activeFactor = prevTempoFactor;
		for (int i = 0; i < tempoSegments.size(); i++) {
			TempoSegment seg = tempoSegments.get(i);
			if (played < seg.switchFrame) {
				long df = Math.max(0L, played - baseFrame);
				return baseMs + Math.round((df * 1000.0 / sr) * activeFactor);
			}
			baseMs = seg.songMs;
			baseFrame = seg.switchFrame;
			activeFactor = seg.factor;
		}
		long df = Math.max(0L, played - baseFrame);
		return baseMs + Math.round((df * 1000.0 / sr) * activeFactor);
	}

	@Override
	public long getPlaybackTimeMs() {
		if (handle == 0) return -1L;
		long played = JNIHandler.getAudioTrackPlayedFrames();
		synchronized (tempoSegments) {
			return playbackTimeMsAt(played);
		}
	}

	private static void sleep(int ms) {
		try {
			Thread.sleep(ms);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	@Override
	public void stop() {
		stopping = true;
		long h = acquireHandle();
		if (h != 0) {
			try {
				FluidSynthJNI.nativePlayerStop(h);
				FluidSynthJNI.nativeAllNotesOff(h, -1);
			} finally {
				releaseHandle();
			}
		}
	}

	@Override
	public void pause() {
		// AudioTrack pause/resume is owned by JNIHandler; renderLoop parks while PAUSED.
	}

	@Override
	public void seekTo(int time) {
		long h = acquireHandle();
		if (h == 0 || totalTicks <= 0) {
			if (h != 0) releaseHandle();
			return;
		}
		try {
			seekGeneration.incrementAndGet();
			int duration = Math.max(1, tickToSeconds(h, totalTicks));
			int clamped = Math.max(0, Math.min(duration, time));
			int ticks = FluidSynthJNI.nativePlayerMsToTick(h, (long) clamped * 1000L);
			if (ticks < 0) ticks = 0;
			if (ticks > totalTicks) ticks = totalTicks;
			if (FluidSynthJNI.nativePlayerSeek(h, ticks) == 0) {
				JNIHandler.flushTrack();
				// renderedFramesSinceFlush reset synchronized below
				synchronized (tempoSegments) {
					renderedFramesSinceFlush = 0L; anchorSongMs = Math.max(0L, (long) clamped * 1000L);
					anchorPlayedFrames = 0L;
					prevTempoFactor = tempoFactor;
					tempoSegments.clear();
				}
				JNIHandler.updateSeekBar(tickToSeconds(h, ticks), FluidSynthJNI.nativeGetActiveVoiceCount(h));
			} else {
				Log.w(TAG, "nativePlayerSeek(" + ticks + ") failed");
			}
		} finally {
			releaseHandle();
		}
	}

	@Override
	public boolean isActive() {
		return handle != 0;
	}

	@Override
	public void changeTempo(int steps) {
		if (steps == 0) return;
		long h = acquireHandle();
		if (h == 0) return;
		try {
			double next;


			synchronized (tempoSegments) {
				next = tempoFactor * Math.pow(2.0, steps / 24.0);
				if (next < 0.25) next = 0.25;
				if (next > 4.0) next = 4.0;
				long played = JNIHandler.getAudioTrackPlayedFrames();
				long switchFrame = Math.max(played, renderedFramesSinceFlush);
				long cur = playbackTimeMsAt(played);
				if (cur >= 0L) {
					anchorSongMs = cur;
				}
				anchorPlayedFrames = played;
				double oldFactor = tempoFactor;
				long tailBaseMs = anchorSongMs;
				long tailBaseFrame = played;
				double tailFactor = oldFactor;
				while (!tempoSegments.isEmpty() && tempoSegments.get(0).switchFrame <= played) {
					TempoSegment expired = tempoSegments.remove(0);
					prevTempoFactor = expired.factor;
				}
				if (tempoSegments.isEmpty()) {
					prevTempoFactor = oldFactor;
				} else {
					TempoSegment last = tempoSegments.get(tempoSegments.size() - 1);
					tailBaseMs = last.songMs;
					tailBaseFrame = last.switchFrame;
					tailFactor = last.factor;
				}
				long swMs = tailBaseMs + Math.round((Math.max(0L, switchFrame - tailBaseFrame) * 1000.0 / Math.max(8000, sampleRate)) * tailFactor);
				if (!tempoSegments.isEmpty() && tempoSegments.get(tempoSegments.size() - 1).switchFrame == switchFrame) { tempoSegments.set(tempoSegments.size() - 1, new TempoSegment(switchFrame, next, swMs)); } else { tempoSegments.add(new TempoSegment(switchFrame, next, swMs)); }
				compactTempoSegments(tempoSegments, 64, sampleRate);
				tempoFactor = next;
				// Preserve all in-song MIDI Set Tempo events by scaling relative factor.
				FluidSynthJNI.nativePlayerSetTempoFactor(h, next);
			}
			int curBpm = FluidSynthJNI.nativePlayerBpm(h);
			int unscaledBpm = curBpm > 0 ? Math.max(1, (int) Math.round(curBpm / next)) : Math.max(1, baseBpm);
			JNIHandler.updateTempo(60000000 / unscaledBpm, (int) Math.round(next * 100.0));
			Log.i(TAG, "tempo: " + steps + " steps -> factor " + String.format("%.3f", next)
					+ " (" + Math.round(next * 100.0) + "%)");
		} finally {
			releaseHandle();
		}
	}

	@Override
	public void shiftKey(int semitones) {
		if (semitones == 0) return;
		long h = acquireHandle();
		if (h == 0) return;
		try {
			int next;
			synchronized (transposeLock) {
				next = transpose + semitones;
				if (next < -24) next = -24;
				if (next > 24) next = 24;
				transpose = next;
				FluidSynthJNI.nativeSynthSetTranspose(h, next);
			}
			JNIHandler.updateKey(next);
			Log.i(TAG, "transpose: " + next + " semitones");
		} finally {
			releaseHandle();
		}
	}

	@Override
	public void setChannelVolume(int channel, int volume) {
		if ((channel & ~(Constants.jni_tim_holdmask | Constants.jni_tim_unholdmask)) >= 16 || channel < 0) return;
		long h = acquireHandle();
		if (h == 0) return;
		try {
			int ch = channel & 0xF;
			boolean lockOverride = (channel & Constants.jni_tim_holdmask) != 0;
			boolean unlockOverride = (channel & Constants.jni_tim_unholdmask) != 0;
			int vol = Math.max(0, Math.min(127, volume));
			if (unlockOverride) {
				FluidSynthJNI.nativeSetChannelVolumeOverride(h, ch, vol, 0);
			} else if (lockOverride) {
				FluidSynthJNI.nativeSetChannelVolumeOverride(h, ch, vol, 1);
				JNIHandler.updateVolInfo(ch, vol);
			} else {
				FluidSynthJNI.nativeControlChange(h, ch, 7, vol);
				JNIHandler.updateVolInfo(ch, vol);
			}
			if (unlockOverride) {
				int[] p = new int[16], b = new int[16], v = new int[16], d = new int[16];
				FluidSynthJNI.nativeGetChannelState(h, p, b, v, d);
				JNIHandler.updateVolInfo(ch, v[ch]);
			}
		} finally {
			releaseHandle();
		}
	}

	@Override
	public void setChannelMute(int channel, boolean mute) {
		if (channel < 0 || channel >= 16) return;
		long h = acquireHandle();
		if (h == 0) return;
		try {
			FluidSynthJNI.nativeSetChannelMute(h, channel, mute ? 1 : 0);
		} finally {
			releaseHandle();
		}
	}

	@Override
	public void clearChannelMutes() {
		long h = acquireHandle();
		if (h == 0) return;
		try {
			FluidSynthJNI.nativeClearChannelMutes(h);
		} finally {
			releaseHandle();
		}
	}

	@Override
	public void setChannelProgram(int channel, int program) {
		if ((channel & ~(Constants.jni_tim_holdmask | Constants.jni_tim_unholdmask)) >= 16 || channel < 0) return;
		long h = acquireHandle();
		if (h == 0) return;
		try {
			int ch = channel & 0xF;
			boolean lockOverride = (channel & Constants.jni_tim_holdmask) != 0;
			boolean unlockOverride = (channel & Constants.jni_tim_unholdmask) != 0;
			if (unlockOverride) {
				FluidSynthJNI.nativeSetChannelProgramOverride(h, ch, Math.max(0, Math.min(127, program)), 0);
				int[] p = new int[16], b = new int[16], v = new int[16], d = new int[16];
				FluidSynthJNI.nativeGetChannelState(h, p, b, v, d);
				JNIHandler.updateProgramInfo(ch, p[ch]);
				JNIHandler.updateBankInfo(ch, b[ch]);
			} else if (lockOverride) {
				FluidSynthJNI.nativeSetChannelProgramOverride(h, ch, Math.max(0, Math.min(127, program)), 1);
				JNIHandler.updateProgramInfo(ch, Math.max(0, Math.min(127, program)));
			} else {
				FluidSynthJNI.nativeProgramChange(h, ch, Math.max(0, Math.min(127, program)));
				int[] p = new int[16], b = new int[16], v = new int[16], d = new int[16];
				FluidSynthJNI.nativeGetChannelState(h, p, b, v, d);
				JNIHandler.updateProgramInfo(ch, p[ch]);
				JNIHandler.updateBankInfo(ch, b[ch]);
				JNIHandler.updateDrumInfo(ch, d[ch]);
			}
		} finally {
			releaseHandle();
		}
	}

	@Override
	public boolean setChannelExternalInstrument(int channel, int kind, String path, boolean isDrum,
	                                            int sfBank, int sfPreset, int sfKey,
	                                            int amp, int pan, int note) {
		if (channel < 0 || channel >= 16 || kind != 1 || path == null || path.isEmpty()) return false;
		long h = acquireHandle();
		if (h == 0) return false;
		try {
			int sfId = ensureOverrideSoundfontLoaded(h, path);
			if (sfId <= 0) return false;
			int targetBank = isDrum ? 128 : Math.max(0, sfBank);
			int targetPreset = Math.max(0, Math.min(127, sfPreset));
			FluidSynthJNI.nativeSetChannelSoundfontOverride(h, channel, sfId, targetBank, targetPreset, amp, pan);
			JNIHandler.updateBankInfo(channel, targetBank);
			JNIHandler.updateDrumInfo(channel, isDrum ? 1 : 0);
			JNIHandler.updateProgramInfo(channel, targetPreset);
			return true;
		} finally {
			releaseHandle();
		}
	}

	@Override
	public boolean setChannelExternalDrumKit(int channel, int[] keys, int[] kinds, String[] paths,
	                                         int[] sfBanks, int[] sfPresets, int[] sfKeys,
	                                         int[] amps, int[] pans, int[] notes) {
		if (channel < 0 || channel >= 16 || keys == null || keys.length == 0 || kinds == null || paths == null) return false;
		long h = acquireHandle();
		if (h == 0) return false;
		try {
			List<Integer> packed = new ArrayList<>();
			for (int i = 0; i < keys.length; i++) {
				if (packed.size() >= 128 * 8) break;
				if (keys[i] < 0 || keys[i] > 127 || i >= kinds.length || i >= paths.length || kinds[i] != 1 || paths[i] == null || paths[i].isEmpty()) continue;
				int sfId = ensureOverrideSoundfontLoaded(h, paths[i]);
				if (sfId <= 0) continue;
				packed.add(0);
				packed.add(keys[i]);
				packed.add(sfBanks != null && i < sfBanks.length ? sfBanks[i] : 128);
				packed.add(sfPresets != null && i < sfPresets.length ? sfPresets[i] : 0);
				packed.add(sfId);
				packed.add(amps != null && i < amps.length && amps[i] > 0 ? amps[i] : 100);
				packed.add(pans != null && i < pans.length ? pans[i] : -1);
				packed.add(sfKeys != null && i < sfKeys.length ? sfKeys[i] : keys[i]);
			}
			if (packed.isEmpty()) return false;
			int[] arr = new int[packed.size()];
			for (int i = 0; i < arr.length; i++) arr[i] = packed.get(i);
			FluidSynthJNI.nativeSetChannelDrumOverrideMap(h, channel, arr);
			JNIHandler.updateDrumInfo(channel, 1);
			return true;
		} finally {
			releaseHandle();
		}
	}

	@Override
	public void setResample(int index) {
		long h = acquireHandle();
        if (h == 0) return;
        try {
            applyInterpMethod(h, index);
        } finally {
            releaseHandle();
        }
    }

    private static void applyInterpMethod(long h, int index) {
        int method;
        switch (index) {
            case 5: method = 0; break; // None
            case 4: method = 1; break; // Linear
            case 0: method = 4; break; // Cubic Spline -> 4th-order
            case 1: // Lagrange
            case 2: // Gauss
            case 3: // Newton
            default: method = 7; break; // FLUID_INTERP_HIGHEST
        }
        FluidSynthJNI.nativeSetInterpMethod(h, method);
	}

	@Override
	public void getChannelActivity(int[] out) {
		if (out == null) return;
		long h = acquireHandle();
		if (h == 0) return;
		try {
			FluidSynthJNI.nativeGetChannelActivity(h, out);
		} finally {
			releaseHandle();
		}
	}

	@Override
	public void getActiveNotes(int[] out) {
		if (out == null) return;
		long h = acquireHandle();
		if (h == 0) return;
		try {
			FluidSynthJNI.nativeGetActiveNotes(h, out);
		} finally {
			releaseHandle();
		}
	}

	@Override
	public void setLiveMidiActive(boolean active) {
		pumpCoord.setLiveMidiActive(active, () -> {
			long h = acquireHandle();
			if (h != 0) {
				try {
					FluidSynthJNI.nativeAllNotesOff(h, -1);
				} finally {
					releaseHandle();
				}
			}
		});
	}

	private Thread launchLiveAudioThread(final Runnable onExit) {
		final long h;
		synchronized (nativeCallLock) {
			h = handle;
		}
		if (h == 0) return null;
		Thread thread = new Thread(new Runnable() {
			@Override
			public void run() {
				Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
				int sr = sampleRate > 0 ? sampleRate : 44100;
				int minBuf = AudioTrack.getMinBufferSize(sr,
						AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT);
				int bufBytes = ((Math.max(minBuf, LIVE_BLOCK_FRAMES * 8 * 2) + 7) / 8) * 8;
				AudioTrack track = null;
				try {
					AudioTrack.Builder tb = new AudioTrack.Builder()
							.setAudioAttributes(new AudioAttributes.Builder()
									.setUsage(AudioAttributes.USAGE_MEDIA)
									.setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
									.build())
							.setAudioFormat(new AudioFormat.Builder()
									.setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
									.setSampleRate(sr)
									.setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
									.build())
							.setBufferSizeInBytes(bufBytes)
							.setTransferMode(AudioTrack.MODE_STREAM);
					if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
						tb.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
					}
					track = tb.build();
					if (track.getState() != AudioTrack.STATE_INITIALIZED) {
						return;
					}
					synchronized (liveTrackLock) {
						liveAudioTrack = track;
						track.play();
					}
					float[] block = new float[LIVE_BLOCK_FRAMES * 2];
					while (pumpCoord.shouldContinuePumping() && handle == h) {
						long curH = acquireHandle();
						if (curH == 0 || curH != h) {
							if (curH != 0) releaseHandle();
							break;
						}
						int frames;
						try {
							frames = FluidSynthJNI.nativeRenderFloat(h, block, LIVE_BLOCK_FRAMES);
						} finally {
							releaseHandle();
						}
						if (frames <= 0) break;
						int offset = 0;
						while (offset < frames * 2 && pumpCoord.shouldContinuePumping()) {
							int written = track.write(block, offset, frames * 2 - offset, AudioTrack.WRITE_BLOCKING);
							if (written <= 0) {
								Log.w(TAG, "live MIDI AudioTrack.write returned " + written);
								return;
							}
							offset += written;
						}
					}
				} catch (Throwable t) {
					Log.w(TAG, "live MIDI audio pump stopped", t);
				} finally {
					synchronized (liveTrackLock) {
						if (liveAudioTrack == track) liveAudioTrack = null;
						if (track != null) {
							try {
								track.stop();
							} catch (Exception ignored) {}
							track.release();
						}
					}
					if (onExit != null) {
						onExit.run();
					}
				}
			}
		}, "fluidsynth-live-midi");
		thread.start();
		return thread;
	}

	private void syncChannelUiState(long h, int ch) {
		int[] p = new int[16], b = new int[16], v = new int[16], d = new int[16];
		FluidSynthJNI.nativeGetChannelState(h, p, b, v, d);
		JNIHandler.updateProgramInfo(ch, p[ch]);
		JNIHandler.updateBankInfo(ch, b[ch]);
		JNIHandler.updateVolInfo(ch, v[ch]);
		JNIHandler.updateDrumInfo(ch, d[ch]);
	}

	@Override
	public void feedLiveMidi(int status, int data1, int data2) {
		if (JNIHandler.isExportingWav()) return;
		pumpCoord.ensurePumpForLiveMidi();
		long h = acquireHandle();
		if (h == 0) return;
		try {
			int type = status & 0xF0;
			int ch = status & 0x0F;
			int d1 = data1 & 0x7F;
			int d2 = data2 & 0x7F;
			switch (type) {
				case 0x90:
					if (d2 > 0) FluidSynthJNI.nativeNoteOn(h, ch, d1, d2);
					else FluidSynthJNI.nativeNoteOff(h, ch, d1);
					break;
				case 0x80:
					FluidSynthJNI.nativeNoteOff(h, ch, d1);
					break;
				case 0xB0:
					FluidSynthJNI.nativeControlChange(h, ch, d1, d2);
					if (d1 == 0 || d1 == 32 || d1 == 7) {
						syncChannelUiState(h, ch);
					}
					break;
				case 0xC0:
					FluidSynthJNI.nativeProgramChange(h, ch, d1);
					syncChannelUiState(h, ch);
					break;
				case 0xE0:
					FluidSynthJNI.nativePitchBend(h, ch, d1 | (d2 << 7));
					break;
				default:
					break;
			}
		} finally {
			releaseHandle();
		}
	}

	public void release() {
		synchronized (lifecycleLock) {
			stopping = true;
			long h;
			synchronized (nativeCallLock) {
				h = handle;
				handle = 0;
			}
			pumpCoord.stopForRelease();
			boolean interrupted = false;
			synchronized (nativeCallLock) {
				while (activeNativeCalls > 0) {
					try {
						nativeCallLock.wait(50);
					} catch (InterruptedException e) {
						interrupted = true;
					}
				}
			}
			if (interrupted) Thread.currentThread().interrupt();
			synchronized (loadedSfontIds) {
				loadedSfontIds.clear();
				baseSfontIds.clear();
				overrideSfontIds.clear();
			}
			if (h != 0) {
				FluidSynthJNI.nativePlayerClose(h);
				FluidSynthJNI.nativeDelete(h);
			}
		}
	}
}
