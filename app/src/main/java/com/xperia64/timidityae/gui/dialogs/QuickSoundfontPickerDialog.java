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
import android.content.Intent;
import android.content.SharedPreferences;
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
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;

import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.TimidityActivity;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.synth.EngineManager;
import com.xperia64.timidityae.util.AppBroadcast;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.DefaultSoundfontInstaller;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.ObjectSerializer;
import com.xperia64.timidityae.util.SettingsStorage;
import com.xperia64.timidityae.util.SoundfontCatalog;
import com.xperia64.timidityae.util.SoundfontVault;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Quick real-time .cfg / .sf2 / .sf3 switcher accessible directly from the player top bar.
 *
 * <p>Preserves the user's configured SoundFont list by commenting out non-selected entries
 * with {@code '#'} rather than erasing them, enables the chosen entry, updates
 * {@link SettingsStorage}, and triggers a seamless live engine reload that keeps the
 * current playback position, play/pause state, and per-song channel overrides.</p>
 */
public final class QuickSoundfontPickerDialog {

    private static final int FILTER_ALL = 0;
    private static final int FILTER_CFG = 1;
    private static final int FILTER_SF2 = 2;

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "quick-sf-picker-io");
        t.setDaemon(true);
        return t;
    });

    private QuickSoundfontPickerDialog() {}

    public static AlertDialog show(final Context context, final Runnable onManageSoundfonts) {
        if (context == null) return null;
        if (context instanceof android.app.Activity) {
            android.app.Activity act = (android.app.Activity) context;
            if (act.isFinishing() || act.isDestroyed()) return null;
        }
        if (JNIHandler.isExportingWav()) {
            Toast.makeText(context, R.string.sf_quick_export_busy, Toast.LENGTH_SHORT).show();
            return null;
        }

        final Context appCtx = context.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        final com.xperia64.timidityae.synth.SynthesisEngine activeEngine = EngineManager.active(appCtx);
        final boolean isFluid = activeEngine != null && EngineManager.ID_FLUIDSYNTH.equals(activeEngine.id());
        final String engineName = activeEngine != null ? activeEngine.displayName() : "";
        final float dp = context.getResources().getDisplayMetrics().density;
        final boolean isLand = context.getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        int padH = Math.round(16 * dp);
        root.setPadding(padH, Math.round((isLand ? 4 : 8) * dp), padH, Math.round(4 * dp));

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

        // Current engine + active SoundFont header
        TextView currentTv = new TextView(context);
        currentTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        currentTv.setTextColor(secondaryTextColor);
        currentTv.setSingleLine(true);
        currentTv.setEllipsize(TextUtils.TruncateAt.END);
        currentTv.setText(context.getString(R.string.sf_quick_current, engineName, "-"));
        root.addView(currentTv);

        final int warningColor = ContextCompat.getColor(context, R.color.brand_warning);
        final int infoColor = ContextCompat.getColor(context, R.color.brand_info);

        if (SettingsStorage.manualConfig) {
            TextView manualTv = new TextView(context);
            manualTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            manualTv.setTextColor(warningColor);
            manualTv.setPadding(0, Math.round(4 * dp), 0, 0);
            manualTv.setText(R.string.sf_quick_manual_note);
            root.addView(manualTv);
        }

        if (JNIHandler.hasAnyChannelOverride()) {
            TextView ovTv = new TextView(context);
            ovTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            ovTv.setTextColor(infoColor);
            ovTv.setPadding(0, Math.round(3 * dp), 0, 0);
            ovTv.setText(R.string.sf_quick_overrides_note);
            root.addView(ovTv);
        }

        final TextView multiReplaceTv = new TextView(context);
        multiReplaceTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        multiReplaceTv.setTextColor(secondaryTextColor);
        multiReplaceTv.setPadding(0, Math.round(3 * dp), 0, 0);
        multiReplaceTv.setText(R.string.sf_quick_multi_replace_note);
        multiReplaceTv.setVisibility(View.GONE);
        root.addView(multiReplaceTv);

        // Quick search filter row
        LinearLayout searchRow = new LinearLayout(context);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams sRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sRowLp.topMargin = Math.round(6 * dp);
        searchRow.setLayoutParams(sRowLp);

        final EditText searchInput = new EditText(context);
        searchInput.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        searchInput.setMinHeight(Math.round(38 * dp));
        searchInput.setBackgroundResource(R.drawable.bg_studio_search);
        searchInput.setHint(R.string.sf_quick_search_hint);
        searchInput.setTextColor(defaultTextColor);
        searchInput.setHintTextColor(secondaryTextColor);
        searchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        searchInput.setSingleLine(true);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        searchInput.setPadding(Math.round(12 * dp), Math.round(6 * dp), Math.round(12 * dp), Math.round(6 * dp));
        searchRow.addView(searchInput);

        final ImageButton searchClear = new ImageButton(context);
        LinearLayout.LayoutParams clrLp = new LinearLayout.LayoutParams(Math.round(38 * dp), Math.round(38 * dp));
        clrLp.setMarginStart(Math.round(2 * dp));
        searchClear.setLayoutParams(clrLp);
        searchClear.setBackgroundResource(android.R.color.transparent);
        searchClear.setImageResource(R.drawable.ic_studio_close);
        searchClear.setColorFilter(secondaryTextColor);
        searchClear.setContentDescription(context.getString(R.string.fb_search_clear));
        searchClear.setVisibility(View.GONE);
        searchClear.setOnClickListener(v -> searchInput.setText(""));
        searchRow.addView(searchClear);
        root.addView(searchRow);

        // Filter chip row: All / CFG / SF2
        HorizontalScrollView filterScroll = new HorizontalScrollView(context);
        filterScroll.setHorizontalScrollBarEnabled(false);
        filterScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fLp.topMargin = Math.round(8 * dp);
        filterScroll.setLayoutParams(fLp);
        final LinearLayout filterRow = new LinearLayout(context);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setGravity(Gravity.CENTER_VERTICAL);
        filterScroll.addView(filterRow);
        root.addView(filterScroll);

        // Fixed-height container so AlertDialog measures full list height at show() time
        // (avoids GONE->VISIBLE clipping of bottom rows on cold open).
        int listHeightPx = isLand
                ? Math.max(Math.round(140 * dp), Math.min(Math.round(210 * dp),
                        Math.round(context.getResources().getDisplayMetrics().heightPixels * 0.44f)))
                : Math.round(300 * dp);
        FrameLayout listContainer = new FrameLayout(context);
        LinearLayout.LayoutParams containerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, listHeightPx);
        containerLp.topMargin = Math.round((isLand ? 6 : 8) * dp);
        listContainer.setLayoutParams(containerLp);

        // Status text (scanning / empty)
        final TextView statusTv = new TextView(context);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        statusTv.setTextColor(secondaryTextColor);
        statusTv.setGravity(Gravity.CENTER);
        statusTv.setPadding(0, Math.round(14 * dp), 0, Math.round(14 * dp));
        statusTv.setText(R.string.sf_quick_scanning);
        statusTv.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Selectable source list
        final ListView listView = new ListView(context);
        listView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        listView.setBackgroundResource(R.drawable.bg_studio_card);
        listView.setDividerHeight(Math.max(1, Math.round(0.5f * dp)));
        listView.setScrollbarFadingEnabled(false);
        listView.setVisibility(View.INVISIBLE);

        listContainer.addView(listView);
        listContainer.addView(statusTv);
        root.addView(listContainer);

        final int[] activeFilter = {FILTER_ALL};
        final java.util.concurrent.atomic.AtomicBoolean dismissed = new java.util.concurrent.atomic.AtomicBoolean(false);
        final boolean[] loaded = {false};
        final List<PickerRow> allItems = new ArrayList<>();
        final List<PickerRow> visibleItems = new ArrayList<>();
        final String[] singleActiveKeyRef = {null}; final String[] builtInKeyRef = {null};

        final SourceAdapter adapter = new SourceAdapter(
                context, visibleItems, singleActiveKeyRef, builtInKeyRef,
                primaryContainer, onPrimaryContainer, defaultTextColor, secondaryTextColor, infoColor);
        listView.setAdapter(adapter);

        final String[] searchQuery = {""};
        final Runnable applyFilter = () -> {
            visibleItems.clear();
            String q = searchQuery[0];
            for (PickerRow rowItem : allItems) {
                if (activeFilter[0] == FILTER_CFG && !rowItem.item.isCfg) continue;
                if (activeFilter[0] == FILTER_SF2 && (rowItem.item.isCfg || (!rowItem.item.displayName.toLowerCase(Locale.ROOT).endsWith(".sf2") && !rowItem.item.isSf3))) continue;
                if (!q.isEmpty() && !rowItem.item.displayName.toLowerCase(Locale.ROOT).contains(q)) continue;
                visibleItems.add(rowItem);
            }
            adapter.notifyDataSetChanged();
            if (!loaded[0]) {
                statusTv.setText(R.string.sf_quick_scanning);
                statusTv.setVisibility(View.VISIBLE);
                listView.setVisibility(View.INVISIBLE);
            } else if (visibleItems.isEmpty()) {
                statusTv.setText(R.string.sf_quick_empty);
                statusTv.setVisibility(View.VISIBLE);
                listView.setVisibility(View.INVISIBLE);
            } else {
                statusTv.setVisibility(View.GONE);
                listView.setVisibility(View.VISIBLE);
                listView.requestLayout();
            }
        };

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                String raw = s != null ? s.toString().trim() : "";
                searchClear.setVisibility(raw.isEmpty() ? View.GONE : View.VISIBLE);
                searchQuery[0] = raw.toLowerCase(Locale.ROOT);
                applyFilter.run();
            }
        });

        final Runnable[] rebuildFiltersRef = new Runnable[1];
        rebuildFiltersRef[0] = () -> {
            int totalCount = allItems.size();
            int cfgCount = 0;
            int sfCount = 0;
            for (PickerRow rowItem : allItems) {
                if (rowItem.item.isCfg) cfgCount++;
                else if (rowItem.item.displayName.toLowerCase(Locale.ROOT).endsWith(".sf2") || rowItem.item.isSf3) sfCount++;
            }
            String allLabel = context.getString(R.string.sf_quick_filter_all)
                    + (loaded[0] ? " (" + totalCount + ")" : "");
            String cfgLabel = context.getString(R.string.sf_quick_filter_cfg)
                    + (loaded[0] ? " (" + cfgCount + ")" : "");
            String sfLabel = context.getString(R.string.sf_quick_filter_sf2)
                    + (loaded[0] ? " (" + sfCount + ")" : "");
            filterRow.removeAllViews();
            addChip(context, filterRow, dp, allLabel,
                    activeFilter[0] == FILTER_ALL, primaryContainer, onPrimaryContainer, defaultSurfaceColor, defaultTextColor,
                    () -> { activeFilter[0] = FILTER_ALL; rebuildFiltersRef[0].run(); applyFilter.run(); listView.setSelection(0); });
            addChip(context, filterRow, dp, cfgLabel,
                    activeFilter[0] == FILTER_CFG, primaryContainer, onPrimaryContainer, defaultSurfaceColor, defaultTextColor,
                    () -> { activeFilter[0] = FILTER_CFG; rebuildFiltersRef[0].run(); applyFilter.run(); listView.setSelection(0); });
            addChip(context, filterRow, dp, sfLabel,
                    activeFilter[0] == FILTER_SF2, primaryContainer, onPrimaryContainer, defaultSurfaceColor, defaultTextColor,
                    () -> { activeFilter[0] = FILTER_SF2; rebuildFiltersRef[0].run(); applyFilter.run(); listView.setSelection(0); });
        };
        rebuildFiltersRef[0].run();

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.sf_quick_title)
                .setView(root)
                .setNegativeButton(android.R.string.cancel, null);
        if (onManageSoundfonts != null) {
            builder.setNeutralButton(R.string.sf_quick_manage, (d, which) -> onManageSoundfonts.run());
        }
        final AlertDialog dialog = builder.create();
        dialog.setOnDismissListener(d -> dismissed.set(true));

        listView.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= visibleItems.size()) return;
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            if (JNIHandler.isExportingWav()) {
                Toast.makeText(context, R.string.sf_quick_export_busy, Toast.LENGTH_SHORT).show();
                return;
            }
            final PickerRow chosenRow = visibleItems.get(position);
            final SoundfontCatalog.SourceItem chosen = chosenRow.item;
            if (chosenRow.problem != 0) {
                Toast.makeText(context, chosenRow.problem, Toast.LENGTH_LONG).show();
                return;
            }
            // No-op if already the sole active SoundFont in managed mode
            if (!SettingsStorage.manualConfig && singleActiveKeyRef[0] != null
                    && singleActiveKeyRef[0].equals(chosenRow.normKey)) {
                if (!dismissed.compareAndSet(false, true)) return; dialog.dismiss();
                return;
            }
            if (!dismissed.compareAndSet(false, true)) return; dialog.dismiss();
            applyQuickSelectionAsync(context, main, chosen);
        });

        dialog.show();
        if (isLand && dialog.getWindow() != null) {
            android.util.DisplayMetrics dm = context.getResources().getDisplayMetrics();
            int targetW = Math.min(Math.round(dm.widthPixels * 0.88f), Math.round(600 * dp));
            dialog.getWindow().setLayout(targetW, android.view.WindowManager.LayoutParams.WRAP_CONTENT);
        }

        // Async load of SoundFont manager list (falls back to library/built-in only if manager list is empty)
        WORKER.execute(() -> {
            try {
            final String activeSummary = SoundfontVault.activeSummary(appCtx);
            final String singleKey = resolveSingleActiveKey(appCtx); final String builtInKeyResolved = normalizeKey(DefaultSoundfontInstaller.getDefaultSoundfontFile(appCtx.getFilesDir()).getAbsolutePath());
            List<SoundfontCatalog.SourceItem> configured = SoundfontCatalog.listConfiguredSources(appCtx, isFluid);
            List<SoundfontCatalog.SourceItem> list;
            if (!configured.isEmpty()) {
                list = new ArrayList<>(configured);
            } else {
                list = new ArrayList<>(SoundfontCatalog.discoverSources(appCtx, isFluid));
                // Ensure built-in TimGM6mb.sf2 is offered as a reliable fallback when list is empty
                File builtIn = DefaultSoundfontInstaller.getDefaultSoundfontFile(appCtx.getFilesDir());
                String builtInKey = normalizeKey(builtIn.getAbsolutePath());
                boolean hasBuiltIn = false;
                for (SoundfontCatalog.SourceItem item : list) {
                    if (builtInKey.equals(normalizeKey(item.ref))
                            || DefaultSoundfontInstaller.DEFAULT_SOUNDFONT_FILENAME.equalsIgnoreCase(item.displayName)) {
                        hasBuiltIn = true;
                        break;
                    }
                }
                if (!hasBuiltIn) {
                    list.add(new SoundfontCatalog.SourceItem(
                            builtIn.getAbsolutePath(),
                            DefaultSoundfontInstaller.DEFAULT_SOUNDFONT_FILENAME,
                            false, false, false, builtIn.isFile() ? builtIn.length() : -1L));
                }
            }
            final List<PickerRow> rows = new ArrayList<>(list.size());
            for (SoundfontCatalog.SourceItem item : list) {
                String lower = item.displayName.toLowerCase(Locale.ROOT);
                int problem = item.isSf3 && !isFluid ? R.string.sf_needs_fluid :
                        (!item.isCfg && !item.isSf3 && !lower.endsWith(".sf2") ? R.string.sf_not_switchable : 0);
                rows.add(new PickerRow(item, normalizeKey(item.ref), problem));
            }
            main.post(() -> {
                if (dismissed.get()) return;
                currentTv.setText(appCtx.getString(R.string.sf_quick_current, engineName,
                        activeSummary.isEmpty() ? "-" : activeSummary));
                singleActiveKeyRef[0] = singleKey; builtInKeyRef[0] = builtInKeyResolved;
                int activeCount = 0;
                for (PickerRow r : rows) {
                    if (r.item.activeInConfig) activeCount++;
                }
                multiReplaceTv.setVisibility(!SettingsStorage.manualConfig && singleKey == null && activeCount > 1
                        ? View.VISIBLE : View.GONE);
                allItems.clear();
                allItems.addAll(rows);
                loaded[0] = true;
                rebuildFiltersRef[0].run();
                applyFilter.run();
                if (singleKey != null) {
                    for (int idx = 0; idx < visibleItems.size(); idx++) {
                        if (singleKey.equals(visibleItems.get(idx).normKey)) {
                            final int scrollIdx = Math.max(0, idx - 1);
                            listView.post(() -> listView.setSelection(scrollIdx));
                            break;
                        }
                    }
                }
            });
            // Publish the full list immediately, then probe grants and missing sizes off the UI thread.
            // Batch UI updates to avoid spamming notifyDataSetChanged() while the user scrolls.
            List<SoundfontVault.Entry> library = null;
            final List<PickerRow> pendingRows = new ArrayList<>();
            final List<Integer> pendingProblems = new ArrayList<>();
            final List<Long> pendingSizes = new ArrayList<>();
            long lastFlush = android.os.SystemClock.uptimeMillis();
            for (PickerRow row : rows) {
                if (dismissed.get()) break;
                String ref = row.item.ref;
                boolean builtIn = isBuiltInRef(appCtx, ref);
                String readable = null;
                boolean accessLost = false;
                if (!builtIn && (row.problem == 0 || row.sizeBytes <= 0)) {
                    readable = SoundfontVault.readableReference(appCtx, ref, java.util.Collections.emptyList());
                    if (readable == null && !ref.startsWith("content://")) {
                        if (library == null) library = SoundfontVault.listLibraryFast(appCtx);
                        readable = SoundfontVault.readableReference(appCtx, ref, library);
                    }
                    if (readable == null && row.problem == 0) {
                        accessLost = true;
                    }
                }
                final long resolvedSize = (!accessLost && row.sizeBytes <= 0)
                        ? SoundfontVault.resolveByteSize(appCtx, ref, builtIn ? ref : readable, library)
                        : -1L;
                if (accessLost || resolvedSize > 0) {
                    pendingRows.add(row);
                    pendingProblems.add(accessLost ? R.string.sf_access_lost : 0);
                    pendingSizes.add(resolvedSize);
                    long nowTick = android.os.SystemClock.uptimeMillis();
                    if (nowTick - lastFlush >= 180L) {
                        lastFlush = nowTick;
                        final List<PickerRow> batchRows = new ArrayList<>(pendingRows);
                        final List<Integer> batchProblems = new ArrayList<>(pendingProblems);
                        final List<Long> batchSizes = new ArrayList<>(pendingSizes);
                        pendingRows.clear();
                        pendingProblems.clear();
                        pendingSizes.clear();
                        main.post(() -> {
                            if (dismissed.get()) return;
                            for (int bi = 0; bi < batchRows.size(); bi++) {
                                PickerRow br = batchRows.get(bi);
                                int bp = batchProblems.get(bi);
                                long bs = batchSizes.get(bi);
                                if (bp != 0) br.problem = bp;
                                if (bs > 0) br.sizeBytes = bs;
                            }
                            adapter.notifyDataSetChanged();
                        });
                    }
                }
            }
            if (!pendingRows.isEmpty() && !dismissed.get()) {
                final List<PickerRow> batchRows = new ArrayList<>(pendingRows);
                final List<Integer> batchProblems = new ArrayList<>(pendingProblems);
                final List<Long> batchSizes = new ArrayList<>(pendingSizes);
                main.post(() -> {
                    if (dismissed.get()) return;
                    for (int bi = 0; bi < batchRows.size(); bi++) {
                        PickerRow br = batchRows.get(bi);
                        int bp = batchProblems.get(bi);
                        long bs = batchSizes.get(bi);
                        if (bp != 0) br.problem = bp;
                        if (bs > 0) br.sizeBytes = bs;
                    }
                    adapter.notifyDataSetChanged();
                });
            }
            } catch (Exception e) {
                android.util.Log.w("QuickSoundfontPicker", "Quick SoundFont picker load failed", e);
                main.post(() -> {
                    if (dismissed.get()) return;
                    loaded[0] = true;
                    rebuildFiltersRef[0].run();
                    applyFilter.run();
                });
            }
        });

        return dialog;
    }

    /**
     * Pure-Java helper that activates {@code selectedRef} while preserving all other
     * configured SoundFonts as {@code '#'} commented-out entries.
     */
    public static ArrayList<String> buildSingleActiveList(List<String> current, String selectedRef) {
        ArrayList<String> out = new ArrayList<>();
        if (selectedRef == null || selectedRef.trim().isEmpty()) {
            if (current != null) out.addAll(current);
            return out;
        }
        String targetTrim = selectedRef.trim();
        String targetKey = normalizeKey(targetTrim);

        boolean matched = false;
        if (current != null) {
            for (String raw : current) {
                if (raw == null) continue;
                String trimmed = raw.trim();
                if (trimmed.isEmpty()) continue;
                boolean disabled = trimmed.startsWith("#");
                String clean = disabled ? trimmed.substring(1).trim() : trimmed;
                if (clean.isEmpty()) continue;
                boolean same = targetKey.equals(normalizeKey(clean));
                if (same) {
                    if (!matched) {
                        out.add(clean);
                        matched = true;
                    }
                } else {
                    out.add("#" + clean);
                }
            }
        }
        if (!matched) {
            // Append at end so existing SoundFont manager ordering never shifts unexpectedly
            out.add(selectedRef.trim());
        }
        return out;
    }

    private static boolean isBuiltInRef(Context c, String ref) {
        return normalizeKey(DefaultSoundfontInstaller.getDefaultSoundfontFile(c.getFilesDir()).getAbsolutePath())
                .equals(normalizeKey(ref));
    }

    private static void applyQuickSelectionAsync(final Context context, final Handler main,
                                                 final SoundfontCatalog.SourceItem chosen) {
        final Context appCtx = context.getApplicationContext();
        final SharedPreferences prefs = SettingsStorage.prefs(appCtx);
        final String prevRawSf = prefs.getString(Constants.sett_soundfonts, null);
        final boolean prevManual = prefs.getBoolean(Constants.sett_man_config, false);
        WORKER.execute(() -> {
            try {
                // Install built-in TimGM6mb.sf2 if the user picked it before extraction
                File builtIn = DefaultSoundfontInstaller.getDefaultSoundfontFile(appCtx.getFilesDir());
                if (normalizeKey(builtIn.getAbsolutePath()).equals(normalizeKey(chosen.ref)) && !builtIn.isFile()) {
                    DefaultSoundfontInstaller.install(appCtx.getFilesDir(), appCtx.getAssets()::open);
                }
                String readable = SoundfontVault.readableReference(appCtx,chosen.ref,java.util.Collections.emptyList());
                if (readable == null && !chosen.ref.startsWith("content://")) {
                    readable = SoundfontVault.readableReference(appCtx,chosen.ref,SoundfontVault.listLibraryFast(appCtx));
                }
                if (readable == null) {
                    main.post(() -> Toast.makeText(appCtx,R.string.sf_access_lost,Toast.LENGTH_LONG).show());
                    return;
                }
                List<String> currentList = SettingsStorage.getSoundfontList(appCtx);
                ArrayList<String> updatedList = buildSingleActiveList(currentList, chosen.ref);
                String serialized = ObjectSerializer.serialize(updatedList);
                main.post(() -> {
                    if (context instanceof android.app.Activity &&
                            (((android.app.Activity)context).isFinishing() || ((android.app.Activity)context).isDestroyed())) return;
                    if (JNIHandler.isExportingWav()) {
                        Toast.makeText(appCtx,R.string.sf_quick_export_busy,Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (!java.util.Objects.equals(prevRawSf,prefs.getString(Constants.sett_soundfonts,null))
                            || prevManual != prefs.getBoolean(Constants.sett_man_config,false)) {
                        Toast.makeText(appCtx,R.string.sf_list_changed,Toast.LENGTH_SHORT).show();
                        return;
                    }
                    prefs.edit().putString(Constants.sett_soundfonts, serialized)
                            .putBoolean(Constants.sett_man_config, false).apply();
                    SettingsStorage.manualConfig = false;
                    Intent reload = new Intent(Constants.msrv_rec);
                    reload.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_reload_libs);
                    reload.putExtra(Constants.msrv_prev_soundfonts, prevRawSf);
                    reload.putExtra(Constants.msrv_prev_manual_cfg, prevManual);
                    reload.putExtra(Constants.msrv_soundfont_label, chosen.displayName);
                    if (context instanceof TimidityActivity) ((TimidityActivity)context).sendServiceCommand(reload);
                    else AppBroadcast.send(appCtx, reload);
                });
            } catch (Exception e) {
                android.util.Log.w("QuickSoundfontPicker", "Failed to apply selection", e);
                main.post(() -> Toast.makeText(appCtx, R.string.mixer_sf2_apply_failed, Toast.LENGTH_SHORT).show());
            }
        });
    }

    private static String resolveSingleActiveKey(Context appCtx) {
        if (SettingsStorage.manualConfig) return null;
        List<String> configured = SettingsStorage.getSoundfontList(appCtx);
        String sole = null;
        for (String raw : configured) {
            if (raw == null) continue;
            String trimmed = raw.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            if (sole != null) return null; // multiple active SoundFonts stacked
            sole = normalizeKey(trimmed);
        }
        return sole;
    }

    private static String normalizeKey(String ref) {
        if (ref == null) return "";
        if (ref.startsWith("content://")) return ref;
        try {
            return new File(ref).getCanonicalPath();
        } catch (Exception e) {
            return ref;
        }
    }

    private static void addChip(Context context, LinearLayout row, float dp, String label, boolean selected,
                                int primaryContainer, int onPrimaryContainer, int surfaceColor, int textColor,
                                Runnable onClick) {
        TextView chip = new TextView(context);
        chip.setText(label);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        chip.setGravity(Gravity.CENTER);
        chip.setSingleLine(true);
        chip.setBackgroundResource(R.drawable.bg_studio_chip);
        chip.setPadding(Math.round(12 * dp), Math.round(6 * dp), Math.round(12 * dp), Math.round(6 * dp));
        chip.setMinHeight(Math.round(36 * dp));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(Math.round(6 * dp));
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

    static String formatSize(long bytes) {
        if (bytes <= 0) return "";
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format(Locale.US, "%d KB", Math.max(1L, bytes / 1024L));
    }

    private static final class PickerRow {
        final SoundfontCatalog.SourceItem item;
        final String normKey;
        volatile long sizeBytes;
        volatile int problem;
        PickerRow(SoundfontCatalog.SourceItem item, String normKey, int problem) {
            this.problem = problem;
            this.sizeBytes = item.sizeHint;
            this.item = item;
            this.normKey = normKey;
        }
    }

    private static final class SourceAdapter extends BaseAdapter {
        private final Context context;
        private final List<PickerRow> items;
        private final String[] singleActiveKeyRef; private final String[] builtInKeyRef;
        private final int highlightBg;
        private final int highlightFg;
        private final int normalFg;
        private final int subFg;
        private final int activeAccentFg;
        private final float dp;

        SourceAdapter(Context context, List<PickerRow> items, String[] singleActiveKeyRef, String[] builtInKeyRef,
                      int highlightBg, int highlightFg, int normalFg, int subFg, int activeAccentFg) {
            this.context = context;
            this.items = items;
            this.singleActiveKeyRef = singleActiveKeyRef; this.builtInKeyRef = builtInKeyRef;
            this.highlightBg = highlightBg;
            this.highlightFg = highlightFg;
            this.normalFg = normalFg;
            this.subFg = subFg;
            this.activeAccentFg = activeAccentFg;
            this.dp = context.getResources().getDisplayMetrics().density;
        }

        @Override public int getCount() { return items.size(); }
        @Override public PickerRow getItem(int position) { return items.get(position); }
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
                row.setPadding(Math.round(12 * dp), Math.round(9 * dp), Math.round(12 * dp), Math.round(9 * dp));

                LinearLayout col = new LinearLayout(context);
                col.setOrientation(LinearLayout.VERTICAL);
                col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                titleTv = new TextView(context);
                titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                titleTv.setSingleLine(true);
                titleTv.setEllipsize(TextUtils.TruncateAt.END);
                col.addView(titleTv);

                subTv = new TextView(context);
                subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                subTv.setSingleLine(true);
                subTv.setEllipsize(TextUtils.TruncateAt.END);
                col.addView(subTv);

                badgeTv = new TextView(context);
                badgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                badgeTv.setTypeface(Typeface.DEFAULT_BOLD);
                badgeTv.setPadding(Math.round(8 * dp), 0, 0, 0);

                row.addView(col);
                row.addView(badgeTv);
                row.setTag(new TextView[]{titleTv, subTv, badgeTv});
            }

            PickerRow rowItem = items.get(position);
            SoundfontCatalog.SourceItem item = rowItem.item;
            String singleActiveKey = singleActiveKeyRef[0];
            boolean isSoleActive = singleActiveKey != null && singleActiveKey.equals(rowItem.normKey);
            boolean isBuiltIn = builtInKeyRef[0] != null && builtInKeyRef[0].equals(rowItem.normKey);

            row.setBackgroundColor(isSoleActive ? highlightBg : Color.TRANSPARENT);
            titleTv.setText(item.displayName);
            titleTv.setTextColor(isSoleActive ? highlightFg : normalFg);
            titleTv.setTypeface(isSoleActive ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);

            String kind = item.isCfg ? "CFG" : (item.isSf3 ? "SF3" : "SF2");
            String size = formatSize(rowItem.sizeBytes);
            StringBuilder sub = new StringBuilder(kind);
            if (isBuiltIn) {
                sub.append(" · ").append(context.getString(R.string.sf_quick_builtin_badge));
            }
            if (!size.isEmpty()) {
                sub.append(" · ").append(size);
            }
            subTv.setText(rowItem.problem == 0 ? sub.toString() : context.getString(rowItem.problem));
            subTv.setTextColor(rowItem.problem != 0 ? MaterialColors.getColor(row,com.google.android.material.R.attr.colorError,subFg) : isSoleActive ? highlightFg : subFg);

            if (isSoleActive) {
                badgeTv.setText(context.getString(R.string.sf_quick_active_format,
                        context.getString(R.string.sf_quick_active_badge)));
                badgeTv.setTextColor(highlightFg);
                badgeTv.setVisibility(View.VISIBLE);
            } else if (item.activeInConfig) {
                badgeTv.setText("●");
                badgeTv.setTextColor(activeAccentFg);
                badgeTv.setVisibility(View.VISIBLE);
            } else {
                badgeTv.setVisibility(View.GONE);
            }
            return row;
        }
    }
}
