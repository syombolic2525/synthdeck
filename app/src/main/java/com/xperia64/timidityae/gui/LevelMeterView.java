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
import android.util.AttributeSet;
import android.view.MotionEvent;
import com.xperia64.timidityae.JNIHandler;

public class LevelMeterView extends PlaybackAnalysisView {
    private final MasterStereoMeter master = new MasterStereoMeter();

    private final MidiPartLanes lanes;
    private final ChannelTouchHelper touchHelper;

    public LevelMeterView(Context context, AttributeSet attrs) {
        super(context, attrs);
        lanes = new MidiPartLanes(this);
        lanes.setGridColumns(2);
        touchHelper = new ChannelTouchHelper(this, lanes, master);
        clearAnalysis();
    }

    public void setOnMixerInteractionListener(MixerInteractionListener listener) {
        touchHelper.setOnMixerInteractionListener(listener);
    }

    public void setViewportHeight(int heightPx) {
        lanes.setViewportHeight(heightPx);
    }

    public void setGridColumns(int columns) {
        lanes.setGridColumns(2);
    }

    public int getGridColumns() {
        return lanes.getGridColumns();
    }
    @Override
    protected String title() {
        return lanes.title();
    }
    @Override
    protected void clearAnalysis() {
        master.clear();
        lanes.reset();
        if (!JNIHandler.isActive()) {
            lanes.clearScore();
        }
    }
    @Override
    protected void analyze() {
        master.analyze(left, right, Math.max(1, rate / 30), elapsed, frame, rate);
    }

    @Override protected boolean followDisplayRefresh() { return true; }
    @Override protected boolean decayWhilePaused() { return true; }
    @Override protected boolean usesStickyHeader() { return true; }
    @Override protected boolean showsHeader() { return false; }
    @Override protected boolean decayStep(float dt) {
        boolean any = master.decay(dt);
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
        return touchHelper.onTouchEvent(event) || super.onTouchEvent(event);
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
    @Override protected void onDetachedFromWindow() {
        touchHelper.cancel();
        lanes.detach(); super.onDetachedFromWindow();
    }
    @Override
    protected void plot(Canvas c, float w, float top, float bottom) {
        if (w <= 0f || bottom <= top + 40 * dp)
            return;
        float cardH = MasterStereoMeter.CARD_HEIGHT_DP * dp;
        master.draw(c, ink, dp, w, top);
        lanes.draw(c, w, top + cardH + MasterStereoMeter.CARD_GAP_DP * dp, bottom);
    }

    @Override
    protected void drawStickyOverlay(Canvas c, float w, float top) {
        box(c, 0, top, w, top + (MasterStereoMeter.CARD_HEIGHT_DP + MasterStereoMeter.CARD_GAP_DP) * dp,
                0xff09111e);
        master.draw(c, ink, dp, w, top);
    }
}
