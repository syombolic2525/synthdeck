/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui;

/**
 * Sub-millisecond monotonic audio-frame clock smoother for real-time visualizers.
 *
 * <p>Android deep-buffer / power-saving {@link android.media.AudioTrack} instances
 * often advance {@code getPlaybackHeadPosition()} in coarse 40–100 ms steps.
 * Between hardware reports this smoother free-runs at the exact sample rate using
 * {@code System.nanoTime()}, and applies a rate-bounded soft-PLL phase correction
 * only when the underlying audible frame genuinely advances. This eliminates
 * sawtooth speed wobble, stall-then-jump stutter, and backward jitter while
 * staying safely within the PCM range already buffered in {@link AudioTap}.</p>
 */
final class AudioClockSmoother {
    private static final double HARD_SNAP_SEC = 0.50;
    private static final long MAX_GAP_NS = 250_000_000L;
    private static final double PHASE_TIME_CONSTANT_SEC = 0.22;
    private static final double MAX_SLOWDOWN_FRACTION = 0.25;
    private static final double MAX_SPEEDUP_FRACTION = 0.35;
    private static final double MAX_EXTRAPOLATE_SEC = 0.22;

    private boolean initialized;
    private double smoothFrame = Double.NaN;
    private long lastRawFrame;
    private long lastNs;
    private double filteredError;

    void reset() {
        initialized = false;
        smoothFrame = Double.NaN;
        lastRawFrame = 0L;
        lastNs = 0L;
        filteredError = 0.0;
    }

    boolean isInitialized() {
        return initialized;
    }

    double currentFrame() {
        return smoothFrame;
    }

    double update(long rawAudibleFrame, long tapWrittenFrame, int sampleRate, boolean playing, long nowNs) {
        if (sampleRate <= 0) {
            return initialized ? smoothFrame : rawAudibleFrame;
        }
        double hardSnapFrames = sampleRate * HARD_SNAP_SEC;
        // Hold cleanly during startup pre-roll, without snapping backward on transient 0 mid-playback.
        if (rawAudibleFrame <= 0L && (!initialized || lastRawFrame <= 0L)) {
            smoothFrame = rawAudibleFrame;
            lastRawFrame = rawAudibleFrame;
            lastNs = nowNs;
            filteredError = 0.0;
            initialized = true;
            return smoothFrame;
        }
        if (!initialized) {
            smoothFrame = rawAudibleFrame;
            lastRawFrame = rawAudibleFrame;
            lastNs = nowNs;
            filteredError = 0.0;
            initialized = true;
            return smoothFrame;
        }
        if (!playing) {
            lastNs = nowNs;
            filteredError = 0.0;
            if (rawAudibleFrame > 0L && Math.abs(rawAudibleFrame - smoothFrame) > hardSnapFrames) {
                smoothFrame = rawAudibleFrame;
                lastRawFrame = rawAudibleFrame;
            } else if (rawAudibleFrame > lastRawFrame) {
                lastRawFrame = rawAudibleFrame;
            }
            return smoothFrame;
        }

        long dtNs = Math.max(0L, nowNs - lastNs);
        lastNs = nowNs;

        // Genuine backward seek (> 500 ms), ignoring transient 0 mid-playback.
        if (rawAudibleFrame > 0L && rawAudibleFrame < lastRawFrame - hardSnapFrames) {
            smoothFrame = rawAudibleFrame;
            lastRawFrame = rawAudibleFrame;
            filteredError = 0.0;
            return smoothFrame;
        }

        // Long UI pause / resume gap (> 250 ms): resync cleanly without giant leap or stall.
        if (dtNs > MAX_GAP_NS) {
            if (rawAudibleFrame <= 0L) {
                filteredError = 0.0;
                return smoothFrame;
            }
            smoothFrame = Math.abs(rawAudibleFrame - smoothFrame) > hardSnapFrames
                    ? rawAudibleFrame
                    : Math.max(smoothFrame, rawAudibleFrame);
            lastRawFrame = rawAudibleFrame;
            filteredError = 0.0;
            return smoothFrame;
        }

        double dtSec = dtNs * 1e-9;
        double baseStep = dtSec * sampleRate;
        double predicted = smoothFrame + baseStep;

        if (rawAudibleFrame > lastRawFrame) {
            lastRawFrame = rawAudibleFrame;
            double err = rawAudibleFrame - predicted;
            if (Math.abs(err) > hardSnapFrames) {
                smoothFrame = rawAudibleFrame;
                filteredError = 0.0;
                return smoothFrame;
            }
            filteredError = filteredError * 0.4 + err * 0.6;
        }

        double alpha = 1.0 - Math.exp(-dtSec / PHASE_TIME_CONSTANT_SEC);
        double corr = filteredError * alpha;
        double minCorr = -MAX_SLOWDOWN_FRACTION * baseStep;
        double maxCorr = MAX_SPEEDUP_FRACTION * baseStep;
        corr = Math.max(minCorr, Math.min(maxCorr, corr));

        double next = smoothFrame + baseStep + corr;
        filteredError -= corr;

        double maxExtrapolate = lastRawFrame + MAX_EXTRAPOLATE_SEC * sampleRate;
        double maxAvailable = tapWrittenFrame > 0L
                ? Math.max((double) lastRawFrame, (double) tapWrittenFrame)
                : maxExtrapolate;
        double cap = Math.min(maxExtrapolate, maxAvailable);
        if (next > cap) {
            next = Math.max(smoothFrame, cap);
            filteredError = 0.0;
        }

        smoothFrame = Math.max(smoothFrame, next);
        return smoothFrame;
    }
}
