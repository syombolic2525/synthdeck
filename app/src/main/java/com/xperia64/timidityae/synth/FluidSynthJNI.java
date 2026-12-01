/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.synth;

import android.util.Log;

/**
 * Thin bindings to {@code libfluidsynth_jni.so} (FluidSynth 2.6.3, LGPL-2.1).
 *
 * <p>The native side has no audio device of its own: {@link #nativeRender} fills
 * interleaved 16-bit frames and the Java layer owns the AudioTrack, exactly like
 * the TiMidity++ callback path. That call also advances {@code fluid_player},
 * so the same loop drives playback.</p>
 *
 * <p>Every method is a no-op or returns an error when the library is missing,
 * which is what keeps a build without the module usable.</p>
 */
final class FluidSynthJNI {

	private static final String TAG = "FluidSynthJNI";

	/** fluid_player status values (include/fluidsynth/midi.h). */
	static final int PLAYER_READY = 0;
	static final int PLAYER_PLAYING = 1;
	static final int PLAYER_STOPPED = 2;
	static final int PLAYER_DONE = 3;

	private static Boolean loaded;

	private FluidSynthJNI() {
	}

	/** @return true when the native module is present in this APK. */
	static synchronized boolean isLoaded() {
		if (loaded == null) {
			try {
				System.loadLibrary("fluidsynth_jni");
				loaded = Boolean.TRUE;
			} catch (Throwable t) {
				Log.i(TAG, "libfluidsynth_jni is not available: " + t);
				loaded = Boolean.FALSE;
			}
		}
		return loaded;
	}

	static native String nativeVersion();

	/**
	 * @param blockBankSelect 1 to ignore the MIDI bank-select bytes and keep
	 *                        the default bank resolution (a config that only
	 *                        lists {@code soundfont} files), 0 when the GUS
	 *                        element table drives bank selection instead.
	 */
	static native long nativeCreate(int rate, int gainPermille, int blockBankSelect);

	/**
	 * Installs the GUS element table. Both arrays are flat records of four
	 * ints: melodic {toneBank, program, sfBank, sfPreset} and drum
	 * {drumset, note, sfBank, sfPreset}. Passing empty arrays leaves the
	 * default FluidSynth program handling in place.
	 */
	static native void nativeSetGusMap(long handle, int[] melodic, int[] drums);

	static native void nativeDelete(long handle);

	/** @return the FluidSynth soundfont id, or -1 on failure. */
	static native int nativeLoadSoundfont(long handle, String path, int resetPresets);

	static native int nativeProgramSelect(long handle, int chan, int sfont, int bank, int preset);

	static native void nativeSetGain(long handle, int permille);

	static native void nativeNoteOn(long handle, int chan, int key, int vel);

	static native void nativeNoteOff(long handle, int chan, int key);

	static native void nativeControlChange(long handle, int chan, int cc, int value);

	static native void nativePitchBend(long handle, int chan, int value);

	/** Pass -1 to release every channel. */
	static native void nativeAllNotesOff(long handle, int chan);

	/** Fills {@code out} with 16-bit interleaved stereo; 0 on failure. */
	static native int nativeRender(long handle, short[] out, int frames);

	/** Parses a .mid/.kar; {@code loop} is a repeat count, -1 loops forever. */
	static native int nativePlayerOpen(long handle, String path, int loop);

	static native int nativePlayerStart(long handle);

	static native int nativePlayerStatus(long handle);

	static native int nativePlayerSeek(long handle, int ticks);

	static native int nativePlayerTotalTicks(long handle);

	static native int nativePlayerCurrentTick(long handle);

	/** @return the player's current tempo in beats per minute, 0 if unknown. */
	static native int nativePlayerBpm(long handle);

	/** @return the MIDI file's ticks-per-quarter-note, 0 if unknown. */
	static native int nativePlayerDivision(long handle);

	/** Sets the playback tempo in bpm, superseding tempo events in the file. */
	static native void nativePlayerSetTempo(long handle, int bpm);

	/** Coarse tuning generator for every channel, in semitones (-24..24). */
	static native void nativeSynthSetTranspose(long handle, int semitones);

	/** Program change on the channel's current bank (no bank select). */
	static native void nativeProgramChange(long handle, int chan, int program);

	static native void nativePlayerStop(long handle);

	static native void nativePlayerClose(long handle);
}
