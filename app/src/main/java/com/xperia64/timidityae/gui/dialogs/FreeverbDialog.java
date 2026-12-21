package com.xperia64.timidityae.gui.dialogs;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.slider.Slider;
import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.SettingsActivity;
import com.xperia64.timidityae.synth.EngineManager;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.SettingsStorage;

public class FreeverbDialog extends DialogFragment {
	@NonNull
	@Override
	public Dialog onCreateDialog(Bundle state) {
		Context ctx = requireContext();
		View content = getLayoutInflater().inflate(R.layout.freeverb_dialog, null);
		TextView status = content.findViewById(R.id.freeverbStatus);
		Slider slider = content.findViewById(R.id.freeverbSlider);
		TextView value = content.findViewById(R.id.freeverbValue);
		View resetBtn = content.findViewById(R.id.freeverbReset);
		if (slider == null || value == null || resetBtn == null) {
			return new MaterialAlertDialogBuilder(ctx).setTitle(R.string.freeverb_dialog_title)
					.setPositiveButton(android.R.string.ok, null).create();
		}
		int rawInitial = JNIHandler.freeverbReturn(ctx);
		int initial = Math.max(0, Math.min(100, Math.round(rawInitial / 5f) * 5));
		slider.setValue(initial);
		value.setText(getString(R.string.freeverb_percent, initial));
		slider.setLabelFormatter(level -> getString(R.string.freeverb_percent, Math.round(level)));
		slider.addOnChangeListener((control, level, fromUser) -> {
			int percent = Math.round(level);
			value.setText(getString(R.string.freeverb_percent, percent));
			if (fromUser) {
				control.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				JNIHandler.setFreeverbReturn(ctx, percent);
			}
		});
		resetBtn.setOnClickListener(button -> {
			button.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
			JNIHandler.setFreeverbReturn(ctx, 100);
			slider.setValue(100);
		});

		SharedPreferences prefs = SettingsStorage.prefs(ctx);
		String engineId = EngineManager.active(ctx).id();
		boolean isTimidity = EngineManager.ID_TIMIDITY.equals(engineId);
		boolean manualCfg = prefs.getBoolean(Constants.sett_man_config, SettingsStorage.manualConfig);
		int reverbMode = readIntPref(prefs, Constants.sett_dsp_reverb, SettingsStorage.reverb);
		int reverbLevel = readIntPref(prefs, Constants.sett_dsp_reverb_level, SettingsStorage.reverbLevel);
		boolean freeverbActive = isTimidity
				? (manualCfg || reverbMode == 3 || reverbMode == 4)
				: (reverbMode != 0);
		if (status != null) {
			if (!freeverbActive) {
				String modeLabel = reverbModeLabel(ctx, reverbMode);
				status.setText(getString(R.string.freeverb_inactive_warning, modeLabel));
				int errColor = MaterialColors.getColor(status, androidx.appcompat.R.attr.colorError, 0xFFE57373);
				status.setTextColor(errColor);
				status.setVisibility(View.VISIBLE);
				slider.setEnabled(false);
				resetBtn.setEnabled(false);
				value.setAlpha(0.45f);
			} else if (isTimidity && manualCfg) {
				status.setText(R.string.freeverb_manual_cfg_note);
				status.setVisibility(View.VISIBLE);
			} else if (reverbLevel > 0) {
				status.setText(getString(R.string.freeverb_dsp_override_note, reverbModeLabel(ctx, reverbMode), reverbLevel));
				status.setVisibility(View.VISIBLE);
			} else {
				status.setVisibility(View.GONE);
			}
		}
		MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(ctx)
				.setTitle(R.string.freeverb_dialog_title)
				.setView(content)
				.setPositiveButton(android.R.string.ok, null);
		if (!freeverbActive) {
			builder.setNeutralButton(R.string.freeverb_open_settings, (d, w) -> {
				Intent intent = new Intent(ctx, SettingsActivity.class);
				intent.putExtra("open_effects_prefs", true);
				startActivity(intent);
			});
		}
		return builder.create();
	}

	private static int readIntPref(SharedPreferences prefs, String key, int fallback) {
		Object raw = prefs.getAll().get(key);
		if (raw instanceof Double || raw instanceof Float) {
			double d = ((Number) raw).doubleValue();
			return (Double.isFinite(d) && d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE) ? (int) d : fallback;
		}
		if (raw instanceof Long) {
			long l = (Long) raw;
			return (l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) ? (int) l : fallback;
		}
		if (raw instanceof Number) return ((Number) raw).intValue();
		if (raw instanceof String) {
			try { return Integer.parseInt(((String) raw).trim()); } catch (NumberFormatException ignored) {}
		}
		return fallback;
	}

	private static String reverbModeLabel(Context ctx, int mode) {
		String[] items = ctx.getResources().getStringArray(R.array.dsp_reverb_items);
		String[] vals = ctx.getResources().getStringArray(R.array.dsp_reverb_values);
		String target = Integer.toString(mode);
		for (int i = 0; i < Math.min(items.length, vals.length); i++) {
			if (target.equals(vals[i])) return items[i];
		}
		return target;
	}
}
