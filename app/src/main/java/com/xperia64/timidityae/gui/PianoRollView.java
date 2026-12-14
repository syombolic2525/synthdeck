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
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.synth.MidiNoteTimeline;

import java.util.Locale;

/**
 * 88-key Audio-Synced Studio Piano Roll.
 *
 * <p>Refined DAW-grade lookahead Piano Roll with true MIDI bar/beat gridlines,
 * slender velocity-weighted note bars with subtle specular edge shading,
 * sculpted ivory/ebony keyboard, and restrained strike illumination.</p>
 */
public class PianoRollView extends View {

	public static final int NOTE_LOW = 21;   // A0
	public static final int NOTE_HIGH = 108; // C8 (88 keys)
	public static final float BASE_LOOKAHEAD_MS = 3000f;
	public static final int SPEED_MIN_PERCENT = 20;
	public static final int SPEED_MAX_PERCENT = 200;
	public static final int SPEED_DEFAULT_PERCENT = 100;
	public static final int SPEED_STEP_PERCENT = 5;
	private static final int KEY_COUNT = NOTE_HIGH - NOTE_LOW + 1;
	private static final int WHITE_KEY_COUNT = 52;
	private static final int LIVE_COLS = 72;

	public interface OnSpeedChangeListener {
		void onSpeedChanged(int speedPercent, boolean finished);
	}

	// Refined, cohesive studio DAW channel palette (legible without neon glare)
	private static final int[] STUDIO = {
        0xff68e5d2,0xff91adff,0xffffbd74,0xffe9a0ff,0xff71cfff,0xffff8995,0xffa3eb95,0xfff7df80,
        0xffb49aff,0xffff9772,0xff61dba3,0xffe582c3,0xff83a1ed,0xfff2c692,0xffb5dc78,0xff83efff};
    private static final int[] OCEAN = {
        0xff5debdc,0xff5998ff,0xff94efac,0xffb6a3ff,0xff47caff,0xffb4ffec,0xff8ed9ef,0xff8b9af8,
        0xff6dd3a0,0xfff8db92,0xff64e9fa,0xff77a6ed,0xffb9fafa,0xff46bdb3,0xffa6beff,0xff5ad6e6};
    private static final int[] SUNSET = {
        0xffff937c,0xffffd48e,0xffdc8aff,0xffff739d,0xffb7a7ff,0xffffaf5c,0xfff9a6dc,0xffeed385,
        0xffa490ee,0xffff7054,0xffffa1a1,0xffe47dd0,0xffd89b81,0xfff9bdad,0xffffdcaf,0xffb58dcd};
    private int[] channelColors=STUDIO;
    private boolean keyLight=true;
    private final Paint bloom=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.Matrix bloomMatrix=new android.graphics.Matrix();
    private final android.graphics.RadialGradient[] lights=new android.graphics.RadialGradient[16];

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if(focused) refreshStyle();
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        refreshStyle();
    }
    private void refreshStyle() {
        android.content.SharedPreferences prefs=com.xperia64.timidityae.util.SettingsStorage.prefs(getContext());
        String palette=prefs.getString("studioPianoPalette","studio");
        keyLight=prefs.getBoolean("studioKeyLight",true);
        channelColors="classic".equals(palette)?CLASSIC:"sunset".equals(palette)?SUNSET:"ocean".equals(palette)?OCEAN:STUDIO;
        for(int i=0;i<16;i++){
            int rgb=channelColors[i]&0xffffff;
            lights[i]=new android.graphics.RadialGradient(0,0,1,rgb|0x99000000,rgb,android.graphics.Shader.TileMode.CLAMP);
        }
        invalidate();
    }
    private void light(Canvas canvas,int ch,float x,float y,float rx,float ry) {
        if(!keyLight || ch<0 || lights[ch&15]==null) return;
        bloomMatrix.setScale(rx,ry);
        bloomMatrix.postTranslate(x,y);
        lights[ch&15].setLocalMatrix(bloomMatrix);
        bloom.setShader(lights[ch&15]);
        canvas.drawRect(x-rx,y-ry,x+rx,y+ry,bloom);
    }
    private static final int[] CLASSIC = {
			0xFFEF6C70, 0xFF5ABCE8, 0xFFF2AE55, 0xFF66D9A3,
			0xFFC28FD9, 0xFFEAD96A, 0xFF52C7D6, 0xFFF08B67,
			0xFF8393DC, 0xFF9CCB74, 0xFFE56E9A, 0xFF6BAEEB,
			0xFFA988F2, 0xFF3CB8A8, 0xFFF0C65B, 0xFF7ADEE8
	};

	private static final float[] KEY_LEFT_UNIT = new float[128];
	private static final float[] KEY_WIDTH_UNIT = new float[128];
	private static final String[] OCTAVE_LABELS = new String[12];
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
		for (int octIdx = 0; octIdx < OCTAVE_LABELS.length; octIdx++) {
			OCTAVE_LABELS[octIdx] = "C" + (octIdx - 1);
		}
	}

	private volatile MidiNoteTimeline timeline;
	private volatile boolean timelinePending = false;
	private float playheadMs = 0f;
	private boolean verticalFalling = false;
	private int speedPercent = SPEED_DEFAULT_PERCENT;
	private float lookaheadMs = BASE_LOOKAHEAD_MS;
	private boolean forceRedraw = true;
	private float density = 1f;
	private ScaleGestureDetector scaleDetector;
	private float pinchSpeedFloat = SPEED_DEFAULT_PERCENT;
	private OnSpeedChangeListener speedChangeListener;

	private final byte[] history = new byte[LIVE_COLS * 128];
	private int head = 0;
	private final byte[] activeKeyChannel = new byte[128];
	private final long[] liveAttackMs = new long[128];
	private static final float ATTACK_FLASH_MS = 80f;

	private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint activeStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint linePaint = new Paint();
	private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final RectF rect = new RectF();

	public PianoRollView(Context context) {
		super(context);
		init(context);
	}

	public PianoRollView(Context context, AttributeSet attrs) {
		super(context, attrs);
		init(context);
	}

	private void init(Context context) {
		java.util.Arrays.fill(history, (byte) -1);
		java.util.Arrays.fill(activeKeyChannel, (byte) -1);
		density = Math.max(0.5f, getResources().getDisplayMetrics().density);
		float sp = getResources().getDisplayMetrics().scaledDensity;
		paint.setStyle(Paint.Style.FILL);
		glowPaint.setStyle(Paint.Style.FILL);
		activeStrokePaint.setStyle(Paint.Style.STROKE);
		activeStrokePaint.setStrokeWidth(Math.max(1f, 1.15f * density));
		activeStrokePaint.setColor(0xE0FFFFFF);
		linePaint.setStyle(Paint.Style.STROKE);
		linePaint.setStrokeWidth(1f);
		textPaint.setColor(0x9995A3B8);
		textPaint.setTextSize(sp * 8.2f);
		scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
			@Override
			public boolean onScaleBegin(ScaleGestureDetector detector) {
				pinchSpeedFloat = speedPercent;
				if (getParent() != null) {
					getParent().requestDisallowInterceptTouchEvent(true);
				}
				return true;
			}

			@Override
			public boolean onScale(ScaleGestureDetector detector) {
				float factor = detector.getScaleFactor();
				if (Float.isNaN(factor) || Float.isInfinite(factor) || factor <= 0f) return true;
				pinchSpeedFloat = Math.max(SPEED_MIN_PERCENT, Math.min(SPEED_MAX_PERCENT, pinchSpeedFloat * factor));
				int snapped = snapSpeedPercent(pinchSpeedFloat);
				if (snapped != speedPercent) {
					setSpeedPercent(snapped);
					if (speedChangeListener != null) {
						speedChangeListener.onSpeedChanged(snapped, false);
					}
				}
				return true;
			}

			@Override
			public void onScaleEnd(ScaleGestureDetector detector) {
				if (speedChangeListener != null) {
					speedChangeListener.onSpeedChanged(speedPercent, true);
				}
			}
		});
	}

	public static int clampSpeedPercent(int percent) {
		return Math.max(SPEED_MIN_PERCENT, Math.min(SPEED_MAX_PERCENT, percent));
	}

	public static int snapSpeedPercent(float percent) {
		int snapped = Math.round(percent / SPEED_STEP_PERCENT) * SPEED_STEP_PERCENT;
		return clampSpeedPercent(snapped);
	}

	public static float lookaheadMsForSpeedPercent(int percent) {
		return BASE_LOOKAHEAD_MS * 100f / clampSpeedPercent(percent);
	}

	public static String formatSpeedLabel(int percent) {
		int clamped = clampSpeedPercent(percent);
		if (clamped % 10 == 0) {
			return String.format(Locale.US, "%.1fx", clamped / 100f);
		}
		return String.format(Locale.US, "%.2fx", clamped / 100f);
	}

	public void setSpeedPercent(int percent) {
		int clamped = clampSpeedPercent(percent);
		float nextLookahead = lookaheadMsForSpeedPercent(clamped);
		if (this.speedPercent != clamped || Math.abs(this.lookaheadMs - nextLookahead) > 0.01f) {
			this.speedPercent = clamped;
			this.lookaheadMs = nextLookahead;
			this.forceRedraw = true;
			invalidate();
		}
	}

	public int getSpeedPercent() {
		return speedPercent;
	}

	public float getLookaheadMs() {
		return lookaheadMs;
	}

	public void setOnSpeedChangeListener(OnSpeedChangeListener listener) {
		this.speedChangeListener = listener;
	}

	@Override
	public boolean performClick() {
		return super.performClick();
	}

	@Override
	public boolean onTouchEvent(MotionEvent event) {
		if (scaleDetector == null || !isEnabled()) {
			return super.onTouchEvent(event);
		}
		int action = event.getActionMasked();
		if (event.getPointerCount() >= 2 && getParent() != null) {
			getParent().requestDisallowInterceptTouchEvent(true);
		} else if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) && getParent() != null) {
			getParent().requestDisallowInterceptTouchEvent(false);
		}
		boolean wasScaling = scaleDetector.isInProgress();
		scaleDetector.onTouchEvent(event);
		if (action == MotionEvent.ACTION_UP && !wasScaling && !scaleDetector.isInProgress()) {
			performClick();
		}
		return true;
	}

	public void setVerticalFalling(boolean vertical) {
		if (this.verticalFalling != vertical) {
			this.verticalFalling = vertical;
			this.forceRedraw = true;
			invalidate();
		}
	}

	public boolean isVerticalFalling() {
		return verticalFalling;
	}

	public void setTimelinePending(boolean pending) {
		if (this.timelinePending != pending || (pending && this.timeline != null)) {
			this.timelinePending = pending;
			if (pending) {
				this.timeline = null;
				this.playheadMs = 0f;
				java.util.Arrays.fill(history, (byte) -1);
				java.util.Arrays.fill(activeKeyChannel, (byte) -1);
			}
			this.forceRedraw = true;
			invalidate();
		}
	}

	public boolean isTimelinePending() {
		return timelinePending;
	}

	public void setTimeline(MidiNoteTimeline tl) {
		this.timeline = tl;
		this.timelinePending = false;
		if (tl == null) {
			this.playheadMs = 0f;
			java.util.Arrays.fill(activeKeyChannel, (byte) -1);
		}
		this.forceRedraw = true;
		java.util.Arrays.fill(history, (byte) -1);
		invalidate();
	}

	public boolean hasTimeline() {
		return timeline != null;
	}

	public void clearActiveKeys() {
		boolean changed = false;
		for (int i = 0; i < activeKeyChannel.length; i++) {
			if (activeKeyChannel[i] != -1) {
				activeKeyChannel[i] = -1;
				changed = true;
			}
		}
		java.util.Arrays.fill(history, (byte) -1);
		if (changed) {
			forceRedraw = true;
			invalidate();
		}
	}

	public void setPlayheadMsImmediate(float ms) {
		if (!Float.isFinite(ms)) return;
		float clamped = Math.max(0f, ms);
		if (!forceRedraw && Math.abs(clamped - playheadMs) < 0.2f) {
			return;
		}
		forceRedraw = false;
		this.playheadMs = clamped;
		invalidate();
	}

	public void setPlayheadMs(float ms) {
		setPlayheadMsImmediate(ms);
	}

	public void push(int[] masks) {
		final int previous = head * 128;
		final long now = android.os.SystemClock.uptimeMillis();
		head = (head + 1) % LIVE_COLS;
		final int base = head * 128;
		java.util.Arrays.fill(history, base, base + 128, (byte) -1);
		if (masks != null) {
			int maxCh = Math.min(64, masks.length / 4);
			for (int ch = 0; ch < maxCh; ch++) {
				for (int w = 0; w < 4; w++) {
					int bits = masks[ch * 4 + w];
					while (bits != 0) {
						int bit = Integer.numberOfTrailingZeros(bits);
						bits &= bits - 1;
						int note = w * 32 + bit;
						if (history[base + note] == -1) {
							history[base + note] = (byte) ch;
							if (history[previous + note] != (byte) ch) liveAttackMs[note] = now;
						}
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

	private int channelColor(int ch, boolean muted) {
		int c = channelColors[ch & 15];
		if (!muted) return c;
		return (c & 0x00FFFFFF) | 0x34000000;
	}

	private static int brightenColor(int color, float amount) {
		int r = (color >> 16) & 0xFF;
		int g = (color >> 8) & 0xFF;
		int b = color & 0xFF;
		r = Math.min(255, Math.round(r + (255 - r) * amount));
		g = Math.min(255, Math.round(g + (255 - g) * amount));
		b = Math.min(255, Math.round(b + (255 - b) * amount));
		return 0xFF000000 | (r << 16) | (g << 8) | b;
	}

	private void setNoteFill(int color, boolean sounding, boolean muted, byte velocity) {
		if (muted) {
			paint.setColor(color);
		} else if (sounding) {
			paint.setColor(brightenColor(color, 0.30f));
		} else {
			paint.setColor(color);
			paint.setAlpha(136 + (velocity & 127) * 86 / 127);
		}
	}

	// The attack stays inside the note, on the roll side of the strike line.
	private void drawAttack(Canvas canvas, boolean vertical, float ageMs) {
		if (ageMs < 0 || ageMs >= ATTACK_FLASH_MS) return;
		glowPaint.setColor(Color.WHITE);
		glowPaint.setAlpha(Math.round(212 * (1f - ageMs / ATTACK_FLASH_MS)));
		float length = 5f * density;
		float radius = 0.9f * density;
		float top = vertical ? Math.max(rect.top, rect.bottom - length) : rect.top;
		float right = vertical ? rect.right : Math.min(rect.right, rect.left + length);
		canvas.drawRoundRect(rect.left, top, right, rect.bottom, radius, radius, glowPaint);
	}

	@Override
	protected void onDraw(Canvas canvas) {
		forceRedraw = false;
		final int w = getWidth();
		final int h = getHeight();
		if (w <= 0 || h <= 0) return;

		canvas.drawColor(0xff09101c);
		MidiNoteTimeline tl = this.timeline;
		if (verticalFalling) {
			drawVerticalSynthesia(canvas, w, h, tl);
		} else {
			drawHorizontalRoll(canvas, w, h, tl);
		}
	}

	private void drawHorizontalRoll(Canvas canvas, int w, int h, MidiNoteTimeline tl) {
		final float keyW = Math.min(w * 0.125f, 30f * density);
		final float rollW = Math.max(1f, w - keyW);
		final float rowH = (float) h / KEY_COUNT;
		// Slender note vertical inset (~62% of lane height) for crisp chord separation
		final float notePadY = Math.max(0.9f, rowH * 0.19f);
		final float noteH = Math.max(1.5f, rowH - notePadY * 2f);
		final float noteGapX = 0.75f * density;
		final float radius = Math.min(2.2f * density, noteH * 0.48f);

		// Calm studio slate pitch lanes with alternating octave bands + subtle C & F guides
		for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
			float y = h - (n - NOTE_LOW + 1) * rowH;
			int pc = n % 12;
			if (isBlackKey(n)) {
				paint.setColor(0xff070c15);
				canvas.drawRect(keyW, y, w, y + rowH, paint);
			} else if (((n / 12) & 1) == 0) {
				paint.setColor(0xff101c2c);
				canvas.drawRect(keyW, y, w, y + rowH, paint);
			}
			if (pc == 0) {
				linePaint.setColor(0x4363cae0);
				canvas.drawLine(keyW, y + rowH, w, y + rowH, linePaint);
			} else if (pc == 5) {
				linePaint.setColor(0x0DFFFFFF);
				canvas.drawLine(keyW, y + rowH, w, y + rowH, linePaint);
			}
		}

		// Musical bar/beat gridlines (clean, no bar numbers)
		final float windowMs = this.lookaheadMs;
		if (tl != null && !timelinePending && tl.beatMs.length > 0) {
			int bi = tl.firstBeatAt((int) playheadMs);
			float winLimit = playheadMs + windowMs;
			for (int i = bi; i < tl.beatMs.length; i++) {
				int bt = tl.beatMs[i];
				if (bt > winLimit) break;
				float gx = keyW + ((bt - playheadMs) / windowMs) * rollW;
				boolean bar = tl.isBar[i];
				linePaint.setColor(bar ? 0x2AFFFFFF : 0x0CFFFFFF);
				canvas.drawLine(gx, 0, gx, h, linePaint);
			}
		} else {
			linePaint.setColor(0x14FFFFFF);
			for (int s = 1; s < 3; s++) {
				float gx = keyW + rollW * (s / 3f);
				canvas.drawLine(gx, 0, gx, h, linePaint);
			}
		}

		java.util.Arrays.fill(activeKeyChannel, (byte) -1);

		if (tl != null && !timelinePending) {
			final float now = playheadMs;
			final float winEnd = now + windowMs;
			final int keyOff = JNIHandler.keyOffset;
			final int startIdx = tl.firstActiveAt((int) now);
			final float minNoteW = 2.6f * density;
			final float bevelH = Math.max(0.8f, Math.min(1.2f, noteH * 0.22f));
			for (int i = startIdx; i < tl.count; i++) {
				int sMs = tl.startMs[i];
				if (sMs > winEnd) break;
				int eMs = tl.endMs[i];
				if (eMs <= now) continue;
				int ch = tl.channel[i] & 0xFF;
				int n = (tl.note[i] & 0xFF) + (JNIHandler.isChannelDrum(ch) ? 0 : keyOff);
				if (n < NOTE_LOW || n > NOTE_HIGH) continue;
				boolean muted = JNIHandler.isChannelMuted(ch);
				boolean sounding = (sMs <= now && eMs > now);
				if (sounding && !muted) {
					activeKeyChannel[n] = (byte) ch;
				}
				float x0 = keyW + Math.max(0f, (sMs - now) / windowMs) * rollW;
				float x1 = keyW + Math.min(1f, (eMs - now) / windowMs) * rollW;
				if (x1 - x0 > minNoteW + noteGapX) {
					x1 -= noteGapX;
				} else if (x1 - x0 < minNoteW) {
					x1 = x0 + minNoteW;
				}
				x1 = Math.min(w, x1);
				float yTop = h - (n - NOTE_LOW + 1) * rowH + notePadY;
				float yBot = yTop + noteH;
				int baseColor = channelColor(ch, muted);

				if (sounding && !muted) {
					float halo = 1.9f * density;
					glowPaint.setColor((baseColor & 0x00FFFFFF) | 0x58000000);
					rect.set(Math.max(keyW, x0 - halo * 0.5f), yTop - halo, Math.min(w, x1 + halo), yBot + halo);
					canvas.drawRoundRect(rect, radius + halo * 0.4f, radius + halo * 0.4f, glowPaint);
				}
				setNoteFill(baseColor, sounding, muted, tl.velocity[i]);
				rect.set(x0, yTop, x1, yBot);
				canvas.drawRoundRect(rect, radius, radius, paint);

				if (sounding && !muted) {
					canvas.drawRoundRect(rect, radius, radius, activeStrokePaint);
					drawAttack(canvas, false, now - sMs);
				} else if (!muted && x1 - x0 > 3f * density) {
					glowPaint.setColor(0x28FFFFFF);
					canvas.drawRect(x0 + radius * 0.4f, yTop, x1 - radius * 0.4f, yTop + bevelH, glowPaint);
					glowPaint.setColor(0x36000000);
					canvas.drawRect(x0 + radius * 0.4f, yBot - bevelH, x1 - radius * 0.4f, yBot, glowPaint);
					glowPaint.setColor(0x38FFFFFF);
					canvas.drawRect(x0, yTop + 0.5f, Math.min(x1, x0 + 1.2f * density), yBot - 0.5f, glowPaint);
				}
			}
			paint.setAlpha(255);
		} else if (!timelinePending) {
			final float colW = rollW / LIVE_COLS;
			final long now = android.os.SystemClock.uptimeMillis();
			final int liveBase = head * 128;
			for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
				byte ch = history[liveBase + n];
				if (ch >= 0 && !JNIHandler.isChannelMuted(ch & 0xFF)) {
					activeKeyChannel[n] = ch;
				}
			}
			for (int c = 0; c < LIVE_COLS; c++) {
				int col = (head - c + LIVE_COLS) % LIVE_COLS;
				int base = col * 128;
				float x = keyW + c * colW;
				for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
					byte ch = history[base + n];
					if (ch < 0) continue;
					boolean muted = JNIHandler.isChannelMuted(ch & 0xFF);
					paint.setColor(channelColor(ch & 0xFF, muted));
					float yTop = h - (n - NOTE_LOW + 1) * rowH + notePadY;
					rect.set(x, yTop, x + colW + 0.6f, yTop + noteH);
					canvas.drawRoundRect(rect, radius, radius, paint);
					if (c == 0 && !muted) drawAttack(canvas, false, now - liveAttackMs[n]);
				}
			}
		}

		// Soft 3-step keyboard-lip shadow so notes slide naturally beneath the keys
		glowPaint.setColor(0x36000000);
		canvas.drawRect(keyW, 0, keyW + 2f * density, h, glowPaint);
		glowPaint.setColor(0x1C000000);
		canvas.drawRect(keyW + 2f * density, 0, keyW + 4.5f * density, h, glowPaint);
		glowPaint.setColor(0x0B000000);
		canvas.drawRect(keyW + 4.5f * density, 0, keyW + 7f * density, h, glowPaint);

		// Sculpted vertical ivory/ebony piano keyboard on LEFT
		final float keyBevel = Math.max(1.5f * density, keyW * 0.10f);
		for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
			float y = h - (n - NOTE_LOW + 1) * rowH;
			byte liveCh = activeKeyChannel[n];
			boolean black = isBlackKey(n);
			if (liveCh >= 0) {
				paint.setColor(brightenColor(channelColors[liveCh & 15], 0.30f));
				canvas.drawRect(0, y, keyW - 1f, y + rowH, paint);
                light(canvas,liveCh,keyW,y+rowH*.5f,25*density,rowH*1.7f);
			} else if (black) {
				// White key under-bed on right side + raised sculpted black key on left
				paint.setColor(Color.rgb(198, 206, 218));
				canvas.drawRect(keyW * 0.62f, y, keyW - 1f, y + rowH, paint);
				paint.setColor(Color.rgb(22, 26, 35));
				canvas.drawRect(0, y + 0.3f, keyW * 0.64f, y + rowH - 0.3f, paint);
				paint.setColor(Color.rgb(48, 56, 72));
				canvas.drawRect(keyW * 0.56f, y + 0.5f, keyW * 0.62f, y + rowH - 0.5f, paint);
			} else {
				paint.setColor(Color.rgb(232, 237, 243));
				canvas.drawRect(0, y, keyW - 1f, y + rowH - 0.5f, paint);
				paint.setColor(Color.rgb(196, 204, 216));
				canvas.drawRect(0, y, keyBevel, y + rowH - 0.5f, paint);
			}
		}
		// Crisp restrained strike line at keyboard edge
		linePaint.setColor(0x8890CAF9);
		linePaint.setStrokeWidth(1.25f * density);
		canvas.drawLine(keyW, 0, keyW, h, linePaint);
		linePaint.setStrokeWidth(1f);
	}

	private void drawVerticalSynthesia(Canvas canvas, int w, int h, MidiNoteTimeline tl) {
		final float keyH = Math.min(h * 0.20f, 48f * density);
		final float rollH = Math.max(1f, h - keyH);
		final float whiteW = (float) w / WHITE_KEY_COUNT;
		final float radius = Math.min(2.4f * density, whiteW * 0.32f);
		final float noteGapY = 0.75f * density;

		// Alternating octave bands, black-key lanes & subtle C/F vertical guides
		for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
			if (!isBlackKey(n) && ((n / 12) & 1) == 0) {
				float lx = KEY_LEFT_UNIT[n] * whiteW;
				paint.setColor(0xff101c2c);
				canvas.drawRect(lx, 0, lx + whiteW, rollH, paint);
			}
		}
		for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
			if (isBlackKey(n)) {
				float lx = KEY_LEFT_UNIT[n] * whiteW;
				paint.setColor(0xff070c15);
				canvas.drawRect(lx, 0, lx + KEY_WIDTH_UNIT[n] * whiteW, rollH, paint);
			}
		}
		for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
			int pc = n % 12;
			if (pc == 0) {
				float gx = KEY_LEFT_UNIT[n] * whiteW;
				linePaint.setColor(0x4363cae0);
				canvas.drawLine(gx, 0, gx, rollH, linePaint);
			} else if (pc == 5) {
				float gx = KEY_LEFT_UNIT[n] * whiteW;
				linePaint.setColor(0x0DFFFFFF);
				canvas.drawLine(gx, 0, gx, rollH, linePaint);
			}
		}

		// Musical bar/beat horizontal guide lines (clean, no bar numbers)
		final float windowMs = this.lookaheadMs;
		if (tl != null && !timelinePending && tl.beatMs.length > 0) {
			int bi = tl.firstBeatAt((int) playheadMs);
			float winLimit = playheadMs + windowMs;
			for (int i = bi; i < tl.beatMs.length; i++) {
				int bt = tl.beatMs[i];
				if (bt > winLimit) break;
				float gy = rollH - ((bt - playheadMs) / windowMs) * rollH;
				boolean bar = tl.isBar[i];
				linePaint.setColor(bar ? 0x2AFFFFFF : 0x0CFFFFFF);
				canvas.drawLine(0, gy, w, gy, linePaint);
			}
		} else {
			linePaint.setColor(0x14FFFFFF);
			for (int s = 1; s < 3; s++) {
				float gy = rollH * (1f - s / 3f);
				canvas.drawLine(0, gy, w, gy, linePaint);
			}
		}

		java.util.Arrays.fill(activeKeyChannel, (byte) -1);

		if (tl != null && !timelinePending) {
			final float now = playheadMs;
			final float winEnd = now + windowMs;
			final int keyOff = JNIHandler.keyOffset;
			final int startIdx = tl.firstActiveAt((int) now);
			final float minNoteH = 2.8f * density;
			for (int i = startIdx; i < tl.count; i++) {
				int sMs = tl.startMs[i];
				if (sMs > winEnd) break;
				int eMs = tl.endMs[i];
				if (eMs <= now) continue;
				int ch = tl.channel[i] & 0xFF;
				int n = (tl.note[i] & 0xFF) + (JNIHandler.isChannelDrum(ch) ? 0 : keyOff);
				if (n < NOTE_LOW || n > NOTE_HIGH) continue;
				boolean muted = JNIHandler.isChannelMuted(ch);
				boolean sounding = (sMs <= now && eMs > now);
				if (sounding && !muted) {
					activeKeyChannel[n] = (byte) ch;
				}
				float yBottom = rollH - Math.max(0f, (sMs - now) / windowMs) * rollH;
				float yTop = rollH - Math.min(1f, (eMs - now) / windowMs) * rollH;
				if (yBottom - yTop > minNoteH + noteGapY) {
					yTop += noteGapY;
				} else if (yBottom - yTop < minNoteH) {
					yTop = yBottom - minNoteH;
				}
				yTop = Math.max(0f, yTop);
				float rawW = KEY_WIDTH_UNIT[n] * whiteW;
				float padX = Math.min(rawW * 0.25f, Math.max(0.8f, rawW * 0.16f));
				float x0 = KEY_LEFT_UNIT[n] * whiteW + padX;
				float x1 = KEY_LEFT_UNIT[n] * whiteW + rawW - padX;
				int baseColor = channelColor(ch, muted);

				if (sounding && !muted) {
					float halo = 1.9f * density;
					glowPaint.setColor((baseColor & 0x00FFFFFF) | 0x58000000);
					rect.set(x0 - halo, Math.max(0f, yTop - halo), x1 + halo, Math.min(rollH, yBottom + halo * 0.5f));
					canvas.drawRoundRect(rect, radius + halo * 0.4f, radius + halo * 0.4f, glowPaint);
				}
				setNoteFill(baseColor, sounding, muted, tl.velocity[i]);
				rect.set(x0, yTop, x1, yBottom);
				canvas.drawRoundRect(rect, radius, radius, paint);
				if (sounding && !muted) {
					canvas.drawRoundRect(rect, radius, radius, activeStrokePaint);
					drawAttack(canvas, true, now - sMs);
				} else if (!muted && yBottom - yTop > 3f * density) {
					glowPaint.setColor(0x28FFFFFF);
					canvas.drawRect(x0, yTop + radius * 0.4f, x0 + Math.max(0.8f, (x1 - x0) * 0.18f), yBottom - radius * 0.4f, glowPaint);
				}
			}
			paint.setAlpha(255);
		} else if (!timelinePending) {
			final float rowStep = rollH / LIVE_COLS;
			final long now = android.os.SystemClock.uptimeMillis();
			final int liveBase = head * 128;
			for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
				byte ch = history[liveBase + n];
				if (ch >= 0 && !JNIHandler.isChannelMuted(ch & 0xFF)) {
					activeKeyChannel[n] = ch;
				}
			}
			for (int c = 0; c < LIVE_COLS; c++) {
				int col = (head - c + LIVE_COLS) % LIVE_COLS;
				int base = col * 128;
				float yBottom = rollH - c * rowStep;
				float yTop = yBottom - rowStep;
				for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
					byte ch = history[base + n];
					if (ch < 0) continue;
					boolean muted = JNIHandler.isChannelMuted(ch & 0xFF);
					paint.setColor(channelColor(ch & 0xFF, muted));
					float rawW = KEY_WIDTH_UNIT[n] * whiteW;
					float padX = Math.min(rawW * 0.25f, Math.max(0.8f, rawW * 0.16f));
					float x0 = KEY_LEFT_UNIT[n] * whiteW + padX;
					float x1 = KEY_LEFT_UNIT[n] * whiteW + rawW - padX;
					rect.set(x0, yTop, x1, Math.min(rollH, yBottom + 0.6f));
					canvas.drawRoundRect(rect, radius, radius, paint);
					if (c == 0 && !muted) drawAttack(canvas, true, now - liveAttackMs[n]);
				}
			}
		}

		// Soft keyboard-lip shadow above bottom keyboard
		glowPaint.setColor(0x30000000);
		canvas.drawRect(0, Math.max(0f, rollH - 2.5f * density), w, rollH, glowPaint);
		glowPaint.setColor(0x16000000);
		canvas.drawRect(0, Math.max(0f, rollH - 5.5f * density), w, Math.max(0f, rollH - 2.5f * density), glowPaint);

		for(int n=NOTE_LOW;n<=NOTE_HIGH;n++) {
            light(canvas,activeKeyChannel[n],(KEY_LEFT_UNIT[n]+(isBlackKey(n)?.31f:.5f))*whiteW,rollH,
                    whiteW*1.75f,Math.min(rollH*.16f,32*density));
        }
        // Sculpted white keys with bevel & C-octave labels
		final float savedTextSize = textPaint.getTextSize();
		final int savedTextColor = textPaint.getColor();
		final float keyLabelSize = Math.min(savedTextSize, Math.max(6.5f * density, whiteW * 0.56f));
		textPaint.setTextSize(keyLabelSize);
		for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
			if (isBlackKey(n)) continue;
			float x0 = KEY_LEFT_UNIT[n] * whiteW;
			float x1 = x0 + whiteW;
			byte liveCh = activeKeyChannel[n];
			paint.setColor(liveCh >= 0 ? brightenColor(channelColors[liveCh & 15], 0.30f) : Color.rgb(234, 239, 245));
			canvas.drawRect(x0 + 0.4f, rollH, x1 - 0.4f, h, paint);
			if (liveCh < 0) {
				paint.setColor(Color.rgb(196, 204, 216));
				canvas.drawRect(x0 + 0.4f, h - 3f * density, x1 - 0.4f, h, paint);
			}
			if (n % 12 == 0 && whiteW >= 8.5f * density) {
				String lbl = OCTAVE_LABELS[n / 12];
				float tw = textPaint.measureText(lbl);
				if (tw <= whiteW - 1f) {
					textPaint.setColor(liveCh >= 0 ? 0xFFFFFFFF : 0xFF4B5568);
					canvas.drawText(lbl, x0 + (whiteW - tw) * 0.5f, h - 4.5f * density, textPaint);
				}
			}
		}
		textPaint.setTextSize(savedTextSize);
		textPaint.setColor(savedTextColor);

		// Raised sculpted black keys
		final float blackH = keyH * 0.62f;
		for (int n = NOTE_LOW; n <= NOTE_HIGH; n++) {
			if (!isBlackKey(n)) continue;
			float x0 = KEY_LEFT_UNIT[n] * whiteW;
			float x1 = x0 + KEY_WIDTH_UNIT[n] * whiteW;
			byte liveCh = activeKeyChannel[n];
			paint.setColor(liveCh >= 0 ? brightenColor(channelColors[liveCh & 15], 0.30f) : Color.rgb(20, 24, 32));
			rect.set(x0, rollH, x1, rollH + blackH);
			canvas.drawRoundRect(rect, 1.5f * density, 1.5f * density, paint);
			if (liveCh < 0 && x1 - x0 > 3f * density) {
				paint.setColor(Color.rgb(52, 62, 80));
				canvas.drawRect(x0 + 1f, rollH + blackH - 3f * density, x1 - 1f, rollH + blackH - 1.2f * density, paint);
			}
		}
		// Crisp restrained strike line
		linePaint.setColor(0x9090CAF9);
		linePaint.setStrokeWidth(1.35f * density);
		canvas.drawLine(0, rollH, w, rollH, linePaint);
		linePaint.setStrokeWidth(1f);
	}
}
