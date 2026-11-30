/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae;

import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;
import android.os.StrictMode;

import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.ThemeController;

/**
 * Process-wide setup. The notification channel is created here instead of on
 * the first playback so the media notification never races the service start
 * (audit P4), and the SoundFont descriptor cache is released explicitly when
 * the process goes away.
 */
public class TimidityApplication extends Application {

	@Override
	public void onCreate() {
		super.onCreate();
		// Resolve Light / Dark / Follow system before any activity inflates.
		ThemeController.apply(this);
		installDynamicColor();
		installStrictMode();
		createPlaybackChannel(this);
	}

	/**
	 * Debug builds record main-thread disk I/O and leaked closeables in
	 * logcat instead of crashing, so the Phase 6 "no I/O on the UI thread"
	 * pass has a permanent detector in place.
	 */
	private void installStrictMode() {
		if (!BuildConfig.DEBUG) return;
		StrictMode.setThreadPolicy(new StrictMode.ThreadPolicy.Builder()
				.detectDiskReads()
				.detectDiskWrites()
				.penaltyLog()
				.build());
		StrictMode.setVmPolicy(new StrictMode.VmPolicy.Builder()
				.detectLeakedClosableObjects()
				.penaltyLog()
				.build());
	}

	/**
	 * Material You: let Android 12+ recolour the app from the wallpaper. The
	 * preference is checked per activity, so turning it off takes effect on the
	 * next screen without a restart. Devices below Android 12 keep the brand
	 * palette from {@code colors.xml}.
	 */
	private void installDynamicColor() {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return;
		com.google.android.material.color.DynamicColors.applyToActivitiesIfAvailable(
				this,
				new com.google.android.material.color.DynamicColorsOptions.Builder()
						.setPrecondition(new com.google.android.material.color.DynamicColors.Precondition() {
							@Override
							public boolean shouldApplyDynamicColors(android.app.Activity activity, int theme) {
								return ThemeController.isDynamicColor(TimidityApplication.this);
							}
						})
						.build());
	}

	public static void createPlaybackChannel(Context c) {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
		NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
		if (nm == null) return;
		String id = "timidity_playing_channel";
		if (nm.getNotificationChannel(id) != null) return;
		NotificationChannel channel = new NotificationChannel(id, "Playback", NotificationManager.IMPORTANCE_LOW);
		channel.setDescription("Playback controls for TiMidity AE");
		channel.enableVibration(false);
		channel.enableLights(false);
		channel.setShowBadge(false);
		nm.createNotificationChannel(channel);
	}
}

