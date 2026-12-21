package com.xperia64.timidityae.gui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.test.platform.app.InstrumentationRegistry;

import com.xperia64.timidityae.R;

import org.junit.Test;

import java.util.Locale;

public class MeterKeyboardLayoutTest {
    private static final float MASTER_TOP_DP =
            MasterStereoMeter.CARD_HEIGHT_DP + MasterStereoMeter.CARD_GAP_DP;
    private static final float CHANNEL_CHROME_DP = MASTER_TOP_DP + 4f;

    @Test public void highNotesAndBothRangeEdgesActuallyLightUp() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context ctx = new ContextThemeWrapper(
                    InstrumentationRegistry.getInstrumentation().getTargetContext(), R.style.Theme_TimidityAE);
            MidiPartLanes lanes = new MidiPartLanes(new MidiKeyboardView(ctx, null));
            float density = ctx.getResources().getDisplayMetrics().density;
            int w = Math.round(161 * density), h = Math.round(15 * density);
            Bitmap base = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Bitmap active = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            int[] masks = new int[4];
            for (int[] range : new int[][]{{36,84,36,85,96}, {21,108,21,108}, {13,118,13,118}, {0,127,0,127}}) {
                lanes.ensureKeyboardBase(w, h, range[0], range[1]);
                lanes.drawMiniKeyboard(new Canvas(base), 0, 0, w, h, masks, 0, 0xffff3355, false);
                for (int i = 2; i < range.length; ++i) {
                    int note = range[i];
                    masks[note / 32] = 1 << (note % 32);
                    active.eraseColor(0);
                    lanes.drawMiniKeyboard(new Canvas(active), 0, 0, w, h, masks, 0, 0xffff3355, false);
                    masks[note / 32] = 0;
                    int lit = 0;
                    for (int y = 0; y < h; y++) {
                        for (int x = 0; x < w; x++) {
                            if (android.graphics.Color.red(active.getPixel(x,y))
                                    - android.graphics.Color.green(active.getPixel(x,y)) > 65
                                    && active.getPixel(x,y) != base.getPixel(x,y)) lit++;
                        }
                    }
                    assertTrue("No visible highlight for MIDI note " + note, lit > 2);
                    if (note == 36 && range[0] == 36) {
                        int whites = 0;
                        for (int key = range[0]; key <= range[1]; key++) {
                            int pitch = key % 12;
                            if (pitch != 1 && pitch != 3 && pitch != 6 && pitch != 8 && pitch != 10) {
                                whites++;
                            }
                        }
                        int x = Math.round(0.8f * density
                                + (w - 1.6f * density) / Math.max(1, whites) * 0.5f);
                        int bottom = h - Math.round(0.8f * density);
                        assertEquals(0xffff3355, active.getPixel(x, h / 2));
                        assertEquals("Pressed white key must stay flat to the bottom",
                                0xffff3355,
                                active.getPixel(x, bottom - Math.round(0.6f * density)));
                    }
                }
            }
        });
    }

    private static Context orientedContext(Context base, int orientation) {
        Configuration config = new Configuration(base.getResources().getConfiguration());
        config.orientation = orientation;
        return new ContextThemeWrapper(base.createConfigurationContext(config), R.style.Theme_TimidityAE);
    }

    @Test
    public void keyboardCanChooseColumnsWhileMeterStaysTwo() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context base = InstrumentationRegistry.getInstrumentation().getTargetContext();
            Context ctx = orientedContext(base, Configuration.ORIENTATION_PORTRAIT);
            View root = LayoutInflater.from(ctx).inflate(
                    R.layout.player, new FrameLayout(ctx), false);
            assertNotNull(root.findViewById(R.id.modeRoll));
            assertNotNull(root.findViewById(R.id.modeMeters));
            assertNotNull(root.findViewById(R.id.modeKeyboard));
            assertNotNull(root.findViewById(R.id.modeSpectrum));
            assertNotNull(root.findViewById(R.id.modeLyrics));
            TextView columnsToggle = root.findViewById(R.id.keyboardColumnsToggle);
            assertNotNull(columnsToggle);
            assertEquals(View.GONE, columnsToggle.getVisibility());
            MidiKeyboardView keyboard = new MidiKeyboardView(ctx, null);
            LevelMeterView meter = new LevelMeterView(ctx, null);
            assertTrue(meter.usesStickyHeader());
            assertFalse("Meter header text row should be removed", meter.showsHeader());
            assertTrue(keyboard.usesStickyHeader());
            assertFalse("Keyboard should not draw a header text row", keyboard.showsHeader());

            float density = ctx.getResources().getDisplayMetrics().density;
            int width = Math.round(392f * density);
            MidiPartLanes keyboardLanes = new MidiPartLanes(keyboard);
            MidiPartLanes meterLanes = new MidiPartLanes(meter);
            assertEquals("portrait keyboard defaults to one column", 1, keyboardLanes.columns(width));
            assertEquals("portrait meter defaults to two columns", 2, meterLanes.columns(width));
            keyboardLanes.setGridColumns(2);
            meterLanes.setGridColumns(1);
            assertEquals(2, keyboardLanes.columns(width));
            assertEquals(2, meterLanes.columns(width));
            keyboard.setGridColumns(2);
            meter.setGridColumns(1);
            assertEquals(2, keyboard.getGridColumns());
            assertEquals(2, meter.getGridColumns());
            Context land = orientedContext(base, Configuration.ORIENTATION_LANDSCAPE);
            MidiPartLanes landscapeKeyboard = new MidiPartLanes(new MidiKeyboardView(land, null));
            assertEquals("landscape keyboard defaults to two columns", 2, landscapeKeyboard.columns(width));
        });
    }

    @Test
    public void japaneseTopRowFitsPhoneWidthWithColumnsToggleVisible() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context base = InstrumentationRegistry.getInstrumentation().getTargetContext();
            Configuration config = new Configuration(base.getResources().getConfiguration());
            config.orientation = Configuration.ORIENTATION_PORTRAIT;
            config.setLocale(Locale.JAPAN);
            Context ctx = new ContextThemeWrapper(
                    base.createConfigurationContext(config), R.style.Theme_TimidityAE);
            View root = LayoutInflater.from(ctx).inflate(
                    R.layout.player, new FrameLayout(ctx), false);
            TextView columnsToggle = root.findViewById(R.id.keyboardColumnsToggle);
            columnsToggle.setVisibility(View.VISIBLE);
            columnsToggle.setText(R.string.mixer_columns_two);
            float density = ctx.getResources().getDisplayMetrics().density;
            int width = Math.round(411f * density);
            int height = Math.round(800f * density);
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
            root.layout(0, 0, width, height);
            View scroll = root.findViewById(R.id.stageSwitcherScroll);
            View tabStrip = ((ViewGroup) scroll).getChildAt(0);
            assertTrue("Japanese stage tabs should fit beside the columns toggle",
                    tabStrip.getMeasuredWidth() <= scroll.getWidth() + 1);
            View expand = root.findViewById(R.id.expandStage);
            View quick = root.findViewById(R.id.soundfontQuickSwitchButton);
            View overflow = root.findViewById(R.id.playerOverflowButton);
            assertTrue(columnsToggle.getRight() <= expand.getLeft() + 1);
            assertTrue(expand.getRight() <= quick.getLeft() + 1);
            assertTrue(quick.getRight() <= overflow.getLeft() + 1);
            assertTrue("stage tab row should stay compact",
                    root.findViewById(R.id.stageSwitcherRow).getHeight()
                            <= Math.round(36f * density) + 1);
            assertTrue(root.findViewById(R.id.modeRoll).getHeight()
                    <= Math.round(33f * density) + 1);
        });
    }

    @Test
    public void portraitOneColumnKeyboardFitsSixteenCompactCardsInMaximizedViewport() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context ctx = orientedContext(
                    InstrumentationRegistry.getInstrumentation().getTargetContext(),
                    Configuration.ORIENTATION_PORTRAIT);
            MidiKeyboardView keyboard = new MidiKeyboardView(ctx, null);
            MidiPartLanes lanes = new MidiPartLanes(keyboard);
            float density = ctx.getResources().getDisplayMetrics().density;
            int width = Math.round(392f * density);
            int viewportHeight = Math.round(730f * density);
            lanes.setViewportHeight(viewportHeight);
            lanes.setGridColumns(1);
            int[] keys = new int[32 * 4];
            for (int i = 0; i < 16; i++) keys[i * 4 + 1] = 1;
            lanes.observeLiveKeys(keys);
            assertEquals(1, lanes.columns(width));
            assertTrue("16 compact cards must fit the maximized viewport",
                    lanes.minHeight(width) <= viewportHeight);
            float gridTop = MASTER_TOP_DP * density;
            float gridHeight = viewportHeight - CHANNEL_CHROME_DP * density;
            float step = lanes.rowStepForGrid(1, 16, gridHeight);
            assertTrue("one-column compact rows stay bounded",
                    step >= 42f * density - 0.1f && step <= 48f * density + 0.1f);
            assertTrue("16th row must remain inside the viewport",
                    gridTop + 15f * step + (step - 3f * density)
                            <= viewportHeight - 4f * density + 1f);
            Bitmap bitmap = Bitmap.createBitmap(width, viewportHeight, Bitmap.Config.ARGB_8888);
            lanes.drawKeyboards(new Canvas(bitmap), width, gridTop,
                    viewportHeight - 4f * density, new int[32 * 4]);
            assertEquals("middle of the grid must belong to the single column card",
                    MidiPartLanes.HIT_CARD, lanes.hitTest(width * 0.75f, gridTop + 10f * density));
            assertEquals("16th card must be present and mapped to channel 16",
                    (15 << 2) | MidiPartLanes.HIT_CARD,
                    lanes.hitTest(width * 0.75f, gridTop + 15f * step + 10f * density));
            float gap = MidiPartLanes.CARD_GAP_DP * density;
            float cardRight = width - gap;
            float soloCenter = cardRight - 4f * density - 9.5f * density;
            float muteCenter = soloCenter - 19f * density - 2.5f * density;
            float buttonY = gridTop + 8f * density;
            assertEquals(MidiPartLanes.HIT_SOLO, lanes.hitTest(soloCenter, buttonY) & 3);
            assertEquals(MidiPartLanes.HIT_MUTE, lanes.hitTest(muteCenter, buttonY) & 3);
            keys[16 * 4 + 1] = 1;
            lanes.observeLiveKeys(keys);
            assertTrue("17th card should scroll beyond the 16-card viewport",
                    lanes.minHeight(width) > viewportHeight);
            lanes.reset();
            java.util.Arrays.fill(keys, 0);
            for (int i = 0; i < 16; i++) keys[i * 4 + 1] = 1;
            lanes.observeLiveKeys(keys);
            int normalViewport = Math.round(515f * density);
            lanes.setViewportHeight(normalViewport);
            float normalStep = lanes.rowStepForGrid(
                    1, 16, normalViewport - CHANNEL_CHROME_DP * density);
            assertEquals("unmaximized one-column keeps readable card height",
                    42f * density, normalStep, 0.1f);
            assertTrue("unmaximized one-column scrolls instead of squashing cards",
                    CHANNEL_CHROME_DP * density + 16f * normalStep > normalViewport);
        });
    }

    @Test
    public void landscapeKeyboardTwoColumnsKeepFourteenAtFullSize() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context ctx = orientedContext(
                    InstrumentationRegistry.getInstrumentation().getTargetContext(),
                    Configuration.ORIENTATION_LANDSCAPE);
            MidiKeyboardView keyboard = new MidiKeyboardView(ctx, null);
            MidiPartLanes lanes = new MidiPartLanes(keyboard);
            float density = ctx.getResources().getDisplayMetrics().density;
            int width = Math.round(392f * density);
            int viewportHeight = Math.round(468f * density);
            lanes.setViewportHeight(viewportHeight);
            int[] keys = new int[32 * 4];
            int idleHeight = lanes.minHeight(width);
            assertTrue("No placeholder wall of unused keyboards", idleHeight < viewportHeight);
            keys[9 * 4 + 1] = 1;
            lanes.observeLiveKeys(keys);
            assertEquals(idleHeight, lanes.minHeight(width));
            for (int i = 0; i < 16; i++) keys[i * 4 + 1] = 1;
            lanes.observeLiveKeys(keys);
            int minHeight = lanes.minHeight(width);
            assertTrue("16 cards should fit without scrolling in two columns",
                    minHeight <= viewportHeight);
            java.util.Arrays.fill(keys, 0);
            lanes.observeLiveKeys(keys);
            assertEquals("Rests must not remove cards", minHeight, lanes.minHeight(width));
            float expectedStep = lanes.rowStepForGrid(
                    2, 8, viewportHeight - CHANNEL_CHROME_DP * density);
            assertTrue("two-column rows stay readable beside the master meter",
                    expectedStep >= 46f * density - 0.1f
                            && expectedStep <= 58f * density + 0.1f);
            assertTrue("master meter plus eight rows fit without scrolling",
                    CHANNEL_CHROME_DP * density + 8f * expectedStep <= viewportHeight + 1f);
            assertSixteenCardsFitAtFullSize(lanes, width, viewportHeight, viewportHeight, density);
            keys[16 * 4 + 1] = 1;
            keys[17 * 4 + 1] = 1;
            lanes.observeLiveKeys(keys);
            lanes.setViewportHeight(Math.round(1800f * density));
            assertEquals(Math.round((CHANNEL_CHROME_DP + 9f * 58f) * density), lanes.minHeight(width));
            lanes.setViewportHeight(viewportHeight);
            assertTrue("18 cards should scroll beyond the two-column viewport",
                    lanes.minHeight(width) > viewportHeight);
            lanes.reset();
            assertEquals(idleHeight, lanes.minHeight(width));
        });
    }

    @Test
    public void portraitMeterTwoColumnsFitsSixteenCardsWithoutMaximize() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context ctx = orientedContext(
                    InstrumentationRegistry.getInstrumentation().getTargetContext(),
                    Configuration.ORIENTATION_PORTRAIT);
            LevelMeterView meter = new LevelMeterView(ctx, null);
            MidiPartLanes lanes = new MidiPartLanes(meter);
            float density = ctx.getResources().getDisplayMetrics().density;
            int width = Math.round(392f * density);
            int viewportHeight = Math.round(540f * density);
            lanes.setViewportHeight(viewportHeight);
            int[] keys = new int[32 * 4];
            for (int i = 0; i < 16; i++) keys[i * 4 + 1] = 1;
            lanes.observeLiveKeys(keys);
            assertEquals(2, lanes.columns(width));
            float gridHeight = viewportHeight - CHANNEL_CHROME_DP * density;
            float step = lanes.rowStepForGrid(2, 8, gridHeight);
            assertEquals(58f * density, step, 0.1f);
            assertTrue("eight meter rows plus the master meter must fit the viewport",
                    CHANNEL_CHROME_DP * density + 8f * step <= viewportHeight + 1f);
            assertTrue(lanes.minHeight(width) <= viewportHeight);
            keys[16 * 4 + 1] = 1;
            keys[17 * 4 + 1] = 1;
            lanes.observeLiveKeys(keys);
            assertTrue("17th and 18th cards should scroll",
                    lanes.minHeight(width) > viewportHeight);
        });
    }

    private static void assertSixteenCardsFitAtFullSize(
            MidiPartLanes lanes, int width, int viewportHeight, int contentHeight, float density) {
        Bitmap bitmap = Bitmap.createBitmap(width, contentHeight, Bitmap.Config.ARGB_8888);

        float gridTop = MASTER_TOP_DP * density;
        lanes.drawKeyboards(new Canvas(bitmap), width, gridTop, contentHeight - 4 * density,
                new int[32 * 4]);
        int cols = 2;
        float gap = MidiPartLanes.CARD_GAP_DP * density;
        float cellW = (width - (cols + 1) * gap) / cols;
        float rowStep = lanes.rowStepForGrid(
                2, 8, viewportHeight - CHANNEL_CHROME_DP * density);
        float cardH = rowStep - 4f * density;
        float visibleGridBottom = gridTop + 8f * rowStep;
        assertTrue("16 cards should fill the viewport",
                visibleGridBottom <= viewportHeight - 4f * density + 1f);

        for (int ch = 0; ch < 16; ch++) {
            int col = ch % cols;
            int row = ch / cols;
            float x = gap + col * (cellW + gap);
            float y = gridTop + row * rowStep;
            assertTrue("card extends past right edge", x + cellW <= width + 1f);
            assertTrue("card extends past viewport", y + cardH <= visibleGridBottom + 1f);

            int scanTop = Math.max(0, Math.round(y + 24f * density));
            int scanBottom = Math.min(contentHeight - 1, Math.round(y + cardH - 8f * density));
            int scanLeft = Math.max(0, Math.round(x + 6f * density));
            int scanRight = Math.min(width - 1, Math.round(x + cellW - 6f * density));
            int bright = 0;
            int sampled = 0;
            int stepY = Math.max(1, (scanBottom - scanTop) / 5);
            int stepX = Math.max(1, (scanRight - scanLeft) / 12);
            for (int py = scanTop; py <= scanBottom; py += stepY) {
                for (int px = scanLeft; px <= scanRight; px += stepX) {
                    int pixel = bitmap.getPixel(px, py);
                    int r = (pixel >> 16) & 255;
                    int g = (pixel >> 8) & 255;
                    int b = pixel & 255;
                    if (r > 150 && g > 150 && b > 150) bright++;
                    sampled++;
                }
            }
            assertTrue("mini keyboard missing in card " + (ch + 1),
                    bright > Math.max(4, sampled / 5));
        }
    }
}
