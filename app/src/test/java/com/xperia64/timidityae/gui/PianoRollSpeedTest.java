package com.xperia64.timidityae.gui;

import static org.junit.Assert.assertEquals;

import com.xperia64.timidityae.gui.fragments.PianoRollFragment;

import org.junit.Test;

public class PianoRollSpeedTest {

	@Test
	public void clampSpeedPercentEnforcesRange() {
		assertEquals(PianoRollView.SPEED_MIN_PERCENT, PianoRollView.clampSpeedPercent(0));
		assertEquals(PianoRollView.SPEED_MIN_PERCENT, PianoRollView.clampSpeedPercent(19));
		assertEquals(20, PianoRollView.clampSpeedPercent(20));
		assertEquals(25, PianoRollView.clampSpeedPercent(25));
		assertEquals(100, PianoRollView.clampSpeedPercent(100));
		assertEquals(200, PianoRollView.clampSpeedPercent(200));
		assertEquals(PianoRollView.SPEED_MAX_PERCENT, PianoRollView.clampSpeedPercent(300));
	}

	@Test
	public void snapSpeedPercentRoundsToFivePercentSteps() {
		assertEquals(20, PianoRollView.snapSpeedPercent(10.0f));
		assertEquals(25, PianoRollView.snapSpeedPercent(23.0f));
		assertEquals(100, PianoRollView.snapSpeedPercent(102.4f));
		assertEquals(105, PianoRollView.snapSpeedPercent(102.6f));
		assertEquals(175, PianoRollView.snapSpeedPercent(173.0f));
		assertEquals(200, PianoRollView.snapSpeedPercent(240.0f));
	}

	@Test
	public void lookaheadWindowScalesInverselyWithSpeed() {
		assertEquals(15000f, PianoRollView.lookaheadMsForSpeedPercent(20), 0.01f);
		assertEquals(12000f, PianoRollView.lookaheadMsForSpeedPercent(25), 0.01f);
		assertEquals(6000f, PianoRollView.lookaheadMsForSpeedPercent(50), 0.01f);
		assertEquals(4000f, PianoRollView.lookaheadMsForSpeedPercent(75), 0.01f);
		assertEquals(3000f, PianoRollView.lookaheadMsForSpeedPercent(100), 0.01f);
		assertEquals(2000f, PianoRollView.lookaheadMsForSpeedPercent(150), 0.01f);
		assertEquals(1500f, PianoRollView.lookaheadMsForSpeedPercent(200), 0.01f);
		// Out-of-bounds values clamp before computing lookahead
		assertEquals(15000f, PianoRollView.lookaheadMsForSpeedPercent(5), 0.01f);
		assertEquals(1500f, PianoRollView.lookaheadMsForSpeedPercent(999), 0.01f);
	}

	@Test
	public void formatSpeedLabelUsesCompactPrecision() {
		assertEquals("0.2x", PianoRollView.formatSpeedLabel(20));
		assertEquals("0.25x", PianoRollView.formatSpeedLabel(25));
		assertEquals("0.5x", PianoRollView.formatSpeedLabel(50));
		assertEquals("0.75x", PianoRollView.formatSpeedLabel(75));
		assertEquals("1.0x", PianoRollView.formatSpeedLabel(100));
		assertEquals("1.25x", PianoRollView.formatSpeedLabel(125));
		assertEquals("1.5x", PianoRollView.formatSpeedLabel(150));
		assertEquals("2.0x", PianoRollView.formatSpeedLabel(200));
	}

	@Test
	public void formatPolyphonyCounterRightAlignsActiveVoices() {
		assertEquals("  0/256", PianoRollFragment.formatPolyphonyCounter(0, 256));
		assertEquals("  8/256", PianoRollFragment.formatPolyphonyCounter(8, 256));
		assertEquals(" 42/256", PianoRollFragment.formatPolyphonyCounter(42, 256));
		assertEquals("256/256", PianoRollFragment.formatPolyphonyCounter(256, 256));
		assertEquals("  42/1024", PianoRollFragment.formatPolyphonyCounter(42, 1024));
		assertEquals("  0/0", PianoRollFragment.formatPolyphonyCounter(-5, -1));
	}
}
