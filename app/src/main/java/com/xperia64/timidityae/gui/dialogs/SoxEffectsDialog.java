/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.dialogs;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.PreferenceManager;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import com.xperia64.timidityae.R;
import com.xperia64.timidityae.SettingsActivity;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.SettingsStorage;

import java.util.Locale;
import java.util.Set;

public class SoxEffectsDialog {

	private Activity context;

	private CheckBox speedChk;
	private final double[] speedVals = {0.05,0.1,0.2,0.3,0.4,0.5,0.6,0.7,0.8,0.9,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20};
	private boolean speedFromSetter = false;
	private SeekBar speedSeek;
	private EditText speedVal;

	private CheckBox tempoChk;
	private final double[] tempoVals = {0.1,0.2,0.3,0.4,0.5,0.6,0.7,0.8,0.9,1,2,3,4,5,6,7,8,9,10};
	private boolean tempoFromSetter = false;
	private SeekBar tempoSeek;
	private EditText tempoVal;

	private CheckBox pitchChk;
	private final int[] pitchVals = {-500,-400,-300,-200,-100,0,100,200,300,400,500};
	private boolean pitchFromSetter = false;
	private SeekBar pitchSeek;
	private EditText pitchVal;

	private CheckBox delayChk;
	private EditText delayValL;
	private EditText delayValR;

	private TextView equivCmd;

	private EditText manCmd;

	/**
	 * Index of the step in {@code vals} closest to {@code value}. The old
	 * hand written index arithmetic drifted (audit G7): picking a 1.0x tempo
	 * moved the slider two steps and 10x landed past the last step.
	 */
	private static int nearestIndex(double[] vals, double value) {
		int best = 0;
		double bestDelta = Math.abs(vals[0] - value);
		for (int k = 1; k < vals.length; k++) {
			double delta = Math.abs(vals[k] - value);
			if (delta < bestDelta) {
				bestDelta = delta;
				best = k;
			}
		}
		return best;
	}

	private static int nearestIndex(int[] vals, int value) {
		int best = 0;
		long bestDelta = Math.abs((long) vals[0] - value);
		for (int k = 1; k < vals.length; k++) {
			long delta = Math.abs((long) vals[k] - value);
			if (delta < bestDelta) {
				bestDelta = delta;
				best = k;
			}
		}
		return best;
	}

	public AlertDialog create(final Activity c, final LayoutInflater f) {
		return create(c, f, null);
	}

	public AlertDialog create(final Activity c, final LayoutInflater f, final Runnable onDismissed) {

		if (c == null || f == null || c.isFinishing() || c.isDestroyed()) return null;
		context = c;
		MaterialAlertDialogBuilder b = new MaterialAlertDialogBuilder(context);
		final ScrollView mLayout = (ScrollView) f.inflate(R.layout.sox_options, null);

		// Snapshot so Cancel can undo the live edits the watchers apply (audit G7).
		final boolean snapSpeedEn = SettingsStorage.soxEnableSpeed;
		final double snapSpeedVal = SettingsStorage.soxSpeedVal;
		final boolean snapTempoEn = SettingsStorage.soxEnableTempo;
		final double snapTempoVal = SettingsStorage.soxTempoVal;
		final boolean snapPitchEn = SettingsStorage.soxEnablePitch;
		final int snapPitchVal = SettingsStorage.soxPitchVal;
		final boolean snapDelayEn = SettingsStorage.soxEnableDelay;
		final double snapDelayL = SettingsStorage.soxDelayL;
		final double snapDelayR = SettingsStorage.soxDelayR;
		final String snapManCmd = SettingsStorage.soxManCmd;
		final String snapEffStr = SettingsStorage.soxEffStr;

		double d;
		int i, offset;

		speedChk = (CheckBox) mLayout.findViewById(R.id.soxSpeedChk);
		speedSeek = (SeekBar) mLayout.findViewById(R.id.speedSeek);
		speedVal = (EditText) mLayout.findViewById(R.id.speedValue);

		tempoChk = (CheckBox) mLayout.findViewById(R.id.soxTempoChk);
		tempoSeek = (SeekBar) mLayout.findViewById(R.id.tempoSeek);
		tempoVal = (EditText) mLayout.findViewById(R.id.tempoValue);

		pitchChk = (CheckBox) mLayout.findViewById(R.id.soxPitchChk);
		pitchSeek = (SeekBar) mLayout.findViewById(R.id.pitchSeek);
		pitchVal = (EditText) mLayout.findViewById(R.id.pitchValue);

		delayChk = (CheckBox) mLayout.findViewById(R.id.soxDelayChk);
		delayValL = (EditText) mLayout.findViewById(R.id.delayValueL);
		delayValR = (EditText) mLayout.findViewById(R.id.delayValueR);

		equivCmd = (TextView) mLayout.findViewById(R.id.equivSoxCmd);
		manCmd = (EditText) mLayout.findViewById(R.id.custSoxCmd);

		TextView.OnEditorActionListener focusClearer = new TextView.OnEditorActionListener() {
			@Override
			public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
				if (actionId == EditorInfo.IME_ACTION_DONE) {
					mLayout.requestFocus();
					InputMethodManager imm = (InputMethodManager)context.getSystemService(Context.INPUT_METHOD_SERVICE);
					if (imm != null) imm.hideSoftInputFromWindow(mLayout.getWindowToken(), 0);
				}
				return false;
			}
		};

		speedChk.setChecked(SettingsStorage.soxEnableSpeed);

		speedChk.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
			@Override
			public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
				SettingsStorage.soxEnableSpeed = isChecked;
				speedSeek.setEnabled(isChecked);
				speedVal.setEnabled(isChecked);
				refreshCommandTxt();
			}
		});

		speedSeek.setEnabled(SettingsStorage.soxEnableSpeed);

		d = SettingsStorage.soxSpeedVal;
		if (!Double.isFinite(d) || d <= 0)
			d = 1; // Unset: show unity instead of the slowest step
		speedSeek.setProgress(nearestIndex(speedVals, d));
		speedVal.setText(String.format(Locale.US, "%.4f", d));

		speedSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
			@Override
			public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
				if(fromUser && !speedFromSetter)
				{
					try {
						speedFromSetter = true;
						speedVal.setText(String.format(Locale.US, "%.4f", speedVals[Math.max(0, Math.min(speedVals.length - 1, progress))]));
						refreshCommandTxt();
					} finally {
						speedFromSetter = false;
					}
				}else{
					speedFromSetter = false;
				}
			}

			@Override
			public void onStartTrackingTouch(SeekBar seekBar) {}

			@Override
			public void onStopTrackingTouch(SeekBar seekBar) {}
		});

		speedVal.setEnabled(SettingsStorage.soxEnableSpeed);

		speedVal.setOnEditorActionListener(focusClearer);

		speedVal.addTextChangedListener(new TextWatcher() {
			@Override
			public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

			@Override
			public void onTextChanged(CharSequence s, int start, int before, int count) {}

			@Override
			public void afterTextChanged(Editable s) {
				if (!speedFromSetter) {
					if (s.length() > 0) {
						double d;
						try {
							d = Double.parseDouble(s.toString());
						} catch (NumberFormatException ignored) {
							return;
						}
						if (!Double.isFinite(d) || !Float.isFinite((float) d) || d <= 0) return;
						speedFromSetter = true;
						speedSeek.setProgress(nearestIndex(speedVals, d));
						speedFromSetter = false;
					}
					refreshCommandTxt();
				} else {
					speedFromSetter= false;
				}
			}
		});

		tempoChk.setChecked(SettingsStorage.soxEnableTempo);

		tempoChk.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
			@Override
			public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
				SettingsStorage.soxEnableTempo = isChecked;
				tempoSeek.setEnabled(isChecked);
				tempoVal.setEnabled(isChecked);
				refreshCommandTxt();
			}
		});

		tempoSeek.setEnabled(SettingsStorage.soxEnableTempo);

		d = SettingsStorage.soxTempoVal;
		if (!Double.isFinite(d) || d <= 0)
			d = 1; // Unset: show unity instead of the slowest step
		tempoSeek.setProgress(nearestIndex(tempoVals, d));
		tempoVal.setText(String.format(Locale.US, "%.4f", d));

		tempoSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
			@Override
			public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
				if(fromUser && !tempoFromSetter)
				{
					try {
						tempoFromSetter = true;
						tempoVal.setText(String.format(Locale.US, "%.4f", tempoVals[Math.max(0, Math.min(tempoVals.length - 1, progress))]));
						refreshCommandTxt();
					} finally {
						tempoFromSetter = false;
					}
				}else{
					tempoFromSetter = false;
				}
			}

			@Override
			public void onStartTrackingTouch(SeekBar seekBar) {}

			@Override
			public void onStopTrackingTouch(SeekBar seekBar) {}
		});

		tempoVal.setEnabled(SettingsStorage.soxEnableTempo);

		tempoVal.setOnEditorActionListener(focusClearer);

		tempoVal.addTextChangedListener(new TextWatcher() {
			@Override
			public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

			@Override
			public void onTextChanged(CharSequence s, int start, int before, int count) {}

			@Override
			public void afterTextChanged(Editable s) {
				if (!tempoFromSetter) {
					if (s.length() > 0) {
						double d;
						try{
							d = Double.parseDouble(s.toString());
						}catch(NumberFormatException ignored)
						{
							return;
						}
						if (!Double.isFinite(d) || !Float.isFinite((float) d) || d <= 0) return;
						tempoFromSetter = true;
						tempoSeek.setProgress(nearestIndex(tempoVals, d));
						tempoFromSetter = false;
					}
					refreshCommandTxt();
				} else {
					tempoFromSetter= false;
				}
			}
		});

		pitchChk.setChecked(SettingsStorage.soxEnablePitch);

		pitchChk.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
			@Override
			public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
				SettingsStorage.soxEnablePitch = isChecked;
				pitchSeek.setEnabled(isChecked);
				pitchVal.setEnabled(isChecked);
				refreshCommandTxt();
			}
		});

		pitchSeek.setEnabled(SettingsStorage.soxEnablePitch);

		i = SettingsStorage.soxPitchVal;
		pitchSeek.setProgress(nearestIndex(pitchVals, i));

		pitchSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
			@Override
			public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
				if(fromUser && !pitchFromSetter)
				{
					pitchFromSetter = true;
					try {
						pitchVal.setText(String.format(Locale.US, "%d", pitchVals[Math.max(0, Math.min(pitchVals.length - 1, progress))]));
						refreshCommandTxt();
					} finally {
						pitchFromSetter = false;
					}
				}else{
					pitchFromSetter = false;
				}
			}

			@Override
			public void onStartTrackingTouch(SeekBar seekBar) {}

			@Override
			public void onStopTrackingTouch(SeekBar seekBar) {}
		});

		pitchVal.setEnabled(SettingsStorage.soxEnablePitch);

		pitchVal.setOnEditorActionListener(focusClearer);

		pitchVal.setText(String.format(Locale.US, "%d", SettingsStorage.soxPitchVal));

		pitchVal.addTextChangedListener(new TextWatcher() {
			@Override
			public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

			@Override
			public void onTextChanged(CharSequence s, int start, int before, int count) {}

			@Override
			public void afterTextChanged(Editable s) {
				if (!pitchFromSetter) {
					if (s.length() > 0) {
						int i;
						try{
							i = Integer.parseInt(s.toString());
						}catch(NumberFormatException ignored)
						{
							return;
						}
						pitchFromSetter = true;
						pitchSeek.setProgress(nearestIndex(pitchVals, i));
						pitchFromSetter = false;
					}
					refreshCommandTxt();
				} else {
					pitchFromSetter= false;
				}
			}
		});

		delayChk.setChecked(SettingsStorage.soxEnableDelay);

		delayChk.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
			@Override
			public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
				SettingsStorage.soxEnableDelay = isChecked;
				delayValL.setEnabled(isChecked);
				delayValR.setEnabled(isChecked);
				refreshCommandTxt();
			}
		});

		TextWatcher delayWatcher = new TextWatcher() {
			@Override
			public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

			@Override
			public void onTextChanged(CharSequence s, int start, int before, int count) {}

			@Override
			public void afterTextChanged(Editable s) {
				refreshCommandTxt();
			}
		};

		delayValL.setEnabled(SettingsStorage.soxEnableDelay);

		delayValL.setOnEditorActionListener(focusClearer);

		delayValL.setText(String.format(Locale.US, "%.4f",SettingsStorage.soxDelayL));

		delayValL.addTextChangedListener(delayWatcher);

		delayValR.setEnabled(SettingsStorage.soxEnableDelay);

		delayValR.setOnEditorActionListener(focusClearer);

		delayValR.setText(String.format(Locale.US, "%.4f",SettingsStorage.soxDelayR));

		delayValR.addTextChangedListener(delayWatcher);

		manCmd.setOnEditorActionListener(focusClearer);

		if(SettingsStorage.soxManCmd!=null)
		{
			manCmd.setText(SettingsStorage.soxManCmd);
		}

		manCmd.addTextChangedListener(delayWatcher);

		final Runnable restoreSnapshot = new Runnable() {
			@Override
			public void run() {
				SettingsStorage.soxEnableSpeed = snapSpeedEn;
				SettingsStorage.soxSpeedVal = snapSpeedVal;
				SettingsStorage.soxEnableTempo = snapTempoEn;
				SettingsStorage.soxTempoVal = snapTempoVal;
				SettingsStorage.soxEnablePitch = snapPitchEn;
				SettingsStorage.soxPitchVal = snapPitchVal;
				SettingsStorage.soxEnableDelay = snapDelayEn;
				SettingsStorage.soxDelayL = snapDelayL;
				SettingsStorage.soxDelayR = snapDelayR;
				SettingsStorage.soxManCmd = snapManCmd;
				SettingsStorage.soxEffStr = snapEffStr;
			}
		};

		final boolean[] committed = {false};

		b.setPositiveButton(c.getResources().getString(R.string.done), new DialogInterface.OnClickListener() {
			@Override
			public void onClick(DialogInterface dialog, int which) {
				committed[0] = true;
				persist(context);
				if (onDismissed != null) onDismissed.run();
			}
		});

		b.setNegativeButton(android.R.string.cancel, new DialogInterface.OnClickListener() {
			@Override
			public void onClick(DialogInterface dialog, int which) {
				restoreSnapshot.run();
				if (onDismissed != null) onDismissed.run();
			}
		});

		b.setNeutralButton(c.getResources().getString(R.string.sox_reset_all), new DialogInterface.OnClickListener() {
			@Override
			public void onClick(DialogInterface dialog, int which) {
				committed[0] = true;
				SettingsStorage.soxEnableSpeed = false;
				SettingsStorage.soxSpeedVal = 1.0;
				SettingsStorage.soxEnableTempo = false;
				SettingsStorage.soxTempoVal = 1.0;
				SettingsStorage.soxEnablePitch = false;
				SettingsStorage.soxPitchVal = 0;
				SettingsStorage.soxEnableDelay = false;
				SettingsStorage.soxDelayL = 0.0;
				SettingsStorage.soxDelayR = 0.0;
				SettingsStorage.soxManCmd = "";
				SettingsStorage.soxEffStr = "";
				persist(context);
				Toast.makeText(context, R.string.sox_saved, Toast.LENGTH_SHORT).show();
				if (onDismissed != null) onDismissed.run();
			}
		});

		b.setOnCancelListener(new DialogInterface.OnCancelListener() {
			@Override
			public void onCancel(DialogInterface dialog) {
				restoreSnapshot.run();
				if (onDismissed != null) onDismissed.run();
			}
		});

		refreshCommandTxt();
		b.setTitle(c.getResources().getString(R.string.sett_sox));
		b.setView(mLayout);
		AlertDialog ddd = b.create();
		ddd.setOnDismissListener(dialogInterface -> {
			if (!committed[0]) restoreSnapshot.run();
		});
		ddd.show(); return ddd;
	}

	private void refreshCommandTxt() {
		StringBuilder cmd = new StringBuilder();
		if(speedChk.isChecked())
		{
			try{
				String speedText = speedVal.getText().toString().trim(); double d = Double.parseDouble(speedText);
				if (!Double.isFinite(d) || !Float.isFinite((float) d) || d <= 0) throw new NumberFormatException();
				SettingsStorage.soxSpeedVal = d;
				if(d > 0 && (d < 0.9999 || d > 1.0001)) // Floats are cool
				{
					cmd.append("speed ");
					cmd.append(speedText);
					cmd.append(';');
				}
			}catch(NumberFormatException ignored){}
		}
		if(tempoChk.isChecked())
		{
			try{
				String tempoText = tempoVal.getText().toString().trim(); double d = Double.parseDouble(tempoText);
				if (!Double.isFinite(d) || !Float.isFinite((float) d) || d <= 0) throw new NumberFormatException();
				d = Math.max(0.1, Math.min(10.0, d));
				SettingsStorage.soxTempoVal = d;
				if(d < 0.9999 || d > 1.0001)
				{
					cmd.append("tempo ");
					cmd.append(String.format(Locale.US, "%.4f", d));
					cmd.append(';');
				}
			}catch(NumberFormatException ignored){}
		}
		if(pitchChk.isChecked())
		{
			try{
				int i = Math.max(-500, Math.min(500, Integer.parseInt(pitchVal.getText().toString().trim())));
				SettingsStorage.soxPitchVal = i;
				if(i != 0)
				{
					cmd.append("pitch ");
					cmd.append(i);
					cmd.append(';');
				}
			}catch(NumberFormatException ignored){}
		}
		if(delayChk.isChecked())
		{
			double delayL = 0;
			try{
				delayL = Double.parseDouble(delayValL.getText().toString().trim());
				if (!Double.isFinite(delayL) || !Float.isFinite((float) delayL) || delayL < 0) delayL = 0;
			}catch(NumberFormatException ignored){}
			double delayR = 0;
			try{
				delayR = Double.parseDouble(delayValR.getText().toString().trim());
				if (!Double.isFinite(delayR) || !Float.isFinite((float) delayR) || delayR < 0) delayR = 0;
			}catch(NumberFormatException ignored){}

			SettingsStorage.soxDelayL  = delayL;
			SettingsStorage.soxDelayR = delayR;

			if(delayL>0.0001)
			{
				cmd.append("delay ");
				cmd.append(String.format(Locale.US, "%.5f", delayL));
				if(delayR>0.0001)
				{
					cmd.append(' ');
					cmd.append(String.format(Locale.US, "%.5f", delayR));
				}
				cmd.append(';');
			}else{
				if(delayR>0.0001)
				{
					cmd.append("delay 0 ");
					cmd.append(String.format(Locale.US, "%.5f", delayR));
					cmd.append(';');
				}
			}
		}
		boolean empty = cmd.length() == 0;
		equivCmd.setText(empty ? context.getString(R.string.sox_empty) : cmd.toString());
		equivCmd.postInvalidate();

		SettingsStorage.soxManCmd = manCmd.getText().toString();
		SettingsStorage.soxEffStr = (empty ? "" : cmd.toString()) + manCmd.getText().toString();
	}

	/**
	 * Writes the live SoX settings to SharedPreferences. Both 完了 and
	 * 保存 land here: before this, only the small "Save CFG" button
	 * persisted anything, so a normal 完了 lost every change on the next
	 * launch (they only lived in SettingsStorage).
	 */
	private static void persist(Context context) {
		SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
		SharedPreferences.Editor e = prefs.edit();
		e.putBoolean(Constants.sett_sox_speed, SettingsStorage.soxEnableSpeed);
		float speedF = (float) SettingsStorage.soxSpeedVal; e.putFloat(Constants.sett_sox_speed_val, (Float.isFinite(speedF) && speedF > 0f) ? speedF : 1.0f);
		e.putBoolean(Constants.sett_sox_tempo, SettingsStorage.soxEnableTempo);
		float tempoF = (float) SettingsStorage.soxTempoVal; e.putFloat(Constants.sett_sox_tempo_val, (Float.isFinite(tempoF) && tempoF > 0f) ? tempoF : 1.0f);
		e.putBoolean(Constants.sett_sox_pitch, SettingsStorage.soxEnablePitch);
		e.putInt(Constants.sett_sox_pitch_val, SettingsStorage.soxPitchVal);
		e.putBoolean(Constants.sett_sox_delay, SettingsStorage.soxEnableDelay);
		float delayLF = (float) SettingsStorage.soxDelayL; e.putFloat(Constants.sett_sox_delay_valL, (Float.isFinite(delayLF) && delayLF >= 0f) ? delayLF : 0.0f);
		float delayRF = (float) SettingsStorage.soxDelayR; e.putFloat(Constants.sett_sox_delay_valR, (Float.isFinite(delayRF) && delayRF >= 0f) ? delayRF : 0.0f);
		e.putString(Constants.sett_sox_mancmd, SettingsStorage.soxManCmd);
		e.putString(Constants.sett_sox_fullcmd, SettingsStorage.soxEffStr);
		e.apply();
	}
}
