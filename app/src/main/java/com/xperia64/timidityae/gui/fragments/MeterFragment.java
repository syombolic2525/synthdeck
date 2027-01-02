/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.fragments;

import android.content.Context;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.core.view.ViewCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.gui.LevelMeterView;
import com.xperia64.timidityae.gui.MidiKeyboardView;
import com.xperia64.timidityae.gui.MixerInteractionListener;
import com.xperia64.timidityae.gui.dialogs.ChannelSwapDialog;
import com.xperia64.timidityae.util.SettingsStorage;
import com.xperia64.timidityae.util.SongMixPresetStore;

/**
 * Unified Stereo Master VU Meter + Interactive MIDI Channel Mixer.
 *
 * <p>Combines live per-channel meters with one-tap Mute (M), multi-channel Solo (S),
 * and live instrument/drum-kit swap + volume adjustment.</p>
 */
public class MeterFragment extends AudioAnalysisFragment implements MixerInteractionListener {
    private LevelMeterView meterView;
    private MidiKeyboardView keyboardView;
    private View meterScroll;
    private View keyboardScroll;
    private View mixerBar;
    private View badgesScroll;
    private TextView clearSoloBtn;
    private TextView clearMuteBtn;
    private TextView saveSwapBtn;
    private TextView exportCfgBtn;
    private TextView resetSwapBtn;
    private AlertDialog swapDialog;
    private AlertDialog clearConfirmDialog;
    private String lastObservedSongPath;
    private String loadedPresetSongPath;
    private SongMixPresetStore.SongMixPreset cachedSavedPreset;
    private int presetLoadSeq = 0;
    private boolean checkingPresetReset = false;
    private boolean keyboardMode = false;
    private int gridColumns = 2;
    private View.OnLayoutChangeListener viewportListener;

    public MeterFragment() {
        super(R.layout.meter_fragment, R.id.meterView);
    }

    @Override
    public void onViewCreated(View view, Bundle state) {
        super.onViewCreated(view, state);
        if (state != null) {
            keyboardMode = state.getBoolean("meter_keyboard_mode",
                    SettingsStorage.getMeterKeyboardMode(getContext()));
        } else {
            keyboardMode = SettingsStorage.getMeterKeyboardMode(getContext());
        }
        gridColumns = keyboardMode ? SettingsStorage.getChannelGridColumns(requireContext(), true) : 2;
        meterView = view.findViewById(R.id.meterView);
        keyboardView = view.findViewById(R.id.meterKeyboardView);
        meterScroll = view.findViewById(R.id.meterScroll);
        keyboardScroll = view.findViewById(R.id.meterKeyboardScroll);
        if (meterScroll != null) {
            meterScroll.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
                if (meterView != null) meterView.invalidate();
            });
        }
        if (keyboardScroll != null) {
            keyboardScroll.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
                if (keyboardView != null) keyboardView.invalidate();
            });
        }
        viewportListener = (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int viewportHeight = bottom - top;
            if (viewportHeight <= 0) return;
            if (meterView != null) meterView.setViewportHeight(viewportHeight);
            if (keyboardView != null) keyboardView.setViewportHeight(viewportHeight);
        };
        if (meterScroll != null) meterScroll.addOnLayoutChangeListener(viewportListener);
        if (keyboardScroll != null) keyboardScroll.addOnLayoutChangeListener(viewportListener);
        mixerBar = view.findViewById(R.id.meterMixerBar);
        badgesScroll = view.findViewById(R.id.meterBadgesScroll);
        clearSoloBtn = view.findViewById(R.id.meterClearSoloBtn);
        clearMuteBtn = view.findViewById(R.id.meterClearMuteBtn);
        saveSwapBtn = view.findViewById(R.id.meterSaveSwapBtn);
        exportCfgBtn = view.findViewById(R.id.meterExportCfgBtn);
        resetSwapBtn = view.findViewById(R.id.meterResetSwapBtn);

        if (clearSoloBtn != null) {
            ViewCompat.setBackgroundTintList(clearSoloBtn, ColorStateList.valueOf(0xffeab34b));
            clearSoloBtn.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                JNIHandler.clearChannelSolos();
                if (meterView != null) meterView.invalidate();
                refreshMixerSummary();
            });
        }
        if (clearMuteBtn != null) {
            ViewCompat.setBackgroundTintList(clearMuteBtn, ColorStateList.valueOf(0xffd94b4b));
            clearMuteBtn.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                JNIHandler.clearChannelUserMutes();
                if (meterView != null) meterView.invalidate();
                refreshMixerSummary();
            });
        }
        if (saveSwapBtn != null) {
            ViewCompat.setBackgroundTintList(saveSwapBtn, ColorStateList.valueOf(0xff1e8e7e));
            saveSwapBtn.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                if (!isAdded() || getContext() == null) return;
                final String songPath = JNIHandler.currentSongPath;
                if (songPath == null || songPath.isEmpty()) {
                    refreshMixerSummary();
                    return;
                }
                if (countOverriddenChannels() <= 0) {
                    refreshMixerSummary();
                    return;
                }
                if (cachedSavedPreset != null && songPath.equals(loadedPresetSongPath)
                        && SongMixPresetStore.matchesRuntime(cachedSavedPreset)) {
                    Toast.makeText(getContext(), R.string.mixer_already_saved_toast, Toast.LENGTH_SHORT).show();
                    return;
                }
                SongMixPresetStore.saveCurrentRuntimeAsync(requireContext(), songPath, null, (SongMixPresetStore.SaveCallback) (ok, saved) -> v.post(() -> {
                    if (!isAdded() || getContext() == null) return;
                    if (ok && songPath.equals(JNIHandler.currentSongPath)) {
                        loadedPresetSongPath = songPath;
                        cachedSavedPreset = saved;
                    }
                    refreshMixerSummary();
                    Toast.makeText(getContext(), ok ? R.string.mixer_save_done : R.string.mixer_save_failed, Toast.LENGTH_SHORT).show();
                }));
            });
        }
        if (exportCfgBtn != null) {
            ViewCompat.setBackgroundTintList(exportCfgBtn, ColorStateList.valueOf(0xff2c6a9e));
            exportCfgBtn.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                if (!isAdded() || getContext() == null) return;
                com.xperia64.timidityae.gui.dialogs.MixToCfgExportDialog.show(
                        requireContext(), this::refreshMixerSummary);
            });
        }
        if (resetSwapBtn != null) {
            ViewCompat.setBackgroundTintList(resetSwapBtn, ColorStateList.valueOf(0xff5ce6d6));
            resetSwapBtn.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                if (!isAdded() || getContext() == null || checkingPresetReset) return;
                final int count = countOverriddenChannels();
                final String targetSongPath = JNIHandler.currentSongPath;
                final boolean hasCachedSaved = targetSongPath != null
                        && targetSongPath.equals(loadedPresetSongPath)
                        && cachedSavedPreset != null && !cachedSavedPreset.isEmpty();
                if (count <= 0 && !hasCachedSaved) {
                    refreshMixerSummary();
                    return;
                }
                checkingPresetReset = true;
                final android.content.Context appCtx = requireContext().getApplicationContext();
                new Thread(() -> {
                    final boolean hasSaved = targetSongPath != null
                            && !targetSongPath.isEmpty()
                            && SongMixPresetStore.hasPreset(appCtx, targetSongPath);
                    v.post(() -> {
                        checkingPresetReset = false;
                        if (!isAdded() || getContext() == null) return;
                        if (targetSongPath == null || !targetSongPath.equals(JNIHandler.currentSongPath)) {
                            refreshMixerSummary();
                            return;
                        }
                        if (!hasSaved) {
                            JNIHandler.resetAllChannelOverrides();
                            cachedSavedPreset = null;
                            refreshMixerSummary();
                            if (count > 0) {
                                Toast.makeText(getContext(), R.string.mixer_reset_temp_done, Toast.LENGTH_SHORT).show();
                            }
                            return;
                        }
                        if (clearConfirmDialog != null && clearConfirmDialog.isShowing()) {
                            try { clearConfirmDialog.dismiss(); } catch (Exception ignored) {}
                        }
                        androidx.fragment.app.FragmentActivity act = getActivity();
                        if (act == null || act.isFinishing() || act.isDestroyed()) return;
                        int msgCount = count > 0 ? count : (cachedSavedPreset != null ? cachedSavedPreset.channels.size() : 1);
                        clearConfirmDialog = new MaterialAlertDialogBuilder(act)
                                .setTitle(R.string.mixer_clear_saved_title)
                                .setMessage(getString(R.string.mixer_clear_saved_message, msgCount))
                                .setPositiveButton(R.string.mixer_clear_saved_confirm, (d, which) -> {
                                    if (targetSongPath.equals(JNIHandler.currentSongPath)) {
                                        JNIHandler.resetAllChannelOverrides();
                                    }
                                    SongMixPresetStore.deleteAsync(appCtx, targetSongPath, (SongMixPresetStore.DeleteCallback) ok -> v.post(() -> {
                                        if (!isAdded() || getContext() == null) return;
                                        if (ok && targetSongPath.equals(JNIHandler.currentSongPath)) {
                                            loadedPresetSongPath = targetSongPath;
                                            cachedSavedPreset = null;
                                        }
                                        refreshMixerSummary();
                                        Toast.makeText(getContext(), ok ? R.string.mixer_clear_saved_done : R.string.mixer_clear_saved_failed, Toast.LENGTH_SHORT).show();
                                    }));
                                    refreshMixerSummary();
                                })
                                .setNegativeButton(android.R.string.cancel, null)
                                .show();
                    });
                }, "meter-preset-check").start();
            });
        }
        if (meterView != null) {
            meterView.setOnMixerInteractionListener(this);
        }
        if (keyboardView != null) {
            keyboardView.setOnMixerInteractionListener(this);
        }
        applyKeyboardMode();
        applyGridColumns();
        refreshMixerSummary();
    }

    @Override
    protected boolean shouldRunBaseAnalyzer() {
        return !keyboardMode;
    }

    @Override
    public void onResume() {
        super.onResume();
        applyKeyboardMode();
        applyGridColumns();
        refreshMixerSummary();
    }

    @Override
    public void onPause() {
        if (keyboardView != null) keyboardView.setRunning(false);
        super.onPause();
    }

    @Override
    public void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean("meter_keyboard_mode", keyboardMode);
    }

    private void applyKeyboardMode() {
        boolean resumed = isResumed();
        if (meterScroll != null) {
            meterScroll.setVisibility(keyboardMode ? View.GONE : View.VISIBLE);
        }
        if (keyboardScroll != null) {
            keyboardScroll.setVisibility(keyboardMode ? View.VISIBLE : View.GONE);
        }
        if (meterView != null) {
            meterView.setRunning(!keyboardMode && resumed);
            if (!keyboardMode) meterView.invalidate();
        }
        if (keyboardView != null) {
            keyboardView.setRunning(keyboardMode && resumed);
            if (keyboardMode) keyboardView.invalidate();
        }
    }

    public void setStageKeyboardMode(boolean keyboard) {
        keyboardMode = keyboard;
        Context context = getContext();
        if (context != null) {
            SettingsStorage.setMeterKeyboardMode(context, keyboard);
            gridColumns = keyboard ? SettingsStorage.getChannelGridColumns(context, true) : 2;
        } else {
            gridColumns = keyboard ? gridColumns : 2;
        }
        if (getView() != null) {
            applyKeyboardMode();
            applyGridColumns();
            refreshMixerSummary();
        }
    }

    public void toggleGridColumns() {
        if (!keyboardMode) return;
        gridColumns = gridColumns == 1 ? 2 : 1;
        Context context = getContext();
        if (context != null) SettingsStorage.setChannelGridColumns(context, true, gridColumns);
        applyGridColumns();
    }

    public int getGridColumns() {
        return keyboardMode ? gridColumns : 2;
    }

    private void applyGridColumns() {
        if (meterView != null) meterView.setGridColumns(2);
        if (keyboardView != null) keyboardView.setGridColumns(keyboardMode ? gridColumns : 2);
    }

    @Override
    public void wakeAnalyzer() {
        if (keyboardMode) {
            if (keyboardView != null) keyboardView.invalidate();
        } else {
            super.wakeAnalyzer();
        }
    }

    @Override
    public void onDestroyView() {
        checkingPresetReset = false;
        presetLoadSeq++;
        loadedPresetSongPath = null;
        cachedSavedPreset = null;
        if (swapDialog != null && swapDialog.isShowing()) {
            try { swapDialog.dismiss(); } catch (Exception ignored) {}
        }
        swapDialog = null;
        if (clearConfirmDialog != null && clearConfirmDialog.isShowing()) {
            try { clearConfirmDialog.dismiss(); } catch (Exception ignored) {}
        }
        clearConfirmDialog = null;
        if (meterView != null) {
            meterView.setOnMixerInteractionListener(null);
        }
        if (keyboardView != null) {
            keyboardView.setOnMixerInteractionListener(null);
            keyboardView.setRunning(false);
        }
        if (meterScroll != null) {
            if (viewportListener != null) meterScroll.removeOnLayoutChangeListener(viewportListener);
            meterScroll.setOnScrollChangeListener(null);
        }
        if (keyboardScroll != null) {
            if (viewportListener != null) keyboardScroll.removeOnLayoutChangeListener(viewportListener);
            keyboardScroll.setOnScrollChangeListener(null);
        }
        viewportListener = null;
        meterScroll = null;
        keyboardScroll = null;
        meterView = null;
        keyboardView = null;
        mixerBar = null;
        badgesScroll = null;
        clearSoloBtn = null;
        clearMuteBtn = null;
        saveSwapBtn = null;
        exportCfgBtn = null;
        resetSwapBtn = null;
        super.onDestroyView();
    }

    @Override
    public void onMixerStateChanged() {
        if (meterView != null) {
            meterView.invalidate();
            meterView.requestLayout();
        }
        if (keyboardView != null) {
            keyboardView.invalidate();
            keyboardView.requestLayout();
        }
        refreshMixerSummary();
    }

    @Override
    public void onChannelSelected(int channel, int originalProgram) {
        if (!isAdded() || getContext() == null) return;
        if (swapDialog != null && swapDialog.isShowing()) {
            try { swapDialog.dismiss(); } catch (Exception ignored) {}
        }
        swapDialog = ChannelSwapDialog.show(requireContext(), channel, originalProgram, () -> {
            if (meterView != null) meterView.invalidate();
            if (keyboardView != null) keyboardView.invalidate();
            refreshMixerSummary();
        });
    }

    private void ensureSavedPresetLoaded(final String songPath) {
        if (songPath == null || songPath.isEmpty()) {
            loadedPresetSongPath = null;
            cachedSavedPreset = null;
            return;
        }
        if (SongMixPresetStore.hasCachedState(songPath)) {
            loadedPresetSongPath = songPath;
            cachedSavedPreset = SongMixPresetStore.peekCachedPreset(songPath);
            return;
        }
        if (songPath.equals(loadedPresetSongPath)) return;
        loadedPresetSongPath = songPath;
        cachedSavedPreset = null;
        final int seq = ++presetLoadSeq;
        if (getContext() == null) return;
        final android.view.View anchor = meterView;
        SongMixPresetStore.loadAsync(getContext(), songPath, preset -> {
            if (anchor == null) return;
            anchor.post(() -> {
                if (!isAdded() || seq != presetLoadSeq) return;
                if (songPath.equals(JNIHandler.currentSongPath)) {
                    cachedSavedPreset = preset;
                    refreshMixerSummary();
                }
            });
        });
    }

    public void refreshMixerSummary() {
        if (!isAdded() || meterView == null) return;
        String curSong = JNIHandler.currentSongPath;
        if (lastObservedSongPath != null && !lastObservedSongPath.equals(curSong)) {
            if (swapDialog != null && swapDialog.isShowing()) {
                try { swapDialog.dismiss(); } catch (Exception ignored) {}
            }
            if (clearConfirmDialog != null && clearConfirmDialog.isShowing()) {
                try { clearConfirmDialog.dismiss(); } catch (Exception ignored) {}
            }
        }
        lastObservedSongPath = curSong;
        ensureSavedPresetLoaded(curSong);
        meterView.invalidate();
        if (keyboardMode && keyboardView != null) keyboardView.invalidate();
        int soloCount = JNIHandler.mixerState.soloCount();
        int muteCount = JNIHandler.mixerState.userMuteCount();
        int swapCount = countOverriddenChannels();
        boolean hasSaved = curSong != null && curSong.equals(loadedPresetSongPath)
                && cachedSavedPreset != null && !cachedSavedPreset.isEmpty();
        boolean inSync = hasSaved && swapCount > 0 && SongMixPresetStore.matchesRuntime(cachedSavedPreset);
        boolean pendingClear = hasSaved && swapCount == 0;
        boolean anyBadge = soloCount > 0 || muteCount > 0 || swapCount > 0 || pendingClear;

        if (mixerBar != null) mixerBar.setVisibility(anyBadge ? View.VISIBLE : View.GONE);
        if (badgesScroll != null) {
            badgesScroll.setVisibility(anyBadge ? View.VISIBLE : View.GONE);
        }
        if (clearSoloBtn != null) {
            clearSoloBtn.setVisibility(soloCount > 0 ? View.VISIBLE : View.GONE);
            if (soloCount > 0) {
                clearSoloBtn.setText(getString(R.string.mixer_clear_solo, soloCount));
            }
        }
        if (clearMuteBtn != null) {
            clearMuteBtn.setVisibility(muteCount > 0 ? View.VISIBLE : View.GONE);
            if (muteCount > 0) {
                clearMuteBtn.setText(getString(R.string.mixer_clear_mute, muteCount));
            }
        }
        if (saveSwapBtn != null) {
            if (swapCount > 0) {
                saveSwapBtn.setVisibility(View.VISIBLE);
                if (inSync) {
                    saveSwapBtn.setText(R.string.mixer_saved_short);
                    ViewCompat.setBackgroundTintList(saveSwapBtn, ColorStateList.valueOf(0xff263b47));
                    saveSwapBtn.setTextColor(0xff8ce8dc);
                } else {
                    saveSwapBtn.setText(R.string.mixer_save_short);
                    ViewCompat.setBackgroundTintList(saveSwapBtn, ColorStateList.valueOf(0xff1e8e7e));
                    saveSwapBtn.setTextColor(0xffffffff);
                }
            } else {
                saveSwapBtn.setVisibility(View.GONE);
            }
        }
        if (exportCfgBtn != null) {
            exportCfgBtn.setVisibility(swapCount > 0 ? View.VISIBLE : View.GONE);
        }
        if (resetSwapBtn != null) {
            if (swapCount > 0) {
                resetSwapBtn.setVisibility(View.VISIBLE);
                resetSwapBtn.setText(getString(R.string.mixer_reset_swaps, swapCount));
                ViewCompat.setBackgroundTintList(resetSwapBtn, ColorStateList.valueOf(0xff5ce6d6));
                resetSwapBtn.setTextColor(0xff0e1a22);
            } else if (pendingClear) {
                resetSwapBtn.setVisibility(View.VISIBLE);
                resetSwapBtn.setText(R.string.mixer_clear_saved_chip);
                ViewCompat.setBackgroundTintList(resetSwapBtn, ColorStateList.valueOf(0xffd9774b));
                resetSwapBtn.setTextColor(0xffffffff);
            } else {
                resetSwapBtn.setVisibility(View.GONE);
            }
        }
    }

    private static int countOverriddenChannels() {
        int count = 0;
        int limit = JNIHandler.isUsingFluidSynth() ? 16 : Math.min(64, JNIHandler.MAX_CHANNELS);
        for (int i = 0; i < limit; i++) {
            if (JNIHandler.isChannelInstOverridden(i) || JNIHandler.isChannelVolOverridden(i)) {
                count++;
            }
        }
        return count;
    }
}
