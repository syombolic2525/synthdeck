/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 * <p>
 * This program is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation, either version 2 of the License, or (at your option) any later
 * version.
 ******************************************************************************/
package com.xperia64.timidityae.gui.dialogs;

import android.content.ContentResolver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.database.Cursor;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.TimidityActivity;
import com.xperia64.timidityae.synth.CfgStudio;
import com.xperia64.timidityae.synth.MixToCfgBuilder;
import com.xperia64.timidityae.util.AppBroadcast;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.DefaultSoundfontInstaller;
import com.xperia64.timidityae.util.ObjectSerializer;
import com.xperia64.timidityae.util.SettingsStorage;
import com.xperia64.timidityae.util.SongMixPresetStore;
import com.xperia64.timidityae.util.SoundfontCatalog;
import com.xperia64.timidityae.util.SoundfontVault;
import com.xperia64.timidityae.util.TextDecoder;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Exports current live mixer swaps &amp; volume adjustments into a brand-new
 * {@code .cfg} file via SAF without modifying or overwriting the original base
 * {@code .cfg} or SoundFont.
 */
public final class MixToCfgExportDialog implements DefaultLifecycleObserver {

	private static final AtomicInteger REGISTRY_SEQ = new AtomicInteger();
	private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "synthdeck-mix-to-cfg");
		t.setDaemon(true);
		return t;
	});

	private final AppCompatActivity host;
	private final Context appCtx;
	private final ContentResolver resolver;
	private final Handler main = new Handler(Looper.getMainLooper());
	private final Runnable onApplied;

	private final AlertDialog dialog;
	private final TextView baseInfo;
	private final TextView modeDiffBtn;
	private final TextView modeCopyBtn;
	private final TextView modeDesc;
	private final CheckBox applyVolBox;
	private final TextView statusView;
	private final LinearLayout itemContainer;
	private final TextView warningsView;
	private final TextView previewToggle;
	private final TextView previewText;
	private Button saveButton;

	private final ActivityResultLauncher<String> saveLauncher;
	private final int primaryContainer;
	private final int onPrimaryContainer;
	private final int defaultSurface;
	private final int defaultText;
	private final float dp;

	private List<MixToCfgBuilder.BaseSource> baseSources = Collections.emptyList();
	private String standaloneBaseText;
	private final List<MixToCfgBuilder.ChannelItem> items = new ArrayList<>();
	private final Map<String, String> standaloneBaseBindings = new HashMap<>();
	private MixToCfgBuilder.ExportMode mode = MixToCfgBuilder.ExportMode.DIFF_SOURCE;
	private MixToCfgBuilder.BuildResult latestBuild;
	private boolean previewExpanded = false;
	private boolean busy = false;
	private boolean disposed = false;

	public static void show(Context context, Runnable onApplied) {
		AppCompatActivity act = unwrapActivity(context);
		if (act == null || act.isFinishing() || act.isDestroyed()) return;
		if (!JNIHandler.hasAnyChannelOverride()) {
			Toast.makeText(act, R.string.mix_cfg_no_changes, Toast.LENGTH_SHORT).show();
			return;
		}
		new MixToCfgExportDialog(act, onApplied).open();
	}

	private static AppCompatActivity unwrapActivity(Context ctx) {
		Context cur = ctx;
		while (cur instanceof android.content.ContextWrapper) {
			if (cur instanceof AppCompatActivity) return (AppCompatActivity) cur;
			cur = ((android.content.ContextWrapper) cur).getBaseContext();
		}
		return null;
	}

	private MixToCfgExportDialog(AppCompatActivity host, Runnable onApplied) {
		this.host = host;
		this.appCtx = host.getApplicationContext();
		this.resolver = host.getContentResolver();
		this.onApplied = onApplied;
		this.dp = host.getResources().getDisplayMetrics().density;

		View root = LayoutInflater.from(host).inflate(R.layout.mix_to_cfg_dialog, null);
		baseInfo = root.findViewById(R.id.mixCfgBaseInfo);
		modeDiffBtn = root.findViewById(R.id.mixCfgModeDiff);
		modeCopyBtn = root.findViewById(R.id.mixCfgModeCopy);
		modeDesc = root.findViewById(R.id.mixCfgModeDesc);
		applyVolBox = root.findViewById(R.id.mixCfgApplyVol);
		statusView = root.findViewById(R.id.mixCfgStatus);
		itemContainer = root.findViewById(R.id.mixCfgItemContainer);
		warningsView = root.findViewById(R.id.mixCfgWarnings);
		previewToggle = root.findViewById(R.id.mixCfgPreviewToggle);
		previewText = root.findViewById(R.id.mixCfgPreviewText);

		primaryContainer = MaterialColors.getColor(
				root, com.google.android.material.R.attr.colorPrimaryContainer, 0xff1e4d5c);
		onPrimaryContainer = MaterialColors.getColor(
				root, com.google.android.material.R.attr.colorOnPrimaryContainer, 0xffffffff);
		defaultSurface = MaterialColors.getColor(
				root, com.google.android.material.R.attr.colorSurfaceVariant, 0xff2a3b4a);
		defaultText = MaterialColors.getColor(
				root, com.google.android.material.R.attr.colorOnSurface, 0xffffffff);

		dialog = new MaterialAlertDialogBuilder(host)
				.setTitle(R.string.mix_cfg_title)
				.setView(root)
				.setPositiveButton(R.string.mix_cfg_save_as, null)
				.setNegativeButton(android.R.string.cancel, null)
				.create();

		String regKey = "mix-to-cfg-" + REGISTRY_SEQ.incrementAndGet();
		saveLauncher = host.getActivityResultRegistry().register(
				regKey,
				new ActivityResultContracts.CreateDocument("application/octet-stream"),
				uri -> {
					if (uri != null && !disposed) {
						writeToUri(uri);
					}
				});

		dialog.setOnDismissListener(d -> dispose());
		host.getLifecycle().addObserver(this);

		modeDiffBtn.setOnClickListener(v -> {
			v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
			mode = MixToCfgBuilder.ExportMode.DIFF_SOURCE;
			updateModeUi();
			rebuildPreview();
		});
		modeCopyBtn.setOnClickListener(v -> {
			if (!canStandaloneCopy()) return;
			v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
			mode = MixToCfgBuilder.ExportMode.STANDALONE_COPY;
			updateModeUi();
			rebuildPreview();
		});
		applyVolBox.setOnCheckedChangeListener((b, checked) -> {
			rebuildItemRows();
			rebuildPreview();
		});
		previewToggle.setOnClickListener(v -> {
			v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
			previewExpanded = !previewExpanded;
			previewToggle.setText(previewExpanded ? R.string.mix_cfg_preview_hide : R.string.mix_cfg_preview_show);
			previewText.setVisibility(previewExpanded ? View.VISIBLE : View.GONE);
		});
	}

	private void open() {
		if (host.isFinishing() || host.isDestroyed()) {
			dispose();
			return;
		}
		dialog.show();
		saveButton = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
		if (saveButton != null) {
			saveButton.setEnabled(false);
			saveButton.setOnClickListener(v -> launchSavePicker());
		}
		statusView.setText(R.string.mix_cfg_loading);
		statusView.setVisibility(View.VISIBLE);
		updateModeUi();
		loadSnapshotAsync();
	}

	private void dispose() {
		if (disposed) return;
		disposed = true;
		host.getLifecycle().removeObserver(this);
		try {
			saveLauncher.unregister();
		} catch (RuntimeException ignored) {
		}
	}

	@Override
	public void onDestroy(LifecycleOwner owner) {
		if (dialog.isShowing()) {
			try {
				dialog.dismiss();
			} catch (RuntimeException ignored) {
			}
		}
		dispose();
	}

	private boolean canStandaloneCopy() {
		return standaloneBaseText != null && !standaloneBaseText.trim().isEmpty();
	}

	private void updateModeUi() {
		boolean allowCopy = canStandaloneCopy();
		if (!allowCopy && mode == MixToCfgBuilder.ExportMode.STANDALONE_COPY) {
			mode = MixToCfgBuilder.ExportMode.DIFF_SOURCE;
		}
		styleChip(modeDiffBtn, mode == MixToCfgBuilder.ExportMode.DIFF_SOURCE, true);
		styleChip(modeCopyBtn, mode == MixToCfgBuilder.ExportMode.STANDALONE_COPY, allowCopy);
		modeDesc.setText(mode == MixToCfgBuilder.ExportMode.DIFF_SOURCE
				? R.string.mix_cfg_mode_diff_desc
				: R.string.mix_cfg_mode_copy_desc);
	}

	private void styleChip(TextView chip, boolean selected, boolean enabled) {
		chip.setEnabled(enabled);
		chip.setAlpha(enabled ? 1f : 0.45f);
		ViewCompat.setBackgroundTintList(chip, ColorStateList.valueOf(selected ? primaryContainer : defaultSurface));
		chip.setTextColor(selected ? onPrimaryContainer : defaultText);
	}

	private void loadSnapshotAsync() {
		final String[] gmInstNames = host.getResources().getStringArray(R.array.midi_instruments);
		final String[] gmDrumNames = host.getResources().getStringArray(R.array.midi_drum_kits);
		WORKER.execute(() -> {
			try {
				PreparedSnapshot snap = prepareSnapshot(appCtx, gmInstNames, gmDrumNames);
				main.post(() -> {
					if (disposed || host.isFinishing() || host.isDestroyed()) return;
					baseSources = snap.bases;
					standaloneBaseText = snap.standaloneBaseText;
					standaloneBaseBindings.clear();
					standaloneBaseBindings.putAll(snap.standaloneBaseBindings);
					items.clear();
					items.addAll(snap.items);

					String baseLabel = formatBaseLabel(baseSources);
					baseInfo.setText(host.getString(R.string.mix_cfg_base_label, baseLabel));
					boolean anyVol = false;
					for (MixToCfgBuilder.ChannelItem it : items) {
						if (it.volumeChanged) {
							anyVol = true;
							break;
						}
					}
					applyVolBox.setChecked(anyVol);
					applyVolBox.setVisibility(anyVol ? View.VISIBLE : View.GONE);
					updateModeUi();

					if (items.isEmpty()) {
						statusView.setText(R.string.mix_cfg_no_changes);
						statusView.setVisibility(View.VISIBLE);
					} else {
						statusView.setVisibility(View.GONE);
					}
					rebuildItemRows();
					rebuildPreview();
				});
			} catch (Exception e) {
				main.post(() -> {
					if (disposed) return;
					statusView.setText(R.string.mix_cfg_prepare_failed);
					statusView.setVisibility(View.VISIBLE);
				});
			}
		});
	}

	private void rebuildItemRows() {
		itemContainer.removeAllViews();
		boolean applyVol = applyVolBox.isChecked();
		for (MixToCfgBuilder.ChannelItem item : items) {
			LinearLayout row = new LinearLayout(host);
			row.setOrientation(LinearLayout.VERTICAL);
			row.setBackgroundResource(R.drawable.bg_studio_card);
			int pad = Math.round(8 * dp);
			row.setPadding(pad, pad, pad, pad);
			LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
			rlp.bottomMargin = Math.round(6 * dp);
			row.setLayoutParams(rlp);

			LinearLayout top = new LinearLayout(host);
			top.setOrientation(LinearLayout.HORIZONTAL);
			top.setGravity(Gravity.CENTER_VERTICAL);

			CheckBox cb = new CheckBox(host);
			cb.setChecked(item.included && item.isExportable());
			cb.setEnabled(item.isExportable());
			cb.setOnCheckedChangeListener((b, checked) -> {
				item.included = checked;
				rebuildPreview();
			});
			top.addView(cb);

			String coord = item.isDrum
					? host.getString(R.string.mix_cfg_coord_drum, item.channel + 1, item.targetBank)
					: host.getString(R.string.mix_cfg_coord_melodic, item.channel + 1, item.targetBank, item.targetProgram);
			TextView title = new TextView(host);
			title.setText(host.getString(R.string.mix_cfg_item_title, coord, item.origLabel));
			title.setTextColor(defaultText);
			title.setTextSize(12.5f);
			title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
			LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
					0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
			title.setLayoutParams(tlp);
			top.addView(title);
			row.addView(top);

			TextView arrowLine = new TextView(host);
			String arrowText = host.getString(R.string.mix_cfg_item_arrow, item.isExportable()
					? item.replacementLabel
					: host.getString(R.string.mix_cfg_unresolved_item));
			arrowLine.setText(arrowText);
			arrowLine.setTextColor(item.isExportable() ? 0xFF8FD8E8 : 0xFFEAB34B);
			arrowLine.setTextSize(12f);
			arrowLine.setPadding(Math.round(32 * dp), 0, 0, Math.round(4 * dp));
			row.addView(arrowLine);

			if (item.isExportable()) {
				LinearLayout ampRow = new LinearLayout(host);
				ampRow.setOrientation(LinearLayout.HORIZONTAL);
				ampRow.setGravity(Gravity.CENTER_VERTICAL);
				ampRow.setPadding(Math.round(32 * dp), 0, 0, 0);

				final TextView ampLabel = new TextView(host);
				ampLabel.setTextSize(11.5f);
				ampLabel.setTextColor(defaultText);
				updateAmpLabel(ampLabel, item, applyVol);
				LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
						0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
				ampLabel.setLayoutParams(alp);
				ampRow.addView(ampLabel);

				TextView minusBtn = makeSmallStepBtn("−5%");
				TextView resetBtn = makeSmallStepBtn("100%");
				TextView plusBtn = makeSmallStepBtn("+5%");

				minusBtn.setOnClickListener(v -> {
					v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
					item.ampScalePercent = MixToCfgBuilder.clampScale(item.effectiveScale(applyVolBox.isChecked()) - 5);
					item.customAmpEdited = true;
					updateAmpLabel(ampLabel, item, applyVolBox.isChecked());
					rebuildPreview();
				});
				resetBtn.setOnClickListener(v -> {
					v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
					item.ampScalePercent = 100;
					item.customAmpEdited = true;
					updateAmpLabel(ampLabel, item, applyVolBox.isChecked());
					rebuildPreview();
				});
				plusBtn.setOnClickListener(v -> {
					v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
					item.ampScalePercent = MixToCfgBuilder.clampScale(item.effectiveScale(applyVolBox.isChecked()) + 5);
					item.customAmpEdited = true;
					updateAmpLabel(ampLabel, item, applyVolBox.isChecked());
					rebuildPreview();
				});
				ampRow.addView(minusBtn);
				ampRow.addView(resetBtn);
				ampRow.addView(plusBtn);
				row.addView(ampRow);
			}

			itemContainer.addView(row);
		}
	}

	private void updateAmpLabel(TextView label, MixToCfgBuilder.ChannelItem item, boolean applyVol) {
		int scale = item.effectiveScale(applyVol);
		if (item.isDrum) {
			label.setText(host.getString(R.string.mix_cfg_amp_drum_scale, scale));
		} else {
			int amp = MixToCfgBuilder.scaleAmp(item.baseAmp, scale);
			label.setText(host.getString(R.string.mix_cfg_amp_value, amp, scale));
		}
	}

	private TextView makeSmallStepBtn(String text) {
		TextView btn = new TextView(host);
		btn.setText(text);
		btn.setTextSize(11f);
		btn.setTextColor(defaultText);
		btn.setGravity(Gravity.CENTER);
		btn.setBackgroundResource(R.drawable.bg_studio_chip);
		ViewCompat.setBackgroundTintList(btn, ColorStateList.valueOf(defaultSurface));
		int px = Math.round(7 * dp);
		int py = Math.round(3 * dp);
		btn.setPadding(px, py, px, py);
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
		lp.setMarginStart(Math.round(4 * dp));
		btn.setLayoutParams(lp);
		btn.setClickable(true);
		btn.setFocusable(true);
		return btn;
	}

	private void rebuildPreview() {
		latestBuild = MixToCfgBuilder.build(
				baseSources, standaloneBaseText, items, mode, applyVolBox.isChecked());
		if (saveButton != null) {
			saveButton.setEnabled(!busy && latestBuild.exportedCount > 0);
		}
		if (latestBuild.warnings.isEmpty()) {
			warningsView.setVisibility(View.GONE);
		} else {
			StringBuilder wb = new StringBuilder();
			for (int i = 0; i < latestBuild.warnings.size(); i++) {
				if (i > 0) wb.append('\n');
				wb.append("• ").append(latestBuild.warnings.get(i));
			}
			warningsView.setText(wb.toString());
			warningsView.setVisibility(View.VISIBLE);
		}
		previewText.setText(latestBuild.cfgText);
	}

	private void launchSavePicker() {
		if (busy || latestBuild == null || latestBuild.exportedCount <= 0) return;
		try {
			saveLauncher.launch(latestBuild.suggestedFileName);
		} catch (RuntimeException e) {
			Toast.makeText(host, R.string.fb_no_picker, Toast.LENGTH_SHORT).show();
		}
	}

	private void writeToUri(Uri uri) {
		if (busy || latestBuild == null) return;
		final MixToCfgBuilder.BuildResult built = latestBuild;
		final List<MixToCfgBuilder.BaseSource> basesSnapshot = new ArrayList<>(baseSources);
		final Map<String, String> extraBindings = (mode == MixToCfgBuilder.ExportMode.STANDALONE_COPY)
				? new HashMap<>(standaloneBaseBindings)
				: Collections.emptyMap();
		final boolean applyVol = applyVolBox.isChecked();
		final Set<Integer> bakedInstChannels = new HashSet<>();
		final Set<Integer> bakedVolChannels = new HashSet<>();
		for (MixToCfgBuilder.ChannelItem it : items) {
			if (!it.included || !it.isExportable() || !it.hasEffectiveChange(applyVol)) continue;
			if (it.instrumentChanged) bakedInstChannels.add(it.channel);
			if (it.volumeChanged && it.effectiveScale(applyVol) != 100) bakedVolChannels.add(it.channel);
		}

		busy = true;
		if (saveButton != null) saveButton.setEnabled(false);

		WORKER.execute(() -> {
			try {
				String outName = SoundfontVault.displayName(appCtx, uri);
				if (outName == null || !outName.toLowerCase(Locale.ROOT).endsWith(".cfg")) {
					throw new IllegalArgumentException("must-be-cfg");
				}
				String uriStr = uri.toString();
				// Hard guard: never allow overwriting any base or referenced source file (checks both URI and POSIX path)
				for (MixToCfgBuilder.BaseSource b : basesSnapshot) {
					if (SoundfontVault.isSameDocument(appCtx, uri, b.ref)) {
						throw new IllegalArgumentException("same-as-base");
					}
				}
				for (String ref : built.boundRefs) {
					if (SoundfontVault.isSameDocument(appCtx, uri, ref)) {
						throw new IllegalArgumentException("same-as-base");
					}
				}

				try {
					resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
				} catch (SecurityException ignored) {
				}
				boolean wasEmptyNewDoc = isNewEmptyDocument(resolver, uri);
				try (OutputStream os = resolver.openOutputStream(uri, "wt")) {
					if (os == null) throw new IOException("openOutputStream null");
					os.write(built.cfgBytes);
				}
				try (InputStream in = resolver.openInputStream(uri)) {
					if (in == null || !CfgStudioDialog.streamMatchesBytes(in, built.cfgBytes)) {
						if (wasEmptyNewDoc) {
							try {
								DocumentsContract.deleteDocument(resolver, uri);
							} catch (Exception ignored) {
							}
						}
						throw new IOException("verify failed");
					}
				}

				List<String> allNames = new ArrayList<>(built.boundNames);
				List<String> allRefs = new ArrayList<>(built.boundRefs);
				for (Map.Entry<String, String> extra : extraBindings.entrySet()) {
					if (!allNames.contains(extra.getKey())) {
						allNames.add(extra.getKey());
						allRefs.add(extra.getValue());
					}
				}
				if (!allNames.isEmpty()) {
					SoundfontVault.rememberStudioSources(appCtx, uriStr, built.cfgBytes, allNames, allRefs);
				}
				SoundfontCatalog.clearCache();

				main.post(() -> {
					busy = false;
					if (disposed || host.isFinishing() || host.isDestroyed()) return;
					dialog.dismiss();
					showDoneDialog(uriStr, outName, built.exportedCount, bakedInstChannels, bakedVolChannels);
				});
			} catch (IllegalArgumentException guardErr) {
				int msgRes = "same-as-base".equals(guardErr.getMessage())
						? R.string.mix_cfg_refuse_overwrite
						: R.string.mix_cfg_name_must_be_cfg;
				main.post(() -> {
					busy = false;
					if (saveButton != null) saveButton.setEnabled(latestBuild != null && latestBuild.exportedCount > 0);
					Toast.makeText(host, msgRes, Toast.LENGTH_LONG).show();
				});
			} catch (Exception e) {
				main.post(() -> {
					busy = false;
					if (saveButton != null) saveButton.setEnabled(latestBuild != null && latestBuild.exportedCount > 0);
					Toast.makeText(host, R.string.mix_cfg_save_failed, Toast.LENGTH_LONG).show();
				});
			}
		});
	}

	private void showDoneDialog(String savedUri, String fileName, int count,
	                            Set<Integer> bakedInstChannels, Set<Integer> bakedVolChannels) {
		AlertDialog done = new MaterialAlertDialogBuilder(host)
				.setTitle(R.string.mix_cfg_done_title)
				.setMessage(host.getString(R.string.mix_cfg_done_message, fileName, count))
				.setPositiveButton(R.string.cfg_studio_use, (d, w) -> applySavedCfg(savedUri, fileName, true, bakedInstChannels, bakedVolChannels))
				.setNeutralButton(R.string.cfg_studio_add, (d, w) -> applySavedCfg(savedUri, fileName, false, bakedInstChannels, bakedVolChannels))
				.setNegativeButton(android.R.string.cancel, null)
				.create();
		done.show();
	}

	private void applySavedCfg(String savedUri, String fileName, boolean switchNow,
	                           Set<Integer> bakedInstChannels, Set<Integer> bakedVolChannels) {
		if (switchNow && JNIHandler.isExportingWav()) {
			Toast.makeText(appCtx, R.string.sf_quick_export_busy, Toast.LENGTH_SHORT).show();
			return;
		}
		SharedPreferences prefs = SettingsStorage.prefs(appCtx);
		String prevRawSf = prefs.getString(Constants.sett_soundfonts, null);
		boolean prevManual = prefs.getBoolean(Constants.sett_man_config, false);
		List<String> current = SettingsStorage.getSoundfontList(appCtx);
		ArrayList<String> updated;
		if (switchNow) {
			// Preserves original base .cfg as '#' commented-out entry so user can switch back in 1 tap.
			updated = QuickSoundfontPickerDialog.buildSingleActiveList(current, savedUri);
		} else {
			updated = new ArrayList<>(current);
			boolean exists = false;
			for (String raw : updated) {
				if (raw == null) continue;
				String clean = raw.startsWith("#") ? raw.substring(1).trim() : raw.trim();
				if (savedUri.equals(clean)) {
					exists = true;
					break;
				}
			}
			if (!exists) updated.add("#" + savedUri);
		}
		try {
			String serialized = ObjectSerializer.serialize(updated);
			SharedPreferences.Editor ed = prefs.edit().putString(Constants.sett_soundfonts, serialized);
			if (switchNow && prevManual) {
				ed.putBoolean(Constants.sett_man_config, false);
			}
			ed.apply();
		} catch (IOException e) {
			Toast.makeText(appCtx, R.string.mix_cfg_save_failed, Toast.LENGTH_SHORT).show();
			return;
		}
		SettingsStorage.reloadSettings(appCtx);

		if (switchNow) {
			// Clear only the channel overrides that were actually baked into the new CFG
			for (Integer ch : bakedInstChannels) {
				if (ch != null && JNIHandler.isChannelInstOverridden(ch)) {
					JNIHandler.clearChannelProgramOverride(ch);
				}
			}
			for (Integer ch : bakedVolChannels) {
				if (ch != null && JNIHandler.isChannelVolOverridden(ch)) {
					JNIHandler.clearChannelVolumeOverride(ch);
				}
			}
			Intent reload = new Intent(Constants.msrv_rec);
			reload.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_reload_libs);
			reload.putExtra(Constants.msrv_prev_soundfonts, prevRawSf);
			reload.putExtra(Constants.msrv_prev_manual_cfg, prevManual);
			reload.putExtra(Constants.msrv_soundfont_label, fileName);
			if (host instanceof TimidityActivity) {
				((TimidityActivity) host).sendServiceCommand(reload);
			} else {
				AppBroadcast.send(appCtx, reload);
			}
			Toast.makeText(appCtx, host.getString(R.string.mix_cfg_switched, fileName), Toast.LENGTH_SHORT).show();
		} else {
			Toast.makeText(appCtx, host.getString(R.string.mix_cfg_added, fileName), Toast.LENGTH_SHORT).show();
		}
		if (onApplied != null) onApplied.run();
	}

	private static String formatBaseLabel(List<MixToCfgBuilder.BaseSource> bases) {
		if (bases == null || bases.isEmpty()) return "TimGM6mb.sf2";
		if (bases.size() == 1) return bases.get(0).fileName;
		return bases.get(0).fileName + " +" + (bases.size() - 1);
	}

	// ------------------------------------------------------------------
	// Background snapshot & resolution
	// ------------------------------------------------------------------

	private static final class PreparedSnapshot {
		final List<MixToCfgBuilder.BaseSource> bases;
		final String standaloneBaseText;
		final Map<String, String> standaloneBaseBindings;
		final List<MixToCfgBuilder.ChannelItem> items;

		PreparedSnapshot(List<MixToCfgBuilder.BaseSource> bases, String standaloneBaseText,
		                 Map<String, String> standaloneBaseBindings, List<MixToCfgBuilder.ChannelItem> items) {
			this.bases = bases;
			this.standaloneBaseText = standaloneBaseText;
			this.standaloneBaseBindings = standaloneBaseBindings;
			this.items = items;
		}
	}

	private static PreparedSnapshot prepareSnapshot(Context appCtx, String[] gmInstNames, String[] gmDrumNames) {
		List<SoundfontCatalog.SourceItem> allSources = SoundfontCatalog.discoverSources(appCtx, true);
		Map<String, SoundfontCatalog.SourceItem> byBaseName = new HashMap<>();
		for (SoundfontCatalog.SourceItem s : allSources) {
			if (s != null && s.displayName != null && !s.displayName.isEmpty()) {
				byBaseName.putIfAbsent(s.displayName.toLowerCase(Locale.ROOT), s);
			}
		}

		List<MixToCfgBuilder.BaseSource> bases = new ArrayList<>();
		List<String> configured = SettingsStorage.getSoundfontList(appCtx);
		for (String raw : configured) {
			if (raw == null) continue;
			String t = raw.trim();
			if (t.isEmpty() || t.startsWith("#")) continue;
			String name = SoundfontVault.prettyName(appCtx, t);
			if (name == null || name.isEmpty()) name = new File(t).getName();
			boolean isCfg = name.toLowerCase(Locale.ROOT).endsWith(".cfg");
			bases.add(new MixToCfgBuilder.BaseSource(t, name, isCfg));
		}
		if (bases.isEmpty()) {
			File defSf = DefaultSoundfontInstaller.getDefaultSoundfontFile(appCtx.getFilesDir());
			bases.add(new MixToCfgBuilder.BaseSource(defSf.getAbsolutePath(), defSf.getName(), false));
		}

		// Parse active base CFG (if any) so GM swaps & volume-only edits preserve exact base amp/font
		SoundfontCatalog.CfgSummary activeCfgSummary = null;
		String standaloneText = null;
		Map<String, String> standaloneBindings = new HashMap<>();
		MixToCfgBuilder.BaseSource primarySfBase = null;
		for (MixToCfgBuilder.BaseSource b : bases) {
			if (b.isCfg) {
				String stagedPath = SoundfontVault.enginePathFor(appCtx, b.ref);
				if (stagedPath != null) {
					SoundfontCatalog.CfgSummary parsed = SoundfontCatalog.parseCfgFile(new File(stagedPath));
					if (parsed != null) activeCfgSummary = parsed;
				}
			} else {
				primarySfBase = b;
			}
		}
		if (bases.size() == 1 && bases.get(0).isCfg) {
			byte[] rawBase = readRawSourceBytes(appCtx, bases.get(0).ref);
			if (rawBase != null && rawBase.length > 0 && rawBase.length <= 2 * 1024 * 1024) {
				standaloneText = TextDecoder.stripBom(TextDecoder.decodeAuto(rawBase, 0, rawBase.length));
				// Preserve any existing SAF studio bindings from the base CFG first, then supplement from catalog
				standaloneBindings.putAll(SoundfontVault.readStudioSourceBindings(appCtx, bases.get(0).ref, rawBase));
				if (activeCfgSummary != null) {
					collectBaseCfgFontBindings(activeCfgSummary, byBaseName, standaloneBindings);
				}
			}
		}

		int maxCh = JNIHandler.isUsingFluidSynth() ? 16 : Math.min(32, Math.max(16, JNIHandler.MAX_CHANNELS));
		List<MixToCfgBuilder.ChannelItem> out = new ArrayList<>();
		for (int ch = 0; ch < maxCh; ch++) {
			boolean instOv = JNIHandler.isChannelInstOverridden(ch);
			boolean volOv = JNIHandler.isChannelVolOverridden(ch);
			if (!instOv && !volOv) continue;

			boolean isDrum = JNIHandler.isChannelDrum(ch);
			int rawOrigProg = JNIHandler.getChannelSongOriginalProgram(ch);
			if (rawOrigProg < 0 && !instOv) continue;
			int origProg = Math.max(0, Math.min(127, rawOrigProg));
			int curBank = Math.max(0, Math.min(127, JNIHandler.getChannelBank(ch)));
			int targetBank = isDrum ? origProg : curBank;
			int targetProg = origProg;
			int origVol = JNIHandler.getChannelSongOriginalVolume(ch);
			int ovVol = volOv ? JNIHandler.getChannelVolume(ch) : -1;

			String origName = lookupGmName(isDrum ? gmDrumNames : gmInstNames, origProg);
			SongMixPresetStore.ExternalInstrumentSpec ext = instOv ? JNIHandler.getChannelExternalSpec(ch) : null;

			if (ext != null) {
				MixToCfgBuilder.ChannelItem item = buildExternalItem(
						appCtx, ch, isDrum, targetBank, targetProg, origName,
						origVol, ovVol, volOv, ext, byBaseName);
				out.add(item);
			} else {
				int activeProg = instOv
						? Math.max(0, Math.min(127, JNIHandler.getChannelProgram(ch)))
						: origProg;
				String repName = instOv
						? lookupGmName(isDrum ? gmDrumNames : gmInstNames, activeProg)
						: origName + " (Vol " + origVol + "→" + ovVol + ")";
				MixToCfgBuilder.ChannelItem item = buildBaseOrGmItem(
						appCtx, ch, isDrum, targetBank, targetProg, origName, repName,
						instOv, volOv, origVol, ovVol, curBank, activeProg,
						activeCfgSummary, primarySfBase, byBaseName);
				out.add(item);
			}
		}
		return new PreparedSnapshot(bases, standaloneText, standaloneBindings, out);
	}

	private static MixToCfgBuilder.ChannelItem buildExternalItem(
			Context appCtx, int ch, boolean isDrum, int targetBank, int targetProg,
			String origName, int origVol, int ovVol, boolean volOv,
			SongMixPresetStore.ExternalInstrumentSpec ext,
			Map<String, SoundfontCatalog.SourceItem> byBaseName) {
		String repLabel = (ext.displayLabel != null && !ext.displayLabel.isEmpty())
				? ext.displayLabel
				: (ext.sourceName + " · " + ext.presetName);
		SongMixPresetStore.InstrumentMode mode = ext.resolveMode();

		if (mode == SongMixPresetStore.InstrumentMode.EXTERNAL_SF2) {
			String sfName = ext.sourceName;
			String sfRef = ext.sourceRef;
			if (isDrum) {
				List<MixToCfgBuilder.DrumKeyEntry> keys = extractSf2DrumKeys(
						appCtx, sfRef, sfName, ext.sfPreset, ext.amp, ext.pan, ext.note);
				return new MixToCfgBuilder.ChannelItem(
						ch, true, targetBank, targetProg, origName, repLabel,
						true, volOv, origVol, ovVol,
						false, sfName, sfRef, 128, ext.sfPreset, ext.amp, ext.pan, ext.note, keys);
			}
			return new MixToCfgBuilder.ChannelItem(
					ch, false, targetBank, targetProg, origName, repLabel,
					true, volOv, origVol, ovVol,
					false, sfName, sfRef, ext.sfBank, ext.sfPreset, ext.amp, ext.pan, ext.note, null);
		}

		if (mode == SongMixPresetStore.InstrumentMode.EXTERNAL_CFG_DRUMSET) {
			List<MixToCfgBuilder.DrumKeyEntry> keys = extractCfgDrumKeys(
					appCtx, ext.sourceRef, ext.cfgBankOrKit, byBaseName);
			return new MixToCfgBuilder.ChannelItem(
					ch, true, targetBank, targetProg, origName, repLabel,
					true, volOv, origVol, ovVol,
					false, ext.sourceName, ext.sourceRef, 128, ext.cfgBankOrKit, -1, -1, -1, keys);
		}

		// EXTERNAL_CFG_SINGLE
		boolean isPat = (ext.cfgEntryKind == SoundfontCatalog.KIND_GUS_PAT);
		String rawTarget = (ext.cfgTargetFile != null && !ext.cfgTargetFile.isEmpty())
				? ext.cfgTargetFile : ext.sourceName;
		String baseName = new File(rawTarget.replace('\\', '/')).getName();
		String targetRef = resolveFontRef(baseName, ext.sourceRef, byBaseName);
		if (isDrum) {
			List<MixToCfgBuilder.DrumKeyEntry> keys = extractSf2DrumKeys(
					appCtx, targetRef, baseName, ext.sfPreset, ext.amp, ext.pan, ext.note);
			return new MixToCfgBuilder.ChannelItem(
					ch, true, targetBank, targetProg, origName, repLabel,
					true, volOv, origVol, ovVol,
					isPat, baseName, targetRef, 128, ext.sfPreset, ext.amp, ext.pan, ext.note, keys);
		}
		return new MixToCfgBuilder.ChannelItem(
				ch, false, targetBank, targetProg, origName, repLabel,
				true, volOv, origVol, ovVol,
				isPat, baseName, targetRef, ext.sfBank, ext.sfPreset, ext.amp, ext.pan, ext.note, null);
	}

	private static MixToCfgBuilder.ChannelItem buildBaseOrGmItem(
			Context appCtx, int ch, boolean isDrum, int targetBank, int targetProg,
			String origName, String repName, boolean instOv, boolean volOv,
			int origVol, int ovVol, int curBank, int activeProg,
			SoundfontCatalog.CfgSummary activeCfg, MixToCfgBuilder.BaseSource primarySf,
			Map<String, SoundfontCatalog.SourceItem> byBaseName) {
		if (isDrum) {
			List<MixToCfgBuilder.DrumKeyEntry> keys = new ArrayList<>();
			if (activeCfg != null) {
				List<SoundfontCatalog.CfgSummary.PatchDef> defs = activeCfg.drumsets.get(activeProg);
				if (defs == null && activeProg != 0) defs = activeCfg.drumsets.get(0);
				if (defs != null) {
					for (SoundfontCatalog.CfgSummary.PatchDef d : defs) {
						String base = new File(d.targetFile.replace('\\', '/')).getName();
						String ref = resolveFontRef(base, "", byBaseName);
						keys.add(new MixToCfgBuilder.DrumKeyEntry(
								d.program, d.kind == SoundfontCatalog.KIND_GUS_PAT,
								base, ref, d.sfBank, d.sfPreset, d.sfKey, d.amp, d.pan, d.note));
					}
				}
			}
			if (keys.isEmpty() && primarySf != null) {
				keys = extractSf2DrumKeys(appCtx, primarySf.ref, primarySf.fileName, activeProg, -1, -1, -1);
			}
			return new MixToCfgBuilder.ChannelItem(
					ch, true, targetBank, targetProg, origName, repName,
					instOv, volOv, origVol, ovVol,
					false, "", "", 128, activeProg, -1, -1, -1, keys);
		}

		// Melodic lookup in active CFG first, then fallback to primary SF2
		SoundfontCatalog.CfgSummary.PatchDef found = findMelodicPatch(activeCfg, curBank, activeProg);
		if (found != null) {
			String base = new File(found.targetFile.replace('\\', '/')).getName();
			String ref = resolveFontRef(base, "", byBaseName);
			return new MixToCfgBuilder.ChannelItem(
					ch, false, targetBank, targetProg, origName, repName,
					instOv, volOv, origVol, ovVol,
					found.kind == SoundfontCatalog.KIND_GUS_PAT,
					base, ref, found.sfBank, found.sfPreset, found.amp, found.pan, found.note, null);
		}
		if (primarySf != null) {
			return new MixToCfgBuilder.ChannelItem(
					ch, false, targetBank, targetProg, origName, repName,
					instOv, volOv, origVol, ovVol,
					false, primarySf.fileName, primarySf.ref, curBank, activeProg, -1, -1, -1, null);
		}
		if (activeCfg != null && !activeCfg.soundfontRefs.isEmpty()) {
			String base = new File(activeCfg.soundfontRefs.get(0).replace('\\', '/')).getName();
			String ref = resolveFontRef(base, "", byBaseName);
			return new MixToCfgBuilder.ChannelItem(
					ch, false, targetBank, targetProg, origName, repName,
					instOv, volOv, origVol, ovVol,
					false, base, ref, curBank, activeProg, -1, -1, -1, null);
		}
		return new MixToCfgBuilder.ChannelItem(
				ch, false, targetBank, targetProg, origName, repName,
				instOv, volOv, origVol, ovVol,
				false, "", "", curBank, activeProg, -1, -1, -1, null);
	}

	private static SoundfontCatalog.CfgSummary.PatchDef findMelodicPatch(
			SoundfontCatalog.CfgSummary cfg, int bank, int prog) {
		if (cfg == null) return null;
		SoundfontCatalog.CfgSummary.PatchDef exact = null;
		SoundfontCatalog.CfgSummary.PatchDef fallback = null;
		for (SoundfontCatalog.CfgSummary.PatchDef d : cfg.melodic) {
			if (d.program != prog) continue;
			if (d.bank == bank) exact = d;
			else if (d.bank == 0) fallback = d;
		}
		return exact != null ? exact : fallback;
	}

	private static List<MixToCfgBuilder.DrumKeyEntry> extractCfgDrumKeys(
			Context appCtx, String cfgRef, int kitNumber,
			Map<String, SoundfontCatalog.SourceItem> byBaseName) {
		List<MixToCfgBuilder.DrumKeyEntry> out = new ArrayList<>();
		String staged = SoundfontVault.enginePathFor(appCtx, cfgRef);
		if (staged == null) return out;
		SoundfontCatalog.CfgSummary parsed = SoundfontCatalog.parseCfgFile(new File(staged));
		if (parsed == null) return out;
		List<SoundfontCatalog.CfgSummary.PatchDef> defs = parsed.drumsets.get(kitNumber);
		if (defs == null && kitNumber != 0) defs = parsed.drumsets.get(0);
		if (defs == null) return out;
		for (SoundfontCatalog.CfgSummary.PatchDef d : defs) {
			String base = new File(d.targetFile.replace('\\', '/')).getName();
			String ref = resolveFontRef(base, "", byBaseName);
			out.add(new MixToCfgBuilder.DrumKeyEntry(
					d.program, d.kind == SoundfontCatalog.KIND_GUS_PAT,
					base, ref, d.sfBank, d.sfPreset, d.sfKey, d.amp, d.pan, d.note));
		}
		return out;
	}

	private static boolean isNewEmptyDocument(ContentResolver resolver, Uri uri) {
		try (Cursor c = resolver.query(uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
			if (c != null && c.moveToFirst()) {
				if (c.isNull(0)) return true;
				return c.getLong(0) == 0L;
			}
		} catch (Exception ignored) {
		}
		return false;
	}

	private static List<MixToCfgBuilder.DrumKeyEntry> extractSf2DrumKeys(
			Context appCtx, String sfRef, String sfName, int sfPreset, int amp, int pan, int note) {
		List<Integer> keys = new ArrayList<>();
		try {
			if (sfName != null && sfName.toLowerCase(Locale.ROOT).endsWith(".sf2")) {
				CfgStudio.SoundFont sf = null;
				if (sfRef != null && sfRef.startsWith("content://")) {
					try (ParcelFileDescriptor pfd = appCtx.getContentResolver().openFileDescriptor(Uri.parse(sfRef), "r")) {
						if (pfd != null) {
							try (FileInputStream fis = new FileInputStream(pfd.getFileDescriptor())) {
								sf = CfgStudio.SoundFont.open(fis.getChannel(), null, sfName, sfRef);
							}
						}
					}
				} else {
					String enginePath = SoundfontVault.enginePathFor(appCtx, sfRef);
					if (enginePath != null) {
						File f = new File(enginePath);
						if (f.isFile() && f.length() > 12) {
							sf = CfgStudio.SoundFont.open(f);
						}
					}
				}
				if (sf != null) {
					CfgStudio.Preset drum = null;
					for (CfgStudio.Preset p : sf.presets.values()) {
						if (p.bank == 128 && p.program == sfPreset) {
							drum = p;
							break;
						}
					}
					if (drum != null) {
						Set<Integer> covered = new HashSet<>();
						for (CfgStudio.Zone z : drum.zones) {
							int lo = Math.max(0, z.low);
							int hi = Math.min(127, z.high);
							for (int k = lo; k <= hi; k++) covered.add(k);
						}
						keys.addAll(covered);
						Collections.sort(keys);
					}
				}
			}
		} catch (Exception ignored) {
		}
		if (keys.isEmpty()) {
			// Standard GS/GM drum key range fallback (e.g., for .sf3)
			for (int k = 25; k <= 88; k++) keys.add(k);
		}
		List<MixToCfgBuilder.DrumKeyEntry> out = new ArrayList<>(keys.size());
		for (int k : keys) {
			out.add(new MixToCfgBuilder.DrumKeyEntry(
					k, false, sfName, sfRef, 128, sfPreset, k, amp, pan, note));
		}
		return out;
	}

	private static String resolveFontRef(String baseName, String fallbackRef,
	                                     Map<String, SoundfontCatalog.SourceItem> byBaseName) {
		if (baseName != null && !baseName.isEmpty()) {
			SoundfontCatalog.SourceItem hit = byBaseName.get(baseName.toLowerCase(Locale.ROOT));
			if (hit != null && hit.ref != null && !hit.ref.isEmpty()) {
				return hit.ref;
			}
		}
		return fallbackRef != null ? fallbackRef : "";
	}

	private static void collectBaseCfgFontBindings(SoundfontCatalog.CfgSummary cfg,
	                                               Map<String, SoundfontCatalog.SourceItem> byBaseName,
	                                               Map<String, String> out) {
		for (String ref : cfg.soundfontRefs) {
			String base = new File(ref.replace('\\', '/')).getName();
			String resolved = resolveFontRef(base, "", byBaseName);
			if (!resolved.isEmpty()) {
				out.putIfAbsent(ref, resolved);
				out.putIfAbsent(base, resolved);
			}
		}
		for (SoundfontCatalog.CfgSummary.PatchDef d : cfg.melodic) {
			String base = new File(d.targetFile.replace('\\', '/')).getName();
			String resolved = resolveFontRef(base, "", byBaseName);
			if (!resolved.isEmpty()) {
				out.putIfAbsent(d.targetFile, resolved);
				out.putIfAbsent(base, resolved);
			}
		}
		for (List<SoundfontCatalog.CfgSummary.PatchDef> list : cfg.drumsets.values()) {
			for (SoundfontCatalog.CfgSummary.PatchDef d : list) {
				String base = new File(d.targetFile.replace('\\', '/')).getName();
				String resolved = resolveFontRef(base, "", byBaseName);
				if (!resolved.isEmpty()) {
					out.putIfAbsent(d.targetFile, resolved);
					out.putIfAbsent(base, resolved);
				}
			}
		}
	}

	private static byte[] readRawSourceBytes(Context c, String ref) {
		if (ref == null || ref.isEmpty()) return null;
		try (InputStream in = ref.startsWith("content://")
				? c.getContentResolver().openInputStream(Uri.parse(ref))
				: new FileInputStream(new File(ref))) {
			if (in == null) return null;
			java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
			byte[] buf = new byte[16384];
			int total = 0;
			int n;
			while ((n = in.read(buf)) != -1) {
				total += n;
				if (total > 2 * 1024 * 1024) return null;
				bos.write(buf, 0, n);
			}
			return bos.toByteArray();
		} catch (Exception ignored) {
			return null;
		}
	}

	private static String lookupGmName(String[] names, int prog) {
		if (names == null || names.length == 0) return "#" + prog;
		int idx = Math.max(0, Math.min(names.length - 1, prog));
		return names[idx].replaceFirst("^\\d+\\.\\s*", "");
	}
}
