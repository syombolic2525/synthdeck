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
}
