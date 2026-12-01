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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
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

	private final Object lock = new Object();

	private volatile long handle;
	private volatile int sampleRate = 44100;
	private volatile boolean stopping;
	private volatile boolean liveMidiActive;
	private Thread liveAudioThread;

	private GusToneMap toneMap = GusToneMap.parse(null);

	private volatile int totalTicks;
	private volatile int bpm = 120;
	private volatile int division = 480;
	private volatile int baseBpm = 120;
	private volatile double tempoFactor = 1.0;
	private volatile int transpose;

	private final int[] channelVolume = new int[16];

	public FluidSynthSynthesisEngine() {
		for (int i = 0; i < channelVolume.length; i++) channelVolume[i] = 100;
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
		if (!isAvailable()) return -1;
		stopLiveAudioPump();
		release();
		sampleRate = rate > 0 ? rate : 44100;
		toneMap = loadToneMap(path, file);
		int gainPermille = volumeToGainPermille(volume > 0 ? volume : SettingsStorage.volume);
		long created;
		synchronized (lock) {
			created = FluidSynthJNI.nativeCreate(sampleRate, gainPermille, toneMap.isMapped() ? 0 : 1);
			handle = created;
		}
		if (created == 0) {
			Log.e(TAG, "nativeCreate failed (rate " + sampleRate + ")");
			return -1;
		}
		applyDspSettings(created);
		FluidSynthJNI.nativeSetGusMap(created, toneMap.melodicTable(), toneMap.drumTable());
		int fonts = loadSoundfonts(created, path, file);
		Log.i(TAG, "init: rate " + sampleRate + ", gain " + gainPermille + "‰, " + fonts
				+ " soundfont(s), fluid " + FluidSynthJNI.nativeVersion());
		if (fonts > 0 && liveMidiActive) {
			startLiveAudioPump();
		}
		return fonts > 0 ? 0 : -1;
	}

	private void applyDspSettings(long h) {
		int poly = SettingsStorage.polyphony > 0 ? SettingsStorage.polyphony : 256;
		int revOn = SettingsStorage.reverb != 0 ? 1 : 0;
		int revPermille = SettingsStorage.reverbLevel >= 0
				? (int) Math.round(SettingsStorage.reverbLevel / 127.0 * 750.0)
				: 450;
		int choOn = SettingsStorage.chorus != 0 ? 1 : 0;
		int choPermille = SettingsStorage.chorusLevel >= 0
				? (int) Math.round(SettingsStorage.chorusLevel / 127.0 * 1500.0)
				: 800;
		FluidSynthJNI.nativeConfigureDsp(h, poly, revOn, revPermille, choOn, choPermille);
		JNIHandler.updateMaxVoice(poly);
	}

	private static GusToneMap loadToneMap(String dir, String cfgName) {
		File entry = new File(dir == null ? "" : dir, cfgName == null ? "timidity.cfg" : cfgName);
		return GusToneMap.parse(entry);
	}

	private int loadSoundfonts(long h, String dir, String cfgName) {
		List<String> fonts = new ArrayList<>();
		Set<String> unique = new LinkedHashSet<>();
		Set<String> seenCfgs = new HashSet<>();
		List<File> searchDirs = new ArrayList<>();
		File entry = new File(dir == null ? "" : dir, cfgName == null ? "timidity.cfg" : cfgName);
		collectFonts(entry, unique, seenCfgs, searchDirs, 0);
		fonts.addAll(unique);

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
			} else {
				Log.w(TAG, "FluidSynth rejected soundfont " + font);
			}
		}
		if (accepted == 0) {
			Log.w(TAG, "no usable soundfont in " + entry);
		}
		return accepted;
	}

	private void collectFonts(File cfg, Set<String> out, Set<String> seenCfgs,
							  List<File> searchDirs, int depth) {
		if (cfg == null || depth > MAX_CFG_DEPTH || !cfg.isFile()) return;
		String canon;
		try {
			canon = cfg.getCanonicalPath();
		} catch (Exception e) {
			canon = cfg.getAbsolutePath();
		}
		if (!seenCfgs.add(canon)) return;

		String text = readText(cfg);
		if (text == null) return;
		File base = cfg.getParentFile();
		for (String raw : text.split("\r?\n")) {
			String line = raw;
			int hash = line.indexOf('#');
			if (hash >= 0) line = line.substring(0, hash);
			String[] tok = tokenize(line);
			if (tok.length < 2) continue;
			if ("dir".equals(tok[0])) {
				File d = resolve(base, tok[1], searchDirs);
				if (d != null && d.isDirectory()) searchDirs.add(d);
				continue;
			}
			int at = isNumber(tok[0]) ? 1 : 0;
			if (at + 1 >= tok.length) continue;
			String directive = tok[at];
			if ("%font".equals(directive) || "soundfont".equals(directive)) {
				File resolved = resolve(base, tok[at + 1], searchDirs);
				if (resolved != null) out.add(resolved.getAbsolutePath());
			} else if ("source".equals(directive) || "trysource".equals(directive)) {
				collectFonts(resolve(base, tok[at + 1], searchDirs), out, seenCfgs, searchDirs, depth + 1);
			}
		}
	}

	private static File resolve(File base, String name, List<File> searchDirs) {
		if (name == null || name.isEmpty()) return null;
		if (name.startsWith("/")) return new File(name);
		if (base != null) {
			File f = new File(base, name);
			if (f.exists()) return f;
		}
		if (searchDirs != null) {
			for (int i = searchDirs.size() - 1; i >= 0; i--) {
				File f = new File(searchDirs.get(i), name);
				if (f.exists()) return f;
			}
		}
		return base == null ? new File(name) : new File(base, name);
	}

	private static boolean isNumber(String s) {
		if (s.isEmpty()) return false;
		for (int i = 0; i < s.length(); i++) {
			if (!Character.isDigit(s.charAt(i))) return false;
		}
		return true;
	}

	private static String[] tokenize(String line) {
		List<String> out = new ArrayList<>();
		StringBuilder cur = new StringBuilder();
		char quote = 0;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (quote != 0) {
				if (c == quote) quote = 0;
				else cur.append(c);
			} else if (c == '"' || c == '\'') {
				quote = c;
			} else if (Character.isWhitespace(c)) {
				if (cur.length() > 0) {
					out.add(cur.toString());
					cur.setLength(0);
				}
			} else {
				cur.append(c);
			}
		}
		if (cur.length() > 0) out.add(cur.toString());
		return out.toArray(new String[0]);
	}

	private static String readText(File f) {
		InputStream in = null;
		try {
			in = new FileInputStream(f);
			ByteArrayOutputStream bos = new ByteArrayOutputStream();
			byte[] buf = new byte[8192];
			int n;
			while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
			return com.xperia64.timidityae.util.TextDecoder.decode(bos.toByteArray(), 0, bos.size());
		} catch (Exception e) {
			Log.w(TAG, "cannot read " + f, e);
			return null;
		} finally {
			try {
				if (in != null) in.close();
			} catch (Exception ignored) {
			}
		}
	}

	@Override
	public int play(String song) {
		long h = handle;
		if (h == 0) {
			Log.e(TAG, "play() before a successful init()");
			return -1;
		}
		stopLiveAudioPump();
		if (FluidSynthJNI.nativePlayerOpen(h, song, 0) != 0) {
			Log.e(TAG, "cannot open " + song);
			return -1;
		}
		if (FluidSynthJNI.nativePlayerStart(h) != 0) {
			Log.e(TAG, "player refused to start for " + song);
			return -1;
		}
		totalTicks = 0;
		bpm = 120;
		baseBpm = 120;
		division = 480;
		tempoFactor = 1.0;
		transpose = 0;
		for (int i = 0; i < channelVolume.length; i++) channelVolume[i] = 100;
		JNIHandler.initSeekBar(1);
		stopping = false;
		renderLoop(h);
		if (liveMidiActive && handle != 0) {
			startLiveAudioPump();
		}
		return 0;
	}

	private void renderLoop(long h) {
		short[] block = new short[BLOCK_FRAMES * 2];
		int maxTailBlocks = Math.max(24, (int) Math.ceil(MAX_TAIL_SECONDS * sampleRate / BLOCK_FRAMES));
		int quietBlocks = 0;
		int tailBlocks = 0;
		int pollCounter = 0;

		while (!stopping && handle == h) {
			if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED) {
				sleep(20);
				continue;
			}
			int frames = FluidSynthJNI.nativeRender(h, block, BLOCK_FRAMES);
			if (frames <= 0) {
				Log.e(TAG, "render failed, stopping");
				break;
			}
			JNIHandler.outputS16(block, frames);

			if (totalTicks == 0) {
				int total = FluidSynthJNI.nativePlayerTotalTicks(h);
				if (total > 0) {
					totalTicks = total;
					int b = FluidSynthJNI.nativePlayerBpm(h);
					if (b > 0) {
						bpm = b;
						baseBpm = b;
						JNIHandler.updateTempo(60000000 / b, 100);
						JNIHandler.updateKey(transpose);
					}
					int d = FluidSynthJNI.nativePlayerDivision(h);
					if (d > 0) division = d;
					JNIHandler.initSeekBar(Math.max(1, tickToSeconds(totalTicks)));
					Log.i(TAG, "player: ticks " + totalTicks + ", bpm " + bpm + ", division "
							+ division + ", length " + tickToSeconds(totalTicks) + " s");
				}
			}

			int status = FluidSynthJNI.nativePlayerStatus(h);
			if (status == FluidSynthJNI.PLAYER_DONE || status == FluidSynthJNI.PLAYER_STOPPED
					|| status < 0) {
				tailBlocks++;
				int peak = peakAbs(block, frames * 2);
				int activeVoices = FluidSynthJNI.nativeGetActiveVoiceCount(h);
				if (activeVoices == 0 && peak <= TAIL_SILENCE_PEAK) {
					if (++quietBlocks >= 4) break;
				} else {
					quietBlocks = 0;
				}
				if (tailBlocks >= maxTailBlocks) break;
			} else {
				tailBlocks = 0;
				quietBlocks = 0;
				int curVoices = (++pollCounter % 2 == 0)
						? FluidSynthJNI.nativeGetActiveVoiceCount(h) : JNIHandler.voice;
				JNIHandler.updateSeekBar(tickToSeconds(FluidSynthJNI.nativePlayerCurrentTick(h)), curVoices);
			}
		}
		if (totalTicks > 0 && !stopping) {
			JNIHandler.updateSeekBar(tickToSeconds(totalTicks), 0);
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

	private int tickToSeconds(int ticks) {
		return (int) (tickToMs(ticks) / 1000L);
	}

	private long tickToMs(int ticks) {
		if (ticks <= 0) return 0L;
		int b = bpm > 0 ? bpm : 120;
		int d = division > 0 ? division : 480;
		return (long) ticks * 60000L / ((long) b * d);
	}

	@Override
	public long getPlaybackTimeMs() {
		long h = handle;
		if (h == 0) return -1L;
		int ticks = FluidSynthJNI.nativePlayerCurrentTick(h);
		if (ticks < 0) return -1L;
		long rawMs = tickToMs(ticks);
		// Compensate for ~100ms AudioTrack buffer latency so visual hit aligns with speaker.
		return Math.max(0L, rawMs - 90L);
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
		long h = handle;
		if (h != 0) {
			FluidSynthJNI.nativePlayerStop(h);
			FluidSynthJNI.nativeAllNotesOff(h, -1);
		}
	}

	@Override
	public void pause() {
		// AudioTrack pause/resume is owned by JNIHandler; renderLoop parks while PAUSED.
	}

	@Override
	public void seekTo(int time) {
		long h = handle;
		if (h == 0 || totalTicks <= 0) return;
		int duration = Math.max(1, tickToSeconds(totalTicks));
		int clamped = Math.max(0, Math.min(duration, time));
		int ticks = (int) ((long) clamped * totalTicks / duration);
		FluidSynthJNI.nativePlayerSeek(h, ticks);
		JNIHandler.flushTrack();
		JNIHandler.updateSeekBar(tickToSeconds(ticks), FluidSynthJNI.nativeGetActiveVoiceCount(h));
	}

	@Override
	public boolean isActive() {
		return handle != 0;
	}

	@Override
	public void changeTempo(int steps) {
		long h = handle;
		if (steps == 0 || h == 0) return;
		double next = tempoFactor * Math.pow(2.0, steps / 24.0);
		if (next < 0.25) next = 0.25;
		if (next > 4.0) next = 4.0;
		tempoFactor = next;
		// Preserve all in-song MIDI Set Tempo events by scaling relative factor.
		FluidSynthJNI.nativePlayerSetTempoFactor(h, next);
		int curBpm = FluidSynthJNI.nativePlayerBpm(h);
		int refBpm = curBpm > 0 ? curBpm : Math.max(1, baseBpm);
		JNIHandler.updateTempo(60000000 / refBpm, (int) Math.round(next * 100.0));
		Log.i(TAG, "tempo: " + steps + " steps -> factor " + String.format("%.3f", next)
				+ " (" + Math.round(next * 100.0) + "%)");
	}

	@Override
	public void shiftKey(int semitones) {
		long h = handle;
		if (semitones == 0 || h == 0) return;
		int next = transpose + semitones;
		if (next < -24) next = -24;
		if (next > 24) next = 24;
		transpose = next;
		FluidSynthJNI.nativeSynthSetTranspose(h, next);
		JNIHandler.updateKey(next);
		Log.i(TAG, "transpose: " + next + " semitones");
	}

	@Override
	public void setChannelVolume(int channel, int volume) {
		long h = handle;
		if (h == 0) return;
		int ch = channel & 0xF;
		boolean lockOverride = (channel & Constants.jni_tim_holdmask) != 0;
		boolean unlockOverride = (channel & Constants.jni_tim_unholdmask) != 0;
		int vol = Math.max(0, Math.min(127, volume));
		channelVolume[ch] = vol;
		if (unlockOverride) {
			FluidSynthJNI.nativeSetChannelVolumeOverride(h, ch, vol, 0);
		} else if (lockOverride) {
			FluidSynthJNI.nativeSetChannelVolumeOverride(h, ch, vol, 1);
		} else {
			FluidSynthJNI.nativeControlChange(h, ch, 7, vol);
		}
	}

	@Override
	public void setChannelMute(int channel, boolean mute) {
		long h = handle;
		if (h == 0) return;
		FluidSynthJNI.nativeSetChannelMute(h, channel & 0xF, mute ? 1 : 0);
	}

	@Override
	public void clearChannelMutes() {
		long h = handle;
		if (h == 0) return;
		FluidSynthJNI.nativeClearChannelMutes(h);
	}

	@Override
	public void setChannelProgram(int channel, int program) {
		long h = handle;
		if (h == 0) return;
		int ch = channel & 0xF;
		boolean lockOverride = (channel & Constants.jni_tim_holdmask) != 0;
		boolean unlockOverride = (channel & Constants.jni_tim_unholdmask) != 0;
		if (unlockOverride) {
			FluidSynthJNI.nativeSetChannelProgramOverride(h, ch, program, 0);
		} else if (lockOverride) {
			FluidSynthJNI.nativeSetChannelProgramOverride(h, ch, program, 1);
		} else {
			FluidSynthJNI.nativeProgramChange(h, ch, program);
		}
	}

	@Override
	public void setResample(int index) {
		// FluidSynth uses fixed internal 4th-order interpolation.
	}

	@Override
	public void getChannelActivity(int[] out) {
		long h = handle;
		if (h == 0 || out == null) return;
		FluidSynthJNI.nativeGetChannelActivity(h, out);
	}

	@Override
	public void getActiveNotes(int[] out) {
		long h = handle;
		if (h == 0 || out == null) return;
		FluidSynthJNI.nativeGetActiveNotes(h, out);
	}

	@Override
	public void setLiveMidiActive(boolean active) {
		liveMidiActive = active;
		if (active && handle != 0 && !JNIHandler.isActive()) {
			startLiveAudioPump();
		} else if (!active) {
			stopLiveAudioPump();
		}
	}

	private synchronized void startLiveAudioPump() {
		if (liveAudioThread != null && liveAudioThread.isAlive()) return;
		final long h = handle;
		if (h == 0) return;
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
					while (liveMidiActive && handle == h && !JNIHandler.isActive()) {
						int frames = FluidSynthJNI.nativeRender(h, block, LIVE_BLOCK_FRAMES);
						if (frames <= 0) break;
						track.write(block, 0, frames * 2);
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
		Thread t = liveAudioThread;
		liveAudioThread = null;
		if (t != null && t.isAlive()) {
			t.interrupt();
			try {
				t.join(500);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
	}

	@Override
	public void feedLiveMidi(int status, int data1, int data2) {
		long h = handle;
		if (h == 0) return;
		if (liveMidiActive && !JNIHandler.isActive()) {
			startLiveAudioPump();
		}
		int type = status & 0xF0;
		int ch = status & 0x0F;
		switch (type) {
			case 0x90:
				if (data2 > 0) FluidSynthJNI.nativeNoteOn(h, ch, data1, data2);
				else FluidSynthJNI.nativeNoteOff(h, ch, data1);
				break;
			case 0x80:
				FluidSynthJNI.nativeNoteOff(h, ch, data1);
				break;
			case 0xB0:
				FluidSynthJNI.nativeControlChange(h, ch, data1, data2);
				break;
			case 0xC0:
				FluidSynthJNI.nativeProgramChange(h, ch, data1);
				break;
			case 0xE0:
				FluidSynthJNI.nativePitchBend(h, ch, (data1 & 0x7F) | ((data2 & 0x7F) << 7));
				break;
			default:
				break;
		}
	}

	public void release() {
		stopLiveAudioPump();
		long h;
		synchronized (lock) {
			h = handle;
			handle = 0;
		}
		if (h != 0) {
			FluidSynthJNI.nativePlayerClose(h);
			FluidSynthJNI.nativeDelete(h);
		}
	}
}
