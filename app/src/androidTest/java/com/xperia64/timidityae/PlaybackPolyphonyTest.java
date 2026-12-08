package com.xperia64.timidityae;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class PlaybackPolyphonyTest {
    /** A delayed preset reader must not consume even the first block of a short piece. */
    @Test public void presetStartupHoldsTheFirstFrameUntilReady() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File song = File.createTempFile("preset-start-", ".mid", ctx.getCacheDir());
        File sidecar = new File(song.getPath() + ".def.tcf");
        try (ActivityScenario<TimidityActivity> screen = ActivityScenario.launch(TimidityActivity.class)) {
            // Format 0, PPQ 96: piano note at tick zero lasting one second.
            try (DataOutputStream out = new DataOutputStream(new FileOutputStream(song))) {
                out.writeInt(0x4d546864); out.writeInt(6);
                out.writeShort(0); out.writeShort(1); out.writeShort(96);
                byte[] track = {0, (byte)0x90, 60, 100, (byte)0x81, 64, (byte)0x80, 60, 0,
                        0, (byte)0xff, 0x2f, 0};
                out.writeInt(0x4d54726b); out.writeInt(track.length); out.write(track);
            }
            assertTrue(sidecar.createNewFile());
            long deadline = SystemClock.uptimeMillis() + 30000;
            while (JNIHandler.state == JNIHandler.PlaybackState.STATE_UNINIT && SystemClock.uptimeMillis() < deadline)
                SystemClock.sleep(10);
            org.junit.Assume.assumeFalse(JNIHandler.isUsingFluidSynth());
            assertEquals(0, JNIHandler.play(song.getPath(), true, true));
            try {
                while (!JNIHandler.startupPresetReady && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(5);
                assertTrue("native engine reached the first event", JNIHandler.startupPresetReady);
                // Keep the worker waiting longer than the entire note.
                SystemClock.sleep(1200);
                assertTrue(JNIHandler.isActive());
                assertEquals(0, com.xperia64.timidityae.gui.AudioTap.written());
                assertFalse("no silent speculative render", JNIHandler.dataWritten);
                JNIHandler.finishPresetStartup();
                deadline = SystemClock.uptimeMillis() + 5000;
                while (!JNIHandler.dataWritten && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(5);
                assertTrue("first block rendered after release", JNIHandler.dataWritten);
            } finally {
                JNIHandler.stop();
                JNIHandler.waitForStop();
            }
        } finally {
            sidecar.delete();
            song.delete();
        }
    }

    /** A quiet solo followed by six simultaneous sustained string parts, on the real AudioTrack path. */
    @Test public void everyChordPartSurvivesSoloIntro() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File song = File.createTempFile("ensemble-", ".mid", ctx.getCacheDir());
        try (ActivityScenario<TimidityActivity> screen = ActivityScenario.launch(TimidityActivity.class)) {
            ByteArrayOutputStream track = new ByteArrayOutputStream();
            for (int ch = 0; ch < 6; ch++) track.write(new byte[]{0,(byte)(0xc0 + ch),48});
            track.write(new byte[]{0,(byte)0x90,45,88,(byte)0x86,0,(byte)0x80,45,0}); // 4 seconds at 96 PPQ
            for (int bar = 0; bar < 5; bar++) {
                for (int ch = 0; ch < 6; ch++) track.write(new byte[]{0,(byte)(0x90 + ch),(byte)(48+ch*4),84});
                for (int ch = 0; ch < 6; ch++) {
                    if (ch == 0) track.write(0x81);
                    track.write(new byte[]{(byte)(ch == 0 ? 64 : 0),(byte)(0x80 + ch),(byte)(48+ch*4),0});
                }
            }
            track.write(new byte[]{0,(byte)0xff,0x2f,0});
            try (DataOutputStream out = new DataOutputStream(new FileOutputStream(song))) {
                out.writeBytes("MThd"); out.writeInt(6); out.writeShort(0); out.writeShort(1); out.writeShort(96);
                out.writeBytes("MTrk"); out.writeInt(track.size()); track.writeTo(out);
            }
            long deadline = SystemClock.elapsedRealtime() + 40000;
            while (JNIHandler.state == JNIHandler.PlaybackState.STATE_UNINIT && SystemClock.elapsedRealtime() < deadline)
                Thread.sleep(50);
            assertEquals(JNIHandler.PlaybackState.STATE_IDLE, JNIHandler.state);
            int selectedPolyphony = JNIHandler.maxvoice;
            assertEquals(0, JNIHandler.play(song.getPath(), true));
            try {
                int[] voices = new int[32];
                int best = 0, full = 0, observations = 0;
                deadline = SystemClock.elapsedRealtime() + 16000;
                while (SystemClock.elapsedRealtime() < deadline) {
                    long frames = JNIHandler.getAudioTrackPlayedFrames();
                    if (frames >= 48000L * 8) break;
                    if (frames > 48000L * 5) {
                        JNIHandler.getChannelActivity(voices);
                        int parts = 0;
                        for (int i = 0; i < 6; i++) if (voices[i] > 0) parts++;
                        best = Math.max(best, parts);
                        if (parts == 6) full++;
                        observations++;
                    }
                    Thread.sleep(50);
                }
                Log.i("PolyphonyTest", "full=" + full + "/" + observations + " best=" + best + " cap=" + JNIHandler.maxvoice);
                assertTrue("Six chord parts must sound together: " + full + "/" + observations + " best=" + best,
                        observations >= 20 && full * 2 >= observations);
                assertEquals("A healthy AudioTrack must retain the selected polyphony",
                        selectedPolyphony, JNIHandler.maxvoice);
            } finally {
                JNIHandler.stop();
                JNIHandler.waitForStop();
            }
        } finally {
            song.delete();
        }
    }
}
