package com.xperia64.timidityae;

import com.xperia64.timidityae.synth.SynthesisEngine;
import com.xperia64.timidityae.util.MusicDocument;
import com.xperia64.timidityae.util.WavSaver;
import com.xperia64.timidityae.util.WavWriter;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Regression tests for the 4.8.1 quality hardening items:
 * - P1-01: SAF WAV export staging & existing-file protection
 * - P1-02: Explicit mixer snapshot (including 0/0) & pre-render mute application without race
 * - P1-04 / P2-02: Bounded document staging & offline-only manifest (no INTERNET permission)
 */
public class Quality481RegressionTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @After
    public void tearDown() throws Exception {
        JNIHandler.abortOutputFile();
        JNIHandler.clearPendingExportMixerSnapshot();
        setFluidEngine(null);
        setChannelMode(2);
        JNIHandler.startupPreset = null;
        JNIHandler.startupMixPreset = null;
        JNIHandler.startupPresetReady = false;
        JNIHandler.reloadSeekingInProgress = false;
        JNIHandler.shouldPlayNow = true;
        JNIHandler.state = JNIHandler.PlaybackState.STATE_IDLE;
    }

    // -------------------------------------------------------------------------
    // P1-01: Staged SAF WAV export protects existing content
    // -------------------------------------------------------------------------

    @Test
    public void stagedSafExport_abortNeverInvokesCommitterOrLeavesTempFile() throws Exception {
        File stagingDir = tmp.newFolder("wav-stage-abort");
        AtomicInteger commits = new AtomicInteger();

        WavWriter w = new WavWriter();
        assertTrue(w.setupStagedOutput(stagingDir, false, 44100, true, file -> commits.incrementAndGet()));
        w.write(new byte[512], 0, 512);
        assertFalse("Existing SAF target must never allow partial overwrite", w.canKeepPartial());

        w.abortOutput();

        assertEquals("Aborted staged export must not touch destination", 0, commits.get());
        assertTrue(w.finishedWriting);
        assertEquals("Staging temp file must be deleted on abort", 0, stagingDir.list().length);
    }

    @Test
    public void stagedSafExport_reqStopNeverOverwritesExistingTargetEvenWhenKeepPartialEnabled() throws Exception {
        File stagingDir = tmp.newFolder("wav-stage-existing");
        AtomicInteger commits = new AtomicInteger();

        WavWriter w = new WavWriter();
        assertTrue(w.setupStagedOutput(stagingDir, false, 44100, true, file -> commits.incrementAndGet()));
        w.write(new byte[256], 0, 256);

        assertTrue(JNIHandler.finishWavOutput(w, JNIHandler.PlaybackState.STATE_REQSTOP, true));
        assertEquals("Existing SAF file must remain untouched on cancel even if keepPartialWav=true", 0, commits.get());
        assertEquals(0, stagingDir.list().length);
    }

    @Test
    public void stagedSafExport_newEmptyTargetHonorsKeepPartialAndFinalizesHeader() throws Exception {
        File stagingDir = tmp.newFolder("wav-stage-new");
        final byte[][] committedBytes = new byte[1][];

        WavWriter w = new WavWriter();
        assertTrue(w.setupStagedOutput(stagingDir, false, 48000, false, file -> {
            committedBytes[0] = Files.readAllBytes(file.toPath());
        }));
        byte[] pcm = makeTestPcm(1024);
        w.write(pcm, 0, pcm.length);
        assertTrue("New empty SAF target may keep partial recording when requested", w.canKeepPartial());

        assertTrue(JNIHandler.finishWavOutput(w, JNIHandler.PlaybackState.STATE_REQSTOP, true));
        assertTrue(w.finishedWriting);
        assertFalse(w.hasFailed());
        assertEquals("Staging directory must be clean after commit", 0, stagingDir.list().length);
        assertEquals(44 + pcm.length, committedBytes[0].length);
        assertTrue(WavWriter.isValidWavHeader(committedBytes[0], committedBytes[0].length));
        assertArrayEquals(pcm, Arrays.copyOfRange(committedBytes[0], 44, committedBytes[0].length));
    }

    @Test
    public void stagedSafExport_completedExportCommitsFinalizedWavAndCleansTemp() throws Exception {
        File stagingDir = tmp.newFolder("wav-stage-ok");
        final byte[][] committedBytes = new byte[1][];
        final AtomicBoolean committerFailed = new AtomicBoolean(false);

        WavWriter w = new WavWriter();
        assertTrue(w.setupStagedOutput(stagingDir, false, 44100, true, file -> {
            if (committerFailed.get()) throw new IOException("SAF write denied");
            committedBytes[0] = Files.readAllBytes(file.toPath());
        }));
        byte[] pcm = makeTestPcm(2048);
        w.write(pcm, 0, pcm.length);

        assertTrue(JNIHandler.finishWavOutput(w, JNIHandler.PlaybackState.STATE_STOPPING, false));
        assertFalse(w.hasFailed());
        assertEquals(0, stagingDir.list().length);
        assertEquals(44 + pcm.length, committedBytes[0].length);
        ByteBuffer hdr = ByteBuffer.wrap(committedBytes[0], 0, 44).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(36 + pcm.length, hdr.getInt(4));
        assertEquals(44100, hdr.getInt(24));
        assertEquals(pcm.length, hdr.getInt(40));

        // Commit failure must report failure and still clean up the temp file
        committerFailed.set(true);
        WavWriter wFail = new WavWriter();
        assertTrue(wFail.setupStagedOutput(stagingDir, false, 44100, true, file -> {
            throw new IOException("SAF write denied");
        }));
        wFail.write(pcm, 0, pcm.length);
        assertFalse(JNIHandler.finishWavOutput(wFail, JNIHandler.PlaybackState.STATE_STOPPING, false));
        assertTrue(wFail.hasFailed());
        assertEquals(0, stagingDir.list().length);
    }

    @Test
    public void wavSaverCancelCleanup_neverDeletesPreexistingOrUnknownSafDocument() {
        assertFalse(WavSaver.shouldDeleteCancelledSafDocument((Boolean) null, false, false));
        assertFalse(WavSaver.shouldDeleteCancelledSafDocument(true, false, false));
        assertFalse(WavSaver.shouldDeleteCancelledSafDocument(true, true, false));
        assertFalse(WavSaver.shouldDeleteCancelledSafDocument(false, true, false));
        assertFalse(WavSaver.shouldDeleteCancelledSafDocument(false, false, true));
        assertTrue("Only a cancelled, incomplete, brand-new placeholder with keepPartial=false may be deleted",
                WavSaver.shouldDeleteCancelledSafDocument(false, false, false));
    }

    // -------------------------------------------------------------------------
    // P1-02: Explicit mixer snapshot (including 0/0) & pre-render PCM flow
    // -------------------------------------------------------------------------

    @Test
    public void explicitZeroSnapshot_overridesMutatedMixerStateBeforeRenderingPcm() throws Exception {
        RecordingEngine fake = new RecordingEngine();
        setFluidEngine(fake);

        // Simulate user muting ch0 and soloing ch2 while save dialog was open
        JNIHandler.restoreChannelMuteSoloMasks(1L << 2, 1L);
        assertTrue(fake.muted[0]);
        assertFalse(fake.muted[2]);

        // Snapshot captured when dialog opened was explicit 0/0 (all channels unmuted)
        File stagingDir = tmp.newFolder("wav-snap-zero");
        final byte[][] outWav = new byte[1][];
        JNIHandler.rate = 44100;
        setChannelMode(2);
        assertTrue(JNIHandler.setupOutputFile(stagingDir, false, file -> outWav[0] = Files.readAllBytes(file.toPath())));
        JNIHandler.setPendingExportMixerSnapshot(new JNIHandler.ExportMixerSnapshot(true, 0L, 0L));
        JNIHandler.state = JNIHandler.PlaybackState.STATE_PLAYING;
        JNIHandler.shouldPlayNow = false;
        JNIHandler.startupPreset = null;
        JNIHandler.startupMixPreset = null;

        // Native readyToRenderSong gate applies snapshot BEFORE allowing first PCM frame
        assertTrue(JNIHandler.readyToRenderSong());
        assertTrue("Gate must open for rendering once snapshot is applied", JNIHandler.shouldPlayNow);
        for (int ch = 0; ch < 16; ch++) {
            assertFalse("Explicit 0/0 snapshot must unmute ch" + ch, fake.muted[ch]);
        }

        // Render PCM that reflects current engine mute state into the staged WAV
        byte[] pcm = fake.renderSynthesizedFrame(512);
        JNIHandler.buffit(pcm, pcm.length);
        assertTrue(JNIHandler.finishWavOutput(getCurrentWavWriter(), JNIHandler.PlaybackState.STATE_STOPPING, false));

        assertTrue(WavWriter.isValidWavHeader(outWav[0], outWav[0].length));
        assertArrayEquals("Final WAV PCM must match unmuted render",
                pcm, Arrays.copyOfRange(outWav[0], 44, outWav[0].length));
    }

    @Test
    public void explicitSoloSnapshot_appliesBeforeFirstPcmAndSurvivesStartupPresetGate() throws Exception {
        RecordingEngine fake = new RecordingEngine();
        setFluidEngine(fake);

        File stagingDir = tmp.newFolder("wav-snap-solo");
        final byte[][] outWav = new byte[1][];
        JNIHandler.rate = 44100;
        setChannelMode(2);
        assertTrue(JNIHandler.setupOutputFile(stagingDir, false, file -> outWav[0] = Files.readAllBytes(file.toPath())));

        // Solo channel 3 only (ch3 unmuted, all other channels muted)
        JNIHandler.setPendingExportMixerSnapshot(new JNIHandler.ExportMixerSnapshot(true, 1L << 3, 0L));
        JNIHandler.state = JNIHandler.PlaybackState.STATE_PLAYING;
        JNIHandler.shouldPlayNow = false;
        JNIHandler.startupPreset = "dummy.def.tcf";

        // With a startup preset present, readyToRenderSong must keep the render gate closed
        assertFalse(JNIHandler.readyToRenderSong());
        assertTrue(JNIHandler.startupPresetReady);
        assertFalse(JNIHandler.shouldPlayNow);

        // Even if a startup preset mutates mixer state while gate is closed, finishPresetStartup re-applies snapshot
        JNIHandler.restoreChannelMuteSoloMasks(0L, 0L);
        assertFalse(fake.muted[0]);

        JNIHandler.finishPresetStartup(true);
        assertTrue(JNIHandler.shouldPlayNow);
        assertTrue("ch0 must be muted under solo ch3", fake.muted[0]);
        assertFalse("ch3 must remain unmuted under solo ch3", fake.muted[3]);

        // Render PCM reflecting solo-only output and verify WAV payload matches
        byte[] pcm = fake.renderSynthesizedFrame(512);
        JNIHandler.buffit(pcm, pcm.length);
        assertTrue(JNIHandler.finishWavOutput(getCurrentWavWriter(), JNIHandler.PlaybackState.STATE_STOPPING, false));

        assertTrue(WavWriter.isValidWavHeader(outWav[0], outWav[0].length));
        byte[] payload = Arrays.copyOfRange(outWav[0], 44, outWav[0].length);
        assertArrayEquals(pcm, payload);
        // Verify ch3 marker byte (0x33) is present and ch0 marker was muted out
        assertEquals((byte) 0x33, payload[0]);

        JNIHandler.abortOutputFile();
        assertNull("Snapshot must be cleared after abort/teardown", JNIHandler.getPendingExportMixerSnapshot());
    }

    @Test
    public void fluidSynthExport_reappliesSnapshotAfterNativePlayerOpenClearsMutes() throws Exception {
        RecordingEngine fake = new RecordingEngine();
        setFluidEngine(fake);

        File stagingDir = tmp.newFolder("wav-fluid-open");
        final byte[][] outWav = new byte[1][];
        JNIHandler.rate = 44100;
        setChannelMode(2);
        assertTrue(JNIHandler.setupOutputFile(stagingDir, false, file -> outWav[0] = Files.readAllBytes(file.toPath())));

        // Solo ch3 with no startup preset (FluidSynth write_new path)
        JNIHandler.setPendingExportMixerSnapshot(new JNIHandler.ExportMixerSnapshot(true, 1L << 3, 0L));
        JNIHandler.state = JNIHandler.PlaybackState.STATE_PLAYING;
        JNIHandler.shouldPlayNow = false;
        JNIHandler.startupPreset = null;
        JNIHandler.startupMixPreset = null;

        // Simulate FluidSynthJNI.nativePlayerOpen() clearing all native channel mutes
        fake.clearChannelMutes();
        assertFalse(fake.muted[0]);
        assertFalse(fake.muted[3]);

        // FluidSynthSynthesisEngine.play() calls onEnginePlayerOpenedBeforeRender() before renderLoop()
        JNIHandler.onEnginePlayerOpenedBeforeRender();
        assertTrue("Gate must open after post-open snapshot application", JNIHandler.shouldPlayNow);
        assertTrue("isReadyToRenderSong must report ready", JNIHandler.isReadyToRenderSong());
        assertTrue("ch0 must be muted after nativePlayerOpen reset", fake.muted[0]);
        assertFalse("ch3 must stay unmuted under solo ch3", fake.muted[3]);

        byte[] pcm = fake.renderSynthesizedFrame(512);
        JNIHandler.buffit(pcm, pcm.length);
        assertTrue(JNIHandler.finishWavOutput(getCurrentWavWriter(), JNIHandler.PlaybackState.STATE_STOPPING, false));

        assertTrue(WavWriter.isValidWavHeader(outWav[0], outWav[0].length));
        byte[] payload = Arrays.copyOfRange(outWav[0], 44, outWav[0].length);
        assertArrayEquals(pcm, payload);
        assertEquals((byte) 0x33, payload[0]);
    }

    // -------------------------------------------------------------------------
    // P1-04 & P2-02: Bounded document staging & offline-only manifest
    // -------------------------------------------------------------------------

    @Test
    public void musicDocumentCopyBounded_enforcesEmptyAndMaxLimit() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] ok = new byte[128];
        Arrays.fill(ok, (byte) 0x2A);
        long copied = MusicDocument.copyBounded(new ByteArrayInputStream(ok), out, 128);
        assertEquals(128L, copied);
        assertArrayEquals(ok, out.toByteArray());

        try {
            MusicDocument.copyBounded(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream(), 128);
            fail("Empty input must throw IOException");
        } catch (IOException expected) {}

        try {
            MusicDocument.copyBounded(new ByteArrayInputStream(new byte[129]), new ByteArrayOutputStream(), 128);
            fail("Oversized input must throw IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("size limit"));
        }
    }

    @Test
    public void appManifest_declaresNoInternetPermissionAndDownloadTaskIsRemoved() throws Exception {
        File manifest = locateProjectFile("app/src/main/AndroidManifest.xml");
        String xml = new String(Files.readAllBytes(manifest.toPath()), StandardCharsets.UTF_8);
        assertFalse("SynthDeck must remain offline-only without INTERNET permission",
                xml.contains("android.permission.INTERNET"));
        File removedTask = new File(manifest.getParentFile(), "java/com/xperia64/timidityae/util/DownloadTask.java");
        assertFalse("Legacy DownloadTask.java must not exist", removedTask.exists());
    }

    private static File locateProjectFile(String relativePath) {
        File f = new File(relativePath);
        if (f.isFile()) return f;
        File parent = new File("..", relativePath);
        if (parent.isFile()) return parent;
        fail("Could not locate " + relativePath + " from " + new File(".").getAbsolutePath());
        return f;
    }

    private static byte[] makeTestPcm(int bytes) {
        byte[] pcm = new byte[bytes];
        for (int i = 0; i < bytes; i += 4) {
            short v = (short) ((i * 13) % 12000);
            pcm[i] = (byte) (v & 0xFF);
            pcm[i + 1] = (byte) ((v >> 8) & 0xFF);
            pcm[i + 2] = pcm[i];
            pcm[i + 3] = pcm[i + 1];
        }
        return pcm;
    }

    private static void setChannelMode(int mode) throws Exception {
        Field f = JNIHandler.class.getDeclaredField("channelMode");
        f.setAccessible(true);
        f.setInt(null, mode);
    }

    private static void setFluidEngine(SynthesisEngine engine) throws Exception {
        Field f = JNIHandler.class.getDeclaredField("fluidEngine");
        f.setAccessible(true);
        f.set(null, engine);
    }

    private static WavWriter getCurrentWavWriter() throws Exception {
        Field f = JNIHandler.class.getDeclaredField("currentWavWriter");
        f.setAccessible(true);
        return (WavWriter) f.get(null);
    }

    private static final class RecordingEngine implements SynthesisEngine {
        final boolean[] muted = new boolean[16];

        byte[] renderSynthesizedFrame(int bytes) {
            byte[] buf = new byte[bytes];
            byte sample = (byte) ((!muted[0] ? 0x11 : 0) | (!muted[3] ? 0x33 : 0));
            Arrays.fill(buf, sample);
            return buf;
        }

        @Override public String id() { return "recording"; }
        @Override public String displayName() { return "RecordingEngine"; }
        @Override public boolean isAvailable() { return true; }
        @Override public boolean supportsLiveMidi() { return false; }
        @Override public boolean supportsSoundFonts() { return true; }
        @Override public int init(String path, String file, int mono, int resamp, int buffer, int rate,
                                  boolean preserveSilence, boolean reloading, boolean freeInsts,
                                  int verbosity, int volume) { return 0; }
        @Override public int play(String songPath) { return 0; }
        @Override public void stop() {}
        @Override public void pause() {}
        @Override public void seekTo(int seconds) {}
        @Override public boolean isActive() { return true; }
        @Override public void setChannelMute(int ch, boolean m) { if (ch >= 0 && ch < muted.length) muted[ch] = m; }
        @Override public void clearChannelMutes() { Arrays.fill(muted, false); }
    }
}
