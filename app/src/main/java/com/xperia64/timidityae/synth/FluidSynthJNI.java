/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.synth;

import android.util.Log;

final class FluidSynthJNI {

	private static final String TAG = "FluidSynthJNI";

	static final int PLAYER_READY = 0;
	static final int PLAYER_PLAYING = 1;
	static final int PLAYER_STOPPED = 2;
	static final int PLAYER_DONE = 3;

	private static Boolean loaded;

	private FluidSynthJNI() {
	}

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

	static native long nativeCreate(int rate, int gainPermille, int blockBankSelect);

	static native void nativeConfigureDsp(long handle, int polyphony,
										  int reverbMode, int reverbLevel,
										  int chorusActive, int chorusLevelPermille);

	static native void nativeSetReverbReturn(long handle, int percent);

	static native void nativeSetInterpMethod(long handle, int method);

	/**
	 * Installs the GUS {@code %font} lookup tables (strided by {@link GusToneMap#ENTRY_STRIDE}:
	 * {@code {bank, element, sfBank, sfPreset, sfontId, amp, pan, sfKey}}).
	 */
	static native void nativeSetGusMap(long handle, int[] melodic, int[] drums);

	static native void nativeDelete(long handle);

	static native int nativeLoadSoundfont(long handle, String path, int resetPresets);

	static native int nativeLoadOverrideSoundfont(long handle, String path);

	static native int nativeProgramSelect(long handle, int chan, int sfont, int bank, int preset);

	static native void nativeSetGain(long handle, int permille);

	static native void nativeNoteOn(long handle, int chan, int key, int vel);

	static native void nativeNoteOff(long handle, int chan, int key);

	static native void nativeControlChange(long handle, int chan, int cc, int value);

	static native void nativePitchBend(long handle, int chan, int value);

	static native void nativeAllNotesOff(long handle, int chan);

	static native void nativeSetChannelMute(long handle, int chan, int mute);

	static native void nativeClearChannelMutes(long handle);

	static native void nativeSetChannelVolumeOverride(long handle, int chan, int vol, int locked);

	static native void nativeSetChannelProgramOverride(long handle, int chan, int prog, int locked);

	static native void nativeSetChannelSoundfontOverride(long handle, int chan, int sfontId, int bank, int preset, int amp, int pan);

	static native void nativeSetChannelDrumOverrideMap(long handle, int chan, int[] map);

	static native void nativeGetChannelState(long handle, int[] progs, int[] banks, int[] vols, int[] drums);

	static native int nativeRender(long handle, short[] out, int frames);

	static native int nativeRenderFloat(long handle, float[] out, int frames);

	static native int nativeGetActiveVoiceCount(long handle);

	static native void nativeGetChannelActivity(long handle, int[] out);

	static native void nativeGetActiveNotes(long handle, int[] out);

	static native int nativePlayerOpen(long handle, String path, int loop);

	static native int nativePlayerStart(long handle);

	static native int nativePlayerStatus(long handle);

	static native int nativePlayerSeek(long handle, int ticks);

	static native int nativePlayerTotalTicks(long handle);

	static native int nativePlayerCurrentTick(long handle);

	static native int nativePlayerBpm(long handle);

	static native int nativePlayerDivision(long handle);

	static native long nativePlayerTickToMs(long handle, int ticks);

	static native int nativePlayerMsToTick(long handle, long ms);

	static native void nativePlayerSetTempo(long handle, int bpm);

	static native void nativePlayerSetTempoFactor(long handle, double factor);

	static native void nativeSynthSetTranspose(long handle, int semitones);

	static native void nativeProgramChange(long handle, int chan, int program);

	static native void nativePlayerStop(long handle);

	static native void nativePlayerClose(long handle);
}
