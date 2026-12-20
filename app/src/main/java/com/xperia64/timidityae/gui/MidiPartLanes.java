package com.xperia64.timidityae.gui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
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

    private static final int TRAIL_MS = 1500;
    private static final float MIN_ROW_DP = 46f;
    private static final float MAX_ROW_DP = 58f;
    private static final float BTN_W_DP = 21f;
    private static final float BTN_H_DP = 17f;
    private static final float BTN_GAP_DP = 3f;
    private static final float BTN_RIGHT_PAD_DP = 4f;
    private static final float BTN_TOP_PAD_DP = 3.5f;

    private static final ExecutorService reader = Executors.newSingleThreadExecutor();
    // Keep one score across tab switches; simultaneous requests are resolved on the single reader.
    private static String cachedPath;
    private static boolean cachedTrim;
    private static MidiPartScore cached;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final LevelMeterView view;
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
    private final String scoreTitle, liveTitle, muteLetter, soloLetter;
    private final int[] colors = {0xff65e5d0, 0xff86baff, 0xffd0a3ff, 0xffffac91};
    private final float d;
    private String path;
    private boolean trim;
    private boolean showAllChannels;
    private Future<?> pending;
    private MidiPartScore score;
    private int version, seen, ms;
    private long lastUptime;
    private final byte[] voices = new byte[32];
    private final float[] fallbackLevel = new float[32];
    private final float[] peakHold = new float[32];
    private final long[] peakHoldUntil = new long[32];
    private long lastDrawUptime;
    private boolean layoutPending;
    private final Runnable requestLayoutRunnable;

    // Geometry cached from the last draw() pass for exact touch hit-testing
    private final int[] drawnChannels = new int[32];
    private int drawnCount;
    private float lastTop, lastCellW, lastGap, lastRowStep, lastCardH;
    private int lastCols = 2;

    MidiPartLanes(LevelMeterView v) {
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

    void setShowAllChannels(boolean all) {
        if (showAllChannels == all) return;
        showAllChannels = all;
        view.requestLayout();
        view.invalidate();
    }

    boolean isShowAllChannels() {
        return showAllChannels;
    }

    int totalEngineChannels() {
        return JNIHandler.isUsingFluidSynth() ? 16 : Math.min(32, Math.max(16, JNIHandler.MAX_CHANNELS));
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
        java.util.Arrays.fill(fallbackLevel, 0);
        java.util.Arrays.fill(peakHold, 0);
        java.util.Arrays.fill(peakHoldUntil, 0);
        lastDrawUptime = 0;
        if (seen != 0) {
            seen = 0;
            postRequestLayout();
        }
    }

    boolean decayStep(float dt) {
        return decayChannelArrays(fallbackLevel, peakHold, peakHoldUntil, dt);
    }

    static boolean decayChannelArrays(float[] fallback, float[] peak, long[] holdUntil, float dt) {
        boolean any = false;
        float fallDrop = dt * 2.8f;
        float peakDrop = dt * 1.6f;
        for (int i = 0; i < fallback.length; i++) {
            holdUntil[i] = 0L;
            if (fallback[i] > 0f) {
                fallback[i] = Math.max(0f, fallback[i] - fallDrop);
                if (fallback[i] > 0.001f) any = true;
                else fallback[i] = 0f;
            }
            if (peak[i] > 0f) {
                peak[i] = Math.max(0f, peak[i] - peakDrop);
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
        path = null;
        score = null;
    }

    private void load(String file, boolean cut) {
        if (java.util.Objects.equals(file, path) && trim == cut)
            return;
        path = file;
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
        pending = reader.submit(() -> {
            if (!file.equals(cachedPath) || cut != cachedTrim || cached == null) {
                Uri uri =
                    file.startsWith("content://") ? Uri.parse(file) : DocStage.documentForPath(file);
                MidiPartScore result = null;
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
                cachedPath = file;
                cachedTrim = cut;
                cached = result;
            }
            MidiPartScore result = cached;
            main.post(() -> {
                if (token == version) {
                    score = result;
                    view.requestLayout();
                    view.invalidate();
                }
            });
        });
    }

    void update(int latency, long frame) {
        load(JNIHandler.currentSongPath,
            !JNIHandler.isUsingFluidSynth() && !SettingsStorage.preserveSilence);
        long now = SystemClock.uptimeMillis(), dt = lastUptime == 0 ? 0 : now - lastUptime;
        lastUptime = now;
        boolean playing = JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING;
        if (frame <= 0) {
            clock.reset();
            ms = -1;
        } else if (score != null) {
            double speed = JNIHandler.playbackPercentage > 0 ? JNIHandler.playbackPercentage / 100.0 : 1;
            ms = (int) clock.update(JNIHandler.getPlaybackTimeMs(), JNIHandler.getPlaybackClockEpoch(),
                playing, speed, dt, latency);
        }
        AudioTap.voicesAt(frame, voices);
        int before = mask();
        for (int ch = 0; ch < voices.length; ch++) {
            if (voices[ch] > 0)
                seen |= 1 << ch;
            if (score != null && score.parts[ch] != null)
                continue;
            float target = (float) Math.min(1, Math.log1p(voices[ch]) / Math.log(12));
            if (playing)
                fallbackLevel[ch] += (target - fallbackLevel[ch])
                    * (1 - (float) Math.exp(-dt / (target > fallbackLevel[ch] ? 22.0 : 155.0)));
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

    private int mask() {
        int active = seen | (score == null ? 0 : score.usedMask);
        if (showAllChannels) {
            int total = totalEngineChannels();
            int allMask = total >= 32 ? -1 : ((1 << total) - 1);
            return active | allMask;
        }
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
        // If no song is playing yet or score hasn't arrived, show channels 1..16 cleanly.
        return combined != 0 ? combined : 0xFFFF;
    }

    private int columns(int width) {
        return width >= 300 * d ? 2 : 1;
    }

    private int rowCount(int width) {
        int cols = columns(width);
        return Math.max(1, (Integer.bitCount(mask()) + cols - 1) / cols);
    }

    String title() {
        return score != null ? scoreTitle : liveTitle;
    }

    /** Minimum height required so cards are never clipped on short viewports (ScrollView expands via fillViewport). */
    int minHeight(int width) {
        return Math.round((64f + rowCount(width) * MIN_ROW_DP) * d);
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

        float btnW = BTN_W_DP * d;
        float btnH = BTN_H_DP * d;
        float btnGap = BTN_GAP_DP * d;
        float padR = BTN_RIGHT_PAD_DP * d;
        float padT = BTN_TOP_PAD_DP * d;
        float sRight = cardX + lastCellW - padR;
        float sLeft = sRight - btnW;
        float mRight = sLeft - btnGap;
        float mLeft = mRight - btnW;
        float slop = 3.5f * d;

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

    private void prepareLabels(float cellWidth) {
        if (labelWidth == cellWidth)
            return;
        labelWidth = cellWidth;
        cachedSwapWidth = -1f;
        // Reserve space for channel badge (22.5dp) on left + M & S pills + comfortable breathing room on right
        float nameMaxW = Math.max(24 * d, cellWidth - 82 * d);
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
        boolean hasScore = score != null;
        int m = mask(), cols = columns((int) width), index = 0;
        int rows = Math.max(1, (Integer.bitCount(m) + cols - 1) / cols);
        float gap = 5 * d, cellW = (width - (cols + 1) * gap) / cols;
        if (cellW <= 0f) return;
        float rowGap = 4 * d;
        float availPerRow = (bottom - top) / rows;
        float rowStep = Math.min(MAX_ROW_DP * d, Math.max(MIN_ROW_DP * d, availPerRow));
        float cardH = Math.max(38 * d, rowStep - rowGap);

        lastTop = top;
        lastCellW = cellW;
        lastGap = gap;
        lastRowStep = rowStep;
        lastCardH = cardH;
        lastCols = cols;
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
        prepareLabels(cellW);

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
            float rawLevel = part == null ? fallbackLevel[ch] : part.level(step, ms);
            float level = effMuted ? 0f : rawLevel;
            if (level >= peakHold[ch]) {
                peakHold[ch] = level;
                peakHoldUntil[ch] = nowDraw + 450L;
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
                    cachedSwapFitted[ch] = fitLabel("⇄ " + swapName, Math.max(24 * d, cellW - 82 * d));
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
                history(c, part, step, middle, r - padR, y + histTop, y + histBottom, histCol);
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

    private void history(
        Canvas c, MidiPartScore.Part part, int last, float x, float r, float y, float b, int tint) {
        int start = ms - TRAIL_MS;
        int first = Math.max(0, part.step(start));
        for (int i = first; i <= last; i++) {
            float left = x + (r - x) * Math.max(0, part.time(i) - start) / TRAIL_MS;
            float right = i == last ? r : x + (r - x) * (part.time(i + 1) - start) / TRAIL_MS;
            float high = (b - y) * part.velocityAt(i) / 127f;
            if (high > 0)
                view.box(c, left, b - high, Math.min(r, Math.max(left + d, right)), b, tint);
        }
    }
}
