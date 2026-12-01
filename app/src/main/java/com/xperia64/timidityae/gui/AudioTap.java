/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui;

import java.util.Arrays;

/**
 * Rolling ring buffer of the most recent {@link #FFT_SIZE} mono-mixed PCM
 * samples for real-time visualisers (Spectrum / Oscilloscope).
 *
 * <p>Works identically whether the engine delivers large TiMidity++ chunks,
 * 1024-frame FluidSynth blocks, synthesized-mono TiMidity++ buffers, or
 * 16-bit {@code short[]} SoX chunks: the newest {@code FFT_SIZE} samples
 * are always contiguous at the tail of {@link #take(float[])}.</p>
 */
public final class AudioTap {

	public static final int FFT_SIZE = 2048;
	private static final float[] RING = new float[FFT_SIZE];
	private static final Object LOCK = new Object();
	private static int writePos;
	private static volatile boolean fresh;
	private static volatile boolean enabled;

	private AudioTap() {
	}

	public static void setEnabled(boolean on) {
		enabled = on;
		if (!on) {
			synchronized (LOCK) {
				Arrays.fill(RING, 0f);
				writePos = 0;
				fresh = false;
			}
		}
	}

	public static boolean isEnabled() {
		return enabled;
	}

	/** Stereo 16-bit little-endian PCM convenience overload (backwards-compatible). */
	public static void feed(byte[] data, int length) {
		feed(data, length, false);
	}

	/** Called from JNIHandler.buffit with 16-bit little-endian stereo or mono PCM. */
	public static void feed(byte[] data, int length, boolean isMono) {
		if (!enabled || data == null) return;
		final int stride = isMono ? 2 : 4;
		if (length < stride) return;
		final int frames = length / stride;
		final int start = Math.max(0, frames - FFT_SIZE);
		synchronized (LOCK) {
			int wp = writePos;
			for (int f = start; f < frames; f++) {
				final int idx = f * stride;
				float v;
				if (isMono) {
					final short s = (short) ((data[idx + 1] << 8) | (data[idx] & 0xff));
					v = s / 32768f;
				} else {
					final short l = (short) ((data[idx + 1] << 8) | (data[idx] & 0xff));
					final short r = (short) ((data[idx + 3] << 8) | (data[idx + 2] & 0xff));
					v = (l + r) / 65536f;
				}
				RING[wp] = v;
				if (++wp >= FFT_SIZE) wp = 0;
			}
			writePos = wp;
			fresh = true;
		}
	}

	/** Called from JNIHandler.buffsox / FluidSynth direct short[] output. */
	public static void feedShorts(short[] data, int sampleCount, int channels) {
		if (!enabled || data == null || sampleCount <= 0) return;
		final int ch = channels <= 1 ? 1 : 2;
		final int frames = sampleCount / ch;
		if (frames <= 0) return;
		final int start = Math.max(0, frames - FFT_SIZE);
		synchronized (LOCK) {
			int wp = writePos;
			for (int f = start; f < frames; f++) {
				float v;
				if (ch == 1) {
					v = data[f] / 32768f;
				} else {
					int idx = f * 2;
					v = (data[idx] + data[idx + 1]) / 65536f;
				}
				RING[wp] = v;
				if (++wp >= FFT_SIZE) wp = 0;
			}
			writePos = wp;
			fresh = true;
		}
	}

	/** Copies the latest {@code FFT_SIZE} samples chronologically into {@code out}. */
	public static boolean take(float[] out) {
		if (!fresh || out == null || out.length == 0) return false;
		final int want = Math.min(out.length, FFT_SIZE);
		synchronized (LOCK) {
			if (!fresh) return false;
			int start = (writePos - want + FFT_SIZE) % FFT_SIZE;
			int first = Math.min(want, FFT_SIZE - start);
			System.arraycopy(RING, start, out, 0, first);
			if (first < want) {
				System.arraycopy(RING, 0, out, first, want - first);
			}
			fresh = false;
			return true;
		}
	}
}
