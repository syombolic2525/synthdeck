package com.xperia64.timidityae.gui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.content.res.Configuration;
import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.synth.MidiNoteTimeline;
import com.xperia64.timidityae.synth.MidiPartScore;
import com.xperia64.timidityae.util.DocStage;
import com.xperia64.timidityae.util.SettingsStorage;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Interactive unified channel meters + per-channel mixer strip.
 *
 * <p>Each card displays the live velocity/activity meter, 1.5 s velocity trail,
 * current instrument or drum kit name, and one-tap M (Mute) and S (Multi-Solo)
 * pills. Tapping the card body opens the live instrument swap &amp; volume sheet.</p>
 */
final class MidiPartLanes {
    static final int HIT_NONE = 0;
    static final int HIT_CARD = 1;
    static final int HIT_MUTE = 2;
    static final int HIT_SOLO = 3;
    private static final int DEFAULT_LOW = 36, DEFAULT_HIGH = 96; // C2 to C7
    private int firstKey = DEFAULT_LOW, lastKey = DEFAULT_HIGH;
    private int liveLow = DEFAULT_LOW, liveHigh = DEFAULT_HIGH;

    private static final int TRAIL_MS = 1500;
    private static final float MIN_ROW_DP = 46f;
    private static final float MAX_ROW_DP = 58f;
    private static final float COMPACT_MIN_ROW_DP = 42f;
    private static final float COMPACT_MAX_ROW_DP = 48f;
    static final float CARD_GAP_DP = 3f;
    private static final float CHANNEL_MASTER_CHROME_DP =
            MasterStereoMeter.CARD_HEIGHT_DP + MasterStereoMeter.CARD_GAP_DP + 4f;
    private static final float KEYBOARD_LEFT_DP = 5f;
    private static final float KEYBOARD_RIGHT_DP = 3f;
    private static final float BTN_W_DP = 21f;
    private static final float BTN_H_DP = 17f;
    private static final float BTN_GAP_DP = 3f;
    private static final float BTN_RIGHT_PAD_DP = 4f;
    private static final float BTN_TOP_PAD_DP = 3.5f;
    private static final float COMPACT_BTN_W_DP = 19f;
    private static final float COMPACT_BTN_H_DP = 12f;
    private static final float COMPACT_BTN_GAP_DP = 2.5f;
    private static final float COMPACT_BTN_RIGHT_PAD_DP = 4f;
    private static final float COMPACT_BTN_TOP_PAD_DP = 2.4f;

    private static final boolean[] KEYBOARD_BLACK = new boolean[128];
    private static final int[] KEYBOARD_WHITE_BEFORE = new int[129];

    static {
        int whites = 0;
        for (int n = 0; n < 128; n++) {
            int pc = n % 12;
            boolean black = pc == 1 || pc == 3 || pc == 6 || pc == 8 || pc == 10;
            KEYBOARD_BLACK[n] = black;
            KEYBOARD_WHITE_BEFORE[n] = whites;
            if (!black) whites++;
        }
        KEYBOARD_WHITE_BEFORE[128] = whites;
    }

    private static final ExecutorService reader = Executors.newSingleThreadExecutor();

    private final Handler main = new Handler(Looper.getMainLooper());
    private final PlaybackAnalysisView view;
    private final PianoRollClockSmoother clock = new PianoRollClockSmoother();
    private final String[] gm, kits, drums, keys = new String[128], velocities = new String[128],
                                      channels = new String[32];
    private final String[] counts = new String[129];
    private final String[] volLabels = new String[128];
    private final String[] programLabels, kitLabels, drumLabels;
    private final String[] cachedSwapRaw = new String[32];
    private final String[] cachedSwapFitted = new String[32];
    private float cachedSwapWidth = -1f;
    private float labelWidth = -1;
    private boolean labelCompact;
    private final String scoreTitle, liveTitle, muteLetter, soloLetter;
    private static final int[] PALETTE_STUDIO = {
            0xff68e5d2, 0xff91adff, 0xffffbd74, 0xffe9a0ff,
            0xff71cfff, 0xffff8995, 0xffa3eb95, 0xfff7df80,
            0xffb49aff, 0xffff9772, 0xff61dba3, 0xffe582c3,
            0xff83a1ed, 0xfff2c692, 0xffb5dc78, 0xff83efff
    };
    private static final int[] PALETTE_OCEAN = {
            0xff68e5d2, 0xff65c9ff, 0xff86b2ff, 0xff7be9d7,
            0xff8fd8ff, 0xff74e2a8, 0xff9fb9ff, 0xff5fd7ef,
            0xffa5d6ff, 0xff70d1c0, 0xff8bc4ff, 0xff91f0d8,
            0xff6cb8eb, 0xff89e4b4, 0xffb0cbff, 0xff65e6eb
    };
    private static final int[] PALETTE_SUNSET = {
            0xffff9e78, 0xffffc26e, 0xffff849e, 0xffe896d6,
            0xffffaf68, 0xfff58478, 0xffffd278, 0xffd796f2,
            0xffff928a, 0xfff2ba72, 0xffff7da9, 0xffe59ec7,
            0xffffb480, 0xfff79282, 0xffebd67a, 0xffffa6bc
    };
    private static final int[] PALETTE_CLASSIC = {
            0xffef6c70, 0xff5abce8, 0xfff2ae55, 0xff66d9a3,
            0xffc28fd9, 0xffead96a, 0xff52c7d6, 0xfff08b67,
            0xff8393dc, 0xff9ccb74, 0xffe56e9a, 0xff6baeeb,
            0xffa988f2, 0xff3cb8a8, 0xfff0c65b, 0xff7adee8
    };
    private int[] colors = PALETTE_STUDIO;
    private String lastPaletteName = "studio";

    private void syncPalette() {
        android.content.Context ctx = view.getContext();
        if (ctx == null) return;
        String name = SettingsStorage.prefs(ctx).getString("studioPianoPalette", "studio");
        if (name.equals(lastPaletteName)) return;
        lastPaletteName = name;
        colors = "classic".equals(name) ? PALETTE_CLASSIC
                : "sunset".equals(name) ? PALETTE_SUNSET
                : "ocean".equals(name) ? PALETTE_OCEAN
                : PALETTE_STUDIO;
    }
    private final float d;
    private String path;
    private boolean trim;
    private Future<?> pending;
    private MidiPartScore score;
    private int version, seen, ms;
    private long lastUptime;
    private final byte[] voices = new byte[32];
    private final float[] meterLevel = new float[32];
    private final float[] peakHold = new float[32];
    private final long[] peakHoldUntil = new long[32];
    private static final long PEAK_HOLD_MS = 850L;
    private long lastDrawUptime;
    private boolean layoutPending;
    private final Runnable requestLayoutRunnable;
    private int viewportHeightPx;

    // Geometry cached from the last draw() pass for exact touch hit-testing
    private final int[] drawnChannels = new int[32];
    private int drawnCount;
    private float lastTop, lastCellW, lastGap, lastRowStep, lastCardH;
    private int lastCols = 2;
    private boolean lastCompact;
    private int gridColumns;
    private static final int HISTORY_SAMPLES = 72;
    private static final float ATTACK_DECAY_21 = (float) Math.exp(-21.0 / 18.0);
    private static final float ATTACK_DECAY_22 = (float) Math.exp(-22.0 / 18.0);
    private static final float RELEASE_DECAY_21 = (float) Math.exp(-21.0 / 145.0);
    private static final float RELEASE_DECAY_22 = (float) Math.exp(-22.0 / 145.0);
    private final int[] dynChangeTimes = new int[64];
    private final android.graphics.Path historyFill = new android.graphics.Path();
    private final android.graphics.Path historyLine = new android.graphics.Path();
    private final Paint historyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Bitmap keyboardBaseBitmap;
    private int keyboardBaseWidth = -1;
    private int keyboardBaseHeight = -1;
    private final Paint keyboardBasePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint keyboardBitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF keyboardBitmapDst = new RectF();

    MidiPartLanes(PlaybackAnalysisView v) {
        view = v;
        requestLayoutRunnable = () -> {
            layoutPending = false;
            view.requestLayout();
        };
        d = v.dp;
        gm = labels(R.array.midi_instruments);
        kits = labels(R.array.midi_drum_kits);
        drums = labels(R.array.midi_drums);
        programLabels = new String[gm.length];
        kitLabels = new String[kits.length];
        drumLabels = new String[drums.length];
        scoreTitle = v.getResources().getString(R.string.meter_score_parts);
        liveTitle = v.getResources().getString(R.string.meter_live_parts);
        muteLetter = v.getResources().getString(R.string.trk_mute_letter);
        soloLetter = v.getResources().getString(R.string.trk_solo_letter);
        String[] names = {"C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B"};
        for (int i = 0; i < 128; i++) {
            keys[i] = names[i % 12] + (i / 12 - 1);
            velocities[i] = "v" + i;
        }
        for (int i = 0; i < 32; i++) channels[i] = i < 9 ? "0" + (i + 1) : Integer.toString(i + 1);
        for (int i = 0; i < counts.length; i++) counts[i] = "×" + i;
        for (int i = 0; i < volLabels.length; i++) volLabels[i] = "V" + i;
    }

    private String[] labels(int resource) {
        String[] s = view.getResources().getStringArray(resource);
        for (int i = 0; i < s.length; i++) s[i] = s[i].replaceFirst("^\\d+\\.\\s*", "");
        return s;
    }

    void clearScore() {
        version++;
        if (pending != null) pending.cancel(false);
        path = null;
        score = null;
    }

    private void postRequestLayout() {
        if (!layoutPending) {
            layoutPending = true;
            view.post(requestLayoutRunnable);
        }
    }

    void reset() {
        clock.reset();
        ms = -1;
        lastUptime = 0;
        java.util.Arrays.fill(voices, (byte) 0);
        java.util.Arrays.fill(meterLevel, 0);
        java.util.Arrays.fill(peakHold, 0);
        java.util.Arrays.fill(peakHoldUntil, 0);
        lastDrawUptime = 0;
        if (seen != 0) {
            seen = 0;
            postRequestLayout();
        }
    }

    boolean decayStep(float dt) {
        return decayChannelArrays(meterLevel, peakHold, peakHoldUntil, dt);
    }

    static boolean decayChannelArrays(float[] level, float[] peak, long[] holdUntil, float dt) {
        boolean any = false;
        float safeDt = Math.max(0f, dt);
        float decay = (float) Math.exp(-safeDt / 0.23f);
        float peakDrop = safeDt * 0.85f;
        for (int i = 0; i < level.length; i++) {
            holdUntil[i] = 0L;
            if (level[i] > 0f) {
                level[i] *= decay;
                if (level[i] < 0.001f) level[i] = 0f;
                else any = true;
            }
            if (peak[i] > 0f) {
                peak[i] = Math.max(level[i], Math.max(0f, peak[i] - peakDrop));
                if (peak[i] > 0.001f) any = true;
                else peak[i] = 0f;
            }
        }
        return any;
    }

    void detach() { view.removeCallbacks(requestLayoutRunnable); layoutPending = false; main.removeCallbacksAndMessages(null);
        version++;
        if (pending != null)
            pending.cancel(false);
        if (keyboardBaseBitmap != null) {
            if (!keyboardBaseBitmap.isRecycled()) keyboardBaseBitmap.recycle();
            keyboardBaseBitmap = null;
        }
        keyboardBaseWidth = -1;
        keyboardBaseHeight = -1;
        path = null;
        score = null;
    }

    private void load(String file, boolean cut) {
        if (java.util.Objects.equals(file, path) && trim == cut)
            return;
        path = file;
        liveLow = DEFAULT_LOW;
        liveHigh = DEFAULT_HIGH;
        trim = cut;
        score = null;
        reset();
        postRequestLayout();
        if (pending != null)
            pending.cancel(false);
        int token = ++version;
        if (file == null || file.isEmpty())
            return;
        Context app = view.getContext().getApplicationContext();
        final int trimKey = cut ? 1 : 0;
        pending = reader.submit(() -> {
            MidiPartScore result = MidiScoreCache.getCachedPartScore(file, trimKey);
            if (result == null) {
                int cacheGen = MidiScoreCache.generation();
                Uri uri =
                    file.startsWith("content://") ? Uri.parse(file) : DocStage.documentForPath(file);
                try {
                    if (uri == null)
                        result = MidiNoteTimeline.readParts(file, cut);
                    else
                        try (InputStream in = app.getContentResolver().openInputStream(uri)) {
                            if (in != null)
                                result = MidiNoteTimeline.readParts(in, cut);
                        }
                } catch (java.io.IOException | RuntimeException e) {
                    android.util.Log.w("MidiMeter", "Score unavailable", e);
                }
                if (result != null) {
                    MidiScoreCache.putPartScoreIfCurrent(cacheGen, file, trimKey, result);
                }
            }
            final MidiPartScore finalResult = result;
            main.post(() -> {
                if (token == version) {
                    score = finalResult;
                    view.requestLayout();
                    view.invalidate();
                }
            });
        });
    }

    void update(int latency, long frame) {
        load(JNIHandler.currentSongPath,
            !JNIHandler.isUsingFluidSynth() && !SettingsStorage.preserveSilence);
        long now = SystemClock.uptimeMillis();
        long deltaMs = lastUptime == 0 ? 16L : Math.max(1L, Math.min(50L, now - lastUptime));
        lastUptime = now;
        boolean playing = JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING;
        if (frame <= 0) {
            clock.reset();
            ms = -1;
        } else if (score != null) {
            double speed = JNIHandler.playbackPercentage > 0 ? JNIHandler.playbackPercentage / 100.0 : 1;
            ms = (int) clock.update(JNIHandler.getPlaybackTimeMs(), JNIHandler.getPlaybackClockEpoch(),
                playing, speed, deltaMs, latency);
        }
        AudioTap.voicesAt(frame, voices);
        int before = mask();
        for (int ch = 0; ch < voices.length; ch++) {
            int voiceCount = voices[ch] & 0xFF;
            if (voiceCount > 0)
                seen |= 1 << ch;
            // Pause decay runs through decayStep() so the displayed meter does not decay twice.
            if (!playing && JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED)
                continue;
            float target = 0f;
            MidiPartScore.Part part = score != null && ch < score.parts.length ? score.parts[ch] : null;
            if (playing) {
                if (part != null && ms >= 0) {
                    target = part.meterTarget(ms);
                } else if (voiceCount > 0) {
                    target = (float) Math.min(1.0, Math.log1p(voiceCount) / Math.log(12.0));
                }
                if (target > 0f && JNIHandler.isChannelVolOverridden(ch)) {
                    target *= Math.max(0f, Math.min(1f, JNIHandler.getChannelVolume(ch) / 127f));
                }
            }
            float tau = target > meterLevel[ch] ? 18f : 230f;
            meterLevel[ch] += (target - meterLevel[ch])
                    * (1f - (float) Math.exp(-deltaMs / tau));
            if (target <= 0f && meterLevel[ch] < 0.001f) meterLevel[ch] = 0f;
        }
        if (before != mask())
            postRequestLayout();
    }

    int scoreProgramForChannel(int ch) {
        if (score != null && ch >= 0 && ch < score.parts.length && score.parts[ch] != null && ms >= 0) {
            return score.parts[ch].program(ms);
        }
        return JNIHandler.getChannelProgram(ch);
    }

    boolean hasScore() {
        return score != null;
    }

    int synchronizedPlaybackMs() {
        return ms;
    }

    void fillActiveNoteMasks(int playbackMs, int[] outMasks) {
        if (score != null) score.fillActiveNoteMasks(playbackMs, outMasks);
        else if (outMasks != null) java.util.Arrays.fill(outMasks, 0);
    }

    void observeLiveKeys(int[] masks) {
        int before = seen;
        for (int i = 0; i < Math.min(masks.length, 32 * 4); i++) {
            if (masks[i] != 0) seen |= 1 << (i / 4);
        }
        if (before != seen) postRequestLayout();
    }

    private int mask() {
        int active = seen | (score == null ? 0 : score.usedMask);
        // Also keep any channel that the user muted, soloed, or swapped visible so they never lose track of it.
        int userTouched = 0;
        for (int ch = 0; ch < 32; ch++) {
            if (JNIHandler.isChannelUserMuted(ch)
                    || JNIHandler.isChannelSoloed(ch)
                    || JNIHandler.isChannelInstOverridden(ch)
                    || JNIHandler.isChannelVolOverridden(ch)) {
                userTouched |= (1 << ch);
            }
        }
        int combined = active | userTouched;
        // Keyboard keeps only channels actually used or touched, without the idle 16-card fallback.
        if (view instanceof MidiKeyboardView) return combined;
        // If no song is playing yet or score hasn't arrived, show channels 1..16 cleanly.
        return combined != 0 ? combined : 0xFFFF;
    }

    private boolean isPortraitKeyboard() {
        return view instanceof MidiKeyboardView
                && view.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
    }

    void setGridColumns(int columns) {
        if (columns != 1 && columns != 2) return;
        if (gridColumns == columns) return;
        gridColumns = columns;
        labelWidth = -1;
        cachedSwapWidth = -1;
        view.requestLayout();
        view.invalidate();
    }

    int getGridColumns() {
        return gridColumns;
    }

    int columns(int width) {
        if (view instanceof LevelMeterView) return 2;
        if (gridColumns == 1 || gridColumns == 2) return gridColumns;
        if (isPortraitKeyboard()) return 1;
        return width >= 300 * d ? 2 : 1;
    }

    private int rowCount(int width) {
        int cols = columns(width);
        return Math.max(1, (Integer.bitCount(mask()) + cols - 1) / cols);
    }

    void setViewportHeight(int heightPx) {
        if (heightPx <= 0 || viewportHeightPx == heightPx) return;
        viewportHeightPx = heightPx;
        postRequestLayout();
        view.invalidate();
    }

    private int rowsPerScreen(int cols) {
        return Math.max(1, (16 + cols - 1) / cols);
    }

    float rowStepForGrid(int cols, int rows, float gridHeightPx) {
        int maxVisibleRows = rowsPerScreen(cols);
        boolean compact = cols == 1;
        float minRow = (compact ? COMPACT_MIN_ROW_DP : MIN_ROW_DP) * d;
        float maxRow = (compact ? COMPACT_MAX_ROW_DP : MAX_ROW_DP) * d;
        if (rows > maxVisibleRows && viewportHeightPx > 0) {
            float viewportGrid = Math.max(minRow, viewportHeightPx - CHANNEL_MASTER_CHROME_DP * d);
            return Math.min(maxRow, Math.max(minRow, viewportGrid / maxVisibleRows));
        }
        return Math.min(maxRow, Math.max(minRow, gridHeightPx / Math.max(1, rows)));
    }

    String title() {
        return score != null ? scoreTitle : liveTitle;
    }

    /** Minimum height required so cards are never clipped on short viewports (ScrollView expands via fillViewport). */
    int minHeight(int width) {
        int cols = columns(width);
        int rows = rowCount(width);
        boolean compact = cols == 1;
        float minRow = (compact ? COMPACT_MIN_ROW_DP : MIN_ROW_DP) * d;
        float maxRow = (compact ? COMPACT_MAX_ROW_DP : MAX_ROW_DP) * d;
        float rowPx = minRow;
        int maxVisibleRows = rowsPerScreen(cols);
        if (rows > maxVisibleRows && viewportHeightPx > 0) {
            float viewportGrid = Math.max(minRow, viewportHeightPx - CHANNEL_MASTER_CHROME_DP * d);
            rowPx = Math.min(maxRow, Math.max(minRow, viewportGrid / maxVisibleRows));
        }
        return Math.round(CHANNEL_MASTER_CHROME_DP * d + rows * rowPx);
    }

    /** Hit-tests (x, y) against the last drawn cards. Returns (ch << 2) | HIT_* or 0. */
    int hitTest(float px, float py) {
        if (drawnCount <= 0 || lastCellW <= 0 || lastRowStep <= 0) return HIT_NONE;
        if (py < lastTop) return HIT_NONE;
        int row = (int) ((py - lastTop) / lastRowStep);
        if (row < 0) return HIT_NONE;
        float localY = (py - lastTop) - row * lastRowStep;
        if (localY < 0 || localY > lastCardH) return HIT_NONE;
        int col = -1;
        float cardX = 0f;
        for (int c = 0; c < lastCols; c++) {
            float x = lastGap + c * (lastCellW + lastGap);
            if (px >= x && px <= x + lastCellW) {
                col = c;
                cardX = x;
                break;
            }
        }
        if (col < 0) return HIT_NONE;
        int idx = row * lastCols + col;
        if (idx < 0 || idx >= drawnCount) return HIT_NONE;
        int ch = drawnChannels[idx];

        float btnW = (lastCompact ? COMPACT_BTN_W_DP : BTN_W_DP) * d;
        float btnH = (lastCompact ? COMPACT_BTN_H_DP : BTN_H_DP) * d;
        float btnGap = (lastCompact ? COMPACT_BTN_GAP_DP : BTN_GAP_DP) * d;
        float padR = (lastCompact ? COMPACT_BTN_RIGHT_PAD_DP : BTN_RIGHT_PAD_DP) * d;
        float padT = (lastCompact ? COMPACT_BTN_TOP_PAD_DP : BTN_TOP_PAD_DP) * d;
        float sRight = cardX + lastCellW - padR;
        float sLeft = sRight - btnW;
        float mRight = sLeft - btnGap;
        float mLeft = mRight - btnW;
        float slop = (lastCompact ? 4.5f : 5.5f) * d;

        if (localY <= padT + btnH + slop) {
            if (px >= sLeft - btnGap * 0.5f && px <= sRight + slop) {
                return (ch << 2) | HIT_SOLO;
            }
            if (px >= mLeft - slop && px <= mRight + btnGap * 0.5f) {
                return (ch << 2) | HIT_MUTE;
            }
        }
        return (ch << 2) | HIT_CARD;
    }

    private String note(int key, boolean drum) {
        if (key < 0)
            return "—";
        if (drum && key >= 35 && key < 35 + drums.length)
            return drumLabels[key - 35];
        return keys[Math.max(0, Math.min(127, key + (drum ? 0 : JNIHandler.keyOffset)))];
    }

    private String fitLabel(String text, float width) {
        if (width <= 0) return "";
        if (view.ink.measureText(text) <= width)
            return text;
        float available = width - view.ink.measureText("…");
        if (available <= 0)
            return "";
        int end = view.ink.breakText(text, true, available, null);
        return text.substring(0, end).trim() + "…";
    }

    private void prepareLabels(float cellWidth, boolean compact) {
        if (labelWidth == cellWidth && labelCompact == compact)
            return;
        labelWidth = cellWidth;
        labelCompact = compact;
        cachedSwapWidth = -1f;
        // Reserve space for channel badge (22.5dp) on left + M & S pills + comfortable breathing room on right
        float nameMaxW = Math.max(24f * d, cellWidth - (compact ? 124f : 82f) * d);
        view.ink.setTextSize(10.5f * d);
        for (int i = 0; i < gm.length; i++) {
            String name = gm[i];
            if (view.ink.measureText(name) > nameMaxW) {
                name = name.replace("Acoustic Grand Piano", "Grand Piano")
                           .replace("Bright Acoustic Piano", "Bright Piano")
                           .replace("Electric Grand Piano", "E.Grand Piano")
                           .replace("Electric Piano", "E.Piano")
                           .replace("Electric Bass (finger)", "Finger Bass")
                           .replace("Electric Bass (pick)", "Pick Bass")
                           .replace("Acoustic Guitar (", "A.Guitar (")
                           .replace("Electric Guitar (", "E.Guitar (")
                           .replace("String Ensemble", "Strings")
                           .replace("Synth Brass", "Syn.Brass")
                           .replace("Synth Strings", "Syn.Strings");
            }
            programLabels[i] = fitLabel(name, nameMaxW);
        }
        for (int i = 0; i < kits.length; i++) {
            kitLabels[i] = fitLabel(kits[i], nameMaxW);
        }
        view.ink.setTextSize(9.5f * d);
        for (int i = 0; i < drums.length; i++)
            drumLabels[i] = fitLabel(drums[i], cellWidth * .54f - 18 * d);
    }

    void draw(Canvas c, float width, float top, float bottom) {
        if (width <= 0f || bottom <= top) return;
        syncPalette();
        boolean hasScore = score != null;
        int m = mask(), cols = columns((int) width), index = 0;
        int rows = Math.max(1, (Integer.bitCount(m) + cols - 1) / cols);
        float gap = CARD_GAP_DP * d, cellW = (width - (cols + 1) * gap) / cols;
        if (cellW <= 0f) return;
        boolean compactSingle = cols == 1;
        float rowGap = (compactSingle ? 3f : 4f) * d;
        float rowStep = rowStepForGrid(cols, rows, bottom - top);
        float cardH = compactSingle
                ? Math.max(30f * d, rowStep - rowGap)
                : Math.max(38f * d, rowStep - rowGap);

        lastTop = top;
        lastCellW = cellW;
        lastGap = gap;
        lastRowStep = rowStep;
        lastCardH = cardH;
        lastCols = cols;
        lastCompact = false;
        drawnCount = 0;

        float btnW = BTN_W_DP * d;
        float btnH = BTN_H_DP * d;
        float btnGap = BTN_GAP_DP * d;
        float padR = BTN_RIGHT_PAD_DP * d;
        float padT = BTN_TOP_PAD_DP * d;
        float btnRad = 4f * d;
        float topTextY = padT + btnH * 0.76f;
        float midTextY = cardH * 0.67f;
        float histTop = cardH * 0.44f;
        float histBottom = cardH * 0.80f;
        float barBottom = cardH - 2.5f * d;
        float barTop = barBottom - 3.2f * d;
        float cardRad = 5 * d;
        float stripeW = Math.max(2.5f, 3f * d);

        long nowDraw = SystemClock.uptimeMillis();
        float drawDt = lastDrawUptime == 0 ? 0.016f : Math.min(0.25f, Math.max(0f, (nowDraw - lastDrawUptime) / 1000f));
        lastDrawUptime = nowDraw;
        boolean playing = JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING;
        boolean anySolo = JNIHandler.mixerState.hasAnySolo();
        prepareLabels(cellW, false);

        for (int ch = 0; ch < 32; ch++) {
            if ((m & (1 << ch)) == 0)
                continue;
            drawnChannels[drawnCount++] = ch;
            float x = gap + (index % cols) * (cellW + gap), y = top + (index / cols) * rowStep,
                  r = x + cellW;
            index++;
            if (c.quickReject(x, y, r, y + cardH, Canvas.EdgeType.AA))
                continue;

            MidiPartScore.Part part = hasScore ? score.parts[ch] : null;
            int step = part == null ? -1 : part.step(ms),
                hit = part == null ? -1 : part.lastAttack(step);
            boolean recent = hit >= 0 && ms - part.time(hit) < 220;
            int vel = part == null ? 0 : part.velocityAt(step);
            int key = part == null ? -1 : part.noteAt(step);
            if (vel == 0 && recent) {
                vel = part.strike(hit);
                key = part.strikeKey(hit);
            }

            boolean userMuted = JNIHandler.isChannelUserMuted(ch);
            boolean soloed = JNIHandler.isChannelSoloed(ch);
            boolean effMuted = JNIHandler.isChannelMuted(ch);
            boolean swappedInst = JNIHandler.isChannelInstOverridden(ch);
            boolean swappedVol = JNIHandler.isChannelVolOverridden(ch);
            boolean drum = JNIHandler.isChannelDrum(ch);
            int program = (part == null || swappedInst)
                    ? JNIHandler.getChannelProgram(ch)
                    : part.program(ms);

            int baseTint = drum ? 0xffedb36d : colors[ch % colors.length];
            int tint = effMuted ? 0xff5a6a76 : (soloed ? 0xfff0b850 : baseTint);
            float rawLevel = meterLevel[ch];
            float level = effMuted ? 0f : rawLevel;
            if (level >= peakHold[ch]) {
                peakHold[ch] = level;
                peakHoldUntil[ch] = nowDraw + PEAK_HOLD_MS;
            } else if (playing && nowDraw > peakHoldUntil[ch]) {
                peakHold[ch] = Math.max(level, peakHold[ch] - drawDt * 0.55f);
            }
            boolean sounding = !effMuted && (vel > 0 || level > 0.03f);

            // Card background
            view.ink.setStyle(Paint.Style.FILL);
            int cardBg = effMuted ? 0xff0e1722 : (soloed ? 0xff222d37 : (sounding ? 0xff18374a : 0xff101d2e));
            view.ink.setColor(cardBg);
            c.drawRoundRect(x, y, r, y + cardH, cardRad, cardRad, view.ink);

            // Border & left accent stripe
            if (soloed || sounding || swappedInst) {
                view.ink.setStyle(Paint.Style.STROKE);
                view.ink.setStrokeWidth(Math.max(1f, (soloed ? 1.15f : 0.85f) * d));
                int borderCol = soloed ? 0xaaefb44b : (swappedInst && !effMuted ? 0x885ce6d6 : ((tint & 0x00ffffff) | 0x44000000));
                view.ink.setColor(borderCol);
                c.drawRoundRect(x, y, r, y + cardH, cardRad, cardRad, view.ink);
                view.ink.setStyle(Paint.Style.FILL);
            }
            int stripeCol = effMuted ? (userMuted ? 0x88c94b4b : 0x334c5c68)
                    : (soloed ? 0xfff0b850 : (sounding ? tint : (swappedInst ? 0xff4ad6c8 : 0x33637a8b)));
            view.ink.setColor(stripeCol);
            c.drawRoundRect(x + 1.2f * d, y + 2.5f * d, x + 1.2f * d + stripeW, y + cardH - 2.5f * d,
                stripeW * 0.5f, stripeW * 0.5f, view.ink);

            // Channel number
            int chNumCol = effMuted ? 0xff8598ac : (drum ? 0xffedb36d : (sounding ? tint : 0xffacbed0));
            view.text(c, channels[ch], x + 6 * d, y + topTextY, 10.5f, chNumCol, Paint.Align.LEFT);

            // Instrument / Drum kit label (with swap indicator when overridden)
            int safeProg = Math.max(0, Math.min((drum ? kitLabels.length : programLabels.length) - 1, program));
            String instBase = drum ? kitLabels[safeProg] : programLabels[safeProg];
            String instText;
            if (swappedInst) {
                String extLabel = JNIHandler.getChannelExternalLabel(ch);
                String swapName = (extLabel != null && !extLabel.isEmpty()) ? extLabel : (drum ? kits[safeProg] : gm[safeProg]);
                if (cachedSwapWidth != cellW) {
                    java.util.Arrays.fill(cachedSwapRaw, null);
                    cachedSwapWidth = cellW;
                }
                if (!swapName.equals(cachedSwapRaw[ch])) {
                    view.ink.setTextSize(10.5f * d);
                    cachedSwapRaw[ch] = swapName;
                    cachedSwapFitted[ch] = fitLabel("⇄ " + swapName,
                            Math.max(24f * d, cellW - 82f * d));
                }
                instText = cachedSwapFitted[ch];
            } else {
                instText = instBase;
            }
            int instCol = effMuted
                    ? (swappedInst ? 0xff4f948e : 0xff627380)
                    : (swappedInst ? 0xff6ef0e0 : (sounding ? 0xfff0f8fc : 0xffd4e1ef));
            view.text(c, instText, x + 22.5f * d, y + topTextY, 10.5f, instCol, Paint.Align.LEFT);

            // M & S interactive pills (top-right)
            float sRight = r - padR;
            float sLeft = sRight - btnW;
            float mRight = sLeft - btnGap;
            float mLeft = mRight - btnW;
            float btnTop = y + padT;
            float btnBot = btnTop + btnH;
            float btnTextY = btnTop + btnH * 0.74f;

            // M button
            view.ink.setStyle(Paint.Style.FILL);
            view.ink.setColor(userMuted ? 0xffd94b4b : 0xff22354d);
            c.drawRoundRect(mLeft, btnTop, mRight, btnBot, btnRad, btnRad, view.ink);
            view.text(c, muteLetter, (mLeft + mRight) * 0.5f, btnTextY, 9.5f,
                userMuted ? 0xffffffff : (anySolo && !soloed ? 0xff5c6f7d : 0xff98aebc), Paint.Align.CENTER);

            // S button
            view.ink.setStyle(Paint.Style.FILL);
            view.ink.setColor(soloed ? 0xffeab34b : 0xff22354d);
            c.drawRoundRect(sLeft, btnTop, sRight, btnBot, btnRad, btnRad, view.ink);
            view.text(c, soloLetter, (sLeft + sRight) * 0.5f, btnTextY, 9.5f,
                soloed ? 0xff121820 : 0xff98aebc, Paint.Align.CENTER);

            // Middle row: note/drum hit, polyphony, custom volume badge + 1.5s velocity trail
            float middle = x + cellW * .54f;
            int noteCol = effMuted ? 0xff7c92a4 : (sounding ? 0xffc8dce8 : 0xff7b8d9a);
            if (part != null) {
                view.text(c, note(key, drum), x + 6 * d, y + midTextY, 9.5f, noteCol, Paint.Align.LEFT);
            } else if (voices[ch] > 0) {
                view.text(c, counts[Math.min(128, voices[ch] & 255)], x + 6 * d, y + midTextY, 9.5f, noteCol, Paint.Align.LEFT);
            }
            if (swappedVol) {
                int v = Math.max(0, Math.min(127, JNIHandler.getChannelVolume(ch)));
                view.text(c, volLabels[v], middle - 4 * d, y + midTextY, 8.8f,
                    effMuted ? 0xff5a6a76 : 0xff6ef0e0, Paint.Align.RIGHT);
            } else {
                int poly = part == null ? 0 : part.countAt(step);
                if (poly > 1) {
                    view.text(c, counts[Math.min(128, poly)], middle - 4 * d, y + midTextY, 8.8f,
                        effMuted ? 0xff7c92a4 : 0xff9dafbf, Paint.Align.RIGHT);
                }
            }
            if (part != null) {
                int histCol = effMuted ? 0x44687a87 : tint;
                float volScale = swappedVol ? (Math.max(0, Math.min(127, JNIHandler.getChannelVolume(ch))) / 127f) : 1f;
                history(c, ch, part, middle, r - padR, y + histTop, y + histBottom, histCol, volScale);
            }

            // Bottom level bar + peak hold (subtle ghost bar when muted so musical timing remains visible)
            float barL = x + 6 * d, barR = r - padR, barSpan = barR - barL;
            view.box(c, barL, y + barTop, barR, y + barBottom, 0xff233149);
            if (effMuted) {
                if (rawLevel > 0.02f) {
                    view.box(c, barL, y + barTop, barL + barSpan * rawLevel, y + barBottom, 0x446f818f);
                }
            } else {
                if (level > 0.005f) {
                    view.box(c, barL, y + barTop, barL + barSpan * level, y + barBottom, tint);
                }
                if (peakHold[ch] > 0.02f) {
                    float px = Math.min(barR, barL + barSpan * peakHold[ch]);
                    view.box(c, Math.max(barL, px - 1.5f * d), y + barTop - 0.5f * d, px, y + barBottom + 0.5f * d, 0xffeef6fa);
                }
            }
        }
    }

    void drawKeyboards(Canvas c, float width, float top, float bottom, int[] activeNotes) {
        if (width <= 0f || bottom <= top) return;
        syncPalette();
        boolean hasScore = score != null;
        int m = mask();
        int cols = columns((int) width);
        int rows = Math.max(1, (Integer.bitCount(m) + cols - 1) / cols);
        float gap = CARD_GAP_DP * d;
        float cellW = (width - (cols + 1) * gap) / cols;
        if (cellW <= 0f) return;
        boolean compact = view instanceof MidiKeyboardView && cols == 1;
        float rowGap = (compact ? 3f : 4f) * d;
        float rowStep = rowStepForGrid(cols, rows, bottom - top);
        float cardH = compact
                ? Math.max(30f * d, rowStep - rowGap)
                : Math.max(38f * d, rowStep - rowGap);

        lastTop = top;
        lastCellW = cellW;
        lastGap = gap;
        lastRowStep = rowStep;
        lastCardH = cardH;
        lastCols = cols;
        lastCompact = compact;
        drawnCount = 0;

        prepareLabels(cellW, compact);
        long nowDraw = SystemClock.uptimeMillis();
        float drawDt = lastDrawUptime == 0 ? 0.016f
                : Math.min(0.25f, Math.max(0f, (nowDraw - lastDrawUptime) / 1000f));
        lastDrawUptime = nowDraw;
        boolean playing = JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING;
        boolean anySolo = JNIHandler.mixerState.hasAnySolo();

        float cardRadius = (compact ? 5f : 6f) * d;
        float stripeW = Math.max(2f * d, 2.4f * d);
        float kbBtnW = (compact ? COMPACT_BTN_W_DP : BTN_W_DP) * d;
        float kbBtnH = (compact ? COMPACT_BTN_H_DP : BTN_H_DP) * d;
        float kbBtnGap = (compact ? COMPACT_BTN_GAP_DP : BTN_GAP_DP) * d;
        float kbPadR = (compact ? COMPACT_BTN_RIGHT_PAD_DP : BTN_RIGHT_PAD_DP) * d;
        float kbPadT = (compact ? COMPACT_BTN_TOP_PAD_DP : BTN_TOP_PAD_DP) * d;
        float titleBaseline = kbPadT + kbBtnH * (compact ? 0.80f : 0.76f);
        float titleSize = compact ? 9.8f : 10.5f;
        float meterH = (compact ? 2.2f : 3.2f) * d;
        float kbOuterTopOffset = kbPadT + kbBtnH + (compact ? 1.5f : 2.2f) * d;
        float kbOuterBottomOffset = cardH - (compact ? 1.8f : 2.5f) * d - meterH
                - (compact ? 1.2f : 1.8f) * d;
        // Use a common scale across channels; never pan with the current chord.
        int low, high;
        if (score != null) {
            int transpose = JNIHandler.keyOffset;
            low = Math.max(0, score.lowestNote + Math.min(0, transpose));
            high = Math.min(127, score.highestNote + Math.max(0, transpose));
        } else {
            // Until a score is available, widen only once per newly encountered extreme.
            for (int i = 0; i < activeNotes.length; i++) {
                int bits = activeNotes[i];
                if (bits == 0) continue;
                int base = (i & 3) * 32;
                liveLow = Math.min(liveLow, base + Integer.numberOfTrailingZeros(bits));
                liveHigh = Math.max(liveHigh, base + 31 - Integer.numberOfLeadingZeros(bits));
            }
            low = liveLow;
            high = liveHigh;
        }
        ensureKeyboardBase(cellW - (KEYBOARD_LEFT_DP + KEYBOARD_RIGHT_DP) * d,
                kbOuterBottomOffset - kbOuterTopOffset, low, high);

        int index = 0;
        for (int ch = 0; ch < 32; ch++) {
            if ((m & (1 << ch)) == 0) continue;
            float x = gap + (index % cols) * (cellW + gap);
            float y = lastTop + (index / cols) * lastRowStep;
            float r = x + cellW;
            index++;
            drawnChannels[drawnCount++] = ch;
            if (c.quickReject(x, y, r, y + cardH, Canvas.EdgeType.AA)) continue;

            MidiPartScore.Part part = hasScore ? score.parts[ch] : null;
            int step = part == null ? -1 : part.step(ms);
            int hit = part == null ? -1 : part.lastAttack(step);
            boolean recent = hit >= 0 && ms - part.time(hit) < 220;
            int activeCount = 0;
            int maskBase = ch * 4;
            if (activeNotes != null && maskBase + 3 < activeNotes.length) {
                activeCount = Integer.bitCount(activeNotes[maskBase])
                        + Integer.bitCount(activeNotes[maskBase + 1])
                        + Integer.bitCount(activeNotes[maskBase + 2])
                        + Integer.bitCount(activeNotes[maskBase + 3]);
            }
            int noteKey = part == null ? -1 : part.noteAt(step);
            int poly = part == null ? 0 : part.countAt(step);

            boolean userMuted = JNIHandler.isChannelUserMuted(ch);
            boolean soloed = JNIHandler.isChannelSoloed(ch);
            boolean effMuted = JNIHandler.isChannelMuted(ch);
            boolean swappedInst = JNIHandler.isChannelInstOverridden(ch);
            boolean swappedVol = JNIHandler.isChannelVolOverridden(ch);
            boolean drum = JNIHandler.isChannelDrum(ch);
            int program = (part == null || swappedInst)
                    ? JNIHandler.getChannelProgram(ch)
                    : part.program(ms);

            int baseTint = drum ? 0xffedb36d : colors[ch % colors.length];
            int tint = effMuted ? 0xff5a6a76 : (soloed ? 0xfff0b850 : baseTint);
            float rawLevel = meterLevel[ch];
            float level = effMuted ? 0f : rawLevel;
            if (level >= peakHold[ch]) {
                peakHold[ch] = level;
                peakHoldUntil[ch] = nowDraw + PEAK_HOLD_MS;
            } else if (playing && nowDraw > peakHoldUntil[ch]) {
                peakHold[ch] = Math.max(level, peakHold[ch] - drawDt * 0.55f);
            }
            boolean sounding = !effMuted && (activeCount > 0 || recent || level > 0.03f);

            view.ink.setStyle(Paint.Style.FILL);
            int cardBg = effMuted ? 0xff0e1722
                    : (soloed ? 0xff222d37 : (sounding ? 0xff18374a : 0xff101d2e));
            view.ink.setColor(cardBg);
            c.drawRoundRect(x, y, r, y + cardH, cardRadius, cardRadius, view.ink);

            view.ink.setStyle(Paint.Style.STROKE);
            view.ink.setStrokeWidth(Math.max(1f, 0.75f * d));
            int borderCol = soloed ? 0xaaefb44b
                    : (swappedInst && !effMuted ? 0x885ce6d6
                    : (sounding ? ((tint & 0x00ffffff) | 0x66000000) : 0xff1b3046));
            view.ink.setColor(borderCol);
            c.drawRoundRect(x, y, r, y + cardH, cardRadius, cardRadius, view.ink);
            view.ink.setStyle(Paint.Style.FILL);

            int stripeCol = effMuted ? (userMuted ? 0x88c94b4b : 0x334c5c68)
                    : (soloed ? 0xfff0b850 : (swappedInst ? 0xff4ad6c8 : baseTint));
            view.ink.setColor(stripeCol);
            float stripeInset = (compact ? 2f : 2.4f) * d;
            c.drawRoundRect(x + 1.2f * d, y + stripeInset,
                    x + 1.2f * d + stripeW, y + cardH - stripeInset,
                    stripeW * 0.5f, stripeW * 0.5f, view.ink);

            int chNumCol = effMuted ? 0xff8598ac : (soloed ? 0xfff0b850 : baseTint);
            view.text(c, channels[ch], x + 6f * d, y + titleBaseline,
                    titleSize, chNumCol, Paint.Align.LEFT);

            int safeProg = Math.max(0,
                    Math.min((drum ? kitLabels.length : programLabels.length) - 1, program));
            String instBase = drum ? kitLabels[safeProg] : programLabels[safeProg];
            String instText;
            if (swappedInst) {
                String extLabel = JNIHandler.getChannelExternalLabel(ch);
                String swapName = (extLabel != null && !extLabel.isEmpty())
                        ? extLabel : (drum ? kits[safeProg] : gm[safeProg]);
                if (cachedSwapWidth != cellW) {
                    java.util.Arrays.fill(cachedSwapRaw, null);
                    cachedSwapWidth = cellW;
                }
                if (!swapName.equals(cachedSwapRaw[ch])) {
                    view.ink.setTextSize(titleSize * d);
                    cachedSwapRaw[ch] = swapName;
                    cachedSwapFitted[ch] = fitLabel("⇄ " + swapName,
                            Math.max(20f * d, cellW - (compact ? 124f : 82f) * d));
                }
                instText = cachedSwapFitted[ch];
            } else {
                instText = instBase;
            }
            int instCol = effMuted ? (swappedInst ? 0xff4f948e : 0xff627380)
                    : (swappedInst ? 0xff6ef0e0 : (sounding ? 0xfff0f8fc : 0xffd4e1ef));
            view.text(c, instText, x + 22.5f * d, y + titleBaseline,
                    titleSize, instCol, Paint.Align.LEFT);

            float sRight = r - kbPadR;
            float sLeft = sRight - kbBtnW;
            float mRight = sLeft - kbBtnGap;
            float mLeft = mRight - kbBtnW;
            float btnTop = y + kbPadT;
            float btnBottom = btnTop + kbBtnH;
            float btnTextY = btnTop + kbBtnH * 0.74f;
            float btnRadius = (compact ? 3f : 4f) * d;
            float btnTextSize = compact ? 8.8f : 9.5f;
            if (swappedVol) {
                int v = Math.max(0, Math.min(127, JNIHandler.getChannelVolume(ch)));
                view.text(c, volLabels[v], mLeft - 5f * d, y + titleBaseline, 8.8f,
                        effMuted ? 0xff5a6a76 : 0xff6ef0e0, Paint.Align.RIGHT);
            } else if (compact && part != null) {
                String info = note(noteKey, drum);
                if (poly > 1) info = info + " " + counts[Math.min(128, poly)];
                view.text(c, info, mLeft - 5f * d, y + titleBaseline, 8.8f,
                        effMuted ? 0xff7c92a4 : 0xff9bb5c8, Paint.Align.RIGHT);
            }

            view.ink.setStyle(Paint.Style.FILL);
            view.ink.setColor(userMuted ? 0xffd94b4b : 0xff22354d);
            c.drawRoundRect(mLeft, btnTop, mRight, btnBottom, btnRadius, btnRadius, view.ink);
            view.text(c, muteLetter, (mLeft + mRight) * 0.5f, btnTextY, btnTextSize,
                    userMuted ? 0xffffffff : (anySolo && !soloed ? 0xff5c6f7d : 0xff98aebc),
                    Paint.Align.CENTER);

            view.ink.setColor(soloed ? 0xffeab34b : 0xff22354d);
            c.drawRoundRect(sLeft, btnTop, sRight, btnBottom, btnRadius, btnRadius, view.ink);
            view.text(c, soloLetter, (sLeft + sRight) * 0.5f, btnTextY, btnTextSize,
                    soloed ? 0xff121820 : 0xff98aebc, Paint.Align.CENTER);

            float meterBottom = y + cardH - (compact ? 1.8f : 2.5f) * d;
            float meterTop = meterBottom - meterH;
            float kbOuterTop = y + kbOuterTopOffset;
            float kbOuterBottom = y + kbOuterBottomOffset;
            drawMiniKeyboard(c, x + KEYBOARD_LEFT_DP * d, kbOuterTop,
                    r - KEYBOARD_RIGHT_DP * d, kbOuterBottom,
                    activeNotes, ch, tint, effMuted);
            drawKeyboardChannelMeter(c, x + 5f * d, meterTop, r - 5f * d, meterBottom,
                    rawLevel, level, peakHold[ch], tint, effMuted);
        }
    }

    void ensureKeyboardBase(float widthPx, float heightPx, int low, int high) {
        int w = Math.max(1, Math.round(widthPx));
        int h = Math.max(1, Math.round(heightPx));
        int first = Math.max(0, Math.min(DEFAULT_LOW, low));
        int last = Math.min(127, Math.max(DEFAULT_HIGH, high));
        // Edge keys must be white so a black key is always between two visible keys.
        if (KEYBOARD_BLACK[first]) first--;
        if (KEYBOARD_BLACK[last]) last++;
        if (keyboardBaseBitmap != null && keyboardBaseWidth == w && keyboardBaseHeight == h
                && firstKey == first && lastKey == last) return;
        firstKey = first;
        lastKey = last;
        keyboardBaseWidth = w;
        keyboardBaseHeight = h;
        if (keyboardBaseBitmap != null && !keyboardBaseBitmap.isRecycled()) {
            keyboardBaseBitmap.recycle();
        }
        keyboardBaseBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas bc = new Canvas(keyboardBaseBitmap);
        Paint p = keyboardBasePaint;
        float radius = Math.max(1f, 2.4f * d);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xff050a12);
        bc.drawRoundRect(0f, 0f, w, h, radius, radius, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, 0.65f * d));
        p.setColor(0xff1a3046);
        bc.drawRoundRect(0f, 0f, w, h, radius, radius, p);
        p.setStyle(Paint.Style.FILL);

        float pad = Math.min(0.8f * d, Math.min(w, h) * 0.12f);
        float kx = pad;
        float ky = pad;
        float kw = w - 2f * pad;
        float kh = h - 2f * pad;
        if (kw <= 0f || kh <= 0f) return;
        float ww = kw / (KEYBOARD_WHITE_BEFORE[lastKey + 1] - KEYBOARD_WHITE_BEFORE[firstKey]);
        float whiteGap = Math.min(0.35f * d, ww * 0.075f);
        float whiteRadius = Math.min(0.9f * d, ww * 0.21f);
        int whiteIndex = 0;
        for (int n = firstKey; n <= lastKey; n++) {
            if (KEYBOARD_BLACK[n]) continue;
            float x0 = kx + whiteIndex * ww;
            float l = x0 + whiteGap;
            float rr = x0 + ww - whiteGap;
            p.setColor(0xffe5eaf1);
            bc.drawRoundRect(l, ky, rr, ky + kh, whiteRadius, whiteRadius, p);
            float stripH = Math.max(1.2f * d, kh * 0.15f);
            p.setColor(0xffcfd8e2);
            bc.drawRoundRect(l + 0.2f * d, ky + kh - stripH, rr - 0.2f * d, ky + kh,
                    whiteRadius * 0.7f, whiteRadius * 0.7f, p);
            whiteIndex++;
        }
        for (int n = firstKey; n <= lastKey; n++) {
            if (!KEYBOARD_BLACK[n]) continue;
            int whitesBefore = KEYBOARD_WHITE_BEFORE[n] - KEYBOARD_WHITE_BEFORE[firstKey];
            float cx = kx + whitesBefore * ww;
            drawBlackKey(bc, p, cx, ky, ww, kh, whiteGap, false, 0);
        }
    }

    void drawMiniKeyboard(Canvas c, float left, float top, float right, float bottom,
            int[] activeNotes, int ch, int tint, boolean effMuted) {
        if (keyboardBaseBitmap == null || keyboardBaseBitmap.isRecycled()
                || right - left <= 2f * d || bottom - top <= 2f * d) return;
        keyboardBitmapPaint.setAlpha(effMuted ? 125 : 255);
        keyboardBitmapDst.set(left, top, right, bottom);
        c.drawBitmap(keyboardBaseBitmap, null, keyboardBitmapDst, keyboardBitmapPaint);
        keyboardBitmapPaint.setAlpha(255);
        if (effMuted) return;

        float pad = Math.min(0.8f * d, Math.min(right - left, bottom - top) * 0.12f);
        float kx = left + pad;
        float ky = top + pad;
        float kw = right - left - 2f * pad;
        float kh = bottom - top - 2f * pad;
        float ww = kw / (KEYBOARD_WHITE_BEFORE[lastKey + 1] - KEYBOARD_WHITE_BEFORE[firstKey]);
        float whiteGap = Math.min(0.35f * d, ww * 0.075f);
        float whiteRadius = Math.min(0.9f * d, ww * 0.21f);
        int whiteIndex = 0;
        for (int n = firstKey; n <= lastKey; n++) {
            if (KEYBOARD_BLACK[n]) continue;
            if (isActiveNote(activeNotes, ch, n)) {
                float x0 = kx + whiteIndex * ww;
                float l = x0 + whiteGap;
                float rr = x0 + ww - whiteGap;
                view.ink.setColor(tint);
                c.drawRoundRect(l, ky, rr, ky + kh, whiteRadius, whiteRadius, view.ink);
            }
            whiteIndex++;
        }
        for (int n = firstKey; n <= lastKey; n++) {
            if (!KEYBOARD_BLACK[n]) continue;
            boolean lit = isActiveNote(activeNotes, ch, n);
            // Restore the black key edges covered by adjacent white highlights.
            if (!lit && !isActiveNote(activeNotes, ch, n - 1) && !isActiveNote(activeNotes, ch, n + 1)) continue;
            int whitesBefore = KEYBOARD_WHITE_BEFORE[n] - KEYBOARD_WHITE_BEFORE[firstKey];
            float cx = kx + whitesBefore * ww;
            drawBlackKey(c, view.ink, cx, ky, ww, kh, whiteGap, lit, tint);
        }
    }

    private void drawBlackKey(Canvas c, Paint p, float cx, float ky, float ww, float kh,
            float whiteGap, boolean lit, int tint) {
        float bw = ww * 0.62f;
        float bh = kh * 0.62f;
        float bl = cx - bw * 0.5f;
        float br = cx + bw * 0.5f;
        float bb = ky + bh;
        float blackRadius = Math.min(0.8f * d, ww * 0.16f);
        // Dark casing matches the white-key divider so adjacent lit black/white keys stay distinct.
        float blackGap = Math.min(2f * whiteGap, bw * 0.16f);
        p.setColor(0xff050a12);
        c.drawRoundRect(bl, ky, br, bb, blackRadius, blackRadius, p);

        float innerL = bl + blackGap;
        float innerR = br - blackGap;
        float innerB = bb - blackGap;
        float innerW = innerR - innerL;
        float innerRadius = Math.max(0.4f * d, Math.min(blackRadius, innerW * 0.2f));
        p.setColor(lit ? tint : 0xff0a1018);
        c.drawRoundRect(innerL, ky, innerR, innerB, innerRadius, innerRadius, p);

        float hlInset = innerW * 0.18f;
        p.setColor(lit ? mixColor(0xffffffff, tint, 0.48f) : 0x2635485c);
        c.drawRoundRect(innerL + hlInset, ky + 0.4f * d,
                innerR - hlInset, ky + Math.min(innerB - ky, 1.8f * d),
                0.5f * d, 0.5f * d, p);
    }

    private void drawKeyboardChannelMeter(Canvas c, float left, float top, float right, float bottom,
            float rawLevel, float level, float peak, int tint, boolean effMuted) {
        if (right <= left || bottom <= top) return;
        float radius = (bottom - top) * 0.5f;
        view.ink.setStyle(Paint.Style.FILL);
        view.ink.setColor(0xff0b1c2f);
        c.drawRoundRect(left, top, right, bottom, radius, radius, view.ink);
        view.ink.setStyle(Paint.Style.STROKE);
        view.ink.setStrokeWidth(Math.max(0.7f, 0.45f * d));
        view.ink.setColor(0xff1b3047);
        c.drawRoundRect(left, top, right, bottom, radius, radius, view.ink);
        view.ink.setStyle(Paint.Style.FILL);
        float span = right - left;
        if (effMuted) {
            float ghost = clamp01(rawLevel);
            if (ghost > 0.02f) {
                view.ink.setColor(0x446f818f);
                c.drawRoundRect(left, top, left + span * ghost, bottom,
                        radius, radius, view.ink);
            }
            return;
        }
        float value = clamp01(level);
        if (value > 0.005f) {
            view.ink.setColor(tint);
            c.drawRoundRect(left, top, Math.max(left + (bottom - top), left + span * value), bottom,
                    radius, radius, view.ink);
        }
        float peakValue = clamp01(peak);
        if (peakValue > 0.02f) {
            float px = Math.min(right, left + span * peakValue);
            view.ink.setColor(0xffeef6fa);
            c.drawRoundRect(Math.max(left, px - 1.1f * d), top - 0.35f * d,
                    px, bottom + 0.35f * d, 0.8f * d, 0.8f * d, view.ink);
        }
    }

    private static boolean isActiveNote(int[] masks, int channel, int note) {
        if (masks == null || channel < 0 || note < 0) return false;
        int idx = channel * 4 + (note >> 5);
        return idx >= 0 && idx < masks.length && (masks[idx] & (1 << (note & 31))) != 0;
    }

    private static float clamp01(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    private static int mixColor(int base, int tint, float amount) {
        float a = clamp01(amount);
        int br = (base >> 16) & 0xFF, bg = (base >> 8) & 0xFF, bb = base & 0xFF;
        int tr = (tint >> 16) & 0xFF, tg = (tint >> 8) & 0xFF, tb = tint & 0xFF;
        int r = Math.round(br + (tr - br) * a);
        int g = Math.round(bg + (tg - bg) * a);
        int b = Math.round(bb + (tb - bb) * a);
        return 0xff000000 | (r << 16) | (g << 8) | b;
    }

    private static float attackDecay(int dt) {
        if (dt == 21) return ATTACK_DECAY_21;
        if (dt == 22) return ATTACK_DECAY_22;
        return (float) Math.exp(-dt / 18.0);
    }

    private static float releaseDecay(int dt) {
        if (dt == 21) return RELEASE_DECAY_21;
        if (dt == 22) return RELEASE_DECAY_22;
        return (float) Math.exp(-dt / 145.0);
    }

    /** Continuous channel level over time, sampled from the same envelope as the bar meter using a monotonic cursor. */
    private void history(Canvas c, int ch, MidiPartScore.Part part, float x, float r, float y, float b, int tint, float volScale) {
        if (ms < 0 || r <= x || b <= y) return;
        int start = ms - TRAIL_MS;
        float spanX = r - x;
        float spanY = b - y;
        int partLen = part.size();
        int cursor = part.step(start);
        MidiNoteTimeline tl = MidiScoreCache.getCached(path, trim ? 1 : 0);
        int dynCount = 0;
        boolean dynExact = false;
        if (tl != null) {
            int upper = ms == Integer.MAX_VALUE ? Integer.MAX_VALUE : ms + 1;
            dynCount = tl.collectDynamicsTimes(ch, start, upper, dynChangeTimes, 0, dynChangeTimes.length);
            dynExact = dynCount < dynChangeTimes.length;
        }
        int dynCursor = 0;
        boolean envValid = false;
        float env = 0f;
        float target = 0f;
        int prevEvalTime = start;
        historyFill.rewind();
        historyLine.rewind();
        historyFill.moveTo(x, b);
        for (int i = 0; i < HISTORY_SAMPLES; i++) {
            int time = start + (int) Math.round((double) TRAIL_MS * i / (HISTORY_SAMPLES - 1));
            int evalTime = Math.min(ms, time);
            boolean stepChanged = false;
            while (cursor + 1 < partLen && part.time(cursor + 1) <= evalTime) {
                cursor++;
                stepChanged = true;
            }
            boolean dynChanged = false;
            if (dynExact) {
                while (dynCursor < dynCount && dynChangeTimes[dynCursor] <= evalTime) {
                    dynCursor++;
                    dynChanged = true;
                }
            }
            if (cursor < 0) {
                env = 0f;
                target = 0f;
                envValid = true;
            } else if (dynExact) {
                if (!envValid || stepChanged || dynChanged) {
                    target = part.activeLevel(cursor, evalTime);
                    env = part.level(cursor, evalTime);
                    envValid = true;
                } else if (evalTime > prevEvalTime) {
                    int dt = evalTime - prevEvalTime;
                    float decay = target > env ? attackDecay(dt) : releaseDecay(dt);
                    env = target + (env - target) * decay;
                }
            } else {
                float targetNow = part.activeLevel(cursor, evalTime);
                if (!envValid || stepChanged || targetNow != target) {
                    target = targetNow;
                    env = part.level(cursor, evalTime);
                    envValid = true;
                } else if (evalTime > prevEvalTime) {
                    int dt = evalTime - prevEvalTime;
                    float decay = target > env ? attackDecay(dt) : releaseDecay(dt);
                    env = target + (env - target) * decay;
                }
            }
            prevEvalTime = evalTime;
            float raw = env * volScale;
            float level = Float.isFinite(raw) ? clamp01(raw) : 0f;
            float px = x + spanX * i / (HISTORY_SAMPLES - 1);
            float py = b - spanY * level;
            historyFill.lineTo(px, py);
            if (i == 0) historyLine.moveTo(px, py);
            else historyLine.lineTo(px, py);
        }
        historyFill.lineTo(r, b);
        historyFill.close();
        int baseAlpha = (tint >>> 24) & 0xFF;
        historyPaint.setStyle(Paint.Style.FILL);
        historyPaint.setColor(tint);
        historyPaint.setAlpha(Math.max(1, Math.min(150, Math.round(baseAlpha * 0.58f))));
        c.drawPath(historyFill, historyPaint);
        historyPaint.setStyle(Paint.Style.STROKE);
        historyPaint.setStrokeWidth(Math.max(1f, 0.8f * d));
        historyPaint.setStrokeCap(Paint.Cap.BUTT);
        historyPaint.setStrokeJoin(Paint.Join.BEVEL);
        historyPaint.setAlpha(Math.max(1, Math.min(230, Math.round(baseAlpha * 0.92f))));
        c.drawPath(historyLine, historyPaint);
    }
}
