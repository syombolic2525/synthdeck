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
 * Per-channel activity meter for the TiMidity++ engine. The engine exposes a
 * voice count for every MIDI channel; this view smooths those counts into a
 * decaying bar per channel so the 32 channel mixer has a live display instead
 * of the placeholder that used to sit on this page (audit: dead MeterFragment).
 */
public class LevelMeterView extends View {

	private static final int COLUMNS = 16;
	private static final float ATTACK = 0.45f;
	private static final float DECAY = 0.08f;
	/** Voice count that fills a bar completely. */
	private static final float FULL_SCALE_VOICES = 8f;

	private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint hotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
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
		barPaint.setColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimary, 0xFF0B57D0));
		hotPaint.setColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorError, 0xFFBA1A1A));
		trackPaint.setColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOutlineVariant, 0xFF44474E));
		trackPaint.setAlpha(70);
		labelPaint.setColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF43474E));
		labelPaint.setTextAlign(Paint.Align.CENTER);
		labelPaint.setTextSize(getResources().getDisplayMetrics().scaledDensity * 10f);
	}

	/** Called from the UI thread with the engine's raw channel voice counts. */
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
			else peak[i] = Math.max(level[i], peak[i] - 0.02f);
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
		float labelH = labelPaint.getTextSize() * 1.4f;
		float rowH = (getHeight() - getPaddingTop() - getPaddingBottom()) / (float) rows;
		float usable = rowH - labelH;
		float width = getWidth() - getPaddingLeft() - getPaddingRight();
		float slot = width / (float) COLUMNS;
		float barW = slot * 0.62f;

		for (int i = 0; i < n; i++) {
			int row = i / COLUMNS;
			int col = i % COLUMNS;
			float left = getPaddingLeft() + col * slot + (slot - barW) / 2f;
			float top = getPaddingTop() + row * rowH;
			float bottom = top + usable;

			cell.set(left, top, left + barW, bottom);
			canvas.drawRoundRect(cell, barW * 0.3f, barW * 0.3f, trackPaint);

			float h = usable * Math.max(0f, Math.min(1f, level[i]));
			if (h > 1f) {
				cell.set(left, bottom - h, left + barW, bottom);
				canvas.drawRoundRect(cell, barW * 0.3f, barW * 0.3f, level[i] > 0.85f ? hotPaint : barPaint);
			}
			if (peak[i] > 0.01f) {
				float py = bottom - usable * Math.min(1f, peak[i]);
				canvas.drawRect(left, py - 2f, left + barW, py, hotPaint);
			}

			canvas.drawText(Integer.toString(i + 1), left + barW / 2f, bottom + labelH * 0.8f, labelPaint);
		}
	}
}
