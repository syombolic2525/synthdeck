package com.xperia64.timidityae.gui.fragments;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class PlayerSeekStepTest {

	@Test
	public void timiditySeekStepsAdvanceAndClampInSeconds() {
		assertEquals(13, PlayerFragment.computeStepSeekTarget(10, 180, 1, 3, false));
		assertEquals(7, PlayerFragment.computeStepSeekTarget(10, 180, -1, 3, false));
		assertEquals(0, PlayerFragment.computeStepSeekTarget(2, 180, -1, 6, false));
		assertEquals(180, PlayerFragment.computeStepSeekTarget(175, 180, 1, 9, false));
	}

	@Test
	public void mediaPlayerSeekStepsAdvanceAndClampInMilliseconds() {
		assertEquals(13000, PlayerFragment.computeStepSeekTarget(10000, 180000, 1, 3, true));
		assertEquals(4000, PlayerFragment.computeStepSeekTarget(10000, 180000, -1, 6, true));
		assertEquals(0, PlayerFragment.computeStepSeekTarget(2000, 180000, -1, 3, true));
		assertEquals(180000, PlayerFragment.computeStepSeekTarget(175000, 180000, 1, 9, true));
	}
}
