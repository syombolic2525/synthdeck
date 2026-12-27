package com.xperia64.timidityae;

import com.xperia64.timidityae.util.SettingsStorage;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Production-path tests through MusicService's real transport entry points
 * (next, previous, pause, pauseIfPlaying, resumeOrPlay, handlePlayOrPauseToggle,
 * finishEngineReload, restoreAfterLoad, pauseWhenReady) with EngineReloadCoordinator
 * as the single source of truth.
 */
public class MusicServiceReloadFlowTest {

    private MusicService service;
    private SettingsActivityRollbackIntegrationTest.RecordingReloadHost host;

    @Before
    public void setUp() {
        JNIHandler.state = JNIHandler.PlaybackState.STATE_IDLE;
        JNIHandler.reloadSeekingInProgress = false;
        JNIHandler.preserveLatencySmoothingOnRelease = false;
        JNIHandler.shouldPlayNow = true;
        JNIHandler.currTime = 0;
        SettingsStorage.onlyNative = false;
        SettingsStorage.nativeMidi = false;

        service = new MusicService();
        host = new SettingsActivityRollbackIntegrationTest.RecordingReloadHost(
                new SettingsActivityRollbackIntegrationTest.InMemorySharedPreferences());
        service.reloadHost = host;
        service.playList = new ArrayList<>(Arrays.asList("/midi/song1.mid", "/midi/song2.mid", "/midi/song3.mid"));
        service.currSongNumber = 0;
        service.realSongNumber = 0;
        service.shuffleMode = 0;
    }

    @Test
    public void duringReload_nextThenUiPause_thenReloadFinishes_doesNotAutoPlayAndManualPlayStartsNewSongAtZero() {
        // Reload started while song1 was playing at 22s
        service.reloadCoord.onReloadRequest(true, "SF_A", false, "SF_B");
        service.reloadCoord.beginReload(true, 22000L, false);
        assertEquals(22000L, service.reloadCoord.pendingReloadPositionMs);

        // User skips to next song (song2) during reload
        service.next();
        assertEquals("currSongNumber must advance to song2", 1, service.currSongNumber);
        assertEquals("Old song seek position must be cleared to -1", -1L, service.reloadCoord.pendingReloadPositionMs);
        assertTrue("next() during reload schedules playAfterInit", service.reloadCoord.playAfterInit);

        // User presses UI pause button during reload
        service.pause();
        assertFalse("UI pause during reload must cancel auto-play", service.reloadCoord.playAfterInit);
        assertFalse(service.reloadCoord.pendingReloadPause);

        // Reload completes -> must NOT auto-play!
        service.finishEngineReload(0);
        assertEquals("Reload completion must NOT start playback after next->pause",
                0, host.playAfterReloadCount.get());
        assertFalse(service.reloadCoord.reloadRunning);
        assertEquals(-1L, service.reloadCoord.pendingReloadPositionMs);
        assertEquals("Selected song must remain song2", 1, service.currSongNumber);

        // Next manual play starts song2 from position 0 (no stale seek carried over)
        JNIHandler.state = JNIHandler.PlaybackState.STATE_UNINIT; // observe next play intent without native JNI
        service.resumeOrPlay();
        assertEquals("Manual play targets song2", 1, service.currSongNumber);
        assertEquals("Manual play starts at position 0 (pendingReloadPositionMs == -1)",
                -1L, service.reloadCoord.pendingReloadPositionMs);
        assertFalse(service.reloadCoord.pendingReloadPause);
        assertTrue(service.reloadCoord.playAfterInit);
    }

    @Test
    public void duringReload_nextThenNotificationToggle_cancelsAutoPlayInsteadOfCallingPlay() {
        // Reload started (JNIHandler.isActive() is false because reloadEngine stopped playback)
        JNIHandler.state = JNIHandler.PlaybackState.STATE_IDLE;
        service.reloadCoord.onReloadRequest(true, "SF_A", false, "SF_B");
        service.reloadCoord.beginReload(true, 18000L, false);

        service.next();
        assertEquals(1, service.currSongNumber);
        assertEquals(-1L, service.reloadCoord.pendingReloadPositionMs);
        assertTrue(service.reloadCoord.playAfterInit);

        // Notification Play/Pause button (msrv_cmd_play_or_pause / KEYCODE_MEDIA_PLAY_PAUSE)
        service.handlePlayOrPauseToggle();
        assertFalse("Notification toggle during reload must pause/cancel auto-play when scheduled to play",
                service.reloadCoord.playAfterInit);

        service.finishEngineReload(0);
        assertEquals("Must NOT auto-play on reload completion", 0, host.playAfterReloadCount.get());
        assertEquals(1, service.currSongNumber);
        assertEquals(-1L, service.reloadCoord.pendingReloadPositionMs);
    }

    @Test
    public void duringReload_nextThenMedia3PauseIfPlaying_doesNotAutoPlayOnPosMinusOne() {
        service.reloadCoord.onReloadRequest(true, "SF_A", false, "SF_B");
        service.reloadCoord.beginReload(true, 30000L, false);

        service.next();
        assertEquals(1, service.currSongNumber);
        assertEquals(-1L, service.reloadCoord.pendingReloadPositionMs);

        // Media3 / AudioFocus pauseIfPlaying()
        service.pauseIfPlaying();
        assertFalse("pauseIfPlaying after next() (pos == -1) must cancel auto-play",
                service.reloadCoord.playAfterInit);

        service.finishEngineReload(0);
        assertEquals("Must NOT auto-play when reload completes", 0, host.playAfterReloadCount.get());
        assertEquals(1, service.currSongNumber);
        assertEquals(-1L, service.reloadCoord.pendingReloadPositionMs);
    }

    @Test
    public void entryPointDifferences_midSongReloadWithoutNext_pauseVsPauseIfPlayingVsToggle() {
        // 1. Media3 pauseIfPlaying() mid-song preserves 15s seek position in paused state
        service.reloadCoord.onReloadRequest(true, "SF_A", false, "SF_B");
        service.reloadCoord.beginReload(true, 15000L, false);
        service.pauseIfPlaying();
        assertTrue("Mid-song pauseIfPlaying keeps playAfterInit to restore paused position",
                service.reloadCoord.playAfterInit);
        assertTrue("Mid-song pauseIfPlaying sets pendingReloadPause=true",
                service.reloadCoord.pendingReloadPause);
        assertEquals(15000L, service.reloadCoord.pendingReloadPositionMs);

        // Notification toggle while paused during reload resumes auto-play
        service.handlePlayOrPauseToggle();
        assertTrue(service.reloadCoord.playAfterInit);
        assertFalse(service.reloadCoord.pendingReloadPause);

        // UI pause() cancels auto-play completely
        service.pause();
        assertFalse(service.reloadCoord.playAfterInit);
        assertFalse(service.reloadCoord.pendingReloadPause);

        service.finishEngineReload(0);
        assertEquals(0, host.playAfterReloadCount.get());
    }

    @Test
    public void staleRestoreAfterLoadAndPauseWhenReady_areIgnoredAfterGenerationAdvances() {
        // Simulate old song generation 1, then user switched to song2 (generation 2)
        long oldGen = service.playGeneration.incrementAndGet();
        long newGen = service.playGeneration.incrementAndGet();
        assertTrue(newGen > oldGen);

        JNIHandler.state = JNIHandler.PlaybackState.STATE_PLAYING;
        JNIHandler.maxTime = 180;
        JNIHandler.readyForSeek = true;
        JNIHandler.currTime = 0;
        JNIHandler.reloadSeekingInProgress = true;
        JNIHandler.shouldPlayNow = false;
        service.paused = false;

        // Stale restoreAfterLoad from old song (position 45s, restorePaused=true) arrives late
        service.restoreAfterLoad(oldGen, 45000L, true, JNIHandler.MediaFormat.FMT_TIMIDITY);
        assertFalse("Stale restoreAfterLoad must clear reloadSeekingInProgress", JNIHandler.reloadSeekingInProgress);
        assertTrue("Stale restoreAfterLoad must restore shouldPlayNow=true", JNIHandler.shouldPlayNow);
        assertFalse("Stale restoreAfterLoad must NOT pause the new song", service.paused);
        assertEquals("Stale restoreAfterLoad must NOT seek the new song", 0, JNIHandler.currTime);

        // Stale pauseWhenReady from old song arrives late
        JNIHandler.shouldPlayNow = false;
        service.pauseWhenReady(oldGen);
        assertTrue("Stale pauseWhenReady must restore shouldPlayNow=true", JNIHandler.shouldPlayNow);
        assertFalse("Stale pauseWhenReady must NOT pause the new song", service.paused);
    }

    @Test
    public void deferredMidiReload_withPreserveReloadState_doesNotClobberPendingRestore() {
        // Simulate deferred reload triggered while non-MIDI played, followed by switchBackendIfNeeded()
        try {
            java.lang.reflect.Field pendingField = MusicService.class.getDeclaredField("pendingMidiEngineReload");
            pendingField.setAccessible(true);
            pendingField.setBoolean(service, true);
            JNIHandler.reloadSeekingInProgress = true;
            service.reloadCoord.pendingReloadPositionMs = 45000L;
            service.reloadCoord.pendingReloadPause = true;

            // Invoke private playInternal(true, 0) using reflection (exact production path)
            java.lang.reflect.Method m = MusicService.class.getDeclaredMethod("playInternal", boolean.class, int.class);
            m.setAccessible(true);
            m.invoke(service, true, 0);

            assertFalse("pendingMidiEngineReload consumed", pendingField.getBoolean(service));
        } catch (Exception e) {
            throw new AssertionError("Failed to invoke playInternal", e);
        }

        assertTrue("reload started", service.reloadCoord.reloadRunning);
        assertEquals("pendingReloadPositionMs must survive deferred reload handoff",
                45000L, service.reloadCoord.pendingReloadPositionMs);
        assertTrue("pendingReloadPause must survive deferred reload handoff",
                service.reloadCoord.pendingReloadPause);
        assertTrue("playAfterInit must stay true", service.reloadCoord.playAfterInit);
    }

    @Test
    public void restoreAfterLoad_computesKeyAndTempoDeltaRelativeToPreset() {
        long gen = service.playGeneration.incrementAndGet();
        JNIHandler.state = JNIHandler.PlaybackState.STATE_PLAYING;
        JNIHandler.mediaBackendFormat = JNIHandler.MediaFormat.FMT_TIMIDITY;
        JNIHandler.maxTime = 180;
        JNIHandler.readyForSeek = true;
        // Simulate startup preset already having applied keyOffset=+2, tempoCount=+4
        JNIHandler.keyOffset = 2;
        JNIHandler.tempoCount = 4;
        try {
            java.lang.reflect.Field kf = MusicService.class.getDeclaredField("pendingReloadKeyOffset");
            java.lang.reflect.Field tf = MusicService.class.getDeclaredField("pendingReloadTempoCount");
            java.lang.reflect.Field pf = MusicService.class.getDeclaredField("pendingReloadPreserveKeyTempo");
            kf.setAccessible(true);
            tf.setAccessible(true);
            pf.setAccessible(true);
            kf.setInt(service, 2);
            tf.setInt(service, 4);
            pf.setBoolean(service, true);

            // Exact match with preset: pass positionMs=0 so seekTo(native) is skipped;
            // no extra controlTimidity call may happen (would throw UnsatisfiedLinkError in JVM!)
            service.restoreAfterLoad(gen, 0L, false, JNIHandler.MediaFormat.FMT_TIMIDITY);

            assertEquals("keyOffset must remain 2 without double-apply", 2, JNIHandler.keyOffset);
            assertEquals("tempoCount must remain 4 without double-apply", 4, JNIHandler.tempoCount);
            assertEquals(0, kf.getInt(service));
            assertEquals(0, tf.getInt(service));
            assertFalse(pf.getBoolean(service));
        } catch (Exception e) {
            throw new AssertionError("Failed key/tempo delta check", e);
        }
    }
}
