package com.xperia64.timidityae.gui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;

import androidx.test.platform.app.InstrumentationRegistry;

import com.xperia64.timidityae.synth.MidiNoteTimeline;

import org.junit.Test;

import static org.junit.Assert.*;

public class GlideRibbonTest {
    private static final int W = 1040, H = 1056;

    private static MidiNoteTimeline phrase(boolean glide, int target, int gapTicks) {
        return MidiNoteTimeline.parse(new byte[]{
                'M','T','h','d', 0,0,0,6, 0,0, 0,1, 0,96,
                'M','T','r','k', 0,0,0,24,
                0,(byte)0xb0,65,(byte)(glide ? 127 : 0),
                0,(byte)0x90,60,100, 96,(byte)0x80,60,0,
                (byte)gapTicks,(byte)0x90,(byte)target,100, 96,(byte)0x80,(byte)target,0,
                0,(byte)0xff,47,0});
    }

    @Test public void ribbonConnectsNotesWithoutGapsAndLeavesKeysUntouched() {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            PianoRollView view = new PianoRollView(ctx);
            view.layout(0, 0, W, H);
            Bitmap plain = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
            Bitmap ribbon = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
            for (boolean vertical : new boolean[]{false, true}) {
                view.setVerticalFalling(vertical);
                for (int target : new int[]{61, 72, 48}) {
                    int gap = target == 61 ? 3 : 24;
                    view.setTimeline(phrase(false, target, gap));
                    view.draw(new Canvas(plain));
                    MidiNoteTimeline notes = phrase(true, target, gap);
                    assertEquals(60, notes.glideFromNote[1]);
                    view.setTimeline(notes);
                    view.draw(new Canvas(ribbon));
                    float density = ctx.getResources().getDisplayMetrics().density;
                    float origin = vertical ? H - Math.min(H * 0.20f, 48f * density)
                            : Math.min(W * 0.125f, 30f * density);
                    float rate = (vertical ? -origin : W - origin) / view.getLookaheadMs();
                    int a = Math.round(origin + notes.glideFromMs[1] * rate);
                    int b = Math.round(origin + notes.startMs[1] * rate);
                    assertTrue(Math.abs(b - a) >= 3);
                    for (int t = Math.min(a, b) + 1; t < Math.max(a, b) - 1; t++) {
                        int pixels = 0;
                        for (int p = 0; p < (vertical ? W : H); p++) {
                            int x = vertical ? p : t, y = vertical ? t : p;
                            if (plain.getPixel(x, y) != ribbon.getPixel(x, y)) pixels++;
                        }
                        assertTrue("gap at " + t + " target=" + target + " vertical=" + vertical, pixels >= 2);
                    }
                    int top = vertical ? (int) origin + 2 : 0;
                    int width = vertical ? W : (int) origin - 2;
                    assertTrue(Bitmap.createBitmap(plain, 0, top, width, H - top)
                            .sameAs(Bitmap.createBitmap(ribbon, 0, top, width, H - top)));
                }
            }
        });
    }
}
