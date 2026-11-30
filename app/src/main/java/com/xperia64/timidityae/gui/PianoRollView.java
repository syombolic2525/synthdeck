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
 * Scrolling piano roll fed by JNIHandler.getActiveNotes(). One column per
 * poll (~60 ms), so the visible span is roughly the last four seconds.
 */
public class PianoRollView extends View {

	public static final int NOTE_LOW = 21;
	public static final int NOTE_HIGH = 108;
	private static final int COLS = 72;

	private static final int[] CHANNEL_COLORS = {
			0xFFFF8A80, 0xFF80D8FF, 0xFFFFD180, 0xFFB9F6CA,
			0xFFEA80FC, 0xFFFFE57F, 0xFFA7FFEB, 0xFFF4B400,
			0xFF8C9EFF, 0xFFCCFF90, 0xFFFF9E80, 0xFF82B1FF,
			0xFFB388FF, 0xFF69F0AE, 0xFFFF80AB, 0xFF84FFFF
	};

	private final byte[] history = new byte[COLS * 128];
	private final Paint paint = new Paint();
	private int head;

	public PianoRollView(Context context) {
		super(context);
		init();
	}

	public PianoRollView(Context context, AttributeSet attrs) {
		super(context, attrs);
		init();
	}

	private void init() {
		java.util.Arrays.fill(history, (byte) -1);
		paint.setStyle(Paint.Style.FILL);
	}

	/** Adds one time slice; each set bit in masks becomes a coloured note cell. */
	public void push(int[] masks) {
		head = (head + 1) % COLS;
		final int base = head * 128;
		java.util.Arrays.fill(history, base, base + 128, (byte) -1);
		if (masks != null) {
			for (int ch = 0; ch < masks.length / 4 && ch < 16; ch++) {
				for (int w = 0; w < 4; w++) {
					int bits = masks[ch * 4 + w];
					while (bits != 0) {
						int bit = Integer.numberOfTrailingZeros(bits);
						bits &= bits - 1;
						int note = w * 32 + bit;
						if (history[base + note] == -1) history[base + note] = (byte) ch;
					}
				}
			}
		}
		postInvalidateOnAnimation();
	}

	@Override
	protected void onDraw(Canvas canvas) {
		final int w = getWidth();
		final int h = getHeight();
		if (w <= 0 || h <= 0) return;
		final float colW = (float) w / COLS;
		final float rowH = (float) h / (NOTE_HIGH - NOTE_LOW + 1);
		canvas.drawColor(Color.rgb(24, 24, 28));
		paint.setColor(Color.rgb(42, 42, 48));
		for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
			int pc = n % 12;
			if (pc == 1 || pc == 3 || pc == 6 || pc == 8 || pc == 10) {
				float y = h - (n - NOTE_LOW + 1) * rowH;
				canvas.drawRect(0, y, w, y + rowH, paint);
			}
		}
		for (int c = 0; c < COLS; c++) {
			int col = (head + 1 + c) % COLS;
			int base = col * 128;
			float x = c * colW;
			for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
				byte ch = history[base + n];
				if (ch < 0) continue;
				paint.setColor(CHANNEL_COLORS[ch & 15]);
				float y = h - (n - NOTE_LOW + 1) * rowH;
				canvas.drawRect(x, y, x + colW + 0.5f, y + rowH, paint);
			}
		}
	}
}
