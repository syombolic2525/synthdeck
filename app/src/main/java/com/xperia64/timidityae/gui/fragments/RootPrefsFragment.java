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
import androidx.preference.Preference;

import com.xperia64.timidityae.BuildConfig;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.SettingsActivity;
import com.xperia64.timidityae.gui.dialogs.ReleaseInfoDialogs;
import com.xperia64.timidityae.util.ObjectSerializer;

import java.io.IOException;
import java.util.ArrayList;

public class RootPrefsFragment extends StudioPreferences {
	@SuppressWarnings("unchecked")
	SettingsActivity s;

	@Override
	public void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		if (!(getActivity() instanceof SettingsActivity)) return;
		s = (SettingsActivity) getActivity();
		addPreferencesFromResource(R.xml.settings_root);

		bindSection("tplusKey", TimidityPrefsFragment::new);
		bindSection("effectsKey", EffectsPrefsFragment::new);
		bindSection("dsKey", DisplayPrefsFragment::new);
		bindSection("playbackKey", PlaybackPrefsFragment::new);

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

		if (s.tmpSounds == null) {
			try {
				s.tmpSounds = (ArrayList<String>) ObjectSerializer.deserialize(
						s.prefs.getString("tplusSoundfonts", ObjectSerializer.serialize(new ArrayList<String>())));
				if (s.tmpSounds != null) {
					for (int i = s.tmpSounds.size() - 1; i >= 0; i--) {
						if (s.tmpSounds.get(i) == null) s.tmpSounds.remove(i);
					}
				}
			} catch (IOException e) {
				e.printStackTrace();
			}
		}
		if (s.tmpSounds == null) {
			s.tmpSounds = new ArrayList<>();
		}

		if (s.loadDispSettings && s.mFragmentManager != null && !s.mFragmentManager.isStateSaved()) {
			s.loadDispSettings = false;
			FragmentTransaction tx = s.mFragmentManager.beginTransaction();
			tx.replace(R.id.settings_container, new DisplayPrefsFragment());
			tx.addToBackStack(SettingsActivity.ROOT_PREFS);
			tx.commit();
		}
	}

	private void bindSection(String key, java.util.function.Supplier<StudioPreferences> factory) {
		Preference p = findPreference(key);
		if (p == null) return;
		p.setOnPreferenceClickListener(preference -> {
			if (s == null || s.mFragmentManager == null || s.mFragmentManager.isStateSaved()) return true;
			FragmentTransaction tx = s.mFragmentManager.beginTransaction();
			tx.replace(R.id.settings_container, factory.get());
			tx.addToBackStack(SettingsActivity.ROOT_PREFS).commit();
			return true;
		});
	}

	@Override
	public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
	}
}
