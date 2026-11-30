/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.appcompat.app.AppCompatDelegate;
import androidx.preference.PreferenceManager;

/**
 * Maps the historical "Light / Dark" preference onto Android's night mode so a
 * single Material 3 DayNight theme serves both, and "Follow system" becomes
 * possible. Android 12+ keeps the app in sync with the system setting; older
 * releases simply stay on whatever the user picked.
 */
public final class ThemeController {

	public static final int FOLLOW_SYSTEM = 0;
	public static final int LIGHT = 1;
	public static final int DARK = 2;

	private ThemeController() {
	}

	/** Reads the stored preference without loading the whole settings model. */
	public static int read(Context context) {
		SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
		try {
			return Integer.parseInt(prefs.getString(Constants.sett_theme, "0"));
		} catch (NumberFormatException e) {
			return FOLLOW_SYSTEM;
		}
	}

	/** Applies the stored preference to the process-wide night mode. */
	public static void apply(Context context) {
		apply(read(context));
	}

	public static void apply(int theme) {
		int mode;
		switch (theme) {
			case LIGHT:
				mode = AppCompatDelegate.MODE_NIGHT_NO;
				break;
			case DARK:
				mode = AppCompatDelegate.MODE_NIGHT_YES;
				break;
			default:
				mode = AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
				break;
		}
		if (AppCompatDelegate.getDefaultNightMode() != mode) {
			AppCompatDelegate.setDefaultNightMode(mode);
		}
	}
}
