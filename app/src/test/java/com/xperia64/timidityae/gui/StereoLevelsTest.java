package com.xperia64.timidityae.gui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class StereoLevelsTest {

	@Test
	public void silenceReadsAtFloor() {
		StereoLevels levels = new StereoLevels();
		float[] zeros = new float[256];
		levels.measure(zeros, zeros, 256);
		assertEquals(StereoLevels.FLOOR, levels.rms[0], 0.01f);
		assertEquals(StereoLevels.FLOOR, levels.peak[0], 0.01f);
		assertEquals(StereoLevels.FLOOR, levels.rms[1], 0.01f);
		assertEquals(StereoLevels.FLOOR, levels.peak[1], 0.01f);
	}

	@Test
	public void nullAndNonFiniteSamplesStayFinite() {
		StereoLevels levels = new StereoLevels();
		float[] bad = new float[]{Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.5f};
		levels.measure(bad, null, 4);
		assertTrue(Float.isFinite(levels.rms[0]));
		assertTrue(Float.isFinite(levels.peak[0]));
		assertEquals(-6.02f, levels.peak[0], 0.1f);
		assertEquals(StereoLevels.FLOOR, levels.rms[1], 0.01f);
		assertEquals(StereoLevels.FLOOR, levels.peak[1], 0.01f);
	}

	@Test
	public void fullScaleDcReadsZeroDb() {
		StereoLevels levels = new StereoLevels();
		float[] ones = new float[128];
		java.util.Arrays.fill(ones, 1.0f);
		levels.measure(ones, ones, 128);
		assertEquals(0.0f, levels.rms[0], 0.05f);
		assertEquals(0.0f, levels.peak[0], 0.05f);
	}
}
