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
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

/**
 * Studio log-spaced FFT spectrum analyser with smooth gradient bars, floating
 * peak-hold caps, dB gridlines, and frequency labels.
 */
public class SpectrumView extends View {

	private static final int FFT_N = 1024;
	private static final int BANDS = 44;
	private static final float F_LOW = 40f;
	private static final float F_HIGH = 16000f;
	private static final String[] AXIS_LABELS = {"60Hz", "250Hz", "1kHz", "4kHz", "12kHz"};
	private static final float[] AXIS_FREQS = {60f, 250f, 1000f, 4000f, 12000f};

	private final float[] window = new float[FFT_N];
	private final float[] re = new float[FFT_N];
	private final float[] im = new float[FFT_N];
	private final float[] levels = new float[BANDS];
	private final float[] peaks = new float[BANDS];
	private final float[] snapshot = new float[AudioTap.FFT_SIZE];
	private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint peakPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint gridPaint = new Paint();
	private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final RectF barRect = new RectF();
	private int cachedHeight = -1;
	private int sampleRate = 48000;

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
		barPaint.setStyle(Paint.Style.FILL);
		peakPaint.setStyle(Paint.Style.FILL);
		peakPaint.setColor(0xFFEAF6FF);
		gridPaint.setColor(0x229AA8C0);
		gridPaint.setStrokeWidth(1f);
		labelPaint.setColor(0xAA9BA6B8);
		labelPaint.setTextAlign(Paint.Align.CENTER);
		labelPaint.setTextSize(getResources().getDisplayMetrics().scaledDensity * 9.5f);
	}

	public void setSampleRate(int rate) {
		if (rate > 8000) sampleRate = rate;
	}

	public void update() {
		if (!AudioTap.take(snapshot)) {
			for (int i = 0; i < BANDS; i++) {
				levels[i] *= 0.84f;
				peaks[i] = Math.max(levels[i], peaks[i] - 0.015f);
			}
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
			final float mag = sum / (bin1 - bin0 + 1) / FFT_N * 4.5f;
			final float db = (float) (20.0 * Math.log10(mag + 1e-7));
			final float norm = Math.max(0f, Math.min(1f, (db + 76f) / 76f));
			levels[b] = norm > levels[b] ? levels[b] + (norm - levels[b]) * 0.65f : levels[b] * 0.82f;
			if (levels[b] >= peaks[b]) {
				peaks[b] = levels[b];
			} else {
				peaks[b] = Math.max(levels[b], peaks[b] - 0.014f);
			}
		}
		postInvalidateOnAnimation();
	}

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

		final float density = getResources().getDisplayMetrics().density;
		final float axisH = labelPaint.getTextSize() * 1.8f;
		final float plotH = Math.max(1f, h - axisH);

		if (cachedHeight != (int) plotH) {
			cachedHeight = (int) plotH;
			barPaint.setShader(new LinearGradient(
					0, plotH, 0, 0,
					new int[]{0xFF1DE9B6, 0xFF38BDF8, 0xFFFBBF24, 0xFFFF5252},
					new float[]{0f, 0.45f, 0.78f, 1f},
					Shader.TileMode.CLAMP));
		}

		canvas.drawColor(Color.rgb(15, 18, 24));

		// Horizontal dB reference lines
		for (int g = 1; g <= 3; g++) {
			float y = plotH * g / 4f;
			canvas.drawLine(0, y, w, y, gridPaint);
		}

		final float barW = (float) w / BANDS;
		final float gap = Math.max(1.2f, barW * 0.14f);
		final float radius = Math.min(3f * density, barW * 0.35f);
		final float capH = Math.max(2f, 2.2f * density);

		for (int b = 0; b < BANDS; b++) {
			final float x0 = b * barW + gap;
			final float x1 = (b + 1) * barW - gap;
			final float level = levels[b];
			if (level > 0.01f) {
				final float top = plotH * (1f - level);
				barRect.set(x0, top, x1, plotH);
				canvas.drawRoundRect(barRect, radius, radius, barPaint);
			}
			final float pk = peaks[b];
			if (pk > 0.02f) {
				final float py = Math.max(0f, plotH * (1f - pk) - capH);
				barRect.set(x0, py, x1, py + capH);
				canvas.drawRoundRect(barRect, radius * 0.5f, radius * 0.5f, peakPaint);
			}
		}

		// Frequency axis labels
		final double logSpan = Math.log(F_HIGH / F_LOW);
		final float textY = h - axisH * 0.25f;
		for (int i = 0; i < AXIS_FREQS.length; i++) {
			float t = (float) (Math.log(AXIS_FREQS[i] / F_LOW) / logSpan);
			float x = Math.max(20f * density, Math.min(w - 20f * density, t * w));
			canvas.drawText(AXIS_LABELS[i], x, textY, labelPaint);
		}
	}
}
