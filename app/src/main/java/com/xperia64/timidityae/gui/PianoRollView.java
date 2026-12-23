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
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.synth.MidiNoteTimeline;

import java.util.Arrays;
import java.util.Locale;

/**
 * 88-key Audio-Synced Studio Piano Roll.
 *
 * <p>Refined DAW-grade lookahead Piano Roll with true MIDI bar/beat gridlines,
 * slender velocity-weighted note bars with subtle specular edge shading,
 * sculpted ivory/ebony keyboard, and restrained strike illumination.</p>
 */
public class PianoRollView extends View {

	public static final int MIDI_NOTE_MIN = 0;   // C-1
	public static final int MIDI_NOTE_MAX = 127; // G9
	public static final int NOTE_LOW = 21;   // A0
	public static final int NOTE_HIGH = 108; // C8 (88 keys)
	public static final String PREF_KEY_RANGE = "studioRollKeyRange";
	public static final String KEY_RANGE_AUTO = "auto";
	public static final String KEY_RANGE_88 = "88";
	public static final String KEY_RANGE_128 = "128";
	public static final float BASE_LOOKAHEAD_MS = 3000f;
	public static final int SPEED_MIN_PERCENT = 20;
	public static final int SPEED_MAX_PERCENT = 200;
	public static final int SPEED_DEFAULT_PERCENT = 100;
	public static final int SPEED_STEP_PERCENT = 5;
	public static final String PREF_MOTION_BEND = "studioRollBend";
	public static final String PREF_MOTION_VIBRATO = "studioRollVibrato";
	public static final String PREF_MOTION_DYNAMICS = "studioRollDynamics";
	public static final String PREF_MOTION_SUSTAIN = "studioRollSustain";
	public static final String PREF_MOTION_KEY_DEPTH = "studioRollKeyDepth";
	public static final String PREF_MOTION_GLIDE = "studioRollGlide";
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
    private boolean motionBend=true;
    private boolean motionVibrato=true;
    private boolean motionDynamics=true;
    private boolean motionSustain=true;
    private boolean motionKeyDepth=true;
    private boolean motionGlide=true;
    private String keyRangeMode=KEY_RANGE_AUTO;
    private int liveLow=NOTE_LOW;
    private int liveHigh=NOTE_HIGH;
    private int activeRangeLow=NOTE_LOW;
    private int activeRangeHigh=NOTE_HIGH;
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
    public void refreshStyle() {
        android.content.SharedPreferences prefs=com.xperia64.timidityae.util.SettingsStorage.prefs(getContext());
        String palette=prefs.getString("studioPianoPalette","studio");
        motionBend=prefs.getBoolean(PREF_MOTION_BEND,true);
        motionVibrato=prefs.getBoolean(PREF_MOTION_VIBRATO,true);
        motionDynamics=prefs.getBoolean(PREF_MOTION_DYNAMICS,true);
        motionSustain=prefs.getBoolean(PREF_MOTION_SUSTAIN,true);
        setKeyDepthEnabled(prefs.getBoolean(PREF_MOTION_KEY_DEPTH,true));
        motionGlide=prefs.getBoolean(PREF_MOTION_GLIDE,true);
        String nextRange=normalizeKeyRangeMode(prefs.getString(PREF_KEY_RANGE,KEY_RANGE_AUTO));
        boolean rangeChanged=!nextRange.equals(keyRangeMode);
        keyRangeMode=nextRange;
        channelColors="classic".equals(palette)?CLASSIC:"sunset".equals(palette)?SUNSET:"ocean".equals(palette)?OCEAN:STUDIO;
        setKeyLightEnabled(prefs.getBoolean("studioKeyLight",true));
        if(rangeChanged) {
            forceRedraw=true;
            invalidate();
        }
    }

    private int[] lightsPaletteRef;
    private boolean lightsGenerated;

    void setKeyLightEnabled(boolean enabled) {
        boolean unchanged = (keyLight == enabled) && (!enabled || (lightsGenerated && lightsPaletteRef == channelColors));
        keyLight = enabled;
        if (enabled && (!lightsGenerated || lightsPaletteRef != channelColors)) {
            for (int i = 0; i < lights.length; i++) {
                int rgb = channelColors[i] & 0xffffff;
                lights[i] = new android.graphics.RadialGradient(0, 0, 1, rgb | 0x99000000, rgb,
                        android.graphics.Shader.TileMode.CLAMP);
            }
            lightsPaletteRef = channelColors;
            lightsGenerated = true;
        }
        if (!unchanged) invalidate();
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

	private static final float[] FULL_KEY_LEFT_UNIT = new float[128];
	private static final float[] FULL_KEY_WIDTH_UNIT = new float[128];
	private static final float[] FULL_KEY_CENTER_UNIT = new float[128];
	private static final int[] WHITE_BEFORE = new int[129];
	static {
		int whiteIdx = 0;
		for (int n = MIDI_NOTE_MIN; n <= MIDI_NOTE_MAX; n++) {
			WHITE_BEFORE[n] = whiteIdx;
			if (!isBlackKey(n)) {
				FULL_KEY_LEFT_UNIT[n] = whiteIdx;
				FULL_KEY_WIDTH_UNIT[n] = 1.0f;
				whiteIdx++;
			} else {
				FULL_KEY_LEFT_UNIT[n] = whiteIdx - 0.34f;
				FULL_KEY_WIDTH_UNIT[n] = 0.68f;
			}
			FULL_KEY_CENTER_UNIT[n] = FULL_KEY_LEFT_UNIT[n] + FULL_KEY_WIDTH_UNIT[n] * 0.5f;
		}
		WHITE_BEFORE[128] = whiteIdx;
	}

	static String normalizeKeyRangeMode(String raw) {
		if (KEY_RANGE_88.equals(raw)) return KEY_RANGE_88;
		if (KEY_RANGE_128.equals(raw)) return KEY_RANGE_128;
		return KEY_RANGE_AUTO;
	}

	static int packRange(int low, int high) {
		return ((low & 0xFF) << 8) | (high & 0xFF);
	}

	static int unpackRangeLow(int packed) {
		return (packed >>> 8) & 0xFF;
	}

	static int unpackRangeHigh(int packed) {
		return packed & 0xFF;
	}

	static int whiteKeyCountInRange(int low, int high) {
		int lo = Math.max(MIDI_NOTE_MIN, Math.min(MIDI_NOTE_MAX, low));
		int hi = Math.max(lo, Math.min(MIDI_NOTE_MAX, high));
		return Math.max(1, WHITE_BEFORE[hi + 1] - WHITE_BEFORE[lo]);
	}

	static int resolveKeyRange(String mode, boolean hasSongNotes, int songLow, int songHigh, int transpose) {
		String norm = normalizeKeyRangeMode(mode);
		if (KEY_RANGE_128.equals(norm)) {
			return packRange(MIDI_NOTE_MIN, MIDI_NOTE_MAX);
		}
		if (KEY_RANGE_88.equals(norm)) {
			return packRange(NOTE_LOW, NOTE_HIGH);
		}
		int low = NOTE_LOW;
		int high = NOTE_HIGH;
		if (hasSongNotes) {
			int clampedLow = Math.max(MIDI_NOTE_MIN, Math.min(MIDI_NOTE_MAX, songLow));
			int clampedHigh = Math.max(clampedLow, Math.min(MIDI_NOTE_MAX, songHigh));
			int effLow = Math.max(MIDI_NOTE_MIN, Math.min(MIDI_NOTE_MAX, clampedLow + Math.min(0, transpose)));
			int effHigh = Math.max(MIDI_NOTE_MIN, Math.min(MIDI_NOTE_MAX, clampedHigh + Math.max(0, transpose)));
			if (effLow < low) low = effLow;
			if (effHigh > high) high = effHigh;
		}
		if (isBlackKey(low) && low > MIDI_NOTE_MIN) low--;
		if (isBlackKey(high) && high < MIDI_NOTE_MAX) high++;
		return packRange(low, high);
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
	private final byte[] activeKeyVel = new byte[128];
	private final byte[] keyLastChannel = new byte[128];
	private final byte[] keyLastVel = new byte[128];
	private final boolean[] prevKeyActive = new boolean[128];
	private final long[] keyReleaseUptimeMs = new long[128];
	private final long[] liveAttackMs = new long[128];
	private boolean playbackStopped = false;
	private boolean hasLiveHistory = false;
	private static final float ATTACK_FLASH_MS = 80f;
	static final long KEY_RELEASE_FADE_MS = 160L;

	private static final int MAX_GLOW_PTS = 64;
	private final float[] glowPitchBuf = new float[MAX_GLOW_PTS];
	private final byte[] glowChBuf = new byte[MAX_GLOW_PTS];
	private int glowPtCount = 0;

	private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint glidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Path glidePath = new Path();
	private final Paint activeStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint linePaint = new Paint();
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
		java.util.Arrays.fill(keyLastChannel, (byte) -1);
		density = Math.max(0.5f, getResources().getDisplayMetrics().density);
		paint.setStyle(Paint.Style.FILL);
		glowPaint.setStyle(Paint.Style.FILL);
		glidePaint.setStyle(Paint.Style.STROKE);
		glidePaint.setStrokeCap(Paint.Cap.BUTT);
		activeStrokePaint.setStyle(Paint.Style.STROKE);
		activeStrokePaint.setStrokeWidth(Math.max(1f, 1.15f * density));
		activeStrokePaint.setColor(0xE0FFFFFF);
		linePaint.setStyle(Paint.Style.STROKE);
		linePaint.setStrokeWidth(1f);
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

	private boolean resetKeyAnimationState() {
		boolean changed = false;
		for (int i = 0; i < activeKeyChannel.length; i++) {
			if (activeKeyChannel[i] != -1 || keyLastChannel[i] != -1
					|| prevKeyActive[i] || keyReleaseUptimeMs[i] != 0L || liveAttackMs[i] != 0L) {
				activeKeyChannel[i] = -1;
				activeKeyVel[i] = 0;
				keyLastChannel[i] = -1;
				keyLastVel[i] = 0;
				prevKeyActive[i] = false;
				keyReleaseUptimeMs[i] = 0L;
				liveAttackMs[i] = 0L;
				changed = true;
			}
		}
		return changed;
	}

	public void setTimelinePending(boolean pending) {
		if (this.timelinePending != pending || (pending && this.timeline != null)) {
			this.timelinePending = pending;
			if (pending) {
				this.timeline = null;
				this.playheadMs = 0f;
				this.playbackStopped = false;
				this.hasLiveHistory = false;
				this.liveLow = NOTE_LOW;
				this.liveHigh = NOTE_HIGH;
				java.util.Arrays.fill(history, (byte) -1);
				resetKeyAnimationState();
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
		this.playbackStopped = false;
		if (tl == null) {
			this.playheadMs = 0f;
		}
		this.hasLiveHistory = false;
		this.liveLow = NOTE_LOW;
		this.liveHigh = NOTE_HIGH;
		this.forceRedraw = true;
		java.util.Arrays.fill(history, (byte) -1);
		resetKeyAnimationState();
		invalidate();
	}

	public boolean hasTimeline() {
		return timeline != null;
	}

	public void clearActiveKeys() {
		boolean changed = resetKeyAnimationState();
		if (hasLiveHistory) {
			java.util.Arrays.fill(history, (byte) -1);
			hasLiveHistory = false;
			changed = true;
		}
		if (!playbackStopped) {
			playbackStopped = true;
			changed = true;
		}
		if (changed) {
			forceRedraw = true;
			invalidate();
		}
	}

	public void setPlayheadMsImmediate(float ms) {
		if (!Float.isFinite(ms)) return;
		float clamped = Math.max(0f, ms);
		boolean wasStopped = playbackStopped;
		playbackStopped = false;
		if (!forceRedraw && !wasStopped && Math.abs(clamped - playheadMs) < 0.2f) {
			return;
		}
		if (Math.abs(clamped - playheadMs) > 250f || clamped < playheadMs - 40f) {
			resetKeyAnimationState();
		}
		forceRedraw = false;
		this.playheadMs = clamped;
		invalidate();
	}

	public void setPlayheadMs(float ms) {
		setPlayheadMsImmediate(ms);
	}

	public void push(int[] masks) {
		playbackStopped = false;
		hasLiveHistory = true;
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
						if (note < liveLow) liveLow = note;
						if (note > liveHigh) liveHigh = note;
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

	static float continuousKeyCenterUnit(float pitch) {
		return continuousKeyCenterUnit(pitch, NOTE_LOW, NOTE_HIGH);
	}

	static float continuousKeyCenterUnit(float pitch, int rangeLow, int rangeHigh) {
		int rLow = Math.max(MIDI_NOTE_MIN, Math.min(MIDI_NOTE_MAX, rangeLow));
		int rHigh = Math.max(rLow, Math.min(MIDI_NOTE_MAX, rangeHigh));
		float offset = WHITE_BEFORE[rLow];
		float clamped = Math.max(rLow, Math.min(rHigh, pitch));
		int lo = (int) Math.floor(clamped);
		if (lo >= rHigh) return FULL_KEY_CENTER_UNIT[rHigh] - offset;
		float frac = clamped - lo;
		return (FULL_KEY_CENTER_UNIT[lo] + (FULL_KEY_CENTER_UNIT[lo + 1] - FULL_KEY_CENTER_UNIT[lo]) * frac) - offset;
	}

	static float vibratoSemis(int modVal, int elapsedMs, int ch) {
		if (modVal <= 0 || elapsedMs <= 0) return 0f;
		float onset = Math.min(1f, elapsedMs / 45f);
		float amp = (Math.min(127, modVal) / 127f) * 0.24f * onset;
		double phase = elapsedMs * 0.001 * 5.5 * Math.PI * 2.0;
		return (float) (Math.sin(phase) * amp);
	}

	static float dynamicsScale(float dyn) {
		float clamped = Math.max(0f, Math.min(1.25f, dyn));
		return 0.76f + 0.24f * clamped;
	}

	static float dynamicsBrightness(float dyn) {
		float clamped = Math.max(0f, Math.min(1.15f, dyn));
		return 0.58f + 0.42f * clamped;
	}

	static int blendColor(int fromColor, int toColor, float t) {
		float c = Math.max(0f, Math.min(1f, t));
		int a = Math.round(((fromColor >>> 24) & 0xFF) + (((toColor >>> 24) & 0xFF) - ((fromColor >>> 24) & 0xFF)) * c);
		int r = Math.round(((fromColor >> 16) & 0xFF) + (((toColor >> 16) & 0xFF) - ((fromColor >> 16) & 0xFF)) * c);
		int g = Math.round(((fromColor >> 8) & 0xFF) + (((toColor >> 8) & 0xFF) - ((fromColor >> 8) & 0xFF)) * c);
		int b = Math.round((fromColor & 0xFF) + ((toColor & 0xFF) - (fromColor & 0xFF)) * c);
		return (a << 24) | (r << 16) | (g << 8) | b;
	}

	void setKeyDepthEnabled(boolean enabled) {
		if (motionKeyDepth == enabled) return;
		motionKeyDepth = enabled;
		Arrays.fill(prevKeyActive, false);
		Arrays.fill(keyReleaseUptimeMs, 0L);
		invalidate();
	}

	private int keyColor(int ch) {
		return brightenColor(channelColors[ch & 15], motionKeyDepth ? 0.28f : 0.30f);
	}

	// In simple mode a bend moves the note bar, never the key the player struck.
	private void markKey(int note, float pitch, int ch, byte velocity) {
		if (!motionKeyDepth) pitch = note;
		int key = Math.max(MIDI_NOTE_MIN, Math.min(MIDI_NOTE_MAX, Math.round(pitch)));
		activeKeyChannel[key] = (byte) ch;
		activeKeyVel[key] = velocity;
		if (!keyLight || glowPtCount >= MAX_GLOW_PTS) return;
		byte bch = (byte) ch;
		for (int i = 0; i < glowPtCount; i++) {
			if (glowChBuf[i] == bch && Math.abs(glowPitchBuf[i] - pitch) < 0.15f) return;
		}
		glowPitchBuf[glowPtCount] = pitch;
		glowChBuf[glowPtCount] = bch;
		glowPtCount++;
	}

	private boolean updateKeyAnimations(long nowUptimeMs) {
		if (!motionKeyDepth) return false;
		boolean anyFading = false;
		for (int n = MIDI_NOTE_MIN; n <= MIDI_NOTE_MAX; n++) {
			byte activeCh = activeKeyChannel[n];
			if (activeCh >= 0) {
				keyLastChannel[n] = activeCh;
				keyLastVel[n] = activeKeyVel[n];
				keyReleaseUptimeMs[n] = 0L;
				prevKeyActive[n] = true;
			} else if (prevKeyActive[n]) {
				prevKeyActive[n] = false;
				keyReleaseUptimeMs[n] = nowUptimeMs;
				anyFading = true;
			} else if (keyReleaseUptimeMs[n] > 0L) {
				if (nowUptimeMs - keyReleaseUptimeMs[n] >= KEY_RELEASE_FADE_MS) {
					keyReleaseUptimeMs[n] = 0L;
				} else {
					anyFading = true;
				}
			}
		}
		return anyFading;
	}

	static int alphaColor(int rgb, int alpha) {
		int a = Math.max(0, Math.min(255, alpha));
		return (a << 24) | (rgb & 0x00FFFFFF);
	}

	static float computeKeyDepression(float press, int velocity) {
		if (press <= 0f) return 0f;
		float velNorm = Math.max(0, Math.min(127, velocity)) / 127f;
		float velFactor = 0.68f + 0.32f * velNorm;
		return Math.max(0f, Math.min(1f, press * velFactor));
	}

	static float computeKeyReleaseProgress(long elapsedMs) {
		if (elapsedMs < 0L) return 1f;
		if (elapsedMs >= KEY_RELEASE_FADE_MS) return 0f;
		float linear = 1f - (elapsedMs / (float) KEY_RELEASE_FADE_MS);
		return linear * linear;
	}

	private float keyPressProgress(int n, long nowUptimeMs) {
		if (activeKeyChannel[n] >= 0) return 1f;
		if (!motionKeyDepth || keyReleaseUptimeMs[n] <= 0L) return 0f;
		return computeKeyReleaseProgress(nowUptimeMs - keyReleaseUptimeMs[n]);
	}

	private void drawGlideRibbons(Canvas canvas, MidiNoteTimeline tl, boolean vertical,
			int startIdx, float now, float winEnd, float windowMs, int keyOff,
			float originAxis, float axisSpan, float pitchScaleOrWhiteW, int viewW, int viewH) {
		if (!motionGlide || tl == null || tl.glideFromNote == null) return;
		final float width = glideRibbonWidth(pitchScaleOrWhiteW, vertical, density);
		boolean clipped = false;
		final float scanLimit = winEnd + 300f;
		for (int i = startIdx; i < tl.count; i++) {
			int sMs = tl.startMs[i];
			if (sMs > scanLimit) break;
			byte fromRaw = tl.glideFromNote[i];
			if (fromRaw < 0) continue;
			int fromMs = tl.glideFromMs[i];
			if (fromMs > winEnd) continue;
			if (sMs < now) continue;
			int ch = tl.channel[i] & 0xFF;
			if (JNIHandler.isChannelMuted(ch) || JNIHandler.isChannelDrum(ch)) continue;
			int toNote = (tl.note[i] & 0xFF) + keyOff;
			int fromNote = (fromRaw & 0xFF) + keyOff;
			final int rLow = activeRangeLow;
			final int rHigh = activeRangeHigh;
			if (toNote < rLow || toNote > rHigh || fromNote < rLow || fromNote > rHigh) continue;
			if (!clipped) {
				canvas.save();
				if (vertical) {
					canvas.clipRect(0f, 0f, viewW, originAxis);
				} else {
					canvas.clipRect(originAxis, 0f, viewW, viewH);
				}
				clipped = true;
			}
			float fromPitch = Math.max(rLow, Math.min(rHigh,
					fromNote + (motionBend ? tl.pitchBendSemisAt(ch, fromMs) : 0f)));
			float toPitch = Math.max(rLow, Math.min(rHigh,
					toNote + (motionBend ? tl.pitchBendSemisAt(ch, sMs) : 0f)));
			float a0 = vertical ? originAxis - ((fromMs - now) / windowMs) * axisSpan
					: originAxis + ((fromMs - now) / windowMs) * axisSpan;
			float a1 = vertical ? originAxis - ((sMs - now) / windowMs) * axisSpan
					: originAxis + ((sMs - now) / windowMs) * axisSpan;
			// Tuck both ends a little way under the adjacent note bodies. Notes are
			// painted on top, so the ribbon joins them without a dark seam.
			float join = Math.min(2.2f * density, width * 0.5f);
			if (vertical) {
				a0 += join;
				a1 -= join;
			} else {
				a0 -= join;
				a1 += join;
			}
			float c0 = vertical ? continuousKeyCenterUnit(fromPitch, rLow, rHigh) * pitchScaleOrWhiteW
					: viewH - (fromPitch - rLow + 0.5f) * pitchScaleOrWhiteW;
			float c1 = vertical ? continuousKeyCenterUnit(toPitch, rLow, rHigh) * pitchScaleOrWhiteW
					: viewH - (toPitch - rLow + 0.5f) * pitchScaleOrWhiteW;
			// The ends follow the notes' time axis. For very steep jumps, blend
			// towards a diagonal so the inside edge cannot curl back on itself.
			float reach = (a1 - a0) * 0.36f;
			float lean = (c1 - c0) * 0.36f * Math.max(0f, 1f - Math.abs(a1 - a0) / (3f * width));
			glidePath.rewind();
			if (vertical) {
				glidePath.moveTo(c0, a0);
				glidePath.cubicTo(c0 + lean, a0 + reach, c1 - lean, a1 - reach, c1, a1);
			} else {
				glidePath.moveTo(a0, c0);
				glidePath.cubicTo(a0 + reach, c0 + lean, a1 - reach, c1 - lean, a1, c1);
			}
			// Both strokes have flat ends, with no point, bead or fading tail.
			int color = channelColors[ch & 15];
			glidePaint.setStrokeWidth(width);
			glidePaint.setColor(alphaColor(color, 126));
			canvas.drawPath(glidePath, glidePaint);
			glidePaint.setStrokeWidth(Math.max(1f, width * 0.36f));
			glidePaint.setColor(alphaColor(brightenColor(color, 0.28f), 94));
			canvas.drawPath(glidePath, glidePaint);
		}
		if (clipped) {
			canvas.restore();
		}
	}

	static float glideRibbonWidth(float pitchScale, boolean vertical, float density) {
		// Vertical pitch scale is a white key, horizontal is a semitone.
		float lane = vertical ? pitchScale * 0.68f : pitchScale;
		return Math.max(1.5f, Math.min(3.25f * density, lane * 0.56f));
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
		if (!motionKeyDepth || ageMs < 0 || ageMs >= ATTACK_FLASH_MS) return;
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
		int packedRange;
		if (tl != null && !timelinePending && tl.count > 0) {
			packedRange = resolveKeyRange(keyRangeMode, true, tl.lowestNote, tl.highestNote, JNIHandler.keyOffset);
		} else if (!timelinePending && hasLiveHistory) {
			packedRange = resolveKeyRange(keyRangeMode, true, liveLow, liveHigh, 0);
		} else {
			packedRange = resolveKeyRange(keyRangeMode, false, NOTE_LOW, NOTE_HIGH, 0);
		}
		activeRangeLow = unpackRangeLow(packedRange);
		activeRangeHigh = unpackRangeHigh(packedRange);
		if (verticalFalling) {
			drawVerticalSynthesia(canvas, w, h, tl);
		} else {
			drawHorizontalRoll(canvas, w, h, tl);
		}
	}

	private void drawHorizontalRoll(Canvas canvas, int w, int h, MidiNoteTimeline tl) {
		final int rLow = activeRangeLow;
		final int rHigh = activeRangeHigh;
		final int keyCount = Math.max(1, rHigh - rLow + 1);
		final float keyW = Math.min(w * 0.125f, 30f * density);
		final float rollW = Math.max(1f, w - keyW);
		final float rowH = (float) h / keyCount;
		// Slender note vertical inset (~62% of lane height) for crisp chord separation
		final float notePadY = Math.max(0.9f, rowH * 0.19f);
		final float noteH = Math.max(1.5f, rowH - notePadY * 2f);
		final float noteGapX = 0.75f * density;
		final float radius = Math.min(2.2f * density, noteH * 0.48f);

		// Calm studio slate pitch lanes with alternating octave bands + subtle C & F guides
		for (int n = rLow; n <= rHigh; n++) {
			float y = h - (n - rLow + 1) * rowH;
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

		Arrays.fill(activeKeyChannel, (byte) -1);
		Arrays.fill(activeKeyVel, (byte) 0);
		glowPtCount = 0;
		if (!motionKeyDepth) {
			canvas.save();
			canvas.clipRect(keyW, 0, w, h);
		}
		boolean anySustainTailActive = false;
		final long nowUptimeMs = SystemClock.uptimeMillis();

		if (tl != null && !timelinePending) {
			final float now = playheadMs;
			final float winEnd = now + windowMs;
			final int keyOff = JNIHandler.keyOffset;
			final int startIdx = tl.firstActiveAt((int) now);
			final float minNoteW = 2.6f * density;
			final float bevelH = Math.max(0.8f, Math.min(1.2f, noteH * 0.22f));

			drawGlideRibbons(canvas, tl, false, startIdx, now, winEnd, windowMs, keyOff, keyW, rollW, rowH, w, h);

			for (int i = startIdx; i < tl.count; i++) {
				int sMs = tl.startMs[i];
				if (sMs > winEnd) break;
				int eMs = tl.endMs[i];
				if (eMs <= now) continue;
				int ch = tl.channel[i] & 0xFF;
				boolean isDrum = JNIHandler.isChannelDrum(ch);
				int n = (tl.note[i] & 0xFF) + (isDrum ? 0 : keyOff);
				if (n < rLow || n > rHigh) continue;
				boolean muted = JNIHandler.isChannelMuted(ch);
				int relMs = tl.releaseMs != null ? tl.releaseMs[i] : eMs;
				int keyRelMs = Math.max(sMs + 35, relMs);
				boolean hasSustainTail = motionSustain && relMs < eMs;
				int drawEndMs = motionSustain ? eMs : keyRelMs;
				if (drawEndMs <= now) continue;
				boolean keyHeld = !playbackStopped && sMs <= now && now < (motionKeyDepth ? keyRelMs : Math.max(sMs + 1, relMs));
				boolean sounding = !playbackStopped && (sMs <= now && drawEndMs > now);
				if (hasSustainTail && !muted && sounding) {
					anySustainTailActive = true;
				}
				int sampleMs = sounding ? Math.round(now) : sMs;

				float pitchSemis = 0f;
				if (motionBend && !isDrum) {
					pitchSemis += tl.pitchBendSemisAt(ch, sampleMs);
				}
				if (motionVibrato && sounding && !isDrum) {
					pitchSemis += vibratoSemis(tl.modulationAt(ch, sampleMs), Math.max(0, sampleMs - sMs), ch);
				}
				float drawPitch = Math.max(rLow, Math.min(rHigh, n + pitchSemis));

				if (keyHeld && !muted) markKey(n, drawPitch, ch, tl.velocity[i]);

				float dyn = motionDynamics ? tl.dynamicsAt(ch, sampleMs) : 1f;
				float barH = motionDynamics ? Math.max(1.5f, noteH * dynamicsScale(dyn)) : noteH;
				float centerY = h - (drawPitch - rLow + 0.5f) * rowH;
				float yTop = centerY - barH * 0.5f;
				float yBot = yTop + barH;
				float dynBright = (motionDynamics && !muted) ? dynamicsBrightness(dyn) : 1f;
				int baseColor = channelColor(ch, muted);

				if (hasSustainTail) {
					// Finger-held body
					if (relMs > now) {
						boolean heldSounding = !playbackStopped && (sMs <= now && relMs > now);
						float x0 = keyW + Math.max(0f, (sMs - now) / windowMs) * rollW;
						float x1 = keyW + Math.min(1f, (relMs - now) / windowMs) * rollW;
						if (x1 - x0 < minNoteW) x1 = Math.min(w, x0 + minNoteW);
						if (heldSounding && !muted) {
							float halo = 1.9f * density;
							glowPaint.setColor((baseColor & 0x00FFFFFF) | 0x58000000);
							rect.set(Math.max(keyW, x0 - halo * 0.5f), yTop - halo, Math.min(w, x1 + halo), yBot + halo);
							canvas.drawRoundRect(rect, radius + halo * 0.4f, radius + halo * 0.4f, glowPaint);
						}
						setNoteFill(baseColor, heldSounding, muted, tl.velocity[i]);
						if (dynBright < 0.999f) paint.setAlpha(Math.max(46, Math.round(paint.getAlpha() * dynBright)));
						rect.set(x0, yTop, x1, yBot);
						canvas.drawRoundRect(rect, radius, radius, paint);
						if (heldSounding && !muted) {
							canvas.drawRoundRect(rect, radius, radius, activeStrokePaint);
							drawAttack(canvas, false, now - sMs);
						}
					}
					// Sustain pedal tail (slender & translucent, slides cleanly with bar)
					if (eMs > now) {
						float tx0 = keyW + Math.max(0f, (relMs - now) / windowMs) * rollW;
						float tx1 = keyW + Math.min(1f, (eMs - now) / windowMs) * rollW;
						if (tx1 - tx0 > minNoteW + noteGapX) tx1 -= noteGapX;
						tx1 = Math.min(w, tx1);
						if (tx1 > tx0) {
							float inset = barH * 0.18f;
							setNoteFill(baseColor, false, muted, tl.velocity[i]);
							if (!muted) paint.setAlpha(Math.max(46, Math.round(paint.getAlpha() * 0.54f * dynBright)));
							rect.set(tx0, yTop + inset, tx1, yBot - inset);
							canvas.drawRoundRect(rect, radius * 0.7f, radius * 0.7f, paint);
						}
					}
					continue;
				}

				float x0 = keyW + Math.max(0f, (sMs - now) / windowMs) * rollW;
				float x1 = keyW + Math.min(1f, (drawEndMs - now) / windowMs) * rollW;
				if (x1 - x0 > minNoteW + noteGapX) {
					x1 -= noteGapX;
				} else if (x1 - x0 < minNoteW) {
					x1 = x0 + minNoteW;
				}
				x1 = Math.min(w, x1);

				if (sounding && !muted) {
					float halo = 1.9f * density;
					glowPaint.setColor((baseColor & 0x00FFFFFF) | 0x58000000);
					rect.set(Math.max(keyW, x0 - halo * 0.5f), yTop - halo, Math.min(w, x1 + halo), yBot + halo);
					canvas.drawRoundRect(rect, radius + halo * 0.4f, radius + halo * 0.4f, glowPaint);
				}
				setNoteFill(baseColor, sounding, muted, tl.velocity[i]);
				if (dynBright < 0.999f) paint.setAlpha(Math.max(46, Math.round(paint.getAlpha() * dynBright)));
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
		} else if (!timelinePending && !playbackStopped) {
			final float colW = rollW / LIVE_COLS;
			final long now = nowUptimeMs;
			final int liveBase = head * 128;
			for (int n = rLow; n <= rHigh; n++) {
				byte ch = history[liveBase + n];
				if (ch >= 0 && !JNIHandler.isChannelMuted(ch & 0xFF)) {
					markKey(n, n, ch, (byte) 100);
				}
			}
			for (int c = 0; c < LIVE_COLS; c++) {
				int col = (head - c + LIVE_COLS) % LIVE_COLS;
				int base = col * 128;
				float x = keyW + c * colW;
				for (int n = rLow; n <= rHigh; n++) {
					byte ch = history[base + n];
					if (ch < 0) continue;
					boolean muted = JNIHandler.isChannelMuted(ch & 0xFF);
					paint.setColor(channelColor(ch & 0xFF, muted));
					float yTop = h - (n - rLow + 1) * rowH + notePadY;
					rect.set(x, yTop, x + colW + 0.6f, yTop + noteH);
					canvas.drawRoundRect(rect, radius, radius, paint);
					if (c == 0 && !muted) drawAttack(canvas, false, now - liveAttackMs[n]);
				}
			}
		}

		if (!motionKeyDepth) canvas.restore();
		boolean anyFading = updateKeyAnimations(nowUptimeMs);

		// Soft 3-step keyboard-lip shadow so notes slide naturally beneath the keys
		glowPaint.setColor(0x36000000);
		canvas.drawRect(keyW, 0, keyW + 2f * density, h, glowPaint);
		glowPaint.setColor(0x1C000000);
		canvas.drawRect(keyW + 2f * density, 0, keyW + 4.5f * density, h, glowPaint);
		glowPaint.setColor(0x0B000000);
		canvas.drawRect(keyW + 4.5f * density, 0, keyW + 7f * density, h, glowPaint);

		// Clean studio ivory/ebony piano keyboard on LEFT (calm when idle; subtle inset depression on press)
		final float keyRight = keyW - 1f;
		final float keyBevel = Math.max(1.5f * density, keyW * 0.08f);
		final float bkIdleLen = keyW * 0.64f;
		final int idleWhiteH = Color.rgb(232, 237, 243);
		final int idleBlackH = Color.rgb(22, 26, 35);
		final int idleUnderBedH = Color.rgb(198, 206, 218);
		for (int n = rLow; n <= rHigh; n++) {
			float y = h - (n - rLow + 1) * rowH;
			float yEnd = y + rowH - 0.5f;
			float press = keyPressProgress(n, nowUptimeMs);
			byte liveCh = activeKeyChannel[n] >= 0 ? activeKeyChannel[n] : (press > 0f ? keyLastChannel[n] : -1);
			boolean black = isBlackKey(n);
			boolean hasColor = liveCh >= 0 && press > 0f;
			float depress = (motionKeyDepth && hasColor) ? computeKeyDepression(press, keyLastVel[n] & 127) : 0f;
			boolean flatLit = !motionKeyDepth && hasColor;
			if (black) {
				int targetCol = hasColor ? keyColor(liveCh) : idleBlackH;
				// Clean white key under-bed on right side
				paint.setColor(hasColor && motionKeyDepth ? blendColor(idleUnderBedH, targetCol, press * 0.42f) : idleUnderBedH);
				canvas.drawRect(keyW * 0.62f, y, keyRight, y + rowH, paint);

				float bkLen = bkIdleLen - 1.1f * density * depress;
				paint.setColor(hasColor
						? (press >= 0.999f ? targetCol : blendColor(idleBlackH, targetCol, press))
						: idleBlackH);
				canvas.drawRect(0f, y + 0.3f, bkLen, y + rowH - 0.3f, paint);

				if (!flatLit && depress < 0.85f) {
					paint.setColor(Color.rgb(48, 56, 72));
					float tipW = Math.max(0.5f, (keyW * 0.06f) * (1f - depress));
					canvas.drawRect(Math.max(0f, bkLen - tipW - 0.5f), y + 0.5f, bkLen - 0.5f, y + rowH - 0.5f, paint);
				}
				if (depress > 0.02f) {
					float bkTopSh = Math.min(rowH * 0.26f, 1.3f * density) * depress;
					glowPaint.setColor(alphaColor(0x000000, Math.round(92 * depress)));
					canvas.drawRect(0f, y + 0.3f, bkLen, y + 0.3f + bkTopSh, glowPaint);
				}
			} else {
				if (hasColor) {
					int targetCol = keyColor(liveCh);
					paint.setColor(press >= 0.999f ? targetCol : blendColor(idleWhiteH, targetCol, press));
				} else {
					paint.setColor(idleWhiteH);
				}
				canvas.drawRect(0f, y, keyRight, yEnd, paint);

				// Subtle clean edge bevel when idle (disappears cleanly on press)
				float curBevel = keyBevel * (1f - depress * 0.90f);
				if (!flatLit && curBevel > 0.35f) {
					paint.setColor(hasColor
							? blendColor(Color.rgb(196, 204, 216), paint.getColor(), press * 0.55f)
							: Color.rgb(196, 204, 216));
					canvas.drawRect(0f, y, curBevel, yEnd, paint);
				}
				// Tasteful inset depression shadow only while key is pressed / releasing
				if (depress > 0.02f) {
					float topSh = Math.min(rowH * 0.28f, 1.5f * density) * depress;
					float botSh = Math.min(rowH * 0.16f, 0.9f * density) * depress;
					glowPaint.setColor(alphaColor(0x000000, Math.round(96 * depress)));
					canvas.drawRect(0f, y, keyRight, y + topSh, glowPaint);
					glowPaint.setColor(alphaColor(0x000000, Math.round(48 * depress)));
					canvas.drawRect(0f, yEnd - botSh, keyRight, yEnd, glowPaint);
					glowPaint.setColor(alphaColor(0x000000, Math.round(32 * depress)));
					canvas.drawRect(0f, y, keyRight * 0.38f, yEnd, glowPaint);
				}
			}
		}
		if (glowPtCount > 0) {
			// Keep flat key faces a solid color, just as in the vertical layout.
			if (!motionKeyDepth) {
				canvas.save();
				canvas.clipRect(keyW, 0, w, h);
			}
			for (int g = 0; g < glowPtCount; g++) {
				float gy = h - (glowPitchBuf[g] - rLow + 0.5f) * rowH;
				light(canvas, glowChBuf[g], keyW, gy, 25 * density, rowH * 1.7f);
			}
			if (!motionKeyDepth) canvas.restore();
		}
		// Crisp restrained strike line at keyboard edge (+ subtle sustain pedal shimmer)
		if (motionKeyDepth && !playbackStopped && motionSustain && anySustainTailActive && tl != null && !timelinePending && tl.isSustainPedalDownAt((int) playheadMs)) {
			glowPaint.setColor(0x4C64D2FF);
			canvas.drawRect(keyW - 1.2f * density, 0, keyW + 2.2f * density, h, glowPaint);
		}
		linePaint.setColor(0x8890CAF9);
		linePaint.setStrokeWidth(1.25f * density);
		canvas.drawLine(keyW, 0, keyW, h, linePaint);
		linePaint.setStrokeWidth(1f);
		if (anyFading) postInvalidateOnAnimation();
	}

	private void drawVerticalSynthesia(Canvas canvas, int w, int h, MidiNoteTimeline tl) {
		final int rLow = activeRangeLow;
		final int rHigh = activeRangeHigh;
		final int whiteOffset = WHITE_BEFORE[rLow];
		final int whiteCount = whiteKeyCountInRange(rLow, rHigh);
		final float keyH = Math.min(h * 0.20f, 48f * density);
		final float rollH = Math.max(1f, h - keyH);
		final float whiteW = (float) w / whiteCount;
		final float radius = Math.min(2.4f * density, whiteW * 0.32f);
		final float noteGapY = 0.75f * density;

		// Alternating octave bands, black-key lanes & subtle C/F vertical guides
		for (int n = rLow; n <= rHigh; n++) {
			if (!isBlackKey(n) && ((n / 12) & 1) == 0) {
				float lx = (FULL_KEY_LEFT_UNIT[n] - whiteOffset) * whiteW;
				paint.setColor(0xff101c2c);
				canvas.drawRect(lx, 0, lx + whiteW, rollH, paint);
			}
		}
		for (int n = rLow; n <= rHigh; n++) {
			if (isBlackKey(n)) {
				float lx = (FULL_KEY_LEFT_UNIT[n] - whiteOffset) * whiteW;
				paint.setColor(0xff070c15);
				canvas.drawRect(lx, 0, lx + FULL_KEY_WIDTH_UNIT[n] * whiteW, rollH, paint);
			}
		}
		for (int n = rLow; n <= rHigh; n++) {
			int pc = n % 12;
			if (pc == 0) {
				float gx = (FULL_KEY_LEFT_UNIT[n] - whiteOffset) * whiteW;
				linePaint.setColor(0x4363cae0);
				canvas.drawLine(gx, 0, gx, rollH, linePaint);
			} else if (pc == 5) {
				float gx = (FULL_KEY_LEFT_UNIT[n] - whiteOffset) * whiteW;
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

		Arrays.fill(activeKeyChannel, (byte) -1);
		Arrays.fill(activeKeyVel, (byte) 0);
		glowPtCount = 0;
		if (!motionKeyDepth) {
			canvas.save();
			canvas.clipRect(0, 0, w, rollH);
		}
		boolean anySustainTailActive = false;
		final long nowUptimeMs = SystemClock.uptimeMillis();

		if (tl != null && !timelinePending) {
			final float now = playheadMs;
			final float winEnd = now + windowMs;
			final int keyOff = JNIHandler.keyOffset;
			final int startIdx = tl.firstActiveAt((int) now);
			final float minNoteH = 2.8f * density;

			drawGlideRibbons(canvas, tl, true, startIdx, now, winEnd, windowMs, keyOff, rollH, rollH, whiteW, w, h);

			for (int i = startIdx; i < tl.count; i++) {
				int sMs = tl.startMs[i];
				if (sMs > winEnd) break;
				int eMs = tl.endMs[i];
				if (eMs <= now) continue;
				int ch = tl.channel[i] & 0xFF;
				boolean isDrum = JNIHandler.isChannelDrum(ch);
				int n = (tl.note[i] & 0xFF) + (isDrum ? 0 : keyOff);
				if (n < rLow || n > rHigh) continue;
				boolean muted = JNIHandler.isChannelMuted(ch);
				int relMs = tl.releaseMs != null ? tl.releaseMs[i] : eMs;
				int keyRelMs = Math.max(sMs + 35, relMs);
				boolean hasSustainTail = motionSustain && relMs < eMs;
				int drawEndMs = motionSustain ? eMs : keyRelMs;
				if (drawEndMs <= now) continue;
				boolean keyHeld = !playbackStopped && sMs <= now && now < (motionKeyDepth ? keyRelMs : Math.max(sMs + 1, relMs));
				boolean sounding = !playbackStopped && (sMs <= now && drawEndMs > now);
				if (hasSustainTail && !muted && sounding) {
					anySustainTailActive = true;
				}
				int sampleMs = sounding ? Math.round(now) : sMs;

				float pitchSemis = 0f;
				if (motionBend && !isDrum) {
					pitchSemis += tl.pitchBendSemisAt(ch, sampleMs);
				}
				if (motionVibrato && sounding && !isDrum) {
					pitchSemis += vibratoSemis(tl.modulationAt(ch, sampleMs), Math.max(0, sampleMs - sMs), ch);
				}
				float drawPitch = Math.max(rLow, Math.min(rHigh, n + pitchSemis));

				if (keyHeld && !muted) markKey(n, drawPitch, ch, tl.velocity[i]);

				float rawW = FULL_KEY_WIDTH_UNIT[n] * whiteW;
				float padX = Math.min(rawW * 0.25f, Math.max(0.8f, rawW * 0.16f));
				float baseW = Math.max(1.6f, rawW - padX * 2f);
				float dyn = motionDynamics ? tl.dynamicsAt(ch, sampleMs) : 1f;
				float barW = motionDynamics ? Math.max(1.6f, baseW * dynamicsScale(dyn)) : baseW;
				float centerX = continuousKeyCenterUnit(drawPitch, rLow, rHigh) * whiteW;
				float x0 = centerX - barW * 0.5f;
				float x1 = x0 + barW;
				float dynBright = (motionDynamics && !muted) ? dynamicsBrightness(dyn) : 1f;
				int baseColor = channelColor(ch, muted);

				if (hasSustainTail) {
					// Finger-held body
					if (relMs > now) {
						boolean heldSounding = !playbackStopped && (sMs <= now && relMs > now);
						float yBottom = rollH - Math.max(0f, (sMs - now) / windowMs) * rollH;
						float yTop = rollH - Math.min(1f, (relMs - now) / windowMs) * rollH;
						if (yBottom - yTop < minNoteH) yTop = Math.max(0f, yBottom - minNoteH);
						if (heldSounding && !muted) {
							float halo = 1.9f * density;
							glowPaint.setColor((baseColor & 0x00FFFFFF) | 0x58000000);
							rect.set(x0 - halo, Math.max(0f, yTop - halo), x1 + halo, Math.min(rollH, yBottom + halo * 0.5f));
							canvas.drawRoundRect(rect, radius + halo * 0.4f, radius + halo * 0.4f, glowPaint);
						}
						setNoteFill(baseColor, heldSounding, muted, tl.velocity[i]);
						if (dynBright < 0.999f) paint.setAlpha(Math.max(46, Math.round(paint.getAlpha() * dynBright)));
						rect.set(x0, yTop, x1, yBottom);
						canvas.drawRoundRect(rect, radius, radius, paint);
						if (heldSounding && !muted) {
							canvas.drawRoundRect(rect, radius, radius, activeStrokePaint);
							drawAttack(canvas, true, now - sMs);
						}
					}
					// Sustain pedal tail (slender & translucent, slides cleanly with bar)
					if (eMs > now) {
						float tyBottom = rollH - Math.max(0f, (relMs - now) / windowMs) * rollH;
						float tyTop = rollH - Math.min(1f, (eMs - now) / windowMs) * rollH;
						if (tyBottom - tyTop > minNoteH + noteGapY) tyTop += noteGapY;
						tyTop = Math.max(0f, tyTop);
						if (tyBottom > tyTop) {
							float inset = barW * 0.18f;
							setNoteFill(baseColor, false, muted, tl.velocity[i]);
							if (!muted) paint.setAlpha(Math.max(46, Math.round(paint.getAlpha() * 0.54f * dynBright)));
							rect.set(x0 + inset, tyTop, x1 - inset, tyBottom);
							canvas.drawRoundRect(rect, radius * 0.7f, radius * 0.7f, paint);
						}
					}
					continue;
				}

				float yBottom = rollH - Math.max(0f, (sMs - now) / windowMs) * rollH;
				float yTop = rollH - Math.min(1f, (drawEndMs - now) / windowMs) * rollH;
				if (yBottom - yTop > minNoteH + noteGapY) {
					yTop += noteGapY;
				} else if (yBottom - yTop < minNoteH) {
					yTop = yBottom - minNoteH;
				}
				yTop = Math.max(0f, yTop);

				if (sounding && !muted) {
					float halo = 1.9f * density;
					glowPaint.setColor((baseColor & 0x00FFFFFF) | 0x58000000);
					rect.set(x0 - halo, Math.max(0f, yTop - halo), x1 + halo, Math.min(rollH, yBottom + halo * 0.5f));
					canvas.drawRoundRect(rect, radius + halo * 0.4f, radius + halo * 0.4f, glowPaint);
				}
				setNoteFill(baseColor, sounding, muted, tl.velocity[i]);
				if (dynBright < 0.999f) paint.setAlpha(Math.max(46, Math.round(paint.getAlpha() * dynBright)));
				rect.set(x0, yTop, x1, yBottom);
				canvas.drawRoundRect(rect, radius, radius, paint);
				if (sounding && !muted) {
					canvas.drawRoundRect(rect, radius, radius, activeStrokePaint);
					drawAttack(canvas, true, now - sMs);
				} else if (!muted && yBottom - yTop > 3f * density) {
					glowPaint.setColor(0x28FFFFFF);
					canvas.drawRect(x0, yTop + radius * 0.4f, x0 + Math.max(0.8f, barW * 0.18f), yBottom - radius * 0.4f, glowPaint);
				}
			}
			paint.setAlpha(255);
		} else if (!timelinePending && !playbackStopped) {
			final float rowStep = rollH / LIVE_COLS;
			final long now = nowUptimeMs;
			final int liveBase = head * 128;
			for (int n = rLow; n <= rHigh; n++) {
				byte ch = history[liveBase + n];
				if (ch >= 0 && !JNIHandler.isChannelMuted(ch & 0xFF)) {
					markKey(n, n, ch, (byte) 100);
				}
			}
			for (int c = 0; c < LIVE_COLS; c++) {
				int col = (head - c + LIVE_COLS) % LIVE_COLS;
				int base = col * 128;
				float yBottom = rollH - c * rowStep;
				float yTop = yBottom - rowStep;
				for (int n = rLow; n <= rHigh; n++) {
					byte ch = history[base + n];
					if (ch < 0) continue;
					boolean muted = JNIHandler.isChannelMuted(ch & 0xFF);
					paint.setColor(channelColor(ch & 0xFF, muted));
					float rawW = FULL_KEY_WIDTH_UNIT[n] * whiteW;
					float padX = Math.min(rawW * 0.25f, Math.max(0.8f, rawW * 0.16f));
					float x0 = (FULL_KEY_LEFT_UNIT[n] - whiteOffset) * whiteW + padX;
					float x1 = (FULL_KEY_LEFT_UNIT[n] - whiteOffset) * whiteW + rawW - padX;
					rect.set(x0, yTop, x1, Math.min(rollH, yBottom + 0.6f));
					canvas.drawRoundRect(rect, radius, radius, paint);
					if (c == 0 && !muted) drawAttack(canvas, true, now - liveAttackMs[n]);
				}
			}
		}

		if (!motionKeyDepth) canvas.restore();
		boolean anyFading = updateKeyAnimations(nowUptimeMs);

		// Soft keyboard-lip shadow above bottom keyboard
		glowPaint.setColor(0x30000000);
		canvas.drawRect(0, Math.max(0f, rollH - 2.5f * density), w, rollH, glowPaint);
		glowPaint.setColor(0x16000000);
		canvas.drawRect(0, Math.max(0f, rollH - 5.5f * density), w, Math.max(0f, rollH - 2.5f * density), glowPaint);

		if (glowPtCount > 0) {
			canvas.save();
			canvas.clipRect(0f, 0f, w, rollH);
			for (int g = 0; g < glowPtCount; g++) {
				float gx = continuousKeyCenterUnit(glowPitchBuf[g], rLow, rHigh) * whiteW;
				light(canvas, glowChBuf[g], gx, rollH, whiteW * 1.75f, Math.min(rollH * .16f, 32 * density));
			}
			canvas.restore();
		}
		// Clean studio white keys (calm when idle; subtle inset depression on press)
		final int idleWhiteV = Color.rgb(234, 239, 245);
		final float idleWhiteLipH = 2.6f * density;
		for (int n = rLow; n <= rHigh; n++) {
			if (isBlackKey(n)) continue;
			float x0 = (FULL_KEY_LEFT_UNIT[n] - whiteOffset) * whiteW;
			float x1 = x0 + whiteW;
			float lx = x0 + 0.4f;
			float rx = x1 - 0.4f;
			float press = keyPressProgress(n, nowUptimeMs);
			byte liveCh = activeKeyChannel[n] >= 0 ? activeKeyChannel[n] : (press > 0f ? keyLastChannel[n] : -1);
			boolean hasColor = liveCh >= 0 && press > 0f;
			float depress = (motionKeyDepth && hasColor) ? computeKeyDepression(press, keyLastVel[n] & 127) : 0f;
			if (hasColor) {
				int targetCol = keyColor(liveCh);
				paint.setColor(press >= 0.999f ? targetCol : blendColor(idleWhiteV, targetCol, press));
			} else {
				paint.setColor(idleWhiteV);
			}
			canvas.drawRect(lx, rollH, rx, h, paint);

			// Whisper-clean idle bottom bevel (flattens smoothly as the key depresses)
			float bevelBottom = idleWhiteLipH * (1f - depress * 0.88f);
			if ((motionKeyDepth || !hasColor) && bevelBottom > 0.35f) {
				paint.setColor(hasColor
						? blendColor(Color.rgb(200, 208, 220), paint.getColor(), press * 0.55f)
						: Color.rgb(200, 208, 220));
				canvas.drawRect(lx, h - bevelBottom, rx, h, paint);
			}
			// Tasteful inset depression shadow only while pressed / releasing
			if (depress > 0.02f) {
				float sideW = Math.min((rx - lx) * 0.22f, 1.4f * density) * depress;
				glowPaint.setColor(alphaColor(0x000000, Math.round(78 * depress)));
				canvas.drawRect(lx, rollH, lx + sideW, h, glowPaint);
				glowPaint.setColor(alphaColor(0x000000, Math.round(52 * depress)));
				canvas.drawRect(rx - sideW, rollH, rx, h, glowPaint);
				glowPaint.setColor(alphaColor(0x000000, Math.round(74 * depress)));
				canvas.drawRect(lx, rollH, rx, Math.min(h, rollH + 3.8f * density * depress), glowPaint);
				glowPaint.setColor(alphaColor(0x000000, Math.round(24 * depress)));
				canvas.drawRect(lx, rollH, rx, Math.min(h, rollH + 10f * density * depress), glowPaint);
			}
		}

		// Clean studio black keys (calm when idle; subtle inset & foreshortening on press)
		final float blackH = keyH * 0.62f;
		final int idleBlackV = Color.rgb(20, 24, 32);
		for (int n = rLow; n <= rHigh; n++) {
			if (!isBlackKey(n)) continue;
			float x0 = (FULL_KEY_LEFT_UNIT[n] - whiteOffset) * whiteW;
			float x1 = x0 + FULL_KEY_WIDTH_UNIT[n] * whiteW;
			float press = keyPressProgress(n, nowUptimeMs);
			byte liveCh = activeKeyChannel[n] >= 0 ? activeKeyChannel[n] : (press > 0f ? keyLastChannel[n] : -1);
			boolean hasColor = liveCh >= 0 && press > 0f;
			float depress = (motionKeyDepth && hasColor) ? computeKeyDepression(press, keyLastVel[n] & 127) : 0f;
			float bkBot = Math.max(rollH + 4f * density, rollH + blackH - 1.5f * density * depress);
			if (hasColor) {
				int targetCol = keyColor(liveCh);
				paint.setColor(press >= 0.999f ? targetCol : blendColor(idleBlackV, targetCol, press));
			} else {
				paint.setColor(idleBlackV);
			}
			rect.set(x0, rollH, x1, bkBot);
			canvas.drawRoundRect(rect, 1.5f * density, 1.5f * density, paint);
			if ((motionKeyDepth || !hasColor) && depress < 0.75f && x1 - x0 > 3f * density) {
				paint.setColor(Color.rgb(50, 60, 78));
				float bkAccentH = 1.8f * density * (1f - depress);
				canvas.drawRect(x0 + 1f, bkBot - bkAccentH - 1.0f * density, x1 - 1f, bkBot - 1.0f * density, paint);
			}
			if (depress > 0.02f) {
				glowPaint.setColor(alphaColor(0x000000, Math.round(82 * depress)));
				canvas.drawRect(x0, rollH, x1, Math.min(bkBot, rollH + 3.2f * density * depress), glowPaint);
			}
		}
		// Crisp restrained strike line (+ subtle sustain pedal shimmer on roll side so key depth stays crisp)
		if (motionKeyDepth && !playbackStopped && motionSustain && anySustainTailActive && tl != null && !timelinePending && tl.isSustainPedalDownAt((int) playheadMs)) {
			glowPaint.setColor(0x4C64D2FF);
			canvas.drawRect(0, Math.max(0f, rollH - 3.2f * density), w, rollH, glowPaint);
		}
		linePaint.setColor(0x9090CAF9);
		linePaint.setStrokeWidth(1.25f * density);
		canvas.drawLine(0, rollH - 0.6f * density, w, rollH - 0.6f * density, linePaint);
		linePaint.setStrokeWidth(1f);
		if (anyFading) postInvalidateOnAnimation();
	}
}
