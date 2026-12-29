package com.xperia64.timidityae;

import com.xperia64.timidityae.synth.CfgAcoustics;
import com.xperia64.timidityae.synth.PlaybackEqualizer;
import com.xperia64.timidityae.util.WavWriter;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Objective audio-quality and real-PCM verification tests:
 * - 32-bit float -> 16-bit WAV TPDF dither SNR, level accuracy, headroom clipping & NaN safety
 * - Stereo-to-mono downmix phase/level integrity
 * - 7-band PlaybackEqualizer flat bypass, band accuracy, and +12 dB overdrive soft-limiting
 * - CfgAcoustics K-weighted loudness differential calibration
 */
public class AudioQualityVerificationTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @After
    public void tearDown() throws Exception {
        JNIHandler.abortOutputFile();
        setChannelMode(2);
        JNIHandler.shouldPlayNow = true;
    }

    @Test
    public void outputFloatToWav_preservesSineLevelLowDcAndHighSnr() throws Exception {
        int sampleRate = 48000;
        int frames = 4800; // 100 ms
        double freq = 1000.0;
        double amp = 0.5; // -6.02 dBFS

        float[] stereo = new float[frames * 2];
        for (int f = 0; f < frames; f++) {
            float s = (float) (amp * Math.sin(2.0 * Math.PI * freq * f / sampleRate));
            stereo[f * 2] = s;
            stereo[f * 2 + 1] = s;
        }

        File outFile = new File(tmp.getRoot(), "sine_1khz.wav");
        JNIHandler.rate = sampleRate;
        setChannelMode(2);
        JNIHandler.shouldPlayNow = true;
        assertTrue(JNIHandler.setupOutputFile(outFile.getAbsolutePath()));
        JNIHandler.outputFloat(stereo, frames, 2);
        assertTrue(JNIHandler.wavOutput.finishAndClose(JNIHandler.PlaybackState.STATE_STOPPING, false).ok);

        byte[] wav = Files.readAllBytes(outFile.toPath());
        assertTrue(WavWriter.isValidWavHeader(wav, wav.length));
        assertEquals(44 + frames * 4, wav.length);

        double sum = 0.0;
        double sigPower = 0.0;
        double errPower = 0.0;
        for (int f = 0; f < frames; f++) {
            int off = 44 + f * 4;
            short l = (short) ((wav[off] & 0xFF) | (wav[off + 1] << 8));
            short r = (short) ((wav[off + 2] & 0xFF) | (wav[off + 3] << 8));
            double actualL = l / 32767.0;
            double actualR = r / 32767.0;
            double expected = amp * Math.sin(2.0 * Math.PI * freq * f / sampleRate);
            sum += actualL + actualR;
            sigPower += expected * expected;
            double err = actualL - expected;
            errPower += err * err;
        }
        double dc = Math.abs(sum / (frames * 2));
        double rmsDb = 20.0 * Math.log10(Math.sqrt(sigPower / frames));
        double snrDb = 10.0 * Math.log10(sigPower / Math.max(errPower, 1e-18));

        assertTrue("DC offset must remain negligible, got " + dc, dc < 1e-3);
        assertEquals("Expected -9.03 dBFS RMS for 0.5 peak sine", -9.03, rmsDb, 0.1);
        assertTrue("16-bit TPDF-dithered WAV SNR must exceed 84 dB, got " + snrDb, snrDb > 84.0);
    }

    @Test
    public void outputFloatToWav_clampsOverdriveAndNonFiniteSamplesWithoutWraparound() throws Exception {
        File outFile = new File(tmp.getRoot(), "headroom_clip.wav");
        JNIHandler.rate = 48000;
        setChannelMode(2);
        JNIHandler.shouldPlayNow = true;
        assertTrue(JNIHandler.setupOutputFile(outFile.getAbsolutePath()));

        float[] extreme = new float[]{
                2.5f, -2.5f,
                Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
                Float.NaN, 0.0f,
                1.0f, -1.0f
        };
        JNIHandler.outputFloat(extreme, 4, 2);
        assertTrue(JNIHandler.wavOutput.finishAndClose(JNIHandler.PlaybackState.STATE_STOPPING, false).ok);

        byte[] wav = Files.readAllBytes(outFile.toPath());
        assertEquals(44 + 4 * 4, wav.length);
        short s0L = readLe16(wav, 44);
        short s0R = readLe16(wav, 46);
        short s1L = readLe16(wav, 48);
        short s1R = readLe16(wav, 50);
        short s2L = readLe16(wav, 52);

        assertTrue("Positive overdrive must clamp near +32767 without sign wrap: " + s0L, s0L >= 32765);
        assertTrue("Negative overdrive must clamp near -32767 without sign wrap: " + s0R, s0R <= -32765);
        assertTrue("+Inf must clamp positive without sign wrap: " + s1L, s1L >= 32765);
        assertTrue("-Inf must clamp negative without sign wrap: " + s1R, s1R <= -32765);
        assertTrue("NaN must stay bounded near silence: " + s2L, Math.abs(s2L) <= 2);
    }

    @Test
    public void outputFloatMonoDownmix_cancelsOutOfPhaseAndPreservesInPhase() throws Exception {
        File outFile = new File(tmp.getRoot(), "mono_downmix.wav");
        JNIHandler.rate = 48000;
        setChannelMode(0); // Mono downmix
        JNIHandler.shouldPlayNow = true;
        assertTrue(JNIHandler.setupOutputFile(outFile.getAbsolutePath()));

        // Frame 0: in-phase (+0.5, +0.5) -> +0.5; Frame 1: out-of-phase (+0.5, -0.5) -> 0.0
        float[] stereo = new float[]{0.5f, 0.5f, 0.5f, -0.5f};
        JNIHandler.outputFloat(stereo, 2, 2);
        assertTrue(JNIHandler.wavOutput.finishAndClose(JNIHandler.PlaybackState.STATE_STOPPING, false).ok);

        byte[] wav = Files.readAllBytes(outFile.toPath());
        assertEquals(44 + 4, wav.length);
        short m0 = readLe16(wav, 44);
        short m1 = readLe16(wav, 46);
        assertEquals(16384, m0, 3);
        assertEquals(0, m1, 3);
    }

    @Test
    public void playbackEqualizer_flatIsZeroCopyBoostsTargetBandAndSoftLimitsOverdrive() {
        PlaybackEqualizer.Processor eq = new PlaybackEqualizer.Processor();
        int sr = 48000;
        int frames = 4800;
        float[] in = new float[frames * 2];
        float[] out = new float[frames * 2];
        for (int f = 0; f < frames; f++) {
            float s = (float) (0.25 * Math.sin(2.0 * Math.PI * 1000.0 * f / sr));
            in[f * 2] = s;
            in[f * 2 + 1] = s;
        }

        // 1. Flat (all 0 dB) must bypass cleanly
        eq.configure(true, "flat", new int[]{0, 0, 0, 0, 0, 0, 0});
        assertFalse("Flat EQ must bypass with zero copy", eq.process(in, 0, out, 0, in.length, 2, sr));

        // 2. +6.0 dB on 1 kHz band (band index 3 = 1000 Hz)
        eq.configure(true, "custom", new int[]{0, 0, 0, 60, 0, 0, 0});
        assertTrue(eq.process(in, 0, out, 0, in.length, 2, sr));
        double inRms = rms(in, frames / 2, frames, 2);
        double outRms = rms(out, frames / 2, frames, 2);
        double gainDb = 20.0 * Math.log10(outRms / inRms);
        assertEquals("1 kHz +6 dB band must boost ~+6 dB", 6.0, gainDb, 0.7);

        // 3. Extreme +12 dB all-band overdrive + NaN input must stay strictly finite and <= 1.0
        eq.configure(true, "custom", new int[]{120, 120, 120, 120, 120, 120, 120});
        float[] hot = new float[frames * 2];
        for (int f = 0; f < frames; f++) {
            float s = (float) Math.sin(2.0 * Math.PI * 440.0 * f / sr);
            hot[f * 2] = s;
            hot[f * 2 + 1] = (f == 10) ? Float.NaN : s;
        }
        assertTrue(eq.process(hot, 0, out, 0, hot.length, 2, sr));
        for (float sample : out) {
            assertTrue("EQ output must be finite", Float.isFinite(sample));
            assertTrue("Soft limiter must cap amplitude <= 1.0, got " + sample, Math.abs(sample) <= 1.0001f);
        }
    }

    @Test
    public void cfgAcoustics_measuresLoudnessDifferenceAccurately() throws Exception {
        int frames = CfgAcoustics.RATE; // 1 second
        byte[] loud = synthStereoSinePcm(frames, 1000.0, 0.5);
        byte[] quiet = synthStereoSinePcm(frames, 1000.0, 0.125); // -12.04 dB quieter

        CfgAcoustics.Hit hit = new CfgAcoustics.Hit(60, 100);
        com.xperia64.timidityae.synth.CfgStudio.Reading rLoud = CfgAcoustics.measurePcm(loud, Collections.singletonList(hit), false, false);
        com.xperia64.timidityae.synth.CfgStudio.Reading rQuiet = CfgAcoustics.measurePcm(quiet, Collections.singletonList(hit), false, false);
        assertEquals("Expected ~12.04 dB loudness difference for 4x amplitude ratio", 12.04, rLoud.level - rQuiet.level, 0.25);
        assertEquals("Expected ~12.04 dB peak difference for 4x amplitude ratio", 12.04, rLoud.peakDb - rQuiet.peakDb, 0.25);
    }

    private static byte[] synthStereoSinePcm(int frames, double freq, double amp) {
        byte[] pcm = new byte[frames * 4];
        for (int f = 0; f < frames; f++) {
            short v = (short) Math.round(amp * 32767.0 * Math.sin(2.0 * Math.PI * freq * f / CfgAcoustics.RATE));
            int off = f * 4;
            pcm[off] = (byte) (v & 0xFF);
            pcm[off + 1] = (byte) ((v >> 8) & 0xFF);
            pcm[off + 2] = pcm[off];
            pcm[off + 3] = pcm[off + 1];
        }
        return pcm;
    }

    private static double rms(float[] buf, int startFrame, int endFrame, int ch) {
        double sum = 0.0;
        int n = 0;
        for (int f = startFrame; f < endFrame; f++) {
            double v = buf[f * ch];
            sum += v * v;
            n++;
        }
        return Math.sqrt(sum / Math.max(1, n));
    }

    private static short readLe16(byte[] buf, int off) {
        return (short) ((buf[off] & 0xFF) | (buf[off + 1] << 8));
    }

    private static void setChannelMode(int mode) throws Exception {
        Field f = JNIHandler.class.getDeclaredField("channelMode");
        f.setAccessible(true);
        f.setInt(null, mode);
    }
}
