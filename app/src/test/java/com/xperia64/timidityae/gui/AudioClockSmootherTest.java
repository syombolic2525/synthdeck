package com.xperia64.timidityae.gui;

import static org.junit.Assert.*;

import org.junit.Test;

public class AudioClockSmootherTest {
    private static final int RATE = 48000;
    private static final long FRAME_120HZ_NS = 8_333_333L;

    @Test
    public void glidesSmoothlyThroughCoarse100msDeepBufferStepsAt120Hz() {
        AudioClockSmoother smoother = new AudioClockSmoother();
        long tNs = 1_000_000_000L;
        long rawAudible = 4800L; // 100 ms into track
        long tapWritten = rawAudible + 24000L; // 500 ms buffered ahead

        double prev = smoother.update(rawAudible, tapWritten, RATE, true, tNs);
        assertEquals(4800.0, prev, 0.01);

        // Simulate 1.2 seconds at 120 Hz while AudioTrack only updates every 100 ms (4800 frames).
        for (int f = 1; f <= 144; f++) {
            tNs += FRAME_120HZ_NS;
            if (f % 12 == 0) {
                rawAudible += 4800L;
            }
            tapWritten += 400L;
            double cur = smoother.update(rawAudible, tapWritten, RATE, true, tNs);
            double step = cur - prev;
            assertTrue("Clock must advance monotonically at frame " + f + " (step=" + step + ")", step > 250.0);
            assertTrue("Clock must never jump at frame " + f + " (step=" + step + ")", step < 550.0);
            prev = cur;
        }
        // After 1.2s (144 frames = 57600 frames), smooth clock should remain tightly locked to rawAudible.
        assertEquals(rawAudible, prev, 240.0);
    }

    @Test
    public void convergesSmoothlyFromMidPlateauStartWithoutReversing() {
        AudioClockSmoother smoother = new AudioClockSmoother();
        long tNs = 10_000_000_000L;
        // Start mid-plateau: rawAudible lags reality by 40 ms (1920 frames) at first update.
        long rawAudible = 10000L;
        long tapWritten = 60000L;
        double prev = smoother.update(rawAudible, tapWritten, RATE, true, tNs);

        // After 40 ms (f=5), hardware jumps by +80 ms (3840 frames), then updates every 10 frames (83.33 ms = 4000 frames).
        for (int f = 1; f <= 115; f++) {
            tNs += FRAME_120HZ_NS;
            if (f == 5) rawAudible += 3840L;
            else if (f > 5 && (f - 5) % 10 == 0) rawAudible += 4000L;
            tapWritten += 400L;
            double cur = smoother.update(rawAudible, tapWritten, RATE, true, tNs);
            assertTrue("Must remain monotonic during phase convergence", cur >= prev);
            assertTrue("Rate-bounded speedup should stay smooth", cur - prev <= 600.0);
            prev = cur;
        }
        assertEquals(rawAudible, prev, 600.0);
    }

    @Test
    public void absorbsSmallBluetoothLatencyShiftWithoutBackwardJump() {
        AudioClockSmoother smoother = new AudioClockSmoother();
        long tNs = 5_000_000_000L;
        long rawAudible = 48000L;
        long tapWritten = 96000L;
        double prev = smoother.update(rawAudible, tapWritten, RATE, true, tNs);

        // Advance normally for 5 frames.
        for (int i = 0; i < 5; i++) {
            tNs += FRAME_120HZ_NS;
            prev = smoother.update(rawAudible, tapWritten, RATE, true, tNs);
        }
        // Bluetooth latency increases by 80 ms -> rawAudible drops by 3840 frames (< 500 ms seek threshold).
        rawAudible -= 3840L;
        for (int i = 0; i < 40; i++) {
            tNs += FRAME_120HZ_NS;
            rawAudible += 400L;
            tapWritten += 400L;
            double cur = smoother.update(rawAudible, tapWritten, RATE, true, tNs);
            assertTrue("Small latency shift must never move waterfall backward", cur >= prev);
            prev = cur;
        }
    }

    @Test
    public void snapsOnRealBackwardSeekAndFreezesWhenPaused() {
        AudioClockSmoother smoother = new AudioClockSmoother();
        long tNs = 2_000_000_000L;
        double p0 = smoother.update(96000L, 140000L, RATE, true, tNs);
        assertEquals(96000.0, p0, 0.01);

        // Pause for 1 second -> clock must stay frozen.
        double p1 = smoother.update(96000L, 140000L, RATE, false, tNs + 500_000_000L);
        double p2 = smoother.update(96000L, 140000L, RATE, false, tNs + 1_000_000_000L);
        assertEquals(p0, p1, 0.01);
        assertEquals(p0, p2, 0.01);

        // Genuine backward seek (> 500 ms) while playing -> snaps cleanly.
        double p3 = smoother.update(12000L, 60000L, RATE, true, tNs + 1_008_333_333L);
        assertEquals(12000.0, p3, 0.01);
    }

    @Test
    public void holdsPreRollAndCapsOnGenuineAudioStall() {
        AudioClockSmoother smoother = new AudioClockSmoother();
        long tNs = 1_000_000_000L;
        // Bluetooth lead-in before frame 0 is audible.
        assertEquals(-4800.0, smoother.update(-4800L, 12000L, RATE, true, tNs), 0.01);
        tNs += FRAME_120HZ_NS;
        assertEquals(-2400.0, smoother.update(-2400L, 12000L, RATE, true, tNs), 0.01);

        // Now start audible playback, then stall rawAudible for 500 ms.
        tNs += FRAME_120HZ_NS;
        long raw = 1000L;
        long tapWritten = 50000L;
        double cur = smoother.update(raw, tapWritten, RATE, true, tNs);
        for (int i = 0; i < 60; i++) {
            tNs += FRAME_120HZ_NS;
            cur = smoother.update(raw, tapWritten, RATE, true, tNs);
        }
        // Must cap smoothly near raw + 220 ms (10560 frames), never runaway.
        assertTrue("Stall cap should bound extrapolation", cur <= raw + 0.23 * RATE);
        assertTrue("Stall cap should allow normal deep-buffer coast", cur >= raw + 0.20 * RATE);
    }

    @Test
    public void ignoresTransientZeroAudibleFrameMidPlayback() {
        AudioClockSmoother smoother = new AudioClockSmoother();
        long tNs = 3_000_000_000L;
        long raw = 48000L;
        long tapWritten = 96000L;
        double prev = smoother.update(raw, tapWritten, RATE, true, tNs);
        for (int i = 0; i < 5; i++) {
            tNs += FRAME_120HZ_NS;
            raw += 400L;
            prev = smoother.update(raw, tapWritten, RATE, true, tNs);
        }
        tNs += FRAME_120HZ_NS;
        double afterZero = smoother.update(0L, tapWritten, RATE, true, tNs);
        assertTrue("Transient zero rawAudible mid-playback must not snap backward", afterZero >= prev);
    }

    @Test
    public void snapsOnSmallSeekWhilePaused() {
        AudioClockSmoother smoother = new AudioClockSmoother();
        long tNs = 4_000_000_000L;
        assertEquals(96000.0, smoother.update(96000L, 140000L, RATE, true, tNs), 0.01);

        // Small forward seek (+100 ms = 4800 frames, well below 500 ms hard-snap threshold) while paused.
        tNs += 100_000_000L;
        assertEquals(100800.0, smoother.update(100800L, 140000L, RATE, false, tNs), 0.01);

        // Small backward seek (-200 ms = 9600 frames) while paused.
        tNs += 100_000_000L;
        assertEquals(91200.0, smoother.update(91200L, 140000L, RATE, false, tNs), 0.01);

        // Transient zero while paused keeps the current frame.
        tNs += 100_000_000L;
        assertEquals(91200.0, smoother.update(0L, 140000L, RATE, false, tNs), 0.01);
    }
}
