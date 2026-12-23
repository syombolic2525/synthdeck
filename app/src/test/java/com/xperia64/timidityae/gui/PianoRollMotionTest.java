package com.xperia64.timidityae.gui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.synth.MidiNoteTimeline;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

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

	@Test
	public void resolveKeyRangeAutoExpandsOnlyWhenNeededAndSnapsEdgesToWhiteKeys() {
		int standard = PianoRollView.resolveKeyRange(PianoRollView.KEY_RANGE_AUTO, true, 36, 96, 0);
		assertEquals(PianoRollView.NOTE_LOW, PianoRollView.unpackRangeLow(standard));
		assertEquals(PianoRollView.NOTE_HIGH, PianoRollView.unpackRangeHigh(standard));
		assertEquals(52, PianoRollView.whiteKeyCountInRange(
				PianoRollView.unpackRangeLow(standard), PianoRollView.unpackRangeHigh(standard)));

		int lowOnly = PianoRollView.resolveKeyRange(PianoRollView.KEY_RANGE_AUTO, true, 12, 96, 0);
		assertEquals(12, PianoRollView.unpackRangeLow(lowOnly));
		assertEquals(PianoRollView.NOTE_HIGH, PianoRollView.unpackRangeHigh(lowOnly));
		assertEquals(57, PianoRollView.whiteKeyCountInRange(12, PianoRollView.NOTE_HIGH));

		// Black-key extremes (G#0 = 20, C#8 = 109) snap outward to white keys (G0 = 19, D8 = 110).
		int blackEdges = PianoRollView.resolveKeyRange(PianoRollView.KEY_RANGE_AUTO, true, 20, 109, 0);
		assertEquals(19, PianoRollView.unpackRangeLow(blackEdges));
		assertEquals(110, PianoRollView.unpackRangeHigh(blackEdges));

		// Transpose shifts only the expanded side while preserving unshifted bounds.
		int transposedDown = PianoRollView.resolveKeyRange(PianoRollView.KEY_RANGE_AUTO, true, 22, 96, -2);
		assertEquals(19, PianoRollView.unpackRangeLow(transposedDown));
		assertEquals(PianoRollView.NOTE_HIGH, PianoRollView.unpackRangeHigh(transposedDown));

		int transposedUp = PianoRollView.resolveKeyRange(PianoRollView.KEY_RANGE_AUTO, true, 36, 107, 4);
		assertEquals(PianoRollView.NOTE_LOW, PianoRollView.unpackRangeLow(transposedUp));
		assertEquals(112, PianoRollView.unpackRangeHigh(transposedUp)); // 111 is D#8 -> snaps to E8 (112)

		// Fixed modes ignore song extremes.
		int fixed88 = PianoRollView.resolveKeyRange(PianoRollView.KEY_RANGE_88, true, 0, 127, 0);
		assertEquals(PianoRollView.NOTE_LOW, PianoRollView.unpackRangeLow(fixed88));
		assertEquals(PianoRollView.NOTE_HIGH, PianoRollView.unpackRangeHigh(fixed88));

		int fixed128 = PianoRollView.resolveKeyRange(PianoRollView.KEY_RANGE_128, true, 60, 60, 0);
		assertEquals(0, PianoRollView.unpackRangeLow(fixed128));
		assertEquals(127, PianoRollView.unpackRangeHigh(fixed128));
		assertEquals(75, PianoRollView.whiteKeyCountInRange(0, 127));
	}

	@Test
	public void continuousKeyCenterCoversExpandedRangesCleanly() {
		assertEquals(0.5f, PianoRollView.continuousKeyCenterUnit(0f, 0, 127), 0.0001f);
		assertEquals(74.5f, PianoRollView.continuousKeyCenterUnit(127f, 0, 127), 0.0001f);
		assertEquals(0.5f, PianoRollView.continuousKeyCenterUnit(12f, 12, 108), 0.0001f);
		assertEquals(56.5f, PianoRollView.continuousKeyCenterUnit(108f, 12, 108), 0.0001f);
		float prev = -1f;
		for (int n = 0; n <= 127; n++) {
			float cur = PianoRollView.continuousKeyCenterUnit(n, 0, 127);
			assertTrue("Monotonic center at note " + n, cur > prev);
			prev = cur;
		}
	}

	@Test
	public void timelineTracksLowestAndHighestNoteIncludingAfterSilenceTrim() throws Exception {
		// Minimal single-track SMF with note 12 (C0) and note 115 (G8) starting after 480 ticks of silence.
		byte[] track = {
				(byte) 0x83, 0x60, (byte) 0x90, 12, 100, // delta 480: note on C0
				0x30, (byte) 0x80, 12, 0,                // delta 48: note off C0
				0x10, (byte) 0x90, 115, 90,              // delta 16: note on G8
				0x30, (byte) 0x80, 115, 0,               // delta 48: note off G8
				0x00, (byte) 0xFF, 0x2F, 0x00            // end of track
		};
		ByteArrayOutputStream smf = new ByteArrayOutputStream();
		smf.write(new byte[]{'M', 'T', 'h', 'd', 0, 0, 0, 6, 0, 0, 0, 1, 0x01, (byte) 0xE0}); // 480 ppq
		smf.write(new byte[]{'M', 'T', 'r', 'k', 0, 0, 0, (byte) track.length});
		smf.write(track);

		MidiNoteTimeline raw = MidiNoteTimeline.parse(new ByteArrayInputStream(smf.toByteArray()));
		assertEquals(2, raw.count);
		assertEquals(12, raw.lowestNote);
		assertEquals(115, raw.highestNote);

		MidiNoteTimeline trimmed = raw.trimLeadingSilence();
		assertEquals(12, trimmed.lowestNote);
		assertEquals(115, trimmed.highestNote);
	}
}
