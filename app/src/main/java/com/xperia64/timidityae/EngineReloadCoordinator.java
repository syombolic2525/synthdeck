package com.xperia64.timidityae;

/**
 * Coordinates engine reload requests, rollback state, and concurrent playback actions
 * for {@link MusicService}. Package-private so unit tests exercise the exact production
 * state transitions without duplicating conditions.
 */
final class EngineReloadCoordinator {
    enum FinishAction {
        RUN_AGAIN,
        ROLLBACK_AND_RELOAD,
        ROLLBACK_PREFS_ONLY,
        FALLBACK_NATIVE_ONLY,
        SUCCEEDED,
        SKIPPED
    }

    static final class FinishResult {
        final FinishAction action;
        final String rollbackSoundfonts;
        final boolean rollbackManualCfg;
        final String targetLabel;
        final boolean shouldPlayAfterInit;
        final boolean shouldClearPendingReloadState;
        final boolean notifySoundfontChanged;

        FinishResult(FinishAction action, String rollbackSoundfonts, boolean rollbackManualCfg,
                     String targetLabel, boolean shouldPlayAfterInit,
                     boolean shouldClearPendingReloadState, boolean notifySoundfontChanged) {
            this.action = action;
            this.rollbackSoundfonts = rollbackSoundfonts;
            this.rollbackManualCfg = rollbackManualCfg;
            this.targetLabel = targetLabel;
            this.shouldPlayAfterInit = shouldPlayAfterInit;
            this.shouldClearPendingReloadState = shouldClearPendingReloadState;
            this.notifySoundfontChanged = notifySoundfontChanged;
        }
    }

    boolean reloadRunning = false;
    boolean reloadAgain = false;
    boolean playAfterInit = false;
    boolean pendingReloadPause = false;
    long pendingReloadPositionMs = -1L;

    boolean hasReloadRollback = false;
    String reloadRollbackSoundfonts = null;
    boolean reloadRollbackManualCfg = false;
    String reloadTargetLabel = null;

    /**
     * Records rollback metadata from an incoming reload request.
     * Preserves the original working soundfont when a second reload arrives while
     * a previous reload is still in progress (A -> B -> C keeps rollback target A).
     *
     * @return true if a reload is already running and the request was coalesced via {@code reloadAgain}
     */
    boolean onReloadRequest(boolean hasPrevSoundfonts, String prevSoundfonts,
                            boolean prevManualCfg, String targetLabel) {
        if (!hasReloadRollback && hasPrevSoundfonts) {
            reloadRollbackSoundfonts = prevSoundfonts;
            reloadRollbackManualCfg = prevManualCfg;
            hasReloadRollback = true;
        }
        if (targetLabel != null && !targetLabel.isEmpty()) {
            reloadTargetLabel = targetLabel;
        }
        if (reloadRunning) {
            reloadAgain = true;
            return true;
        }
        return false;
    }

    void beginReload(boolean wasActive, long capturedPositionMs, boolean keepPaused) {
        if (wasActive) {
            pendingReloadPositionMs = capturedPositionMs;
            pendingReloadPause = keepPaused;
            playAfterInit = true;
        } else {
            pendingReloadPositionMs = -1L;
            pendingReloadPause = false;
            playAfterInit = false;
        }
        reloadRunning = true;
    }

    /** Clears pending restore position/pause state when starting a fresh song or stopping. */
    void clearPendingPlaybackRestore() {
        pendingReloadPositionMs = -1L;
        pendingReloadPause = false;
    }

    /** Consumes and clears the target label when a MIDI reload is deferred while non-MIDI plays. */
    String consumeDeferredTargetLabel() {
        String label = reloadTargetLabel;
        hasReloadRollback = false;
        reloadRollbackSoundfonts = null;
        reloadTargetLabel = null;
        return label;
    }

    /**
     * Returns true when a toggle button (notification play/pause or MEDIA_PLAY_PAUSE)
     * during an active reload should pause/cancel auto-play rather than resume.
     */
    boolean shouldPauseOnToggleDuringReload() {
        return reloadRunning && playAfterInit && !pendingReloadPause;
    }

    /**
     * Handles explicit pause toggle during or outside reload.
     * @return true if handled while reload is running (caller should not touch idle engine)
     */
    boolean onPauseToggle() {
        playAfterInit = false;
        if (reloadRunning) {
            pendingReloadPause = false;
            return true;
        }
        return false;
    }

    /**
     * Handles idempotent pause during reload.
     * When a mid-song position is pending ({@code pendingReloadPositionMs >= 0}), preserves the
     * seek position in paused state; when a new song was selected during reload ({@code pos == -1}),
     * cancels auto-play completely so reload completion never starts audio prematurely.
     *
     * @return true if handled by deferring/cancelling playback during reload
     */
    boolean onPauseIfPlaying() {
        if (reloadRunning && playAfterInit) {
            if (pendingReloadPositionMs >= 0L) {
                pendingReloadPause = true;
            } else {
                playAfterInit = false;
                pendingReloadPause = false;
            }
            return true;
        }
        playAfterInit = false;
        return false;
    }

    /** Handles resume/play during reload. */
    boolean onResumeOrPlay() {
        if (reloadRunning) {
            playAfterInit = true;
            pendingReloadPause = false;
            return true;
        }
        return false;
    }

    /** Handles next/previous/new-song selection during reload. */
    boolean onPlayNewSongDuringReload() {
        pendingReloadPositionMs = -1L;
        pendingReloadPause = false;
        if (reloadRunning) {
            playAfterInit = true;
            return true;
        }
        return false;
    }

    /** Returns true if startPreparedSong must run restoreAfterLoad to honor seek or pause. */
    static boolean shouldRestoreReloadState(long reloadPosMs, boolean reloadPause) {
        return reloadPosMs >= 0L || reloadPause;
    }

    /**
     * Computes the exact state transition for {@code MusicService.finishEngineReload(int status)}.
     */
    FinishResult onReloadFinished(int status) {
        if (reloadAgain && status != -99) {
            reloadAgain = false;
            return new FinishResult(FinishAction.RUN_AGAIN, null, false, reloadTargetLabel,
                    false, false, false);
        }
        reloadAgain = false;
        reloadRunning = false;
        if (status != 0 && status != -99) {
            if (hasReloadRollback) {
                String prevSf = reloadRollbackSoundfonts;
                boolean prevMan = reloadRollbackManualCfg;
                String failedLbl = reloadTargetLabel;
                hasReloadRollback = false;
                reloadRollbackSoundfonts = null;
                reloadTargetLabel = null;
                reloadRunning = true;
                return new FinishResult(FinishAction.ROLLBACK_AND_RELOAD, prevSf, prevMan, failedLbl,
                        false, false, false);
            }
            playAfterInit = false;
            pendingReloadPositionMs = -1L;
            pendingReloadPause = false;
            return new FinishResult(FinishAction.FALLBACK_NATIVE_ONLY, null, false, null,
                    false, true, false);
        } else if (status == 0) {
            String switchedLbl = reloadTargetLabel;
            hasReloadRollback = false;
            reloadRollbackSoundfonts = null;
            reloadTargetLabel = null;
            boolean shouldPlay = playAfterInit;
            playAfterInit = false;
            boolean shouldClear = !shouldPlay;
            if (shouldClear) {
                pendingReloadPositionMs = -1L;
                pendingReloadPause = false;
            }
            return new FinishResult(FinishAction.SUCCEEDED, null, false, switchedLbl,
                    shouldPlay, shouldClear, true);
        } else {
            // status == -99: engine was already initialized or playback worker did not stop in time.
            // If settings were already switched to a new soundfont, roll back prefs so Settings /
            // QuickSoundfontPicker stay consistent with the active audio engine without looping.
            if (hasReloadRollback) {
                String prevSf = reloadRollbackSoundfonts;
                boolean prevMan = reloadRollbackManualCfg;
                String failedLbl = reloadTargetLabel;
                hasReloadRollback = false;
                reloadRollbackSoundfonts = null;
                reloadTargetLabel = null;
                playAfterInit = false;
                pendingReloadPositionMs = -1L;
                pendingReloadPause = false;
                return new FinishResult(FinishAction.ROLLBACK_PREFS_ONLY, prevSf, prevMan, failedLbl,
                        false, true, true);
            }
            hasReloadRollback = false;
            reloadRollbackSoundfonts = null;
            reloadTargetLabel = null;
            playAfterInit = false;
            pendingReloadPositionMs = -1L;
            pendingReloadPause = false;
            return new FinishResult(FinishAction.SKIPPED, null, false, null,
                    false, true, false);
        }
    }
}
