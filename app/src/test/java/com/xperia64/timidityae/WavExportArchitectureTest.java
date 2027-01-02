package com.xperia64.timidityae;

import com.xperia64.timidityae.util.SettingsStorage;
import com.xperia64.timidityae.util.WavWriter;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for the extracted export architecture:
 * - {@link WavOutputController} (extracted from JNIHandler)
 * - {@link WavExportCoordinator} (extracted from MusicService)
 */
public class WavExportArchitectureTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void missingOrTruncatedStageNeverOpensDestination() throws Exception {
        File stage = new File(tmp.getRoot(), "stage.wav");
        AtomicInteger opens = new AtomicInteger();
        byte[] header = WavWriter.wavHeader(false, 48000, 256);
        for (byte[] bytes : new byte[][] { null, new byte[12], new byte[44], Arrays.copyOf(header, 48) }) {
            if (bytes != null) Files.write(stage.toPath(), bytes);
            try {
                WavDocumentCommit.write(stage, mode -> {
                    opens.incrementAndGet();
                    return new ByteArrayOutputStream();
                }, null, tmp.getRoot());
                org.junit.Assert.fail("Incomplete stage accepted");
            } catch (IOException expected) {
                assertEquals(0, opens.get());
            }
        }
    }

    @Test
    public void completeStageSurvivesProviderModeFallbackAndShortFinalBlock() throws Exception {
        File stage = tmp.newFile("complete.wav");
        int length = 65536 + 4;
        byte[] bytes = Arrays.copyOf(WavWriter.wavHeader(false, 48000, length), 44 + length);
        Arrays.fill(bytes, 44, bytes.length, (byte) 0x53);
        Files.write(stage.toPath(), bytes);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        WavDocumentCommit.write(stage, mode -> {
            if ("wt".equals(mode)) throw new IllegalArgumentException("unsupported mode");
            assertEquals("w", mode);
            return output;
        }, null, tmp.getRoot());
        assertArrayEquals(bytes, output.toByteArray());
    }

    private File stagedWave() throws IOException {
        File file = tmp.newFile();
        Files.write(file.toPath(), Arrays.copyOf(WavWriter.wavHeader(false, 48000, 8), 52));
        return file;
    }

    @Test
    public void cannotReplaceAnUnreadableOrEmptyOriginal() throws Exception {
        File dir = tmp.newFolder();
        for (byte[] bytes : new byte[][]{null, new byte[0]}) {
            try {
                WavDocumentCommit.write(stagedWave(), mode -> {
                    throw new AssertionError("Must not truncate an unprotected original");
                }, () -> bytes == null ? null : new ByteArrayInputStream(bytes), dir);
                org.junit.Assert.fail("No backup");
            } catch (IOException expected) {
                assertEquals(0, dir.list().length);
            }
        }
    }

    @Test
    public void aRefusedOverwriteNeverFallsBackToNonTruncatingMode() throws Exception {
        File dir = tmp.newFolder();
        AtomicInteger calls = new AtomicInteger();
        try {
            WavDocumentCommit.write(stagedWave(), mode -> {
                assertEquals("wt", mode);
                calls.incrementAndGet();
                throw new IOException("Read only");
            }, () -> new ByteArrayInputStream(new byte[]{1}), dir);
            org.junit.Assert.fail();
        } catch (IOException expected) {
            assertEquals(1, calls.get());
            assertEquals(0, dir.list().length);
        }
    }

    @Test
    public void openingCanTruncateBeforeThrowingSoKeepAnUnconfirmedOriginal() throws Exception {
        File dir = tmp.newFolder();
        AtomicInteger opens = new AtomicInteger();
        byte[] original = {1, 2, 3};
        try {
            WavDocumentCommit.write(stagedWave(), mode -> {
                opens.incrementAndGet();
                throw new IOException("Open failed after truncation");
            }, () -> new ByteArrayInputStream(opens.get() == 0 ? original : new byte[0]), dir);
            org.junit.Assert.fail();
        } catch (IOException expected) {
            assertEquals(1, opens.get());
            assertEquals(1, dir.list().length);
            assertArrayEquals(original, Files.readAllBytes(dir.listFiles()[0].toPath()));
        }
    }

    @Test
    public void closeFailureRestoresTheOriginalAndReportsTheExportFailure() throws Exception {
        File dir = tmp.newFolder();
        byte[] original = {4, 5, 6, 7};
        ByteArrayOutputStream restored = new ByteArrayOutputStream();
        AtomicInteger calls = new AtomicInteger();
        try {
            WavDocumentCommit.write(stagedWave(), mode -> {
                assertEquals("wt", mode);
                if (calls.incrementAndGet() > 1) return restored;
                return new ByteArrayOutputStream() {
                    @Override public void close() throws IOException { throw new IOException("Disk full"); }
                };
            }, () -> new ByteArrayInputStream(original), dir);
            org.junit.Assert.fail();
        } catch (IOException expected) {
            assertEquals("Disk full", expected.getMessage());
            assertArrayEquals(original, restored.toByteArray());
            assertEquals(0, dir.list().length);
        }
    }

    @Test
    public void silentCorruptionOnRestoreRetainsTheOriginal() throws Exception {
        File dir = tmp.newFolder();
        byte[] original = {1, 2, 3};
        AtomicInteger calls = new AtomicInteger();
        try {
            WavDocumentCommit.write(stagedWave(), mode -> {
                if (calls.incrementAndGet() > 1) return new ByteArrayOutputStream();
                return new ByteArrayOutputStream() {
                    @Override public void close() throws IOException { throw new IOException("Write failed"); }
                };
            }, () -> new ByteArrayInputStream(calls.get() == 0 ? original : new byte[]{1, 2, 4}), dir);
            org.junit.Assert.fail();
        } catch (IOException expected) {
            assertEquals(2, calls.get());
            assertEquals(1, expected.getSuppressed().length);
            assertEquals(1, dir.list().length);
            assertArrayEquals(original, Files.readAllBytes(dir.listFiles()[0].toPath()));
        }
    }

    @Test
    public void disconnectedProviderLeavesPrivateRecoveryCopy() throws Exception {
        File dir = tmp.newFolder();
        byte[] original = {1, 2, 3};
        try {
            WavDocumentCommit.write(stagedWave(), mode -> new java.io.OutputStream() {
                @Override public void write(int b) throws IOException { throw new IOException("Offline"); }
            }, () -> new ByteArrayInputStream(original), dir);
            org.junit.Assert.fail();
        } catch (IOException expected) {
            assertEquals(1, expected.getSuppressed().length);
            assertEquals(1, dir.list().length);
            assertArrayEquals(original, Files.readAllBytes(dir.listFiles()[0].toPath()));
        }
    }

    @Test
    public void replacementDiscardsBackupAfterSuccess() throws Exception {
        File dir = tmp.newFolder();
        File stage = stagedWave();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        WavDocumentCommit.write(stage, mode -> output, () -> new ByteArrayInputStream(new byte[]{1}), dir);
        assertArrayEquals(Files.readAllBytes(stage.toPath()), output.toByteArray());
        assertEquals(0, dir.list().length);
    }

    @Test
    public void wavOutputController_managesLifecycleAndSnapshotAtomically() throws Exception {
        WavOutputController ctrl = new WavOutputController();
        assertFalse(ctrl.isWriting());
        assertNull(ctrl.getPendingSnapshot());

        File dir = tmp.newFolder("ctrl-stage");
        final byte[][] committed = new byte[1][];
        assertTrue(ctrl.setupStaged(dir, false, 48000, false, f -> committed[0] = Files.readAllBytes(f.toPath())));
        assertTrue(ctrl.isWriting());

        ctrl.setPendingSnapshot(new JNIHandler.ExportMixerSnapshot(true, 1L << 1, 1L << 4));
        assertTrue(ctrl.getPendingSnapshot().explicit);

        byte[] pcm = new byte[256];
        Arrays.fill(pcm, (byte) 0x22);
        ctrl.writePcm(pcm, 0, pcm.length);

        WavOutputController.FinishOutcome out = ctrl.finishAndClose(JNIHandler.PlaybackState.STATE_STOPPING, false);
        assertTrue(out.hadWriter);
        assertTrue(out.ok);
        assertFalse(ctrl.isWriting());
        assertNull("Snapshot must be cleared when export finishes", ctrl.getPendingSnapshot());
        assertTrue(WavWriter.isValidWavHeader(committed[0], committed[0].length));
        assertArrayEquals(pcm, Arrays.copyOfRange(committed[0], 44, committed[0].length));
        assertEquals(0, dir.list().length);
    }

    @Test
    public void staleCancellationCannotAbortANewerWriterOrClearItsMixer() throws Exception {
        WavOutputController ctrl = new WavOutputController();
        File dir = tmp.newFolder("stale-cancel");
        AtomicInteger commits = new AtomicInteger();
        assertTrue(ctrl.setupStaged(dir, false, 44100, false, f -> org.junit.Assert.fail()));
        WavWriter first = ctrl.currentWriter();
        assertTrue(ctrl.setupStaged(dir, false, 44100, false, f -> commits.incrementAndGet()));
        ctrl.setPendingSnapshot(new JNIHandler.ExportMixerSnapshot(true, 1L, 0L));
        ctrl.abortIfCurrent(first);
        assertTrue(ctrl.isWriting());
        assertTrue(ctrl.getPendingSnapshot().explicit);
        ctrl.writePcm(new byte[8], 0, 8);
        assertTrue(ctrl.finishAndClose(JNIHandler.PlaybackState.STATE_STOPPING, false).ok);
        assertEquals(1, commits.get());
        assertEquals(0, dir.list().length);
    }

    @Test
    public void wavOutputController_abortClearsWriterAndSnapshotWithoutCommit() throws Exception {
        WavOutputController ctrl = new WavOutputController();
        File dir = tmp.newFolder("ctrl-abort");
        AtomicInteger commits = new AtomicInteger();

        assertTrue(ctrl.setupStaged(dir, false, 44100, true, f -> commits.incrementAndGet()));
        ctrl.setPendingSnapshot(new JNIHandler.ExportMixerSnapshot(true, 0L, 1L));
        ctrl.writePcm(new byte[128], 0, 128);
        ctrl.abort();

        assertFalse(ctrl.isWriting());
        assertNull(ctrl.getPendingSnapshot());
        assertEquals(0, commits.get());
        assertEquals(0, dir.list().length);

        WavOutputController.FinishOutcome noop = ctrl.finishAndClose(JNIHandler.PlaybackState.STATE_IDLE, false);
        assertFalse(noop.hadWriter);
        assertTrue(noop.ok);
    }

    @Test
    public void wavExportCoordinator_tracksActiveUriAndPresetSuffixSelection() throws Exception {
        WavExportCoordinator coord = new WavExportCoordinator();
        assertTrue(coord.matchesStopRequest(null));
        assertFalse(coord.matchesStopRequest("content://example/other.wav"));

        File song = tmp.newFile("demo.mid");
        assertNull(WavExportCoordinator.choosePresetSuffix(song.getAbsolutePath()));

        File tcf = new File(song.getAbsolutePath() + ".def.tcf");
        assertTrue(tcf.createNewFile());
        assertEquals(".def.tcf", WavExportCoordinator.choosePresetSuffix(song.getAbsolutePath()));

        File tzf = new File(song.getAbsolutePath() + ".def.tzf");
        assertTrue(tzf.createNewFile());
        boolean prevCompress = SettingsStorage.compressCfg;
        try {
            SettingsStorage.compressCfg = false;
            assertEquals(".def.tcf", WavExportCoordinator.choosePresetSuffix(song.getAbsolutePath()));
            SettingsStorage.compressCfg = true;
            assertEquals(".def.tzf", WavExportCoordinator.choosePresetSuffix(song.getAbsolutePath()));
        } finally {
            SettingsStorage.compressCfg = prevCompress;
        }
    }

    @Test
    public void wavExportCoordinator_clearIfMatchesDoesNotClobberDifferentOrActiveUri() {
        WavExportCoordinator coord = new WavExportCoordinator();
        assertNull(coord.getActiveExportUri());
        coord.clearIfMatches(null);
        coord.clearIfMatches("content://example/other.wav");
        assertNull(coord.getActiveExportUri());
        coord.notifyInterruptedIfActive(null);
        assertNull(coord.getActiveExportUri());
    }
}
