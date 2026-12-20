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
import android.os.Build;
import android.os.Bundle;
import androidx.preference.ListPreference;
import androidx.preference.Preference;

import com.xperia64.timidityae.R;
import com.xperia64.timidityae.SettingsActivity;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.ObjectSerializer;
import com.xperia64.timidityae.util.PlayerViewPolicy;
import com.xperia64.timidityae.util.SettingsStorage;
import com.xperia64.timidityae.util.ThemeController;

import java.io.IOException;

public class DisplayPrefsFragment extends StudioPreferences {
	SettingsActivity s;
	private ListPreference themePref;

	@Override
	public void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		if (!(getActivity() instanceof SettingsActivity)) return;
		s = (SettingsActivity) getActivity();
		addPreferencesFromResource(R.xml.settings_disp);

		themePref = findPreference("fbTheme");
		if (themePref != null) {
			themePref.setEnabled(true);
			themePref.setOnPreferenceChangeListener((preference, newValue) -> {
				try { SettingsStorage.theme = Integer.parseInt(String.valueOf(newValue)); } catch (NumberFormatException ignored) {}
				if (s != null && s.tmpSoundsDirty && s.tmpSounds != null) {
					try {
						s.prefs.edit().putString("tplusSoundfonts", ObjectSerializer.serialize(s.tmpSounds)).apply();
					} catch (IOException e) {
						e.printStackTrace();
					}
				}
				postRestartSettingsToDisplay();
				return true;
			});
		}

		ListPreference langPref = findPreference("appLanguage");
		if (langPref != null) {
			androidx.core.os.LocaleListCompat cur = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales();
			String curTag = cur.isEmpty() ? "" : cur.toLanguageTags();
			if (curTag.startsWith("ja")) curTag = "ja";
			else if (curTag.startsWith("en")) curTag = "en";
			else if (!curTag.isEmpty()) curTag = "";
			langPref.setValue(curTag);
			langPref.setOnPreferenceChangeListener((preference, newValue) -> {
				String tag = (newValue instanceof String) ? (String) newValue : "";
				androidx.core.os.LocaleListCompat locales = tag.isEmpty()
						? androidx.core.os.LocaleListCompat.getEmptyLocaleList()
						: androidx.core.os.LocaleListCompat.forLanguageTags(tag);
				androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(locales);
				return true;
			});
		}

		ListPreference defaultViewPref = findPreference(Constants.sett_default_player_view);
		if (defaultViewPref != null) {
			String rawDefault = defaultViewPref.getValue();
			int migratedDefault = PlayerViewPolicy.parsePreference(rawDefault);
			String migratedStr = Integer.toString(migratedDefault);
			if (!migratedStr.equals(rawDefault)) {
				defaultViewPref.setValue(migratedStr);
			}
			defaultViewPref.setOnPreferenceChangeListener((preference, newValue) -> {
				SettingsStorage.defaultPlayerView = PlayerViewPolicy.parsePreference(newValue instanceof String ? (String) newValue : null);
				return true;
			});
		}

		Preference dynPref = findPreference(ThemeController.sett_dynamic_color);
		if (dynPref != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
			dynPref.setVisible(false);
		}

		restartOnChange(ThemeController.sett_dynamic_color);
		restartOnChange(ThemeController.sett_amoled);
		restartOnChange(SettingsStorage.PREF_APP_FONT_SCALE);
	}

	private void postRestartSettingsToDisplay() {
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
		p.setOnPreferenceChangeListener((preference, newValue) -> {
			postRestartSettingsToDisplay();
			return true;
		});
	}
}
