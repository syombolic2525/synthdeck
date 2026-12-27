/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.dialogs;

import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.widget.SwitchCompat;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.synth.PlaybackEqualizer;

import java.util.Locale;

/**
 * Live 7-band playback equalizer dialog with curated presets and per-band sliders.
 * Updates {@link PlaybackEqualizer} lock-free while playing.
 */
public class EqualizerDialog extends DialogFragment {
	public interface OnDismissCallback {
		void onEqualizerClosed();
	}

	private static final int STEPS = (PlaybackEqualizer.MAX_GAIN_TENTHS - PlaybackEqualizer.MIN_GAIN_TENTHS)
			/ PlaybackEqualizer.STEP_TENTHS; // 48 steps (-12.0 .. +12.0 dB in 0.5 dB)

	private static final String[] PRESET_IDS = {
			PlaybackEqualizer.PRESET_FLAT,
			PlaybackEqualizer.PRESET_TIGHT_BASS,
			PlaybackEqualizer.PRESET_SC88_WARM,
			PlaybackEqualizer.PRESET_CLEAR,
			PlaybackEqualizer.PRESET_BASS_BOOST,
			PlaybackEqualizer.PRESET_ROCK,
			PlaybackEqualizer.PRESET_CLASSICAL,
			PlaybackEqualizer.PRESET_LATE_NIGHT,
			PlaybackEqualizer.PRESET_CUSTOM
	};

	private OnDismissCallback dismissCallback;
	private boolean syncingUi = false;

	public void setOnDismissCallback(OnDismissCallback callback) {
		this.dismissCallback = callback;
	}

	public static String presetTitle(Context ctx, String presetId) {
		if (ctx == null) return "";
		if (PlaybackEqualizer.PRESET_TIGHT_BASS.equals(presetId)) return ctx.getString(R.string.eq_preset_tight_bass);
		if (PlaybackEqualizer.PRESET_SC88_WARM.equals(presetId)) return ctx.getString(R.string.eq_preset_sc88_warm);
		if (PlaybackEqualizer.PRESET_CLEAR.equals(presetId)) return ctx.getString(R.string.eq_preset_clear);
		if (PlaybackEqualizer.PRESET_BASS_BOOST.equals(presetId)) return ctx.getString(R.string.eq_preset_bass_boost);
		if (PlaybackEqualizer.PRESET_ROCK.equals(presetId)) return ctx.getString(R.string.eq_preset_rock);
		if (PlaybackEqualizer.PRESET_CLASSICAL.equals(presetId)) return ctx.getString(R.string.eq_preset_classical);
		if (PlaybackEqualizer.PRESET_LATE_NIGHT.equals(presetId)) return ctx.getString(R.string.eq_preset_late_night);
		if (PlaybackEqualizer.PRESET_CUSTOM.equals(presetId)) return ctx.getString(R.string.eq_preset_custom);
		return ctx.getString(R.string.eq_preset_flat);
	}

	public static String summary(Context ctx) {
		if (ctx == null) return "";
		PlaybackEqualizer.restore(ctx);
		if (!PlaybackEqualizer.isEnabled()) {
			return ctx.getString(R.string.eq_summary_off);
		}
		return ctx.getString(R.string.eq_summary_on, presetTitle(ctx, PlaybackEqualizer.getPresetId()));
	}

	@NonNull
	@Override
	public Dialog onCreateDialog(Bundle savedInstanceState) {
		Context ctx = requireContext();
		PlaybackEqualizer.restore(ctx);

		View content = getLayoutInflater().inflate(R.layout.equalizer_dialog, null);
		SwitchCompat enableSwitch = content.findViewById(R.id.eqEnableSwitch);
		Spinner presetSpinner = content.findViewById(R.id.eqPresetSpinner);
		LinearLayout bandsContainer = content.findViewById(R.id.eqBandsContainer);
		View resetBtn = content.findViewById(R.id.eqResetButton);

		int[] gains = PlaybackEqualizer.getGainsTenths();
		boolean[] enabled = {PlaybackEqualizer.isEnabled()};
		String[] presetId = {PlaybackEqualizer.getPresetId()};

		String[] presetNames = new String[PRESET_IDS.length];
		for (int i = 0; i < PRESET_IDS.length; i++) {
			presetNames[i] = presetTitle(ctx, PRESET_IDS[i]);
		}
		ArrayAdapter<String> adapter = new ArrayAdapter<>(ctx,
				android.R.layout.simple_spinner_item, presetNames);
		adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
		presetSpinner.setAdapter(adapter);

		SeekBar[] sliders = new SeekBar[PlaybackEqualizer.BAND_COUNT];
		TextView[] valueViews = new TextView[PlaybackEqualizer.BAND_COUNT];
		float density = ctx.getResources().getDisplayMetrics().density;
		int labelW = Math.round(52f * density);
		int valueW = Math.round(58f * density);
		int rowPadV = Math.round(3f * density);

		Runnable syncEnabledAlpha = () -> {
			float alpha = enabled[0] ? 1.0f : 0.45f;
			bandsContainer.setAlpha(alpha);
		};

		final int[] lastSpinnerPos = { presetIndex(presetId[0]) };

		Runnable syncSlidersFromState = () -> {
			syncingUi = true;
			try {
				enableSwitch.setChecked(enabled[0]);
				int idx = presetIndex(presetId[0]);
				lastSpinnerPos[0] = idx;
				if (presetSpinner.getSelectedItemPosition() != idx) {
					presetSpinner.setSelection(idx, false);
				}
				for (int i = 0; i < PlaybackEqualizer.BAND_COUNT; i++) {
					sliders[i].setProgress(tenthsToProgress(gains[i]));
					valueViews[i].setText(formatGain(gains[i]));
				}
				syncEnabledAlpha.run();
			} finally {
				syncingUi = false;
			}
		};

		for (int i = 0; i < PlaybackEqualizer.BAND_COUNT; i++) {
			final int bandIndex = i;
			LinearLayout row = new LinearLayout(ctx);
			row.setOrientation(LinearLayout.HORIZONTAL);
			row.setGravity(Gravity.CENTER_VERTICAL);
			row.setPadding(0, rowPadV, 0, rowPadV);

			TextView freq = new TextView(ctx);
			freq.setLayoutParams(new LinearLayout.LayoutParams(labelW, LinearLayout.LayoutParams.WRAP_CONTENT));
			freq.setText(PlaybackEqualizer.BAND_LABELS[i]);
			freq.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
			freq.setFontFeatureSettings("tnum");

			SeekBar bar = new SeekBar(ctx);
			LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
			bar.setLayoutParams(barLp);
			bar.setMax(STEPS);
			bar.setContentDescription(PlaybackEqualizer.BAND_LABELS[i]);

			TextView val = new TextView(ctx);
			val.setLayoutParams(new LinearLayout.LayoutParams(valueW, LinearLayout.LayoutParams.WRAP_CONTENT));
			val.setGravity(Gravity.END);
			val.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
			val.setFontFeatureSettings("tnum");

			sliders[i] = bar;
			valueViews[i] = val;

			bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
				@Override
				public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
					int tenths = progressToTenths(progress);
					val.setText(formatGain(tenths));
					if (!fromUser || syncingUi) return;
					gains[bandIndex] = tenths;
					if (!enabled[0]) {
						enabled[0] = true;
						syncingUi = true;
						enableSwitch.setChecked(true);
						syncEnabledAlpha.run();
						syncingUi = false;
					}
					presetId[0] = PlaybackEqualizer.matchPresetId(gains);
					int idx = presetIndex(presetId[0]);
					lastSpinnerPos[0] = idx;
					if (presetSpinner.getSelectedItemPosition() != idx) {
						syncingUi = true;
						presetSpinner.setSelection(idx, false);
						syncingUi = false;
					}
					PlaybackEqualizer.applyAndSave(ctx, enabled[0], presetId[0], gains);
				}

				@Override public void onStartTrackingTouch(SeekBar seekBar) {}
				@Override public void onStopTrackingTouch(SeekBar seekBar) {
					seekBar.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				}
			});

			row.addView(freq);
			row.addView(bar);
			row.addView(val);
			bandsContainer.addView(row);
		}

		syncSlidersFromState.run();

		enableSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
			if (syncingUi) return;
			enabled[0] = isChecked;
			syncEnabledAlpha.run();
			PlaybackEqualizer.applyAndSave(ctx, enabled[0], presetId[0], gains);
		});

		presetSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
			@Override
			public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
				if (syncingUi || position < 0 || position >= PRESET_IDS.length) return;
				if (position == lastSpinnerPos[0]) return;
				lastSpinnerPos[0] = position;
				String chosen = PRESET_IDS[position];
				if (PlaybackEqualizer.PRESET_CUSTOM.equals(chosen)) return;
				PlaybackEqualizer.Preset preset = PlaybackEqualizer.presetById(chosen);
				if (preset == null) return;
				System.arraycopy(preset.gainsTenths, 0, gains, 0, PlaybackEqualizer.BAND_COUNT);
				presetId[0] = preset.id;
				if (!PlaybackEqualizer.PRESET_FLAT.equals(preset.id) && !enabled[0]) {
					enabled[0] = true;
				}
				syncSlidersFromState.run();
				PlaybackEqualizer.applyAndSave(ctx, enabled[0], presetId[0], gains);
			}

			@Override public void onNothingSelected(AdapterView<?> parent) {}
		});

		resetBtn.setOnClickListener(v -> {
			v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
			for (int i = 0; i < PlaybackEqualizer.BAND_COUNT; i++) gains[i] = 0;
			presetId[0] = PlaybackEqualizer.PRESET_FLAT;
			syncSlidersFromState.run();
			PlaybackEqualizer.applyAndSave(ctx, enabled[0], presetId[0], gains);
		});

		return new MaterialAlertDialogBuilder(ctx)
				.setTitle(R.string.eq_title)
				.setView(content)
				.setPositiveButton(android.R.string.ok, null)
				.create();
	}

	@Override
	public void onDismiss(@NonNull DialogInterface dialog) {
		super.onDismiss(dialog);
		if (isAdded()) {
			try {
				getParentFragmentManager().setFragmentResult("equalizer_closed", Bundle.EMPTY);
			} catch (IllegalStateException ignored) {}
		}
		if (dismissCallback != null) {
			dismissCallback.onEqualizerClosed();
		}
	}

	private static int presetIndex(String id) {
		for (int i = 0; i < PRESET_IDS.length; i++) {
			if (PRESET_IDS[i].equals(id)) return i;
		}
		return PRESET_IDS.length - 1;
	}

	private static int tenthsToProgress(int tenths) {
		int clamped = PlaybackEqualizer.clampGainTenths(tenths);
		int p = Math.round((clamped - PlaybackEqualizer.MIN_GAIN_TENTHS)
				/ (float) PlaybackEqualizer.STEP_TENTHS);
		return Math.max(0, Math.min(STEPS, p));
	}

	private static int progressToTenths(int progress) {
		int p = Math.max(0, Math.min(STEPS, progress));
		return PlaybackEqualizer.clampGainTenths(
				PlaybackEqualizer.MIN_GAIN_TENTHS + p * PlaybackEqualizer.STEP_TENTHS);
	}

	private static String formatGain(int tenths) {
		if (tenths == 0) return "0.0 dB";
		return String.format(Locale.US, "%+.1f dB", tenths / 10.0);
	}
}
