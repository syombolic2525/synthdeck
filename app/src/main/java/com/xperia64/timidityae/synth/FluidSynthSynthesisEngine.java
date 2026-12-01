/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.synth;

import android.util.Log;

import com.xperia64.timidityae.JNIHandler;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * FluidSynth 2.6.3 backend (master plan 5B-2).
 *
 * <p>Playback is pull-based to stay symmetric with TiMidity++: the engine owns
 * no audio device, it renders interleaved 16-bit blocks and hands them to
 * {@link JNIHandler}, which owns the AudioTrack, the WAV writer used by batch
 * export, and the visualiser tap. The same call advances {@code fluid_player},
 * so there is exactly one render loop to reason about.</p>
 *
 * <p>{@link #play(String)} blocks until the song ends, matching what
 * {@code JNIHandler.loadSongTimidity()} does on the TiMidity++ path: the
 * service's queue watcher joins the play thread and needs that behaviour.</p>
 */
public final class FluidSynthSynthesisEngine implements SynthesisEngine {

	private static final String TAG = "FluidSynthEngine";

	/** Frames per render call. ~23 ms at 44.1 kHz, the same ballpark as the
	 *  TiMidity++ audio buffer, and small enough to keep seeking responsive. */
	private static final int BLOCK_FRAMES = 1024;

	/** Blocks of silence rendered after the player reports DONE so the release
	 *  tails of the last notes are not cut off. */
	private static final int TAIL_BLOCKS = 24;

	/** Guards the native handle; init() can run while a stale render loop is
	 *  still winding down after a stop. */
	private final Object lock = new Object();

	private long handle;
	private int sampleRate = 44100;
	private volatile boolean stopping;

	/** GUS element map of the active config; empty for a plain font list. */
	private GusToneMap toneMap = GusToneMap.parse(null);

	/** Tick geometry of the loaded MIDI, used for the seek bar. */
	private volatile int totalTicks;
	private volatile int bpm = 120;
	private volatile int division = 480;

	/** Tempo written in the file, restored when a song changes. */
	private volatile int baseBpm = 120;
	/** Current tempo multiplier; 1.0 plays at the file's tempo. */
	private volatile double tempoFactor = 1.0;
	/** Cumulative transposition in semitones. */
	private volatile int transpose;

	/** Volume last set by the mixer per channel, so unmute can restore it. */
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
		// The engine has note-on/note-off entry points; the MidiManager client
		// that feeds them is 5B-1 and lands separately.
		return isAvailable();
	}

	@Override
	public boolean supportsSoundFonts() {
		return true;
	}

	@Override
	public int init(String path, String file, int mono, int resamp, int buffer, int rate,
					boolean preserveSilence, boolean reloading, boolean freeInsts,
					int verbosity, int maxVoice) {
		if (!isAvailable()) return -1;
		release();
		sampleRate = rate > 0 ? rate : 44100;
		// The map decides how MIDI bank selects are resolved, and FluidSynth
		// reads synth.midi-bank-select at synth creation, so it is parsed first.
		toneMap = loadToneMap(path, file);
		synchronized (lock) {
			handle = FluidSynthJNI.nativeCreate(sampleRate, 1000, toneMap.isMapped() ? 0 : 1);
		}
		if (handle == 0) {
			Log.e(TAG, "nativeCreate failed (rate " + sampleRate + ")");
			return -1;
		}
		FluidSynthJNI.nativeSetGusMap(handle, toneMap.melodicTable(), toneMap.drumTable());
		int fonts = loadSoundfonts(path, file);
		Log.i(TAG, "init: rate " + sampleRate + ", " + fonts + " soundfont(s), fluid "
				+ FluidSynthJNI.nativeVersion());
		return fonts > 0 ? 0 : -1;
	}

	/** Parses the GUS element map of the config that drives this instance. */
	private static GusToneMap loadToneMap(String dir, String cfgName) {
		File entry = new File(dir == null ? "" : dir, cfgName == null ? "timidity.cfg" : cfgName);
		return GusToneMap.parse(entry);
	}

	/**
	 * Loads every soundfont the generated {@code timidity.cfg} references.
	 *
	 * <p>The vault writes plain {@code soundfont "<abs path>"} lines for a
	 * directly selected font and {@code source "<abs path>"} for a user's own
	 * GUS/timidity config; a sourced config names its fonts relatively, which is
	 * why the {@code %font} form is walked here too. Nothing is copied: the
	 * paths are the vault's ASCII stand-ins, and the {@code fd://N} indirection
	 * is resolved inside the JNI layer.</p>
	 *
	 * @return how many fonts FluidSynth accepted.
	 */
	private int loadSoundfonts(String dir, String cfgName) {
		Set<String> fonts = new LinkedHashSet<>();
		File entry = new File(dir == null ? "" : dir, cfgName == null ? "timidity.cfg" : cfgName);
		collectFonts(entry, fonts, 0);
		int accepted = 0;
		for (String font : fonts) {
			int id = FluidSynthJNI.nativeLoadSoundfont(handle, font, accepted == 0 ? 1 : 0);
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

	private void collectFonts(File cfg, Set<String> out, int depth) {
		if (cfg == null || depth > 2 || !cfg.isFile()) return;
		String text = readText(cfg);
		if (text == null) return;
		File base = cfg.getParentFile();
		for (String raw : text.split("\r?\n")) {
			String line = raw;
			int hash = line.indexOf('#');
			if (hash >= 0) line = line.substring(0, hash);
			String[] tok = tokenize(line);
			if (tok.length < 2) continue;
			// GUS element form: "<element> %font <file> <bank> <preset>".
			int at = isNumber(tok[0]) ? 1 : 0;
			if (at + 1 >= tok.length) continue;
			String directive = tok[at];
			if ("%font".equals(directive) || "soundfont".equals(directive)) {
				out.add(resolve(base, tok[at + 1]).getAbsolutePath());
			} else if ("source".equals(directive) || "trysource".equals(directive)) {
				collectFonts(resolve(base, tok[at + 1]), out, depth + 1);
			}
		}
	}

	/**
	 * Resolves a config entry against the config's directory. Java's
	 * {@code new File(parent, child)} concatenates even when the child is
	 * absolute, which turned the vault's
	 * {@code soundfont "/storage/emulated/0/..."} lines into
	 * {@code <cfg dir>/storage/emulated/0/...} (the exact failure mode audit C9
	 * describes for hand-built paths), so absolute entries are taken as-is.
	 */
	private static File resolve(File base, String name) {
		if (name.startsWith("/") || base == null) return new File(name);
		return new File(base, name);
	}

	private static boolean isNumber(String s) {
		if (s.isEmpty()) return false;
		for (int i = 0; i < s.length(); i++) {
			if (!Character.isDigit(s.charAt(i))) return false;
		}
		return true;
	}

	/** Splits a config line on whitespace, honouring double and single quotes. */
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
		if (handle == 0) {
			Log.e(TAG, "play() before a successful init()");
			return -1;
		}
		if (FluidSynthJNI.nativePlayerOpen(handle, song, 0) != 0) {
			Log.e(TAG, "cannot open " + song);
			return -1;
		}
		if (FluidSynthJNI.nativePlayerStart(handle) != 0) {
			Log.e(TAG, "player refused to start for " + song);
			return -1;
		}
		// fluid_player parses the file lazily, inside the first render callback,
		// so total_ticks is still 0 here. renderLoop() picks the geometry up as
		// soon as it is known and publishes the length to the seek bar then.
		totalTicks = 0;
		tempoFactor = 1.0;
		transpose = 0;
		JNIHandler.initSeekBar(1);
		stopping = false;
		renderLoop();
		return 0;
	}

	private void renderLoop() {
		short[] block = new short[BLOCK_FRAMES * 2];
		int tail = 0;
		while (!stopping) {
			if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED) {
				// The AudioTrack is paused, so a blocking write would sit in the
				// driver instead of sleeping here where a stop can interrupt it.
				sleep(20);
				continue;
			}
			int frames = FluidSynthJNI.nativeRender(handle, block, BLOCK_FRAMES);
			if (frames <= 0) {
				Log.e(TAG, "render failed, stopping");
				break;
			}
			JNIHandler.outputS16(block, frames);
			if (totalTicks == 0) {
				int total = FluidSynthJNI.nativePlayerTotalTicks(handle);
				if (total > 0) {
					totalTicks = total;
					int b = FluidSynthJNI.nativePlayerBpm(handle);
					if (b > 0) {
						bpm = b;
						baseBpm = b;
						// Feed the TiMidity++-shaped UI fields so the options dialog
						// shows the real bpm instead of the 0 it drew when only the
						// native engine updated them.
						JNIHandler.updateTempo(60000000 / b, 100);
						JNIHandler.updateKey(transpose);
					}
					int d = FluidSynthJNI.nativePlayerDivision(handle);
					if (d > 0) division = d;
					JNIHandler.initSeekBar(Math.max(1, tickToSeconds(totalTicks)));
					Log.i(TAG, "player: ticks " + totalTicks + ", bpm " + bpm + ", division "
							+ division + ", length " + tickToSeconds(totalTicks) + " s");
				}
			}
			int status = FluidSynthJNI.nativePlayerStatus(handle);
			if (status == FluidSynthJNI.PLAYER_DONE || status == FluidSynthJNI.PLAYER_STOPPED
					|| status < 0) {
				if (++tail >= TAIL_BLOCKS) break;
			} else {
				tail = 0;
				JNIHandler.updateSeekBar(tickToSeconds(FluidSynthJNI.nativePlayerCurrentTick(handle)), 0);
			}
		}
		if (totalTicks > 0 && !stopping) {
			JNIHandler.updateSeekBar(tickToSeconds(totalTicks), 0);
		}
	}

	/**
	 * Ticks to whole seconds. JNIHandler's seek-bar fields are in seconds on
	 * every non-MediaPlayer backend (PlayerFragment multiplies by 1000 only for
	 * MediaPlayer), so passing milliseconds put the readout at 16:40 for a
	 * three-minute file.
	 */
	private int tickToSeconds(int ticks) {
		int b = bpm > 0 ? bpm : 120;
		int d = division > 0 ? division : 480;
		return (int) ((long) ticks * 60L / ((long) b * d));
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
		if (handle != 0) {
			FluidSynthJNI.nativePlayerStop(handle);
			FluidSynthJNI.nativeAllNotesOff(handle, -1);
		}
	}

	@Override
	public void pause() {
		// Pausing is owned by JNIHandler: it pauses the AudioTrack and this
		// engine's render loop parks itself while the state is PAUSED.
	}

	@Override
	public void seekTo(int time) {
		if (handle == 0 || totalTicks <= 0) return;
		int duration = Math.max(1, tickToSeconds(totalTicks));
		int ticks = (int) ((long) Math.max(0, time) * totalTicks / duration);
		FluidSynthJNI.nativePlayerSeek(handle, ticks);
		JNIHandler.updateSeekBar(tickToSeconds(ticks), 0);
	}

	@Override
	public boolean isActive() {
		return handle != 0;
	}

	@Override
	public void changeTempo(int steps) {
		if (steps == 0 || handle == 0) return;
		// Same unit as TiMidity++'s RC_SPEEDUP: one step is 2^(1/24).
		double next = tempoFactor * Math.pow(2.0, steps / 24.0);
		if (next < 0.1) next = 0.1;
		if (next > 10.0) next = 10.0;
		tempoFactor = next;
		int target = Math.max(1, (int) Math.round(baseBpm * next));
		FluidSynthJNI.nativePlayerSetTempo(handle, target);
		JNIHandler.updateTempo(60000000 / Math.max(1, baseBpm), (int) Math.round(next * 100.0));
		Log.i(TAG, "tempo: " + steps + " steps -> " + target + " bpm ("
				+ Math.round(next * 100.0) + "%)");
	}

	@Override
	public void shiftKey(int semitones) {
		if (semitones == 0 || handle == 0) return;
		int next = transpose + semitones;
		if (next < -24) next = -24;
		if (next > 24) next = 24;
		transpose = next;
		FluidSynthJNI.nativeSynthSetTranspose(handle, next);
		JNIHandler.updateKey(next);
		Log.i(TAG, "transpose: " + next + " semitones");
	}

	@Override
	public void setChannelVolume(int channel, int volume) {
		if (handle == 0) return;
		int ch = channel & 0xF;
		int vol = Math.max(0, Math.min(127, volume));
		channelVolume[ch] = vol;
		FluidSynthJNI.nativeControlChange(handle, ch, 7, vol);
	}

	@Override
	public void setChannelMute(int channel, boolean mute) {
		if (handle == 0) return;
		int ch = channel & 0xF;
		FluidSynthJNI.nativeControlChange(handle, ch, 7, mute ? 0 : channelVolume[ch]);
	}

	@Override
	public void clearChannelMutes() {
		if (handle == 0) return;
		for (int ch = 0; ch < 16; ch++) {
			FluidSynthJNI.nativeControlChange(handle, ch, 7, channelVolume[ch]);
		}
	}

	@Override
	public void setChannelProgram(int channel, int program) {
		if (handle == 0) return;
		FluidSynthJNI.nativeProgramChange(handle, channel & 0xF, program);
	}

	@Override
	public void setResample(int index) {
		// FluidSynth resamples internally at one quality; the TiMidity++
		// selector has no equivalent, so this deliberately does nothing.
	}

	@Override
	public void feedLiveMidi(int status, int data1, int data2) {
		if (handle == 0) return;
		int type = status & 0xF0;
		int ch = status & 0x0F;
		switch (type) {
			case 0x90:
				if (data2 > 0) FluidSynthJNI.nativeNoteOn(handle, ch, data1, data2);
				else FluidSynthJNI.nativeNoteOff(handle, ch, data1);
				break;
			case 0x80:
				FluidSynthJNI.nativeNoteOff(handle, ch, data1);
				break;
			case 0xB0:
				FluidSynthJNI.nativeControlChange(handle, ch, data1, data2);
				break;
			case 0xC0:
				FluidSynthJNI.nativeProgramChange(handle, ch, data1);
				break;
			case 0xE0:
				FluidSynthJNI.nativePitchBend(handle, ch, ((data2 & 0x7F) << 7) | (data1 & 0x7F));
				break;
			default:
				// Poly/channel pressure have no JNI binding yet; dropping them is
				// better than misframing the next note.
				break;
		}
	}

	/** Tears the synth down; called before re-init and when the app exits. */
	public void release() {
		stopping = true;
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
