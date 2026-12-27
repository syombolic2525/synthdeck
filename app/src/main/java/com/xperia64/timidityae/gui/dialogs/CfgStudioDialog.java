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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
    private final List<String> sources = new ArrayList<>(), names = new ArrayList<>();
    private final List<Source> selection = new ArrayList<>();
    private final AtomicBoolean cancelled;
    private final List<String> registeredSnapshot;
    private AlertDialog sourceDialog;
    private Button create;
    private String nativeLabel, tableLabel;
    private CfgStudio.Table table;
    private Set<Integer> nativeAddresses = Collections.emptySet();
    private CfgPrecisionFit.Result result;
    private boolean busy, ready;
    private boolean updatingLevelShift;
    private boolean updatingFitMode;
    private CfgPrecisionFit.FitMode fitMode = CfgPrecisionFit.FitMode.PEAK;

    CfgStudioDialog(AppCompatActivity host, List<String> registered, OnSaved onSaved) {
        this.host = host;
        this.onSaved = onSaved;
        this.registeredSnapshot = new ArrayList<>(registered);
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
        setBusy(true, R.string.cfg_studio_processing);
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
        if (sourceDialog != null) {
            try { sourceDialog.dismiss(); } catch (RuntimeException ignored) { }
            sourceDialog = null;
        }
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
        cancel.setVisibility(value ? View.VISIBLE : View.GONE);
        cancel.setEnabled(value && !cancelled.get());
        refresh();
    }

    private void refresh() {
        choose.setEnabled(!busy);
        if (selection.isEmpty()) {
            choose.setText(R.string.cfg_studio_choose);
        } else if (selection.size() == 1) {
            choose.setText(selection.get(0).name);
        } else {
            choose.setText(host.getString(R.string.cfg_studio_choose_many, selection.size()));
        }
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
        double shift = 0.0;
        try {
            shift = CfgPrecisionFit.parseLevelShift(levelShift.getText().toString());
        } catch (IllegalArgumentException ignored) {
            return;
        }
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
        boolean many = selection.size() > 1;
        sourceList.setVisibility(many ? View.VISIBLE : View.GONE);
        sourceHint.setVisibility(many ? View.VISIBLE : View.GONE);
        if (!many) return;
        for (int i = 0; i < selection.size(); i++) {
            final int index = i;
            LinearLayout row = new LinearLayout(host);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView label = new TextView(host);
            label.setText((i + 1) + ". " + selection.get(i).name);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            label.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(label);
            row.addView(smallControl("↑", R.string.cfg_studio_move_up,
                    !busy && i > 0, () -> moveSelection(index, -1)));
            row.addView(smallControl("↓", R.string.cfg_studio_move_down,
                    !busy && i < selection.size() - 1, () -> moveSelection(index, 1)));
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
        ArrayList<String> paths = new ArrayList<>(), labels = new ArrayList<>();
        for (String raw : registeredSnapshot) {
            if (Thread.currentThread().isInterrupted()) return;
            if (raw == null) continue;
            String ref = raw.startsWith("#") ? raw.substring(1) : raw;
            String label;
            try {
                label = SoundfontVault.prettyName(host, ref);
            } catch (RuntimeException ignored) {
                continue;
            }
            if (label != null && label.toLowerCase(Locale.ROOT).endsWith(".sf2") && !paths.contains(ref)) {
                paths.add(ref);
                labels.add(label);
            }
        }
        CfgStudio.Table cachedTable = null;
        String cachedTableLabel = null;
        if (tableFile.getBaseFile().exists()) {
            try (InputStream in = tableFile.openRead()) {
                cachedTable = CfgStudio.Table.parse(CfgStudio.importTable(in));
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
            sources.addAll(paths);
            names.addAll(labels);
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
            if (!paths.isEmpty()) {
                assignSelection(Collections.singletonList(new Source(paths.get(0), labels.get(0))));
            } else {
                setBusy(false, table == null ? R.string.cfg_studio_table_missing : R.string.cfg_studio_ready);
            }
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
        if (sources.isEmpty() && selection.isEmpty()) {
            browse(pickSf);
            return;
        }
        List<String> refs = new ArrayList<>(sources), labels = new ArrayList<>(names);
        for (Source selected : selection) {
            if (!refs.contains(selected.ref)) {
                refs.add(selected.ref);
                labels.add(selected.name);
            }
        }
        boolean[] checked = new boolean[refs.size()];
        for (int i = 0; i < refs.size(); i++) {
            for (Source selected : selection) {
                if (selected.ref.equals(refs.get(i))) { checked[i] = true; break; }
            }
        }
        if (sourceDialog != null) {
            try { sourceDialog.dismiss(); } catch (RuntimeException ignored) { }
            sourceDialog = null;
        }
        AlertDialog chooser = new MaterialAlertDialogBuilder(host).setTitle(R.string.cfg_studio_source)
                .setMultiChoiceItems(labels.toArray(new String[0]), checked,
                        (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton(android.R.string.ok, (d, which) -> {
                    if (!alive()) return;
                    List<Source> chosen = new ArrayList<>();
                    for (int i = 0; i < refs.size(); i++) {
                        if (checked[i]) chosen.add(new Source(refs.get(i), labels.get(i)));
                    }
                    assignSelection(chosen);
                })
                .setNeutralButton(R.string.cfg_studio_browse, (d, which) -> {
                    if (alive()) browse(pickSf);
                })
                .setNegativeButton(android.R.string.cancel, null).create();
        chooser.setOnDismissListener(d -> { if (sourceDialog == chooser) sourceDialog = null; });
        sourceDialog = chooser;
        chooser.show();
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
        setBusy(true, R.string.cfg_studio_processing);
        runWorker(() -> {
            List<Source> combined = new ArrayList<>(base);
            Set<String> refs = new HashSet<>(), lowerNames = new HashSet<>();
            for (Source source : combined) {
                refs.add(source.ref);
                lowerNames.add(source.name.toLowerCase(Locale.ROOT));
            }
            boolean skipped = false, duplicate = false;
            for (Uri uri : uris) {
                if (uri == null) continue;
                String ref = uri.toString();
                try {
                    String label = SoundfontVault.displayName(host, uri);
                    if (label == null) { skipped = true; continue; }
                    CfgStudio.outputName(label);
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
            final List<Source> chosen = combined;
            final boolean skippedAny = skipped, duplicateAny = duplicate;
            post(() -> {
                if (chosen.size() == base.size()) {
                    if (duplicateAny) setBusy(false, R.string.cfg_studio_duplicate_font);
                    else setBusy(false, R.string.cfg_studio_bad_selection);
                    return;
                }
                assignSelection(chosen);
                if (duplicateAny) {
                    Toast.makeText(host, R.string.cfg_studio_duplicate_font, Toast.LENGTH_LONG).show();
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
                byte[] bytes = CfgStudio.importTable(input);
                CfgStudio.Table loaded = CfgStudio.Table.parse(bytes);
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
            if (selection.size() == 1) {
                CfgStudio.outputName(selection.get(0).name);
            } else {
                CfgStudio.outputName(selection.get(0).name, selection.size());
            }
        } catch (IOException e) {
            setStatusText(R.string.cfg_studio_save_failed);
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
                CfgPrecisionFit.Result generated = measureSelection(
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

    private CfgPrecisionFit.Result measureSelection(List<Source> chosen,
            CfgStudio.Table currentTable, Set<Integer> currentNative, String cliPath,
            double levelShiftDb, CfgPrecisionFit.FitMode currentMode) throws IOException {
        File runDir = new File(host.getCacheDir(), "cfgstudio/" + UUID.randomUUID());
        try {
            if (!runDir.isDirectory() && !runDir.mkdirs()) throw new IOException("working directory");
            List<CfgStudio.SoundFont> fonts = new ArrayList<>();
            for (int i = 0; i < chosen.size(); i++) {
                Source source = chosen.get(i);
                File staged = new File(runDir, "font" + i + ".sf2");
                stageFont(source.ref, staged);
                fonts.add(CfgStudio.SoundFont.open(staged, source.name));
                if (cancelled.get() || Thread.currentThread().isInterrupted()) {
                    throw new CfgRenderSession.CfgCancelledException();
                }
            }
            postProgressIndeterminate(R.string.cfg_studio_parsing);
            CfgStudio.Inputs inputs = new CfgStudio.Inputs(fonts, currentTable, currentNative);
            String singleName = chosen.size() == 1 ? chosen.get(0).name : null;
            return CfgPrecisionFit.export(inputs, singleName, cliPath, runDir,
                    (phase, done, total) -> postProgress(phase, done, total), cancelled, levelShiftDb, currentMode);
        } finally {
            deleteTree(runDir);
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
                else status.setText(phase + "  " + done + " / " + total);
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
            String suggested = selection.size() == 1
                    ? CfgStudio.outputName(selection.get(0).name)
                    : CfgStudio.outputName(selection.get(0).name, selection.size());
            save.launch(suggested);
        } catch (IOException e) {
            setStatusText(R.string.cfg_studio_save_failed);
        } catch (RuntimeException e) {
            setStatusText(R.string.fb_no_picker);
        }
    }

    private void write(Uri uri) {
        final CfgPrecisionFit.Result generated = result;
        if (generated == null || selection.isEmpty()) return;
        if (sessionGate.isDisposed() || busy) return;
        final List<Source> chosen = new ArrayList<>(selection);
        setBusy(true, R.string.cfg_studio_processing);
        runWorker(() -> {
            try {
                String fileName = SoundfontVault.displayName(host, uri);
                if (fileName == null || !fileName.toLowerCase(Locale.ROOT).endsWith(".cfg")) throw new IOException("output name");
                for (Source source : chosen) {
                    if (uri.toString().equals(source.ref)) throw new IOException("output name");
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
                List<String> fontNames = new ArrayList<>(), fontRefs = new ArrayList<>();
                for (Source source : chosen) {
                    fontNames.add(source.name);
                    fontRefs.add(source.ref);
                }
                if (!SoundfontVault.rememberStudioSources(host, uri.toString(), generated.cfg,
                        fontNames, fontRefs)) {
                    throw new IOException("cannot remember font source");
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
