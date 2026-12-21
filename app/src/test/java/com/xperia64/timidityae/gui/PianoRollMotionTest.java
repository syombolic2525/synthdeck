package com.xperia64.timidityae.gui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.xperia64.timidityae.JNIHandler;

import org.junit.Test;

public class PianoRollMotionTest {
	@Test
	public void glideRibbonFollowsPitchLanesWithLimitsForSmallAndLargeViews() {
		assertEquals(1.5f, PianoRollView.glideRibbonWidth(1f, false, 3f), 0.001f);
		assertEquals(6.72f, PianoRollView.glideRibbonWidth(12f, false, 3f), 0.001f);
		assertEquals(7.616f, PianoRollView.glideRibbonWidth(20f, true, 3f), 0.001f);
		assertEquals(6.5f, PianoRollView.glideRibbonWidth(80f, true, 2f), 0.001f);
	}

	@Test
	public void continuousKeyCenterInterpolatesSmoothlyAcrossSemitones() {
		float c4 = PianoRollView.continuousKeyCenterUnit(60f);
		float cs4 = PianoRollView.continuousKeyCenterUnit(61f);
		float d4 = PianoRollView.continuousKeyCenterUnit(62f);
		float mid = PianoRollView.continuousKeyCenterUnit(60.5f);
		assertTrue(c4 < cs4 && cs4 < d4);
		assertEquals((c4 + cs4) * 0.5f, mid, 0.0001f);
		assertEquals(PianoRollView.continuousKeyCenterUnit(PianoRollView.NOTE_LOW),
				PianoRollView.continuousKeyCenterUnit(0f), 0.0001f);
		assertEquals(PianoRollView.continuousKeyCenterUnit(PianoRollView.NOTE_HIGH),
				PianoRollView.continuousKeyCenterUnit(127f), 0.0001f);
	}

	@Test
	public void vibratoIsZeroWithoutModulationAndSubtleAtMax() {
		assertEquals(0f, PianoRollView.vibratoSemis(0, 200, 0), 0.0001f);
		assertEquals(0f, PianoRollView.vibratoSemis(127, 0, 0), 0.0001f);
		float maxAbs = 0f;
		for (int t = 0; t <= 400; t += 5) {
			float v = Math.abs(PianoRollView.vibratoSemis(127, t, 0));
			if (v > maxAbs) maxAbs = v;
		}
		assertTrue(maxAbs > 0.20f && maxAbs <= 0.25f);
	}

	@Test
	public void dynamicsScaleAndBrightnessAreNeutralAtOne() {
		assertEquals(1.0f, PianoRollView.dynamicsScale(1.0f), 0.001f);
		assertEquals(1.0f, PianoRollView.dynamicsBrightness(1.0f), 0.001f);
		assertTrue(PianoRollView.dynamicsScale(0.2f) < PianoRollView.dynamicsScale(1.0f));
		assertTrue(PianoRollView.dynamicsBrightness(0.2f) < PianoRollView.dynamicsBrightness(1.0f));
	}

	@Test
	public void keyPressDepthScalesWithVelocity() {
		float softDep = PianoRollView.computeKeyDepression(1f, 16);
		float hardDep = PianoRollView.computeKeyDepression(1f, 127);
		assertTrue(softDep >= 0.65f && softDep < hardDep);
		assertEquals(1f, hardDep, 0.0001f);
		assertEquals(0f, PianoRollView.computeKeyDepression(0f, 127), 0.0001f);
	}

	@Test
	public void keyReleaseProgressEasesOutSmoothlyOverFadeWindow() {
		assertEquals(1f, PianoRollView.computeKeyReleaseProgress(0L), 0.0001f);
		float half = PianoRollView.computeKeyReleaseProgress(PianoRollView.KEY_RELEASE_FADE_MS / 2L);
		assertTrue("Quadratic ease-out should be ~0.25 at midpoint", half > 0.2f && half < 0.3f);
		assertEquals(0f, PianoRollView.computeKeyReleaseProgress(PianoRollView.KEY_RELEASE_FADE_MS), 0.0001f);
		assertEquals(0f, PianoRollView.computeKeyReleaseProgress(PianoRollView.KEY_RELEASE_FADE_MS + 50L), 0.0001f);
	}

	@Test
	public void extendedDspMaskSupportsLegacyFallbackAndIndividualFlags() {
		assertEquals(0, JNIHandler.resolveExtendedDspMask(false, null, null, null, null));
		assertEquals(JNIHandler.EXTENDED_DSP_ALL, JNIHandler.resolveExtendedDspMask(true, null, null, null, null));
		int onlyDelayAndTva = JNIHandler.resolveExtendedDspMask(false, true, null, false, true);
		assertEquals(JNIHandler.EXTENDED_DSP_DELAY | JNIHandler.EXTENDED_DSP_TVA, onlyDelayAndTva);
		int legacyWithEqDisabled = JNIHandler.resolveExtendedDspMask(true, null, false, null, null);
		assertEquals(JNIHandler.EXTENDED_DSP_ALL & ~JNIHandler.EXTENDED_DSP_EQ, legacyWithEqDisabled);
	}
}
