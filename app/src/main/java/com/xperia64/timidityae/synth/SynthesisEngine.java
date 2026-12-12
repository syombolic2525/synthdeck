/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.synth;

/**
 * Engine-agnostic view of a software MIDI synthesizer (master plan 5B).
 *
 * <p>TiMidity++ is the only implementation today; the seam exists so the
 * FluidSynth backend can be added without touching callers. Methods mirror
 * the transport subset of {@code JNIHandler} exactly, so a caller can migrate
 * one call site at a time instead of in a single risky rewrite.</p>
 */
public interface SynthesisEngine {

	/** Stable id used as the {@code synthEngine} preference value. */
	String id();

	/** Name shown in settings. */
	String displayName();

	/** False while the native backend is not built into this APK. */
	boolean isAvailable();

	/** True when the engine can drive live MIDI input (5B-1). */
	boolean supportsLiveMidi();

	/** True when the engine renders .mid/.kar and reads SoundFonts. */
	boolean supportsSoundFonts();

	int init(String path, String file, int mono, int resamp, int buffer, int rate,
			 boolean preserveSilence, boolean reloading, boolean freeInsts,
			 int verbosity, int volume);

	int play(String song);

	void stop();

	void pause();

	void seekTo(int time);

	boolean isActive();

	/**
	 * Retimes playback by {@code steps} of 2^(1/24) each, the unit the
	 * {@code jni_tim_speedup}/{@code jni_tim_speeddown} pair has always used
	 * (TiMidity++'s SPEED_CHANGE_RATE). Negative steps slow down. Engines that
	 * cannot retime a running song ignore it.
	 */
	default void changeTempo(int steps) {
	}

	/** Transposes by a signed number of semitones ({@code jni_tim_keyup/down}). */
	default void shiftKey(int semitones) {
	}

	/** Mixer program change for one 0-based channel. */
	default void setChannelProgram(int channel, int program) {
	}

	/** Live per-channel external SoundFont/GUS patch override (kind: 1=SF2/SF3, 2=GUS .pat). */
	default boolean setChannelExternalInstrument(int channel, int kind, String path, boolean isDrum,
	                                             int sfBank, int sfPreset, int sfKey,
	                                             int amp, int pan, int note) {
		return false;
	}

	/** Live per-channel multi-source drum kit override (from a .cfg drumset). */
	default boolean setChannelExternalDrumKit(int channel, int[] keys, int[] kinds, String[] paths,
	                                          int[] sfBanks, int[] sfPresets, int[] sfKeys,
	                                          int[] amps, int[] pans, int[] notes) {
		return false;
	}

	/** Mixer volume (0-127) for one 0-based channel. */
	default void setChannelVolume(int channel, int volume) {
	}

	/** Mutes one channel without losing the volume it was set to. */
	default void setChannelMute(int channel, boolean mute) {
	}

	/** Restores every muted channel. */
	default void clearChannelMutes() {
	}

	/** Resampling quality selector; only TiMidity++ has a meaningful value. */
	default void setResample(int index) {
	}

	/** Live reverb output return level trim (0..100%). */
	default void setReverbReturn(int percent) {
	}

	/**
	 * One live MIDI channel message (status byte included). Only engines that
	 * answer true from {@link #supportsLiveMidi()} need to do anything.
	 */
	default void feedLiveMidi(int status, int data1, int data2) {
	}

	/** Optional live audio pump for external USB/BT MIDI when transport is idle. */
	default void setLiveMidiActive(boolean active) {
	}

	/** Optional per-channel active voice counts for the mixer/meter UI. */
	default void getChannelActivity(int[] out) {
	}

	/** Optional 128-bit active-note mask per channel for the piano roll UI. */
	default void getActiveNotes(int[] out) {
	}

	/** Exact speaker-synced MIDI playback time in ms, or -1 if unavailable. */
	default long getPlaybackTimeMs() {
		return -1L;
	}
}
