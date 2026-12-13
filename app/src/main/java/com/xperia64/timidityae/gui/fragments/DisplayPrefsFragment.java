/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.fragments;

import android.content.Intent;
import android.content.UriPermission;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import androidx.annotation.RequiresApi;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;

import com.xperia64.timidityae.R;
import com.xperia64.timidityae.SettingsActivity;
import com.xperia64.timidityae.gui.dialogs.FileBrowserDialog;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.ObjectSerializer;
import com.xperia64.timidityae.util.PlayerViewPolicy;
import com.xperia64.timidityae.util.SettingsStorage;

import java.io.IOException;
import java.util.List;

public class DisplayPrefsFragment extends PreferenceFragmentCompat {
	SettingsActivity s;

	private ListPreference themePref; // Theme selection
	//private CheckBoxPreference hiddenFold; // Show hidden files or folders
	//private CheckBoxPreference showVids; // Show video files in the file browser
	private Preference defaultFoldPreference; // Browse for the default folder
	private EditTextPreference manHomeFolder; // Enter the default folder manually


	// API 14+
	//private CheckBoxPreference fplist; // Reorderable playlists

	// API 21+
	private Preference lolPref; // Select external storage to write to
	//private CheckBoxPreference lolNag; // Notify user about external storage

	@Override
	public void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		if (!(getActivity() instanceof SettingsActivity)) return;
		s = (SettingsActivity) getActivity();
		// Load the preferences from an XML resource
		addPreferencesFromResource(R.xml.settings_disp);

		themePref = (ListPreference) findPreference("fbTheme");
		//hiddenFold = (CheckBoxPreference) findPreference("hiddenSwitch");
		//showVids = (CheckBoxPreference) findPreference("videoSwitch");
		//fplist = (CheckBoxPreference) findPreference("fpSwitch");
		defaultFoldPreference = findPreference("defFold");
		manHomeFolder = (EditTextPreference) findPreference("defaultPath");
		if (manHomeFolder != null) {
			manHomeFolder.setOnBindEditTextListener(et -> et.setSingleLine(true));
		}
		lolPref = findPreference("lolWrite");
		//lolNag = (CheckBoxPreference) findPreference("shouldLolNag");

		themePref.setEnabled(true);
		ListPreference langPref = (ListPreference) findPreference("appLanguage");
		if (langPref != null) {
			androidx.core.os.LocaleListCompat cur = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales();
			String curTag = cur.isEmpty() ? "" : cur.toLanguageTags();
			if (curTag.startsWith("ja")) curTag = "ja";
			else if (curTag.startsWith("en")) curTag = "en";
			else if (!curTag.isEmpty()) curTag = "";
			langPref.setValue(curTag);
			langPref.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
				@Override
				public boolean onPreferenceChange(Preference preference, Object newValue) {
					String tag = (newValue instanceof String) ? (String) newValue : "";
					androidx.core.os.LocaleListCompat locales = tag.isEmpty()
							? androidx.core.os.LocaleListCompat.getEmptyLocaleList()
							: androidx.core.os.LocaleListCompat.forLanguageTags(tag);
					androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(locales);
					return true;
				}
			});
		}
		ListPreference defaultViewPref = (ListPreference) findPreference(Constants.sett_default_player_view);
		if (defaultViewPref != null) {
			String rawDefault = defaultViewPref.getValue();
			int migratedDefault = PlayerViewPolicy.parsePreference(rawDefault);
			String migratedStr = Integer.toString(migratedDefault);
			if (!migratedStr.equals(rawDefault)) {
				defaultViewPref.setValue(migratedStr);
			}
			defaultViewPref.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
				@Override
				public boolean onPreferenceChange(Preference preference, Object newValue) {
					SettingsStorage.defaultPlayerView = PlayerViewPolicy.parsePreference((String) newValue);
					return true;
				}
			});
		}
		Preference dynPref = findPreference(com.xperia64.timidityae.util.ThemeController.sett_dynamic_color);
		if (dynPref != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
			dynPref.setVisible(false);
		}

		if (lolPref != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
			lolPref.setVisible(false);
		}
		if (lolPref != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
			lolPref.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
				public boolean onPreferenceClick(Preference preference) {
					// Only release the previous external-storage tree grant; never revoke
					// SoundFont Vault or Batch Export persisted URI grants.
					if (com.xperia64.timidityae.util.DocumentFileUtils.docFileDevice != null) {
						try {
							s.getContentResolver().releasePersistableUriPermission(
									com.xperia64.timidityae.util.DocumentFileUtils.docFileDevice,
									Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
						} catch (SecurityException ignored) {
						}
					}
					Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
					try { s.startActivityForResult(intent, 42); } catch (android.content.ActivityNotFoundException ignored) {}
					return true;
				}
			});
		}

		themePref.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, Object newValue) {
				try { SettingsStorage.theme = Integer.parseInt(String.valueOf(newValue)); } catch (NumberFormatException ignored) {}
				if (s.tmpSounds != null) {
					try {
						s.prefs.edit().putString("tplusSoundfonts", ObjectSerializer.serialize(s.tmpSounds)).apply();
					} catch (IOException e) {
						e.printStackTrace();
					}
				}
				postRestartSettingsToDisplay();
				return true;
			}
		});

		restartOnChange(com.xperia64.timidityae.util.ThemeController.sett_dynamic_color);
		restartOnChange(com.xperia64.timidityae.util.ThemeController.sett_amoled);
		restartOnChange(SettingsStorage.PREF_APP_FONT_SCALE);

		Preference btLatencyPref = findPreference("btLatencyMs");
		if (btLatencyPref != null) {
			btLatencyPref.setOnPreferenceChangeListener((preference, newValue) -> {
				if (newValue instanceof Number) {
					SettingsStorage.btLatencyMs = ((Number) newValue).intValue();
					com.xperia64.timidityae.synth.OutputLatency.configure(SettingsStorage.btLatencyMs, SettingsStorage.btLatencyForce);
				}
				return true;
			});
		}
		Preference btForcePref = findPreference("btLatencyForce");
		if (btForcePref != null) {
			btForcePref.setOnPreferenceChangeListener((preference, newValue) -> {
				SettingsStorage.btLatencyForce = Boolean.TRUE.equals(newValue);
				com.xperia64.timidityae.synth.OutputLatency.configure(SettingsStorage.btLatencyMs, SettingsStorage.btLatencyForce);
				return true;
			});
		}

		final boolean safMode = com.xperia64.timidityae.util.SafPathResolver.shouldUseSafMode();
		if (safMode) {
			if (manHomeFolder != null) {
				manHomeFolder.setVisible(false);
			}
			if (defaultFoldPreference != null) {
				updateSafFolderSummary();
				defaultFoldPreference.setOnPreferenceClickListener(preference -> {
					com.xperia64.timidityae.util.MidiFolderVault.launchFolderPicker(s, this::updateSafFolderSummary);
					return true;
				});
			}
		} else if (defaultFoldPreference != null) {
			defaultFoldPreference.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
				public boolean onPreferenceClick(Preference preference) {
					s.tmpItemEdit = manHomeFolder;
					s.tmpItemScreen = getPreferenceScreen();
					new FileBrowserDialog().create(3, null, s, s, s.getLayoutInflater(), true, s.prefs.getString("defaultPath", Environment.getExternalStorageDirectory().getAbsolutePath()), getResources().getString(R.string.fb_add));
					return true;
				}
			});
		}
	}

	private void updateSafFolderSummary() {
		if (defaultFoldPreference == null || !isAdded() || s == null) return;
		if (com.xperia64.timidityae.util.MidiFolderVault.hasFolder(s)) {
			defaultFoldPreference.setSummary(getString(
					R.string.fb_saf_current_folder,
					com.xperia64.timidityae.util.MidiFolderVault.getLabel(s)));
		} else {
			defaultFoldPreference.setSummary(R.string.sett_midi_folder_not_set);
		}
	}

	private void postRestartSettingsToDisplay() {
		// Defer until after Preference persists the new value when onPreferenceChange returns true.
		new android.os.Handler(android.os.Looper.getMainLooper()).post(this::restartSettingsToDisplay);
	}

	private void restartSettingsToDisplay() {
		if (!isAdded() || s == null || s.isFinishing() || s.isDestroyed()) return;
		Intent intent = new Intent(s, SettingsActivity.class);
		intent.putExtra("returnToDisp", true);
		intent.putExtra("needRestart", s.needRestart);
		intent.putExtra("needUpdateSf", s.needUpdateSf);
		intent.addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT);
		s.forwardPendingSettings(intent);
		startActivity(intent);
		s.finish();
	}

	@Override
	public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {

	}

	private void restartOnChange(String key) {
		Preference p = findPreference(key);
		if (p == null) return;
		p.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, Object newValue) {
				postRestartSettingsToDisplay();
				return true;
			}
		});
	}
}
