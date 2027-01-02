package com.xperia64.timidityae;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import com.xperia64.timidityae.gui.TimidityAEWidgetProvider;
import com.xperia64.timidityae.util.Constants;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * JVM regression tests for Wave 2 playback lifecycle and audit fixes:
 * - [F1] Foreground service retention after msrv_fg start and widget stop broadcast gating.
 * - [F4] Startup preset discovery wait gate.
 * - [F20] pendingServiceCommands cap/coalescing and hard-stop Intent extra keys.
 */
public class PlaybackAuditRegressionTest {

    @Test
    public void f1_shouldKeepForegroundAfterStart_dropsBlankOrIdleStarts() {
        assertFalse("Empty queue / no-op start must release FGS",
                MusicService.shouldKeepForegroundAfterStart(false, false, true, false, false, false, false, false));
        assertFalse("Idle unpaused no-op with nothing pending must release FGS",
                MusicService.shouldKeepForegroundAfterStart(false, false, false, false, false, false, false, false));
        assertFalse("Paused active track (e.g. focus denied on resume) must release FGS",
                MusicService.shouldKeepForegroundAfterStart(false, true, true, false, false, false, false, false));
    }

    @Test
    public void f1_shouldKeepForegroundAfterStart_keepsActiveOrStartingPlayback() {
        assertTrue("Active playing track keeps FGS",
                MusicService.shouldKeepForegroundAfterStart(false, true, false, false, false, false, false, false));
        assertTrue("WAV export keeps FGS",
                MusicService.shouldKeepForegroundAfterStart(true, false, true, false, false, false, false, false));
        assertTrue("STATE_LOADING keeps FGS",
                MusicService.shouldKeepForegroundAfterStart(false, false, false, true, false, false, false, false));
        assertTrue("Reload in progress keeps FGS",
                MusicService.shouldKeepForegroundAfterStart(false, false, true, false, true, false, false, false));
        assertTrue("Deferred playAfterInit keeps FGS",
                MusicService.shouldKeepForegroundAfterStart(false, false, true, false, false, true, false, false));
        assertTrue("Pending SAF document load keeps FGS",
                MusicService.shouldKeepForegroundAfterStart(false, false, true, false, false, false, true, false));
        assertTrue("Queued playbackWaiter start keeps FGS",
                MusicService.shouldKeepForegroundAfterStart(false, false, true, false, false, false, false, true));
    }

    @Test
    public void f1_widgetStop_broadcastsOnlyWhenServiceRunning() {
        assertTrue(TimidityAEWidgetProvider.shouldBroadcastStop(true));
        assertFalse(TimidityAEWidgetProvider.shouldBroadcastStop(false));
    }

    @Test
    public void f4_startupPresetGate_waitsUntilLoadingAndPresetCheckFinish() {
        assertTrue(MusicService.shouldWaitForStartupPresets(true, false));
        assertTrue(MusicService.shouldWaitForStartupPresets(false, true));
        assertTrue(MusicService.shouldWaitForStartupPresets(true, true));
        assertFalse(MusicService.shouldWaitForStartupPresets(false, false));
    }

    @Test
    public void f20_pendingServiceCommands_coalescesDuplicatesAndCapsAtMax() {
        assertEquals(32, TimidityActivity.MAX_PENDING_SERVICE_COMMANDS);
        assertTrue(TimidityActivity.isCoalescableCommand(Constants.msrv_cmd_play));
        assertTrue(TimidityActivity.isCoalescableCommand(Constants.msrv_cmd_pause));
        assertTrue(TimidityActivity.isCoalescableCommand(Constants.msrv_cmd_play_or_pause));
        assertTrue(TimidityActivity.isCoalescableCommand(Constants.msrv_cmd_seek));
        assertTrue(TimidityActivity.isCoalescableCommand(Constants.msrv_cmd_loop_mode));
        assertTrue(TimidityActivity.isCoalescableCommand(Constants.msrv_cmd_shuf_mode));
        assertFalse(TimidityActivity.isCoalescableCommand(Constants.msrv_cmd_load_plist_play));
        assertFalse(TimidityActivity.isCoalescableCommand(Constants.msrv_cmd_next));

        // Duplicate coalescable entries keep only the latest occurrence
        List<String> queue = new ArrayList<>();
        TimidityActivity.enqueueCapped(queue, TimidityActivity.MAX_PENDING_SERVICE_COMMANDS, "seek:10",
                e -> e.startsWith("seek:"));
        TimidityActivity.enqueueCapped(queue, TimidityActivity.MAX_PENDING_SERVICE_COMMANDS, "next:1", null);
        TimidityActivity.enqueueCapped(queue, TimidityActivity.MAX_PENDING_SERVICE_COMMANDS, "seek:45",
                e -> e.startsWith("seek:"));
        assertEquals(2, queue.size());
        assertEquals("next:1", queue.get(0));
        assertEquals("seek:45", queue.get(1));

        // Non-coalescable flood caps at MAX_PENDING_SERVICE_COMMANDS by dropping oldest
        queue.clear();
        for (int i = 0; i < TimidityActivity.MAX_PENDING_SERVICE_COMMANDS + 10; i++) {
            TimidityActivity.enqueueCapped(queue, TimidityActivity.MAX_PENDING_SERVICE_COMMANDS, "cmd:" + i, null);
        }
        assertEquals(TimidityActivity.MAX_PENDING_SERVICE_COMMANDS, queue.size());
        assertEquals("cmd:10", queue.get(0));
        assertEquals("cmd:41", queue.get(queue.size() - 1));
    }

    @Test
    public void f20_hardStopExtraKeys_areDistinctNonEmptyConstants() {
        assertFalse(Constants.msrv_hard_stop.isEmpty());
        assertFalse(Constants.ta_hard_stop.isEmpty());
        assertNotEquals(Constants.msrv_hard_stop, Constants.ta_hard_stop);
    }
}
