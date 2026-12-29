package com.xperia64.timidityae;

import com.xperia64.timidityae.util.SettingsStorage;
import com.xperia64.timidityae.util.WavWriter;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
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
}
