package com.xperia64.timidityae.gui.dialogs;

import android.content.ContentResolver;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.AtomicFile;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import com.xperia64.timidityae.R;
import com.xperia64.timidityae.synth.CfgPrecisionFit;
import com.xperia64.timidityae.synth.CfgRenderSession;
import com.xperia64.timidityae.synth.CfgStudio;
import com.xperia64.timidityae.util.SoundfontVault;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** Android front end for the TiMidity++ precision CFG measurement engine. */
final class CfgStudioDialog implements DefaultLifecycleObserver {
    static final String VOLUME_DATA_PAGE_URL = "https://timidity.s11.xrea.com/storeroom.htm";

    interface OnSaved {
        void saved(String uri, boolean use);
    }

    private static final class Source {
        final String ref, name;

        Source(String ref, String name) {
            this.ref = ref;
            this.name = name;
        }
    }

    private static final class MeasurementOutcome {
        final CfgPrecisionFit.Result fit;
        final List<String> fontNames;
        final List<String> fontRefs;

        MeasurementOutcome(CfgPrecisionFit.Result fit, List<String> fontNames, List<String> fontRefs) {
            this.fit = fit;
            this.fontNames = fontNames;
            this.fontRefs = fontRefs;
        }
    }

    private final AppCompatActivity host;
    private final OnSaved onSaved;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CfgStudioSessionGate sessionGate;
    private final ContentResolver resolver;
    private final AtomicFile tableFile;
    private final AtomicFile nativeFile;
    private final AlertDialog dialog;
    private final Button choose, loadTable, loadNative, clearNative, site, cancel;
    private final EditText levelShift;
    private final Spinner fitModeSpinner;
    private final TextView fitModeDesc;
    private final Button levelReset, levelMinus3, levelPlus3;
    private final LinearLayout sourceList;
    private final TextView sourceHint, tableState, nativeState, levelHint, status;
    private final ProgressBar progress;
    private final ActivityResultLauncher<String[]> pickSf, pickTable, pickNative;
    private final ActivityResultLauncher<String> save;
    private final List<Source> selection = new ArrayList<>();
    private final AtomicBoolean cancelled;
    private Button create;
    private String nativeLabel, tableLabel;
    private CfgStudio.Table table;
    private Set<Integer> nativeAddresses = Collections.emptySet();
    private MeasurementOutcome result;
    private boolean busy, ready;
    private boolean updatingLevelShift;
    private boolean updatingFitMode;
    private CfgPrecisionFit.FitMode fitMode = CfgPrecisionFit.FitMode.PEAK;

    CfgStudioDialog(AppCompatActivity host, List<String> registered, OnSaved onSaved) {
        this.host = host;
        this.onSaved = onSaved;
        resolver = host.getContentResolver();
        tableFile = new AtomicFile(new File(host.getFilesDir(), "cfg-studio-vol8p.csv"));
        nativeFile = new AtomicFile(new File(host.getFilesDir(), "cfg-studio-native.dat"));
        View content = host.getLayoutInflater().inflate(R.layout.cfg_studio, null);
        choose = content.findViewById(R.id.cfgChoose);
        loadTable = content.findViewById(R.id.cfgTable);
        loadNative = content.findViewById(R.id.cfgNative);
        clearNative = content.findViewById(R.id.cfgNativeClear);
        fitModeSpinner = content.findViewById(R.id.cfgFitMode);
        fitModeDesc = content.findViewById(R.id.cfgFitModeDesc);
        levelShift = content.findViewById(R.id.cfgLevelShift);
        levelReset = content.findViewById(R.id.cfgLevelReset);
        levelMinus3 = content.findViewById(R.id.cfgLevelMinus3);
        levelPlus3 = content.findViewById(R.id.cfgLevelPlus3);
        levelHint = content.findViewById(R.id.cfgLevelHint);
        site = content.findViewById(R.id.cfgSite);
        sourceList = content.findViewById(R.id.cfgSourceList);
        sourceHint = content.findViewById(R.id.cfgSourceHint);
        tableState = content.findViewById(R.id.cfgTableState);
        nativeState = content.findViewById(R.id.cfgNativeState);
        status = content.findViewById(R.id.cfgStatus);
        progress = content.findViewById(R.id.cfgProgress);
        cancel = content.findViewById(R.id.cfgCancel);
        dialog = new MaterialAlertDialogBuilder(host).setTitle(R.string.cfg_studio_name)
                .setView(content).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.cfg_studio_start, null).create();
        sessionGate = new CfgStudioSessionGate(
                () -> dialog.isShowing() && !host.isFinishing() && !host.isDestroyed(),
                main::post);
        cancelled = sessionGate.cancelled;
        String key = "cfg-studio-" + UUID.randomUUID();
        pickSf = host.getActivityResultRegistry().register(key + "-sf",
                new ActivityResultContracts.OpenMultipleDocuments(), uris -> {
                    if (uris != null && !uris.isEmpty()) sessionGate.acceptPickerCallback(() -> select(uris));
                });
        pickTable = host.getActivityResultRegistry().register(key + "-table",
                new ActivityResultContracts.OpenDocument(), uri -> {
                    if (uri != null) sessionGate.acceptPickerCallback(() -> importTable(uri));
                });
        pickNative = host.getActivityResultRegistry().register(key + "-native",
                new ActivityResultContracts.OpenDocument(), uri -> {
                    if (uri != null) sessionGate.acceptPickerCallback(() -> importNative(uri));
                });
        save = host.getActivityResultRegistry().register(key + "-save",
                new ActivityResultContracts.CreateDocument("application/octet-stream"), uri -> {
                    if (uri != null && result != null) sessionGate.acceptPickerCallback(() -> write(uri));
                });
        dialog.setOnDismissListener(d -> dispose());
        host.getLifecycle().addObserver(this);
        choose.setOnClickListener(v -> chooseSource());
        loadTable.setOnClickListener(v -> browse(pickTable));
        loadNative.setOnClickListener(v -> browse(pickNative));
        clearNative.setOnClickListener(v -> clearNativeData());
        cancel.setOnClickListener(v -> requestCancel());
        levelReset.setOnClickListener(v -> setLevelPreset(0.0));
        levelMinus3.setOnClickListener(v -> setLevelPreset(-3.0));
        levelPlus3.setOnClickListener(v -> setLevelPreset(3.0));
        levelShift.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                if (!updatingLevelShift) {
                    levelShift.setError(null);
                    updateLevelHint();
                    if (ready) invalidateResultForLevelChange();
                }
            }
        });
        updateLevelHint();
        ArrayAdapter<String> modeAdapter = new ArrayAdapter<>(host,
                android.R.layout.simple_spinner_item,
                new String[]{
                        host.getString(R.string.cfg_studio_mode_peak),
                        host.getString(R.string.cfg_studio_mode_perceptual)
                });
        modeAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        fitModeSpinner.setAdapter(modeAdapter);
        fitModeSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (updatingFitMode) return;
                CfgPrecisionFit.FitMode next = position == 1
                        ? CfgPrecisionFit.FitMode.PERCEPTUAL : CfgPrecisionFit.FitMode.PEAK;
                if (next != fitMode) {
                    fitMode = next;
                    fitModeDesc.setText(fitMode == CfgPrecisionFit.FitMode.PERCEPTUAL
                            ? R.string.cfg_studio_mode_desc_perceptual : R.string.cfg_studio_mode_desc_peak);
                    host.getSharedPreferences("cfg_studio", AppCompatActivity.MODE_PRIVATE)
                            .edit().putString("fit_mode", fitMode == CfgPrecisionFit.FitMode.PERCEPTUAL ? "perceptual" : "peak").apply();
                    if (ready) invalidateResultForLevelChange();
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });
        site.setOnClickListener(v -> SetupGuideDialog.openExternalUrl(host, VOLUME_DATA_PAGE_URL));
    }

    void show() {
        if (host.isFinishing() || host.isDestroyed()) {
            dispose();
            return;
        }
        dialog.show();
        create = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        if (create != null) {
            create.setOnClickListener(v -> {
                if (result == null) startPrecision();
                else chooseOutput();
            });
        }
        setBusy(true, R.string.cfg_studio_processing, false);
        runWorker(this::loadInitialState);
    }

    private boolean alive() {
        return sessionGate.isAlive();
    }

    private void post(Runnable action) {
        sessionGate.postUi(action);
    }

    private void runWorker(Runnable task) {
        sessionGate.runWorker(task);
    }

    @Override public void onDestroy(LifecycleOwner owner) {
        dialog.dismiss();
        dispose();
    }

    private void dispose() {
        if (!sessionGate.dispose()) return;
        pickSf.unregister();
        pickTable.unregister();
        pickNative.unregister();
        save.unregister();
        host.getLifecycle().removeObserver(this);
    }

    private void setStatusText(int res) {
        status.setText(res);
    }

    private void setBusy(boolean value, int message) {
        setBusy(value, message, value);
    }

    private void setBusy(boolean value, int message, boolean cancellable) {
        busy = value;
        if (dialog != null) {
            dialog.setCancelable(!value);
            dialog.setCanceledOnTouchOutside(!value);
            android.view.Window win = dialog.getWindow();
            if (win != null) {
                if (value) win.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else win.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        }
        if (!value) {
            sessionGate.resetCancelIfActive();
        }
        progress.setVisibility(value ? View.VISIBLE : View.GONE);
        progress.setIndeterminate(true);
        status.setText(message);
        boolean showCancel = value && cancellable;
        cancel.setVisibility(showCancel ? View.VISIBLE : View.GONE);
        cancel.setEnabled(showCancel && !cancelled.get());
        refresh();
    }

    private void refresh() {
        choose.setEnabled(!busy);
        choose.setText(selection.isEmpty() ? R.string.cfg_studio_choose : R.string.cfg_studio_browse);
        rebuildSourceList();
        loadTable.setEnabled(!busy);
        loadNative.setEnabled(!busy);
        clearNative.setEnabled(!busy);
        clearNative.setVisibility(nativeLabel != null ? View.VISIBLE : View.GONE);
        levelShift.setEnabled(!busy);
        fitModeSpinner.setEnabled(!busy);
        levelReset.setEnabled(!busy);
        levelMinus3.setEnabled(!busy);
        levelPlus3.setEnabled(!busy);
        updateLevelHint();
        site.setEnabled(!busy);
        site.setVisibility(table == null ? View.VISIBLE : View.GONE);
        loadTable.setText(table == null ? R.string.cfg_studio_table : R.string.cfg_studio_table_replace);
        loadNative.setText(nativeLabel == null ? R.string.cfg_studio_native : R.string.cfg_studio_native_replace);
        tableState.setText(table == null
                ? host.getString(R.string.cfg_studio_table_unset)
                : host.getString(R.string.cfg_studio_table_loaded,
                        tableLabel == null ? "vol8p.csv" : tableLabel));
        nativeState.setText(nativeLabel == null
                ? host.getString(R.string.cfg_studio_native_unset)
                : host.getString(R.string.cfg_studio_native_loaded, nativeLabel));
        if (create != null) {
            create.setEnabled(!busy && !selection.isEmpty() && (result != null || table != null));
            create.setText(result == null ? R.string.cfg_studio_start : R.string.cfg_studio_save);
        }
        if (!ready && !busy) {
            status.setText(table == null ? R.string.cfg_studio_table_missing : R.string.cfg_studio_ready);
        }
    }

    private void setLevelPreset(double shiftDb) {
        if (busy) return;
        updatingLevelShift = true;
        levelShift.setText(formatLevelShift(shiftDb));
        levelShift.setError(null);
        updatingLevelShift = false;
        updateLevelHint();
        invalidateResultForLevelChange();
    }

    private void updateLevelHint() {
        String raw = levelShift.getText().toString();
        double shift;
        try {
            shift = CfgPrecisionFit.parseLevelShift(raw);
        } catch (IllegalArgumentException ignored) {
            String message = host.getString(R.string.cfg_studio_bad_level,
                    String.format(Locale.ROOT, "%.1f", CfgPrecisionFit.MIN_LEVEL_SHIFT_DB),
                    String.format(Locale.ROOT, "+%.1f", CfgPrecisionFit.MAX_LEVEL_SHIFT_DB));
            levelHint.setText(message);
            String trimmed = raw.trim();
            if (ready && !trimmed.isEmpty() && !"-".equals(trimmed) && !"+".equals(trimmed)) {
                levelShift.setError(message);
            }
            return;
        }
        levelShift.setError(null);
        levelHint.setText(host.getString(R.string.cfg_studio_level_hint,
                CfgPrecisionFit.targetLufs(shift), CfgPrecisionFit.targetAnchorDb(shift)));
    }

    private void clearNativeData() {
        if (busy) return;
        nativeFile.delete();
        host.getSharedPreferences("cfg_studio", android.content.Context.MODE_PRIVATE)
                .edit().remove("native_name").apply();
        nativeAddresses = Collections.emptySet();
        nativeLabel = null;
        result = null;
        refresh();
        resetSelectionStatus();
    }

    private void invalidateResultForLevelChange() {
        if (result == null) return;
        result = null;
        refresh();
        resetSelectionStatus();
    }

    private String formatLevelShift(double value) {
        if (Math.rint(value) == value) return String.format(Locale.ROOT, "%.1f", value);
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private double readLevelShift() {
        try {
            double value = CfgPrecisionFit.parseLevelShift(levelShift.getText().toString());
            levelShift.setError(null);
            return value;
        } catch (IllegalArgumentException e) {
            String message = host.getString(R.string.cfg_studio_bad_level,
                    String.format(Locale.ROOT, "%.1f", CfgPrecisionFit.MIN_LEVEL_SHIFT_DB),
                    String.format(Locale.ROOT, "+%.1f", CfgPrecisionFit.MAX_LEVEL_SHIFT_DB));
            levelShift.setError(message);
            status.setText(message);
            levelShift.requestFocus();
            throw e;
        }
    }

    private void rebuildSourceList() {
        sourceList.removeAllViews();
        boolean any = !selection.isEmpty();
        boolean many = selection.size() > 1;
        sourceList.setVisibility(any ? View.VISIBLE : View.GONE);
        sourceHint.setVisibility(many ? View.VISIBLE : View.GONE);
        if (!any) return;
        for (int i = 0; i < selection.size(); i++) {
            final int index = i;
            LinearLayout row = new LinearLayout(host);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView label = new TextView(host);
            label.setText(many
                    ? host.getString(R.string.cfg_studio_source_item, i + 1, selection.get(i).name)
                    : selection.get(i).name);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            label.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(label);
            if (many) {
                row.addView(smallControl("↑", R.string.cfg_studio_move_up,
                        !busy && i > 0, () -> moveSelection(index, -1)));
                row.addView(smallControl("↓", R.string.cfg_studio_move_down,
                        !busy && i < selection.size() - 1, () -> moveSelection(index, 1)));
            }
            row.addView(smallControl("×", R.string.cfg_studio_remove_font,
                    !busy, () -> removeSelection(index)));
            sourceList.addView(row);
        }
    }

    private Button smallControl(String text, int description, boolean enabled, Runnable action) {
        Button button = new Button(host, null, android.R.attr.borderlessButtonStyle);
        button.setText(text);
        button.setContentDescription(host.getString(description));
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setPadding(dp(8), 0, dp(8), 0);
        button.setEnabled(enabled);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private int dp(int value) {
        return Math.round(value * host.getResources().getDisplayMetrics().density);
    }

    private void moveSelection(int index, int delta) {
        if (busy || index < 0 || index >= selection.size()) return;
        int target = index + delta;
        if (target < 0 || target >= selection.size()) return;
        Source moved = selection.remove(index);
        selection.add(target, moved);
        result = null;
        refresh();
        resetSelectionStatus();
    }

    private void removeSelection(int index) {
        if (busy || index < 0 || index >= selection.size()) return;
        selection.remove(index);
        result = null;
        refresh();
        resetSelectionStatus();
    }

    private void resetSelectionStatus() {
        if (table == null) setStatusText(R.string.cfg_studio_table_missing);
        else setStatusText(selection.isEmpty() ? R.string.cfg_studio_no_source : R.string.cfg_studio_ready);
    }

    private void loadInitialState() {
        CfgStudio.Table cachedTable = null;
        String cachedTableLabel = null;
        if (tableFile.getBaseFile().exists()) {
            try (InputStream in = tableFile.openRead()) {
                cachedTable = CfgStudio.importTableParsed(in).table;
                String stored = host.getSharedPreferences("cfg_studio", AppCompatActivity.MODE_PRIVATE)
                        .getString("table_name", null);
                cachedTableLabel = stored == null || stored.trim().isEmpty() ? "vol8p.csv" : stored;
            } catch (IOException | RuntimeException ignored) { }
        }
        Set<Integer> cachedNative = Collections.emptySet();
        String cachedNativeLabel = null;
        if (nativeFile.getBaseFile().exists()) {
            String storedName = host.getSharedPreferences("cfg_studio", AppCompatActivity.MODE_PRIVATE)
                    .getString("native_name", "Sc88pro.imd");
            try (InputStream in = nativeFile.openRead()) {
                byte[] bytes = readAll(in);
                cachedNative = CfgStudio.readNativeAddresses(new ByteArrayInputStream(bytes), storedName);
                cachedNativeLabel = storedName;
            } catch (IOException | RuntimeException ignored) { }
        }
        final CfgStudio.Table loadedTable = cachedTable;
        final String loadedTableLabel = cachedTableLabel;
        final Set<Integer> loadedNative = cachedNative;
        final String loadedNativeLabel = cachedNativeLabel;
        double loadedLevelShift = 0.0;
        try {
            loadedLevelShift = CfgPrecisionFit.parseLevelShift(host.getSharedPreferences(
                    "cfg_studio", AppCompatActivity.MODE_PRIVATE).getString("level_shift_db", "0.0"));
        } catch (IllegalArgumentException ignored) { }
        final double initialLevelShift = loadedLevelShift;
        String storedMode = host.getSharedPreferences("cfg_studio", AppCompatActivity.MODE_PRIVATE)
                .getString("fit_mode", "peak");
        final CfgPrecisionFit.FitMode initialFitMode = "perceptual".equalsIgnoreCase(storedMode)
                ? CfgPrecisionFit.FitMode.PERCEPTUAL : CfgPrecisionFit.FitMode.PEAK;
        post(() -> {
            table = loadedTable;
            tableLabel = loadedTableLabel;
            nativeAddresses = loadedNative;
            nativeLabel = loadedNativeLabel;
            updatingFitMode = true;
            fitMode = initialFitMode;
            fitModeSpinner.setSelection(fitMode == CfgPrecisionFit.FitMode.PERCEPTUAL ? 1 : 0, false);
            fitModeDesc.setText(fitMode == CfgPrecisionFit.FitMode.PERCEPTUAL
                    ? R.string.cfg_studio_mode_desc_perceptual : R.string.cfg_studio_mode_desc_peak);
            updatingFitMode = false;
            updatingLevelShift = true;
            levelShift.setText(formatLevelShift(initialLevelShift));
            updatingLevelShift = false;
            ready = true;
            setBusy(false, table == null ? R.string.cfg_studio_table_missing : R.string.cfg_studio_no_source);
        });
    }

    private void browse(ActivityResultLauncher<String[]> picker) {
        if (busy) return;
        try {
            picker.launch(new String[]{"*/*"});
        } catch (RuntimeException e) {
            setStatusText(R.string.fb_no_picker);
        }
    }

    private void chooseSource() {
        if (!alive() || busy) return;
        browse(pickSf);
    }

    private void assignSelection(List<Source> chosen) {
        if (chosen == null) chosen = new ArrayList<>();
        Set<String> lowerNames = new HashSet<>();
        for (Source source : chosen) {
            if (!lowerNames.add(source.name.toLowerCase(Locale.ROOT))) {
                setStatusText(R.string.cfg_studio_duplicate_font);
                return;
            }
        }
        selection.clear();
        selection.addAll(chosen);
        result = null;
        if (table == null) setBusy(false, R.string.cfg_studio_table_missing);
        else if (selection.isEmpty()) setBusy(false, R.string.cfg_studio_no_source);
        else setBusy(false, R.string.cfg_studio_ready);
    }

    private void select(List<Uri> uris) {
        if (busy) return;
        final List<Source> base = new ArrayList<>(selection);
        sessionGate.resetCancelIfActive();
        setBusy(true, R.string.cfg_studio_processing, true);
        runWorker(() -> {
            List<Source> combined = new ArrayList<>(base);
            Set<String> refs = new HashSet<>(), lowerNames = new HashSet<>();
            for (Source source : combined) {
                refs.add(source.ref);
                lowerNames.add(source.name.toLowerCase(Locale.ROOT));
            }
            boolean skipped = false, duplicate = false, badName = false;
            for (Uri uri : uris) {
                if (cancelled.get() || Thread.currentThread().isInterrupted()) {
                    post(() -> setBusy(false, R.string.cfg_studio_cancelled));
                    return;
                }
                if (uri == null) continue;
                String ref = uri.toString();
                try {
                    String label = SoundfontVault.displayName(host, uri);
                    if (label == null || label.trim().isEmpty()) { skipped = true; continue; }
                    if (!CfgStudio.isSupportedSourceName(label)) { skipped = true; continue; }
                    if (CfgStudio.isInvalidFileName(label)) { badName = true; continue; }
                    CfgStudio.outputNameForSource(label);
                    if (refs.contains(ref)) continue;
                    if (!lowerNames.add(label.toLowerCase(Locale.ROOT))) {
                        duplicate = true;
                        continue;
                    }
                    try {
                        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (SecurityException ignored) { }
                    refs.add(ref);
                    combined.add(new Source(ref, label));
                } catch (IOException | RuntimeException e) {
                    skipped = true;
                }
            }
            if (cancelled.get() || Thread.currentThread().isInterrupted()) {
                post(() -> setBusy(false, R.string.cfg_studio_cancelled));
                return;
            }
            final List<Source> chosen = combined;
            final boolean skippedAny = skipped, duplicateAny = duplicate, badNameAny = badName;
            post(() -> {
                if (chosen.size() == base.size()) {
                    if (duplicateAny) setBusy(false, R.string.cfg_studio_duplicate_font);
                    else if (badNameAny) setBusy(false, R.string.cfg_studio_bad_filename);
                    else setBusy(false, R.string.cfg_studio_bad_selection);
                    return;
                }
                assignSelection(chosen);
                if (duplicateAny) {
                    Toast.makeText(host, R.string.cfg_studio_duplicate_font, Toast.LENGTH_LONG).show();
                } else if (badNameAny) {
                    Toast.makeText(host, R.string.cfg_studio_bad_filename, Toast.LENGTH_LONG).show();
                } else if (skippedAny) {
                    Toast.makeText(host, R.string.cfg_studio_bad_selection, Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void importTable(Uri uri) {
        if (sessionGate.isDisposed() || busy) return;
        setBusy(true, R.string.cfg_studio_reading);
        runWorker(() -> {
            try (InputStream input = resolver.openInputStream(uri)) {
                String fileName = SoundfontVault.displayName(host, uri);
                if (input == null) throw new IOException();
                byte[] bytes;
                CfgStudio.Table loaded;
                CfgStudio.ImportedTable imported = CfgStudio.importTableParsed(input);
                bytes = imported.bytes;
                loaded = imported.table;
                if (sessionGate.isDisposed()) return;
                if (cancelled.get()) {
                    post(() -> setBusy(false, R.string.cfg_studio_cancelled));
                    return;
                }
                FileOutputStream out = tableFile.startWrite();
                try {
                    out.write(bytes);
                    tableFile.finishWrite(out);
                } catch (IOException ex) {
                    tableFile.failWrite(out);
                    throw ex;
                }
                host.getSharedPreferences("cfg_studio", AppCompatActivity.MODE_PRIVATE)
                        .edit().putString("table_name", fileName).apply();
                post(() -> {
                    result = null;
                    table = loaded;
                    tableLabel = fileName;
                    setBusy(false, R.string.cfg_studio_ready);
                });
            } catch (Exception e) {
                post(() -> setBusy(false, R.string.cfg_studio_bad_table));
            }
        });
    }

    private void importNative(Uri uri) {
        if (sessionGate.isDisposed() || busy) return;
        setBusy(true, R.string.cfg_studio_processing);
        runWorker(() -> {
            try (InputStream input = resolver.openInputStream(uri)) {
                if (input == null) throw new IOException();
                byte[] bytes = readAll(input);
                String fileName = SoundfontVault.displayName(host, uri);
                Set<Integer> loaded = CfgStudio.readNativeAddresses(
                        new ByteArrayInputStream(bytes), fileName);
                if (loaded.isEmpty()) throw new IOException("empty extension table");
                if (sessionGate.isDisposed()) return;
                if (cancelled.get()) {
                    post(() -> setBusy(false, R.string.cfg_studio_cancelled));
                    return;
                }
                FileOutputStream out = nativeFile.startWrite();
                try {
                    out.write(bytes);
                    nativeFile.finishWrite(out);
                } catch (IOException ex) {
                    nativeFile.failWrite(out);
                    throw ex;
                }
                host.getSharedPreferences("cfg_studio", AppCompatActivity.MODE_PRIVATE)
                        .edit().putString("native_name", fileName).apply();
                post(() -> {
                    result = null;
                    nativeAddresses = loaded;
                    nativeLabel = fileName;
                    setBusy(false, R.string.cfg_studio_ready);
                });
            } catch (Exception e) {
                post(() -> setBusy(false, R.string.cfg_studio_bad_native));
            }
        });
    }

    private void requestCancel() {
        if (!busy) return;
        cancelled.set(true);
        cancel.setEnabled(false);
        status.setText(R.string.cfg_studio_stopping);
    }

    private void startPrecision() {
        if (sessionGate.isDisposed() || busy || selection.isEmpty()) return;
        try {
            CfgStudio.outputNameForSource(selection.get(0).name, selection.size());
        } catch (IOException e) {
            setStatusText(CfgStudio.isInvalidFileName(selection.get(0).name)
                    ? R.string.cfg_studio_bad_filename
                    : R.string.cfg_studio_save_failed);
            return;
        }
        if (table == null) {
            setStatusText(R.string.cfg_studio_no_table);
            return;
        }
        File cli = new File(host.getApplicationInfo().nativeLibraryDir, "libtimiditycli.so");
        if (!cli.isFile()) {
            setStatusText(R.string.cfg_studio_no_engine);
            return;
        }
        final double levelShiftDb;
        try {
            levelShiftDb = readLevelShift();
        } catch (IllegalArgumentException e) {
            return;
        }
        final CfgPrecisionFit.FitMode currentMode = fitMode;
        host.getSharedPreferences("cfg_studio", AppCompatActivity.MODE_PRIVATE)
                .edit()
                .putString("level_shift_db", formatLevelShift(levelShiftDb))
                .putString("fit_mode", currentMode == CfgPrecisionFit.FitMode.PEAK ? "peak" : "perceptual")
                .apply();
        final List<Source> chosen = new ArrayList<>(selection);
        final CfgStudio.Table currentTable = table;
        final Set<Integer> currentNative = new HashSet<>(nativeAddresses);
        sessionGate.resetCancelIfActive();
        if (sessionGate.isDisposed()) return;
        result = null;
        setBusy(true, R.string.cfg_studio_preparing);
        runWorker(() -> {
            try {
                MeasurementOutcome generated = measureSelection(
                        chosen, currentTable, currentNative, cli.getAbsolutePath(), levelShiftDb, currentMode);
                post(() -> {
                    result = generated;
                    setBusy(false, R.string.cfg_studio_finish);
                    chooseOutput();
                });
            } catch (CfgRenderSession.CfgCancelledException e) {
                post(() -> setBusy(false, R.string.cfg_studio_cancelled));
            } catch (Exception e) {
                post(() -> {
                    String message = e.getMessage();
                    if (message == null || message.isEmpty()) message = e.getClass().getSimpleName();
                    setBusy(false, R.string.cfg_studio_ready);
                    status.setText(host.getString(R.string.cfg_studio_failed, message));
                });
            }
        });
    }

    private MeasurementOutcome measureSelection(List<Source> chosen,
            CfgStudio.Table currentTable, Set<Integer> currentNative, String cliPath,
            double levelShiftDb, CfgPrecisionFit.FitMode currentMode) throws IOException {
        File runDir = new File(host.getCacheDir(), "cfgstudio/" + UUID.randomUUID());
        BoundedFontStager stager = new BoundedFontStager(runDir);
        try {
            if (!runDir.isDirectory() && !runDir.mkdirs()) throw new IOException("working directory");
            postProgressIndeterminate(R.string.cfg_studio_parsing);
            @SuppressWarnings("unchecked")
            final List<SoundfontVault.Entry>[] lazyLibCache = new List[1];
            final Map<String, List<SoundfontVault.Entry>> safDirCache = new HashMap<>();
            final Map<String, CfgStudio.SoundFont> openedFonts = new HashMap<>();
            final Map<String, String> sourceRefByFontKey = new LinkedHashMap<>();

            List<CfgStudio.CfgDoc> docs = new ArrayList<>();
            boolean anyCfg = false;
            for (Source source : chosen) {
                if (cancelled.get() || Thread.currentThread().isInterrupted()) {
                    throw new CfgRenderSession.CfgCancelledException();
                }
                if (source.name.toLowerCase(Locale.ROOT).endsWith(".cfg")) {
                    anyCfg = true;
                    docs.add(importCfgSource(source, lazyLibCache, safDirCache, openedFonts, sourceRefByFontKey));
                } else {
                    CfgStudio.SoundFont sf = openFontHeaderCached(
                            source.ref, source.name, openedFonts, sourceRefByFontKey);
                    docs.add(CfgStudio.CfgDoc.fromFont(sf));
                }
            }
            CfgStudio.CfgDoc combinedDoc = CfgStudio.CfgDoc.combine(docs);
            if (combinedDoc.rows.isEmpty()) {
                throw new IOException("測定できる音色がありません。");
            }
            stager.registerSources(sourceRefByFontKey);

            // Collect exact, disambiguated (bindingName -> sourceRef) bindings for every unique SF2 in the output CFG.
            LinkedHashMap<String, String> bindingsByName = CfgStudio.disambiguateFontBindings(
                    combinedDoc, sourceRefByFontKey);
            List<String> boundNames = new ArrayList<>(bindingsByName.keySet());
            List<String> boundRefs = new ArrayList<>(bindingsByName.values());

            CfgStudio.Inputs inputs = new CfgStudio.Inputs(combinedDoc, currentTable, currentNative);
            String singleName = (!anyCfg && chosen.size() == 1) ? chosen.get(0).name : null;
            CfgPrecisionFit.Result fit = CfgPrecisionFit.export(inputs, singleName, cliPath, runDir,
                    (phase, done, total) -> postProgress(phase, done, total), cancelled,
                    levelShiftDb, currentMode, stager);
            return new MeasurementOutcome(fit, boundNames, boundRefs);
        } finally {
            stager.close();
            deleteTree(runDir);
        }
    }

    private CfgStudio.CfgDoc importCfgSource(Source source,
            List<SoundfontVault.Entry>[] lazyLibCache,
            Map<String, List<SoundfontVault.Entry>> safDirCache,
            Map<String, CfgStudio.SoundFont> openedFonts,
            Map<String, String> sourceRefByFontKey) throws IOException {
        byte[] rootBytes = readReferenceBytes(source.ref, 4 * 1024 * 1024);
        String rootText = CfgStudio.decodeCfgBytes(rootBytes);
        final Map<String, Map<String, String>> bindingsByCfg = new HashMap<>();
        bindingsByCfg.put(source.ref, SoundfontVault.readStudioSourceBindings(host, source.ref, rootBytes));

        CfgStudio.CfgFontResolver cfgResolver = new CfgStudio.CfgFontResolver() {
            @Override
            public CfgStudio.SoundFont openFont(String ref, List<String> activeDirs, String currentCfgRef)
                    throws IOException {
                if (cancelled.get() || Thread.currentThread().isInterrupted()) {
                    throw new CfgRenderSession.CfgCancelledException();
                }
                String cfgRef = (currentCfgRef == null || currentCfgRef.isEmpty()) ? source.ref : currentCfgRef;
                String resolved = SoundfontVault.resolveCfgReference(
                        host, cfgRef, bindingsByCfg.get(cfgRef), activeDirs, ref, lazyLibCache, safDirCache);
                if (resolved == null) throw new IOException("not found: " + ref);
                String displayRel = CfgStudio.relativeDisplayRef(ref, resolved, activeDirs);
                return openFontHeaderCached(resolved, displayRel, openedFonts, sourceRefByFontKey);
            }

            @Override
            public CfgStudio.CfgTextSource openSourceCfg(String ref, List<String> activeDirs, String currentCfgRef)
                    throws IOException {
                if (cancelled.get() || Thread.currentThread().isInterrupted()) {
                    throw new CfgRenderSession.CfgCancelledException();
                }
                String cfgRef = (currentCfgRef == null || currentCfgRef.isEmpty()) ? source.ref : currentCfgRef;
                String resolved = SoundfontVault.resolveCfgReference(
                        host, cfgRef, bindingsByCfg.get(cfgRef), activeDirs, ref, lazyLibCache, safDirCache);
                if (resolved == null) return null;
                byte[] subBytes = readReferenceBytes(resolved, 4 * 1024 * 1024);
                bindingsByCfg.put(resolved, SoundfontVault.readStudioSourceBindings(host, resolved, subBytes));
                return new CfgStudio.CfgTextSource(CfgStudio.decodeCfgBytes(subBytes), resolved, resolved);
            }
        };
        return CfgStudio.CfgDoc.importCfg(rootText, source.ref, source.ref, cfgResolver);
    }

    private CfgStudio.SoundFont openFontHeaderCached(String ref, String displayName,
            Map<String, CfgStudio.SoundFont> cache, Map<String, String> sourceRefByFontKey) throws IOException {
        String cacheKey = ref + "\0" + displayName;
        CfgStudio.SoundFont cached = cache.get(cacheKey);
        if (cached != null) return cached;

        String readable = SoundfontVault.readableReference(host, ref, Collections.emptyList());
        if (readable == null) throw new IOException("SF2 を開けません: " + displayName);
        CfgStudio.SoundFont sf;
        if (readable.startsWith("content://")) {
            try (android.os.ParcelFileDescriptor pfd = resolver.openFileDescriptor(Uri.parse(readable), "r")) {
                if (pfd == null) throw new IOException("SF2 を開けません: " + displayName);
                try (FileInputStream fis = new FileInputStream(pfd.getFileDescriptor())) {
                    sf = CfgStudio.SoundFont.open(fis.getChannel(), null, displayName, readable);
                }
            }
        } else {
            File localFile = new File(readable);
            try (RandomAccessFile raf = new RandomAccessFile(localFile, "r")) {
                sf = CfgStudio.SoundFont.open(raf.getChannel(), localFile.getAbsoluteFile(), displayName,
                        localFile.getAbsolutePath());
            }
        }
        cache.put(cacheKey, sf);
        sourceRefByFontKey.put(sf.sourceKey, ref);
        return sf;
    }

    private byte[] readReferenceBytes(String ref, int maxBytes) throws IOException {
        String readable = SoundfontVault.readableReference(host, ref, Collections.emptyList());
        if (readable == null) throw new IOException("CFG を開けません。");
        try (InputStream in = readable.startsWith("content://")
                ? resolver.openInputStream(Uri.parse(readable))
                : new FileInputStream(new File(readable))) {
            if (in == null) throw new IOException("CFG を開けません。");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int total = 0;
            for (int n; (n = in.read(buf)) != -1; ) {
                total += n;
                if (total > maxBytes) throw new IOException("CFG ファイルが大きすぎます。");
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    /**
     * Lazy, refcounted, LRU-bounded SF2 stager for external TiMidity CLI renders.
     * Uses readable POSIX files zero-copy when EOP is clean, and bounds SAF temp
     * copies in cache to avoid duplicating multi-GB packs.
     */
    private final class BoundedFontStager implements CfgRenderSession.FontStager, AutoCloseable {
        private static final long MAX_STAGED_BYTES = 512L * 1024L * 1024L;
        private static final long FAILURE_TTL_MS = 10_000L;

        private final class Entry {
            File file;
            boolean owned;
            long bytes;
            int refCount;
            long lastUsed;
            boolean staging;
            long failedAtMs;
            Throwable lastError;
        }

        private final File runDir;
        private final Object lock = new Object();
        private final Map<String, String> sourceRefs = new HashMap<>();
        private final Map<String, Entry> entries = new HashMap<>();
        private long totalOwnedBytes;
        private long seq;
        private int nextFileId;

        BoundedFontStager(File runDir) {
            this.runDir = runDir;
        }

        void registerSources(Map<String, String> refs) {
            synchronized (lock) {
                sourceRefs.putAll(refs);
            }
        }

        @Override
        public File acquire(CfgStudio.SoundFont font) throws IOException {
            if (font == null) throw new IOException("使用するSF2がありません。");
            String key = font.sourceKey;
            Entry entry;
            String origRef;
            synchronized (lock) {
                while (true) {
                    if (cancelled.get() || Thread.currentThread().isInterrupted()) {
                        throw new CfgRenderSession.CfgCancelledException();
                    }
                    entry = entries.get(key);
                    if (entry == null) {
                        entry = new Entry();
                        entries.put(key, entry);
                        break;
                    }
                    if (!entry.staging) {
                        if (entry.file != null && entry.file.isFile()) {
                            entry.refCount++;
                            entry.lastUsed = ++seq;
                            return entry.file;
                        }
                        if (entry.failedAtMs > 0L && entry.lastError != null
                                && System.currentTimeMillis() - entry.failedAtMs < FAILURE_TTL_MS) {
                            throw new IOException(entry.lastError.getMessage(), entry.lastError);
                        }
                        entry.failedAtMs = 0L;
                        entry.lastError = null;
                        break;
                    }
                    try {
                        lock.wait(100L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new CfgRenderSession.CfgCancelledException();
                    }
                }
                entry.staging = true;
                origRef = sourceRefs.get(key);
            }

            File stagedFile = null;
            boolean owned = false;
            try {
                if (font.file != null && font.file.isFile() && font.file.canRead()
                        && CfgStudio.SoundFont.nonzeroEndAddress(font.file) < 0) {
                    stagedFile = font.file;
                    owned = false;
                } else {
                    String refToStage = origRef != null ? origRef : key;
                    int id;
                    synchronized (lock) { id = nextFileId++; }
                    File dest = new File(runDir, "sf_" + id + ".sf2");
                    stageFont(refToStage, dest);
                    stagedFile = dest;
                    owned = true;
                }
                synchronized (lock) {
                    entry.file = stagedFile;
                    entry.owned = owned;
                    entry.bytes = owned ? stagedFile.length() : 0L;
                    entry.refCount = 1;
                    entry.lastUsed = ++seq;
                    entry.staging = false;
                    entry.failedAtMs = 0L;
                    entry.lastError = null;
                    totalOwnedBytes += entry.bytes;
                    evictLocked();
                    lock.notifyAll();
                }
                return stagedFile;
            } catch (Throwable t) {
                if (owned && stagedFile != null) stagedFile.delete();
                synchronized (lock) {
                    entry.staging = false;
                    entry.file = null;
                    entry.owned = false;
                    entry.bytes = 0L;
                    if (!(t instanceof CfgRenderSession.CfgCancelledException)) {
                        entry.failedAtMs = System.currentTimeMillis();
                        entry.lastError = t;
                    }
                    lock.notifyAll();
                }
                if (t instanceof IOException) throw (IOException) t;
                if (t instanceof RuntimeException) throw (RuntimeException) t;
                throw new IOException(t);
            }
        }

        @Override
        public void release(CfgStudio.SoundFont font) {
            if (font == null) return;
            synchronized (lock) {
                Entry entry = entries.get(font.sourceKey);
                if (entry == null) return;
                if (entry.refCount > 0) entry.refCount--;
                entry.lastUsed = ++seq;
                evictLocked();
            }
        }

        private void evictLocked() {
            Entry newestOwned = null;
            for (Entry e : entries.values()) {
                if (e.owned && !e.staging && e.file != null) {
                    if (newestOwned == null || e.lastUsed > newestOwned.lastUsed) {
                        newestOwned = e;
                    }
                }
            }
            while (totalOwnedBytes > MAX_STAGED_BYTES) {
                Entry victim = null;
                for (Entry e : entries.values()) {
                    if (e != newestOwned && e.owned && !e.staging && e.refCount == 0 && e.file != null) {
                        if (victim == null || e.lastUsed < victim.lastUsed) victim = e;
                    }
                }
                if (victim == null) break;
                victim.file.delete();
                totalOwnedBytes -= victim.bytes;
                victim.file = null;
                victim.owned = false;
                victim.bytes = 0L;
            }
        }

        @Override
        public void close() {
            synchronized (lock) {
                for (Entry e : entries.values()) {
                    if (e.owned && e.file != null) e.file.delete();
                    e.file = null;
                    e.owned = false;
                    e.bytes = 0L;
                    e.refCount = 0;
                }
                totalOwnedBytes = 0L;
                entries.clear();
                lock.notifyAll();
            }
        }
    }

    private void postProgressIndeterminate(int res) {
        post(() -> {
            if (!busy) return;
            progress.setVisibility(View.VISIBLE);
            progress.setIndeterminate(true);
            status.setText(res);
        });
    }

    private void postProgress(String phase, int done, int total) {
        post(() -> {
            if (!busy) return;
            progress.setIndeterminate(false);
            if (total > 0) {
                progress.setMax(total);
                progress.setProgress(done);
                int message = phaseResource(phase);
                if (message != 0) status.setText(host.getString(message, done, total));
                else status.setText(host.getString(R.string.cfg_studio_progress_generic, phase, done, total));
            } else {
                status.setText(phase);
            }
        });
    }

    private static int phaseResource(String phase) {
        if ("measure".equals(phase)) return R.string.cfg_studio_measure;
        if ("fit".equals(phase)) return R.string.cfg_studio_fitting;
        if ("master".equals(phase)) return R.string.cfg_studio_master;
        if ("lufs".equals(phase)) return R.string.cfg_studio_lufs;
        if ("verify".equals(phase)) return R.string.cfg_studio_verify;
        return 0;
    }

    private void stageFont(String ref, File dest) throws IOException {
        String readable = SoundfontVault.readableReference(host, ref, Collections.emptyList());
        if (readable == null) throw new IOException("font is not readable");
        long total = -1;
        if (readable.startsWith("content://")) {
            try (android.os.ParcelFileDescriptor pfd = resolver.openFileDescriptor(
                    Uri.parse(readable), "r")) {
                if (pfd != null) total = pfd.getStatSize();
            } catch (Exception ignored) { }
        } else {
            total = new File(readable).length();
        }
        long copied = 0;
        try (InputStream in = readable.startsWith("content://")
                ? resolver.openInputStream(Uri.parse(readable))
                : new FileInputStream(new File(readable));
             FileOutputStream out = new FileOutputStream(dest, false)) {
            if (in == null) throw new IOException("font is not readable");
            byte[] buffer = new byte[256 * 1024];
            for (int n; (n = in.read(buffer)) != -1; ) {
                if (cancelled.get() || Thread.currentThread().isInterrupted()) {
                    throw new CfgRenderSession.CfgCancelledException();
                }
                out.write(buffer, 0, n);
                copied += n;
            }
        } catch (IOException e) {
            dest.delete();
            throw e;
        }
        if (total > 0 && copied == 0) {
            dest.delete();
            throw new IOException("empty font");
        }
        long address = CfgStudio.SoundFont.nonzeroEndAddress(dest);
        if (address >= 0) {
            try (RandomAccessFile raf = new RandomAccessFile(dest, "rw")) {
                raf.seek(address);
                raf.write(new byte[4]);
            }
        }
    }

    private void chooseOutput() {
        if (result == null || selection.isEmpty()) return;
        try {
            String suggested = CfgStudio.outputNameForSource(selection.get(0).name, selection.size());
            save.launch(suggested);
        } catch (IOException e) {
            setStatusText(R.string.cfg_studio_save_failed);
        } catch (RuntimeException e) {
            setStatusText(R.string.fb_no_picker);
        }
    }

    private void write(Uri uri) {
        final MeasurementOutcome outcome = result;
        if (outcome == null || selection.isEmpty()) return;
        final CfgPrecisionFit.Result generated = outcome.fit;
        if (sessionGate.isDisposed() || busy) return;
        final List<Source> chosen = new ArrayList<>(selection);
        setBusy(true, R.string.cfg_studio_processing, false);
        runWorker(() -> {
            try {
                String fileName = SoundfontVault.displayName(host, uri);
                if (fileName == null || !fileName.toLowerCase(Locale.ROOT).endsWith(".cfg")) throw new IOException("output name");
                for (Source source : chosen) {
                    if (SoundfontVault.isSameDocument(host, uri, source.ref)) throw new IOException("output name");
                }
                try {
                    resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (SecurityException ignored) { }
                try (OutputStream output = resolver.openOutputStream(uri, "wt")) {
                    if (output == null) throw new IOException();
                    output.write(generated.cfg);
                }
                try (InputStream in = resolver.openInputStream(uri)) {
                    if (in == null) throw new IOException();
                    if (!streamMatchesBytes(in, generated.cfg)) throw new IOException("verify");
                }
                if (!outcome.fontNames.isEmpty()
                        && !SoundfontVault.rememberStudioSources(host, uri.toString(), generated.cfg,
                                outcome.fontNames, outcome.fontRefs)) {
                    Log.w("CfgStudioDialog", "rememberStudioSources failed for " + uri);
                }
                String level = generated.levelMode.equals("LUFS") && generated.mixLufs != null
                        ? String.format(Locale.ROOT, "%.2f LUFS", generated.mixLufs)
                        : String.format(Locale.ROOT, "%+.2f dB", generated.targetAnchorDb);
                if (Math.abs(generated.levelShiftDb) > 0.0005) {
                    level += String.format(Locale.ROOT, " (%+.2f dB)", generated.levelShiftDb);
                }
                StringBuilder extra = new StringBuilder();
                if (generated.inherited > 0) {
                    extra.append(host.getString(R.string.cfg_studio_report_inherited, generated.inherited));
                }
                if (generated.medianErrorDb != null && generated.maxErrorDb != null) {
                    extra.append(host.getString(R.string.cfg_studio_report_accuracy,
                            generated.medianErrorDb, generated.maxErrorDb));
                }
                if (generated.clampedCount > 0) {
                    extra.append(host.getString(R.string.cfg_studio_report_clamped, generated.clampedCount));
                }
                if (generated.peakLimited) {
                    extra.append(host.getString(R.string.cfg_studio_report_peak_limited, 1));
                }
                String report = host.getString(R.string.cfg_studio_report, fileName,
                        generated.measured, generated.totalRows, level, extra.toString());
                final String message = chosen.size() > 1
                        ? host.getString(R.string.cfg_studio_report_multi, chosen.size(), report)
                        : report;
                post(() -> {
                    dialog.dismiss();
                    if (host.isFinishing() || host.isDestroyed()) return;
                    AlertDialog doneDialog = new MaterialAlertDialogBuilder(host).setTitle(R.string.cfg_studio_done)
                            .setMessage(message)
                            .setPositiveButton(R.string.cfg_studio_use, (d, i) -> {
                                if (onSaved != null) onSaved.saved(uri.toString(), true);
                            })
                            .setNeutralButton(R.string.cfg_studio_add, (d, i) -> {
                                if (onSaved != null) onSaved.saved(uri.toString(), false);
                            })
                            .setNegativeButton(android.R.string.cancel, null).create();
                    DefaultLifecycleObserver doneObserver = new DefaultLifecycleObserver() {
                        @Override public void onDestroy(LifecycleOwner owner) {
                            try { doneDialog.dismiss(); } catch (RuntimeException ignored) { }
                        }
                    };
                    host.getLifecycle().addObserver(doneObserver);
                    doneDialog.setOnDismissListener(d -> host.getLifecycle().removeObserver(doneObserver));
                    doneDialog.show();
                });
            } catch (Exception e) {
                post(() -> setBusy(false, R.string.cfg_studio_save_failed));
            }
        });
    }

    static boolean streamMatchesBytes(InputStream in, byte[] expected) throws IOException {
        byte[] buffer = new byte[65536];
        int offset = 0;
        for (int n; (n = in.read(buffer)) != -1; ) {
            if (offset + n > expected.length) return false;
            for (int i = 0; i < n; i++) {
                if (buffer[i] != expected[offset + i]) return false;
            }
            offset += n;
        }
        return offset == expected.length;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[65536];
        for (int n; (n = in.read(buffer)) != -1; ) {
            if (out.size() + n > 2 * 1024 * 1024) throw new IOException("too large");
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        file.delete();
    }
}
