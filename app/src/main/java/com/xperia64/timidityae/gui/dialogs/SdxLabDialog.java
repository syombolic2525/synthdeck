/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.dialogs;

import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.widget.SwitchCompat;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.synth.EngineManager;
import com.xperia64.timidityae.synth.SdxLabState;

/**
 * Compact 2-slider dialog for Natural Polish (subtle TiMidity++ articulation
 * and stereo stage refinement). Applies live changes lock-free mid-song.
 */
public class SdxLabDialog extends DialogFragment {
	public interface OnDismissCallback {
		void onNaturalPolishClosed();
	}

	private OnDismissCallback dismissCallback;
	private boolean syncingUi = false;
	private Runnable syncUiAction;
	private SdxLabState.Config currentCfg;

	public void setOnDismissCallback(OnDismissCallback callback) {
		this.dismissCallback = callback;
	}

	public static String summary(Context ctx) {
		if (ctx == null) return "";
		SdxLabState.restore(ctx);
		SdxLabState.Config c = SdxLabState.get();
		if (!SdxLabState.isActive(c)) {
			return ctx.getString(R.string.natural_polish_summary_off);
		}
		return ctx.getString(R.string.natural_polish_summary_on, c.nuancePct, c.stagePct);
	}

	@NonNull
	@Override
	public Dialog onCreateDialog(Bundle savedInstanceState) {
		Context ctx = requireContext();
		SdxLabState.restore(ctx);

		View root = getLayoutInflater().inflate(R.layout.sdx_lab_dialog, null);
		TextView engineNotice = root.findViewById(R.id.sdxEngineNotice);
		SwitchCompat enableSwitch = root.findViewById(R.id.sdxEnableSwitch);
		View controlsGroup = root.findViewById(R.id.sdxControlsGroup);
		SeekBar nuanceSeek = root.findViewById(R.id.sdxNuanceSeek);
		TextView nuanceValue = root.findViewById(R.id.sdxNuanceValue);
		SeekBar stageSeek = root.findViewById(R.id.sdxStageSeek);
		TextView stageValue = root.findViewById(R.id.sdxStageValue);
		View resetBtn = root.findViewById(R.id.sdxResetButton);

		boolean isTimidity = EngineManager.ID_TIMIDITY.equals(EngineManager.active(ctx).id());
		engineNotice.setVisibility(isTimidity ? View.GONE : View.VISIBLE);

		currentCfg = SdxLabState.get();

		Runnable syncUi = () -> {
			syncingUi = true;
			try {
				SdxLabState.Config c = currentCfg;
				enableSwitch.setChecked(c.enabled);
				controlsGroup.setAlpha(c.enabled ? 1.0f : 0.45f);
				nuanceSeek.setProgress(c.nuancePct);
				nuanceValue.setText(c.nuancePct + "%");
				stageSeek.setProgress(c.stagePct);
				stageValue.setText(c.stagePct + "%");
			} finally {
				syncingUi = false;
			}
		};
		syncUiAction = syncUi;
		syncUi.run();

		enableSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
			if (syncingUi) return;
			buttonView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
			int nuance = currentCfg.nuancePct;
			int stage = currentCfg.stagePct;
			if (isChecked && nuance == 0 && stage == 0) {
				nuance = SdxLabState.DEFAULT_NUANCE_PCT;
				stage = SdxLabState.DEFAULT_STAGE_PCT;
			}
			currentCfg = SdxLabState.fromNaturalPolish(isChecked, nuance, stage);
			SdxLabState.apply(ctx, currentCfg);
			syncUi.run();
		});

		SeekBar.OnSeekBarChangeListener seekListener = new SeekBar.OnSeekBarChangeListener() {
			@Override
			public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
				if (syncingUi || !fromUser) return;
				if (seekBar == nuanceSeek) {
					nuanceValue.setText(progress + "%");
				} else if (seekBar == stageSeek) {
					stageValue.setText(progress + "%");
				}
				currentCfg = SdxLabState.fromNaturalPolish(true, nuanceSeek.getProgress(), stageSeek.getProgress());
				SdxLabState.apply(ctx, currentCfg);
				if (!enableSwitch.isChecked()) {
					syncUi.run();
				}
			}

			@Override public void onStartTrackingTouch(SeekBar seekBar) {}

			@Override
			public void onStopTrackingTouch(SeekBar seekBar) {
				seekBar.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
			}
		};
		nuanceSeek.setOnSeekBarChangeListener(seekListener);
		stageSeek.setOnSeekBarChangeListener(seekListener);

		resetBtn.setOnClickListener(v -> {
			v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
			currentCfg = SdxLabState.defaultConfig(currentCfg.enabled);
			SdxLabState.apply(ctx, currentCfg);
			syncUi.run();
		});

		return new MaterialAlertDialogBuilder(ctx)
				.setTitle(R.string.natural_polish_title)
				.setView(root)
				.setPositiveButton(android.R.string.ok, null)
				.create();
	}

	@Override
	public void onResume() {
		super.onResume();
		Context ctx = getContext();
		if (ctx != null) {
			SdxLabState.restore(ctx);
		}
		currentCfg = SdxLabState.get();
		if (syncUiAction != null) {
			syncUiAction.run();
		}
	}

	@Override
	public void onDismiss(@NonNull DialogInterface dialog) {
		super.onDismiss(dialog);
		if (isAdded()) {
			getParentFragmentManager().setFragmentResult("natural_polish_closed", Bundle.EMPTY);
		}
		if (dismissCallback != null) {
			dismissCallback.onNaturalPolishClosed();
		}
	}

	@Override
	public void onDestroyView() {
		syncUiAction = null;
		super.onDestroyView();
	}
}
