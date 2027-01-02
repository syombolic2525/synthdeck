/*******************************************************************************
 * Copyright (C) 2027 SynthDeck contributors
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

/**
 * Pure-Java decision policy for prompting before resetting unsaved per-song
 * channel instrument/volume overrides when advancing or switching tracks.
 */
public final class UnsavedMixPromptPolicy {

    public static final int EOF_COUNTDOWN_SECONDS = 5;
    public static final long EOF_COUNTDOWN_MS = EOF_COUNTDOWN_SECONDS * 1000L;
    public static final long SERVICE_EOF_FAILSAFE_MS = 8500L;
    public static final long PREVIOUS_REWIND_THRESHOLD_MS = 3000L;
    public static final long PREVIOUS_DOUBLE_TAP_WINDOW_MS = 1500L;

    public enum EofAction {
        NEXT_TRACK,
        REPEAT_ONE,
        STOP_AT_END;

        public static EofAction fromOrdinal(int ordinal) {
            EofAction[] values = values();
            if (ordinal < 0 || ordinal >= values.length) return STOP_AT_END;
            return values[ordinal];
        }
    }

    private UnsavedMixPromptPolicy() {}

    /**
     * Determines what automatic action occurs when a track reaches natural EOF.
     */
    public static EofAction resolveEofAction(int playlistSize, int currSongNumber, int loopMode) {
        if (playlistSize > 1 && (((currSongNumber + 1 < playlistSize) && loopMode == 0) || loopMode == 1)) {
            return EofAction.NEXT_TRACK;
        }
        if (loopMode == 2) {
            return EofAction.REPEAT_ONE;
        }
        return EofAction.STOP_AT_END;
    }

    /**
     * Returns true when active runtime instrument/volume overrides exist and
     * differ from any saved preset for the current song.
     */
    public static boolean hasUnsavedOverrides(boolean isMidiBackend,
                                              boolean startupPresetsPending,
                                              boolean exportingWav,
                                              int runtimeOverrideCount,
                                              boolean matchesSavedPreset) {
        if (!isMidiBackend || startupPresetsPending || exportingWav) return false;
        if (runtimeOverrideCount <= 0) return false;
        return !matchesSavedPreset;
    }

    /**
     * Returns true when natural EOF should pause before advancing/repeating
     * and show the countdown confirmation dialog.
     *
     * <p>Never blocks background/screen-off/locked playback or end-of-queue
     * stops (which leave overrides intact in memory).</p>
     */
    public static boolean shouldPromptOnEof(boolean settingEnabled,
                                            boolean hasUnsavedOverrides,
                                            boolean activityForeground,
                                            boolean screenInteractiveAndUnlocked,
                                            EofAction eofAction) {
        if (!settingEnabled || !hasUnsavedOverrides) return false;
        if (!activityForeground || !screenInteractiveAndUnlocked) return false;
        return eofAction == EofAction.NEXT_TRACK || eofAction == EofAction.REPEAT_ONE;
    }

    /**
     * Returns true when a manual track-switch action from the UI should show
     * a standard confirmation dialog.
     */
    public static boolean shouldPromptOnManualSwitch(boolean settingEnabled,
                                                     boolean hasUnsavedOverrides) {
        return settingEnabled && hasUnsavedOverrides;
    }

    /**
     * Mirrors {@code MusicService.previous()} rewind vs track-switch decision.
     * Returns true when tapping Previous will switch to the previous track
     * (and thus reset overrides), or false when it will only rewind to 0:00.
     */
    public static boolean willPreviousSwitchTrack(boolean engineActive,
                                                  long enginePositionMs,
                                                  long nowElapsedMs,
                                                  long lastPrevRestartElapsedMs) {
        if (!engineActive) return true;
        boolean recentlyRestarted = lastPrevRestartElapsedMs > 0L
                && (nowElapsedMs - lastPrevRestartElapsedMs) < PREVIOUS_DOUBLE_TAP_WINDOW_MS;
        if (recentlyRestarted) return true;
        return enginePositionMs < PREVIOUS_REWIND_THRESHOLD_MS;
    }
}
