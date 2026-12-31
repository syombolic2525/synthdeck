package com.xperia64.timidityae;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import androidx.core.content.ContextCompat;
import androidx.preference.PreferenceManager;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.xperia64.timidityae.synth.EngineManager;
import com.xperia64.timidityae.gui.AudioTap;
import com.xperia64.timidityae.util.AppBroadcast;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.SoundfontVault;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Run with fixtureSong in the app's external files directory and fixtureCfg in its granted library. */
@RunWith(AndroidJUnit4.class)
public class ExternalSoundfontRenderTest {
    @Test public void rendersExternalCfgWithAudibleSamples() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Bundle args = InstrumentationRegistry.getArguments();
        String songName = args.getString("fixtureSong");
        String cfgName = args.getString("fixtureCfg");
        Assume.assumeTrue(songName != null && cfgName != null);
        File song = new File(ctx.getExternalFilesDir(null), songName);
        assertTrue(song.canRead());
        String staged = null;
        for (SoundfontVault.Entry entry : SoundfontVault.listLibrary(ctx)) {
            if (cfgName.equals(entry.name)) {
                staged = SoundfontVault.stageCfg(ctx, entry.uri);
                break;
            }
        }
        assertNotNull("missing granted cfg " + cfgName, staged);
        File cfg = File.createTempFile("render-", ".cfg", ctx.getCacheDir());
        File wav = File.createTempFile("render-", ".wav", ctx.getCacheDir());
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(ctx);
        String saved = prefs.getString(EngineManager.PREF_KEY, null);
        try {
            try (FileOutputStream out = new FileOutputStream(cfg)) {
                out.write(("source \"" + staged + "\"\n#extension opt --reverb=3\n#extension opt --chorus=1\n#extension opt --delay=0\n").getBytes(StandardCharsets.UTF_8));
            }
            String engine = args.getString("fixtureEngine", EngineManager.ID_TIMIDITY);
            assertTrue(EngineManager.ID_TIMIDITY.equals(engine) || EngineManager.ID_FLUIDSYNTH.equals(engine));
            prefs.edit().putString(EngineManager.PREF_KEY, engine).apply();
            assertEquals(0, JNIHandler.init(cfg.getParent() + "/", cfg.getName(), 2, 2, 384000, 48000, true, false, true, 0, 70));
            assertEquals(engine, JNIHandler.isUsingFluidSynth() ? EngineManager.ID_FLUIDSYNTH : EngineManager.ID_TIMIDITY);
            String previousSong = args.getString("fixturePreviousSong");
            if (previousSong != null) {
                File previous = new File(ctx.getExternalFilesDir(null), previousSong);
                assertTrue(previous.canRead());
                checkLiveOutput(previous);
            }
            if ("live".equals(args.getString("fixtureOutput"))) {
                checkLiveOutput(song);
                return;
            }
            if ("visual".equals(args.getString("fixtureOutput"))) {
                checkVisualOutput(ctx, song);
                return;
            }
            assertTrue(JNIHandler.setupOutputFile(wav.getPath()));
            assertEquals(0, JNIHandler.play(song.getPath(), true));
            JNIHandler.waitForPlaybackEnd();
            assertEquals(JNIHandler.PlaybackState.STATE_IDLE, JNIHandler.state);
            long frames = (wav.length() - 44) / 4;
            int peak = 0;
            long aboveNoise = 0;
            try (RandomAccessFile in = new RandomAccessFile(wav, "r")) {
                in.seek(44);
                byte[] data = new byte[65536];
                int n;
                while ((n = in.read(data)) > 0) {
                    for (int i = 0; i + 1 < n; i += 2) {
                        int sample = (data[i + 1] << 8) | (data[i] & 255);
                        if (Math.abs(sample) > 100) aboveNoise++;
                        peak = Math.max(peak, Math.abs(sample));
                    }
                }
            }
            Log.i("FixtureRender", songName + " frames=" + frames + " peak=" + peak + " samplesAbove100=" + aboveNoise);
            assertTrue("short render: " + frames, frames >= Integer.parseInt(args.getString("minFrames", "48000")));
            assertTrue("silent render", aboveNoise > 1000);
        } finally {
            cfg.delete();
            wav.delete();
            // A single-test instrumentation session may exit before an asynchronous apply is durable.
            assertTrue(prefs.edit().putString(EngineManager.PREF_KEY, saved).commit());
        }
    }

    /** Opt-in device smoke through the normal activity initialization, preserving the listener's library and queue. */
    @Test public void playsNotesWithInstalledSoundfontSettings() throws Exception {
        Assume.assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("useInstalledCfg")));
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File song = File.createTempFile("device-audio-", ".mid", ctx.getCacheDir());
        try {
            // Repeated notes also exercise percussive patches that decay to silence on a held key.
            try (DataOutputStream out = new DataOutputStream(new FileOutputStream(song))) {
                out.write(new byte[]{'M','T','h','d',0,0,0,6,0,0,0,1,0,96,'M','T','r','k'});
                int notes = 96;
                out.writeInt(notes * 8 + 4);
                for (int i = 0; i < notes; i++) {
                    int key = 60 + (i % 8);
                    out.write(new byte[]{0,(byte)0x90,(byte)key,110,96,(byte)0x80,(byte)key,0});
                }
                out.write(new byte[]{0,(byte)0xff,0x2f,0});
            }
            try (androidx.test.core.app.ActivityScenario<TimidityActivity> screen =
                         androidx.test.core.app.ActivityScenario.launch(TimidityActivity.class)) {
                long deadline = SystemClock.elapsedRealtime() + 120000;
                while (JNIHandler.state == JNIHandler.PlaybackState.STATE_UNINIT && SystemClock.elapsedRealtime() < deadline)
                    Thread.sleep(100);
                assertEquals("configured engine did not initialize", JNIHandler.PlaybackState.STATE_IDLE, JNIHandler.state);
                Log.i("FixtureRender", "installed engine=" + (JNIHandler.isUsingFluidSynth() ? "fluidsynth" : "timidity"));
                checkLiveOutput(song);
            }
        } finally {
            song.delete();
        }
    }

    /** Exercise the same content-URI service command as the single-song document picker. */
    @Test public void singleExportProducesPlayableWaveAtContentUri() throws Exception {
        verifySingleExport(false);
    }

    @Test public void singleExportReplacesALongerDocumentWithoutLeavingATail() throws Exception {
        verifySingleExport(true);
    }

    private void verifySingleExport(boolean replacing) throws Exception {
        Assume.assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("checkSingleExport")));
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        android.content.ContentResolver resolver = ctx.getContentResolver();
        android.content.ContentValues values = new android.content.ContentValues();
        values.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "synthdeck-test-" + System.nanoTime() + ".wav");
        values.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "audio/wav");
        android.net.Uri uri = resolver.insert(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values);
        assertNotNull(uri);
        File song = File.createTempFile("wave-service-", ".mid", ctx.getCacheDir());
        try (androidx.test.core.app.ActivityScenario<TimidityActivity> screen =
                     androidx.test.core.app.ActivityScenario.launch(TimidityActivity.class)) {
            // Force MediaStore to materialize an empty or deliberately longer destination.
            try (OutputStream initial = resolver.openOutputStream(uri, "wt")) {
                assertNotNull(initial);
                if (replacing) initial.write(new byte[2 * 1024 * 1024]);
            }
            assertEquals(replacing, com.xperia64.timidityae.util.WavSaver.hasDocumentContent(ctx, uri));
            try (FileOutputStream out = new FileOutputStream(song)) {
                out.write(new byte[]{'M','T','h','d',0,0,0,6,0,0,0,1,0,96,
                    'M','T','r','k',0,0,0,13,0,(byte)0x90,60,100,
                    (byte)0x83,0,(byte)0x80,60,0,0,(byte)0xff,0x2f,0});
            }
            long deadline = SystemClock.elapsedRealtime() + 90000;
            while (JNIHandler.state == JNIHandler.PlaybackState.STATE_UNINIT && SystemClock.elapsedRealtime() < deadline)
                Thread.sleep(100);
            assertEquals(JNIHandler.PlaybackState.STATE_IDLE, JNIHandler.state);
            Intent request = new Intent(Constants.msrv_rec);
            request.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_write_new);
            request.putExtra(Constants.msrv_infile, song.getPath());
            request.putExtra(Constants.msrv_outuri, uri.toString());
            ArrayBlockingQueue<Boolean> results = new ArrayBlockingQueue<>(1);
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (intent.getIntExtra(Constants.ta_cmd, -1) == Constants.ta_cmd_special_notification_finished
                            && uri.toString().equals(intent.getStringExtra(Constants.msrv_outuri))) {
                        results.offer(!intent.getBooleanExtra("exportError", false));
                    }
                }
            };
            ContextCompat.registerReceiver(ctx, receiver, new IntentFilter(Constants.ta_rec),
                    ContextCompat.RECEIVER_NOT_EXPORTED);
            try {
                AppBroadcast.send(ctx, request);
                assertEquals("Missing or failed export completion", Boolean.TRUE, results.poll(90, TimeUnit.SECONDS));
            } finally {
                ctx.unregisterReceiver(receiver);
            }
            byte[] header = new byte[44];
            try (DataInputStream data = new DataInputStream(resolver.openInputStream(uri))) {
                data.readFully(header);
            }
            assertEquals("RIFF", new String(header, 0, 4, StandardCharsets.US_ASCII));
            assertEquals("WAVE", new String(header, 8, 4, StandardCharsets.US_ASCII));
            long dataSize = java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(40);
            assertTrue("WAV data chunk was never finalized", dataSize > 48000);
            try (android.os.ParcelFileDescriptor fd = resolver.openFileDescriptor(uri, "r")) {
                assertEquals(dataSize + 44, fd.getStatSize());
            }
            Log.i("FixtureRender", "single export verified replacing=" + replacing + " dataBytes=" + dataSize);
        } finally {
            resolver.delete(uri, null, null);
            song.delete();
        }
    }

    private static void checkVisualOutput(Context context, File song) throws Exception {
        android.app.Instrumentation runner = InstrumentationRegistry.getInstrumentation();
        com.xperia64.timidityae.gui.PlaybackAnalysisView[] panels = new com.xperia64.timidityae.gui.PlaybackAnalysisView[2];
        android.graphics.Bitmap[] images = new android.graphics.Bitmap[2];
        runner.runOnMainSync(() -> {
            Context themed = new android.view.ContextThemeWrapper(context, R.style.Theme_TimidityAE);
            panels[0] = new com.xperia64.timidityae.gui.SpectrumView(themed, null);
            panels[1] = new com.xperia64.timidityae.gui.LevelMeterView(themed, null);
            for (int i=0;i<panels.length;i++) {
                panels[i].layout(0,0,900,720);
                panels[i].setRunning(true);
                images[i]=android.graphics.Bitmap.createBitmap(900,720,android.graphics.Bitmap.Config.ARGB_8888);
            }
        });
        try {
            assertEquals(0, JNIHandler.play(song.getPath(), true));
            long deadline = SystemClock.elapsedRealtime()+100000;
            int best=0;
            while (SystemClock.elapsedRealtime()<deadline && best < 600) {
                runner.runOnMainSync(() -> {
                    for (int i=0;i<panels.length;i++) panels[i].draw(new android.graphics.Canvas(images[i]));
                });
                if (JNIHandler.getAudioTrackPlayedFrames()>190000) {
                    int spectrum=0, meter=0, parts=0;
                    for(int y=80;y<700;y+=4)for(int x=85;x<850;x+=4){
                        int pixel=images[0].getPixel(x,y);
                        if(android.graphics.Color.green(pixel)>100 && android.graphics.Color.red(pixel)<180) spectrum++;
                        if(images[1].getPixel(x,y)==0xff50cbb0) meter++;
                        int lane=images[1].getPixel(x,y);
                        if (lane==0xff64d9bd || lane==0xff79afeb || lane==0xffbba4e5
                            || lane==0xffe9a485 || lane==0xffedb36d) parts++;
                    }
                    int score=Math.min(Math.min(spectrum,meter),parts);
                    if(score>best) {
                        best=score;
                        for(int i=0;i<panels.length;i++)try(FileOutputStream out=new FileOutputStream(new File(context.getCacheDir(),"visual-"+i+".png"))){
                            images[i].compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);
                        }
                    }
                }
                Thread.sleep(30);
            }
            assertTrue("expected spectrum, stereo output and active part lanes, matched pixels="+best,best>=100);
        } finally {
            runner.runOnMainSync(() -> { for (com.xperia64.timidityae.gui.PlaybackAnalysisView p:panels) p.setRunning(false); });
            JNIHandler.stop(); JNIHandler.waitForStop();
        }
    }

    private static void checkLiveOutput(File song) throws Exception {
        boolean wasEnabled = AudioTap.isEnabled();
        AudioTap.setEnabled(false);
        AudioTap.setEnabled(true);
        AudioTap.acquireConsumer();
        float[] pcm = new float[AudioTap.FFT_SIZE];
        float peak = 0;
        int audibleBlocks = 0;
        long played = 0;
        try {
            assertEquals(0, JNIHandler.play(song.getPath(), true));
            long deadline = SystemClock.elapsedRealtime() + 45000;
            while (SystemClock.elapsedRealtime() < deadline) {
                if (AudioTap.take(pcm)) {
                    float blockPeak = 0;
                    for (float value : pcm) blockPeak = Math.max(blockPeak, Math.abs(value));
                    if (blockPeak > 0.0031f) audibleBlocks++;
                    peak = Math.max(peak, blockPeak);
                }
                played = Math.max(played, JNIHandler.getPlayedFramesForTimidity());
                if (audibleBlocks >= 8 && played >= 240000) break;
                Thread.sleep(25);
            }
            Log.i("FixtureRender", song.getName() + " live framesPlayed=" + played
                    + " peak=" + Math.round(peak * 32768f) + " audibleBlocks=" + audibleBlocks);
            assertTrue("AudioTrack did not advance", played >= 240000);
            assertTrue("live output at noise floor", audibleBlocks >= 8);
        } finally {
            JNIHandler.stop();
            JNIHandler.waitForStop();
            AudioTap.releaseConsumer();
            AudioTap.setEnabled(wasEnabled);
        }
    }
}
