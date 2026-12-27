/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.dialogs;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.core.view.ViewCompat;

import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.util.SongMixPresetStore;
import com.xperia64.timidityae.util.SoundfontCatalog;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Live per-channel mixer &amp; instrument swap sheet.
 *
 * <p>Supports two seamless workflows without pausing or seeking:</p>
 * <ul>
 *   <li><b>Other SoundFonts / .cfg (Same Program)</b>: discovers SF2/SF3/CFG files on
 *       device, matches candidates with the same instrument number (across all banks)
 *       or browses any SoundFont/CFG, and swaps a single channel live on 1 tap.</li>
 *   <li><b>Other Instruments (GM / Drum Kits)</b>: switches to any GM instrument or drum
 *       kit inside the active SoundFont stack.</li>
 * </ul>
 */
public final class ChannelSwapDialog {
    private static final String[] GM_FAMILIES = {
            "Piano", "Chromatic", "Organ", "Guitar",
            "Bass", "Strings", "Ensemble", "Brass",
            "Reed", "Pipe", "Lead", "Pad",
            "FX", "Ethnic", "Perc", "SFX"
    };
    private static final int[] STANDARD_DRUM_KITS = {0, 8, 16, 24, 25, 32, 40, 48, 56};
    private static final int MODE_EXTERNAL = 0;
    private static final int MODE_GM = 1;

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "channel-swap-io");
        t.setDaemon(true);
        return t;
    });

    private ChannelSwapDialog() {}

    private static android.app.Activity unwrapActivity(Context ctx) {
        Context cur = ctx;
        while (cur instanceof android.content.ContextWrapper) {
            if (cur instanceof android.app.Activity) return (android.app.Activity) cur;
            cur = ((android.content.ContextWrapper) cur).getBaseContext();
        }
        return null;
    }

    public static AlertDialog show(final Context context, final int ch, final int originalProgram,
                                   final Runnable onStateChanged) {
        int maxCh = JNIHandler.isUsingFluidSynth() ? 16 : Math.min(32, Math.max(16, JNIHandler.MAX_CHANNELS));
        if (context == null || ch < 0 || ch >= maxCh) return null;
        android.app.Activity hostAct = unwrapActivity(context);
        if (hostAct != null && (hostAct.isFinishing() || hostAct.isDestroyed())) return null;
        final Context appCtx = context.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        final boolean drum = JNIHandler.isChannelDrum(ch);
        final int targetBank = JNIHandler.getChannelBank(ch);
        final int safeOrigProg = Math.max(0, Math.min(127,
                originalProgram >= 0 ? originalProgram : JNIHandler.getChannelProgram(ch)));
        final boolean isFluid = JNIHandler.isUsingFluidSynth();

        final String[] rawNames = context.getResources().getStringArray(
                drum ? R.array.midi_drum_kits : R.array.midi_instruments);
        final String[] cleanNames = new String[rawNames.length];
        for (int i = 0; i < rawNames.length; i++) {
            cleanNames[i] = rawNames[i].replaceFirst("^\\d+\\.\\s*", "");
        }

        final View root = LayoutInflater.from(context).inflate(R.layout.channel_swap_dialog, null);
        final TextView subtitle = root.findViewById(R.id.swapSubtitle);
        final TextView persistBanner = root.findViewById(R.id.swapPersistBanner);
        final String openingSongPath = JNIHandler.currentSongPath;
        final TextView muteBtn = root.findViewById(R.id.swapMuteBtn);
        final TextView soloBtn = root.findViewById(R.id.swapSoloBtn);
        final TextView resetBtn = root.findViewById(R.id.swapResetBtn);
        final TextView volLabel = root.findViewById(R.id.swapVolLabel);
        final SeekBar volSeek = root.findViewById(R.id.swapVolSeek);
        final TextView volAutoBtn = root.findViewById(R.id.swapVolAutoBtn);
        final TextView tabExternal = root.findViewById(R.id.swapTabExternal);
        final TextView tabGm = root.findViewById(R.id.swapTabGm);
        final EditText searchInput = root.findViewById(R.id.swapSearchInput);
        final LinearLayout categoryRow = root.findViewById(R.id.swapCategoryRow);
        final TextView statusText = root.findViewById(R.id.swapStatusText);
        final ListView listView = root.findViewById(R.id.swapInstrumentList);
        final TextView footerResetInstBtn = root.findViewById(R.id.swapFooterResetInstBtn);
        final TextView footerSaveBtn = root.findViewById(R.id.swapFooterSaveBtn);
        final TextView footerExportCfgBtn = root.findViewById(R.id.swapFooterExportCfgBtn);
        final TextView footerCloseBtn = root.findViewById(R.id.swapFooterCloseBtn);

        final int defaultSurfaceColor = MaterialColors.getColor(
                root, com.google.android.material.R.attr.colorSurfaceVariant, 0xff2a3b4a);
        final int defaultTextColor = MaterialColors.getColor(
                root, com.google.android.material.R.attr.colorOnSurface, Color.WHITE);
        final int secondaryTextColor = MaterialColors.getColor(
                root, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xff9fb2c2);
        final int primaryContainer = MaterialColors.getColor(
                root, com.google.android.material.R.attr.colorPrimaryContainer, 0xff1e4d5c);
        final int onPrimaryContainer = MaterialColors.getColor(
                root, com.google.android.material.R.attr.colorOnPrimaryContainer, Color.WHITE);

        final int[] activeTab = {MODE_EXTERNAL};
        final int[] selectedGmCategory = {drum ? 0 : -1};
        final boolean[] extSameProgramOnly = {true};
        final int[] extTypeFilter = {0}; // 0=All, 1=CFG only, 2=SF2/SF3 only
        final String[] extSourceFilter = {null}; // null = all sources
        final String[] searchQuery = {""};
        final boolean[] dismissed = {false};
        final boolean[] extLoaded = {false};
        final boolean[] ignoreSeek = {false};
        final java.util.concurrent.atomic.AtomicInteger extLoadGen = new java.util.concurrent.atomic.AtomicInteger(0);
        final java.util.concurrent.atomic.AtomicInteger applyGen = new java.util.concurrent.atomic.AtomicInteger(0);
        final java.util.concurrent.atomic.AtomicBoolean instCleared = new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicInteger lastGmProgram = new java.util.concurrent.atomic.AtomicInteger(-1);
        final SongMixPresetStore.SongMixPreset[] savedPresetRef = {null};

        final List<SoundfontCatalog.SourceItem> allSources = new ArrayList<>();
        final List<SoundfontCatalog.SwapCandidate> rawExtCandidates = new ArrayList<>();
        final List<SoundfontCatalog.SwapCandidate> visibleExtCandidates = new ArrayList<>();
        final List<Integer> visibleGmPrograms = new ArrayList<>();
        final AlertDialog[] dialogRef = new AlertDialog[1];

        final GmInstrumentAdapter gmAdapter = new GmInstrumentAdapter(
                context, cleanNames, visibleGmPrograms, ch, safeOrigProg,
                primaryContainer, onPrimaryContainer, defaultTextColor);
        final ExternalCandidateAdapter extAdapter = new ExternalCandidateAdapter(
                context, visibleExtCandidates, ch,
                primaryContainer, onPrimaryContainer, defaultTextColor, secondaryTextColor);

        final float dp = context.getResources().getDisplayMetrics().density;
        final int infoColor = androidx.core.content.ContextCompat.getColor(context, R.color.brand_info);
        final int warnColor = androidx.core.content.ContextCompat.getColor(context, R.color.brand_warning);
        final int errColor = MaterialColors.getColor(root, androidx.appcompat.R.attr.colorError, 0xFFE57373);
        final android.view.View searchClear = root.findViewById(R.id.swapSearchClear);
        if (searchClear instanceof android.widget.ImageButton) {
            ((android.widget.ImageButton) searchClear).setColorFilter(secondaryTextColor);
            searchClear.setOnClickListener(v -> searchInput.setText(""));
        }

        final Runnable refreshPersistFooter = () -> {
            if (dismissed[0]) return;
            boolean instSwapped = JNIHandler.isChannelInstOverridden(ch);
            boolean customVol = JNIHandler.isChannelVolOverridden(ch);
            boolean userMuted = JNIHandler.isChannelUserMuted(ch);
            boolean soloed = JNIHandler.isChannelSoloed(ch);
            boolean anyModified = userMuted || soloed || instSwapped || customVol;
            resetBtn.setAlpha(anyModified ? 1f : 0.45f);
            resetBtn.setEnabled(anyModified);

            if (footerResetInstBtn != null) {
                footerResetInstBtn.setEnabled(instSwapped);
                footerResetInstBtn.setAlpha(instSwapped ? 1f : 0.45f);
                ViewCompat.setBackgroundTintList(footerResetInstBtn, ColorStateList.valueOf(defaultSurfaceColor));
                footerResetInstBtn.setTextColor(defaultTextColor);
            }
            SongMixPresetStore.SongMixPreset savedPreset = savedPresetRef[0];
            boolean hasSaved = savedPreset != null && !savedPreset.isEmpty();
            boolean hasAny = JNIHandler.hasAnyChannelOverride();
            boolean inSync = hasSaved && hasAny && SongMixPresetStore.matchesRuntime(savedPreset);
            boolean pendingClear = hasSaved && !hasAny;
            if (footerSaveBtn != null) {
                if (pendingClear) {
                    footerSaveBtn.setText(R.string.mixer_clear_saved_chip);
                    footerSaveBtn.setEnabled(true);
                    footerSaveBtn.setAlpha(1f);
                    ViewCompat.setBackgroundTintList(footerSaveBtn, ColorStateList.valueOf(0xffd9774b));
                    footerSaveBtn.setTextColor(Color.WHITE);
                } else if (inSync) {
                    footerSaveBtn.setText(R.string.mixer_saved_short);
                    footerSaveBtn.setEnabled(false);
                    footerSaveBtn.setAlpha(0.9f);
                    ViewCompat.setBackgroundTintList(footerSaveBtn, ColorStateList.valueOf(0xff263b47));
                    footerSaveBtn.setTextColor(0xff8ce8dc);
                } else if (hasAny) {
                    footerSaveBtn.setText(R.string.mixer_save_changes);
                    footerSaveBtn.setEnabled(true);
                    footerSaveBtn.setAlpha(1f);
                    ViewCompat.setBackgroundTintList(footerSaveBtn, ColorStateList.valueOf(0xff1e8e7e));
                    footerSaveBtn.setTextColor(Color.WHITE);
                } else {
                    footerSaveBtn.setText(R.string.mixer_save_changes);
                    footerSaveBtn.setEnabled(false);
                    footerSaveBtn.setAlpha(0.45f);
                    ViewCompat.setBackgroundTintList(footerSaveBtn, ColorStateList.valueOf(defaultSurfaceColor));
                    footerSaveBtn.setTextColor(defaultTextColor);
                }
            }
            if (footerExportCfgBtn != null) {
                footerExportCfgBtn.setEnabled(hasAny);
                footerExportCfgBtn.setAlpha(hasAny ? 1f : 0.45f);
                ViewCompat.setBackgroundTintList(footerExportCfgBtn,
                        ColorStateList.valueOf(hasAny ? 0xff2c6a9e : defaultSurfaceColor));
                footerExportCfgBtn.setTextColor(hasAny ? Color.WHITE : defaultTextColor);
            }
            if (footerCloseBtn != null) {
                ViewCompat.setBackgroundTintList(footerCloseBtn, ColorStateList.valueOf(primaryContainer));
                footerCloseBtn.setTextColor(onPrimaryContainer);
            }
            if (persistBanner != null) {
                boolean chModified = instSwapped || customVol;
                if (inSync && chModified) {
                    persistBanner.setText(R.string.mixer_sheet_persist_updated);
                    persistBanner.setTextColor(infoColor);
                } else if (chModified) {
                    persistBanner.setText(R.string.mixer_sheet_persist_saved);
                    persistBanner.setTextColor(warnColor);
                } else if (pendingClear) {
                    persistBanner.setText(R.string.mixer_sheet_persist_pending_clear);
                    persistBanner.setTextColor(errColor);
                } else {
                    persistBanner.setText(R.string.mixer_sheet_persist_default);
                    persistBanner.setTextColor(secondaryTextColor);
                }
            }
        };

        final Runnable refreshHeader = () -> {
            if (dismissed[0]) return;
            String extLabel = JNIHandler.getChannelExternalLabel(ch);
            boolean instSwapped = JNIHandler.isChannelInstOverridden(ch);
            int curProg = instSwapped ? JNIHandler.getChannelProgram(ch) : safeOrigProg;
            int safeCur = Math.max(0, Math.min(cleanNames.length - 1, curProg));
            String titleName;
            if (instSwapped && extLabel != null && !extLabel.isEmpty()) {
                titleName = "⇄ " + extLabel;
            } else {
                titleName = (instSwapped ? "⇄ " : "") + cleanNames[safeCur];
            }
            String titleStr = context.getString(R.string.mixer_sheet_title, ch + 1, titleName);
            if (dialogRef[0] != null) {
                dialogRef[0].setTitle(titleStr);
            }

            StringBuilder sub = new StringBuilder();
            if (drum) sub.append(context.getString(R.string.mixer_sheet_drum_tag)).append(" · ");
            sub.append(context.getString(R.string.mixer_sheet_midi_default))
               .append(": ").append(cleanNames[safeOrigProg])
               .append(" (#").append(String.format(Locale.US, "%03d", safeOrigProg)).append(')');
            subtitle.setText(sub.toString());

            boolean userMuted = JNIHandler.isChannelUserMuted(ch);
            boolean soloed = JNIHandler.isChannelSoloed(ch);
            ViewCompat.setBackgroundTintList(muteBtn, ColorStateList.valueOf(userMuted ? 0xffd94b4b : defaultSurfaceColor));
            muteBtn.setTextColor(userMuted ? Color.WHITE : defaultTextColor);
            ViewCompat.setBackgroundTintList(soloBtn, ColorStateList.valueOf(soloed ? 0xffeab34b : defaultSurfaceColor));
            soloBtn.setTextColor(soloed ? 0xff121820 : defaultTextColor);

            int vol = JNIHandler.getChannelVolume(ch);
            boolean customVol = JNIHandler.isChannelVolOverridden(ch);
            volLabel.setText(context.getString(R.string.mixer_sheet_vol_label, vol));
            ignoreSeek[0] = true;
            volSeek.setProgress(Math.max(0, Math.min(127, vol)));
            ignoreSeek[0] = false;
            volAutoBtn.setAlpha(customVol ? 1f : 0.45f);
            volAutoBtn.setEnabled(customVol);
            ViewCompat.setBackgroundTintList(volAutoBtn,
                    ColorStateList.valueOf(customVol ? primaryContainer : defaultSurfaceColor));
            volAutoBtn.setTextColor(customVol ? onPrimaryContainer : defaultTextColor);

            refreshPersistFooter.run();

            gmAdapter.notifyDataSetChanged();
            extAdapter.notifyDataSetChanged();
            if (onStateChanged != null) onStateChanged.run();
        };

        final Runnable filterExternalList = () -> {
            visibleExtCandidates.clear();
            String q = searchQuery[0].toLowerCase(Locale.ROOT).trim();
            for (SoundfontCatalog.SwapCandidate c : rawExtCandidates) {
                if (extSameProgramOnly[0] && c.matchTier > 2) continue;
                if (extTypeFilter[0] == 1 && !c.isCfg) continue;
                if (extTypeFilter[0] == 2 && c.isCfg) continue;
                if (extSourceFilter[0] != null && !extSourceFilter[0].equals(c.sourceRef)) continue;
                if (!q.isEmpty()) {
                    boolean hit = c.presetName.toLowerCase(Locale.ROOT).contains(q)
                            || c.sourceName.toLowerCase(Locale.ROOT).contains(q)
                            || c.detailTag.toLowerCase(Locale.ROOT).contains(q)
                            || Integer.toString(c.sfPreset).contains(q);
                    if (!hit) continue;
                }
                visibleExtCandidates.add(c);
            }
            extAdapter.notifyDataSetChanged();
            if (activeTab[0] == MODE_EXTERNAL) {
                if (!extLoaded[0]) {
                    statusText.setText(R.string.mixer_sf2_scanning);
                    statusText.setVisibility(View.VISIBLE);
                } else if (visibleExtCandidates.isEmpty()) {
                    statusText.setText(allSources.isEmpty()
                            ? R.string.mixer_sf2_none_found
                            : R.string.mixer_sf2_no_match);
                    statusText.setVisibility(View.VISIBLE);
                } else {
                    statusText.setVisibility(View.GONE);
                }
            }
        };

        final Runnable rebuildGmList = () -> {
            visibleGmPrograms.clear();
            String q = searchQuery[0].toLowerCase(Locale.ROOT).trim();
            if (drum) {
                if (selectedGmCategory[0] == 0 && q.isEmpty()) {
                    for (int kit : STANDARD_DRUM_KITS) {
                        if (kit < cleanNames.length) visibleGmPrograms.add(kit);
                    }
                } else {
                    for (int i = 0; i < cleanNames.length; i++) {
                        if (q.isEmpty()
                                || cleanNames[i].toLowerCase(Locale.ROOT).contains(q)
                                || Integer.toString(i).contains(q)) {
                            visibleGmPrograms.add(i);
                        }
                    }
                }
            } else {
                int start = 0;
                int end = cleanNames.length;
                if (selectedGmCategory[0] >= 0 && q.isEmpty()) {
                    start = selectedGmCategory[0] * 8;
                    end = Math.min(cleanNames.length, start + 8);
                }
                for (int i = start; i < end; i++) {
                    if (q.isEmpty()
                            || cleanNames[i].toLowerCase(Locale.ROOT).contains(q)
                            || Integer.toString(i).contains(q)) {
                        visibleGmPrograms.add(i);
                    }
                }
            }
            gmAdapter.notifyDataSetChanged();
        };

        final Runnable[] rebuildChipsRef = new Runnable[1];
        rebuildChipsRef[0] = () -> {
            categoryRow.removeAllViews();
            if (activeTab[0] == MODE_EXTERNAL) {
                // 1) "Same #NNN" chip
                String sameLbl = drum
                        ? context.getString(R.string.mixer_chip_same_kit, safeOrigProg)
                        : context.getString(R.string.mixer_chip_same_prog, safeOrigProg);
                addChip(context, categoryRow, dp, sameLbl,
                        extSameProgramOnly[0],
                        primaryContainer, onPrimaryContainer, defaultSurfaceColor, defaultTextColor,
                        () -> {
                            extSameProgramOnly[0] = true;
                            rebuildChipsRef[0].run();
                            filterExternalList.run();
                        });
                // 2) "All presets" chip
                addChip(context, categoryRow, dp, context.getString(R.string.mixer_chip_all_presets),
                        !extSameProgramOnly[0],
                        primaryContainer, onPrimaryContainer, defaultSurfaceColor, defaultTextColor,
                        () -> {
                            extSameProgramOnly[0] = false;
                            rebuildChipsRef[0].run();
                            filterExternalList.run();
                        });
                // 3) Format type filter chips: CFG only / SF2-SF3 only when both types are present
                boolean hasCfgSource = false;
                boolean hasSfSource = false;
                for (SoundfontCatalog.SourceItem src : allSources) {
                    if (src.isCfg) hasCfgSource = true;
                    else hasSfSource = true;
                }
                if (hasCfgSource && hasSfSource) {
                    addChip(context, categoryRow, dp, context.getString(R.string.mixer_chip_cfg_only),
                            extTypeFilter[0] == 1,
                            primaryContainer, onPrimaryContainer, defaultSurfaceColor, defaultTextColor,
                            () -> {
                                extTypeFilter[0] = (extTypeFilter[0] == 1) ? 0 : 1;
                                extSourceFilter[0] = null;
                                rebuildChipsRef[0].run();
                                filterExternalList.run();
                            });
                    addChip(context, categoryRow, dp, context.getString(R.string.mixer_chip_sf2_only),
                            extTypeFilter[0] == 2,
                            primaryContainer, onPrimaryContainer, defaultSurfaceColor, defaultTextColor,
                            () -> {
                                extTypeFilter[0] = (extTypeFilter[0] == 2) ? 0 : 2;
                                extSourceFilter[0] = null;
                                rebuildChipsRef[0].run();
                                filterExternalList.run();
                            });
                }
                // 4) Individual SoundFont / .cfg source chips (filtered by format type)
                for (SoundfontCatalog.SourceItem src : allSources) {
                    if (extTypeFilter[0] == 1 && !src.isCfg) continue;
                    if (extTypeFilter[0] == 2 && src.isCfg) continue;
                    boolean sel = src.ref.equals(extSourceFilter[0]);
                    String chipName = (src.isCfg ? "CFG " : "") + src.shortName;
                    addChip(context, categoryRow, dp, chipName, sel,
                            primaryContainer, onPrimaryContainer, defaultSurfaceColor, defaultTextColor,
                            () -> {
                                if (src.ref.equals(extSourceFilter[0])) {
                                    extSourceFilter[0] = null;
                                } else {
                                    extSourceFilter[0] = src.ref;
                                }
                                rebuildChipsRef[0].run();
                                filterExternalList.run();
                            });
                }
            } else {
                if (drum) {
                    addChip(context, categoryRow, dp, context.getString(R.string.mixer_cat_kits_named),
                            selectedGmCategory[0] == 0,
                            primaryContainer, onPrimaryContainer, defaultSurfaceColor, defaultTextColor,
                            () -> {
                                selectedGmCategory[0] = 0;
                                rebuildChipsRef[0].run();
                                rebuildGmList.run();
                            });
                    addChip(context, categoryRow, dp, context.getString(R.string.mixer_cat_all),
                            selectedGmCategory[0] == -1,
                            primaryContainer, onPrimaryContainer, defaultSurfaceColor, defaultTextColor,
                            () -> {
                                selectedGmCategory[0] = -1;
                                rebuildChipsRef[0].run();
                                rebuildGmList.run();
                            });
                } else {
                    addChip(context, categoryRow, dp, context.getString(R.string.mixer_cat_all),
                            selectedGmCategory[0] == -1,
                            primaryContainer, onPrimaryContainer, defaultSurfaceColor, defaultTextColor,
                            () -> {
                                selectedGmCategory[0] = -1;
                                rebuildChipsRef[0].run();
                                rebuildGmList.run();
                            });
                    for (int f = 0; f < GM_FAMILIES.length; f++) {
                        final int fam = f;
                        addChip(context, categoryRow, dp, GM_FAMILIES[f],
                                selectedGmCategory[0] == fam,
                                primaryContainer, onPrimaryContainer, defaultSurfaceColor, defaultTextColor,
                                () -> {
                                    selectedGmCategory[0] = fam;
                                    rebuildChipsRef[0].run();
                                    rebuildGmList.run();
                                });
                    }
                }
            }
        };

        final Runnable applyTab = () -> {
            boolean isExt = (activeTab[0] == MODE_EXTERNAL);
            ViewCompat.setBackgroundTintList(tabExternal,
                    ColorStateList.valueOf(isExt ? primaryContainer : defaultSurfaceColor));
            tabExternal.setTextColor(isExt ? onPrimaryContainer : defaultTextColor);
            ViewCompat.setBackgroundTintList(tabGm,
                    ColorStateList.valueOf(!isExt ? primaryContainer : defaultSurfaceColor));
            tabGm.setTextColor(!isExt ? onPrimaryContainer : defaultTextColor);

            if (isExt) {
                searchInput.setHint(R.string.mixer_sheet_search_sf2_hint);
                listView.setAdapter(extAdapter);
                rebuildChipsRef[0].run();
                filterExternalList.run();
            } else {
                statusText.setVisibility(View.GONE);
                searchInput.setHint(drum ? R.string.mixer_sheet_search_kit_hint : R.string.mixer_sheet_search_hint);
                listView.setAdapter(gmAdapter);
                rebuildChipsRef[0].run();
                rebuildGmList.run();
            }
        };

        tabExternal.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            activeTab[0] = MODE_EXTERNAL;
            applyTab.run();
        });
        tabGm.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            activeTab[0] = MODE_GM;
            applyTab.run();
        });

        final java.util.function.BooleanSupplier isHostDestroyed = () ->
                hostAct != null && (hostAct.isFinishing() || hostAct.isDestroyed());
        final java.util.function.BooleanSupplier isSameSong = () ->
                openingSongPath != null && openingSongPath.equals(JNIHandler.currentSongPath);

        muteBtn.setOnClickListener(v -> {
            if (!isSameSong.getAsBoolean()) {
                if (dialogRef[0] != null) dialogRef[0].dismiss();
                return;
            }
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            JNIHandler.toggleChannelMute(ch);
            refreshHeader.run();
        });

        soloBtn.setOnClickListener(v -> {
            if (!isSameSong.getAsBoolean()) {
                if (dialogRef[0] != null) dialogRef[0].dismiss();
                return;
            }
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            JNIHandler.toggleChannelSolo(ch);
            refreshHeader.run();
        });

        resetBtn.setOnClickListener(v -> {
            if (!isSameSong.getAsBoolean()) {
                if (dialogRef[0] != null) dialogRef[0].dismiss();
                return;
            }
            applyGen.incrementAndGet();
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            instCleared.set(true);
            lastGmProgram.set(-1);
            applyGen.incrementAndGet();
            if (activeTab[0] == MODE_EXTERNAL) filterExternalList.run(); else statusText.setVisibility(View.GONE);
            boolean hadOverride = JNIHandler.isChannelInstOverridden(ch) || JNIHandler.isChannelVolOverridden(ch);
            if (JNIHandler.isChannelUserMuted(ch)) JNIHandler.toggleChannelMute(ch);
            if (JNIHandler.isChannelSoloed(ch)) JNIHandler.toggleChannelSolo(ch);
            if (JNIHandler.isChannelInstOverridden(ch)) JNIHandler.clearChannelProgramOverride(ch);
            if (JNIHandler.isChannelVolOverridden(ch)) JNIHandler.clearChannelVolumeOverride(ch);
            refreshHeader.run();
            boolean pendingClear = savedPresetRef[0] != null && !savedPresetRef[0].isEmpty()
                    && !JNIHandler.hasAnyChannelOverride();
            if (hadOverride && !pendingClear && persistBanner != null) {
                persistBanner.setText(R.string.mixer_sheet_persist_ch_cleared);
            }
        });

        volSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (ignoreSeek[0] || !fromUser) return;
                if (!isSameSong.getAsBoolean()) {
                    if (dialogRef[0] != null) dialogRef[0].dismiss();
                    return;
                }
                JNIHandler.setChannelVolumeOverride(ch, progress);
                volLabel.setText(context.getString(R.string.mixer_sheet_vol_label, progress));
                volAutoBtn.setAlpha(1f);
                volAutoBtn.setEnabled(true);
                ViewCompat.setBackgroundTintList(volAutoBtn, ColorStateList.valueOf(primaryContainer));
                volAutoBtn.setTextColor(onPrimaryContainer);
                refreshPersistFooter.run();
                if (onStateChanged != null) onStateChanged.run();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        volAutoBtn.setOnClickListener(v -> {
            if (!isSameSong.getAsBoolean()) {
                if (dialogRef[0] != null) dialogRef[0].dismiss();
                return;
            }
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            JNIHandler.clearChannelVolumeOverride(ch);
            refreshHeader.run();
        });

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                searchQuery[0] = s != null ? s.toString() : "";
                if (searchClear != null) {
                    searchClear.setVisibility(searchQuery[0].trim().isEmpty() ? View.GONE : View.VISIBLE);
                }
                if (activeTab[0] == MODE_EXTERNAL) {
                    filterExternalList.run();
                } else {
                    rebuildGmList.run();
                }
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        listView.setOnItemClickListener((parent, view, position, id) -> {
            if (!isSameSong.getAsBoolean()) {
                if (dialogRef[0] != null) dialogRef[0].dismiss();
                return;
            }
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            if (activeTab[0] == MODE_EXTERNAL) {
                if (position < 0 || position >= visibleExtCandidates.size()) return;
                final SoundfontCatalog.SwapCandidate chosen = visibleExtCandidates.get(position);
                instCleared.set(false);
                lastGmProgram.set(-1);
                final int myGen = applyGen.incrementAndGet();
                statusText.setText(context.getString(R.string.mixer_sf2_applying, chosen.shortSource));
                statusText.setVisibility(View.VISIBLE);
                WORKER.execute(() -> {
                    if (myGen != applyGen.get()) return;
                    if (!isSameSong.getAsBoolean()) {
                        main.post(() -> {
                            if (!dismissed[0] && !isHostDestroyed.getAsBoolean() && dialogRef[0] != null) dialogRef[0].dismiss();
                        });
                        return;
                    }
                    boolean ok = SoundfontCatalog.applyCandidate(appCtx, ch, chosen);
                    final boolean restored;
                    if (myGen != applyGen.get() && isSameSong.getAsBoolean()) {
                        int gmProg = lastGmProgram.get();
                        if (instCleared.get()) {
                            JNIHandler.clearChannelProgramOverride(ch);
                            restored = true;
                        } else if (gmProg >= 0) {
                            JNIHandler.setChannelProgramOverride(ch, gmProg);
                            restored = true;
                        } else {
                            restored = false;
                        }
                    } else {
                        restored = false;
                    }
                    main.post(() -> {
                        if (dismissed[0] || isHostDestroyed.getAsBoolean() || !isSameSong.getAsBoolean()) return;
                        if (myGen == applyGen.get()) {
                            statusText.setVisibility(View.GONE);
                            if (!ok) {
                                Toast.makeText(context, R.string.mixer_sf2_apply_failed, Toast.LENGTH_SHORT).show();
                            }
                            refreshHeader.run();
                        } else if (restored) {
                            refreshHeader.run();
                        }
                    });
                });
            } else {
                if (position < 0 || position >= visibleGmPrograms.size()) return;
                applyGen.incrementAndGet();
                int chosenProg = visibleGmPrograms.get(position);
                instCleared.set(false);
                lastGmProgram.set(chosenProg);
                JNIHandler.setChannelProgramOverride(ch, chosenProg);
                refreshHeader.run();
            }
        });

        String initialTitle = context.getString(R.string.mixer_sheet_title, ch + 1, cleanNames[safeOrigProg]);
        AlertDialog dialog = new MaterialAlertDialogBuilder(context)
                .setTitle(initialTitle)
                .setView(root)
                .create();
        dialogRef[0] = dialog;
        dialog.setOnDismissListener(d -> dismissed[0] = true);

        if (footerResetInstBtn != null) {
            footerResetInstBtn.setOnClickListener(v -> {
                if (!isSameSong.getAsBoolean()) {
                    dialog.dismiss();
                    return;
                }
                applyGen.incrementAndGet();
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                instCleared.set(true);
                lastGmProgram.set(-1);
                applyGen.incrementAndGet();
                if (activeTab[0] == MODE_EXTERNAL) filterExternalList.run(); else statusText.setVisibility(View.GONE);
                JNIHandler.clearChannelProgramOverride(ch);
                refreshHeader.run();
            });
        }
        final boolean[] saving = {false};
        if (footerSaveBtn != null) {
            footerSaveBtn.setOnClickListener(v -> {
                if (saving[0]) return;
                if (!isSameSong.getAsBoolean()) {
                    dialog.dismiss();
                    return;
                }
                saving[0] = true;
                footerSaveBtn.setEnabled(false);
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                boolean hasAny = JNIHandler.hasAnyChannelOverride();
                boolean hasSaved = savedPresetRef[0] != null && !savedPresetRef[0].isEmpty();
                if (!hasAny && hasSaved) {
                    SongMixPresetStore.deleteAsync(appCtx, openingSongPath, (SongMixPresetStore.DeleteCallback) ok -> main.post(() -> {
                        saving[0] = false;
                        if (ok) {
                            savedPresetRef[0] = null;
                        }
                        Toast.makeText(appCtx, ok ? R.string.mixer_clear_saved_done : R.string.mixer_clear_saved_failed, Toast.LENGTH_SHORT).show();
                        if (isHostDestroyed.getAsBoolean()) return;
                        if (!dismissed[0]) {
                            refreshHeader.run();
                        } else if (onStateChanged != null) {
                            onStateChanged.run();
                        }
                    }));
                    return;
                }
                SongMixPresetStore.saveCurrentRuntimeAsync(appCtx, openingSongPath, null, (SongMixPresetStore.SaveCallback) (ok, saved) -> main.post(() -> {
                    saving[0] = false;
                    if (ok) {
                        savedPresetRef[0] = saved;
                    }
                    Toast.makeText(appCtx, ok ? R.string.mixer_save_done : R.string.mixer_save_failed, Toast.LENGTH_SHORT).show();
                    if (isHostDestroyed.getAsBoolean()) return;
                    if (!dismissed[0]) {
                        refreshHeader.run();
                    } else if (onStateChanged != null) {
                        onStateChanged.run();
                    }
                }));
            });
        }
        if (footerExportCfgBtn != null) {
            footerExportCfgBtn.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                dialog.dismiss();
                MixToCfgExportDialog.show(context, onStateChanged);
            });
        }
        if (footerCloseBtn != null) {
            footerCloseBtn.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                dialog.dismiss();
            });
        }

        applyTab.run();
        refreshHeader.run();
        if (context.getResources().getConfiguration().orientation
                != android.content.res.Configuration.ORIENTATION_LANDSCAPE && listView != null) {
            android.util.DisplayMetrics dm = context.getResources().getDisplayMetrics();
            int defaultListH = Math.round(216 * dp);
            int maxCompactH = Math.round(dm.heightPixels * 0.32f);
            if (maxCompactH > 0 && maxCompactH < defaultListH) {
                ViewGroup.LayoutParams lp = listView.getLayoutParams();
                if (lp != null) {
                    lp.height = Math.max(Math.round(120 * dp), maxCompactH);
                    listView.setLayoutParams(lp);
                }
            }
        }
        dialog.show();
        if (context.getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                && dialog.getWindow() != null) {
            android.util.DisplayMetrics dm = context.getResources().getDisplayMetrics();
            int targetW = Math.min(Math.round(dm.widthPixels * 0.92f), Math.round(640 * dp));
            dialog.getWindow().setLayout(targetW, ViewGroup.LayoutParams.WRAP_CONTENT);
        }

        SongMixPresetStore.loadAsync(appCtx, openingSongPath, preset -> main.post(() -> {
            if (dismissed[0] || isHostDestroyed.getAsBoolean() || !isSameSong.getAsBoolean()) return;
            savedPresetRef[0] = preset;
            refreshHeader.run();
        }));

        // Async scan of all available SoundFonts & .cfg files (cached after first open)
        final int loadGen = extLoadGen.incrementAndGet();
        WORKER.execute(() -> {
            List<SoundfontCatalog.SourceItem> sources = SoundfontCatalog.discoverSources(appCtx, isFluid);
            List<SoundfontCatalog.SwapCandidate> candidates = SoundfontCatalog.findCandidates(
                    appCtx, sources, targetBank, safeOrigProg, drum,
                    false, null, !isFluid);
            int sameCount = 0;
            for (SoundfontCatalog.SwapCandidate c : candidates) {
                if (c.matchTier <= 2) sameCount++;
            }
            final int sameMatchCount = sameCount;
            main.post(() -> {
                if (dismissed[0] || isHostDestroyed.getAsBoolean() || loadGen != extLoadGen.get() || !isSameSong.getAsBoolean()) return;
                allSources.clear();
                allSources.addAll(sources);
                rawExtCandidates.clear();
                rawExtCandidates.addAll(candidates);
                extLoaded[0] = true;
                if (sameMatchCount > 0) {
                    tabExternal.setText(appCtx.getString(R.string.mixer_tab_sf2_cfg_count, sameMatchCount));
                }
                if (activeTab[0] == MODE_EXTERNAL) {
                    rebuildChipsRef[0].run();
                    filterExternalList.run();
                }
            });
        });

        return dialog;
    }

    private static void addChip(Context context, LinearLayout row, float dp, String label, boolean selected,
                                int primaryContainer, int onPrimaryContainer, int surfaceColor, int textColor,
                                Runnable onClick) {
        TextView chip = new TextView(context);
        chip.setText(label);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        chip.setGravity(Gravity.CENTER);
        chip.setSingleLine(true);
        chip.setEllipsize(TextUtils.TruncateAt.END);
        chip.setMaxWidth(Math.round(140 * dp));
        chip.setBackgroundResource(R.drawable.bg_studio_chip);
        chip.setPadding(Math.round(10 * dp), 0, Math.round(10 * dp), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, Math.round(30 * dp));
        lp.setMarginEnd(Math.round(5 * dp));
        chip.setLayoutParams(lp);
        chip.setSelected(selected);
        ViewCompat.setBackgroundTintList(chip, ColorStateList.valueOf(selected ? primaryContainer : surfaceColor));
        chip.setTextColor(selected ? onPrimaryContainer : textColor);
        chip.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            onClick.run();
        });
        row.addView(chip);
    }

    private static final class ExternalCandidateAdapter extends BaseAdapter {
        private final Context context;
        private final List<SoundfontCatalog.SwapCandidate> items;
        private final int ch;
        private final int highlightBg;
        private final int highlightFg;
        private final int normalFg;
        private final int subFg;
        private final float dp;

        ExternalCandidateAdapter(Context context, List<SoundfontCatalog.SwapCandidate> items, int ch,
                                 int highlightBg, int highlightFg, int normalFg, int subFg) {
            this.context = context;
            this.items = items;
            this.ch = ch;
            this.highlightBg = highlightBg;
            this.highlightFg = highlightFg;
            this.normalFg = normalFg;
            this.subFg = subFg;
            this.dp = context.getResources().getDisplayMetrics().density;
        }

        @Override public int getCount() { return items.size(); }
        @Override public SoundfontCatalog.SwapCandidate getItem(int position) { return items.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            TextView titleTv;
            TextView subTv;
            TextView badgeTv;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof TextView[]) {
                row = (LinearLayout) convertView;
                TextView[] holder = (TextView[]) convertView.getTag();
                titleTv = holder[0];
                subTv = holder[1];
                badgeTv = holder[2];
            } else {
                row = new LinearLayout(context);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(Math.round(12 * dp), Math.round(7 * dp), Math.round(12 * dp), Math.round(7 * dp));

                LinearLayout textCol = new LinearLayout(context);
                textCol.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                textCol.setLayoutParams(colLp);

                titleTv = new TextView(context);
                titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                titleTv.setSingleLine(true);
                titleTv.setEllipsize(TextUtils.TruncateAt.END);
                textCol.addView(titleTv);

                subTv = new TextView(context);
                subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                subTv.setSingleLine(true);
                subTv.setEllipsize(TextUtils.TruncateAt.END);
                textCol.addView(subTv);

                badgeTv = new TextView(context);
                badgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                badgeTv.setTypeface(Typeface.DEFAULT_BOLD);
                badgeTv.setPadding(Math.round(8 * dp), 0, 0, 0);

                row.addView(textCol);
                row.addView(badgeTv);
                row.setTag(new TextView[]{titleTv, subTv, badgeTv});
            }

            SoundfontCatalog.SwapCandidate c = items.get(position);
            String activeKey = JNIHandler.getChannelExternalKey(ch);
            boolean isActive = JNIHandler.isChannelInstOverridden(ch) && c.key.equals(activeKey);

            row.setBackgroundColor(isActive ? highlightBg : Color.TRANSPARENT);
            String title = c.presetName.isEmpty() ? ("#" + String.format(Locale.US, "%03d", c.sfPreset)) : c.presetName;
            titleTv.setText(title);
            titleTv.setTextColor(isActive ? highlightFg : normalFg);
            titleTv.setTypeface(isActive ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            subTv.setText(context.getString(R.string.info_separator_format, c.sourceName, c.detailTag));
            subTv.setTextColor(isActive ? highlightFg : subFg);

            if (isActive) {
                badgeTv.setText("✓");
                badgeTv.setTextColor(highlightFg);
                badgeTv.setVisibility(View.VISIBLE);
            } else if (c.matchTier == 0) {
                badgeTv.setText(context.getString(R.string.channel_swap_exact_badge));
                badgeTv.setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.brand_info));
                badgeTv.setVisibility(View.VISIBLE);
            } else {
                badgeTv.setVisibility(View.GONE);
            }
            return row;
        }
    }

    private static final class GmInstrumentAdapter extends BaseAdapter {
        private final Context context;
        private final String[] names;
        private final List<Integer> visiblePrograms;
        private final int ch;
        private final int originalProgram;
        private final int highlightBg;
        private final int highlightFg;
        private final int normalFg;
        private final float dp;

        GmInstrumentAdapter(Context context, String[] names, List<Integer> visiblePrograms,
                            int ch, int originalProgram, int highlightBg, int highlightFg, int normalFg) {
            this.context = context;
            this.names = names;
            this.visiblePrograms = visiblePrograms;
            this.ch = ch;
            this.originalProgram = originalProgram;
            this.highlightBg = highlightBg;
            this.highlightFg = highlightFg;
            this.normalFg = normalFg;
            this.dp = context.getResources().getDisplayMetrics().density;
        }

        @Override public int getCount() { return visiblePrograms.size(); }
        @Override public Integer getItem(int position) { return visiblePrograms.get(position); }
        @Override public long getItemId(int position) { return visiblePrograms.get(position); }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView tv;
            if (convertView instanceof TextView) {
                tv = (TextView) convertView;
            } else {
                tv = new TextView(context);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                tv.setGravity(Gravity.CENTER_VERTICAL);
                tv.setPadding(Math.round(12 * dp), Math.round(9 * dp), Math.round(12 * dp), Math.round(9 * dp));
            }
            int prog = visiblePrograms.get(position);
            boolean overridden = JNIHandler.isChannelInstOverridden(ch);
            boolean hasExternal = JNIHandler.getChannelExternalKey(ch) != null;
            int activeProg = overridden ? JNIHandler.getChannelProgram(ch) : originalProgram;
            boolean isCurrent = !hasExternal && (prog == activeProg);
            boolean isOrig = (prog == originalProgram);

            StringBuilder sb = new StringBuilder();
            sb.append(String.format(Locale.US, "%03d  ", prog)).append(names[prog]);
            if (isCurrent && overridden) {
                sb.append("  ✓");
            } else if (isOrig) {
                sb.append("  •");
            }
            tv.setText(sb.toString());
            tv.setTypeface(isCurrent ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            tv.setBackgroundColor(isCurrent ? highlightBg : Color.TRANSPARENT);
            tv.setTextColor(isCurrent ? highlightFg : normalFg);
            return tv;
        }
    }
}
