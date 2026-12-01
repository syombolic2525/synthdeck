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
			 int verbosity, int maxVoice);

	int play(String song);

	void stop();

	void pause();

	void seekTo(int time);

	boolean isActive();
}
