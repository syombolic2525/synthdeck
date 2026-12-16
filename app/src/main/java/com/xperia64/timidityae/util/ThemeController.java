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

	/** Key of the "use Material You colours" switch (Android 12+ only). */
	public static final String sett_dynamic_color = "dynColor";
	/** Key of the pure black (AMOLED) switch. */
	public static final String sett_amoled = "amoledTheme";

	private ThemeController() {
	}

	/** Reads the stored preference without loading the whole settings model. */
	public static int read(Context context) {
		if (context == null) return FOLLOW_SYSTEM;
		SharedPreferences prefs = SettingsStorage.prefs(context);
		if (prefs == null) return FOLLOW_SYSTEM;
		try {
			return Integer.parseInt(prefs.getString(Constants.sett_theme, "0"));
		} catch (ClassCastException e) {
			prefs.edit().remove(Constants.sett_theme).apply();
			return FOLLOW_SYSTEM;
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

	/** Dynamic colour is on unless the user turned it off; only Android 12+ can do it. */
	public static boolean isDynamicColor(Context context) {
		if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) return false;
		return SettingsStorage.prefs(context)
				.getBoolean(sett_dynamic_color, true);
	}

	/** Pure black surfaces instead of the usual dark grey. */
	public static boolean isAmoled(Context context) {
		return SettingsStorage.prefs(context)
				.getBoolean(sett_amoled, false);
	}

	/**
	 * Applies the per-activity half of the theme: the AMOLED overlay has to be
	 * merged into the activity theme before the first view is inflated.
	 */
	public static void applyActivityTheme(android.app.Activity activity) {
		int pref = read(activity);
		apply(pref);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
            activity.getTheme().applyStyle(
                    com.xperia64.timidityae.R.style.ThemeOverlay_TimidityAE_LightNavigationBar, true);
        }
		// Pure black only makes sense on the dark side; a black surface under
		// the light theme would leave dark text on a black background.
		boolean night;
		if (pref == DARK) {
			night = true;
		} else if (pref == LIGHT) {
			night = false;
		} else {
			night = (activity.getResources().getConfiguration().uiMode
					& android.content.res.Configuration.UI_MODE_NIGHT_MASK)
					== android.content.res.Configuration.UI_MODE_NIGHT_YES;
		}
		if (night && isAmoled(activity)) {
			activity.getTheme().applyStyle(com.xperia64.timidityae.R.style.ThemeOverlay_TimidityAE_Amoled, true);
		}
	}
}
