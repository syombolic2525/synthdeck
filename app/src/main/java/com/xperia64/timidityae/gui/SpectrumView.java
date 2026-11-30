/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/**
 * Log-spaced FFT analyser over the engine's most recent PCM. The FFT runs on
 * the view's polling thread, not on the audio thread.
 */
public class SpectrumView extends View {

	private static final int FFT_N = 1024;
	private static final int BANDS = 48;
	private static final float F_LOW = 40f;
	private static final float F_HIGH = 16000f;

	private final float[] window = new float[FFT_N];
	private final float[] re = new float[FFT_N];
	private final float[] im = new float[FFT_N];
	private final float[] levels = new float[BANDS];
	private final float[] snapshot = new float[AudioTap.FFT_SIZE];
	private final Paint paint = new Paint();
	private int sampleRate = 44100;

	public SpectrumView(Context context) {
		super(context);
		init();
	}

	public SpectrumView(Context context, AttributeSet attrs) {
		super(context, attrs);
		init();
	}

	private void init() {
		for (int i = 0; i < FFT_N; i++) {
			window[i] = (float) (0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / (FFT_N - 1)));
		}
		paint.setStyle(Paint.Style.FILL);
	}

	public void setSampleRate(int rate) {
		if (rate > 8000) sampleRate = rate;
	}

	/** Pulls one snapshot and refreshes the bars; call from the UI thread. */
	public void update() {
		if (!AudioTap.take(snapshot)) {
			for (int i = 0; i < BANDS; i++) levels[i] *= 0.85f;
			postInvalidateOnAnimation();
			return;
		}
		final int offset = AudioTap.FFT_SIZE - FFT_N;
		for (int i = 0; i < FFT_N; i++) {
			re[i] = snapshot[offset + i] * window[i];
			im[i] = 0f;
		}
		fft(re, im);
		for (int b = 0; b < BANDS; b++) {
			final double f0 = F_LOW * Math.pow(F_HIGH / F_LOW, (double) b / BANDS);
			final double f1 = F_LOW * Math.pow(F_HIGH / F_LOW, (double) (b + 1) / BANDS);
			int bin0 = Math.max(1, (int) (f0 * FFT_N / sampleRate));
			int bin1 = Math.min(FFT_N / 2 - 1, Math.max(bin0, (int) (f1 * FFT_N / sampleRate)));
			float sum = 0f;
			for (int k = bin0; k <= bin1; k++) {
				sum += (float) Math.sqrt(re[k] * re[k] + im[k] * im[k]);
			}
			final float mag = sum / (bin1 - bin0 + 1) / FFT_N * 4f;
			final float db = (float) (20.0 * Math.log10(mag + 1e-7));
			final float norm = Math.max(0f, Math.min(1f, (db + 80f) / 80f));
			levels[b] = Math.max(norm, levels[b] * 0.8f);
		}
		postInvalidateOnAnimation();
	}

	/** In-place iterative radix-2 FFT (n is a power of two). */
	private static void fft(float[] re, float[] im) {
		final int n = re.length;
		for (int i = 1, j = 0; i < n; i++) {
			int bit = n >> 1;
			for (; (j & bit) != 0; bit >>= 1) j ^= bit;
			j ^= bit;
			if (i < j) {
				float t = re[i]; re[i] = re[j]; re[j] = t;
				t = im[i]; im[i] = im[j]; im[j] = t;
			}
		}
		for (int len = 2; len <= n; len <<= 1) {
			final double ang = -2.0 * Math.PI / len;
			final float wr = (float) Math.cos(ang);
			final float wi = (float) Math.sin(ang);
			for (int i = 0; i < n; i += len) {
				float cr = 1f, ci = 0f;
				for (int k = 0; k < len / 2; k++) {
					final int a = i + k;
					final int b = a + len / 2;
					final float tr = re[b] * cr - im[b] * ci;
					final float ti = re[b] * ci + im[b] * cr;
					re[b] = re[a] - tr;
					im[b] = im[a] - ti;
					re[a] += tr;
					im[a] += ti;
					final float ncr = cr * wr - ci * wi;
					ci = cr * wi + ci * wr;
					cr = ncr;
				}
			}
		}
	}

	@Override
	protected void onDraw(Canvas canvas) {
		final int w = getWidth();
		final int h = getHeight();
		if (w <= 0 || h <= 0) return;
		canvas.drawColor(Color.rgb(20, 22, 26));
		final float barW = (float) w / BANDS;
		for (int b = 0; b < BANDS; b++) {
			final float level = levels[b];
			if (level <= 0.01f) continue;
			final float top = h * (1f - level);
			paint.setColor(barColor(b / (float) BANDS));
			canvas.drawRect(b * barW + 1f, top, (b + 1) * barW - 1f, h, paint);
		}
	}

	private static int barColor(float t) {
		// Green at the low end, amber in the middle, red at the top.
		int r = (int) (255 * Math.min(1f, t * 2f));
		int g = (int) (255 * Math.min(1f, 2f - t * 2f));
		return Color.rgb(Math.max(0, r), Math.max(60, g), 60);
	}
}
