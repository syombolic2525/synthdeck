package com.xperia64.timidityae.gui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;
import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.synth.AudioLatencyMonitor;
import com.xperia64.timidityae.util.SettingsStorage;

/** Both instruments sample the output clock and the piano-roll route calibration. */
public abstract class PlaybackAnalysisView extends View {
    protected final float[] left = new float[AudioTap.FFT_SIZE], right = new float[AudioTap.FFT_SIZE];
    protected final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    protected final float dp;
    protected int rate;
    protected long frame;
    protected double smoothFrame = Double.NaN;
    protected float elapsed;
    private final AudioClockSmoother clockSmoother = new AudioClockSmoother();
    private boolean running, hadAudio, consumerHeld;
    private int epoch = -1, delayMs;
    private long sampledAt, previousFrame = -1, lastRawAudible = Long.MIN_VALUE, lastPausedMs;
    private String route = "";

    protected PlaybackAnalysisView(Context context, AttributeSet attrs) {
        super(context, attrs);
        dp = getResources().getDisplayMetrics().density;
    }

    private void syncConsumer() {
        boolean want = running && isAttachedToWindow() && getWindowVisibility() == VISIBLE && isShown();
        if (want && !consumerHeld) {
            AudioTap.acquireConsumer();
            consumerHeld = true;
        } else if (!want && consumerHeld) {
            AudioTap.releaseConsumer();
            consumerHeld = false;
        }
    }

    public final void setRunning(boolean active) {
        running = active;
        syncConsumer();
        onRunningChanged(active);
        if (active) {
            sampledAt = 0;
            previousFrame = -1;
            lastRawAudible = Long.MIN_VALUE;
            smoothFrame = Double.NaN;
            clockSmoother.reset();
            postInvalidateOnAnimation();
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow(); if (running) { onRunningChanged(true); postInvalidateOnAnimation(); }
        syncConsumer();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        syncConsumer();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        syncConsumer();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (consumerHeld) {
            AudioTap.releaseConsumer();
            consumerHeld = false;
        }
        if (running) { onRunningChanged(false); }
        super.onDetachedFromWindow();
    }

    protected void onRunningChanged(boolean active) {}

    protected abstract void clearAnalysis();
    protected abstract void analyze();
    protected abstract void plot(Canvas canvas, float width, float top, float bottom);
    protected abstract String title();
    protected void updatePresentation(int latencyMs) {}
    protected boolean followDisplayRefresh() { return false; }
    protected boolean decayWhilePaused() { return false; }
    protected boolean decayStep(float dt) { return false; }
    protected boolean usesStickyHeader() { return false; }
    protected void drawStickyOverlay(Canvas canvas, float width, float top) {}
    protected final int parentScrollY() {
        return getParent() instanceof View ? Math.max(0, ((View) getParent()).getScrollY() - getTop()) : 0;
    }

    @Override
    protected final void onDraw(Canvas canvas) {
        int currentEpoch = AudioTap.generation();
        long now = SystemClock.uptimeMillis();
        boolean active = JNIHandler.isActive() && JNIHandler.mAudioTrack != null;
        if (epoch != currentEpoch || (!active && hadAudio)) {
            lastPausedMs = 0;
            clearAnalysis();
            previousFrame = -1;
            lastRawAudible = Long.MIN_VALUE;
            smoothFrame = Double.NaN;
            clockSmoother.reset();
            epoch = currentEpoch;
            sampledAt = 0;
        }
        hadAudio = active;
        if (sampledAt == 0 || now - sampledAt >= 1500) {
            AudioLatencyMonitor.Snapshot snap = JNIHandler.getAudioLatencySnapshot(getContext());
            delayMs = AudioLatencyMonitor.calibratedLatency(snap, SettingsStorage.prefs(getContext()));
            route = getResources().getString(
                snap.isBluetooth ? R.string.piano_latency_chip_bt : R.string.piano_latency_chip_local,
                delayMs);
            sampledAt = now;
        }
        boolean isPlaying = active && JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING;
        if (isPlaying) lastPausedMs = 0;
        if (active && running) {
            rate = JNIHandler.getRate();
            if (rate <= 0) rate = 44100;
            long rawAudible = AudioTap.audibleFrame(JNIHandler.getAudioTrackPlayedFrames(), rate, delayMs);
            if (rawAudible > 0L && lastRawAudible != Long.MIN_VALUE && rawAudible < lastRawAudible - (long) rate / 2) {
                // Only clear waterfall/meters on a real backward seek (>500 ms), not minor BT latency jitter.
                clearAnalysis();
                previousFrame = -1;
                clockSmoother.reset();
            }
            if (rawAudible > 0L) lastRawAudible = rawAudible;
            if (followDisplayRefresh()) {
                smoothFrame = clockSmoother.update(
                    rawAudible, AudioTap.written(), rate, isPlaying, System.nanoTime());
                frame = Math.round(smoothFrame);
            } else {
                smoothFrame = Double.NaN;
                frame = rawAudible;
                if (previousFrame >= 0 && frame < previousFrame) {
                    frame = previousFrame;
                }
            }
            if (isPlaying && frame != previousFrame && AudioTap.read(frame, left, right)) {
                elapsed = previousFrame < 0
                    ? .033f
                    : Math.max(0.004f, Math.min(.25f, (frame - previousFrame) / (float) rate));
                analyze();
                previousFrame = frame;
            }
            updatePresentation(delayMs);
        }
        boolean pausedDecaying = false;
        if (!isPlaying && running && JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED && decayWhilePaused()) {
            float dt = lastPausedMs == 0 ? 0.033f : Math.max(0.004f, Math.min(0.1f, (now - lastPausedMs) / 1000f));
            lastPausedMs = now;
            pausedDecaying = decayStep(dt);
        } else if (!isPlaying) {
            lastPausedMs = 0;
        }
        canvas.drawColor(0xff09111e);
        if (usesStickyHeader()) {
            plot(canvas, getWidth(), 27 * dp, getHeight() - 4 * dp);
            int sy = parentScrollY();
            box(canvas, 0, sy, getWidth(), sy + 27 * dp, 0xff09111e);
            text(canvas, title(), 10 * dp, sy + 17 * dp, 12, 0xffe5eff5, Paint.Align.LEFT);
            text(canvas, route, getWidth() - 10 * dp, sy + 17 * dp, 11, 0xff84decd, Paint.Align.RIGHT);
            drawStickyOverlay(canvas, getWidth(), sy + 27 * dp);
        } else {
        text(canvas, title(), 10 * dp, 17 * dp, 12, 0xffe5eff5, Paint.Align.LEFT);
        text(canvas, route, getWidth() - 10 * dp, 17 * dp, 11, 0xff84decd, Paint.Align.RIGHT);
        plot(canvas, getWidth(), 27 * dp, getHeight() - 4 * dp);
        }
        if (running && isShown()) {
            if (isPlaying || pausedDecaying) {
                if (followDisplayRefresh()) {
                    postInvalidateOnAnimation();
                } else {
                    postInvalidateDelayed(33);
                }
            } else if (JNIHandler.isActive()
                    && JNIHandler.mediaBackendFormat != JNIHandler.MediaFormat.FMT_MEDIAPLAYER
                    && (JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING
                        || JNIHandler.state == JNIHandler.PlaybackState.STATE_SEEKING)) {
                // AudioTrack is still initializing or seeking; re-check soon without spinning when paused.
                postInvalidateDelayed(50);
            }
        }
    }

    protected final void text(
        Canvas c, String s, float x, float y, float size, int color, Paint.Align align) {
        ink.setColor(color);
        if (s == null) return;
        ink.setTextAlign(align);
        ink.setTextSize(size * dp);
        c.drawText(s, x, y, ink);
    }
    protected final void box(Canvas c, float x, float y, float r, float b, int color) {
        ink.setColor(color);
        c.drawRect(x, y, r, b, ink);
    }
}
