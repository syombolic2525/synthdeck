/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui;

import com.xperia64.timidityae.synth.MidiNoteTimeline;
import com.xperia64.timidityae.synth.MidiPartScore;

import java.util.function.Supplier;

/**
 * Thread-safe single-entry cache shared between {@link com.xperia64.timidityae.gui.fragments.PianoRollFragment}
 * and {@link MidiPartLanes}, keyed by {@code (path, trim)}.
 */
public final class MidiScoreCache {
	private static String cachedPath;
	private static int cachedTrim;
	private static MidiNoteTimeline cachedTimeline;
	private static MidiPartScore cachedPartScore;
	private static int clearGeneration;

	private MidiScoreCache() {}

	public static synchronized int generation() {
		return clearGeneration;
	}

	public static synchronized MidiNoteTimeline getCached(String path, int trim) {
		if (path == null || path.isEmpty()) return null;
		if (cachedTimeline != null && path.equals(cachedPath) && trim == cachedTrim) {
			return cachedTimeline;
		}
		return null;
	}

	public static synchronized void put(String path, int trim, MidiNoteTimeline timeline) {
		if (path == null || path.isEmpty() || timeline == null) return;
		if (!path.equals(cachedPath) || trim != cachedTrim) {
			cachedPartScore = null;
			cachedPath = path;
			cachedTrim = trim;
		}
		cachedTimeline = timeline;
	}

	public static MidiNoteTimeline getOrParse(String path, int trim, Supplier<MidiNoteTimeline> parser) {
		if (path == null || path.isEmpty()) return null;
		MidiNoteTimeline hit = getCached(path, trim);
		if (hit != null) return hit;
		if (parser == null) return null;
		int gen = generation();
		MidiNoteTimeline parsed = parser.get();
		if (parsed != null) {
			putIfCurrent(gen, path, trim, parsed);
		}
		return parsed;
	}

	static synchronized void putIfCurrent(int gen, String path, int trim, MidiNoteTimeline timeline) {
		if (gen != clearGeneration) return;
		put(path, trim, timeline);
	}

	static synchronized MidiPartScore getCachedPartScore(String path, int trim) {
		if (path == null || path.isEmpty()) return null;
		if (cachedPartScore != null && path.equals(cachedPath) && trim == cachedTrim) {
			return cachedPartScore;
		}
		return null;
	}

	static synchronized void putPartScore(String path, int trim, MidiPartScore score) {
		if (path == null || path.isEmpty() || score == null) return;
		if (!path.equals(cachedPath) || trim != cachedTrim) {
			cachedTimeline = null;
			cachedPath = path;
			cachedTrim = trim;
		}
		cachedPartScore = score;
	}

	static synchronized void putPartScoreIfCurrent(int gen, String path, int trim, MidiPartScore score) {
		if (gen != clearGeneration) return;
		putPartScore(path, trim, score);
	}

	public static synchronized void clear() {
		clearGeneration++;
		cachedPath = null;
		cachedTrim = 0;
		cachedTimeline = null;
		cachedPartScore = null;
	}
}
