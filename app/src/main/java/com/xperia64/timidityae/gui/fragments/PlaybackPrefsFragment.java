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
import android.os.Environment;
import androidx.preference.EditTextPreference;
import androidx.preference.Preference;
import androidx.preference.TwoStatePreference;

import com.xperia64.timidityae.R;
import com.xperia64.timidityae.SettingsActivity;
import com.xperia64.timidityae.gui.dialogs.FileBrowserDialog;
import com.xperia64.timidityae.synth.OutputLatency;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.MidiFolderVault;
import com.xperia64.timidityae.util.SafPathResolver;
import com.xperia64.timidityae.util.SettingsStorage;

public class PlaybackPrefsFragment extends StudioPreferences {
	private SettingsActivity s;
	private Preference defaultFoldPreference;
	private EditTextPreference manHomeFolder;

	@Override
	public void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		if (!(getActivity() instanceof SettingsActivity)) return;
		s = (SettingsActivity) getActivity();
		addPreferencesFromResource(R.xml.settings_playback);

		TwoStatePreference btAutoPref = findPreference("btLatencyAuto");
		Preference btLatencyPref = findPreference("btLatencyMs");
		if (btAutoPref != null) {
			btAutoPref.setChecked(SettingsStorage.btLatencyAuto);
			btAutoPref.setOnPreferenceChangeListener((preference, newValue) -> {
				SettingsStorage.btLatencyAuto = Boolean.TRUE.equals(newValue);
				OutputLatency.configure(SettingsStorage.btLatencyMs, SettingsStorage.btLatencyForce, !SettingsStorage.btLatencyAuto);
				if (btLatencyPref != null) {
					btLatencyPref.setEnabled(!SettingsStorage.btLatencyAuto || SettingsStorage.btLatencyForce);
				}
				return true;
			});
		}
		if (btLatencyPref != null) {
			btLatencyPref.setEnabled(!SettingsStorage.btLatencyAuto || SettingsStorage.btLatencyForce);
			btLatencyPref.setOnPreferenceChangeListener((preference, newValue) -> {
				if (newValue instanceof Number) {
					SettingsStorage.btLatencyMs = ((Number) newValue).intValue();
					OutputLatency.configure(SettingsStorage.btLatencyMs, SettingsStorage.btLatencyForce, !SettingsStorage.btLatencyAuto);
				}
				return true;
			});
		}
		Preference btForcePref = findPreference("btLatencyForce");
		if (btForcePref != null) {
			btForcePref.setOnPreferenceChangeListener((preference, newValue) -> {
				SettingsStorage.btLatencyForce = Boolean.TRUE.equals(newValue);
				OutputLatency.configure(SettingsStorage.btLatencyMs, SettingsStorage.btLatencyForce, !SettingsStorage.btLatencyAuto);
				if (btLatencyPref != null) {
					btLatencyPref.setEnabled(!SettingsStorage.btLatencyAuto || SettingsStorage.btLatencyForce);
				}
				return true;
			});
		}

		Preference confirmUnsavedMixPref = findPreference(Constants.sett_confirm_unsaved_mix);
		if (confirmUnsavedMixPref != null) {
			confirmUnsavedMixPref.setOnPreferenceChangeListener((preference, newValue) -> {
				SettingsStorage.confirmUnsavedMix = Boolean.TRUE.equals(newValue);
				return true;
			});
		}

		TwoStatePreference nativeMidiPref = findPreference(Constants.sett_native_midi);
		if (nativeMidiPref != null) {
			if (SettingsStorage.onlyNative) {
				nativeMidiPref.setChecked(true);
				nativeMidiPref.setEnabled(false);
			}
			nativeMidiPref.setOnPreferenceChangeListener((preference, newValue) -> {
				boolean useNative = Boolean.TRUE.equals(newValue);
				SettingsStorage.nativeMidi = SettingsStorage.onlyNative || useNative;
				if (s != null) s.needBackendSwitch = true;
				return true;
			});
		}

		defaultFoldPreference = findPreference("defFold");
		manHomeFolder = findPreference("defaultPath");
		if (manHomeFolder != null) {
			manHomeFolder.setOnBindEditTextListener(et -> et.setSingleLine(true));
		}
		final boolean safMode = SafPathResolver.shouldUseSafMode();
		if (safMode) {
			if (manHomeFolder != null) manHomeFolder.setVisible(false);
			if (defaultFoldPreference != null) {
				updateSafFolderSummary();
				defaultFoldPreference.setOnPreferenceClickListener(preference -> {
					MidiFolderVault.launchFolderPicker(s, this::updateSafFolderSummary);
					return true;
				});
			}
		} else if (defaultFoldPreference != null) {
			defaultFoldPreference.setOnPreferenceClickListener(preference -> {
				if (s == null) return false;
				s.tmpItemEdit = manHomeFolder;
				s.tmpItemScreen = getPreferenceScreen();
				new FileBrowserDialog().create(3, null, s, s, s.getLayoutInflater(), true,
						s.prefs.getString("defaultPath", Environment.getExternalStorageDirectory().getAbsolutePath()),
						getResources().getString(R.string.fb_add));
				return true;
			});
		}
	}

	@Override
	public void onResume() {
		super.onResume();
		if (SafPathResolver.shouldUseSafMode()) {
			updateSafFolderSummary();
		}
	}

	private void updateSafFolderSummary() {
		if (defaultFoldPreference == null || !isAdded() || s == null) return;
		if (MidiFolderVault.hasFolder(s)) {
			defaultFoldPreference.setSummary(getString(
					R.string.fb_saf_current_folder,
					MidiFolderVault.getLabel(s)));
		} else {
			defaultFoldPreference.setSummary(R.string.sett_midi_folder_not_set);
		}
	}

	@Override
	public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
	}

	@Override
	public void onDestroyView() {
		if (s != null) {
			s.tmpItemScreen = null;
			s.tmpItemEdit = null;
		}
		super.onDestroyView();
	}

	@Override
	public void onDetach() {
		s = null;
		super.onDetach();
	}
}
