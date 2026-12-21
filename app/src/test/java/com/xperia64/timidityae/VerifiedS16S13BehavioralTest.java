package com.xperia64.timidityae;

import android.view.KeyEvent;

import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.ObjectSerializer;
import com.xperia64.timidityae.util.SettingsStorage;

import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral verification for S16 (Scenario 1: reload rollback + concurrent transport)
 * and S13 (media keycode & WAV export seek guards).
 */
public class VerifiedS16S13BehavioralTest {

    private MusicService service;
    private SettingsActivityRollbackIntegrationTest.InMemorySharedPreferences prefs;
    private SettingsActivityRollbackIntegrationTest.RecordingReloadHost host;
    private String rawA;
    private String rawB;

    @Before
    public void setUp() throws IOException {
        JNIHandler.state = JNIHandler.PlaybackState.STATE_IDLE;
        JNIHandler.reloadSeekingInProgress = false;
        JNIHandler.preserveLatencySmoothingOnRelease = false;
        JNIHandler.shouldPlayNow = true;
        JNIHandler.currTime = 0;
        JNIHandler.maxTime = 180;
        JNIHandler.mediaBackendFormat = JNIHandler.MediaFormat.FMT_TIMIDITY;
        SettingsStorage.onlyNative = false;
        SettingsStorage.nativeMidi = false;
        SettingsStorage.manualConfig = false;

        prefs = new SettingsActivityRollbackIntegrationTest.InMemorySharedPreferences();
        rawA = ObjectSerializer.serialize(new ArrayList<>(Arrays.asList("/sf/A.sf2", "#/sf/B.sf2")));
        rawB = ObjectSerializer.serialize(new ArrayList<>(Arrays.asList("#/sf/A.sf2", "/sf/B.sf2")));
        prefs.edit()
                .putString(Constants.sett_soundfonts, rawB)
                .putBoolean(Constants.sett_man_config, false)
                .putBoolean(Constants.sett_native_midi, false)
                .apply();

        service = new MusicService();
        host = new SettingsActivityRollbackIntegrationTest.RecordingReloadHost(prefs);
        service.reloadHost = host;
        service.playList = new ArrayList<>(Arrays.asList("/midi/song1.mid", "/midi/song2.mid", "/midi/song3.mid"));
        service.currSongNumber = 0;
        service.realSongNumber = 0;
        service.shuffleMode = 0;
        service.paused = false;
    }

    /**
     * S16-A (Scenario 1): Playing with A -> switch to B (slow) -> Next -> Headset/Bluetooth
     * KEYCODE_MEDIA_PLAY_PAUSE (pause) -> B fails (-1) -> A rollback succeeds (0).
     * Must NOT auto-play on rollback completion, must stay paused on song2, and prefs must be A.
     */
    @Test
    public void s16_scenario1_headsetPlayPauseDuringSlowReloadThenBFailsRollsBackToA_staysPausedOnSong2() {
        service.reloadCoord.onReloadRequest(true, rawA, false, "B.sf2");
        service.reloadCoord.beginReload(true, 22000L, false);

        // User skips to song2 during slow reload B
        service.next();
        assertEquals(1, service.currSongNumber);
        assertEquals(-1L, service.reloadCoord.pendingReloadPositionMs);
        assertTrue(service.reloadCoord.playAfterInit);

        // User presses Bluetooth/headset Play/Pause (routes through handleKeycode) to pause
        service.handleKeycode(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
        assertFalse("Headset PLAY_PAUSE during reload must cancel auto-play", service.reloadCoord.playAfterInit);
        assertTrue("Service paused flag must reflect user pause during reload", service.paused);

        // B fails -> rolls back prefs to A and starts rollback reload
        service.finishEngineReload(-1);
        assertEquals("Prefs must roll back to A", rawA, prefs.getString(Constants.sett_soundfonts, ""));
        assertEquals("Rollback reload must start once", 1, host.reloadStartCount.get());
        assertTrue(service.reloadCoord.reloadRunning);

        // A rollback succeeds -> must NOT auto-play
        service.finishEngineReload(0);
        assertEquals("Rollback completion must NOT auto-play after user paused", 0, host.playAfterReloadCount.get());
        assertFalse(service.reloadCoord.reloadRunning);
        assertEquals("Selected song must remain song2", 1, service.currSongNumber);
        assertEquals("Pending seek position must stay cleared (-1)", -1L, service.reloadCoord.pendingReloadPositionMs);
        assertTrue("Service must remain paused after rollback finishes without playing", service.paused);
    }

    /**
     * S16-B: Mid-song paused reload + headset KEYCODE_MEDIA_PLAY must preserve saved seek position
     * (via resumeOrPlay), not wipe pendingReloadPositionMs via play().
     */
    @Test
    public void s16_headsetMediaPlayDuringReload_preservesPendingSeekPosition() {
        service.reloadCoord.onReloadRequest(true, rawA, false, "B.sf2");
        service.reloadCoord.beginReload(true, 35000L, true);
        service.paused = true;

        service.handleKeycode(KeyEvent.KEYCODE_MEDIA_PLAY);
        assertTrue(service.reloadCoord.playAfterInit);
        assertFalse(service.reloadCoord.pendingReloadPause);
        assertFalse(service.paused);
        assertEquals("KEYCODE_MEDIA_PLAY during reload must preserve 35000ms restore position",
                35000L, service.reloadCoord.pendingReloadPositionMs);
    }

    /**
     * S16-C (Scenario 1 notification toggle variant): A playing -> B slow -> Next ->
     * Notification toggle pause -> B fails -> A rollback succeeds -> service.paused must be true
     * and playback must NOT auto-start.
     */
    @Test
    public void s16_scenario1_notificationTogglePauseThenBFailsRollsBackToA_pausedFlagConsistent() {
        service.reloadCoord.onReloadRequest(true, rawA, false, "B.sf2");
        service.reloadCoord.beginReload(true, 18000L, false);

        service.next();
        service.handlePlayOrPauseToggle();
        assertFalse(service.reloadCoord.playAfterInit);
        assertTrue("Notification pause during reload must set service.paused=true", service.paused);

        service.finishEngineReload(-1);
        assertEquals(rawA, prefs.getString(Constants.sett_soundfonts, ""));
        service.finishEngineReload(0);

        assertEquals(0, host.playAfterReloadCount.get());
        assertEquals(1, service.currSongNumber);
        assertTrue("Service must stay paused after rollback finishes", service.paused);
    }

    /**
     * S13-A: TimidityPlayer seek gate must block seeks while reload is running or WAV export is active.
     */
    @Test
    public void s13_media3SeekGateBlocksDuringReloadAndExport() {
        assertTrue("Active playback with no reload/export allows seek",
                TimidityPlayer.canHandleTimelineSeek(true, false, false));
        assertFalse("Reload running must block Media3 timeline seek",
                TimidityPlayer.canHandleTimelineSeek(true, true, false));
        assertFalse("WAV export active must block Media3 timeline seek",
                TimidityPlayer.canHandleTimelineSeek(true, false, true));
        assertFalse("Inactive engine must block Media3 timeline seek",
                TimidityPlayer.canHandleTimelineSeek(false, false, false));
    }
}
