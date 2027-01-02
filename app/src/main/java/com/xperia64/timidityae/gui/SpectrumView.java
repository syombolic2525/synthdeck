/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import java.util.Arrays;

public class SpectrumView extends PlaybackAnalysisView {
    static final int ROWS = 72;
    // Two spare rows beyond ROWS: one live incoming row above head, one exiting row below bottom
    // so neither draw bounds nor GPU bilinear filtering ever wraps back onto head.
    static final int RING_ROWS = ROWS + 2;
    // 16 texels per frequency band keeps horizontal band edges razor-sharp (< 1 screen px)
    // while allowing hardware bilinear filtering to smooth vertical 120 Hz sub-pixel scrolling.
    static final int BAND_TEXELS = 16;
    static final int ROWS_PER_SECOND = 25;
    // Fallback coast cap when driven directly without AudioClockSmoother (e.g. unit/instrumentation tests).
    private static final double MAX_PHASE_ERROR = 2.5;
    private static final int MAX_BACKFILL_ROWS = 3;
    private static final int[] HZ = {60, 250, 1000, 4000, 12000};
    private static final String[] LABEL = {"60", "250", "1k", "4k", "12k"};
    private static final String[] DB_LABELS = {"0", "-24", "-48", "-72"};
    // Crisp noise-gated spectrogram shaping balanced for quiet notes without hazy floor
    private static final float WF_GATE_DB = -66f;
    private static final float WF_CEIL_DB = -12f;
    private static final double WF_KNEE_C2 = 0.015;
    private static final double WF_KNEE_NORM = 1.0 + WF_KNEE_C2;
    private static final double WF_GAMMA = 0.62;

    private final StereoSpectrum fft = new StereoSpectrum();
    private final float[] levels = new float[StereoSpectrum.BANDS];
    private final float[] peaks = new float[StereoSpectrum.BANDS];
    private final float[] wfLevel = new float[StereoSpectrum.BANDS];
    private final float[] currentDb = new float[StereoSpectrum.BANDS];
    private Bitmap history;

    private Bitmap ensureHistoryBitmap() {
        if (history == null || history.isRecycled()) {
            history = Bitmap.createBitmap(
                StereoSpectrum.BANDS * BAND_TEXELS, RING_ROWS * 2, Bitmap.Config.ARGB_8888);
            history.eraseColor(palette[0]);
        }
        return history;
    }

    @Override protected void onDetachedFromWindow() {
        cancelInspect(false);
        super.onDetachedFromWindow();
        if (history != null) {
            if (!history.isRecycled()) history.recycle();
            history = null;
        }
    }
    private final Paint historyPaint = new Paint();
    private final int[] row = new int[StereoSpectrum.BANDS];
    private final int[] liveRow = new int[StereoSpectrum.BANDS];
    private final int[] expandedRow = new int[StereoSpectrum.BANDS * BAND_TEXELS];
    private final float[] priorLeft = new float[AudioTap.FFT_SIZE], priorRight = new float[AudioTap.FFT_SIZE];
    private final float[] decimLeft = new float[StereoSpectrum.LOW_SAMPLES], decimRight = new float[StereoSpectrum.LOW_SAMPLES];
    private long lastLowUpdateFrame = Long.MIN_VALUE;
    private final int[] palette = new int[256];
    private final Rect src = new Rect();
    private final RectF dest = new RectF();
    private final String heading;
    private final TextPaint titlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private int cachedTitleMaxW = -1;
    private String cachedHeading;
    private int head;
    private long historyTick = -1;
    private double audioRow, displayRow;
    private long lastDisplayMs;
    private String activeScheme;
    private String panel="both";
    private final Paint bars=new Paint(Paint.ANTI_ALIAS_FLAG);
    private float lastTop=-1,lastBottom=-1;
    private static final long INSPECT_HOLD_MS = 140L;
    private float inspectX = Float.NaN;
    private float inspectLeft = 0f, inspectRight = 0f;
    private final float touchSlop;
    private boolean inspectPending = false;
    private float inspectDownX = Float.NaN, inspectDownY = Float.NaN;
    private final Runnable showInspectRunnable = () -> {
        if (!inspectPending || Float.isNaN(inspectDownX) || inspectRight <= inspectLeft) return;
        inspectPending = false;
        inspectX = Math.max(inspectLeft, Math.min(inspectRight, inspectDownX));
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
        invalidate();
    };
    private static final String[] NOTE_NAMES = {"C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"};

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if(focused) readPanel();
    }
    public void reloadStyle() {
        readPanel();
    }
    private void readPanel() {
        panel=com.xperia64.timidityae.util.SettingsStorage.prefs(getContext()).getString("studioFftPanel","both");
        applyPaletteIfNeeded();
        invalidate();
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private void cancelInspect(boolean redraw) {
        removeCallbacks(showInspectRunnable);
        inspectPending = false;
        inspectDownX = Float.NaN;
        inspectDownY = Float.NaN;
        if (!Float.isNaN(inspectX)) {
            inspectX = Float.NaN;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            if (redraw) invalidate();
        }
    }

    @Override
    public boolean onTouchEvent(android.view.MotionEvent event) {
        if (event == null) return super.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN:
                cancelInspect(!Float.isNaN(inspectX));
                if (event.getPointerCount() == 1 && inspectRight > inspectLeft) {
                    float ex = event.getX();
                    if (ex >= inspectLeft && ex <= inspectRight) {
                        inspectPending = true;
                        inspectDownX = ex;
                        inspectDownY = event.getY();
                        postDelayed(showInspectRunnable, INSPECT_HOLD_MS);
                        return true;
                    }
                }
                return super.onTouchEvent(event);
            case android.view.MotionEvent.ACTION_MOVE:
                if (event.getPointerCount() != 1) {
                    cancelInspect(true);
                    return super.onTouchEvent(event);
                }
                if (inspectPending) {
                    float dx = Math.abs(event.getX() - inspectDownX);
                    float dy = Math.abs(event.getY() - inspectDownY);
                    if (dx > touchSlop || dy > touchSlop) {
                        cancelInspect(false);
                        return super.onTouchEvent(event);
                    }
                    return true;
                }
                if (!Float.isNaN(inspectX) && inspectRight > inspectLeft) {
                    inspectX = Math.max(inspectLeft, Math.min(inspectRight, event.getX()));
                    invalidate();
                    return true;
                }
                return super.onTouchEvent(event);
            case android.view.MotionEvent.ACTION_UP: {
                boolean wasInspecting = !Float.isNaN(inspectX);
                cancelInspect(true);
                if (wasInspecting) {
                    performClick();
                }
                return super.onTouchEvent(event);
            }
            case android.view.MotionEvent.ACTION_CANCEL:
                cancelInspect(true);
                return super.onTouchEvent(event);
            default:
                return super.onTouchEvent(event);
        }
    }

    private static String freqToNote(double hz) {
        if (hz < 20.0 || hz > 20000.0) return "";
        int midi = (int) Math.round(69.0 + 12.0 * Math.log(hz / 440.0) / Math.log(2.0));
        if (midi < 0 || midi > 127) return "";
        return NOTE_NAMES[midi % 12] + ((midi / 12) - 1);
    }

    public SpectrumView(Context c, AttributeSet attrs) {
        super(c, attrs);
        touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
        // Hardware bilinear filtering smooths vertical sub-pixel motion while BAND_TEXELS preserves sharp band columns.
        historyPaint.setFilterBitmap(true);
        heading = c.getString(R.string.analyzer_fft);
        titlePaint.setColor(0xffe5eff5);
        titlePaint.setTextSize(12 * dp);
        titlePaint.setTextAlign(Paint.Align.LEFT);
        readPanel();
        applyPaletteIfNeeded();
        clearAnalysis();
    }

    private static int[] stopsForScheme(String scheme) {
        if ("fire".equals(scheme)) {
            return new int[]{0xff120c1c, 0xff5a1846, 0xffc72c41, 0xfff77f00, 0xfffff3b0};
        } else if ("neon".equals(scheme)) {
            return new int[]{0xff0d0b1e, 0xff26206b, 0xff00b4d8, 0xffd946ef, 0xffffc8fb};
        } else if ("emerald".equals(scheme)) {
            return new int[]{0xff091410, 0xff11382a, 0xff1a7a52, 0xff4ade80, 0xffdcfce7};
        } else if ("amber".equals(scheme)) {
            return new int[]{0xff181008, 0xff4a2511, 0xffb45309, 0xfff59e0b, 0xfffef3c7};
        } else if ("mono".equals(scheme)) {
            return new int[]{0xff0f141c, 0xff2b3a4a, 0xff64748b, 0xffcbd5e1, 0xfff8fafc};
        }
        return new int[]{0xff080f1c, 0xff213362, 0xff167f9d, 0xff56e4ca, 0xffffe493};
    }

    private void applyPaletteIfNeeded() {
        String scheme = com.xperia64.timidityae.util.SettingsStorage.getFftColorScheme(getContext());
        if (scheme.equals(activeScheme)) return;
        activeScheme = scheme;
        lastTop=-1;
        int[] stops = stopsForScheme(scheme);
        for (int i = 0; i < 256; i++) {
            float k = i * (stops.length - 1) / 255f;
            int j = Math.min((int) k, stops.length - 2);
            float t = k - j;
            palette[i] = android.graphics.Color.rgb(blend(stops[j], stops[j + 1], 16, t),
                blend(stops[j], stops[j + 1], 8, t), blend(stops[j], stops[j + 1], 0, t));
        }
        if (history != null && !history.isRecycled()) history.eraseColor(palette[0]);
    }
    private static int blend(int a, int b, int shift, float t) {
        int x = (a >> shift) & 255;
        return Math.round(x + (((b >> shift) & 255) - x) * t);
    }
    private static float waterfallIntensity(float db) {
        if (db <= WF_GATE_DB) return 0f;
        float u = (db - WF_GATE_DB) / (WF_CEIL_DB - WF_GATE_DB);
        if (u <= 0f) return 0f;
        if (u >= 1f) return 1f;
        double u2 = (double) u * (double) u;
        double shaped = Math.pow(u, WF_GAMMA) * (u2 / (u2 + WF_KNEE_C2)) * WF_KNEE_NORM;
        return (float) Math.max(0.0, Math.min(1.0, shaped));
    }
    private int waterfallColor(float db) {
        float t = waterfallIntensity(db);
        if (t <= 0f) return palette[0];
        return palette[Math.min(255, Math.max(1, Math.round(t * 255f)))];
    }
    @Override
    protected String title() {
        return heading;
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
    protected boolean decayStep(float dt) {
        boolean any = false;
        float barDrop = dt * 55f;
        float peakDrop = dt * 24f;
        for (int b = 0; b < levels.length; b++) {
            levels[b] = Math.max(StereoSpectrum.FLOOR, levels[b] - barDrop);
            peaks[b] = Math.max(StereoSpectrum.FLOOR, peaks[b] - peakDrop);
            if (levels[b] > StereoSpectrum.FLOOR + 0.1f || peaks[b] > StereoSpectrum.FLOOR + 0.1f) {
                any = true;
            }
        }
        return any;
    }
    @Override
    protected void onRunningChanged(boolean active) {
        if (active) {
            readPanel();
            clearAnalysis();
            lastDisplayMs = 0L;
        } else {
            cancelInspect(true);
        }
    }
    @Override
    protected void clearAnalysis() {
        Arrays.fill(levels, StereoSpectrum.FLOOR);
        Arrays.fill(peaks, StereoSpectrum.FLOOR);
        Arrays.fill(wfLevel, StereoSpectrum.FLOOR);
        if (history != null && !history.isRecycled()) history.eraseColor(palette[0]);
        head = 0;
        historyTick = -1;
        audioRow = 0;
        displayRow = Double.NaN;
        fft.clearLowBand();
        lastLowUpdateFrame = Long.MIN_VALUE;
    }
    private static float nextWfLevel(float prev, float in) {
        if (in <= WF_GATE_DB) {
            float next = prev + (StereoSpectrum.FLOOR - prev) * 0.78f;
            return next <= WF_GATE_DB ? StereoSpectrum.FLOOR : next;
        } else if (in >= prev) {
            return in;
        } else {
            return prev + (in - prev) * 0.40f;
        }
    }

    private void writeRingRow(int slot, int[] colors) {
        int pos = 0;
        for (int b = 0; b < colors.length; b++) {
            int c = colors[b];
            for (int k = 0; k < BAND_TEXELS; k++) {
                expandedRow[pos++] = c;
            }
        }
        Bitmap bmp = ensureHistoryBitmap();
        int width = expandedRow.length;
        bmp.setPixels(expandedRow, 0, width, 0, slot, width, 1);
        // Mirror the ring so the whole moving history can be drawn in one strip across wrap.
        bmp.setPixels(expandedRow, 0, width, 0, slot + RING_ROWS, width, 1);
    }

    private void commitRow(float[] db) {
        for (int b = 0; b < wfLevel.length; b++) {
            wfLevel[b] = nextWfLevel(wfLevel[b], db[b]);
            row[b] = waterfallColor(wfLevel[b]);
        }
        head = (head + RING_ROWS - 1) % RING_ROWS;
        writeRingRow(head, row);
    }

    private void commitDecayRow() {
        for (int b = 0; b < wfLevel.length; b++) {
            wfLevel[b] = nextWfLevel(wfLevel[b], StereoSpectrum.FLOOR);
            row[b] = waterfallColor(wfLevel[b]);
        }
        head = (head + RING_ROWS - 1) % RING_ROWS;
        writeRingRow(head, row);
    }

    private void writeLiveRow(float[] db) {
        for (int b = 0; b < wfLevel.length; b++) {
            liveRow[b] = waterfallColor(nextWfLevel(wfLevel[b], db[b]));
        }
        int liveSlot = (head + RING_ROWS - 1) % RING_ROWS;
        writeRingRow(liveSlot, liveRow);
    }

    private boolean refreshLowBandAt(long targetFrame, boolean force) {
        if (rate <= 0) return false;
        fft.ensureRate(rate);
        long minStep = Math.max(1L, rate / 30L);
        if (!force && lastLowUpdateFrame != Long.MIN_VALUE
                && Math.abs(targetFrame - lastLowUpdateFrame) < minStep) {
            return fft.hasLowBand();
        }
        int valid = AudioTap.readDecimated(targetFrame, fft.decimation(), fft.fir(), decimLeft, decimRight);
        if (valid >= fft.decimation() * 16) {
            fft.updateLowBand(decimLeft, decimRight, rate);
            lastLowUpdateFrame = targetFrame;
            return true;
        }
        fft.clearLowBand();
        lastLowUpdateFrame = Long.MIN_VALUE;
        return false;
    }

    @Override
    protected void analyze() {
        boolean useLow = refreshLowBandAt(frame, false);
        fft.measure(left, right, rate, useLow);
        System.arraycopy(fft.db, 0, currentDb, 0, currentDb.length);
        float dt = Math.max(0.004f, Math.min(0.25f, elapsed));
        float attackAlpha = (float) -Math.expm1(-dt / 0.016);
        float releaseAlpha = (float) -Math.expm1(-dt / 0.110);
        float peakDrop = dt * 18f;
        for (int b = 0; b < levels.length; b++) {
            float in = currentDb[b];
            float alpha = in > levels[b] ? attackAlpha : releaseAlpha;
            levels[b] += (in - levels[b]) * alpha;
            if (levels[b] >= peaks[b]) {
                peaks[b] = levels[b];
            } else {
                peaks[b] = Math.max(levels[b], peaks[b] - peakDrop);
            }
        }
        if (rate <= 0 || "bars".equals(panel)) return;
        audioRow = Double.isFinite(smoothFrame)
            ? (smoothFrame * ROWS_PER_SECOND / rate)
            : (frame * (double) ROWS_PER_SECOND / rate);
        long tick = (long) Math.floor(audioRow);
        if (tick < historyTick) {
            historyTick = -1;
            displayRow = Double.NaN;
        }
        if (historyTick < 0 || tick > historyTick) {
            int rows = (int) Math.min(ROWS, historyTick < 0 ? 1 : tick - historyTick);
            for (int i = 0; i < rows; i++) {
                if (i != rows - 1) {
                    long age = rows - 1L - i;
                    long sampleFrame = Math.round((tick - age) * (double) rate / ROWS_PER_SECOND);
                    if (age <= MAX_BACKFILL_ROWS && AudioTap.read(sampleFrame, priorLeft, priorRight)) {
                        fft.measure(priorLeft, priorRight, rate, fft.hasLowBand());
                        commitRow(fft.db);
                    } else {
                        commitDecayRow();
                    }
                } else {
                    commitRow(currentDb);
                }
            }
            historyTick = tick;
            // Keep the incoming live slot matched to head right at tick boundary so y=0 has no seam.
            writeRingRow((head + RING_ROWS - 1) % RING_ROWS, row);
        } else if (tick == historyTick) {
            // Between 25 Hz commits, update the incoming live row non-destructively at display refresh rate.
            writeLiveRow(currentDb);
        }
    }
    @Override
    protected void updatePresentation(int latencyMs) {
        if (Double.isFinite(smoothFrame) && rate > 0 && historyTick >= 0) {
            displayRow = smoothFrame * ROWS_PER_SECOND / rate;
        } else {
            advanceWaterfall(getDrawingTime(), JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING);
        }
    }

    void advanceWaterfall(long vsyncMs, boolean playing) {
        if (historyTick < 0) return;
        long deltaMs = lastDisplayMs > 0L ? Math.max(0L, vsyncMs - lastDisplayMs) : 0L;
        if (Double.isNaN(displayRow) || lastDisplayMs <= 0L || deltaMs > 500L) {
            displayRow = audioRow;
        } else if (playing) {
            double step = deltaMs * (ROWS_PER_SECOND / 1000.0);
            double next = Math.max(audioRow - MAX_PHASE_ERROR,
                Math.min(displayRow + step, audioRow + MAX_PHASE_ERROR));
            displayRow = Math.max(displayRow, next);
        } else {
            displayRow = Math.max(displayRow, audioRow);
        }
        lastDisplayMs = vsyncMs;
    }
    @Override
    protected void plot(Canvas c, float w, float top, float bottom) {
        float titleLeft = 10 * dp;
        float titleRight = w - 6 * dp;
        float headerBottom = top + 27 * dp;
        View chipBar = getParent() instanceof ViewGroup
                ? ((ViewGroup) getParent()).findViewById(R.id.fftChipBar)
                : null;
        if (chipBar != null && chipBar.getVisibility() == VISIBLE && chipBar.getWidth() > 0) {
            titleRight = Math.min(titleRight, chipBar.getLeft() - 8 * dp);
            float chipBottom = chipBar.getBottom() - getTop() + 2 * dp;
            if (chipBottom > headerBottom && chipBottom <= bottom - 40 * dp) {
                headerBottom = chipBottom;
            }
        } else {
            titleRight = Math.min(titleRight, w - 140 * dp);
        }
        float maxTitleW = titleRight - titleLeft;
        if (maxTitleW >= 18 * dp) {
            int maxTitlePx = Math.round(maxTitleW);
            if (maxTitlePx != cachedTitleMaxW) {
                cachedTitleMaxW = maxTitlePx;
                cachedHeading = TextUtils.ellipsize(heading, titlePaint, maxTitleW, TextUtils.TruncateAt.END).toString();
            }
            if (cachedHeading != null && !cachedHeading.isEmpty()) {
                c.drawText(cachedHeading, titleLeft, top + 17 * dp, titlePaint);
            }
        }
        top = headerBottom;
        float x = 32 * dp, right = w - 6 * dp, axis = 16 * dp;
        inspectLeft = x;
        inspectRight = right;
        if (right <= x || bottom - top < axis + 4 * dp)
            return;
        boolean historyOnly="water".equals(panel);
        float graphBottom = historyOnly ? top : !"bars".equals(panel) && bottom - top > 140 * dp ? top + (bottom - top) * .60f : bottom - axis;
        if (!historyOnly) {
        if(lastTop!=top || lastBottom!=graphBottom) {
            bars.setShader(new android.graphics.LinearGradient(0,graphBottom,0,top,
                    new int[]{palette[75],palette[142],palette[205],palette[255]},null,android.graphics.Shader.TileMode.CLAMP));
            lastTop=top;
            lastBottom=graphBottom;
        }
        float h = graphBottom - top;
        for (int idx = 0, db = 0; db >= -72; db -= 24, idx++) {
            float y = top + h * db / StereoSpectrum.FLOOR;
            box(c, x, y, right, y + dp, 0xff2c3a48);
            text(c, DB_LABELS[idx], x - 4 * dp, Math.min(graphBottom, y + 7 * dp), 9, 0xffb1bec8,
                Paint.Align.RIGHT);
        }
        float step = (right - x) / levels.length;
        float barGap = Math.max(0.75f * dp, Math.min(dp, step * 0.22f));
        float capH = Math.max(1.5f * dp, 1.8f * dp);
        for (int b = 0; b < levels.length; b++) {
            float bx0 = x + b * step;
            float bx1 = Math.max(bx0 + 1f, x + (b + 1) * step - barGap);
            float v =
                Math.max(0, Math.min(1, (levels[b] - StereoSpectrum.FLOOR) / -StereoSpectrum.FLOOR));
            if (v > 0.005f) {
                c.drawRect(bx0, graphBottom - v * h, bx1, graphBottom,bars);
            }
            float pv =
                Math.max(0, Math.min(1, (peaks[b] - StereoSpectrum.FLOOR) / -StereoSpectrum.FLOOR));
            if (pv > 0.02f) {
                float py = Math.max(top, graphBottom - pv * h);
                box(c, bx0, py - capH, bx1, py, palette[255]);
            }
        }
        }
        double maxHz = rate > 0 ? fft.maxHz() : 18000.0;
        for (int i = 0; i < HZ.length; i++) {
            float f = rate > 0 ? fft.position(HZ[i])
                               : (float) (Math.log(HZ[i] / 32.0) / Math.log(maxHz / 32.0));
            if (f >= 0 && f <= 1 && Float.isFinite(f))
                text(c, LABEL[i], x + (right - x) * f, graphBottom + 11 * dp, 9, 0xffb1bec8,
                    Paint.Align.CENTER);
        }
        float y = graphBottom + axis;
        if (bottom - y > 12 * dp) {
            float wfH = bottom - y;
            float rowH = wfH / ROWS;
            double rawFrac = historyTick < 0 ? 0.0
                : ((Double.isNaN(displayRow) ? audioRow : displayRow) - historyTick);
            float shift = (float) Math.max(0.0, Math.min(1.0, rawFrac)) * rowH;
            int liveSlot = (head + RING_ROWS - 1) % RING_ROWS;
            c.save();
            c.clipRect(x, y, right, bottom);
            box(c, x, y, right, bottom, palette[0]);
            // liveSlot slides in at true 1x row height above head; head..head+ROWS-1 glide down
            // and exit cleanly off bottom without ever wrapping onto head.
            float topY = y + shift - rowH;
            stripe(c, liveSlot, liveSlot + ROWS + 1, x, right, topY, topY + wfH + rowH);
            c.restore();
            text(c, "0s", x - 3 * dp, y + 9 * dp, 9, 0xffa3b5c2, Paint.Align.RIGHT);
            text(c, "−3s", x - 3 * dp, bottom, 9, 0xffa3b5c2, Paint.Align.RIGHT);
        }
        if (!Float.isNaN(inspectX) && inspectX >= x && inspectX <= right) {
            float frac = Math.max(0f, Math.min(1f, (inspectX - x) / (right - x)));
            int band = Math.max(0, Math.min(levels.length - 1, (int) (frac * levels.length)));
            double hz = 32.0 * Math.pow(maxHz / 32.0, frac);
            String hzStr = hz >= 1000.0
                    ? String.format(java.util.Locale.US, "%.2fkHz", hz / 1000.0)
                    : String.format(java.util.Locale.US, "%.0fHz", hz);
            String note = freqToNote(hz);
            String dbStr = String.format(java.util.Locale.US, "%.0fdB", levels[band]);
            String badge = note.isEmpty() ? (hzStr + " · " + dbStr) : (hzStr + " (" + note + ") · " + dbStr);
            box(c, inspectX - 0.75f * dp, top, inspectX + 0.75f * dp, bottom, 0xCCFFFFFF);
            float padX = 6 * dp;
            float pillW = Math.min(right - x, Math.max(76 * dp, badge.length() * 6.2f * dp + padX * 2));
            float pillLeft = Math.max(x + 2 * dp, Math.min(right - pillW - 2 * dp, inspectX - pillW * 0.5f));
            float pillTop = top + 3 * dp;
            float pillBot = pillTop + 18 * dp;
            box(c, pillLeft, pillTop, pillLeft + pillW, pillBot, 0xE6101824);
            text(c, badge, pillLeft + pillW * 0.5f, pillTop + 12.5f * dp, 9.5f, 0xFFF2F8FC, Paint.Align.CENTER);
        }
    }
    private void stripe(Canvas c, int a, int b, float x, float right, float y, float bottom) {
        if (a >= b)
            return;
        if (history == null || history.isRecycled()) return;
        src.set(0, a, expandedRow.length, b);
        dest.set(x, y, right, bottom);
        c.drawBitmap(history, src, dest, historyPaint);
    }
}
