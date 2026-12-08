package com.xperia64.timidityae.gui;

import static org.junit.Assert.*;

import java.util.Arrays;
import org.junit.Test;

public class AudibleAnalysisTest {
    @Test
    public void bluetoothAndLocalReadDifferentWindowsFromSameQueuedTrack() {
        AudioTap.configure(48000, 2, 384000);
        short[] data = new short[96000];
        Arrays.fill(data, 24000 * 2, 30000 * 2, (short) 16000);
        AudioTap.append(data, 0, data.length, 2);
        float[] l = new float[2048], r = new float[2048];
        // The app has queued a second; the hardware has consumed 0.8 seconds.
        long bluetooth = AudioTap.audibleFrame(38400, 48000, 200);
        assertEquals(28800, bluetooth);
        assertTrue(AudioTap.read(bluetooth, l, r));
        assertEquals(16000 / 32768f, l[0], 0);
        long local = AudioTap.audibleFrame(38400, 48000, 30);
        assertTrue(AudioTap.read(local, l, r));
        assertEquals(0, l[2047], 0);
        assertEquals(48000, AudioTap.audibleFrame(47000, 48000, -200));
        AudioTap.reset(0);
        assertFalse(AudioTap.read(bluetooth, l, r));
    }

    @Test
    public void leftRightSurvivePartialWritesAndResetAtNonzeroFrame() {
        AudioTap.reset(12000);
        AudioTap.append(new byte[] {0, 0, 0, 0, 0, 64, 0, -64}, 4, 4, 2);
        float[] l = new float[2], r = new float[2];
        assertTrue(AudioTap.read(12001, l, r));
        assertArrayEquals(new float[] {0, .5f}, l, 0);
        assertArrayEquals(new float[] {0, -.5f}, r, 0);
        assertFalse(AudioTap.read(12002, l, r));
    }

    @Test
    public void meterShowsTheVoicesOfTheAudibleBlockAndClearsAfterSeek() {
        AudioTap.reset(0);
        int[] counts = new int[32];
        byte[] heard = new byte[32];
        counts[9] = 3;
        AudioTap.recordVoices(counts);
        AudioTap.append(new short[1024], 0, 1024, 1);
        counts[9] = 0;
        counts[17] = 5;
        AudioTap.recordVoices(counts);
        AudioTap.voicesAt(640, heard);
        assertEquals(3, heard[9]);
        assertEquals(0, heard[17]);
        AudioTap.voicesAt(1024, heard);
        assertEquals(5, heard[17]);
        AudioTap.reset(0);
        AudioTap.voicesAt(1024, heard);
        assertEquals(0, heard[17]);
    }

    @Test
    public void antiphaseToneSurvivesFftAtThreeSampleRates() {
        for (int rate : new int[] {22050, 48000, 96000}) {
            int n = AudioTap.FFT_SIZE, bin = 48;
            float[] l = new float[n], r = new float[n];
            for (int i = 0; i < n; i++) {
                l[i] = (float) (.5 * Math.sin(2 * Math.PI * bin * i / n));
                r[i] = -l[i];
            }
            StereoSpectrum spectrum = new StereoSpectrum();
            spectrum.measure(l, r, rate);
            int loud = 0;
            for (int i = 1; i < spectrum.db.length; i++)
                if (spectrum.db[i] > spectrum.db[loud])
                    loud = i;
            assertEquals(-6.02, spectrum.db[loud], .1);
            assertEquals(
                (int) (spectrum.position((double) bin * rate / n) * StereoSpectrum.BANDS), loud, 1);
            StereoLevels levels = new StereoLevels();
            levels.measure(l, r, n);
            assertEquals(-6.02, levels.peak[0], .02);
            assertEquals(-9.03, levels.rms[1], .02);
            Arrays.fill(r, 0);
            levels.measure(l, r, n);
            assertEquals(StereoLevels.FLOOR, levels.peak[1], 0);
            assertEquals(-6.02, levels.peak[0], .02);
        }
    }
}
