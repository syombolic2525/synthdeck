/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.fragments;

import android.os.Bundle;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.SeekBarPreference;
import androidx.preference.TwoStatePreference;

import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.SettingsActivity;
import com.xperia64.timidityae.gui.dialogs.EqualizerDialog;
import com.xperia64.timidityae.gui.dialogs.SdxLabDialog;
import com.xperia64.timidityae.gui.dialogs.SoxEffectsDialog;
import com.xperia64.timidityae.synth.EngineManager;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.SettingsStorage;

public class EffectsPrefsFragment extends StudioPreferences {
	private SettingsActivity s;

	private ListPreference dspPreset;
	private ListPreference dspReverb;
	private SeekBarPreference dspReverbLevel;
	private SeekBarPreference dspFreeverbReturn;
	private ListPreference dspChorus;
	private SeekBarPreference dspChorusLevel;
	private ListPreference dspDelay;
	private SeekBarPreference dspDelayMs;
	private TwoStatePreference dspExtDelay;
	private TwoStatePreference dspExtEq;
	private TwoStatePreference dspExtInsertion;
	private TwoStatePreference dspExtTva;
	private Preference playbackEqPref;
	private Preference naturalPolishPref;
	private Preference soxPref;
	private boolean applyingDspPreset = false;

	@Override
	public void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		if (!(getActivity() instanceof SettingsActivity)) return;
		s = (SettingsActivity) getActivity();
		addPreferencesFromResource(R.xml.settings_effects);

		dspPreset = findPreference(Constants.sett_dsp_preset);
		dspReverb = findPreference(Constants.sett_dsp_reverb);
		dspReverbLevel = findPreference(Constants.sett_dsp_reverb_level);
		dspFreeverbReturn = findPreference(Constants.sett_freeverb_return);
		dspChorus = findPreference(Constants.sett_dsp_chorus);
		dspChorusLevel = findPreference(Constants.sett_dsp_chorus_level);
		dspDelay = findPreference(Constants.sett_dsp_delay);
		dspDelayMs = findPreference(Constants.sett_dsp_delay_ms);
		dspExtDelay = findPreference(Constants.sett_dsp_ext_delay);
		dspExtEq = findPreference(Constants.sett_dsp_ext_eq);
		dspExtInsertion = findPreference(Constants.sett_dsp_ext_insertion);
		dspExtTva = findPreference(Constants.sett_dsp_ext_tva);
		playbackEqPref = findPreference("playbackEq");
		naturalPolishPref = findPreference("naturalPolish");
		soxPref = findPreference("soxKey");
		getChildFragmentManager().setFragmentResultListener("equalizer_closed", this,
				(requestKey, bundle) -> refreshEqSummary());
		getChildFragmentManager().setFragmentResultListener("natural_polish_closed", this,
				(requestKey, bundle) -> refreshNaturalPolishSummary());
		if (playbackEqPref != null) {
			playbackEqPref.setSummary(EqualizerDialog.summary(requireContext()));
			playbackEqPref.setOnPreferenceClickListener(preference -> {
				if (!isAdded() || isStateSaved()) return true;
				if (getChildFragmentManager().findFragmentByTag("equalizer") == null) {
					EqualizerDialog dlg = new EqualizerDialog();
					dlg.setOnDismissCallback(this::refreshEqSummary);
					dlg.show(getChildFragmentManager(), "equalizer");
				}
				return true;
			});
		}
		if (naturalPolishPref != null) {
			naturalPolishPref.setSummary(SdxLabDialog.summary(requireContext()));
			naturalPolishPref.setOnPreferenceClickListener(preference -> {
				if (!isAdded() || isStateSaved()) return true;
				if (getChildFragmentManager().findFragmentByTag("sdx_lab") == null) {
					SdxLabDialog dlg = new SdxLabDialog();
					dlg.setOnDismissCallback(this::refreshNaturalPolishSummary);
					dlg.show(getChildFragmentManager(), "sdx_lab");
				}
				return true;
			});
		}

		if (dspFreeverbReturn != null) {
			dspFreeverbReturn.setValue(JNIHandler.freeverbReturn(requireContext()));
			dspFreeverbReturn.setOnPreferenceChangeListener((preference, newValue) -> {
				if (!isAdded() || getContext() == null) return false;
				if (!(newValue instanceof Number)) return false;
				int pct = Math.max(0, Math.min(100, ((Number) newValue).intValue()));
				JNIHandler.setFreeverbReturn(requireContext(), pct);
				updateDspUi(dspFreeverbReturn, pct);
				return true;
			});
		}

		Preference.OnPreferenceChangeListener markCustom = (preference, newValue) -> {
			if (!applyingDspPreset && dspPreset != null) {
				dspPreset.setValue("5"); // Custom
			}
			if (s != null) {
				s.needRestart = true;
				s.needUpdateSf = true;
			}
			updateDspUi(preference, newValue);
			return true;
		};
		if (dspReverb != null) dspReverb.setOnPreferenceChangeListener(markCustom);
		if (dspReverbLevel != null) dspReverbLevel.setOnPreferenceChangeListener(markCustom);
		if (dspChorus != null) dspChorus.setOnPreferenceChangeListener(markCustom);
		if (dspChorusLevel != null) dspChorusLevel.setOnPreferenceChangeListener(markCustom);
		if (dspDelay != null) dspDelay.setOnPreferenceChangeListener(markCustom);
		if (dspDelayMs != null) dspDelayMs.setOnPreferenceChangeListener(markCustom);

		bindExtendedDspToggle(dspExtDelay, JNIHandler.EXTENDED_DSP_DELAY);
		bindExtendedDspToggle(dspExtEq, JNIHandler.EXTENDED_DSP_EQ);
		bindExtendedDspToggle(dspExtInsertion, JNIHandler.EXTENDED_DSP_INSERTION);
		bindExtendedDspToggle(dspExtTva, JNIHandler.EXTENDED_DSP_TVA);

		if (dspPreset != null) {
			dspPreset.setOnPreferenceChangeListener((preference, newValue) -> {
				int kind;
				try {
					kind = Integer.parseInt(String.valueOf(newValue));
				} catch (NumberFormatException e) {
					return true;
				}
				if (kind < 0 || kind > 4) {
					updateDspUi(dspPreset, newValue);
					return true;
				}
				// reverb, reverb level, chorus, chorus level, delay, delay ms
				final int[][] presets = {
						{3, 0, 1, 0, 0, 12},    // Engine default
						{0, 0, 0, 0, 0, 12},    // Dry
						{3, 100, 1, 45, 0, 12}, // Hall
						{3, 55, 1, 20, 0, 12},  // Chamber
						{3, 80, 2, 60, 3, 12},  // Wide
				};
				int[] v = presets[kind];
				applyingDspPreset = true;
				try {
					if (dspReverb != null) dspReverb.setValue(Integer.toString(v[0]));
					if (dspReverbLevel != null) dspReverbLevel.setValue(v[1]);
					if (dspChorus != null) dspChorus.setValue(Integer.toString(v[2]));
					if (dspChorusLevel != null) dspChorusLevel.setValue(v[3]);
					if (dspDelay != null) dspDelay.setValue(Integer.toString(v[4]));
					if (dspDelayMs != null) dspDelayMs.setValue(v[5]);
				} finally {
					applyingDspPreset = false;
				}
				if (s != null) {
					s.needRestart = true;
					s.needUpdateSf = true;
				}
				updateDspUi(dspPreset, newValue);
				return true;
			});
		}

		if (soxPref != null) {
			refreshSoxSummary();
			soxPref.setOnPreferenceClickListener(preference -> {
				if (getActivity() != null) {
					final String before = SettingsStorage.soxEffStr == null ? "" : SettingsStorage.soxEffStr;
					new SoxEffectsDialog().create(getActivity(), getActivity().getLayoutInflater(), () -> {
						refreshSoxSummary();
						String after = SettingsStorage.soxEffStr == null ? "" : SettingsStorage.soxEffStr;
						if (!before.equals(after) && s != null) {
							s.needBackendSwitch = true;
						}
					});
				}
				return true;
			});
		}

		TwoStatePreference nativeMediaPref = findPreference(Constants.sett_native_media);
		if (nativeMediaPref != null) {
			nativeMediaPref.setOnPreferenceChangeListener((preference, newValue) -> {
				SettingsStorage.nativeMedia = Boolean.TRUE.equals(newValue);
				if (s != null) s.needBackendSwitch = true;
				return true;
			});
		}

		TwoStatePreference unsafeSoxPref = findPreference(Constants.sett_sox_unsafe);
		if (unsafeSoxPref != null) {
			unsafeSoxPref.setOnPreferenceChangeListener((preference, newValue) -> {
				SettingsStorage.unsafeSoxSwitch = Boolean.TRUE.equals(newValue);
				if (s != null) s.needBackendSwitch = true;
				return true;
			});
		}

		updateDspUi(null, null);
	}

	private void bindExtendedDspToggle(TwoStatePreference pref, final int flag) {
		if (pref == null) return;
		pref.setChecked(JNIHandler.extendedDspOptionEnabled(requireContext(), flag));
		pref.setOnPreferenceChangeListener((preference, newValue) -> {
			if (!isAdded() || getContext() == null) return false;
			boolean enabled = Boolean.TRUE.equals(newValue);
			JNIHandler.setExtendedDspOption(requireContext(), flag, enabled);
			if (s != null) s.needRestart = true;
			updateDspUi(preference, enabled);
			return true;
		});
	}

	@Override
	public void onDetach() {
		s = null;
		super.onDetach();
	}

	private void syncExtendedDspToggles() {
		if (!isAdded() || getContext() == null) return;
		int mask = JNIHandler.extendedDspMask(requireContext());
		if (dspExtDelay != null) dspExtDelay.setChecked((mask & JNIHandler.EXTENDED_DSP_DELAY) != 0);
		if (dspExtEq != null) dspExtEq.setChecked((mask & JNIHandler.EXTENDED_DSP_EQ) != 0);
		if (dspExtInsertion != null) dspExtInsertion.setChecked((mask & JNIHandler.EXTENDED_DSP_INSERTION) != 0);
		if (dspExtTva != null) dspExtTva.setChecked((mask & JNIHandler.EXTENDED_DSP_TVA) != 0);
	}

	private String withManualCfgNote(String base, boolean show) {
		if (!show) return base;
		String note = getString(R.string.sett_dsp_manual_cfg_note);
		return base == null || base.isEmpty() ? note : base + " (" + note + ")";
	}

	private void updateExtendedDspRow(TwoStatePreference pref, boolean isTimidity, int summaryRes) {
		if (pref == null) return;
		if (!isTimidity) {
			pref.setEnabled(false);
			pref.setSummary(R.string.dsp_extended_timidity_only);
		} else {
			pref.setEnabled(true);
			pref.setSummary(summaryRes);
		}
	}

	private void refreshSoxSummary() {
		if (soxPref == null || !isAdded()) return;
		String soxChain = SettingsStorage.soxEffStr == null ? "" : SettingsStorage.soxEffStr.trim();
		soxPref.setSummary(soxChain.isEmpty() ? getString(R.string.sett_sox_sum) : soxChain);
	}

	private void updateDspUi(Preference changed, Object pendingValue) {
		if (!isAdded() || dspPreset == null || dspReverb == null || dspReverbLevel == null
				|| dspChorus == null || dspChorusLevel == null || dspDelay == null || dspDelayMs == null) {
			return;
		}
		boolean manualCfg = s != null && s.prefs != null
				? s.prefs.getBoolean(Constants.sett_man_config, SettingsStorage.manualConfig)
				: SettingsStorage.manualConfig;
		String engineId = s != null && s.prefs != null
				? s.prefs.getString(Constants.sett_synth_engine, EngineManager.ID_TIMIDITY)
				: EngineManager.ID_TIMIDITY;
		boolean isTimidity = EngineManager.ID_TIMIDITY.equals(engineId);
		boolean showManualNote = manualCfg && isTimidity;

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

		int presetRes;
		if ("1".equals(presetVal)) presetRes = R.string.dsp_preset_desc_dry;
		else if ("2".equals(presetVal)) presetRes = R.string.dsp_preset_desc_hall;
		else if ("3".equals(presetVal)) presetRes = R.string.dsp_preset_desc_chamber;
		else if ("4".equals(presetVal)) presetRes = R.string.dsp_preset_desc_wide;
		else if ("5".equals(presetVal)) presetRes = R.string.dsp_preset_desc_custom;
		else presetRes = R.string.dsp_preset_desc_default;
		String presetDesc = getString(presetRes);
		dspPreset.setSummary(manualCfg && isTimidity
				? getString(R.string.dsp_preset_manual_note, presetDesc)
				: presetDesc);

		int revDescRes;
		if ("0".equals(revVal)) revDescRes = R.string.dsp_reverb_desc_off;
		else if ("1".equals(revVal)) revDescRes = R.string.dsp_reverb_desc_old;
		else if ("4".equals(revVal)) revDescRes = R.string.dsp_reverb_desc_global;
		else revDescRes = R.string.dsp_reverb_desc_freeverb;
		dspReverb.setSummary(withManualCfgNote(getString(revDescRes), showManualNote));

		boolean revOn = !"0".equals(revVal);
		dspReverbLevel.setEnabled(revOn);
		String revLvlSum;
		if (!revOn) revLvlSum = getString(R.string.dsp_level_disabled_off);
		else if (revLvl <= 0) revLvlSum = getString(R.string.dsp_reverb_level_auto);
		else revLvlSum = getString(R.string.dsp_reverb_level_fixed, revLvl);
		dspReverbLevel.setSummary(withManualCfgNote(revLvlSum, showManualNote));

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
		if ("0".equals(choVal)) choDescRes = R.string.dsp_chorus_desc_off;
		else if ("2".equals(choVal)) choDescRes = R.string.dsp_chorus_desc_surround;
		else choDescRes = R.string.dsp_chorus_desc_normal;
		dspChorus.setSummary(withManualCfgNote(getString(choDescRes), showManualNote));

		boolean choOn = !"0".equals(choVal);
		dspChorusLevel.setEnabled(choOn);
		String choLvlSum;
		if (!choOn) choLvlSum = getString(R.string.dsp_level_disabled_off);
		else if (choLvl <= 0) choLvlSum = getString(R.string.dsp_chorus_level_auto);
		else choLvlSum = getString(R.string.dsp_chorus_level_fixed, choLvl);
		dspChorusLevel.setSummary(withManualCfgNote(choLvlSum, showManualNote));

		if (!isTimidity) {
			dspDelay.setEnabled(false);
			dspDelay.setSummary(R.string.dsp_extended_timidity_only);
			dspDelayMs.setEnabled(false);
			dspDelayMs.setSummary(R.string.dsp_extended_timidity_only);
		} else {
			dspDelay.setEnabled(true);
			boolean delOn = !"0".equals(delVal);
			String delSum;
			if (!delOn) {
				delSum = getString(R.string.dsp_delay_desc_off);
			} else {
				int idx = dspDelay.findIndexOfValue(delVal);
				CharSequence[] entries = dspDelay.getEntries();
				String label = (idx >= 0 && entries != null && idx < entries.length) ? entries[idx].toString() : delVal;
				delSum = getString(R.string.dsp_delay_desc_side, label);
			}
			dspDelay.setSummary(withManualCfgNote(delSum, showManualNote));
			dspDelayMs.setEnabled(delOn);
			String delMsSum = !delOn
					? getString(R.string.dsp_level_disabled_off)
					: getString(R.string.dsp_delay_ms_active, delMs);
			dspDelayMs.setSummary(withManualCfgNote(delMsSum, showManualNote));
		}

		updateExtendedDspRow(dspExtDelay, isTimidity, R.string.dsp_ext_delay_sum);
		updateExtendedDspRow(dspExtEq, isTimidity, R.string.dsp_ext_eq_sum);
		updateExtendedDspRow(dspExtInsertion, isTimidity, R.string.dsp_ext_insertion_sum);
		updateExtendedDspRow(dspExtTva, isTimidity, R.string.dsp_ext_tva_sum);
	}

	@Override
	public void onResume() {
		super.onResume();
		if (!isAdded()) return;
		syncExtendedDspToggles();
		if (dspFreeverbReturn != null) {
			dspFreeverbReturn.setValue(JNIHandler.freeverbReturn(requireContext()));
		}
		refreshEqSummary();
		refreshNaturalPolishSummary();
		refreshSoxSummary();
		updateDspUi(null, null);
	}

	private void refreshEqSummary() {
		if (playbackEqPref != null && isAdded() && getContext() != null) {
			playbackEqPref.setSummary(EqualizerDialog.summary(getContext()));
		}
	}

	private void refreshNaturalPolishSummary() {
		if (naturalPolishPref != null && isAdded() && getContext() != null) {
			naturalPolishPref.setSummary(SdxLabDialog.summary(getContext()));
		}
	}

	@Override
	public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
	}
}
