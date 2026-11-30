/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui;

/**
 * Keeps the most recent slice of engine PCM for visualisers. The audio thread
 * only copies the tail of each buffer while a visualiser is attached, and the
 * view reads a snapshot without holding a lock.
 */
public final class AudioTap {

	public static final int FFT_SIZE = 2048;
	private static final float[] SAMPLES = new float[FFT_SIZE];
	private static volatile boolean fresh;
	private static volatile boolean enabled;

	private AudioTap() {
	}

	public static void setEnabled(boolean on) {
		enabled = on;
		if (!on) fresh = false;
	}

	public static boolean isEnabled() {
		return enabled;
	}

	/** Called from JNIHandler.buffit with 16-bit little-endian stereo PCM. */
	public static void feed(byte[] data, int length) {
		if (!enabled || data == null || length < 4) return;
		final int frames = length / 4;
		final int start = Math.max(0, frames - FFT_SIZE);
		for (int i = 0; i < FFT_SIZE; i++) {
			final int f = start + i;
			float v = 0f;
			if (f < frames) {
				final int idx = f * 4;
				final int l = (data[idx + 1] << 8) | (data[idx] & 0xff);
				final int r = (data[idx + 3] << 8) | (data[idx + 2] & 0xff);
				v = ((short) l + (short) r) / 65536f;
			}
			SAMPLES[i] = v;
		}
		fresh = true;
	}

	public static boolean take(float[] out) {
		if (!fresh || out == null) return false;
		System.arraycopy(SAMPLES, 0, out, 0, Math.min(out.length, FFT_SIZE));
		fresh = false;
		return true;
	}
}
