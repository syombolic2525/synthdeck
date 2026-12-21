package com.xperia64.timidityae.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Unit tests for {@link PlayerViewPolicy} covering preference parsing,
 * legacy Mixer -> Meters migration, "Remember last view", non-MIDI fallback
 * without clobbering desired MIDI mode, and stop/restart retention.
 */
public class PlayerViewPolicyTest {

	@Test
	public void parsePreferenceAcceptsValidModesMigratesMixerToMetersAndDefaultsInvalid() {
		assertEquals(PlayerViewPolicy.MODE_REMEMBER, PlayerViewPolicy.parsePreference("-1"));
		assertEquals(PlayerViewPolicy.MODE_PIANO_ROLL, PlayerViewPolicy.parsePreference("0"));
		// Standalone Mixer (1) was merged into Meters (3)
		assertEquals(PlayerViewPolicy.MODE_METERS, PlayerViewPolicy.parsePreference("1"));
		assertEquals(PlayerViewPolicy.MODE_LYRICS, PlayerViewPolicy.parsePreference("2"));
		assertEquals(PlayerViewPolicy.MODE_METERS, PlayerViewPolicy.parsePreference("3"));
		assertEquals(PlayerViewPolicy.MODE_PIANO_ROLL, PlayerViewPolicy.parsePreference("4"));
		assertEquals(PlayerViewPolicy.MODE_SPECTRUM, PlayerViewPolicy.parsePreference(" 5 "));
		assertEquals(PlayerViewPolicy.MODE_KEYBOARD, PlayerViewPolicy.parsePreference("6"));

		assertEquals(PlayerViewPolicy.MODE_PIANO_ROLL, PlayerViewPolicy.parsePreference(null));
		assertEquals(PlayerViewPolicy.MODE_PIANO_ROLL, PlayerViewPolicy.parsePreference(""));
		assertEquals(PlayerViewPolicy.MODE_PIANO_ROLL, PlayerViewPolicy.parsePreference("abc"));
		assertEquals(PlayerViewPolicy.MODE_PIANO_ROLL, PlayerViewPolicy.parsePreference("-2"));
		assertEquals(PlayerViewPolicy.MODE_PIANO_ROLL, PlayerViewPolicy.parsePreference("7"));
	}

	@Test
	public void isValidModeMatchesActiveFiveViewsOnly() {
		assertFalse(PlayerViewPolicy.isValidMode(PlayerViewPolicy.MODE_REMEMBER));
		assertFalse(PlayerViewPolicy.isValidMode(PlayerViewPolicy.MODE_ART));
		assertFalse(PlayerViewPolicy.isValidMode(PlayerViewPolicy.MODE_MIXER));
		assertFalse(PlayerViewPolicy.isValidMode(-2));
		assertFalse(PlayerViewPolicy.isValidMode(7));
		for (int m = PlayerViewPolicy.MODE_LYRICS; m <= PlayerViewPolicy.MODE_KEYBOARD; m++) {
			assertTrue(PlayerViewPolicy.isValidMode(m));
		}
	}

	@Test
	public void resolveInitialModeRespectsExplicitDefaultRememberAndLegacyMixer() {
		assertEquals(PlayerViewPolicy.MODE_PIANO_ROLL,
				PlayerViewPolicy.resolveInitialMode(PlayerViewPolicy.MODE_PIANO_ROLL, PlayerViewPolicy.MODE_METERS));
		assertEquals(PlayerViewPolicy.MODE_METERS,
				PlayerViewPolicy.resolveInitialMode(PlayerViewPolicy.MODE_MIXER, PlayerViewPolicy.MODE_PIANO_ROLL));

		// Remember last view migrates legacy Mixer to Meters and falls back invalid/Art to Piano Roll
		assertEquals(PlayerViewPolicy.MODE_METERS,
				PlayerViewPolicy.resolveInitialMode(PlayerViewPolicy.MODE_REMEMBER, PlayerViewPolicy.MODE_MIXER));
		assertEquals(PlayerViewPolicy.MODE_PIANO_ROLL,
				PlayerViewPolicy.resolveInitialMode(PlayerViewPolicy.MODE_REMEMBER, PlayerViewPolicy.MODE_PIANO_ROLL));
		assertEquals(PlayerViewPolicy.MODE_SPECTRUM,
				PlayerViewPolicy.resolveInitialMode(PlayerViewPolicy.MODE_REMEMBER, PlayerViewPolicy.MODE_SPECTRUM));
		assertEquals(PlayerViewPolicy.MODE_PIANO_ROLL,
				PlayerViewPolicy.resolveInitialMode(PlayerViewPolicy.MODE_REMEMBER, PlayerViewPolicy.MODE_ART));
		assertEquals(PlayerViewPolicy.MODE_PIANO_ROLL,
				PlayerViewPolicy.resolveInitialMode(PlayerViewPolicy.MODE_REMEMBER, PlayerViewPolicy.MODE_REMEMBER));
		assertEquals(PlayerViewPolicy.MODE_PIANO_ROLL,
				PlayerViewPolicy.resolveInitialMode(PlayerViewPolicy.MODE_REMEMBER, 99));

		assertEquals(PlayerViewPolicy.MODE_PIANO_ROLL,
				PlayerViewPolicy.resolveInitialMode(99, PlayerViewPolicy.MODE_METERS));
	}

	@Test
	public void nonMidiFallbackDoesNotClobberDesiredMidiModeAndMidiReturnRestoresIt() {
		final int desired = PlayerViewPolicy.MODE_PIANO_ROLL;

		int duringMp3 = PlayerViewPolicy.resolveEffectiveMode(desired, false);
		assertEquals(PlayerViewPolicy.MODE_SPECTRUM, duringMp3);

		assertEquals(PlayerViewPolicy.MODE_SPECTRUM,
				PlayerViewPolicy.resolveEffectiveMode(PlayerViewPolicy.MODE_SPECTRUM, false));
		assertEquals(PlayerViewPolicy.MODE_SPECTRUM,
				PlayerViewPolicy.resolveEffectiveMode(PlayerViewPolicy.MODE_MIXER, false));
		assertEquals(PlayerViewPolicy.MODE_SPECTRUM,
				PlayerViewPolicy.resolveEffectiveMode(PlayerViewPolicy.MODE_LYRICS, false));
		assertEquals(PlayerViewPolicy.MODE_SPECTRUM,
				PlayerViewPolicy.resolveEffectiveMode(PlayerViewPolicy.MODE_METERS, false));

		assertEquals(PlayerViewPolicy.MODE_METERS,
				PlayerViewPolicy.resolveEffectiveMode(PlayerViewPolicy.MODE_MIXER, true));
		int backToMidi = PlayerViewPolicy.resolveEffectiveMode(desired, true);
		assertEquals(PlayerViewPolicy.MODE_PIANO_ROLL, backToMidi);
	}

	@Test
	public void resolveModeOnStopPreservesDesiredModeAndMigratesLegacyMixer() {
		assertEquals(PlayerViewPolicy.MODE_PIANO_ROLL,
				PlayerViewPolicy.resolveModeOnStop(
						PlayerViewPolicy.MODE_PIANO_ROLL,
						PlayerViewPolicy.MODE_METERS,
						PlayerViewPolicy.MODE_METERS));
		assertEquals(PlayerViewPolicy.MODE_METERS,
				PlayerViewPolicy.resolveModeOnStop(
						PlayerViewPolicy.MODE_MIXER,
						PlayerViewPolicy.MODE_REMEMBER,
						PlayerViewPolicy.MODE_PIANO_ROLL));

		assertEquals(PlayerViewPolicy.MODE_PIANO_ROLL,
				PlayerViewPolicy.resolveModeOnStop(
						PlayerViewPolicy.MODE_REMEMBER,
						PlayerViewPolicy.MODE_REMEMBER,
						PlayerViewPolicy.MODE_PIANO_ROLL));
		assertEquals(PlayerViewPolicy.MODE_METERS,
				PlayerViewPolicy.resolveModeOnStop(
						-99,
						PlayerViewPolicy.MODE_METERS,
						PlayerViewPolicy.MODE_LYRICS));
	}
}
