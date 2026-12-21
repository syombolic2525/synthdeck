package com.xperia64.timidityae;

import com.xperia64.timidityae.util.BatchExportPlan;
import com.xperia64.timidityae.util.WavWriter;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral verification for S26 (Scenario 3):
 * WAV export cancel/abort must NOT overwrite an existing WAV file or leave .tmp garbage,
 * must allow immediate clean re-export, and must emit exact RIFF/data header lengths.
 */
public class VerifiedS26WavExportBehavioralTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @After
    public void tearDown() {
        JNIHandler.abortOutputFile();
    }

    @Test
    public void s26_abortOutputFileDoesNotOverwriteExistingWavAndAllowsCleanRerun() throws Exception {
        File target = new File(tmp.getRoot(), "existing.wav");
        byte[] original = new byte[44 + 128];
        System.arraycopy(WavWriter.wavHeader(false, 44100, 128), 0, original, 0, 44);
        Arrays.fill(original, 44, original.length, (byte) 0x5A);
        try (FileOutputStream fos = new FileOutputStream(target)) {
            fos.write(original);
        }

        // Start a new export targeting the existing path, write partial bytes, then abort
        JNIHandler.rate = 44100;
        assertTrue(JNIHandler.setupOutputFile(target.getAbsolutePath()));
        assertTrue(JNIHandler.isExportingWav());
        byte[] partialPcm = new byte[1024];
        Arrays.fill(partialPcm, (byte) 0x11);
        JNIHandler.shouldPlayNow = true;
        JNIHandler.buffit(partialPcm, partialPcm.length);

        JNIHandler.abortOutputFile();

        assertFalse("Export state must be cleared after abort", JNIHandler.isExportingWav());
        assertFalse("Temporary staging file must be deleted on abort",
                new File(target.getAbsolutePath() + ".tmp").exists());
        assertArrayEquals("Aborted export must NOT overwrite existing WAV file",
                original, readAllBytes(target));

        // Immediate re-run to a fresh target must succeed with exact RIFF/data sizes
        File rerun = new File(tmp.getRoot(), "rerun.wav");
        WavWriter w = new WavWriter();
        assertTrue(w.setupOutputFile(rerun.getAbsolutePath(), false, 48000));
        byte[] pcm = new byte[4096];
        for (int i = 0; i < pcm.length; i += 4) {
            short sample = (short) ((i * 7) % 10000);
            pcm[i] = (byte) (sample & 0xFF);
            pcm[i + 1] = (byte) ((sample >> 8) & 0xFF);
            pcm[i + 2] = pcm[i];
            pcm[i + 3] = pcm[i + 1];
        }
        w.write(pcm, 0, pcm.length);
        w.finishOutput();

        assertFalse("Fresh re-run export must not fail", w.hasFailed());
        assertTrue(w.finishedWriting);
        assertFalse(new File(rerun.getAbsolutePath() + ".tmp").exists());

        byte[] written = readAllBytes(rerun);
        assertEquals("Total WAV bytes must equal 44-byte header + PCM payload", 44 + pcm.length, written.length);
        assertTrue(WavWriter.isValidWavHeader(written, written.length));
        ByteBuffer hdr = ByteBuffer.wrap(written, 0, 44).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(36 + pcm.length, hdr.getInt(4));
        assertEquals(48000, hdr.getInt(24));
        assertEquals(pcm.length, hdr.getInt(40));
    }

    private WavWriter startPartial(File target) throws java.io.IOException {
        WavWriter writer = new WavWriter();
        assertTrue(writer.setupOutputFile(target.getAbsolutePath(), false, 44100));
        writer.write(new byte[128], 0, 128);
        return writer;
    }

    @Test public void playbackThreadDoesNotCommitStoppedOrFailedExportsOverExistingFiles() throws Exception {
        File target = tmp.newFile("old.wav");
        byte[] old = {1, 2, 3, 4};
        java.nio.file.Files.write(target.toPath(), old);
        for (boolean keep : new boolean[]{false, true}) {
            for (JNIHandler.PlaybackState end : new JNIHandler.PlaybackState[]{
                    JNIHandler.PlaybackState.STATE_REQSTOP, JNIHandler.PlaybackState.STATE_ERROR}) {
                WavWriter writer = startPartial(target);
                JNIHandler.finishWavOutput(writer, end, keep);
                assertTrue(writer.finishedWriting);
                assertArrayEquals(old, readAllBytes(target));
                assertEquals(1, tmp.getRoot().list().length);
            }
        }
    }

    @Test public void stoppedNewExportHonorsKeepPartialAndCompletedExportAlwaysCommits() throws Exception {
        File target = new File(tmp.getRoot(), "new.wav");
        assertTrue(JNIHandler.finishWavOutput(startPartial(target), JNIHandler.PlaybackState.STATE_REQSTOP, false));
        assertFalse(target.exists());
        assertTrue(JNIHandler.finishWavOutput(startPartial(target), JNIHandler.PlaybackState.STATE_REQSTOP, true));
        assertTrue(WavWriter.isValidWavHeader(readAllBytes(target), 172));
        assertTrue(JNIHandler.finishWavOutput(startPartial(target), JNIHandler.PlaybackState.STATE_STOPPING, false));
        assertEquals(172, target.length());
    }

    @Test public void stagingNeverTruncatesOrDeletesNeighboringTempFile() throws Exception {
        File target = new File(tmp.getRoot(), "demo.wav");
        File neighbor = tmp.newFile("demo.wav.tmp");
        java.nio.file.Files.write(neighbor.toPath(), new byte[]{42});
        startPartial(target).abortOutput();
        assertTrue(neighbor.exists());
        assertArrayEquals(new byte[]{42}, readAllBytes(neighbor));
        assertEquals(1, tmp.getRoot().list().length);
    }

    @Test
    public void s26_batchExportPlanPreservesExistingWavsOnRepeatedRuns() {
        Set<String> existing = new HashSet<>(Arrays.asList("TrackA.wav", "TrackA-2.wav"));
        List<String> planned = BatchExportPlan.wavNamesFor(
                Arrays.asList("TrackA.mid", "TrackA.kar", "日本語 曲.mid"), existing);
        assertEquals(Arrays.asList("TrackA-3.wav", "TrackA-4.wav", "日本語 曲.wav"), planned);
        assertEquals(Collections.singletonList("track.wav"),
                BatchExportPlan.wavNamesFor(Collections.singletonList("...mid"), Collections.emptySet()));
    }

    private static byte[] readAllBytes(File f) throws Exception {
        byte[] buf = new byte[(int) f.length()];
        try (FileInputStream fis = new FileInputStream(f)) {
            int off = 0;
            while (off < buf.length) {
                int r = fis.read(buf, off, buf.length - off);
                if (r < 0) break;
                off += r;
            }
        }
        return buf;
    }
}
