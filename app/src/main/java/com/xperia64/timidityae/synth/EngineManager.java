/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.synth;

import android.content.Context;

import androidx.preference.PreferenceManager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Registry and fallback rules for {@link SynthesisEngine}s.
 *
 * <p>The selection is persisted under {@code synthEngine} and resolved on
 * every read, so a stale value (an engine that stopped being available, or a
 * hand-edited prefs file) degrades to TiMidity++ instead of breaking playback.
 * {@link #resolveSelection(String, List)} is pure and covered by unit tests.</p>
 */
public final class EngineManager {

	public static final String PREF_KEY = "synthEngine";
	public static final String ID_TIMIDITY = "timidity";
	public static final String ID_FLUIDSYNTH = "fluidsynth";

	private static final List<SynthesisEngine> ENGINES = Arrays.asList(
			new TimiditySynthesisEngine(), new FluidSynthSynthesisEngine());

	private EngineManager() {
	}

	public static List<SynthesisEngine> all() {
		return new ArrayList<>(ENGINES);
	}

	/** @return the engine with that id, or null for null/unknown ids. */
	public static SynthesisEngine byId(String id) {
		if (id == null) return null;
		for (SynthesisEngine e : ENGINES) {
			if (e.id().equals(id)) return e;
		}
		return null;
	}

	/**
	 * @return {@code requested} when it names an available engine, otherwise
	 * the id of the first available engine (TiMidity++ by construction).
	 */
	public static String resolveSelection(String requested, List<SynthesisEngine> engines) {
		if (engines != null) {
			for (SynthesisEngine e : engines) {
				if (e.id().equals(requested) && e.isAvailable()) return e.id();
			}
			for (SynthesisEngine e : engines) {
				if (e.isAvailable()) return e.id();
			}
		}
		return ID_TIMIDITY;
	}

	/** The engine that should handle playback for this process. */
	public static SynthesisEngine active(Context c) {
		if (c == null) {
			SynthesisEngine fallback = byId(ID_TIMIDITY);
			return fallback != null ? fallback : new TimiditySynthesisEngine();
		}
		String requested = PreferenceManager.getDefaultSharedPreferences(c)
				.getString(PREF_KEY, ID_TIMIDITY);
		SynthesisEngine e = byId(resolveSelection(requested, ENGINES));
		return e != null ? e : new TimiditySynthesisEngine();
	}
}
