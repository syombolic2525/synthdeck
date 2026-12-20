package com.xperia64.timidityae.gui;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MidiPartLanesDecayTest {

	@Test
	public void decayChannelArraysSmoothlyDecaysToZero() {
		float[] fallback = new float[32];
		float[] peak = new float[32];
		long[] holdUntil = new long[32];
		fallback[0] = 0.8f;
		peak[0] = 0.9f;
		holdUntil[0] = 99999L;

		boolean active = MidiPartLanes.decayChannelArrays(fallback, peak, holdUntil, 0.1f);
		assertTrue(active);
		assertEquals(0L, holdUntil[0]);
		assertTrue(fallback[0] < 0.8f && fallback[0] > 0f);
		assertTrue(peak[0] < 0.9f && peak[0] > 0f);

		for (int i = 0; i < 20; i++) {
			active = MidiPartLanes.decayChannelArrays(fallback, peak, holdUntil, 0.1f);
		}
		assertFalse(active);
		assertEquals(0f, fallback[0], 0.0001f);
		assertEquals(0f, peak[0], 0.0001f);
	}
}
