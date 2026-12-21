package com.xperia64.timidityae.gui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.xperia64.timidityae.synth.MidiNoteTimeline;
import com.xperia64.timidityae.synth.MidiPartScore;
import com.xperia64.timidityae.util.SettingsStorage;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Method;

public class NeonUxOverhaulTest {

    @Test
    public void spectrumFreqToNoteMapsStandardPitchesAccurately() throws Exception {
        Method freqToNote = SpectrumView.class.getDeclaredMethod("freqToNote", double.class);
        freqToNote.setAccessible(true);
        assertEquals("A4", freqToNote.invoke(null, 440.0));
        assertEquals("C4", freqToNote.invoke(null, 261.63));
        assertEquals("A3", freqToNote.invoke(null, 220.0));
        assertEquals("", freqToNote.invoke(null, 10.0));
    }

    @Test
    public void swipeStageRejectsSlowDragsAndAcceptsBriskFlings() {
        float dp = 3f;
        int widthPx = Math.round(360f * dp);
        float interceptSlopPx = 22f * dp;
        float minFlingVelPx = 50f * dp; // 150px/s -> intercept>=960px/s, commit>=1080px/s

        // Intercept checks: slow drags and >280ms drags must never intercept or pull FFT scrubbing
        assertFalse("slow drag must not intercept", SwipeStageLayout.shouldInterceptSwipe(-90f, 0f, -450f, 0f, 120L, interceptSlopPx, dp, minFlingVelPx));
        assertFalse("elapsed >280ms must not intercept", SwipeStageLayout.shouldInterceptSwipe(-90f, 0f, -1800f, 0f, 320L, interceptSlopPx, dp, minFlingVelPx));
        assertTrue("brisk flick should intercept", SwipeStageLayout.shouldInterceptSwipe(-90f, 5f, -1600f, 100f, 120L, interceptSlopPx, dp, minFlingVelPx));

        // Commit checks
        assertFalse("slow drag must not switch", SwipeStageLayout.shouldCommitSwipe(-360f, -450f, 0f, 180L, widthPx, dp, minFlingVelPx));
        assertFalse("elapsed >420ms must not switch", SwipeStageLayout.shouldCommitSwipe(-360f, -1800f, 0f, 450L, widthPx, dp, minFlingVelPx));
        assertFalse("long crawl stopping before release must not switch", SwipeStageLayout.shouldCommitSwipe(-600f, -60f, 0f, 180L, widthPx, dp, minFlingVelPx));
        assertFalse("short twitchy flick must not switch", SwipeStageLayout.shouldCommitSwipe(-90f, -2700f, 0f, 120L, widthPx, dp, minFlingVelPx));
        assertFalse("direction reversal must not switch", SwipeStageLayout.shouldCommitSwipe(-270f, 1500f, 0f, 180L, widthPx, dp, minFlingVelPx));
        assertFalse("vertical-dominant flick must not switch", SwipeStageLayout.shouldCommitSwipe(-240f, -1200f, -1500f, 180L, widthPx, dp, minFlingVelPx));
        assertTrue("brisk left flick should switch", SwipeStageLayout.shouldCommitSwipe(-240f, -1800f, 150f, 180L, widthPx, dp, minFlingVelPx));
        assertTrue("brisk right flick should switch", SwipeStageLayout.shouldCommitSwipe(240f, 1800f, -120f, 180L, widthPx, dp, minFlingVelPx));
    }

    @Test
    public void lyricsFontSizeBoundsMatchExpectedDefaults() {
        assertEquals(20, SettingsStorage.getLyricsFontSizeSp(null));
        assertEquals(0, SettingsStorage.getExpandedStageMask(null));
    }

    @Test
    public void monotonicPartCursorMatchesBinarySearchAcrossSweep() throws Exception {
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(file);
        int[] track = {
                0, 0xc0, 0,
                10, 0x90, 60, 100,
                25, 0x90, 64, 90,
                30, 0x80, 60, 0,
                40, 0x90, 67, 110,
                20, 0x80, 64, 0,
                50, 0x80, 67, 0
        };
        out.writeBytes("MThd");
        out.writeInt(6);
        out.writeShort(0);
        out.writeShort(1);
        out.writeShort(500); // 1ms per tick
        out.writeBytes("MTrk");
        out.writeInt(track.length + 4);
        for (int b : track) out.writeByte(b);
        out.write(new byte[]{0, -1, 47, 0});

        MidiPartScore score = MidiNoteTimeline.readParts(new ByteArrayInputStream(file.toByteArray()), false);
        MidiPartScore.Part part = score.parts[0];
        int len = part.size();
        int start = 0;
        int end = 240;
        int samples = 72;
        int cursor = part.step(start);
        for (int i = 0; i < samples; i++) {
            int t = start + (int) Math.round((double) (end - start) * i / (samples - 1));
            while (cursor + 1 < len && part.time(cursor + 1) <= t) {
                cursor++;
            }
            int expectedStep = part.step(t);
            assertEquals("cursor mismatch at t=" + t, expectedStep, cursor);
            float level = part.level(cursor, t);
            assertTrue("level out of range: " + level, level >= 0f && level <= 1.001f);
        }
    }
}
