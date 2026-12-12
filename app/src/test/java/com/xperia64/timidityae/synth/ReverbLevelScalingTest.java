package com.xperia64.timidityae.synth;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class ReverbLevelScalingTest {

	@Test
	public void clampReverbModeMapsValidModesAndDefaultsInvalidToFreeverb() {
		assertEquals(0, FluidSynthSynthesisEngine.clampReverbMode(0));
		assertEquals(1, FluidSynthSynthesisEngine.clampReverbMode(1));
		assertEquals(2, FluidSynthSynthesisEngine.clampReverbMode(2));
		assertEquals(3, FluidSynthSynthesisEngine.clampReverbMode(3));
		assertEquals(4, FluidSynthSynthesisEngine.clampReverbMode(4));
		assertEquals(3, FluidSynthSynthesisEngine.clampReverbMode(-1));
		assertEquals(3, FluidSynthSynthesisEngine.clampReverbMode(99));
	}

	@Test
	public void defaultReverbSendLevelMatchesTimidityCc91Default() {
		assertEquals(40, FluidSynthSynthesisEngine.defaultReverbSendLevel(0));
		assertEquals(40, FluidSynthSynthesisEngine.defaultReverbSendLevel(-5));
		assertEquals(64, FluidSynthSynthesisEngine.defaultReverbSendLevel(64));
		assertEquals(127, FluidSynthSynthesisEngine.defaultReverbSendLevel(127));
		assertEquals(127, FluidSynthSynthesisEngine.defaultReverbSendLevel(200));
	}

	@Test
	public void reverbLevelToPermilleUsesTimidityFreeverbDefaultForZeroOrNegative() {
		assertEquals(310, FluidSynthSynthesisEngine.reverbLevelToPermille(0));
		assertEquals(310, FluidSynthSynthesisEngine.reverbLevelToPermille(-10));
	}

	@Test
	public void reverbLevelToPermilleScalesSqrtAndClampsMidiRange() {
		assertEquals(432, FluidSynthSynthesisEngine.reverbLevelToPermille(127));
		assertEquals(432, FluidSynthSynthesisEngine.reverbLevelToPermille(200));
		assertEquals((int) Math.round(Math.sqrt(64 / 127.0) * 432.0), FluidSynthSynthesisEngine.reverbLevelToPermille(64));
	}

	@Test
	public void effectiveReverbLevelAppliesReturnTrimAndClamps() {
		assertEquals(0.31, FluidSynthSynthesisEngine.effectiveReverbLevel(310, 100), 1e-6);
		assertEquals(0.155, FluidSynthSynthesisEngine.effectiveReverbLevel(310, 50), 1e-6);
		assertEquals(0.0, FluidSynthSynthesisEngine.effectiveReverbLevel(310, 0), 1e-6);
		assertEquals(0.0, FluidSynthSynthesisEngine.effectiveReverbLevel(310, -25), 1e-6);
		assertEquals(0.432, FluidSynthSynthesisEngine.effectiveReverbLevel(432, 150), 1e-6);
		assertEquals(1.0, FluidSynthSynthesisEngine.effectiveReverbLevel(1500, 100), 1e-6);
		assertEquals(0.0, FluidSynthSynthesisEngine.effectiveReverbLevel(-100, 100), 1e-6);
	}

	@Test
	public void volumeToGainPermilleMatchesTimidityLoudnessBaseline() {
		assertEquals(360, FluidSynthSynthesisEngine.volumeToGainPermille(70));
		assertEquals(40, FluidSynthSynthesisEngine.volumeToGainPermille(0));
		assertEquals(1600, FluidSynthSynthesisEngine.volumeToGainPermille(800));
	}
}
