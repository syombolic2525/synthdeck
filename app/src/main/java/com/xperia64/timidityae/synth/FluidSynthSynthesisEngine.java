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
 * Placeholder for the FluidSynth backend (master plan 5B-2).
 *
 * <p>Deliberately inert: {@link #isAvailable()} is false so nothing can select
 * it, and the transport calls fail closed instead of pretending to render.
 * The native build hook lives in {@code jni/fluidsynth} (see its README);
 * when the drop-in sources are present the CMake flag
 * {@code TIMIDITY_HAVE_FLUIDSYNTH} is defined and this class is the only Java
 * file that needs to change.</p>
 */
public final class FluidSynthSynthesisEngine implements SynthesisEngine {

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
		return false;
	}

	@Override
	public boolean supportsLiveMidi() {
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
		return -1;
	}

	@Override
	public int play(String song) {
		return -1;
	}

	@Override
	public void stop() {
	}

	@Override
	public void pause() {
	}

	@Override
	public void seekTo(int time) {
	}

	@Override
	public boolean isActive() {
		return false;
	}
}
