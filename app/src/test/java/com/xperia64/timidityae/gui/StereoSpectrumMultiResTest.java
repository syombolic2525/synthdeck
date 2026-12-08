package com.xperia64.timidityae.gui;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class StereoSpectrumMultiResTest {

    private static int argMax(float[] db) {
        int best = 0;
        for (int i = 1; i < db.length; i++) {
            if (db[i] > db[best]) best = i;
        }
        return best;
    }

    private static void fillSine(float[] left, float[] right, double hz, int rate, float amp, boolean invertRight) {
        for (int i = 0; i < left.length; i++) {
            float s = (float) (amp * Math.sin(2.0 * Math.PI * hz * i / rate));
            left[i] = s;
            right[i] = invertRight ? -s : s;
        }
    }

    private static float[] tail(float[] full, int len) {
        return Arrays.copyOfRange(full, full.length - len, full.length);
    }

    @Test
    public void lowBinsDoNotOverlapAcrossAllSampleRates() {
        int[] rates = {22050, 44100, 48000, 96000};
        StereoSpectrum spec = new StereoSpectrum();
        for (int rate : rates) {
            spec.ensureRate(rate);
            for (int b = 1; b <= 25; b++) {
                assertTrue("Overlap at rate=" + rate + " band=" + b
                        + " prevLast=" + spec.lowBinLast(b - 1) + " curFirst=" + spec.lowBinFirst(b),
                        spec.lowBinFirst(b) > spec.lowBinLast(b - 1));
            }
        }
    }

    @Test
    public void singleTonesAt45_55_70HzProduceDistinctSingleBandPeaks() {
        int rate = 48000;
        int longLen = StereoSpectrum.LOW_SAMPLES * StereoSpectrum.decimationForRate(rate) + 256;
        float[] longL = new float[longLen];
        float[] longR = new float[longLen];
        StereoSpectrum spec = new StereoSpectrum();

        double[] freqs = {45.0, 55.0, 70.0};
        int[] peaks = new int[freqs.length];
        for (int f = 0; f < freqs.length; f++) {
            fillSine(longL, longR, freqs[f], rate, 0.8f, false);
            spec.measure(tail(longL, AudioTap.FFT_SIZE), tail(longR, AudioTap.FFT_SIZE),
                    longL, longR, longLen, rate);
            int p = argMax(spec.db);
            peaks[f] = p;
            assertTrue("Peak too weak for " + freqs[f] + " Hz: " + spec.db[p], spec.db[p] > -10f);
            // Bands >= 2 away from the peak must be clearly attenuated (no flat multi-bar blocks).
            if (p >= 2) {
                assertTrue("Left shoulder not attenuated at " + freqs[f] + " Hz",
                        spec.db[p] - spec.db[p - 2] > 12f);
            }
            if (p + 2 < StereoSpectrum.BANDS) {
                assertTrue("Right shoulder not attenuated at " + freqs[f] + " Hz",
                        spec.db[p] - spec.db[p + 2] > 12f);
            }
        }
        assertTrue("Expected strictly increasing distinct peaks for 45/55/70 Hz: "
                + Arrays.toString(peaks), peaks[0] < peaks[1] && peaks[1] < peaks[2]);
    }

    @Test
    public void oppositePhaseStereoPreservedInLowAndHighBands() {
        int rate = 48000;
        int longLen = StereoSpectrum.LOW_SAMPLES * StereoSpectrum.decimationForRate(rate) + 256;
        float[] longL = new float[longLen];
        float[] longR = new float[longLen];
        StereoSpectrum spec = new StereoSpectrum();

        for (double hz : new double[]{55.0, 1125.0}) {
            fillSine(longL, longR, hz, rate, 0.8f, false);
            spec.measure(tail(longL, AudioTap.FFT_SIZE), tail(longR, AudioTap.FFT_SIZE),
                    longL, longR, longLen, rate);
            int inPhasePeak = argMax(spec.db);
            float inPhaseDb = spec.db[inPhasePeak];

            fillSine(longL, longR, hz, rate, 0.8f, true);
            spec.measure(tail(longL, AudioTap.FFT_SIZE), tail(longR, AudioTap.FFT_SIZE),
                    longL, longR, longLen, rate);
            int oppPeak = argMax(spec.db);
            float oppDb = spec.db[oppPeak];

            assertEquals("Peak band must match for opposite phase at " + hz + " Hz", inPhasePeak, oppPeak);
            assertTrue("Opposite phase must not cancel at " + hz + " Hz: " + oppDb, oppDb > -10f);
            assertEquals("dB must match in-phase at " + hz + " Hz", inPhaseDb, oppDb, 0.5f);
        }
    }

    @Test
    public void shortWindowGatePreventsLowEndReleaseTail() {
        int rate = 48000;
        int longLen = StereoSpectrum.LOW_SAMPLES * StereoSpectrum.decimationForRate(rate) + 256;
        float[] longL = new float[longLen];
        float[] longR = new float[longLen];
        fillSine(longL, longR, 55.0, rate, 0.8f, false);
        // Silence the last 2048 frames (short window) to simulate note release.
        Arrays.fill(longL, longLen - AudioTap.FFT_SIZE, longLen, 0f);
        Arrays.fill(longR, longLen - AudioTap.FFT_SIZE, longLen, 0f);

        StereoSpectrum spec = new StereoSpectrum();
        spec.measure(tail(longL, AudioTap.FFT_SIZE), tail(longR, AudioTap.FFT_SIZE),
                longL, longR, longLen, rate);
        for (int b = 0; b < StereoSpectrum.BANDS; b++) {
            assertEquals("Released note must be gated to floor on band " + b,
                    StereoSpectrum.FLOOR, spec.db[b], 0.1f);
        }
    }

    @Test
    public void audioTapReadDecimatedMatchesDirectMultiRes() {
        int rate = 48000;
        AudioTap.configure(rate, 2, 16384);
        int totalFrames = StereoSpectrum.LOW_SAMPLES * StereoSpectrum.decimationForRate(rate) + 512;
        short[] pcm = new short[totalFrames * 2];
        for (int i = 0; i < totalFrames; i++) {
            short v = (short) Math.round(24000.0 * Math.sin(2.0 * Math.PI * 55.0 * i / rate));
            pcm[i * 2] = v;
            pcm[i * 2 + 1] = (short) -v; // opposite phase
        }
        AudioTap.feedShorts(pcm, pcm.length, 2);

        StereoSpectrum spec = new StereoSpectrum();
        spec.ensureRate(rate);
        float[] shortL = new float[AudioTap.FFT_SIZE];
        float[] shortR = new float[AudioTap.FFT_SIZE];
        float[] decimL = new float[StereoSpectrum.LOW_SAMPLES];
        float[] decimR = new float[StereoSpectrum.LOW_SAMPLES];
        long frame = AudioTap.written();
        assertTrue(AudioTap.read(frame, shortL, shortR));
        int valid = AudioTap.readDecimated(frame, spec.decimation(), spec.fir(), decimL, decimR);
        assertTrue(valid >= spec.decimation() * 16);
        spec.updateLowBand(decimL, decimR, rate);
        spec.measure(shortL, shortR, rate, true);

        int peak = argMax(spec.db);
        assertTrue("55 Hz peak should land around band 4..6, got " + peak, peak >= 4 && peak <= 6);
        assertTrue("55 Hz peak should be strong: " + spec.db[peak], spec.db[peak] > -10f);
        assertTrue("Neighbor >=2 away must be attenuated", spec.db[peak] - spec.db[peak + 2] > 12f);
    }
}
