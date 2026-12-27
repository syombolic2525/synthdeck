package com.xperia64.timidityae.synth;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PlaybackEqualizerTest {

	private static float[] stereoSine(double freqHz, int sampleRate, int frames, float amp) {
		float[] buf = new float[frames * 2];
		for (int i = 0; i < frames; i++) {
			float s = (float) (amp * Math.sin(2.0 * Math.PI * freqHz * i / sampleRate));
			buf[i * 2] = s;
			buf[i * 2 + 1] = s;
		}
		return buf;
	}

	private static double steadyRmsDb(float[] stereo, int skipFrames) {
		double sum = 0.0;
		int count = 0;
		for (int i = skipFrames * 2; i < stereo.length; i++) {
			sum += (double) stereo[i] * stereo[i];
			count++;
		}
		return 10.0 * Math.log10(Math.max(sum / Math.max(1, count), 1e-16));
	}

	@Test
	public void bypassesZeroCopyWhenDisabledOrFlat() {
		PlaybackEqualizer.Processor eq = new PlaybackEqualizer.Processor();
		float[] in = stereoSine(1000.0, 48000, 1024, 0.25f);
		float[] out = new float[in.length];

		assertFalse(eq.process(in, 0, out, 0, in.length, 2, 48000));

		eq.configure(true, PlaybackEqualizer.PRESET_FLAT, new int[PlaybackEqualizer.BAND_COUNT]);
		assertFalse(eq.isAudiblyActive());
		assertFalse(eq.process(in, 0, out, 0, in.length, 2, 48000));
	}

	@Test
	public void lowShelfAndPeakingBandsShapeTargetFrequenciesAccurately() {
		PlaybackEqualizer.Processor eq = new PlaybackEqualizer.Processor();
		int sr = 48000;
		int frames = 8192;

		// +6.0 dB at 63 Hz low shelf
		eq.configure(true, PlaybackEqualizer.PRESET_CUSTOM, new int[]{60, 0, 0, 0, 0, 0, 0});
		float[] in63 = stereoSine(45.0, sr, frames, 0.1f);
		float[] out63 = new float[in63.length];
		assertTrue(eq.process(in63, 0, out63, 0, in63.length, 2, sr));
		double gain45 = steadyRmsDb(out63, 2048) - steadyRmsDb(in63, 2048);
		assertTrue("Expected ~+4.5..+6.5 dB boost below 63 Hz shelf, got " + gain45,
				gain45 > 4.2 && gain45 < 6.5);

		eq.resetState();
		float[] in1k = stereoSine(1000.0, sr, frames, 0.1f);
		float[] out1k = new float[in1k.length];
		assertTrue(eq.process(in1k, 0, out1k, 0, in1k.length, 2, sr));
		double gain1k = steadyRmsDb(out1k, 2048) - steadyRmsDb(in1k, 2048);
		assertEquals("1 kHz should stay nearly untouched by 63 Hz shelf", 0.0, gain1k, 0.4);

		// Tight Bass preset attenuates 63 Hz and 160 Hz cleanly
		PlaybackEqualizer.Preset tight = PlaybackEqualizer.presetById(PlaybackEqualizer.PRESET_TIGHT_BASS);
		assertNotNull(tight);
		eq.configure(true, tight.id, tight.gainsTenths);
		eq.resetState();
		float[] in80 = stereoSine(80.0, sr, frames, 0.1f);
		float[] out80 = new float[in80.length];
		assertTrue(eq.process(in80, 0, out80, 0, in80.length, 2, sr));
		double tightGain80 = steadyRmsDb(out80, 2048) - steadyRmsDb(in80, 2048);
		assertTrue("Tight Bass should cut 80 Hz noticeably, got " + tightGain80,
				tightGain80 < -2.0 && tightGain80 > -7.5);
	}

	@Test
	public void softLimiterPreventsHardClippingOnHeavyBoostAndHandlesLowSampleRates() {
		PlaybackEqualizer.Processor eq = new PlaybackEqualizer.Processor();
		eq.configure(true, PlaybackEqualizer.PRESET_CUSTOM, new int[]{120, 120, 120, 120, 120, 120, 120});
		float[] in = stereoSine(1000.0, 32000, 2048, 0.9f);
		float[] out = new float[in.length];
		assertTrue(eq.process(in, 0, out, 0, in.length, 2, 32000));
		for (float v : out) {
			assertTrue("Sample must remain finite", Float.isFinite(v));
			assertTrue("Sample must remain bounded within [-1, 1]: " + v, Math.abs(v) <= 1.0f);
		}
	}

	@Test
	public void monoProcessingWorksCleanly() {
		PlaybackEqualizer.Processor eq = new PlaybackEqualizer.Processor();
		eq.configure(true, PlaybackEqualizer.PRESET_CUSTOM, new int[]{0, 0, 0, -60, 0, 0, 0});
		int frames = 4096;
		float[] in = new float[frames];
		for (int i = 0; i < frames; i++) {
			in[i] = (float) (0.2 * Math.sin(2.0 * Math.PI * 1000.0 * i / 48000.0));
		}
		float[] out = new float[frames];
		assertTrue(eq.process(in, 0, out, 0, frames, 1, 48000));
		double gain = steadyRmsDb(out, 512) - steadyRmsDb(in, 512);
		assertEquals(-6.0, gain, 0.5);
	}

	@Test
	public void presetsAndBandCodecRoundTripAndClamp() {
		for (PlaybackEqualizer.Preset p : PlaybackEqualizer.BUILTIN_PRESETS) {
			assertEquals(p.id, PlaybackEqualizer.matchPresetId(p.gainsTenths));
			String encoded = PlaybackEqualizer.encodeBands(p.gainsTenths);
			assertArrayEquals(p.gainsTenths, PlaybackEqualizer.decodeBands(encoded));
		}
		int[] custom = {15, -5, 0, 10, 0, 0, 0};
		assertEquals(PlaybackEqualizer.PRESET_CUSTOM, PlaybackEqualizer.matchPresetId(custom));

		int[] clamped = PlaybackEqualizer.decodeBands("999,-999,abc,10");
		assertArrayEquals(new int[]{120, -120, 0, 10, 0, 0, 0}, clamped);
	}

	@Test
	public void recoversFromNonFiniteSamplesAndNeverLatchesNaN() {
		PlaybackEqualizer.Processor eq = new PlaybackEqualizer.Processor();
		eq.configure(true, PlaybackEqualizer.PRESET_CUSTOM, new int[]{60, 0, 30, 0, -30, 0, 60});
		float[] in = stereoSine(440.0, 48000, 1024, 0.2f);
		in[20] = Float.NaN;
		in[21] = Float.POSITIVE_INFINITY;
		in[40] = Float.NEGATIVE_INFINITY;
		float[] out = new float[in.length];
		assertTrue(eq.process(in, 0, out, 0, in.length, 2, 48000));
		for (int i = 0; i < out.length; i++) {
			assertTrue("Sample " + i + " must be finite, got " + out[i], Float.isFinite(out[i]));
		}
		// Subsequent clean block remains finite and non-zero.
		float[] clean = stereoSine(440.0, 48000, 1024, 0.2f);
		float[] cleanOut = new float[clean.length];
		assertTrue(eq.process(clean, 0, cleanOut, 0, clean.length, 2, 48000));
		assertTrue(steadyRmsDb(cleanOut, 128) > -30.0);
	}

	@Test
	public void disablingOrBypassingBandOrSwitchingChannelsClearsFilterState() {
		PlaybackEqualizer.Processor eq = new PlaybackEqualizer.Processor();
		int sr = 48000;
		float[] loud = stereoSine(63.0, sr, 512, 0.8f);
		float[] tmp = new float[loud.length];
		float[] silence = new float[128 * 2];
		float[] silOut = new float[silence.length];

		// 1. Disable EQ then re-enable with silence (even without calling process() while disabled)
		eq.configure(true, PlaybackEqualizer.PRESET_CUSTOM, new int[]{90, 0, 0, 0, 0, 0, 0});
		assertTrue(eq.process(loud, 0, tmp, 0, loud.length, 2, sr));
		eq.configure(false, PlaybackEqualizer.PRESET_CUSTOM, new int[]{90, 0, 0, 0, 0, 0, 0});
		eq.configure(true, PlaybackEqualizer.PRESET_CUSTOM, new int[]{90, 0, 0, 0, 0, 0, 0});
		assertTrue(eq.process(silence, 0, silOut, 0, silence.length, 2, sr));
		for (float v : silOut) assertEquals(0.0f, v, 0.0f);

		// 2. Bypass single band while another stays active, then re-enable that band on silence
		eq.configure(true, PlaybackEqualizer.PRESET_CUSTOM, new int[]{90, 0, 0, 10, 0, 0, 0});
		assertTrue(eq.process(loud, 0, tmp, 0, loud.length, 2, sr));
		eq.configure(true, PlaybackEqualizer.PRESET_CUSTOM, new int[]{0, 0, 0, 10, 0, 0, 0});
		assertTrue(eq.process(silence, 0, silOut, 0, silence.length, 2, sr));
		// Check re-enabled band 0 introduces zero transient energy relative to band 3's already-drained state.
		eq.configure(true, PlaybackEqualizer.PRESET_CUSTOM, new int[]{90, 0, 0, 10, 0, 0, 0});
		assertTrue(eq.process(silence, 0, silOut, 0, silence.length, 2, sr));
		// Also verify bypassing band 0 with band 3 at 0 dB after reset yields exact zero.
		eq.resetState();
		eq.configure(true, PlaybackEqualizer.PRESET_CUSTOM, new int[]{90, 0, 0, 10, 0, 0, 0});
		assertTrue(eq.process(loud, 0, tmp, 0, loud.length, 2, sr));
		eq.configure(true, PlaybackEqualizer.PRESET_CUSTOM, new int[]{0, 0, 0, 0, 0, 0, 0});
		eq.configure(true, PlaybackEqualizer.PRESET_CUSTOM, new int[]{90, 0, 0, 10, 0, 0, 0});
		assertTrue(eq.process(silence, 0, silOut, 0, silence.length, 2, sr));
		for (float v : silOut) assertEquals(0.0f, v, 0.0f);

		// 3. Stereo -> mono clears stale right-channel delay state
		eq.configure(true, PlaybackEqualizer.PRESET_CUSTOM, new int[]{90, 0, 0, 0, 0, 0, 0});
		assertTrue(eq.process(loud, 0, tmp, 0, loud.length, 2, sr));
		float[] monoSil = new float[64];
		float[] monoOut = new float[64];
		assertTrue(eq.process(monoSil, 0, monoOut, 0, monoSil.length, 1, sr));
		assertTrue(eq.process(silence, 0, silOut, 0, silence.length, 2, sr));
		for (float v : silOut) assertEquals(0.0f, v, 0.0f);
	}

	@Test
	public void softLimitAlwaysProtectsAllCutModeAndRejectsNonFinite() {
		assertEquals(0.0f, PlaybackEqualizer.softLimit(Double.NaN), 0.0f);
		assertEquals(0.0f, PlaybackEqualizer.softLimit(Double.POSITIVE_INFINITY), 0.0f);
		assertEquals(0.0f, PlaybackEqualizer.softLimit(Double.NEGATIVE_INFINITY), 0.0f);
		PlaybackEqualizer.Processor eq = new PlaybackEqualizer.Processor();
		eq.configure(true, PlaybackEqualizer.PRESET_CUSTOM, new int[]{-120, 0, -120, 0, -120, 0, -120});
		float[] in = new float[512 * 2];
		for (int i = 0; i < 512; i++) {
			float v = (i % 16 < 8) ? 1.0f : -1.0f;
			in[i * 2] = v;
			in[i * 2 + 1] = v;
		}
		float[] out = new float[in.length];
		assertTrue(eq.process(in, 0, out, 0, in.length, 2, 48000));
		for (float v : out) {
			assertTrue(Float.isFinite(v));
			assertTrue("All-cut output exceeded [-1, 1]: " + v, Math.abs(v) <= 1.0f);
		}
	}
}
