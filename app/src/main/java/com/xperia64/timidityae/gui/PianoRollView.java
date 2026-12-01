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
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.synth.MidiNoteTimeline;

/**
 * 88-key Audio-Synced Studio Piano Roll.
 *
 * <p>When a parsed {@link MidiNoteTimeline} is attached (all standard MIDI /
 * .kar / .rmi files), upcoming notes glide smoothly toward the keyboard over a
 * 3-second lookahead window and strike the keyboard edge at the exact
 * millisecond the audio plays — lighting up the struck keys in real time.
 * Supports both Horizontal (left keyboard, right-to-left flow) and Vertical
 * Synthesia (bottom keyboard, top-to-bottom falling notes) orientations.</p>
 *
 * <p>For non-MIDI formats (MOD/XM/IT/S3M), falls back to live active-voice
 * masks emerging directly from the keyboard edge with zero delay.</p>
 */
public class PianoRollView extends View {

	public static final int NOTE_LOW = 21;   // A0
	public static final int NOTE_HIGH = 108; // C8 (88 keys)
	private static final int KEY_COUNT = NOTE_HIGH - NOTE_LOW + 1;
	private static final int WHITE_KEY_COUNT = 52;
	private static final float LOOKAHEAD_MS = 3000f;
	private static final int LIVE_COLS = 72;

	private static final int[] CHANNEL_COLORS = {
			0xFFFF6E6E, 0xFF56CCF2, 0xFFFFB74D, 0xFF69F0AE,
			0xFFCE93D8, 0xFFFFF176, 0xFF4DD0E1, 0xFFFF8A65,
			0xFF7986CB, 0xFFAED581, 0xFFF06292, 0xFF64B5F6,
			0xFFB388FF, 0xFF26A69A, 0xFFFFD54F, 0xFF84FFFF
	};

	// Precomputed horizontal (white-key index) mapping for vertical Synthesia mode
	private static final float[] KEY_LEFT_UNIT = new float[128];
	private static final float[] KEY_WIDTH_UNIT = new float[128];
	static {
		int whiteIdx = 0;
		for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
			if (!isBlackKey(n)) {
				KEY_LEFT_UNIT[n] = whiteIdx;
				KEY_WIDTH_UNIT[n] = 1.0f;
				whiteIdx++;
			} else {
				KEY_LEFT_UNIT[n] = whiteIdx - 0.34f;
				KEY_WIDTH_UNIT[n] = 0.68f;
			}
		}
	}

	// Timeline lookahead state
	private volatile MidiNoteTimeline timeline;
	private float playheadMs = 0f;
	private boolean verticalFalling = false;

	// Live fallback history (ring buffer; head = NOW at keyboard edge)
	private final byte[] history = new byte[LIVE_COLS * 128];
	private int head = 0;

	// Per-frame active key channel (-1 = not pressed)
	private final byte[] activeKeyChannel = new byte[128];

	private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint linePaint = new Paint();
	private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final RectF rect = new RectF();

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
		java.util.Arrays.fill(activeKeyChannel, (byte) -1);
		paint.setStyle(Paint.Style.FILL);
		glowPaint.setStyle(Paint.Style.FILL);
		linePaint.setStyle(Paint.Style.STROKE);
		linePaint.setStrokeWidth(1f);
		textPaint.setColor(0xAA9AA4B2);
		textPaint.setTextSize(getResources().getDisplayMetrics().scaledDensity * 8.5f);
	}

	public void setVerticalFalling(boolean vertical) {
		if (this.verticalFalling != vertical) {
			this.verticalFalling = vertical;
			postInvalidateOnAnimation();
		}
	}

	public boolean isVerticalFalling() {
		return verticalFalling;
	}

	/** Attaches a parsed SMF timeline for true lookahead sync (null = live fallback). */
	public void setTimeline(MidiNoteTimeline tl) {
		this.timeline = tl;
		java.util.Arrays.fill(history, (byte) -1);
		postInvalidateOnAnimation();
	}

	public boolean hasTimeline() {
		return timeline != null;
	}

	/** Updates the speaker-synced playhead position in milliseconds (60fps). */
	public void setPlayheadMs(float ms) {
		this.playheadMs = Math.max(0f, ms);
		postInvalidateOnAnimation();
	}

	/** Live fallback: records one current-moment slice emerging directly at the keyboard. */
	public void push(int[] masks) {
		head = (head + 1) % LIVE_COLS;
		final int base = head * 128;
		java.util.Arrays.fill(history, base, base + 128, (byte) -1);
		if (masks != null) {
			int maxCh = Math.min(32, masks.length / 4);
			for (int ch = 0; ch < maxCh; ch++) {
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

	private static boolean isBlackKey(int note) {
		int pc = note % 12;
		return pc == 1 || pc == 3 || pc == 6 || pc == 8 || pc == 10;
	}

	private static int channelColor(int ch, boolean muted) {
		int c = CHANNEL_COLORS[ch & 15];
		if (!muted) return c;
		return (c & 0x00FFFFFF) | 0x38000000;
	}

	@Override
	protected void onDraw(Canvas canvas) {
		final int w = getWidth();
		final int h = getHeight();
		if (w <= 0 || h <= 0) return;

		canvas.drawColor(Color.rgb(14, 16, 22));
		MidiNoteTimeline tl = this.timeline;
		if (verticalFalling) {
			drawVerticalSynthesia(canvas, w, h, tl);
		} else {
			drawHorizontalRoll(canvas, w, h, tl);
		}
	}

	/**
	 * Horizontal mode: vertical 88-key keyboard on LEFT, strike line at x=keyW.
	 * In lookahead mode, notes flow RIGHT -> LEFT and strike the keyboard at
	 * the exact millisecond they sound. In live fallback mode, notes emerge
	 * directly from the keyboard edge (x=keyW) and trail rightward.
	 */
	private void drawHorizontalRoll(Canvas canvas, int w, int h, MidiNoteTimeline tl) {
		final float density = getResources().getDisplayMetrics().density;
		final float keyW = Math.min(w * 0.13f, 32f * density);
		final float rollW = Math.max(1f, w - keyW);
		final float rowH = (float) h / KEY_COUNT;
		final float radius = Math.min(2.5f * density, rowH * 0.42f);

		// Background lanes & C-octave guidelines
		for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
			float y = h - (n - NOTE_LOW + 1) * rowH;
			if (isBlackKey(n)) {
				paint.setColor(Color.rgb(22, 25, 33));
				canvas.drawRect(keyW, y, w, y + rowH, paint);
			}
			if (n % 12 == 0) {
				linePaint.setColor(0x307EA6FF);
				canvas.drawLine(keyW, y + rowH, w, y + rowH, linePaint);
			}
		}

		// Subtle 1-second time-beat vertical gridlines
		linePaint.setColor(0x18FFFFFF);
		for (int s = 1; s < 3; s++) {
			float gx = keyW + rollW * (s / 3f);
			canvas.drawLine(gx, 0, gx, h, linePaint);
		}

		java.util.Arrays.fill(activeKeyChannel, (byte) -1);

		if (tl != null) {
			final float now = playheadMs;
			final float winEnd = now + LOOKAHEAD_MS;
			final int keyOff = JNIHandler.keyOffset;
			final int startIdx = tl.lowerBoundStartMs((int) Math.max(0f, now - tl.maxNoteDurationMs));
			for (int i = startIdx; i < tl.count; i++) {
				int sMs = tl.startMs[i];
				if (sMs > winEnd) break;
				int eMs = tl.endMs[i];
				if (eMs < now) continue;
				int ch = tl.channel[i] & 0xFF;
				int n = (tl.note[i] & 0xFF) + (ch == 9 ? 0 : keyOff);
				if (n < NOTE_LOW || n > NOTE_HIGH) continue;
				boolean muted = JNIHandler.isChannelMuted(ch);
				boolean sounding = (sMs <= now && eMs >= now);
				if (sounding && !muted) {
					activeKeyChannel[n] = (byte) ch;
				}
				float x0 = keyW + Math.max(0f, (sMs - now) / LOOKAHEAD_MS) * rollW;
				float x1 = keyW + Math.min(1f, (eMs - now) / LOOKAHEAD_MS) * rollW;
				if (x1 - x0 < 2.5f * density) x1 = x0 + 2.5f * density;
				float y = h - (n - NOTE_LOW + 1) * rowH;
				paint.setColor(channelColor(ch, muted));
				rect.set(x0, y + 0.4f, Math.min(w, x1), y + rowH - 0.4f);
				canvas.drawRoundRect(rect, radius, radius, paint);
				if (sounding && !muted) {
					glowPaint.setColor(0xAAFFFFFF);
					canvas.drawRect(keyW, y + 0.3f, keyW + 3f * density, y + rowH - 0.3f, glowPaint);
				}
			}
		} else {
			// Live fallback: head (NOW) at c=0 right against x=keyW, older trailing rightward
			final float colW = rollW / LIVE_COLS;
			final int liveBase = head * 128;
			System.arraycopy(history, liveBase, activeKeyChannel, 0, 128);
			for (int c = 0; c < LIVE_COLS; c++) {
				int col = (head - c + LIVE_COLS) % LIVE_COLS;
				int base = col * 128;
				float x = keyW + c * colW;
				for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
					byte ch = history[base + n];
					if (ch < 0) continue;
					paint.setColor(CHANNEL_COLORS[ch & 15]);
					float y = h - (n - NOTE_LOW + 1) * rowH;
					rect.set(x, y + 0.3f, x + colW + 0.6f, y + rowH - 0.3f);
					canvas.drawRoundRect(rect, radius, radius, paint);
				}
			}
		}

		// Left vertical piano keyboard strip with live strike illumination
		for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
			float y = h - (n - NOTE_LOW + 1) * rowH;
			byte liveCh = activeKeyChannel[n];
			boolean black = isBlackKey(n);
			if (liveCh >= 0) {
				paint.setColor(CHANNEL_COLORS[liveCh & 15]);
				canvas.drawRect(0, y, keyW - 1f, y + rowH, paint);
			} else if (black) {
				paint.setColor(Color.rgb(32, 36, 44));
				canvas.drawRect(0, y, keyW * 0.65f, y + rowH, paint);
				paint.setColor(Color.rgb(186, 194, 206));
				canvas.drawRect(keyW * 0.65f, y, keyW - 1f, y + rowH, paint);
			} else {
				paint.setColor(Color.rgb(232, 236, 242));
				canvas.drawRect(0, y, keyW - 1f, y + rowH - 0.5f, paint);
			}
			if (n % 12 == 0 && rowH * 3f >= textPaint.getTextSize()) {
				int oct = (n / 12) - 1;
				canvas.drawText("C" + oct, keyW + 5f * density, y + rowH - 1f, textPaint);
			}
		}
		// Crisp glowing strike line at keyboard edge
		linePaint.setColor(0x9990CAF9);
		linePaint.setStrokeWidth(1.5f * density);
		canvas.drawLine(keyW, 0, keyW, h, linePaint);
		linePaint.setStrokeWidth(1f);
	}

	/**
	 * Vertical Synthesia mode: horizontal 88-key piano keyboard along BOTTOM.
	 * Upcoming notes fall TOP -> BOTTOM and strike the keys at the exact
	 * millisecond the sound plays.
	 */
	private void drawVerticalSynthesia(Canvas canvas, int w, int h, MidiNoteTimeline tl) {
		final float density = getResources().getDisplayMetrics().density;
		final float keyH = Math.min(h * 0.22f, 52f * density);
		final float rollH = Math.max(1f, h - keyH);
		final float whiteW = (float) w / WHITE_KEY_COUNT;
		final float radius = Math.min(3f * density, whiteW * 0.35f);

		// Subtle C-octave vertical guide lines
		for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
			if (n % 12 == 0) {
				float gx = KEY_LEFT_UNIT[n] * whiteW;
				linePaint.setColor(0x287EA6FF);
				canvas.drawLine(gx, 0, gx, rollH, linePaint);
			}
		}
		// Subtle 1-second horizontal guide lines
		linePaint.setColor(0x18FFFFFF);
		for (int s = 1; s < 3; s++) {
			float gy = rollH * (1f - s / 3f);
			canvas.drawLine(0, gy, w, gy, linePaint);
		}

		java.util.Arrays.fill(activeKeyChannel, (byte) -1);

		if (tl != null) {
			final float now = playheadMs;
			final float winEnd = now + LOOKAHEAD_MS;
			final int keyOff = JNIHandler.keyOffset;
			final int startIdx = tl.lowerBoundStartMs((int) Math.max(0f, now - tl.maxNoteDurationMs));
			for (int i = startIdx; i < tl.count; i++) {
				int sMs = tl.startMs[i];
				if (sMs > winEnd) break;
				int eMs = tl.endMs[i];
				if (eMs < now) continue;
				int ch = tl.channel[i] & 0xFF;
				int n = (tl.note[i] & 0xFF) + (ch == 9 ? 0 : keyOff);
				if (n < NOTE_LOW || n > NOTE_HIGH) continue;
				boolean muted = JNIHandler.isChannelMuted(ch);
				boolean sounding = (sMs <= now && eMs >= now);
				if (sounding && !muted) {
					activeKeyChannel[n] = (byte) ch;
				}
				float yBottom = rollH - Math.max(0f, (sMs - now) / LOOKAHEAD_MS) * rollH;
				float yTop = rollH - Math.min(1f, (eMs - now) / LOOKAHEAD_MS) * rollH;
				if (yBottom - yTop < 3f * density) yTop = yBottom - 3f * density;
				float x0 = KEY_LEFT_UNIT[n] * whiteW + 0.4f;
				float x1 = (KEY_LEFT_UNIT[n] + KEY_WIDTH_UNIT[n]) * whiteW - 0.4f;
				paint.setColor(channelColor(ch, muted));
				rect.set(x0, Math.max(0f, yTop), x1, yBottom);
				canvas.drawRoundRect(rect, radius, radius, paint);
				if (sounding && !muted) {
					glowPaint.setColor(0xCCFFFFFF);
					canvas.drawRect(x0, rollH - 3f * density, x1, rollH, glowPaint);
				}
			}
		} else {
			// Live fallback: head (NOW) at bottom edge rising upward
			final float rowStep = rollH / LIVE_COLS;
			final int liveBase = head * 128;
			System.arraycopy(history, liveBase, activeKeyChannel, 0, 128);
			for (int c = 0; c < LIVE_COLS; c++) {
				int col = (head - c + LIVE_COLS) % LIVE_COLS;
				int base = col * 128;
				float yBottom = rollH - c * rowStep;
				float yTop = yBottom - rowStep;
				for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
					byte ch = history[base + n];
					if (ch < 0) continue;
					paint.setColor(CHANNEL_COLORS[ch & 15]);
					float x0 = KEY_LEFT_UNIT[n] * whiteW + 0.4f;
					float x1 = (KEY_LEFT_UNIT[n] + KEY_WIDTH_UNIT[n]) * whiteW - 0.4f;
					rect.set(x0, yTop, x1, yBottom + 0.6f);
					canvas.drawRoundRect(rect, radius, radius, paint);
				}
			}
		}

		// Draw white keys first
		for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
			if (isBlackKey(n)) continue;
			float x0 = KEY_LEFT_UNIT[n] * whiteW;
			float x1 = x0 + whiteW;
			byte liveCh = activeKeyChannel[n];
			paint.setColor(liveCh >= 0 ? CHANNEL_COLORS[liveCh & 15] : Color.rgb(236, 240, 246));
			canvas.drawRect(x0 + 0.4f, rollH, x1 - 0.4f, h, paint);
		}
		// Draw raised black keys on top
		final float blackH = keyH * 0.62f;
		for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
			if (!isBlackKey(n)) continue;
			float x0 = KEY_LEFT_UNIT[n] * whiteW;
			float x1 = x0 + KEY_WIDTH_UNIT[n] * whiteW;
			byte liveCh = activeKeyChannel[n];
			paint.setColor(liveCh >= 0 ? CHANNEL_COLORS[liveCh & 15] : Color.rgb(24, 28, 36));
			rect.set(x0, rollH, x1, rollH + blackH);
			canvas.drawRoundRect(rect, 1.5f * density, 1.5f * density, paint);
		}
		// Glowing strike line along top of keyboard
		linePaint.setColor(0x9990CAF9);
		linePaint.setStrokeWidth(1.5f * density);
		canvas.drawLine(0, rollH, w, rollH, linePaint);
		linePaint.setStrokeWidth(1f);
	}
}
