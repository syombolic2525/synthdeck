/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.synth;

import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.util.Constants;

/**
 * Thin adapter over the existing {@link JNIHandler} static surface. It adds no
 * behaviour of its own: the point of the class is to have one object that
 * exposes the engine behind the {@link SynthesisEngine} contract.
 */
public final class TimiditySynthesisEngine implements SynthesisEngine {

	@Override
	public String id() {
		return EngineManager.ID_TIMIDITY;
	}

	@Override
	public String displayName() {
		return "TiMidity++";
	}

	@Override
	public boolean isAvailable() {
		return true;
	}

	@Override
	public boolean supportsLiveMidi() {
		// Live MIDI lands in 5B-1; TiMidity++ itself has no note-on entry point.
		return false;
	}

	@Override
	public boolean supportsSoundFonts() {
		return true;
	}

	@Override
	public int init(String path, String file, int mono, int resamp, int buffer, int rate,
					boolean preserveSilence, boolean reloading, boolean freeInsts,
					int verbosity, int maxVoice) {
		return JNIHandler.init(path, file, mono, resamp, buffer, rate, preserveSilence,
				reloading, freeInsts, verbosity, maxVoice);
	}

	@Override
	public int play(String song) {
		return JNIHandler.play(song);
	}

	@Override
	public void stop() {
		JNIHandler.stop();
	}

	@Override
	public void pause() {
		JNIHandler.pause();
	}

	@Override
	public void seekTo(int time) {
		JNIHandler.seekTo(time);
	}

	@Override
	public boolean isActive() {
		return JNIHandler.isActive();
	}

	@Override
	public void changeTempo(int deltaBpm) {
		if (deltaBpm == 0) return;
		JNIHandler.controlTimidityNative(
				deltaBpm > 0 ? Constants.jni_tim_speedup : Constants.jni_tim_speeddown,
				Math.abs(deltaBpm));
	}

	@Override
	public void shiftKey(int semitones) {
		if (semitones == 0) return;
		JNIHandler.controlTimidityNative(
				semitones > 0 ? Constants.jni_tim_keyup : Constants.jni_tim_keydown, semitones);
	}

	@Override
	public void setChannelProgram(int channel, int program) {
		JNIHandler.setChannelTimidityNative(channel, program);
	}

	@Override
	public boolean setChannelExternalInstrument(int channel, int kind, String path, boolean isDrum,
	                                            int sfBank, int sfPreset, int sfKey,
	                                            int amp, int pan, int note) {
		if (path == null || path.isEmpty() || kind <= 0) return false;
		JNIHandler.setChannelExternalTimidityNative(channel, kind, path, isDrum ? 1 : 0,
				sfBank, sfPreset, sfKey, amp, pan, note);
		return true;
	}

	@Override
	public boolean setChannelExternalDrumKit(int channel, int[] keys, int[] kinds, String[] paths,
	                                         int[] sfBanks, int[] sfPresets, int[] sfKeys,
	                                         int[] amps, int[] pans, int[] notes) {
		if (keys == null || keys.length == 0
				|| kinds == null || paths == null || sfBanks == null || sfPresets == null
				|| sfKeys == null || amps == null || pans == null || notes == null
				|| kinds.length < keys.length || paths.length < keys.length
				|| sfBanks.length < keys.length || sfPresets.length < keys.length
				|| sfKeys.length < keys.length || amps.length < keys.length
				|| pans.length < keys.length || notes.length < keys.length) return false;
		JNIHandler.setChannelExternalDrumTimidityNative(channel, keys, kinds, paths,
				sfBanks, sfPresets, sfKeys, amps, pans, notes);
		return true;
	}

	@Override
	public void setChannelVolume(int channel, int volume) {
		JNIHandler.setChannelVolumeTimidityNative(channel, volume);
	}

	@Override
	public void setChannelMute(int channel, boolean mute) {
		JNIHandler.setChannelMuteTimidityNative(channel, mute ? 1 : 0);
	}

	@Override
	public void clearChannelMutes() {
		JNIHandler.clearChannelMutesTimidityNative();
	}

	@Override
	public void setResample(int index) {
		JNIHandler.setResampleTimidityNative(index);
	}
}
