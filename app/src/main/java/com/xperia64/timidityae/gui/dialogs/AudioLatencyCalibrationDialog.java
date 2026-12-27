/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 * <p>
 * This program is free software: you can redistribute it and/or modify it under
 * the terms of the GNU Public License as published by the Free Software
 * Foundation, either version 2 of the License, or (at your option) any later
 * version.
 ******************************************************************************/
package com.xperia64.timidityae.gui.dialogs;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.preference.PreferenceManager;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.synth.AudioLatencyMonitor;

import java.util.Locale;

/**
 * Shared audio-sync delay calibration dialog for Bluetooth and local output routes.
 * Persists user trim offsets under {@link AudioLatencyMonitor#PREF_OFFSET_BT_MS} and
 * {@link AudioLatencyMonitor#PREF_OFFSET_LOCAL_MS} so Piano Roll, Meters, Keys, and FFT
 * stay synchronized immediately.
 */
public final class AudioLatencyCalibrationDialog {

	public static final int OFFSET_MIN_MS = -300;
	public static final int OFFSET_MAX_MS = 300;
	public static final int OFFSET_STEP_MS = 5;

	private AudioLatencyCalibrationDialog() {
	}

	public static AudioLatencyMonitor.Snapshot sampleSafe(Context ctx) {
		if (ctx != null) {
			try {
				AudioLatencyMonitor.Snapshot snap = JNIHandler.getAudioLatencySnapshot(ctx);
				if (snap != null) return snap;
			} catch (Throwable ignored) {
			}
		}
		return new AudioLatencyMonitor.Snapshot(
				AudioLatencyMonitor.RouteKind.STANDARD, false, "", 30, 0);
	}

	public static int readUserOffsetMs(Context ctx, boolean isBluetooth) {
		if (ctx == null) return 0;
		SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(ctx);
		String key = isBluetooth ? AudioLatencyMonitor.PREF_OFFSET_BT_MS : AudioLatencyMonitor.PREF_OFFSET_LOCAL_MS;
		return clampOffset(prefs.getInt(key, 0));
	}

	public static int clampOffset(int offsetMs) {
		return Math.max(OFFSET_MIN_MS, Math.min(OFFSET_MAX_MS, offsetMs));
	}

	public static AlertDialog show(Activity act, Runnable onOffsetChanged) {
		if (act == null || act.isFinishing() || act.isDestroyed()) return null;
		final Context ctx = act;
		final AudioLatencyMonitor.Snapshot openSnap = sampleSafe(ctx);
		final boolean editingBt = openSnap.isBluetooth;
		final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(ctx);
		final int[] curOffset = { readUserOffsetMs(ctx, editingBt) };

		final int padH = dp(ctx, 22);
		final int padV = dp(ctx, 12);
		final int colorOnSurface = resolveThemeColor(ctx, com.google.android.material.R.attr.colorOnSurface, 0xFFECEFF4);
		final int colorMuted = resolveThemeColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFFB0B8C4);

		LinearLayout root = new LinearLayout(ctx);
		root.setOrientation(LinearLayout.VERTICAL);
		root.setPadding(padH, padV, padH, dp(ctx, 4));

		TextView routeView = new TextView(ctx);
		routeView.setText(formatRouteLabel(ctx, openSnap));
		routeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
		routeView.setTextColor(colorOnSurface);
		root.addView(routeView);

		final TextView statsView = new TextView(ctx);
		statsView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
		statsView.setTextColor(colorMuted);
		LinearLayout.LayoutParams statsLp = new LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
		statsLp.topMargin = dp(ctx, 6);
		statsLp.bottomMargin = dp(ctx, 12);
		root.addView(statsView, statsLp);

		final SeekBar seekBar = new SeekBar(ctx);
		seekBar.setMax((OFFSET_MAX_MS - OFFSET_MIN_MS) / OFFSET_STEP_MS);
		root.addView(seekBar);

		LinearLayout rangeRow = new LinearLayout(ctx);
		rangeRow.setOrientation(LinearLayout.HORIZONTAL);
		LinearLayout.LayoutParams rangeLp = new LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
		rangeLp.topMargin = dp(ctx, 2);
		rangeRow.addView(makeRangeLabel(ctx, ctx.getString(R.string.piano_latency_range_min), Gravity.START, colorMuted));
		rangeRow.addView(makeRangeLabel(ctx, ctx.getString(R.string.piano_latency_range_zero), Gravity.CENTER_HORIZONTAL, colorMuted));
		rangeRow.addView(makeRangeLabel(ctx, ctx.getString(R.string.piano_latency_range_max), Gravity.END, colorMuted));
		root.addView(rangeRow, rangeLp);

		LinearLayout btnRow = new LinearLayout(ctx);
		btnRow.setOrientation(LinearLayout.HORIZONTAL);
		btnRow.setGravity(Gravity.CENTER);
		LinearLayout.LayoutParams btnRowLp = new LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
		btnRowLp.topMargin = dp(ctx, 14);

		TextView minusBtn = makeChipButton(ctx, ctx.getString(R.string.piano_latency_minus_25), colorOnSurface);
		TextView resetBtn = makeChipButton(ctx, ctx.getString(R.string.piano_latency_auto_reset), colorOnSurface);
		TextView plusBtn = makeChipButton(ctx, ctx.getString(R.string.piano_latency_plus_25), colorOnSurface);

		LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
		chipLp.setMarginEnd(dp(ctx, 8));
		btnRow.addView(minusBtn, chipLp);

		LinearLayout.LayoutParams midChipLp = new LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
		midChipLp.setMarginEnd(dp(ctx, 8));
		btnRow.addView(resetBtn, midChipLp);

		btnRow.addView(plusBtn, new LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
		root.addView(btnRow, btnRowLp);

		final boolean[] updatingSeek = { false };
		final Runnable refreshDialogLabels = () -> {
			int offset = curOffset[0];
			int total = AudioLatencyMonitor.calibratedLatency(openSnap, offset);
			String signedOffset = offset > 0 ? "+" + offset : String.format(Locale.US, "%d", offset);
			statsView.setText(ctx.getString(R.string.piano_latency_stats,
					AudioLatencyMonitor.calibratedLatency(openSnap, 0), signedOffset, total));
			updatingSeek[0] = true;
			seekBar.setProgress((offset - OFFSET_MIN_MS) / OFFSET_STEP_MS);
			updatingSeek[0] = false;
		};

		final Runnable persistAndNotify = () -> {
			prefs.edit()
					.putInt(editingBt ? AudioLatencyMonitor.PREF_OFFSET_BT_MS : AudioLatencyMonitor.PREF_OFFSET_LOCAL_MS, curOffset[0])
					.apply();
			refreshDialogLabels.run();
			if (onOffsetChanged != null) onOffsetChanged.run();
		};

		refreshDialogLabels.run();

		seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
			@Override
			public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
				if (!fromUser || updatingSeek[0]) return;
				curOffset[0] = clampOffset(OFFSET_MIN_MS + progress * OFFSET_STEP_MS);
				persistAndNotify.run();
			}

			@Override
			public void onStartTrackingTouch(SeekBar sb) {
			}

			@Override
			public void onStopTrackingTouch(SeekBar sb) {
			}
		});

		minusBtn.setOnClickListener(v -> {
			curOffset[0] = clampOffset(curOffset[0] - 25);
			persistAndNotify.run();
		});
		resetBtn.setOnClickListener(v -> {
			curOffset[0] = 0;
			persistAndNotify.run();
		});
		plusBtn.setOnClickListener(v -> {
			curOffset[0] = clampOffset(curOffset[0] + 25);
			persistAndNotify.run();
		});

		ScrollView scroll = new ScrollView(ctx);
		scroll.setFillViewport(true);
		scroll.addView(root);

		return new MaterialAlertDialogBuilder(ctx)
				.setTitle(R.string.piano_latency_dialog_title)
				.setView(scroll)
				.setPositiveButton(R.string.done, null)
				.show();
	}

	private static String formatRouteLabel(Context ctx, AudioLatencyMonitor.Snapshot snap) {
		int resId;
		switch (snap.routeKind) {
			case BLUETOOTH_A2DP:
				resId = R.string.piano_latency_route_bt_a2dp;
				break;
			case BLUETOOTH_LE:
				resId = R.string.piano_latency_route_bt_le;
				break;
			case BLUETOOTH_SCO:
				resId = R.string.piano_latency_route_bt_sco;
				break;
			case HEARING_AID:
				resId = R.string.piano_latency_route_hearing_aid;
				break;
			case STANDARD:
			default:
				resId = R.string.piano_latency_route_standard;
				break;
		}
		String routeName = ctx.getString(resId);
		if (snap.deviceName != null && !snap.deviceName.isEmpty()) {
			return ctx.getString(R.string.piano_latency_route_with_device, routeName, snap.deviceName);
		}
		return routeName;
	}

	private static TextView makeRangeLabel(Context ctx, String text, int gravity, int color) {
		TextView tv = new TextView(ctx);
		tv.setText(text);
		tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
		tv.setTextColor(color);
		tv.setGravity(gravity);
		tv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
		return tv;
	}

	private static TextView makeChipButton(Context ctx, String text, int textColor) {
		TextView tv = new TextView(ctx);
		tv.setText(text);
		tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
		tv.setTextColor(textColor);
		tv.setGravity(Gravity.CENTER);
		tv.setClickable(true);
		tv.setFocusable(true);
		tv.setBackgroundResource(R.drawable.bg_studio_chip);
		tv.setPadding(dp(ctx, 12), dp(ctx, 7), dp(ctx, 12), dp(ctx, 7));
		return tv;
	}

	private static int dp(Context ctx, int value) {
		return Math.round(value * ctx.getResources().getDisplayMetrics().density);
	}

	private static int resolveThemeColor(Context ctx, int attr, int fallback) {
		TypedValue tv = new TypedValue();
		return ctx.getTheme().resolveAttribute(attr, tv, true) ? tv.data : fallback;
	}
}
