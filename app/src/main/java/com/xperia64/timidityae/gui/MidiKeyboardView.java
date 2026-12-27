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
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;

import java.util.Arrays;

/** Per-channel mini keyboards for the same active-channel cards as the meter view. */
public class MidiKeyboardView extends PlaybackAnalysisView {
    private final int[] activeMasks = new int[Math.max(64, JNIHandler.MAX_CHANNELS) * 4];
    private final int[] maskScratch = new int[4];
    private final int[] shiftedMasks = new int[4];
    private final MasterStereoMeter master = new MasterStereoMeter();
    private final MidiPartLanes lanes;
    private final int touchSlop;
    private final String titleText;
    private MixerInteractionListener mixerListener;
    private float downX, downY;
    private boolean tapCandidate;
    private long lastPollUptime;

    public MidiKeyboardView(Context context, AttributeSet attrs) {
        super(context, attrs);
        lanes = new MidiPartLanes(this);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        titleText = context.getString(R.string.meter_keyboard_title);
        clearAnalysis();
    }

    public void setOnMixerInteractionListener(MixerInteractionListener listener) {
        mixerListener = listener;
    }

    public void setViewportHeight(int heightPx) {
        lanes.setViewportHeight(heightPx);
    }

    public void setGridColumns(int columns) {
        lanes.setGridColumns(columns);
    }

    public int getGridColumns() {
        return lanes.getGridColumns();
    }

    @Override
    protected String title() {
        return titleText;
    }

    @Override
    protected boolean usesStickyHeader() {
        return true;
    }

    @Override
    protected boolean showsHeader() {
        return false;
    }

    @Override
    protected boolean followDisplayRefresh() {
        return true;
    }

    @Override
    protected boolean decayWhilePaused() {
        return true;
    }

    @Override
    protected void clearAnalysis() {
        master.clear();
        lanes.reset();
        Arrays.fill(activeMasks, 0);
        lastPollUptime = 0L;
        if (!JNIHandler.isActive()) lanes.clearScore();
    }

    @Override
    protected void analyze() {
        master.analyze(left, right, Math.max(1, rate / 30), elapsed, frame, rate);
    }

    @Override
    protected boolean decayStep(float dt) {
        boolean any = master.decay(dt);
        any |= lanes.decayStep(dt);
        return any;
    }

    @Override
    protected void updatePresentation(int latencyMs) {
        lanes.update(latencyMs, frame);
        long now = android.os.SystemClock.uptimeMillis();
        JNIHandler.PlaybackState state = JNIHandler.state;
        if (state != JNIHandler.PlaybackState.STATE_PLAYING
                && state != JNIHandler.PlaybackState.STATE_SEEKING) {
            Arrays.fill(activeMasks, 0);
            lastPollUptime = now;
            return;
        }
        if (lanes.hasScore() && lanes.synchronizedPlaybackMs() >= 0) {
            lanes.fillActiveNoteMasks(lanes.synchronizedPlaybackMs(), activeMasks);
            applyKeyOffsetToMasks();
            lastPollUptime = now;
            return;
        }
        if (now - lastPollUptime < 24L) return;
        lastPollUptime = now;
        try {
            JNIHandler.fetchActiveNotes(activeMasks);
            lanes.observeLiveKeys(activeMasks);
        } catch (Throwable ignored) {
            Arrays.fill(activeMasks, 0);
        }
    }

    private void applyKeyOffsetToMasks() {
        int offset = JNIHandler.keyOffset;
        if (offset == 0) return;
        int channels = Math.min(32, activeMasks.length / 4);
        for (int ch = 0; ch < channels; ch++) {
            if (JNIHandler.isChannelDrum(ch)) continue;
            int base = ch * 4;
            System.arraycopy(activeMasks, base, maskScratch, 0, 4);
            Arrays.fill(shiftedMasks, 0);
            for (int word = 0; word < 4; word++) {
                int bits = maskScratch[word];
                while (bits != 0) {
                    int bit = Integer.numberOfTrailingZeros(bits);
                    bits &= bits - 1;
                    int shifted = word * 32 + bit + offset;
                    if (shifted >= 0 && shifted < 128) {
                        shiftedMasks[shifted >> 5] |= 1 << (shifted & 31);
                    }
                }
            }
            System.arraycopy(shiftedMasks, 0, activeMasks, base, 4);
        }
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int hMode = MeasureSpec.getMode(heightSpec);
        int hSize = MeasureSpec.getSize(heightSpec);
        int minRequired = lanes.minHeight(width);
        int height = hMode == MeasureSpec.EXACTLY ? hSize
                : (hMode == MeasureSpec.UNSPECIFIED ? minRequired
                : Math.min(hSize, minRequired));
        setMeasuredDimension(resolveSize(width, widthSpec), height);
    }

    @Override
    protected void plot(Canvas c, float w, float top, float bottom) {
        if (w <= 0f || bottom <= top) return;
        float cardH = MasterStereoMeter.CARD_HEIGHT_DP * dp;
        master.draw(c, ink, dp, w, top);
        lanes.drawKeyboards(c, w, top + cardH + MasterStereoMeter.CARD_GAP_DP * dp,
                bottom, activeMasks);
    }

    @Override
    protected void drawStickyOverlay(Canvas c, float w, float top) {
        box(c, 0, top, w,
                top + (MasterStereoMeter.CARD_HEIGHT_DP + MasterStereoMeter.CARD_GAP_DP) * dp,
                0xff09111e);
        master.draw(c, ink, dp, w, top);
    }

    private final Runnable exclusiveSoloRunnable = new Runnable() {
        @Override
        public void run() {
            if (!tapCandidate) return;
            int hit = lanes.hitTest(downX, downY);
            if ((hit & 3) == MidiPartLanes.HIT_SOLO) {
                int ch = hit >>> 2;
                tapCandidate = false;
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                JNIHandler.clearChannelSolos();
                JNIHandler.toggleChannelSolo(ch);
                invalidate();
                if (mixerListener != null) mixerListener.onMixerStateChanged();
                android.widget.Toast.makeText(getContext(),
                        getContext().getString(com.xperia64.timidityae.R.string.mixer_exclusive_solo, ch + 1),
                        android.widget.Toast.LENGTH_SHORT).show();
            }
        }
    };

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                downY = event.getY();
                tapCandidate = true;
                removeCallbacks(exclusiveSoloRunnable);
                if ((lanes.hitTest(downX, downY) & 3) == MidiPartLanes.HIT_SOLO) {
                    postDelayed(exclusiveSoloRunnable, android.view.ViewConfiguration.getLongPressTimeout());
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (tapCandidate) {
                    float dx = event.getX() - downX;
                    float dy = event.getY() - downY;
                    if (dx * dx + dy * dy > (float) touchSlop * touchSlop) {
                        tapCandidate = false;
                        removeCallbacks(exclusiveSoloRunnable);
                    }
                }
                return true;
            case MotionEvent.ACTION_UP:
                removeCallbacks(exclusiveSoloRunnable);
                if (tapCandidate) {
                    tapCandidate = false;
                    float stickyBottom = parentScrollY()
                            + (MasterStereoMeter.CARD_HEIGHT_DP + MasterStereoMeter.CARD_GAP_DP) * dp;
                    if (event.getY() < stickyBottom) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        master.resetPeakHold();
                        invalidate();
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
                    }
                    if (kind == MidiPartLanes.HIT_SOLO) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        JNIHandler.toggleChannelSolo(ch);
                        invalidate();
                        if (mixerListener != null) mixerListener.onMixerStateChanged();
                        return true;
                    }
                    if (kind == MidiPartLanes.HIT_CARD) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        if (mixerListener != null) {
                            mixerListener.onChannelSelected(ch, lanes.scoreProgramForChannel(ch));
                        }
                        return true;
                    }
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(exclusiveSoloRunnable);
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

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(exclusiveSoloRunnable);
        tapCandidate = false;
        lanes.detach();
        super.onDetachedFromWindow();
    }
}
