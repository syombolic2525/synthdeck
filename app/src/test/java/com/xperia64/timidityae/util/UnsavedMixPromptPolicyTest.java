package com.xperia64.timidityae.util;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class UnsavedMixPromptPolicyTest {

    @Test
    public void hasUnsavedOverridesHandlesBackendPendingExportAndMatches() {
        // Non-MIDI backend never prompts
        assertFalse(UnsavedMixPromptPolicy.hasUnsavedOverrides(false, false, false, 2, false));
        // Startup preset still being applied must not false-positive
        assertFalse(UnsavedMixPromptPolicy.hasUnsavedOverrides(true, true, false, 2, false));
        // WAV export never prompts
        assertFalse(UnsavedMixPromptPolicy.hasUnsavedOverrides(true, false, true, 2, false));
        // Zero overrides (including Mute/Solo only or reverted back to default) never prompts
        assertFalse(UnsavedMixPromptPolicy.hasUnsavedOverrides(true, false, false, 0, false));
        // Matching already-saved preset never prompts
        assertFalse(UnsavedMixPromptPolicy.hasUnsavedOverrides(true, false, false, 3, true));
        // Active runtime overrides differing from saved (or with no saved preset) must prompt
        assertTrue(UnsavedMixPromptPolicy.hasUnsavedOverrides(true, false, false, 1, false));
        assertTrue(UnsavedMixPromptPolicy.hasUnsavedOverrides(true, false, false, 4, false));
    }

    @Test
    public void resolveEofActionMatchesMusicServiceLoopSemantics() {
        // Multi-track playlist, loopMode 0 (no loop): advance except on last track
        assertEquals(UnsavedMixPromptPolicy.EofAction.NEXT_TRACK,
                UnsavedMixPromptPolicy.resolveEofAction(3, 0, 0));
        assertEquals(UnsavedMixPromptPolicy.EofAction.NEXT_TRACK,
                UnsavedMixPromptPolicy.resolveEofAction(3, 1, 0));
        assertEquals(UnsavedMixPromptPolicy.EofAction.STOP_AT_END,
                UnsavedMixPromptPolicy.resolveEofAction(3, 2, 0));

        // Multi-track playlist, loopMode 1 (loop all): always NEXT_TRACK
        assertEquals(UnsavedMixPromptPolicy.EofAction.NEXT_TRACK,
                UnsavedMixPromptPolicy.resolveEofAction(3, 2, 1));

        // Single-track playlist, loopMode 0 or 1: STOP_AT_END
        assertEquals(UnsavedMixPromptPolicy.EofAction.STOP_AT_END,
                UnsavedMixPromptPolicy.resolveEofAction(1, 0, 0));
        assertEquals(UnsavedMixPromptPolicy.EofAction.STOP_AT_END,
                UnsavedMixPromptPolicy.resolveEofAction(1, 0, 1));

        // Repeat-one (loopMode 2): REPEAT_ONE for both single and multi-track playlists
        assertEquals(UnsavedMixPromptPolicy.EofAction.REPEAT_ONE,
                UnsavedMixPromptPolicy.resolveEofAction(1, 0, 2));
        assertEquals(UnsavedMixPromptPolicy.EofAction.REPEAT_ONE,
                UnsavedMixPromptPolicy.resolveEofAction(5, 2, 2));
    }

    @Test
    public void shouldPromptOnEofRequiresSettingUnsavedForegroundScreenAndResettingAction() {
        // Happy path: NEXT_TRACK and REPEAT_ONE prompt when foreground & unlocked
        assertTrue(UnsavedMixPromptPolicy.shouldPromptOnEof(
                true, true, true, true, UnsavedMixPromptPolicy.EofAction.NEXT_TRACK));
        assertTrue(UnsavedMixPromptPolicy.shouldPromptOnEof(
                true, true, true, true, UnsavedMixPromptPolicy.EofAction.REPEAT_ONE));

        // STOP_AT_END keeps overrides in memory, so no EOF prompt needed
        assertFalse(UnsavedMixPromptPolicy.shouldPromptOnEof(
                true, true, true, true, UnsavedMixPromptPolicy.EofAction.STOP_AT_END));

        // Disabled in settings -> never prompt
        assertFalse(UnsavedMixPromptPolicy.shouldPromptOnEof(
                false, true, true, true, UnsavedMixPromptPolicy.EofAction.NEXT_TRACK));

        // No unsaved edits -> never prompt
        assertFalse(UnsavedMixPromptPolicy.shouldPromptOnEof(
                true, false, true, true, UnsavedMixPromptPolicy.EofAction.NEXT_TRACK));

        // Backgrounded activity -> never block auto-advance
        assertFalse(UnsavedMixPromptPolicy.shouldPromptOnEof(
                true, true, false, true, UnsavedMixPromptPolicy.EofAction.NEXT_TRACK));

        // Screen off or keyguard locked -> never block auto-advance
        assertFalse(UnsavedMixPromptPolicy.shouldPromptOnEof(
                true, true, true, false, UnsavedMixPromptPolicy.EofAction.NEXT_TRACK));
    }

    @Test
    public void shouldPromptOnManualSwitchHonorsSettingAndUnsavedState() {
        assertTrue(UnsavedMixPromptPolicy.shouldPromptOnManualSwitch(true, true));
        assertFalse(UnsavedMixPromptPolicy.shouldPromptOnManualSwitch(false, true));
        assertFalse(UnsavedMixPromptPolicy.shouldPromptOnManualSwitch(true, false));
        assertFalse(UnsavedMixPromptPolicy.shouldPromptOnManualSwitch(false, false));
    }

    @Test
    public void willPreviousSwitchTrackDistinguishesRewindFromTrackChange() {
        // Inactive playback -> always switches track
        assertTrue(UnsavedMixPromptPolicy.willPreviousSwitchTrack(false, 10_000L, 50_000L, 0L));

        // Active playback < 3s -> switches track
        assertTrue(UnsavedMixPromptPolicy.willPreviousSwitchTrack(true, 0L, 50_000L, 0L));
        assertTrue(UnsavedMixPromptPolicy.willPreviousSwitchTrack(true, 2_999L, 50_000L, 0L));

        // Active playback >= 3s and not recently restarted -> rewinds only (does NOT switch)
        assertFalse(UnsavedMixPromptPolicy.willPreviousSwitchTrack(true, 3_000L, 50_000L, 0L));
        assertFalse(UnsavedMixPromptPolicy.willPreviousSwitchTrack(true, 45_000L, 50_000L, 0L));

        // Double-tap within 1.5s after a rewind -> switches track even if position >= 3s
        assertTrue(UnsavedMixPromptPolicy.willPreviousSwitchTrack(true, 3_500L, 51_000L, 50_000L));
        // After 1.5s window expires -> rewinds again
        assertFalse(UnsavedMixPromptPolicy.willPreviousSwitchTrack(true, 3_500L, 51_500L, 50_000L));
    }

    @Test
    public void eofActionFromOrdinalHandlesOutOfBoundsSafely() {
        assertEquals(UnsavedMixPromptPolicy.EofAction.NEXT_TRACK,
                UnsavedMixPromptPolicy.EofAction.fromOrdinal(0));
        assertEquals(UnsavedMixPromptPolicy.EofAction.REPEAT_ONE,
                UnsavedMixPromptPolicy.EofAction.fromOrdinal(1));
        assertEquals(UnsavedMixPromptPolicy.EofAction.STOP_AT_END,
                UnsavedMixPromptPolicy.EofAction.fromOrdinal(2));
        assertEquals(UnsavedMixPromptPolicy.EofAction.STOP_AT_END,
                UnsavedMixPromptPolicy.EofAction.fromOrdinal(-1));
        assertEquals(UnsavedMixPromptPolicy.EofAction.STOP_AT_END,
                UnsavedMixPromptPolicy.EofAction.fromOrdinal(99));
    }

    @Test
    public void countdownAndFailsafeTimingsAreConsistent() {
        assertEquals(5, UnsavedMixPromptPolicy.EOF_COUNTDOWN_SECONDS);
        assertEquals(5000L, UnsavedMixPromptPolicy.EOF_COUNTDOWN_MS);
        assertTrue("Service failsafe must outlast UI countdown",
                UnsavedMixPromptPolicy.SERVICE_EOF_FAILSAFE_MS > UnsavedMixPromptPolicy.EOF_COUNTDOWN_MS);
    }
}
