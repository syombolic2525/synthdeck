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
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import com.google.android.material.color.MaterialColors;

/**
 * Segmented LED-style studio VU bargraph per MIDI channel with peak-hold caps.
 */
public class LevelMeterView extends View {

	private static final int COLUMNS = 16;
	private static final int SEGMENTS = 12;
	private static final float ATTACK = 0.52f;
	private static final float DECAY = 0.08f;
	private static final float FULL_SCALE_VOICES = 8f;

	private final Paint lowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint midPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint hotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint peakPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final RectF cell = new RectF();

	private int[] voices = new int[0];
	private float[] level = new float[0];
	private float[] peak = new float[0];
	private boolean active = false;

	public LevelMeterView(Context context) {
		super(context);
		init();
	}

	public LevelMeterView(Context context, AttributeSet attrs) {
		super(context, attrs);
		init();
	}

	public LevelMeterView(Context context, AttributeSet attrs, int defStyle) {
		super(context, attrs, defStyle);
		init();
	}

	private void init() {
		lowPaint.setColor(0xFF10B981);   // studio emerald
		midPaint.setColor(0xFFF59E0B);   // warm amber
		hotPaint.setColor(0xFFEF4444);   // coral red
		peakPaint.setColor(0xFFFFFFFF);
		trackPaint.setColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOutlineVariant, 0xFF44474E));
		trackPaint.setAlpha(60);
		labelPaint.setColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF8D9199));
		labelPaint.setTextAlign(Paint.Align.CENTER);
		labelPaint.setTextSize(getResources().getDisplayMetrics().scaledDensity * 9.5f);
	}

	public void setActivity(int[] src, int count) {
		if (src == null) return;
		int n = Math.min(count, src.length);
		if (voices.length != n) {
			voices = new int[n];
			level = new float[n];
			peak = new float[n];
		}
		boolean any = false;
		for (int i = 0; i < n; i++) {
			voices[i] = src[i];
			float target = Math.min(1f, src[i] / FULL_SCALE_VOICES);
			if (target > level[i]) {
				level[i] += (target - level[i]) * ATTACK;
			} else {
				level[i] -= DECAY * (1f - level[i] * 0.5f);
				if (level[i] < target) level[i] = target;
				if (level[i] < 0f) level[i] = 0f;
			}
			if (level[i] > peak[i]) peak[i] = level[i];
			else peak[i] = Math.max(level[i], peak[i] - 0.018f);
			if (src[i] > 0) any = true;
		}
		active = any;
		invalidate();
	}

	public boolean hasActivity() {
		return active;
	}

	@Override
	protected void onDraw(Canvas canvas) {
		super.onDraw(canvas);
		int n = voices.length;
		if (n == 0) return;
		int rows = (n + COLUMNS - 1) / COLUMNS;
		float labelH = labelPaint.getTextSize() * 1.45f;
		float rowH = (getHeight() - getPaddingTop() - getPaddingBottom()) / (float) rows;
		float usable = Math.max(8f, rowH - labelH);
		float width = getWidth() - getPaddingLeft() - getPaddingRight();
		float slot = width / (float) COLUMNS;
		float barW = slot * 0.66f;
		float segStep = usable / SEGMENTS;
		float segGap = Math.max(1.5f, segStep * 0.22f);
		float segH = Math.max(2f, segStep - segGap);
		float radius = Math.min(3f, barW * 0.25f);

		for (int i = 0; i < n; i++) {
			int row = i / COLUMNS;
			int col = i % COLUMNS;
			float left = getPaddingLeft() + col * slot + (slot - barW) / 2f;
			float top = getPaddingTop() + row * rowH;
			float bottom = top + usable;
			int litSegs = Math.round(Math.max(0f, Math.min(1f, level[i])) * SEGMENTS);
			int peakSeg = peak[i] > 0.03f ? Math.min(SEGMENTS - 1, Math.round(peak[i] * SEGMENTS) - 1) : -1;

			for (int s = 0; s < SEGMENTS; s++) {
				float syBottom = bottom - s * segStep;
				float syTop = syBottom - segH;
				cell.set(left, syTop, left + barW, syBottom);
				if (s < litSegs) {
					Paint p = (s >= SEGMENTS - 2) ? hotPaint : (s >= SEGMENTS - 5 ? midPaint : lowPaint);
					canvas.drawRoundRect(cell, radius, radius, p);
				} else if (s == peakSeg && peakSeg >= 0) {
					canvas.drawRoundRect(cell, radius, radius, (s >= SEGMENTS - 2) ? hotPaint : midPaint);
				} else {
					canvas.drawRoundRect(cell, radius, radius, trackPaint);
				}
			}
			canvas.drawText(Integer.toString(i + 1), left + barW / 2f, bottom + labelH * 0.78f, labelPaint);
		}
	}
}
