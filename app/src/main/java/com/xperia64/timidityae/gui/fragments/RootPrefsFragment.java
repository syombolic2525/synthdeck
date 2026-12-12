/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.fragments;

import android.os.Bundle;
import androidx.fragment.app.FragmentTransaction;
import androidx.preference.CheckBoxPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;

import com.xperia64.timidityae.R;
import com.xperia64.timidityae.SettingsActivity;
import com.xperia64.timidityae.BuildConfig;
import com.xperia64.timidityae.gui.dialogs.ReleaseInfoDialogs;
import com.xperia64.timidityae.gui.dialogs.SoxEffectsDialog;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.ObjectSerializer;
import com.xperia64.timidityae.util.SettingsStorage;

import java.io.IOException;
import java.util.ArrayList;

public class RootPrefsFragment extends PreferenceFragmentCompat {
	@SuppressWarnings("unchecked")
	SettingsActivity s;

	private Preference disp;
	private Preference tplus;
	private Preference sox;

	//private CheckBoxPreference reShuffle; // Reshuffle playlist after stopping
	//private CheckBoxPreference nativeMidi; // Use MediaPlayer for MIDI playback
	//private CheckBoxPreference nativeMedia;
	//private CheckBoxPreference unsafeSox;
	//private CheckBoxPreference keepWav; // Keep broken wav files
	//private CheckBoxPreference useDefBack; // Use default back button behavior instead of swapping screens
	//private CheckBoxPreference compressCfg; // Compress config files

	@Override
	public void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		if (!(getActivity() instanceof SettingsActivity)) return;
		s = (SettingsActivity) getActivity();
		// Load the preferences from an XML resource
		addPreferencesFromResource(R.xml.settings_root);
		disp = findPreference("dsKey");
		tplus = findPreference("tplusKey");
		sox = findPreference("soxKey");
		Preference aboutSynthDeck = findPreference("aboutSynthDeck");
		if (aboutSynthDeck != null) {
			aboutSynthDeck.setSummary(getString(R.string.about_synthdeck_sum, BuildConfig.VERSION_NAME));
			aboutSynthDeck.setOnPreferenceClickListener(preference -> {
				ReleaseInfoDialogs.showAbout(requireContext());
				return true;
			});
		}
		Preference releaseNotices = findPreference("releaseNotices");
		if (releaseNotices != null) {
			releaseNotices.setSummary(getString(R.string.release_notices_sum, BuildConfig.VERSION_NAME));
			releaseNotices.setOnPreferenceClickListener(preference -> {
				ReleaseInfoDialogs.showNotices(requireContext());
				return true;
			});
		}
		refreshSoxSummary();

		disp.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
			@Override
			public boolean onPreferenceClick(Preference preference) {
				if (s == null || s.mFragmentManager == null || s.mFragmentManager.isStateSaved()) return true;
				FragmentTransaction mFragmentTransaction = s.mFragmentManager.beginTransaction();
				mFragmentTransaction.replace(R.id.settings_container, new DisplayPrefsFragment());
				mFragmentTransaction.addToBackStack(SettingsActivity.ROOT_PREFS).commit();
				return true;
			}
		});

		tplus.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
			@Override
			public boolean onPreferenceClick(Preference preference) {
				if (s == null || s.mFragmentManager == null || s.mFragmentManager.isStateSaved()) return true;
				FragmentTransaction mFragmentTransaction = s.mFragmentManager.beginTransaction();
				mFragmentTransaction.replace(R.id.settings_container, new TimidityPrefsFragment());
				mFragmentTransaction.addToBackStack(SettingsActivity.ROOT_PREFS).commit();
				return true;
			}
		});

		sox.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
			@Override
			public boolean onPreferenceClick(Preference preference) {
				if (getActivity() != null) {
					final String before = SettingsStorage.soxEffStr == null ? "" : SettingsStorage.soxEffStr;
					new SoxEffectsDialog().create(getActivity(), getActivity().getLayoutInflater(), new Runnable() {
						@Override
						public void run() {
							refreshSoxSummary();
							String after = SettingsStorage.soxEffStr == null ? "" : SettingsStorage.soxEffStr;
							if (!before.equals(after) && s != null) {
								s.needBackendSwitch = true;
							}
						}
					});
				}
				return true;
			}
		});

		CheckBoxPreference nativeMidiPref = findPreference(Constants.sett_native_midi);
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

		CheckBoxPreference nativeMediaPref = findPreference(Constants.sett_native_media);
		if (nativeMediaPref != null) {
			nativeMediaPref.setOnPreferenceChangeListener((preference, newValue) -> {
				SettingsStorage.nativeMedia = Boolean.TRUE.equals(newValue);
				if (s != null) s.needBackendSwitch = true;
				return true;
			});
		}

		CheckBoxPreference unsafeSoxPref = findPreference(Constants.sett_sox_unsafe);
		if (unsafeSoxPref != null) {
			unsafeSoxPref.setOnPreferenceChangeListener((preference, newValue) -> {
				SettingsStorage.unsafeSoxSwitch = Boolean.TRUE.equals(newValue);
				if (s != null) s.needBackendSwitch = true;
				return true;
			});
		}

		if (s.tmpSounds == null) {
			try {
				s.tmpSounds = (ArrayList<String>) ObjectSerializer.deserialize(s.prefs.getString("tplusSoundfonts", ObjectSerializer.serialize(new ArrayList<String>())));
				if (s.tmpSounds != null) {
					for (int i = s.tmpSounds.size() - 1; i >= 0; i--) {
						if (s.tmpSounds.get(i) == null) s.tmpSounds.remove(i);
					}
				}
			} catch (IOException e) {
				e.printStackTrace();
			}
		}

		if (s.tmpSounds == null)
			s.tmpSounds = new ArrayList<>();

		if (s.loadDispSettings && s.mFragmentManager != null && !s.mFragmentManager.isStateSaved()) {
			s.loadDispSettings = false;
			FragmentTransaction mFragmentTransaction = s.mFragmentManager.beginTransaction();
			mFragmentTransaction.replace(R.id.settings_container, new DisplayPrefsFragment());
			mFragmentTransaction.addToBackStack(SettingsActivity.ROOT_PREFS);
			mFragmentTransaction.commit();
		}
	}

	private void refreshSoxSummary() {
		if (sox == null || !isAdded()) return;
		String soxChain = SettingsStorage.soxEffStr == null ? "" : SettingsStorage.soxEffStr.trim();
		sox.setSummary(soxChain.isEmpty() ? getString(R.string.sett_sox_sum) : soxChain);
	}

	@Override
	public void onResume() {
		super.onResume();
		refreshSoxSummary();
	}

	@Override
	public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {

	}
}
