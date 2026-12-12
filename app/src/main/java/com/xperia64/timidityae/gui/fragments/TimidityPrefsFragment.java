/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.fragments;

import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.media.AudioTrack;
import android.media.midi.MidiDeviceInfo;
import android.os.Build;
import android.os.AsyncTask;
import android.os.Bundle;
import android.os.Environment;
import androidx.preference.CheckBoxPreference;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.SeekBarPreference;
import android.util.SparseIntArray;
import android.widget.BaseAdapter;
import android.widget.Toast;

import com.xperia64.timidityae.BuildConfig;
import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.SettingsActivity;
import com.xperia64.timidityae.gui.dialogs.FileBrowserDialog;
import com.xperia64.timidityae.gui.dialogs.SoundfontDialog;
import com.xperia64.timidityae.synth.EngineManager;
import com.xperia64.timidityae.synth.LiveMidiInput;
import com.xperia64.timidityae.synth.SynthesisEngine;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.DefaultSoundfontInstaller;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.SettingsStorage;

import java.util.List;

/**
 * Created by xperia64 on 1/2/17.
 */

public class TimidityPrefsFragment extends PreferenceFragmentCompat {
	SettingsActivity s;

	// TiMidity++ Settings
	private CheckBoxPreference manTcfg; // Use manual timidity.cfg?
	private Preference sfPref; // Open soundfont manager
	private CheckBoxPreference psilence; // Preserve silence and beginning of midi
	private CheckBoxPreference unload; // Unload instruments
	private ListPreference resampMode; // Default resampling algorithm
	private ListPreference stereoMode; // Synth Mono, Downmixed Mono, or Stereo
	private ListPreference rates; // Audio rates
	private EditTextPreference volume; // Amplification. Default 70, max 800
	private EditTextPreference bufferSize; // Buffer size, in something. I use 192000 by default.
	private ListPreference verbosity;
	private ListPreference synthEngine; // TiMidity++ or FluidSynth (5B seam)
	private Preference liveMidiPref; // USB/BT MIDI keyboard (5B-1)

	// TiMidity++ DSP controls (rendered into timidity.cfg on the way back)
	private ListPreference dspPreset;
	private ListPreference dspReverb;
	private SeekBarPreference dspReverbLevel;
	private SeekBarPreference dspFreeverbReturn;
	private ListPreference dspChorus;
	private SeekBarPreference dspChorusLevel;
	private ListPreference dspDelay;
	private SeekBarPreference dspDelayMs;
	private SeekBarPreference dspPolyphony;
	private CheckBoxPreference dspExtended;
	private boolean applyingDspPreset = false;

	// Timidity AE Data Settings
	private Preference reinstallSoundfont;
	private Preference clearSongOverridesPref;
	private Preference dataFoldPreference;
	private EditTextPreference manDataFolder;

	@Override
	public void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		if (!(getActivity() instanceof SettingsActivity)) return;
		s = (SettingsActivity) getActivity();
		// Load the preferences from an XML resource
		addPreferencesFromResource(R.xml.settings_tim);

		manTcfg = (CheckBoxPreference) findPreference("manualConfig");
		sfPref = findPreference("sfConfig");
		bindSoundfontLibraryPrefs();
		psilence = (CheckBoxPreference) findPreference("tplusSilKey");
		unload = (CheckBoxPreference) findPreference("tplusUnload");
		resampMode = (ListPreference) findPreference("tplusResamp");
		stereoMode = (ListPreference) findPreference("sdlChanValue");
		rates = (ListPreference) findPreference("tplusRate");
		volume = (EditTextPreference) findPreference("tplusVol");
		bufferSize = (EditTextPreference) findPreference("tplusBuff");
		if (volume != null) {
			volume.setOnBindEditTextListener(et -> { et.setSingleLine(true); et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER); });
		}
		if (bufferSize != null) {
			bufferSize.setOnBindEditTextListener(et -> { et.setSingleLine(true); et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER); });
		}
		verbosity = (ListPreference) findPreference("timidityVerbosity");

		reinstallSoundfont = findPreference("reSF");
		clearSongOverridesPref = findPreference("clearSongOverrides");
		bindClearSongOverridesPref();
		dataFoldPreference = findPreference("defData");
		manDataFolder = (EditTextPreference) findPreference("dataDir");
		if (manDataFolder != null) {
			manDataFolder.setOnBindEditTextListener(et -> et.setSingleLine(true));
		}

		bindSynthEnginePref();
		bindLiveMidiPref();

		SettingsStorage.updateBuffers(SettingsStorage.updateRates());
		int[] values = SettingsStorage.updateRates();
		if (values != null) {
			CharSequence[] hz = new CharSequence[values.length];
			CharSequence[] hzItems = new CharSequence[values.length];
			for (int i = 0; i < values.length; i++) {
				hz[i] = Integer.toString(values[i]) + "Hz";
				hzItems[i] = Integer.toString(values[i]);
			}
			rates.setEntries(hz);
			rates.setEntryValues(hzItems);
			String nativeRate = Integer.toString(AudioTrack.getNativeOutputSampleRate(android.media.AudioManager.STREAM_MUSIC));
			rates.setDefaultValue(nativeRate);
			rates.setValue(s.prefs.getString("tplusRate", nativeRate));
		}

		sfPref.setEnabled(!manTcfg.isChecked());
		manTcfg.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference arg0, Object arg1) {
				boolean manual = (Boolean) arg1;
				sfPref.setEnabled(!manual);
				s.needRestart = true;
				s.needUpdateSf = !manual;
				updateDspUi(manTcfg, arg1);
				return true;
			}
		});

		sfPref.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {

			@Override
			public boolean onPreferenceClick(Preference preference) {
				s.tmpSounds = SettingsStorage.getSoundfontList(s); new SoundfontDialog().create(s.tmpSounds, s, s, s.getLayoutInflater(), s.prefs.getString("defaultPath", Environment.getExternalStorageDirectory().getPath()));
				return true;
			}

		});

		psilence.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {

			@Override
			public boolean onPreferenceChange(Preference arg0, Object arg1) {
				s.needRestart = true;
				return true;
			}

		});

		unload.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {

			@Override
			public boolean onPreferenceChange(Preference arg0, Object arg1) {
				s.needRestart = true;
				return true;
			}

		});

		resampMode.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, Object newValue) {
				if (!String.valueOf(resampMode.getValue()).equals(String.valueOf(newValue))) {
					s.needRestart = true;
				}
				return true;
			}
		});

		stereoMode.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, Object newValue) {
				if (!String.valueOf(stereoMode.getValue()).equals(String.valueOf(newValue))) {
					s.needRestart = true;
					String stereo = (String) newValue;
					boolean sb = stereo == null || stereo.equals("2");
					SparseIntArray mmm = SettingsStorage.validBuffers(SettingsStorage.validRates(sb, true), sb, true);
					if (mmm != null) {
						int minBuff = mmm.get(parseIntOr(rates.getValue(), 0));
						int buff = parseIntOr(bufferSize.getText(), 0);
						if (buff < minBuff) {
							s.prefs.edit().putString("tplusBuff", Integer.toString(minBuff)).apply();
							bufferSize.setText(Integer.toString(minBuff));
							Toast.makeText(s, getResources().getString(R.string.invalidbuff), Toast.LENGTH_SHORT).show();
						}
					}
				}
				return true;
			}
		});

		rates.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, Object newValue) {
				if (!String.valueOf(rates.getValue()).equals(String.valueOf(newValue))) {
					s.needRestart = true;
					String stereo = stereoMode.getValue();
					boolean sb = stereo == null || stereo.equals("2");
					SparseIntArray mmm = SettingsStorage.validBuffers(SettingsStorage.validRates(sb, true), sb, true);
					if (mmm != null) {
						int minBuff = mmm.get(parseIntOr((String) newValue, 0));
						int buff = parseIntOr(bufferSize.getText(), 0);
						if (buff < minBuff) {
							s.prefs.edit().putString("tplusBuff", Integer.toString(minBuff)).apply();
							bufferSize.setText(Integer.toString(minBuff));
							Toast.makeText(s, getResources().getString(R.string.invalidbuff), Toast.LENGTH_SHORT).show();
						}
					}
				}
				return true;
			}
		});

		volume.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, Object newValue) {
				if (!String.valueOf(volume.getText()).equals(String.valueOf(newValue))) {
					String txt = (String) newValue;
					if (txt != null && !txt.isEmpty()) {
						int vol = parseIntOr(txt, -1);
						if (vol < 0 || vol > 800) {
							Toast.makeText(s, R.string.sett_vol_invalid, Toast.LENGTH_SHORT).show();
							return false;
						}
						s.needRestart = true;
						return true;
					}
					return false;
				}
				return true;
			}
		});

		bufferSize.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, final Object newValue) {
				if (!String.valueOf(bufferSize.getText()).equals(String.valueOf(newValue))) {
					s.needRestart = true;
					String txt = (String) newValue;
					if (txt != null) {
						if (!txt.isEmpty()) {
							String stereo = stereoMode.getValue();
							String sixteen = "16"; // s.bitMode.getValue();
							boolean sb = stereo == null || stereo.equals("2");
							boolean sxb = sixteen.equals("16");
							SparseIntArray mmm = SettingsStorage.validBuffers(SettingsStorage.validRates(sb, sxb), sb, sxb);
							if (mmm != null) {
								int minBuff = mmm.get(parseIntOr(rates.getValue(), 0));

								int buff = parseIntOr(txt, 0);
								if (buff < minBuff) {
									s.prefs.edit().putString("tplusBuff", Integer.toString(minBuff)).apply();
									((EditTextPreference) preference).setText(Integer.toString(minBuff));
									Toast.makeText(s, getResources().getString(R.string.invalidbuff), Toast.LENGTH_SHORT).show();
									//((BaseAdapter) TimidityPrefsFragment.this.getPreferenceScreen().getRootAdapter()).notifyDataSetChanged();
									//((BaseAdapter) TimidityPrefsFragment.this.getPreferenceScreen().getRootAdapter()).notifyDataSetInvalidated();
									return false;
								}
							}
							return true;
						}
					}
					return false;
				}
				return true;
			}

		});

		verbosity.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {

			@Override
			public boolean onPreferenceChange(Preference arg0, Object arg1) {
				s.needRestart = true;
				return true;
			}

		});

		reinstallSoundfont.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
			@Override
			public boolean onPreferenceClick(Preference arg0) {
				if (getActivity() == null) return true;
				AlertDialog dialog = new AlertDialog.Builder(getActivity()).create();
				dialog.setTitle(getResources().getString(R.string.sett_resf_q));
				dialog.setMessage(getResources().getString(R.string.sett_resf_q_sum));
				dialog.setCancelable(true);
				dialog.setButton(DialogInterface.BUTTON_POSITIVE, getResources().getString(android.R.string.ok), new DialogInterface.OnClickListener() {
					public void onClick(DialogInterface dialog, int buttonId) {
						if (s == null) return;
						final ProgressDialog pd = new ProgressDialog(s);
						pd.setTitle(getResources().getString(R.string.extract));
						pd.setMessage(getResources().getString(R.string.extract_sum));
						pd.setCancelable(false);
						pd.setIndeterminate(true);
						pd.show();
						arg0.setEnabled(false);
						final android.content.Context app = s.getApplicationContext();
						DefaultSoundfontInstaller.installAsync(app.getFilesDir(), app.getAssets()::open, s::runOnUiThread, res -> {
							arg0.setEnabled(true);
							try { pd.dismiss(); } catch (IllegalArgumentException ignored) {}
							if (!isAdded() || s == null || s.isFinishing() || s.isDestroyed()) return;
							if (!res.isSuccess()) {
								Toast.makeText(s, getResources().getString(R.string.sett_resf_err), Toast.LENGTH_SHORT).show();
							} else {
								s.needRestart = true;
								s.needUpdateSf = !SettingsStorage.manualConfig;
								Toast.makeText(s, getResources().getString(R.string.extract_def), Toast.LENGTH_LONG).show();
							}
						});
					}
				});
				dialog.setButton(DialogInterface.BUTTON_NEGATIVE, getResources().getString(android.R.string.cancel), new DialogInterface.OnClickListener() {
					public void onClick(DialogInterface dialog, int buttonId) {}
				});
				dialog.show();
				return true;
			}
		});

		dataFoldPreference.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
			public boolean onPreferenceClick(Preference preference) {
				s.needRestart = true;
				s.tmpItemEdit = manDataFolder;
				s.tmpItemScreen = getPreferenceScreen();
				new FileBrowserDialog().create(4, null, s, s, s.getLayoutInflater(), true, s.prefs.getString("dataDir", Environment.getExternalStorageDirectory().getAbsolutePath()), getResources().getString(R.string.fb_add));
				return true;
			}
		});

		manDataFolder.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, Object newValue) {
				if (!String.valueOf(manDataFolder.getText()).equals(String.valueOf(newValue))) {
					s.needRestart = true;
				}
				return true;
			}
		});

		setupDspPrefs();
	}

	/**
	 * Wires the DSP page. Each control is an ordinary preference; the values are
	 * written into the generated timidity.cfg (as "#extension opt --..." lines),
	 * so the engine applies them the next time it reloads its configuration.
	 */
	private void setupDspPrefs() {
		dspPreset = (ListPreference) findPreference(Constants.sett_dsp_preset);
		dspReverb = (ListPreference) findPreference(Constants.sett_dsp_reverb);
		dspReverbLevel = (SeekBarPreference) findPreference(Constants.sett_dsp_reverb_level);
		dspFreeverbReturn = (SeekBarPreference) findPreference(Constants.sett_freeverb_return);
		dspChorus = (ListPreference) findPreference(Constants.sett_dsp_chorus);
		dspChorusLevel = (SeekBarPreference) findPreference(Constants.sett_dsp_chorus_level);
		dspDelay = (ListPreference) findPreference(Constants.sett_dsp_delay);
		dspDelayMs = (SeekBarPreference) findPreference(Constants.sett_dsp_delay_ms);
		dspPolyphony = (SeekBarPreference) findPreference(Constants.sett_dsp_polyphony);
		dspExtended = (CheckBoxPreference) findPreference(Constants.sett_dsp_extended);
		if (dspPreset == null || dspReverb == null || dspReverbLevel == null
				|| dspChorus == null || dspChorusLevel == null || dspDelay == null
				|| dspDelayMs == null || dspPolyphony == null) {
			return;
		}

		if (dspFreeverbReturn != null) {
			dspFreeverbReturn.setValue(JNIHandler.freeverbReturn(requireContext()));
			dspFreeverbReturn.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
				@Override
				public boolean onPreferenceChange(Preference preference, Object newValue) {
					if (!isAdded() || getContext() == null) return false;
					int pct = newValue instanceof Number ? ((Number) newValue).intValue() : 100;
					pct = Math.max(0, Math.min(100, pct));
					JNIHandler.setFreeverbReturn(requireContext(), pct);
					updateDspUi(dspFreeverbReturn, pct);
					return true;
				}
			});
		}

		Preference.OnPreferenceChangeListener markCustom = new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, Object newValue) {
				if (!applyingDspPreset) {
					dspPreset.setValue("5"); // Custom
				}
				s.needRestart = true;
				s.needUpdateSf = true;
				updateDspUi(preference, newValue);
				return true;
			}
		};
		dspReverb.setOnPreferenceChangeListener(markCustom);
		dspReverbLevel.setOnPreferenceChangeListener(markCustom);
		dspChorus.setOnPreferenceChangeListener(markCustom);
		dspChorusLevel.setOnPreferenceChangeListener(markCustom);
		dspDelay.setOnPreferenceChangeListener(markCustom);
		dspDelayMs.setOnPreferenceChangeListener(markCustom);
		dspPolyphony.setOnPreferenceChangeListener(markCustom);

		if (dspExtended != null) {
			dspExtended.setChecked(JNIHandler.extendedDspEnabled(requireContext()));
			dspExtended.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
				@Override
				public boolean onPreferenceChange(Preference preference, Object newValue) {
					if (!isAdded() || getContext() == null) return false;
					boolean enabled = Boolean.TRUE.equals(newValue);
					JNIHandler.setExtendedDsp(requireContext(), enabled);
					s.needRestart = true;
					updateDspUi(dspExtended, enabled);
					return true;
				}
			});
		}

		dspPreset.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, Object newValue) {
				int kind;
				try {
					kind = Integer.parseInt(String.valueOf(newValue));
				} catch (NumberFormatException e) {
					return true;
				}
				if (kind < 0 || kind > 4) {
					updateDspUi(dspPreset, newValue);
					return true; // Custom: leave the sliders alone
				}
				// reverb, reverb level, chorus, chorus level, delay, delay ms, polyphony
				final int[][] presets = {
						{3, 0, 1, 0, 0, 12, 0},    // Engine default
						{0, 0, 0, 0, 0, 12, 0},    // Dry
						{3, 100, 1, 45, 0, 12, 0}, // Hall
						{3, 55, 1, 20, 0, 12, 0},  // Chamber
						{3, 80, 2, 60, 3, 12, 0},  // Wide
				};
				int[] v = presets[kind];
				applyingDspPreset = true;
				try {
					dspReverb.setValue(Integer.toString(v[0]));
					dspReverbLevel.setValue(v[1]);
					dspChorus.setValue(Integer.toString(v[2]));
					dspChorusLevel.setValue(v[3]);
					dspDelay.setValue(Integer.toString(v[4]));
					dspDelayMs.setValue(v[5]);
					dspPolyphony.setValue(v[6]);
					if (kind == 1 && dspExtended != null) {
						dspExtended.setChecked(false);
						JNIHandler.setExtendedDsp(requireContext(), false);
					}
				} finally {
					applyingDspPreset = false;
				}
				s.needRestart = true;
				s.needUpdateSf = true;
				updateDspUi(dspPreset, newValue);
				return true;
			}
		});

		updateDspUi(null, null);
	}

	private void updateDspUi(Preference changed, Object pendingValue) {
		if (!isAdded() || dspPreset == null || dspReverb == null || dspReverbLevel == null
				|| dspChorus == null || dspChorusLevel == null || dspDelay == null
				|| dspDelayMs == null || dspPolyphony == null) {
			return;
		}
		boolean manualCfg = (changed == manTcfg && pendingValue instanceof Boolean)
				? (Boolean) pendingValue
				: (manTcfg != null && manTcfg.isChecked());
		String engineId = (changed == synthEngine && pendingValue != null)
				? String.valueOf(pendingValue)
				: (synthEngine != null && synthEngine.getValue() != null
						? synthEngine.getValue()
						: EngineManager.ID_TIMIDITY);
		boolean isTimidity = EngineManager.ID_TIMIDITY.equals(engineId);

		String presetVal = (changed == dspPreset && pendingValue != null)
				? String.valueOf(pendingValue)
				: (dspPreset.getValue() != null ? dspPreset.getValue() : "0");
		String revVal = (changed == dspReverb && pendingValue != null)
				? String.valueOf(pendingValue)
				: (dspReverb.getValue() != null ? dspReverb.getValue() : "3");
		int revLvl = (changed == dspReverbLevel && pendingValue instanceof Number)
				? ((Number) pendingValue).intValue()
				: dspReverbLevel.getValue();
		int freeverbPct = (changed == dspFreeverbReturn && pendingValue instanceof Number)
				? ((Number) pendingValue).intValue()
				: (dspFreeverbReturn != null ? dspFreeverbReturn.getValue() : 100);
		String choVal = (changed == dspChorus && pendingValue != null)
				? String.valueOf(pendingValue)
				: (dspChorus.getValue() != null ? dspChorus.getValue() : "1");
		int choLvl = (changed == dspChorusLevel && pendingValue instanceof Number)
				? ((Number) pendingValue).intValue()
				: dspChorusLevel.getValue();
		String delVal = (changed == dspDelay && pendingValue != null)
				? String.valueOf(pendingValue)
				: (dspDelay.getValue() != null ? dspDelay.getValue() : "0");
		int delMs = (changed == dspDelayMs && pendingValue instanceof Number)
				? ((Number) pendingValue).intValue()
				: dspDelayMs.getValue();
		int polyVal = (changed == dspPolyphony && pendingValue instanceof Number)
				? ((Number) pendingValue).intValue()
				: dspPolyphony.getValue();

		int presetRes;
		if ("1".equals(presetVal)) {
			presetRes = R.string.dsp_preset_desc_dry;
		} else if ("2".equals(presetVal)) {
			presetRes = R.string.dsp_preset_desc_hall;
		} else if ("3".equals(presetVal)) {
			presetRes = R.string.dsp_preset_desc_chamber;
		} else if ("4".equals(presetVal)) {
			presetRes = R.string.dsp_preset_desc_wide;
		} else if ("5".equals(presetVal)) {
			presetRes = R.string.dsp_preset_desc_custom;
		} else {
			presetRes = R.string.dsp_preset_desc_default;
		}
		String presetDesc = getString(presetRes);
		dspPreset.setSummary(manualCfg && isTimidity
				? getString(R.string.dsp_preset_manual_note, presetDesc)
				: presetDesc);

		int revDescRes;
		if ("0".equals(revVal)) {
			revDescRes = R.string.dsp_reverb_desc_off;
		} else if ("1".equals(revVal)) {
			revDescRes = R.string.dsp_reverb_desc_old;
		} else if ("4".equals(revVal)) {
			revDescRes = R.string.dsp_reverb_desc_global;
		} else {
			revDescRes = R.string.dsp_reverb_desc_freeverb;
		}
		dspReverb.setSummary(revDescRes);

		boolean revOn = !"0".equals(revVal);
		dspReverbLevel.setEnabled(revOn);
		if (!revOn) {
			dspReverbLevel.setSummary(R.string.dsp_level_disabled_off);
		} else if (revLvl <= 0) {
			dspReverbLevel.setSummary(R.string.dsp_reverb_level_auto);
		} else {
			dspReverbLevel.setSummary(getString(R.string.dsp_reverb_level_fixed, revLvl));
		}

		if (dspFreeverbReturn != null) {
			boolean freeverbMode = "3".equals(revVal) || "4".equals(revVal);
			if (!isTimidity) {
				if (!revOn) {
					dspFreeverbReturn.setEnabled(false);
					dspFreeverbReturn.setSummary(R.string.dsp_level_disabled_off);
				} else {
					dspFreeverbReturn.setEnabled(true);
					dspFreeverbReturn.setSummary(getString(R.string.dsp_freeverb_return_active, freeverbPct));
				}
			} else if (!manualCfg && !freeverbMode) {
				dspFreeverbReturn.setEnabled(false);
				dspFreeverbReturn.setSummary(R.string.dsp_freeverb_return_need_freeverb);
			} else {
				dspFreeverbReturn.setEnabled(true);
				dspFreeverbReturn.setSummary(getString(R.string.dsp_freeverb_return_active, freeverbPct));
			}
		}

		int choDescRes;
		if ("0".equals(choVal)) {
			choDescRes = R.string.dsp_chorus_desc_off;
		} else if ("2".equals(choVal)) {
			choDescRes = R.string.dsp_chorus_desc_surround;
		} else {
			choDescRes = R.string.dsp_chorus_desc_normal;
		}
		dspChorus.setSummary(choDescRes);

		boolean choOn = !"0".equals(choVal);
		dspChorusLevel.setEnabled(choOn);
		if (!choOn) {
			dspChorusLevel.setSummary(R.string.dsp_level_disabled_off);
		} else if (choLvl <= 0) {
			dspChorusLevel.setSummary(R.string.dsp_chorus_level_auto);
		} else {
			dspChorusLevel.setSummary(getString(R.string.dsp_chorus_level_fixed, choLvl));
		}

		boolean delOn = !"0".equals(delVal);
		if (!delOn) {
			dspDelay.setSummary(R.string.dsp_delay_desc_off);
		} else {
			int idx = dspDelay.findIndexOfValue(delVal);
			CharSequence[] entries = dspDelay.getEntries();
			String label = (idx >= 0 && entries != null && idx < entries.length)
					? entries[idx].toString()
					: delVal;
			dspDelay.setSummary(getString(R.string.dsp_delay_desc_side, label));
		}
		dspDelayMs.setEnabled(delOn);
		if (!delOn) {
			dspDelayMs.setSummary(R.string.dsp_level_disabled_off);
		} else {
			dspDelayMs.setSummary(getString(R.string.dsp_delay_ms_active, delMs));
		}

		if (dspExtended != null) {
			if (!isTimidity) {
				dspExtended.setEnabled(false);
				dspExtended.setSummary(R.string.dsp_extended_timidity_only);
			} else {
				dspExtended.setEnabled(true);
				dspExtended.setSummary(R.string.dsp_extended_sum);
			}
		}

		if (polyVal <= 0) {
			dspPolyphony.setSummary(R.string.dsp_polyphony_auto);
		} else {
			dspPolyphony.setSummary(getString(R.string.dsp_polyphony_fixed, polyVal));
		}
	}

	/** Wires the "SoundFont folder" and optional all-files entries. */
	private void bindSoundfontLibraryPrefs() {
		final Preference lib = findPreference("sfLibrary");
		if (lib != null) {
			updateLibrarySummary(lib);
			lib.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
				@Override
				public boolean onPreferenceClick(Preference preference) {
					com.xperia64.timidityae.util.SoundfontVault.launchLibraryPicker(s, new Runnable() {
						@Override
						public void run() {
							// The vault saved the grant before this runs.
							s.needRestart = true;
							s.needUpdateSf = true;
							updateLibrarySummary(lib);
						}
					});
					return true;
				}
			});
		}
		final Preference allFiles = findPreference("sfAllFiles");
		if (allFiles != null) {
			if (BuildConfig.PUBLIC_RELEASE || !BuildConfig.DEBUG) {
				allFiles.setVisible(false);
			} else {
				updateAllFilesSummary(allFiles);
				allFiles.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
					@Override
					public boolean onPreferenceClick(Preference preference) {
						requestAllFilesAccess();
						return true;
					}
				});
			}
		}
	}

	/**
	 * Engine seam (master plan 5B): the list shows every registered synthesis
	 * engine, but selection is refused while an engine reports itself as not
	 * built in, so the pref can never point at a backend that would fail at
	 * play time.
	 */
	private void bindSynthEnginePref() {
		synthEngine = (ListPreference) findPreference(Constants.sett_synth_engine);
		if (synthEngine == null) return;
		updateSynthEngineSummary(synthEngine.getValue());
		synthEngine.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference pref, Object value) {
				SynthesisEngine engine = EngineManager.byId(String.valueOf(value));
				if (engine == null || !engine.isAvailable()) {
					Toast.makeText(s, R.string.synth_engine_unavailable, Toast.LENGTH_SHORT).show();
					return false;
				}
				if (!engine.supportsLiveMidi()) {
					LiveMidiInput.closeCurrent();
					updateLiveMidiSummary();
				}
				updateSynthEngineSummary(String.valueOf(value));
				updateDspUi(synthEngine, value);
				s.needRestart = true;
				return true;
			}
		});
	}

	private void updateSynthEngineSummary(String id) {
		if (synthEngine == null) return;
		SynthesisEngine engine = EngineManager.byId(id);
		synthEngine.setSummary(engine != null ? engine.displayName()
				: getString(R.string.synth_engine_sum));
	}

	private static final int REQ_BT_MIDI = 0x4D49;

	/** Live MIDI is a 5B-1 feature: device list, one open stream, engine feed. */
	private void bindLiveMidiPref() {
		liveMidiPref = findPreference("liveMidi");
		if (liveMidiPref == null) return;
		updateLiveMidiSummary();
		liveMidiPref.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
			@Override
			public boolean onPreferenceClick(Preference preference) {
				showLiveMidiPicker();
				return true;
			}
		});
	}

	private void updateLiveMidiSummary() {
		if (liveMidiPref == null) return;
		LiveMidiInput live = LiveMidiInput.current();
		liveMidiPref.setSummary(live == null ? getString(R.string.live_midi_sum)
				: getString(R.string.live_midi_listening, live.deviceName()));
	}

	private void showLiveMidiPicker() {
		if (s == null) return;
		SynthesisEngine active = EngineManager.active(s);
		if (active == null || !active.supportsLiveMidi()) {
			Toast.makeText(s, R.string.live_midi_needs_fluidsynth, Toast.LENGTH_LONG).show();
			return;
		}
		if (!LiveMidiInput.canScanBluetooth(s)) {
			requestPermissions(new String[]{"android.permission.BLUETOOTH_CONNECT"}, REQ_BT_MIDI);
			return;
		}
		final List<MidiDeviceInfo> devices;
		try {
			devices = LiveMidiInput.devices(s);
		} catch (SecurityException e) {
			Toast.makeText(s, R.string.live_midi_bt_denied, Toast.LENGTH_LONG).show();
			return;
		}
		final LiveMidiInput live = LiveMidiInput.current();
		final String[] items = new String[devices.size() + (live != null ? 1 : 0)];
		int i = 0;
		if (live != null) items[i++] = getString(R.string.live_midi_stop);
		for (MidiDeviceInfo info : devices) items[i++] = LiveMidiInput.describe(info);
		if (items.length == 0) {
			Toast.makeText(s, R.string.live_midi_none, Toast.LENGTH_LONG).show();
			return;
		}
		AlertDialog.Builder b = new AlertDialog.Builder(s);
		b.setTitle(R.string.live_midi);
		b.setItems(items, new DialogInterface.OnClickListener() {
			@Override
			public void onClick(DialogInterface dialog, int which) {
				if (live != null) {
					if (which == 0) {
						LiveMidiInput.closeCurrent();
						updateLiveMidiSummary();
						return;
					}
					which--;
				}
				if (s == null || which < 0 || which >= devices.size()) return;
				final SynthesisEngine target = EngineManager.active(s);
				if (target == null) return;
				LiveMidiInput opened = LiveMidiInput.open(s, devices.get(which),
						new LiveMidiInput.Listener() {
							@Override
							public void onChannelMessage(int status, int data1, int data2) {
								target.feedLiveMidi(status, data1, data2);
							}
						}, new LiveMidiInput.OpenCallback() {
							@Override
							public void onOpened(final LiveMidiInput input, final boolean ok) {
								if (s == null || s.isFinishing() || s.isDestroyed()) return;
								s.runOnUiThread(new Runnable() {
									@Override
									public void run() {
										if (!isAdded() || s == null) return;
										Toast.makeText(s, ok
												? getString(R.string.live_midi_listening, input.deviceName())
												: getString(R.string.live_midi_failed),
												Toast.LENGTH_SHORT).show();
										updateLiveMidiSummary();
									}
								});
							}
						});
				if (opened == null) {
					Toast.makeText(s, R.string.live_midi_failed, Toast.LENGTH_LONG).show();
				}
			}
		});
		b.show();
	}

	@Override
	public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
		super.onRequestPermissionsResult(code, permissions, results);
		if (code == REQ_BT_MIDI && isAdded() && s != null) {
			if (results != null && results.length > 0
					&& results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
				showLiveMidiPicker();
			} else {
				Toast.makeText(s, R.string.live_midi_bt_denied, Toast.LENGTH_LONG).show();
			}
		}
	}

	@Override
	public void onResume() {
		super.onResume();
		if (!isAdded()) return;
		Preference lib = findPreference("sfLibrary");
		if (lib != null) updateLibrarySummary(lib);
		Preference allFiles = findPreference("sfAllFiles");
		if (allFiles != null) updateAllFilesSummary(allFiles);
		if (dspExtended != null) {
			dspExtended.setChecked(JNIHandler.extendedDspEnabled(requireContext()));
		}
		updateClearSongOverridesSummary();
		if (dspFreeverbReturn != null) {
			dspFreeverbReturn.setValue(JNIHandler.freeverbReturn(requireContext()));
		}
		updateDspUi(null, null);
	}

	private void bindClearSongOverridesPref() {
		if (clearSongOverridesPref == null) return;
		updateClearSongOverridesSummary();
		clearSongOverridesPref.setOnPreferenceClickListener(preference -> {
			if (!isAdded() || s == null) return true;
			final android.content.Context appCtx = s.getApplicationContext();
			new Thread(() -> {
				final int count = com.xperia64.timidityae.util.SongMixPresetStore.countSavedSongs(appCtx);
				if (s == null || s.isFinishing() || s.isDestroyed()) return;
				s.runOnUiThread(() -> {
					if (!isAdded() || s == null || s.isFinishing() || s.isDestroyed()) return;
					if (count <= 0) {
						applyClearSongOverridesCount(0);
						return;
					}
					new AlertDialog.Builder(s)
							.setTitle(R.string.sett_clear_song_overrides_confirm_title)
							.setMessage(getString(R.string.sett_clear_song_overrides_confirm_msg, count))
							.setPositiveButton(android.R.string.ok, (d, which) -> {
								if (s == null) return;
								new Thread(() -> {
									com.xperia64.timidityae.util.SongMixPresetStore.deleteAll(appCtx);
									if (s == null || s.isFinishing() || s.isDestroyed()) return;
									s.runOnUiThread(() -> {
										if (!isAdded() || s == null) return;
										if (com.xperia64.timidityae.JNIHandler.isActive()
												&& com.xperia64.timidityae.JNIHandler.mediaBackendFormat == com.xperia64.timidityae.JNIHandler.MediaFormat.FMT_TIMIDITY) {
											com.xperia64.timidityae.JNIHandler.resetAllChannelOverrides();
											android.content.Intent mixerIntent = new android.content.Intent(Constants.ta_rec);
											mixerIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_mixer_state_changed);
											com.xperia64.timidityae.util.AppBroadcast.send(appCtx, mixerIntent);
										}
										applyClearSongOverridesCount(0);
										Toast.makeText(s, R.string.sett_clear_song_overrides_done, Toast.LENGTH_SHORT).show();
									});
								}, "clear-song-overrides").start();
							})
							.setNegativeButton(android.R.string.cancel, null)
							.show();
				});
			}, "count-song-overrides").start();
			return true;
		});
	}

	private void updateClearSongOverridesSummary() {
		if (clearSongOverridesPref == null || !isAdded() || getContext() == null) return;
		final android.content.Context appCtx = requireContext().getApplicationContext();
		new Thread(() -> {
			final int count = com.xperia64.timidityae.util.SongMixPresetStore.countSavedSongs(appCtx);
			if (s == null || s.isFinishing() || s.isDestroyed()) return;
			s.runOnUiThread(() -> applyClearSongOverridesCount(count));
		}, "count-song-overrides").start();
	}

	private void applyClearSongOverridesCount(int count) {
		if (clearSongOverridesPref == null || !isAdded() || getContext() == null) return;
		clearSongOverridesPref.setEnabled(count > 0);
		clearSongOverridesPref.setSummary(count > 0
				? getString(R.string.sett_clear_song_overrides_sum, count)
				: getString(R.string.sett_clear_song_overrides_empty));
	}

	private void updateLibrarySummary(Preference p) {
		if (!isAdded() || getContext() == null) return;
		String label = com.xperia64.timidityae.util.SoundfontVault.getLibraryLabel(requireContext());
		p.setSummary(label == null || label.isEmpty()
				? getString(R.string.sf_library_sum)
				: getString(R.string.sf_library) + ": " + label);
	}

	private void updateAllFilesSummary(Preference p) {
		if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) {
			p.setVisible(false);
			return;
		}
		boolean granted = Environment.isExternalStorageManager();
		p.setSummary(getString(granted ? R.string.sf_allfiles_on : R.string.sf_allfiles_off));
	}

	private void requestAllFilesAccess() {
		if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return;
		android.content.Intent i = new android.content.Intent(
				android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
				android.net.Uri.parse("package:" + s.getPackageName()));
		try {
			s.startActivity(i);
		} catch (Exception e) {
			try {
				s.startActivity(new android.content.Intent(
						android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
			} catch (Exception ignored) {
			}
		}
	}

	@Override
	public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {

	}

	/**
	 * Lenient parse for text preferences: a user can type anything into an
	 * EditTextPreference (audit G9). Invalid input falls back instead of
	 * throwing NumberFormatException on the preference callback.
	 */
	private static int parseIntOr(String value, int fallback) {
		if (value == null) return fallback;
		try {
			return Integer.parseInt(value.trim());
		} catch (NumberFormatException e) {
			return fallback;
		}
	}
}
