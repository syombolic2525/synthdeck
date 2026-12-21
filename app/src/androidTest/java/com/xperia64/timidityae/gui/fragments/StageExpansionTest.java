package com.xperia64.timidityae.gui.fragments;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.res.Configuration;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.test.platform.app.InstrumentationRegistry;

import com.xperia64.timidityae.R;
import org.junit.Test;

public class StageExpansionTest {
    @Test public void maximizeAndRestoreWithoutReplacingStage() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            checkLayout(360, 696);
            checkLayout(780, 340);
            checkLayout(1024, 720);
        });
    }

    private static void checkLayout(int w, int h) {
        Context base = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Configuration config = new Configuration(base.getResources().getConfiguration());
        config.orientation = w > h ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
        config.screenWidthDp = w;
        config.screenHeightDp = h;
        config.smallestScreenWidthDp = Math.min(w, h);
        Context ctx = new ContextThemeWrapper(base.createConfigurationContext(config), R.style.Theme_TimidityAE);
        View root = LayoutInflater.from(ctx).inflate(R.layout.player, new FrameLayout(ctx), false);
        float d = ctx.getResources().getDisplayMetrics().density;
        int width = Math.round(d * w), height = Math.round(d * h);
        ViewGroup stage = root.findViewById(R.id.midiContainer);
        View child = new View(ctx);
        stage.addView(child);
        View expand = root.findViewById(R.id.expandStage);
        View quick = root.findViewById(R.id.soundfontQuickSwitchButton);
        View overflow = root.findViewById(R.id.playerOverflowButton);
        View strip = root.findViewById(R.id.stagePlaybackStrip);
        ((TextView) root.findViewById(R.id.stageTitle)).setText("Long MIDI title / a very long filename.mid");
        ((TextView) root.findViewById(R.id.stageTime)).setText("12:34 / 56:78");
        PlayerFragment.applyStageLayout(root, false);
        layout(root, width, height);
        assertTrue(root.getPaddingLeft() <= Math.round(3 * d));
        assertEquals(View.GONE, strip.getVisibility());
        assertTrue(expand.getWidth() > 0 && expand.getRight() <= quick.getLeft());
        assertTrue(quick.getRight() <= overflow.getLeft());
        assertEquals(ctx.getString(R.string.stage_expand), expand.getContentDescription());
        int normalWidth = stage.getWidth(), normalHeight = stage.getHeight();
        int offsetFromEnd = stage.getWidth() - expand.getRight();
        assertTrue(normalWidth > 0 && normalHeight > 0);
        PlayerFragment.applyStageLayout(root, true);
        layout(root, width, height);
        assertSame(child, stage.getChildAt(0));
        assertEquals(View.VISIBLE, strip.getVisibility());
        assertEquals(View.VISIBLE, root.findViewById(R.id.stageSwitcherRow).getVisibility());
        assertEquals(View.VISIBLE, root.findViewById(R.id.stageSwitcherScroll).getVisibility());
        assertEquals(View.VISIBLE, root.findViewById(R.id.modeRoll).getVisibility());
        assertEquals(ctx.getString(R.string.stage_restore), expand.getContentDescription());
        assertEquals(offsetFromEnd, stage.getWidth() - expand.getRight());
        assertTrue(expand.getRight() <= quick.getLeft());
        assertTrue(quick.getRight() <= overflow.getLeft());
        assertTrue(stage.getWidth() * stage.getHeight() > normalWidth * normalHeight);
        assertTrue(stage.getBottom() <= strip.getTop());
        assertTrue(strip.getBottom() <= height);
        assertTrue(strip.getWidth() > width * .9f);
        assertTrue(root.findViewById(R.id.stageTitle).getWidth() > 0);
        PlayerFragment.applyStageLayout(root, false);
        layout(root, width, height);
        assertEquals(ctx.getString(R.string.stage_expand), expand.getContentDescription());
        assertEquals(normalWidth, stage.getWidth());
        assertEquals(normalHeight, stage.getHeight());
        assertEquals(View.GONE, strip.getVisibility());
        assertEquals(View.VISIBLE, root.findViewById(R.id.stageSwitcherRow).getVisibility());
        assertEquals(View.VISIBLE, root.findViewById(R.id.stageSwitcherScroll).getVisibility());
    }

    private static void layout(View root, int width, int height) {
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, width, height);
    }
}
