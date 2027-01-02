/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 * <p>
 * This program is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation, either version 2 of the License, or (at your option) any later
 * version.
 ******************************************************************************/
package com.xperia64.timidityae.gui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

import com.xperia64.timidityae.synth.MidiTextExtractor;

import java.util.Arrays;

/**
 * Compact backlit LCD strip rendering Roland GS (amber) and Yamaha XG (lime)
 * 16x16 dot-matrix bitmaps and 32-char display messages.
 */
public class MidiLcdView extends View {

	private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint dotOffPaint = new Paint();
	private final Paint dotOnPaint = new Paint();
	private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final RectF cardRect = new RectF();

	private MidiTextExtractor.LcdSystem system = MidiTextExtractor.LcdSystem.NONE;
	private int[] bitmapRows;
	private String displayText = "";
	private final float dp;

	public MidiLcdView(Context context) {
		this(context, null);
	}

	public MidiLcdView(Context context, AttributeSet attrs) {
		this(context, attrs, 0);
	}

	public MidiLcdView(Context context, AttributeSet attrs, int defStyleAttr) {
		super(context, attrs, defStyleAttr);
		dp = context.getResources().getDisplayMetrics().density;
		bgPaint.setStyle(Paint.Style.FILL);
		borderPaint.setStyle(Paint.Style.STROKE);
		borderPaint.setStrokeWidth(Math.max(1f, dp));
		badgePaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
		badgePaint.setTextSize(10f * dp);
		textPaint.setTypeface(Typeface.MONOSPACE);
		textPaint.setTextSize(12.5f * dp);
	}

	public void setLcdState(MidiTextExtractor.LcdState state) {
		MidiTextExtractor.LcdSystem nextSys = state != null ? state.system : MidiTextExtractor.LcdSystem.NONE;
		String nextText = state != null ? state.decodeText() : "";
		int[] nextBmp = state != null ? state.bitmapRows : null;
		boolean same = (nextSys == system)
				&& nextText.equals(displayText)
				&& Arrays.equals(nextBmp, bitmapRows);
		if (same) return;
		system = nextSys;
		displayText = nextText;
		bitmapRows = nextBmp != null ? Arrays.copyOf(nextBmp, nextBmp.length) : null;
		invalidate();
	}

	@Override
	protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
		int desiredH = Math.round(74f * dp);
		int w = MeasureSpec.getSize(widthMeasureSpec);
		int h = resolveSize(desiredH, heightMeasureSpec);
		setMeasuredDimension(w, h);
	}

	@Override
	protected void onDraw(Canvas canvas) {
		super.onDraw(canvas);
		int w = getWidth();
		int h = getHeight();
		if (w <= 0 || h <= 0 || system == MidiTextExtractor.LcdSystem.NONE) return;

		boolean isXg = (system == MidiTextExtractor.LcdSystem.XG);
		int bgColor = isXg ? 0xFF1A2812 : 0xFF2B1A08;
		int borderColor = isXg ? 0xFF5A8A24 : 0xFFB06818;
		int dotOffColor = isXg ? 0xFF243919 : 0xFF3C250B;
		int dotOnColor = isXg ? 0xFFB8F238 : 0xFFFFAD33;
		int textColor = isXg ? 0xFFD0FF66 : 0xFFFFC266;

		float pad = 2f * dp;
		cardRect.set(pad, pad, w - pad, h - pad);
		float radius = 8f * dp;
		bgPaint.setColor(bgColor);
		borderPaint.setColor(borderColor);
		canvas.drawRoundRect(cardRect, radius, radius, bgPaint);
		canvas.drawRoundRect(cardRect, radius, radius, borderPaint);

		float innerPad = 8f * dp;
		float gridSize = Math.min(h - innerPad * 2f, 56f * dp);
		float cell = gridSize / 16f;
		float gap = Math.max(0.6f, cell * 0.18f);
		float gx = innerPad + 2f * dp;
		float gy = (h - gridSize) * 0.5f;

		dotOffPaint.setColor(dotOffColor);
		dotOnPaint.setColor(dotOnColor);
		for (int row = 0; row < 16; row++) {
			int bits = (bitmapRows != null && row < bitmapRows.length) ? bitmapRows[row] : 0;
			float y0 = gy + row * cell;
			float y1 = y0 + cell - gap;
			for (int col = 0; col < 16; col++) {
				float x0 = gx + col * cell;
				float x1 = x0 + cell - gap;
				boolean on = (bits & (1 << (15 - col))) != 0;
				canvas.drawRect(x0, y0, x1, y1, on ? dotOnPaint : dotOffPaint);
			}
		}

		float tx = gx + gridSize + 12f * dp;
		float maxTextW = Math.max(0f, w - tx - innerPad);

		badgePaint.setColor(dotOnColor);
		String badge = isXg ? "XG LCD" : "GS LCD";
		canvas.drawText(badge, tx, gy + 10f * dp, badgePaint);

		textPaint.setColor(textColor);
		String shown = displayText.isEmpty() ? (bitmapRows != null ? "● 16×16 DOT MATRIX" : "") : displayText;
		if (!shown.isEmpty() && maxTextW > 10f) {
			String line1 = shown;
			String line2 = "";
			int nl = shown.indexOf('\n');
			if (nl >= 0) {
				line1 = shown.substring(0, nl).trim();
				line2 = shown.substring(nl + 1).replace('\n', ' ').trim();
			} else if (shown.length() > 16) {
				line1 = shown.substring(0, 16);
				line2 = shown.substring(16).trim();
			}
			line1 = ellipsize(line1, textPaint, maxTextW);
			canvas.drawText(line1, tx, gy + 29f * dp, textPaint);
			if (!line2.isEmpty()) {
				line2 = ellipsize(line2, textPaint, maxTextW);
				canvas.drawText(line2, tx, gy + 47f * dp, textPaint);
			}
		}
	}

	private static String ellipsize(String s, Paint p, float maxW) {
		if (s == null || s.isEmpty()) return "";
		if (p.measureText(s) <= maxW) return s;
		int count = p.breakText(s, true, Math.max(0f, maxW - p.measureText("…")), null);
		return count > 0 ? s.substring(0, count) + "…" : "";
	}
}
