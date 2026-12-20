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
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import com.xperia64.timidityae.JNIHandler;
import java.util.Arrays;

public class LevelMeterView extends PlaybackAnalysisView {
    private static final float[] MASTER_TICKS_DB = {-36f, -18f, -6f};
    private final StereoLevels signal = new StereoLevels();
    private final float[] rms = new float[2], peak = new float[2], hold = new float[2], displayHold = new float[2];
    private final long[] holdUntil = new long[2], displayHoldUpdatedMs = new long[2];
    private final String[] dbLabels = new String[73];
    public interface OnMixerInteractionListener {
        void onMixerStateChanged();
        void onChannelSelected(int channel, int originalProgram);
    }

    private final MidiPartLanes lanes;
    private final int touchSlop;
    private OnMixerInteractionListener mixerListener;
    private float downX, downY;
    private boolean tapCandidate;

    public LevelMeterView(Context context, AttributeSet attrs) {
        super(context, attrs);
        lanes = new MidiPartLanes(this);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        for (int i = 0; i < dbLabels.length; i++) dbLabels[i] = i == 72 ? "−∞" : Integer.toString(-i);
        clearAnalysis();
    }

    public void setOnMixerInteractionListener(OnMixerInteractionListener listener) {
        mixerListener = listener;
    }

    public void setShowAllChannels(boolean showAll) {
        lanes.setShowAllChannels(showAll);
    }

    public boolean isShowAllChannels() {
        return lanes.isShowAllChannels();
    }

    public int getTotalEngineChannels() {
        return lanes.totalEngineChannels();
    }
    @Override
    protected String title() {
        return lanes.title();
    }
    @Override
    protected void clearAnalysis() {
        Arrays.fill(rms, StereoLevels.FLOOR);
        Arrays.fill(peak, StereoLevels.FLOOR);
        Arrays.fill(hold, StereoLevels.FLOOR);
        Arrays.fill(displayHold, StereoLevels.FLOOR);
        Arrays.fill(holdUntil, 0);
        Arrays.fill(displayHoldUpdatedMs, 0);
        lanes.reset();
        if (!JNIHandler.isActive()) {
            lanes.clearScore();
        }
    }
    @Override
    protected void analyze() {
        long nowMs = SystemClock.uptimeMillis();
        signal.measure(left, right, Math.max(1, rate / 30));
        for (int i = 0; i < 2; i++) {
            rms[i] = Math.max(signal.rms[i], rms[i] - elapsed * 35);
            peak[i] = signal.peak[i];
            if (peak[i] >= hold[i]) {
                hold[i] = peak[i];
                holdUntil[i] = frame + rate * 6L / 5L;
            } else if (frame < holdUntil[i] - rate * 2L) {
                holdUntil[i] = frame + rate * 6L / 5L;
            } else if (frame > holdUntil[i]) {
                hold[i] = Math.max(peak[i], hold[i] - elapsed * 12f);
            }
            if (hold[i] > displayHold[i] || nowMs - displayHoldUpdatedMs[i] >= 150L) {
                displayHold[i] = hold[i];
                displayHoldUpdatedMs[i] = nowMs;
            }
        }
    }

    @Override protected boolean followDisplayRefresh() { return true; }
    @Override protected boolean decayWhilePaused() { return true; }
    @Override protected boolean usesStickyHeader() { return true; }
    @Override protected boolean decayStep(float dt) {
        boolean any = false;
        long nowMs = SystemClock.uptimeMillis();
        for (int i = 0; i < 2; i++) {
            holdUntil[i] = 0;
            rms[i] = Math.max(StereoLevels.FLOOR, rms[i] - dt * 35f);
            peak[i] = Math.max(StereoLevels.FLOOR, peak[i] - dt * 50f);
            hold[i] = Math.max(StereoLevels.FLOOR, hold[i] - dt * 18f);
            if (hold[i] <= StereoLevels.FLOOR + 0.1f || nowMs - displayHoldUpdatedMs[i] >= 150L) {
                displayHold[i] = hold[i];
                displayHoldUpdatedMs[i] = nowMs;
            }
            if (rms[i] > StereoLevels.FLOOR + 0.1f || peak[i] > StereoLevels.FLOOR + 0.1f || hold[i] > StereoLevels.FLOOR + 0.1f) {
                any = true;
            }
        }
        any |= lanes.decayStep(dt);
        return any;
    }
    @Override protected void updatePresentation(int latencyMs) { lanes.update(latencyMs, frame); }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int hMode = MeasureSpec.getMode(heightSpec);
        int hSize = MeasureSpec.getSize(heightSpec);
        int minRequired = lanes.minHeight(width);
        int height;
        if (hMode == MeasureSpec.EXACTLY) {
            height = hSize;
        } else if (hMode == MeasureSpec.UNSPECIFIED) {
            height = minRequired;
        } else {
            height = Math.min(hSize, minRequired);
        }
        setMeasuredDimension(resolveSize(width, widthSpec), height);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                downY = event.getY();
                tapCandidate = true;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (tapCandidate) {
                    float dx = event.getX() - downX;
                    float dy = event.getY() - downY;
                    if (dx * dx + dy * dy > (float) touchSlop * touchSlop) {
                        tapCandidate = false;
                    }
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (tapCandidate) {
                    tapCandidate = false;
                    float stickyBottom = parentScrollY() + (27f + 31f) * dp;
                    if (event.getY() < stickyBottom) {
                        return true;
                    }
                    performClick();
                    int hit = lanes.hitTest(event.getX(), event.getY());
                    int kind = hit & 3;
                    int ch = hit >>> 2;
                    if (kind == MidiPartLanes.HIT_MUTE) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        JNIHandler.toggleChannelMute(ch);
                        invalidate();
                        if (mixerListener != null) mixerListener.onMixerStateChanged();
                        return true;
                    } else if (kind == MidiPartLanes.HIT_SOLO) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        JNIHandler.toggleChannelSolo(ch);
                        invalidate();
                        if (mixerListener != null) mixerListener.onMixerStateChanged();
                        return true;
                    } else if (kind == MidiPartLanes.HIT_CARD) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        if (mixerListener != null) {
                            mixerListener.onChannelSelected(ch, lanes.scoreProgramForChannel(ch));
                        }
                        return true;
                    }
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                tapCandidate = false;
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
    @Override protected void onDetachedFromWindow() {
        lanes.detach(); super.onDetachedFromWindow();
    }
    private static float fraction(float db) {
        return Math.max(0f, Math.min(1f, (db + 72f) / 72f));
    }
    @Override
    protected void plot(Canvas c, float w, float top, float bottom) {
        if (w <= 0f || bottom <= top + 40 * dp)
            return;
        float cardH = 27 * dp;
        lanes.draw(c, w, top + cardH + 4 * dp, bottom);
    }

    @Override
    protected void drawStickyOverlay(Canvas c, float w, float top) {
        if (w <= 10 * dp) return;
        box(c, 0, top, w, top + 31 * dp, 0xff09111e);
        // Compact Stereo Master L/R card (27dp tall + 4dp gap = 31dp total)
        float cardL = 5 * dp, cardR = w - 5 * dp;
        float cardH = 27 * dp;
        float cardRad = 4 * dp;
        ink.setStyle(Paint.Style.FILL);
        ink.setColor(0xff101f31);
        c.drawRoundRect(cardL, top, cardR, top + cardH, cardRad, cardRad, ink);

        float barL = cardL + 16 * dp, barR = cardR - 28 * dp;
        float barSpan = Math.max(1f, barR - barL);
        float barH = 8 * dp;
        float barRad = barH * 0.5f;
        float warnX = barL + barSpan * fraction(-12f);
        float hotX = barL + barSpan * fraction(-3f);

        for (int ch = 0; ch < 2; ch++) {
            float y = top + 4 * dp + ch * (barH + 3 * dp);
            float b = y + barH;
            // Groove
            ink.setColor(0xff213249);
            c.drawRoundRect(barL, y, barR, b, barRad, barRad, ink);
            // Subtle scale ticks inside groove (-36, -18, -6 dB)
            ink.setColor(0x44adbbc6);
            for (float tickDb : MASTER_TICKS_DB) {
                float tx = barL + barSpan * fraction(tickDb);
                c.drawRect(tx, y, tx + Math.max(1f, 0.7f * dp), b, ink);
            }
            // Peak wash
            float peakF = fraction(peak[ch]);
            if (peakF > 0.005f) {
                ink.setColor(0xff265664);
                c.drawRoundRect(barL, y, Math.min(barR, barL + Math.max(barH, barSpan * peakF)), b, barRad, barRad, ink);
            }
            // RMS bar with green/amber/red zones
            float rmsF = fraction(rms[ch]);
            if (rmsF > 0.005f) {
                float fillR = Math.min(barR, barL + Math.max(barH, barSpan * rmsF));
                ink.setColor(0xff5be0ca);
                c.drawRoundRect(barL, y, fillR, b, barRad, barRad, ink);
                if (fillR > warnX) {
                    ink.setColor(0xffffcf85);
                    c.drawRoundRect(warnX, y, fillR, b, barRad, barRad, ink);
                }
                if (fillR > hotX) {
                    ink.setColor(0xffff7566);
                    c.drawRoundRect(hotX, y, fillR, b, barRad, barRad, ink);
                }
            }
            // Peak hold tick
            int value = Math.max(0, Math.min(72, Math.round(-hold[ch])));
            if (hold[ch] > StereoLevels.FLOOR && value < 72) {
                float px = Math.min(barR, barL + barSpan * fraction(hold[ch]));
                int holdCol = hold[ch] > -3f ? 0xffff7566 : (hold[ch] > -12f ? 0xffffcf85 : 0xffeef6fa);
                box(c, Math.max(barL, px - 1.8f * dp), y - 0.5f * dp, px, b + 0.5f * dp, holdCol);
            }
            text(c, ch == 0 ? "L" : "R", cardL + 5 * dp, b - 0.5f * dp, 9.5f, 0xffb8ccd6, Paint.Align.LEFT);

            int dbCol = displayHold[ch] > -3f ? 0xffff7566 : (displayHold[ch] > -12f ? 0xffffcf85 : 0xffcfdce3);
            int dispVal = Math.max(0, Math.min(72, Math.round(-displayHold[ch])));
            text(c, dbLabels[dispVal], cardR - 5 * dp, b - 0.5f * dp, 9.5f, dbCol, Paint.Align.RIGHT);
            // dB label drawn above using displayHold
        }

        // End sticky Master L/R card
    }
}
