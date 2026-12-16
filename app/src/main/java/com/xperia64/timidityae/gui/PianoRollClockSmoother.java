/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui;

/**
 * Monotonic 60fps playhead smoother for lookahead Piano Roll rendering.
 *
 * <p>Interpolates between audio clock queries using frame deltas and playback
 * speed, subtracts downstream audio output latency (including Bluetooth
 * buffers), holds steady across transient seek gaps, and enforces strict
 * monotonicity during steady playback so engine jitter or mid-song Bluetooth
 * route transitions never jump the visual playhead backward.</p>
 */
public final class PianoRollClockSmoother {

	private static final double MIN_SPEED = 0.25;
	private static final double MAX_SPEED = 4.0;
	private static final long MAX_DT_MS = 100L;
	private static final double HARD_SNAP_THRESHOLD_MS = 700.0;
	private static final double PHASE_LOCK_GAIN = 0.14;
	/** Maximum forward extrapolation past the last real engine-clock update during an output stall. */
	private static final double MAX_STALL_EXTRAPOLATION_MS = 100.0;

	private double smoothMs = 0.0;
	private boolean initialized = false;
	private int lastEpoch = 0;
	private long lastRawEngineMs = Long.MIN_VALUE;
	private double lastProgressTargetMs = 0.0;

	public double update(long rawEngineMs, int clockEpoch, boolean playing, double speed, long dtMs, int outputLatencyMs) {
		double clampedSpeed = !Double.isFinite(speed) ? 1.0 : Math.max(MIN_SPEED, Math.min(MAX_SPEED, speed));
		long clampedDt = Math.max(0L, Math.min(MAX_DT_MS, dtMs));

		if (rawEngineMs < 0L) {
			return smoothMs;
		}

		double targetEarMs = Math.max(0.0, rawEngineMs - outputLatencyMs * clampedSpeed);

		if (!initialized || clockEpoch != lastEpoch) {
			smoothMs = targetEarMs;
			initialized = true;
			lastEpoch = clockEpoch;
			lastRawEngineMs = rawEngineMs;
			lastProgressTargetMs = targetEarMs;
			return smoothMs;
		}

		if (!playing) {
			smoothMs = targetEarMs;
			lastRawEngineMs = rawEngineMs;
			lastProgressTargetMs = targetEarMs;
			return smoothMs;
		}

		boolean engineMoved = rawEngineMs != lastRawEngineMs;
		if (engineMoved) {
			lastRawEngineMs = rawEngineMs;
			lastProgressTargetMs = targetEarMs;
			// The renderer may miss several vsyncs during startup or a tab change.
			// Resume on the measured audio position on the first returning frame.
			if (dtMs > MAX_DT_MS) {
				smoothMs = Math.abs(targetEarMs - smoothMs) > HARD_SNAP_THRESHOLD_MS
						? targetEarMs
						: Math.max(smoothMs, targetEarMs);
				return smoothMs;
			}
		}

		double predicted = smoothMs + clampedDt * clampedSpeed;
		double err = targetEarMs - predicted;
		if (engineMoved && Math.abs(err) > HARD_SNAP_THRESHOLD_MS) {
			smoothMs = targetEarMs;
		} else {
			double next = predicted + err * PHASE_LOCK_GAIN;
			if (!engineMoved) {
				double maxExtrapolated = lastProgressTargetMs + MAX_STALL_EXTRAPOLATION_MS * clampedSpeed;
				next = Math.min(next, maxExtrapolated);
			}
			smoothMs = Math.max(smoothMs, next);
		}
		return smoothMs;
	}

	public void reset() {
		smoothMs = 0.0;
		initialized = false;
		lastEpoch = 0;
		lastRawEngineMs = Long.MIN_VALUE;
		lastProgressTargetMs = 0.0;
	}

	public double currentMs() {
		return smoothMs;
	}
}
