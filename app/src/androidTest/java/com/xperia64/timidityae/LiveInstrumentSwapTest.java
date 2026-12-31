package com.xperia64.timidityae;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.preference.PreferenceManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.SystemClock;
import android.util.Log;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.xperia64.timidityae.gui.AudioTap;
import com.xperia64.timidityae.gui.PianoRollView;
import com.xperia64.timidityae.synth.EngineManager;
import com.xperia64.timidityae.synth.MidiNoteTimeline;
import com.xperia64.timidityae.util.Globals;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class LiveInstrumentSwapTest {
    private static final int NOTE = 69;

    static byte[] score(int repeats) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(buffer)) {
            out.writeBytes("MThd");
            out.writeInt(6); out.writeShort(0); out.writeShort(1); out.writeShort(96);
            out.writeBytes("MTrk"); out.writeInt(repeats * 16 + 4);
            for (int i = 0; i < repeats; i++) {
                out.write(new byte[]{0,(byte)0x90,NOTE,110, 0,(byte)0x99,38,110,
                        24,(byte)0x80,NOTE,0, 0,(byte)0x89,38,0});
            }
            out.write(new byte[]{0,(byte)0xff,47,0});
        }
        return buffer.toByteArray();
    }

    @Test public void replaceMelodyAndDrumsDuringPlayback() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        boolean fourFonts = "true".equals(InstrumentationRegistry.getArguments().getString("fourFontSwap"));
        File song = File.createTempFile("swap-score-", ".mid", ctx.getCacheDir());
        File font = File.createTempFile("swap-bank-", ".sf2", ctx.getCacheDir());
        File base = File.createTempFile("base-bank-", ".sf2", ctx.getCacheDir());
        File cfg = File.createTempFile("swap-", ".cfg", ctx.getCacheDir());
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(ctx);
        String previousEngine = prefs.getString(EngineManager.PREF_KEY, null);
        boolean tap = AudioTap.isEnabled(), started = false;
        AudioTap.acquireConsumer();
        try {
            try (InputStream in = ctx.getAssets().open("TimGM6mb.sf2");
                 OutputStream out = new FileOutputStream(font); OutputStream original = new FileOutputStream(base)) {
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) != -1) { out.write(buf,0,n); original.write(buf,0,n); }
            }
            try (OutputStream out = new FileOutputStream(cfg)) {
                out.write(("soundfont \"" + base.getPath() + "\"\n").getBytes(StandardCharsets.UTF_8));
            }
            try (OutputStream out = new FileOutputStream(song)) { out.write(score(320)); }
            File activeCfg = cfg, melody = font, kit = font;
            if (fourFonts) {
                File fixtures = new File(ctx.getExternalFilesDir(null),"swap-regression");
                activeCfg = new File(fixtures,"S23_SC88Pro_4fonts.cfg");
                melody = new File(fixtures,"SGM-V2.01.sf2");
                kit = new File(fixtures,"Standard_Drums_Plus.sf2");
                assertTrue(activeCfg.canRead() && melody.canRead() && kit.canRead());
            }
            prefs.edit().putString(EngineManager.PREF_KEY, EngineManager.ID_TIMIDITY).apply();
            synchronized (JNIHandler.getInitLock()) {
                // Earlier ActivityScenario tests may leave an idle synth with a different cfg.
                if (JNIHandler.state == JNIHandler.PlaybackState.STATE_IDLE) {
                    assertFalse(JNIHandler.playbackWorkerAlive());
                    JNIHandler.unloadLib();
                    JNIHandler.state = JNIHandler.PlaybackState.STATE_UNINIT;
                    JNIHandler.loadLib(Globals.getLibDir(ctx) + "libtimidityplusplus.so");
                }
                assertEquals(0, JNIHandler.init(activeCfg.getParent()+"/",activeCfg.getName(),2,2,384000,48000,true,false,true,0,70));
            }
            assertFalse("Requires the TiMidity++ backend", JNIHandler.isUsingFluidSynth());
            AudioTap.setEnabled(true);
            assertEquals(0, JNIHandler.play(song.getPath(),true));
            started = true;
            float[] pcm = new float[AudioTap.FFT_SIZE];
            awaitAudio(pcm);
            for (int round=0; round<3; round++) {
                assertTrue(JNIHandler.setChannelExternalInstrumentOverride(0,1,melody.getPath(),false,0,48,-1,-1,-1,-1,"Strings","strings"));
                assertTrue(JNIHandler.setChannelExternalDrumKitOverride(9,new int[]{38},new int[]{1},new String[]{kit.getPath()},
                        new int[]{128},new int[]{0},new int[]{38},new int[]{-1},new int[]{-1},new int[]{-1},"Kit","kit"));
                awaitAudio(pcm);
                assertTrue(JNIHandler.setChannelExternalInstrumentOverride(0,1,font.getPath(),false,0,16,-1,-1,-1,-1,"Organ","organ"));
                assertTrue(JNIHandler.setChannelExternalInstrumentOverride(9,1,kit.getPath(),true,128,0,-1,-1,-1,-1,"Kit","bank"));
                awaitAudio(pcm);
                JNIHandler.setChannelProgramOverride(0,0);
                JNIHandler.clearChannelProgramOverride(9);
                awaitAudio(pcm);
                JNIHandler.clearChannelProgramOverride(0);
                awaitAudio(pcm);
            }
            Log.i("LiveSwapTest","3 rounds completed, played frames="+JNIHandler.getPlayedFramesForTimidity());
        } finally {
            if (started) { JNIHandler.stop(); JNIHandler.waitForStop(); }
            AudioTap.releaseConsumer();
            AudioTap.setEnabled(tap);
            song.delete(); font.delete(); base.delete(); cfg.delete();
            assertTrue(prefs.edit().putString(EngineManager.PREF_KEY, previousEngine).commit());
        }
    }

    private static void awaitAudio(float[] pcm) throws InterruptedException {
        long start = JNIHandler.getPlayedFramesForTimidity();
        long until = SystemClock.elapsedRealtime()+12000;
        while (SystemClock.elapsedRealtime()<until) {
            if (JNIHandler.getPlayedFramesForTimidity() >= start+36000 && AudioTap.take(pcm)) {
                for (float sample:pcm) if (Math.abs(sample)>0.0031f) return;
            }
            Thread.sleep(25);
        }
        fail("No audible PCM and playback progress after a live instrument change");
    }

    @Test public void litNotesEndAtTheirOwnOutlineOnBothAxes() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        MidiNoteTimeline notes = MidiNoteTimeline.parse(score(1));
        assertNotNull(notes);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            float d = ctx.getResources().getDisplayMetrics().density;
            int w = Math.round(520*d), h = Math.round(440*d);
            Bitmap frame = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(frame);
            for (boolean vertical : new boolean[]{false,true}) {
                PianoRollView v = new PianoRollView(ctx);
                v.setTimeline(notes); v.layout(0,0,w,h);
                v.setVerticalFalling(vertical);
                float edge = vertical ? h-48*d : 30*d;
                int pitch = vertical ? Math.round(28.5f*w/52) : Math.round(h*(1-(NOTE-21+0.5f)/88));
                int body = Math.round(edge+(vertical?-12:12)*d);
                int outside = Math.round(edge+(vertical?-9:9)*d);
                v.setPlayheadMsImmediate(130); v.draw(canvas); // No notes sounding.
                int background = pixel(frame,vertical,pitch,outside);
                int emptyBody = pixel(frame,vertical,pitch,body);
                int insideKey = Math.round(edge + (vertical ? 12 : -12) * d);
                int idleKey = pixel(frame,vertical,pitch,insideKey);
                v.setPlayheadMsImmediate(1); v.draw(canvas);
                assertNotEquals("Sounding note should remain visible",emptyBody,pixel(frame,vertical,pitch,body));
                // The raised-key style shades the first 10dp. Flat key uniformity is
                // checked in SimpleKeyboardTest; here check that the key lights up.
                assertNotEquals("The active key must differ from its idle face",
                        idleKey, pixel(frame,vertical,pitch,insideKey));
                int noteTip = Math.round(edge + (vertical ? -3 : 3) * d);
                int onset = pixel(frame,vertical,pitch,noteTip);
                v.setPlayheadMsImmediate(84); v.draw(canvas); // Still sounding, past its attack.
                // Compare the distance from white across all components, including cyan/blue notes.
                int held = pixel(frame,vertical,pitch,noteTip);
                assertTrue("White attack must fade on " + (vertical ? "vertical" : "horizontal")
                        + " roll: " + Integer.toHexString(onset) + " -> " + Integer.toHexString(held),
                        distanceToWhite(held) > distanceToWhite(onset) + 24);
                v.setPlayheadMsImmediate(124); v.draw(canvas); // Last millisecond of a 125 ms note.
                assertEquals("Fixed key-edge marker beyond short note",background,pixel(frame,vertical,pitch,outside));
            }
            frame.recycle();
        });
    }

    private static int distanceToWhite(int color) {
        return 3 * 255 - android.graphics.Color.red(color) - android.graphics.Color.green(color)
                - android.graphics.Color.blue(color);
    }

    private static int pixel(Bitmap bitmap, boolean vertical, int pitch, int distance) {
        return vertical ? bitmap.getPixel(pitch,distance) : bitmap.getPixel(distance,pitch);
    }
}
