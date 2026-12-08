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
    private long sampledAt, previousFrame = -1, lastRawAudible = Long.MIN_VALUE;
    private String route = "";

    protected PlaybackAnalysisView(Context context, AttributeSet attrs) {
        super(context, attrs);
        dp = getResources().getDisplayMetrics().density;
    }

    public final void setRunning(boolean active) {
        running = active;
        if (active && !consumerHeld) {
            AudioTap.acquireConsumer();
            consumerHeld = true;
        } else if (!active && consumerHeld) {
            AudioTap.releaseConsumer();
            consumerHeld = false;
        }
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
    protected void onDetachedFromWindow() {
        if (consumerHeld) {
            AudioTap.releaseConsumer();
            consumerHeld = false;
        }
        running = false;
        super.onDetachedFromWindow();
    }

    protected void onRunningChanged(boolean active) {}

    protected abstract void clearAnalysis();
    protected abstract void analyze();
    protected abstract void plot(Canvas canvas, float width, float top, float bottom);
    protected abstract String title();
    protected void updatePresentation(int latencyMs) {}
    protected boolean followDisplayRefresh() { return false; }

    @Override
    protected final void onDraw(Canvas canvas) {
        int currentEpoch = AudioTap.generation();
        long now = SystemClock.uptimeMillis();
        boolean active = JNIHandler.isActive() && JNIHandler.mAudioTrack != null;
        if (epoch != currentEpoch || (!active && hadAudio)) {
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
        if (active && running) {
            rate = JNIHandler.getRate();
            if (rate <= 0) rate = 44100;
            long rawAudible = AudioTap.audibleFrame(JNIHandler.getAudioTrackPlayedFrames(), rate, delayMs);
            if (lastRawAudible != Long.MIN_VALUE && rawAudible < lastRawAudible - (long) rate / 2) {
                // Only clear waterfall/meters on a real backward seek (>500 ms), not minor BT latency jitter.
                clearAnalysis();
                previousFrame = -1;
                clockSmoother.reset();
            }
            lastRawAudible = rawAudible;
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
            if (frame != previousFrame && AudioTap.read(frame, left, right)) {
                elapsed = previousFrame < 0
                    ? .033f
                    : Math.max(0.004f, Math.min(.25f, (frame - previousFrame) / (float) rate));
                analyze();
                previousFrame = frame;
            }
            updatePresentation(delayMs);
        }
        canvas.drawColor(0xff101820);
        text(canvas, title(), 10 * dp, 17 * dp, 12, 0xffe5eff5, Paint.Align.LEFT);
        text(canvas, route, getWidth() - 10 * dp, 17 * dp, 11, 0xff8ccac8, Paint.Align.RIGHT);
        plot(canvas, getWidth(), 27 * dp, getHeight() - 4 * dp);
        if (running && isShown()) {
            if (isPlaying) {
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
        ink.setTextAlign(align);
        ink.setTextSize(size * dp);
        c.drawText(s, x, y, ink);
    }
    protected final void box(Canvas c, float x, float y, float r, float b, int color) {
        ink.setColor(color);
        c.drawRect(x, y, r, b, ink);
    }
}
