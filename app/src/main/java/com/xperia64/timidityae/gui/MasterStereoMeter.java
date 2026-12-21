package com.xperia64.timidityae.gui;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;

import java.util.Arrays;

/** Shared L/R master level card used by both the channel meters and keyboard grid. */
final class MasterStereoMeter {
    static final float CARD_HEIGHT_DP = 27f;
    static final float CARD_GAP_DP = 4f;

    private static final float[] MASTER_TICKS_DB = {-36f, -18f, -6f};

    private final StereoLevels signal = new StereoLevels();
    private final float[] rms = new float[2];
    private final float[] peak = new float[2];
    private final float[] hold = new float[2];
    private final float[] displayHold = new float[2];
    private final long[] holdUntil = new long[2];
    private final long[] displayHoldUpdatedMs = new long[2];
    private final String[] dbLabels = new String[73];

    MasterStereoMeter() {
        for (int i = 0; i < dbLabels.length; i++) {
            dbLabels[i] = i == 72 ? "−∞" : Integer.toString(-i);
        }
        clear();
    }

    void clear() {
        Arrays.fill(rms, StereoLevels.FLOOR);
        Arrays.fill(peak, StereoLevels.FLOOR);
        Arrays.fill(hold, StereoLevels.FLOOR);
        Arrays.fill(displayHold, StereoLevels.FLOOR);
        Arrays.fill(holdUntil, 0L);
        Arrays.fill(displayHoldUpdatedMs, 0L);
    }

    void resetPeakHold() {
        for (int i = 0; i < 2; i++) {
            hold[i] = Math.max(StereoLevels.FLOOR, peak[i]);
            displayHold[i] = hold[i];
            holdUntil[i] = 0L;
            displayHoldUpdatedMs[i] = 0L;
        }
    }

    void analyze(float[] left, float[] right, int frames, float elapsed, long frame, int rate) {
        long nowMs = SystemClock.uptimeMillis();
        int safeRate = Math.max(1, rate);
        signal.measure(left, right, Math.max(1, frames));
        for (int i = 0; i < 2; i++) {
            rms[i] = Math.max(signal.rms[i], rms[i] - elapsed * 35f);
            peak[i] = signal.peak[i];
            if (peak[i] >= hold[i]) {
                hold[i] = peak[i];
                holdUntil[i] = frame + safeRate * 6L / 5L;
            } else if (frame < holdUntil[i] - safeRate * 2L) {
                holdUntil[i] = frame + safeRate * 6L / 5L;
            } else if (frame > holdUntil[i]) {
                hold[i] = Math.max(peak[i], hold[i] - elapsed * 12f);
            }
            if (hold[i] > displayHold[i] || nowMs - displayHoldUpdatedMs[i] >= 150L) {
                displayHold[i] = hold[i];
                displayHoldUpdatedMs[i] = nowMs;
            }
        }
    }

    boolean decay(float dt) {
        boolean any = false;
        long nowMs = SystemClock.uptimeMillis();
        for (int i = 0; i < 2; i++) {
            holdUntil[i] = 0L;
            rms[i] = Math.max(StereoLevels.FLOOR, rms[i] - dt * 35f);
            peak[i] = Math.max(StereoLevels.FLOOR, peak[i] - dt * 50f);
            hold[i] = Math.max(StereoLevels.FLOOR, hold[i] - dt * 18f);
            if (hold[i] <= StereoLevels.FLOOR + 0.1f
                    || nowMs - displayHoldUpdatedMs[i] >= 150L) {
                displayHold[i] = hold[i];
                displayHoldUpdatedMs[i] = nowMs;
            }
            if (rms[i] > StereoLevels.FLOOR + 0.1f
                    || peak[i] > StereoLevels.FLOOR + 0.1f
                    || hold[i] > StereoLevels.FLOOR + 0.1f) {
                any = true;
            }
        }
        return any;
    }

    void draw(Canvas c, Paint ink, float dp, float width, float top) {
        if (width <= 10 * dp) return;
        float cardL = 3 * dp;
        float cardR = width - 3 * dp;
        float cardH = CARD_HEIGHT_DP * dp;
        float cardRad = 4 * dp;
        ink.setStyle(Paint.Style.FILL);
        ink.setColor(0xff101f31);
        c.drawRoundRect(cardL, top, cardR, top + cardH, cardRad, cardRad, ink);

        float barL = cardL + 16 * dp;
        float barR = cardR - 28 * dp;
        float barSpan = Math.max(1f, barR - barL);
        float barH = 8 * dp;
        float barRad = barH * 0.5f;
        float warnX = barL + barSpan * fraction(-12f);
        float hotX = barL + barSpan * fraction(-3f);

        for (int ch = 0; ch < 2; ch++) {
            float y = top + 4 * dp + ch * (barH + 3 * dp);
            float b = y + barH;
            ink.setColor(0xff213249);
            c.drawRoundRect(barL, y, barR, b, barRad, barRad, ink);
            ink.setColor(0x44adbbc6);
            for (float tickDb : MASTER_TICKS_DB) {
                float tx = barL + barSpan * fraction(tickDb);
                c.drawRect(tx, y, tx + Math.max(1f, 0.7f * dp), b, ink);
            }
            float peakF = fraction(peak[ch]);
            if (peakF > 0.005f) {
                ink.setColor(0xff265664);
                c.drawRoundRect(barL, y,
                        Math.min(barR, barL + Math.max(barH, barSpan * peakF)), b,
                        barRad, barRad, ink);
            }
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
            int value = Math.max(0, Math.min(72, Math.round(-hold[ch])));
            if (hold[ch] > StereoLevels.FLOOR && value < 72) {
                float px = Math.min(barR, barL + barSpan * fraction(hold[ch]));
                int holdCol = hold[ch] > -3f ? 0xffff7566
                        : (hold[ch] > -12f ? 0xffffcf85 : 0xffeef6fa);
                ink.setColor(holdCol);
                c.drawRect(Math.max(barL, px - 1.8f * dp), y - 0.5f * dp,
                        px, b + 0.5f * dp, ink);
            }
            ink.setColor(0xffb8ccd6);
            ink.setTextAlign(Paint.Align.LEFT);
            ink.setTextSize(9.5f * dp);
            c.drawText(ch == 0 ? "L" : "R", cardL + 5 * dp, b - 0.5f * dp, ink);

            int dbCol = displayHold[ch] > -3f ? 0xffff7566
                    : (displayHold[ch] > -12f ? 0xffffcf85 : 0xffcfdce3);
            int dispVal = Math.max(0, Math.min(72, Math.round(-displayHold[ch])));
            ink.setColor(dbCol);
            ink.setTextAlign(Paint.Align.RIGHT);
            c.drawText(dbLabels[dispVal], cardR - 5 * dp, b - 0.5f * dp, ink);
        }
    }

    private static float fraction(float db) {
        return Math.max(0f, Math.min(1f, (db + 72f) / 72f));
    }
}
