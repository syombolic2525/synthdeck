/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

/**
 * Pure-Java policy helper resolving the player stage view mode across
 * user defaults, "Remember last view", MIDI vs non-MIDI backends, and stops.
 */
public final class PlayerViewPolicy {

	public static final int MODE_REMEMBER = -1;
	public static final int MODE_ART = 0;
	public static final int MODE_MIXER = 1;
	public static final int MODE_LYRICS = 2;
	public static final int MODE_METERS = 3;
	public static final int MODE_PIANO_ROLL = 4;
	public static final int MODE_SPECTRUM = 5;
	public static final int MODE_KEYBOARD = 6;
	public static final int DEFAULT_MODE = MODE_PIANO_ROLL;
	public static final int NON_MIDI_FALLBACK = MODE_SPECTRUM;

	private PlayerViewPolicy() {
	}

	/** Returns true if {@code mode} is an active concrete stage view (Lyrics, Meters, Piano Roll, FFT, Keyboard). */
	public static boolean isValidMode(int mode) {
		return mode >= MODE_LYRICS && mode <= MODE_KEYBOARD;
	}

	/**
	 * Maps legacy mode constants onto current active views: standalone Mixer (1)
	 * was merged into Meters (3); other invalid values fall back to {@link #DEFAULT_MODE}.
	 */
	public static int normalizeMode(int mode) {
		if (mode == MODE_MIXER) return MODE_METERS;
		return isValidMode(mode) ? mode : DEFAULT_MODE;
	}

	/**
	 * Parses the persisted string value of the {@code defaultPlayerView}
	 * ListPreference into a valid mode constant, migrating legacy Mixer (1) to Meters (3).
	 */
	public static int parsePreference(String raw) {
		if (raw == null) return DEFAULT_MODE;
		try {
			int value = Integer.parseInt(raw.trim());
			if (value == MODE_REMEMBER) return MODE_REMEMBER;
			if (value == MODE_MIXER) return MODE_METERS;
			if (isValidMode(value)) {
				return value;
			}
		} catch (NumberFormatException ignored) {
		}
		return DEFAULT_MODE;
	}

	/**
	 * Resolves the initial desired concrete view mode from the configured
	 * preference and the last user-selected mode.
	 */
	public static int resolveInitialMode(int defaultPref, int lastSavedMode) {
		if (defaultPref == MODE_REMEMBER) {
			return normalizeMode(lastSavedMode);
		}
		return normalizeMode(defaultPref);
	}

	/**
	 * Resolves the effective displayed mode for the current backend without
	 * mutating the caller's desired mode. Non-MIDI playback displays FFT Spectrum.
	 */
	public static int resolveEffectiveMode(int desiredMode, boolean isMidiEngine) {
		int concreteDesired = normalizeMode(desiredMode);
		if (isMidiEngine) {
			return concreteDesired;
		}
		return NON_MIDI_FALLBACK;
	}

	/**
	 * Resolves the desired mode to preserve when playback stops. Always keeps a
	 * valid {@code currentDesiredMode} (e.g. Piano Roll) instead of resetting to Art.
	 */
	public static int resolveModeOnStop(int currentDesiredMode, int defaultPref, int lastSavedMode) {
		if (currentDesiredMode == MODE_MIXER) {
			return MODE_METERS;
		}
		if (isValidMode(currentDesiredMode)) {
			return currentDesiredMode;
		}
		return resolveInitialMode(defaultPref, lastSavedMode);
	}
}
