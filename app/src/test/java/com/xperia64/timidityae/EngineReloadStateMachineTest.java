package com.xperia64.timidityae;

import com.xperia64.timidityae.gui.dialogs.QuickSoundfontPickerDialog;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class EngineReloadStateMachineTest {

    @Test
    public void playingA_switchToB_succeedsAndResumes() {
        EngineReloadCoordinator coord = new EngineReloadCoordinator();
        assertFalse(coord.onReloadRequest(true, "SF_A", false, "SF_B"));
        coord.beginReload(true, 12500L, false);

        EngineReloadCoordinator.FinishResult res = coord.onReloadFinished(0);
        assertEquals(EngineReloadCoordinator.FinishAction.SUCCEEDED, res.action);
        assertTrue(res.shouldPlayAfterInit);
        assertTrue(res.notifySoundfontChanged);
        assertEquals("SF_B", res.targetLabel);
        assertFalse(coord.reloadRunning);
        assertFalse(coord.hasReloadRollback);
        assertEquals(12500L, coord.pendingReloadPositionMs);
        assertFalse(coord.pendingReloadPause);
    }

    @Test
    public void settingsActivity_soundfontOnlyChange_survivesRecreationAndAttachesRollback() {
        assertTrue(SettingsActivity.shouldSendRollbackExtras(true, false, true, "SF_A_SERIALIZED"));
        assertTrue(SettingsActivity.shouldSendRollbackExtras(true, true, false, "SF_A_SERIALIZED"));
        assertFalse(SettingsActivity.shouldSendRollbackExtras(false, false, true, "SF_A_SERIALIZED"));
        assertFalse(SettingsActivity.shouldSendRollbackExtras(true, false, false, "SF_A_SERIALIZED"));
        assertFalse(SettingsActivity.shouldSendRollbackExtras(true, false, true, null));
    }

    @Test
    public void switchToB_fails_rollsBackToA_andSucceeds() {
        EngineReloadCoordinator coord = new EngineReloadCoordinator();
        coord.onReloadRequest(true, "SF_A", false, "SF_B");
        coord.beginReload(true, 8000L, false);

        // B init fails (-1)
        EngineReloadCoordinator.FinishResult failB = coord.onReloadFinished(-1);
        assertEquals(EngineReloadCoordinator.FinishAction.ROLLBACK_AND_RELOAD, failB.action);
        assertEquals("SF_A", failB.rollbackSoundfonts);
        assertFalse(failB.rollbackManualCfg);
        assertEquals("SF_B", failB.targetLabel);
        assertTrue(coord.reloadRunning);
        assertFalse(coord.hasReloadRollback);

        // Rollback reload of A succeeds (0)
        EngineReloadCoordinator.FinishResult okA = coord.onReloadFinished(0);
        assertEquals(EngineReloadCoordinator.FinishAction.SUCCEEDED, okA.action);
        assertTrue(okA.shouldPlayAfterInit);
        assertTrue(okA.notifySoundfontChanged);
        assertFalse(coord.reloadRunning);
        assertNull(coord.reloadRollbackSoundfonts);
    }

    @Test
    public void switchToB_failsAndRollbackA_alsoFails_fallsBackToNativeWithoutLoop() {
        EngineReloadCoordinator coord = new EngineReloadCoordinator();
        coord.onReloadRequest(true, "SF_A", false, "SF_B");
        coord.beginReload(true, 5000L, false);

        EngineReloadCoordinator.FinishResult failB = coord.onReloadFinished(-1);
        assertEquals(EngineReloadCoordinator.FinishAction.ROLLBACK_AND_RELOAD, failB.action);
        assertTrue(coord.reloadRunning);

        // Rollback A also fails (-2) -> must NOT retry again
        EngineReloadCoordinator.FinishResult failA = coord.onReloadFinished(-2);
        assertEquals(EngineReloadCoordinator.FinishAction.FALLBACK_NATIVE_ONLY, failA.action);
        assertFalse(coord.reloadRunning);
        assertFalse(coord.hasReloadRollback);
        assertFalse(failA.shouldPlayAfterInit);
        assertTrue(failA.shouldClearPendingReloadState);
    }

    @Test
    public void switchToC_duringBReload_keepsRollbackTargetA_andRunsC() {
        EngineReloadCoordinator coord = new EngineReloadCoordinator();
        assertFalse(coord.onReloadRequest(true, "SF_A", false, "SF_B"));
        coord.beginReload(true, 4000L, false);

        // While B is reloading, user switches to C (passing B as prev)
        assertTrue(coord.onReloadRequest(true, "SF_B", false, "SF_C"));
        assertTrue(coord.reloadAgain);
        // Rollback target MUST remain A (last known working), not B
        assertEquals("SF_A", coord.reloadRollbackSoundfonts);
        assertEquals("SF_C", coord.reloadTargetLabel);

        // B finishes -> must run C immediately
        EngineReloadCoordinator.FinishResult afterB = coord.onReloadFinished(0);
        assertEquals(EngineReloadCoordinator.FinishAction.RUN_AGAIN, afterB.action);
        assertFalse(coord.reloadAgain);
        assertTrue(coord.reloadRunning);

        // If C fails -> rolls back to A
        EngineReloadCoordinator.FinishResult failC = coord.onReloadFinished(-1);
        assertEquals(EngineReloadCoordinator.FinishAction.ROLLBACK_AND_RELOAD, failC.action);
        assertEquals("SF_A", failC.rollbackSoundfonts);
        assertEquals("SF_C", failC.targetLabel);
    }

    @Test
    public void delayedStopMinus99_rollsBackPrefsToAvoidSettingsAudioMismatch() {
        EngineReloadCoordinator coord = new EngineReloadCoordinator();
        coord.onReloadRequest(true, "SF_A", false, "SF_B");
        coord.beginReload(true, 10000L, false);

        // Simulated playbackWorkerAlive() == true after waitForStop() -> status == -99
        EngineReloadCoordinator.FinishResult res = coord.onReloadFinished(-99);
        assertEquals(EngineReloadCoordinator.FinishAction.ROLLBACK_PREFS_ONLY, res.action);
        assertEquals("SF_A", res.rollbackSoundfonts);
        assertFalse(res.rollbackManualCfg);
        assertTrue(res.notifySoundfontChanged);
        assertFalse(res.shouldPlayAfterInit);
        assertTrue(res.shouldClearPendingReloadState);
        assertFalse(coord.reloadRunning);
        assertFalse(coord.hasReloadRollback);

        // Verify QuickSoundfontPicker list consistency with rolled-back A
        List<String> pickerList = QuickSoundfontPickerDialog.buildSingleActiveList(
                Arrays.asList("#/sf/A.sf2", "/sf/B.sf2"), "/sf/A.sf2");
        assertEquals(Arrays.asList("/sf/A.sf2", "#/sf/B.sf2"), pickerList);
    }

    @Test
    public void pauseAndNextDuringReload_preventUnintendedAutoPlayAndStaleSeek() {
        // Case 1: pause toggle during reload cancels auto-play
        EngineReloadCoordinator coord1 = new EngineReloadCoordinator();
        coord1.onReloadRequest(true, "SF_A", false, "SF_B");
        coord1.beginReload(true, 15000L, false);
        coord1.onPauseToggle();
        EngineReloadCoordinator.FinishResult r1 = coord1.onReloadFinished(0);
        assertEquals(EngineReloadCoordinator.FinishAction.SUCCEEDED, r1.action);
        assertFalse(r1.shouldPlayAfterInit);
        assertTrue(r1.shouldClearPendingReloadState);

        // Case 2: next() during reload clears old song position, keeps playAfterInit
        EngineReloadCoordinator coord2 = new EngineReloadCoordinator();
        coord2.onReloadRequest(true, "SF_A", false, "SF_B");
        coord2.beginReload(true, 22000L, false);
        assertTrue(coord2.onPlayNewSongDuringReload());
        assertEquals(-1L, coord2.pendingReloadPositionMs);
        assertFalse(coord2.pendingReloadPause);

        // Case 3: next() then pauseIfPlaying() during reload -> pos == -1 cancels auto-play completely
        assertTrue(coord2.onPauseIfPlaying());
        assertFalse(coord2.playAfterInit);
        assertFalse(coord2.pendingReloadPause);
        EngineReloadCoordinator.FinishResult r2 = coord2.onReloadFinished(0);
        assertEquals(EngineReloadCoordinator.FinishAction.SUCCEEDED, r2.action);
        assertFalse(r2.shouldPlayAfterInit);
        assertTrue(r2.shouldClearPendingReloadState);

        // Case 4: defensive guard in startPreparedSong still honors reloadPause even when pos == -1
        assertTrue(EngineReloadCoordinator.shouldRestoreReloadState(-1L, true));
    }
}
