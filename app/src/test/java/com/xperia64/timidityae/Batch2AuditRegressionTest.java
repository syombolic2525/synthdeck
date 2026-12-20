package com.xperia64.timidityae;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.xperia64.timidityae.util.PlaybackQueueSnapshot;

import org.junit.Test;

import java.util.Collections;

public class Batch2AuditRegressionTest {

    @Test
    public void engineReloadCoordinator_beginReloadWhenIdle_clearsStaleRestoreState() {
        EngineReloadCoordinator coord = new EngineReloadCoordinator();
        coord.beginReload(true, 12_000L, true);
        // Simulate an unexpected idle reload starting with stale fields still populated
        coord.reloadRunning = false;
        coord.beginReload(false, -1L, false);

        assertEquals(-1L, coord.pendingReloadPositionMs);
        assertFalse(coord.pendingReloadPause);
        assertFalse(coord.playAfterInit);
        assertTrue(coord.reloadRunning);
    }

    @Test
    public void engineReloadCoordinator_statusMinus99WithReloadAgain_rollsBackInsteadOfLooping() {
        EngineReloadCoordinator coord = new EngineReloadCoordinator();
        coord.onReloadRequest(true, "A.sf2", false, "B.sf2");
        coord.beginReload(true, 5_000L, false);
        assertTrue(coord.onReloadRequest(true, "B.sf2", false, "C.sf2"));

        EngineReloadCoordinator.FinishResult res = coord.onReloadFinished(-99);
        assertEquals(EngineReloadCoordinator.FinishAction.ROLLBACK_PREFS_ONLY, res.action);
        assertEquals("A.sf2", res.rollbackSoundfonts);
        assertFalse(coord.reloadRunning);
        assertFalse(coord.reloadAgain);
    }

    @Test
    public void playbackQueueSnapshot_saveWithAllFilteredEntries_clearsCache() {
        PlaybackQueueSnapshot.save(null, Collections.singletonList("/valid/song.mid"),
                0, 0, 0, 1, "/valid", "song");
        assertTrue(PlaybackQueueSnapshot.hasSaved(null));

        // Non-empty list whose only entry is filtered out by Globals.isStoredPlaylistEntry
        PlaybackQueueSnapshot.save(null, Collections.singletonList(""),
                0, 0, 0, 1, "/valid", "invalid");
        assertFalse(PlaybackQueueSnapshot.hasSaved(null));
        assertNull(PlaybackQueueSnapshot.load(null));
    }

    @Test
    public void bluetoothStartPauseGuard_exact750MsBoundaryAndTimeReversal() {
        BluetoothStartPauseGuard guard = new BluetoothStartPauseGuard();
        guard.outputStarted(1_000L);
        assertFalse(guard.consume(999L, true, -1, 0, 0L, 0L));
        assertTrue(guard.consume(1_750L, true, -1, 0, 0L, 0L));
        assertFalse(guard.consume(1_750L, true, -1, 0, 0L, 0L));
    }
}
