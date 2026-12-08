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
	private static final int TAIL_SILENCE_PEAK = 8;
	private static final double MAX_TAIL_SECONDS = 4.0;
	private static final int MAX_CFG_DEPTH = 8;

	private final Object lifecycleLock = new Object();
	private final Object nativeCallLock = new Object();
	private int activeNativeCalls = 0;

	private volatile long handle;
	private volatile int sampleRate = 44100;
	private volatile boolean stopping;
	private volatile boolean liveMidiActive;
	private volatile boolean livePumpRunning;
	private volatile int seekEpoch;
	private Thread liveAudioThread;

	private GusToneMap toneMap = GusToneMap.parse(null);

	private volatile int totalTicks;
	private volatile int bpm = 120;
	private volatile int division = 480;
	private volatile int baseBpm = 120;
	private volatile double tempoFactor = 1.0;
	private volatile double prevTempoFactor = 1.0;
	private static final class TempoSegment {
		final long switchFrame;
		final double factor;
		final long songMs;
		TempoSegment(long switchFrame, double factor, long songMs) {
			this.switchFrame = switchFrame;
			this.factor = factor;
			this.songMs = songMs;
		}
	}
	private final java.util.ArrayList<TempoSegment> tempoSegments = new java.util.ArrayList<>();
	private volatile long renderedFramesSinceFlush = 0L;
	private volatile int transpose;
	private volatile long anchorSongMs = 0L;
	private volatile long anchorPlayedFrames = 0L;

	private final int[] channelVolume = new int[16];

	public FluidSynthSynthesisEngine() {
		for (int i = 0; i < channelVolume.length; i++) channelVolume[i] = 100;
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
		int permille = (int) Math.round(280.0 * (v / 70.0));
		return Math.max(40, Math.min(1600, permille));
	}

	@Override
	public int init(String path, String file, int mono, int resamp, int buffer, int rate,
					boolean preserveSilence, boolean reloading, boolean freeInsts,
					int verbosity, int volume) {
		synchronized (lifecycleLock) {
			if (!isAvailable()) return -1;
			stopLiveAudioPump();
			release();
			sampleRate = rate > 0 ? rate : 44100;
			toneMap = loadToneMap(path, file);
			int gainPermille = (volume == 0) ? 0
					: volumeToGainPermille(volume > 0 ? volume : SettingsStorage.volume);
			long created;
			int fonts;
			created = FluidSynthJNI.nativeCreate(sampleRate, gainPermille, toneMap.isMapped() ? 0 : 1);
			if (created == 0) {
				Log.e(TAG, "nativeCreate failed (rate " + sampleRate + ")");
				return -1;
			}
			applyDspSettings(created);
			synchronized (loadedSfontIds) { loadedSfontIds.clear(); }
			Map<String, Integer> sfontIds = new HashMap<>();
			fonts = loadSoundfonts(created, path, file, sfontIds);
			synchronized (loadedSfontIds) { loadedSfontIds.putAll(sfontIds); }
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
			Log.i(TAG, "init: rate " + sampleRate + ", gain " + gainPermille + "‰, " + fonts
					+ " soundfont(s), refAmp " + toneMap.maxAmp() + ", fluid " + FluidSynthJNI.nativeVersion());
			if (liveMidiActive && !JNIHandler.isActive()) {
				startLiveAudioPump();
			}
			return 0;
		}
	}

	private void applyDspSettings(long h) {
		int poly = SettingsStorage.polyphony > 0 ? SettingsStorage.polyphony : 256;
		int revOn = SettingsStorage.reverb != 0 ? 1 : 0;
		// 0 means "engine default" in SettingsStorage / TiMidity++ presets, not muted reverb/chorus.
		int revPermille = SettingsStorage.reverbLevel > 0
				? (int) Math.round(SettingsStorage.reverbLevel / 127.0 * 750.0)
				: 450;
		int choOn = SettingsStorage.chorus != 0 ? 1 : 0;
		int choPermille = SettingsStorage.chorusLevel > 0
				? (int) Math.round(SettingsStorage.chorusLevel / 127.0 * 1500.0)
				: 800;
		FluidSynthJNI.nativeConfigureDsp(h, poly, revOn, revPermille, choOn, choPermille);
		JNIHandler.updateMaxVoice(poly);
	}

	private final Map<String, Integer> loadedSfontIds = new HashMap<>();

	private int ensureOverrideSoundfontLoaded(long h, String sfPath) {
		if (sfPath == null || sfPath.isEmpty()) return -1;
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
			}
		}
		return loaded;
	}

	private static GusToneMap loadToneMap(String dir, String cfgName) {
		File entry = new File(dir == null ? "" : dir, cfgName == null ? "timidity.cfg" : cfgName);
		return GusToneMap.parse(entry);
	}

	private int loadSoundfonts(long h, String dir, String cfgName, Map<String, Integer> sfontIds) {
		List<String> fonts = new ArrayList<>();
		Set<String> seenFonts = new HashSet<>();
		Set<String> seenCfgs = new HashSet<>();
		List<File> searchDirs = new ArrayList<>();
		File entry = new File(dir == null ? "" : dir, cfgName == null ? "timidity.cfg" : cfgName);
		collectFonts(entry, fonts, seenFonts, seenCfgs, searchDirs, 0);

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

	private void collectFonts(File cfg, List<String> out, Set<String> seenFonts, Set<String> seenCfgs,
							  List<File> searchDirs, int depth) {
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
					collectFonts(sub, out, seenFonts, seenCfgs, searchDirs, depth + 1);
				}
				continue;
			}
			if ("soundfont".equals(tok[0]) || "%font".equals(tok[0])) {
				addUniqueFont(GusToneMap.resolveCfgFile(searchDirs, base, canonicalBase, tok[1]), out, seenFonts);
				continue;
			}
			if (GusToneMap.isNumber(tok[0]) && tok.length >= 3 && "%font".equals(tok[1])) {
				addUniqueFont(GusToneMap.resolveCfgFile(searchDirs, base, canonicalBase, tok[2]), out, seenFonts);
				continue;
			}
			if ("bank".equals(tok[0]) || "drumset".equals(tok[0])) {
				int argIdx = 1;
				if (argIdx < tok.length && !GusToneMap.isNumber(tok[argIdx])) argIdx++;
				if (argIdx + 3 < tok.length && GusToneMap.isNumber(tok[argIdx])
						&& GusToneMap.isNumber(tok[argIdx + 1]) && "%font".equals(tok[argIdx + 2])) {
					addUniqueFont(GusToneMap.resolveCfgFile(searchDirs, base, canonicalBase, tok[argIdx + 3]),
							out, seenFonts);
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
		if (JNIHandler.state == JNIHandler.PlaybackState.STATE_REQSTOP) return 0;
		stopping = false;
		long h = acquireHandle();
		if (h == 0) {
			Log.e(TAG, "play() before a successful init()");
			return -1;
		}
		stopLiveAudioPump();
		try {
			if (FluidSynthJNI.nativePlayerOpen(h, song, 0) != 0) {
				Log.e(TAG, "cannot open " + song);
				return -1;
			}
			if (FluidSynthJNI.nativePlayerStart(h) != 0) {
				Log.e(TAG, "player refused to start for " + song);
				FluidSynthJNI.nativePlayerClose(h);
				return -1;
			}
			totalTicks = 0;
			bpm = 120;
			baseBpm = 120;
			division = 480;
			tempoFactor = 1.0;
			prevTempoFactor = 1.0;
			synchronized (tempoSegments) { tempoSegments.clear(); }
			renderedFramesSinceFlush = 0L;
			transpose = 0;
			anchorSongMs = 0L;
			anchorPlayedFrames = 0L;
			for (int i = 0; i < channelVolume.length; i++) channelVolume[i] = 100;
			if (stopping) {
				FluidSynthJNI.nativePlayerClose(h);
				return 0;
			}
		} finally {
			releaseHandle();
		}
		try {
			renderLoop(h);
		} finally {
			long closeH = acquireHandle();
			if (closeH != 0) {
				try {
					if (closeH == h) FluidSynthJNI.nativePlayerClose(closeH);
				} finally {
					releaseHandle();
				}
			}
		}
		return 0;
	}

	private void renderLoop(long h) {
		short[] block = new short[BLOCK_FRAMES * 2];
		int[] stProgs = new int[16];
		int[] stBanks = new int[16];
		int[] stVols = new int[16];
		int[] stDrums = new int[16];
		int maxTailBlocks = Math.max(24, (int) Math.ceil(MAX_TAIL_SECONDS * sampleRate / BLOCK_FRAMES));
		int quietBlocks = 0;
		int tailBlocks = 0;
		int pollCounter = 0;

		while (!stopping && handle == h) {
			JNIHandler.PlaybackState st = JNIHandler.state;
			if (!JNIHandler.isReadyToRenderSong()
					|| st == JNIHandler.PlaybackState.STATE_PAUSED
					|| st == JNIHandler.PlaybackState.STATE_SEEKING) {
				sleep(15);
				continue;
			}
			int se = seekEpoch;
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
				frames = FluidSynthJNI.nativeRender(h, block, BLOCK_FRAMES);
				if (frames <= 0) {
					Log.e(TAG, "render failed, stopping");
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
					}
				}
			} finally {
				releaseHandle();
			}

			if (seekEpoch != se || JNIHandler.getPlaybackClockEpoch() != ce) {
				// Discard pre-seek audio block rendered concurrently with seekTo()/flushTrack().
				continue;
			}
			if (!JNIHandler.isReadyToRenderSong()) {
				continue;
			}
			JNIHandler.outputS16(block, frames);
			renderedFramesSinceFlush += frames;

			if (totalTicks == 0 && total > 0) {
				totalTicks = total;
				if (b > 0) {
					bpm = b;
					baseBpm = b;
					JNIHandler.updateTempo(60000000 / b, 100);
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
				int peak = peakAbs(block, frames * 2);
				if (activeVoices == 0 && peak <= TAIL_SILENCE_PEAK) {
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
		if (totalTicks > 0 && !stopping) {
			JNIHandler.updateSeekBar(tickToSeconds(h, totalTicks), 0);
		}
	}

	private static int peakAbs(short[] buf, int count) {
		int p = 0;
		for (int i = 0; i < count; i++) {
			int v = buf[i] < 0 ? -buf[i] : buf[i];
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

	@Override
	public long getPlaybackTimeMs() {
		if (handle == 0) return -1L;
		long played = JNIHandler.getAudioTrackPlayedFrames();
		int sr = Math.max(8000, sampleRate);
		synchronized (tempoSegments) {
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
			seekEpoch++;
			int duration = Math.max(1, tickToSeconds(h, totalTicks));
			int clamped = Math.max(0, Math.min(duration, time));
			int ticks = FluidSynthJNI.nativePlayerMsToTick(h, (long) clamped * 1000L);
			if (ticks < 0) ticks = 0;
			if (ticks > totalTicks) ticks = totalTicks;
			FluidSynthJNI.nativePlayerSeek(h, ticks);
			JNIHandler.flushTrack();
			renderedFramesSinceFlush = 0L;
			synchronized (tempoSegments) {
				anchorSongMs = Math.max(0L, (long) clamped * 1000L);
				anchorPlayedFrames = 0L;
				prevTempoFactor = tempoFactor;
				tempoSegments.clear();
			}
			JNIHandler.updateSeekBar(tickToSeconds(h, ticks), FluidSynthJNI.nativeGetActiveVoiceCount(h));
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
			double next = tempoFactor * Math.pow(2.0, steps / 24.0);
			if (next < 0.25) next = 0.25;
			if (next > 4.0) next = 4.0;
			synchronized (tempoSegments) {
				long played = JNIHandler.getAudioTrackPlayedFrames();
				long switchFrame = Math.max(played, renderedFramesSinceFlush);
				long cur = getPlaybackTimeMs();
				if (cur >= 0L) {
					anchorSongMs = cur;
				}
				anchorPlayedFrames = played;
				double oldFactor = tempoFactor;
				long tailBaseMs = anchorSongMs;
				long tailBaseFrame = played;
				double tailFactor = oldFactor;
				while (!tempoSegments.isEmpty() && tempoSegments.get(0).switchFrame <= played) {
					tempoSegments.remove(0);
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
				tempoSegments.add(new TempoSegment(switchFrame, next, swMs));
				if (tempoSegments.size() > 16) tempoSegments.remove(0);
				tempoFactor = next;
			}
			// Preserve all in-song MIDI Set Tempo events by scaling relative factor.
			FluidSynthJNI.nativePlayerSetTempoFactor(h, next);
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
			int next = transpose + semitones;
			if (next < -24) next = -24;
			if (next > 24) next = 24;
			transpose = next;
			FluidSynthJNI.nativeSynthSetTranspose(h, next);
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
			channelVolume[ch] = vol;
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
				FluidSynthJNI.nativeSetChannelProgramOverride(h, ch, program, 0);
				int[] p = new int[16], b = new int[16], v = new int[16], d = new int[16];
				FluidSynthJNI.nativeGetChannelState(h, p, b, v, d);
				JNIHandler.updateProgramInfo(ch, p[ch]);
				JNIHandler.updateBankInfo(ch, b[ch]);
			} else if (lockOverride) {
				FluidSynthJNI.nativeSetChannelProgramOverride(h, ch, program, 1);
				JNIHandler.updateProgramInfo(ch, program);
			} else {
				FluidSynthJNI.nativeProgramChange(h, ch, program);
				JNIHandler.updateProgramInfo(ch, program);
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
		if (channel < 0 || channel >= 16 || keys == null || keys.length == 0) return false;
		long h = acquireHandle();
		if (h == 0) return false;
		try {
			List<Integer> packed = new ArrayList<>();
			for (int i = 0; i < keys.length; i++) {
				if (kinds[i] != 1 || paths[i] == null || paths[i].isEmpty()) continue;
				int sfId = ensureOverrideSoundfontLoaded(h, paths[i]);
				if (sfId <= 0) continue;
				packed.add(0);
				packed.add(keys[i]);
				packed.add(sfBanks != null ? sfBanks[i] : 128);
				packed.add(sfPresets != null ? sfPresets[i] : 0);
				packed.add(sfId);
				packed.add(amps != null && amps[i] > 0 ? amps[i] : 100);
				packed.add(pans != null ? pans[i] : -1);
				packed.add(sfKeys != null ? sfKeys[i] : keys[i]);
			}
			if (packed.isEmpty()) return false;
			int[] arr = new int[packed.size()];
			for (int i = 0; i < arr.length; i++) arr[i] = packed.get(i);
			FluidSynthJNI.nativeSetChannelDrumOverrideMap(h, channel, arr);
			return true;
		} finally {
			releaseHandle();
		}
	}

	@Override
	public void setResample(int index) {
		// FluidSynth uses fixed internal 4th-order interpolation.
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
		liveMidiActive = active;
		if (active && handle != 0 && !JNIHandler.isActive()) {
			startLiveAudioPump();
		} else if (!active) {
			stopLiveAudioPump();
			long h = acquireHandle();
			if (h != 0) {
				try {
					FluidSynthJNI.nativeAllNotesOff(h, -1);
				} finally {
					releaseHandle();
				}
			}
		}
	}

	private synchronized void startLiveAudioPump() {
		if (liveAudioThread != null && liveAudioThread.isAlive()) return;
		final long h;
		synchronized (nativeCallLock) {
			h = handle;
		}
		if (h == 0) return;
		livePumpRunning = true;
		liveAudioThread = new Thread(new Runnable() {
			@Override
			public void run() {
				Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
				int sr = sampleRate > 0 ? sampleRate : 44100;
				int minBuf = AudioTrack.getMinBufferSize(sr,
						AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
				int bufBytes = Math.max(minBuf, LIVE_BLOCK_FRAMES * 4 * 2);
				AudioTrack track = null;
				try {
					AudioTrack.Builder tb = new AudioTrack.Builder()
							.setAudioAttributes(new AudioAttributes.Builder()
									.setUsage(AudioAttributes.USAGE_MEDIA)
									.setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
									.build())
							.setAudioFormat(new AudioFormat.Builder()
									.setEncoding(AudioFormat.ENCODING_PCM_16BIT)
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
						track.release();
						return;
					}
					track.play();
					short[] block = new short[LIVE_BLOCK_FRAMES * 2];
					while (livePumpRunning && liveMidiActive && handle == h && !JNIHandler.isActive()) {
						long curH = acquireHandle();
						if (curH == 0 || curH != h) {
							if (curH != 0) releaseHandle();
							break;
						}
						int frames;
						try {
							frames = FluidSynthJNI.nativeRender(h, block, LIVE_BLOCK_FRAMES);
						} finally {
							releaseHandle();
						}
						if (frames <= 0) break;
						int written = track.write(block, 0, frames * 2);
						if (written < 0) {
							Log.w(TAG, "live MIDI AudioTrack.write error: " + written);
							break;
						}
					}
				} catch (Throwable t) {
					Log.w(TAG, "live MIDI audio pump stopped", t);
				} finally {
					if (track != null) {
						try {
							track.stop();
						} catch (Exception ignored) {}
						track.release();
					}
				}
			}
		}, "fluidsynth-live-midi");
		liveAudioThread.start();
	}

	private synchronized void stopLiveAudioPump() {
		livePumpRunning = false;
		Thread t = liveAudioThread;
		liveAudioThread = null;
		if (t != null && t.isAlive()) {
			t.interrupt();
			try {
				t.join(2000);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
	}

	@Override
	public void feedLiveMidi(int status, int data1, int data2) {
		if (JNIHandler.isExportingWav()) return;
		if (liveMidiActive && handle != 0 && !JNIHandler.isActive()) {
			startLiveAudioPump();
		}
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
					break;
				case 0xC0:
					FluidSynthJNI.nativeProgramChange(h, ch, d1);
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
				livePumpRunning = false;
			}
			stopLiveAudioPump();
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
			synchronized (loadedSfontIds) { loadedSfontIds.clear(); }
			if (h != 0) {
				FluidSynthJNI.nativePlayerClose(h);
				FluidSynthJNI.nativeDelete(h);
			}
		}
	}
}
