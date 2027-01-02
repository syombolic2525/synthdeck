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
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.os.Build;
import android.os.StrictMode;

import com.xperia64.timidityae.util.CacheSweeper;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.SettingsStorage;
import com.xperia64.timidityae.util.SoundfontVault;
import com.xperia64.timidityae.util.ThemeController;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Process-wide setup. The notification channel is created here instead of on
 * the first playback so the media notification never races the service start
 * (audit P4), and the SoundFont descriptor cache is released explicitly when
 * the process goes away.
 */
public class TimidityApplication extends Application {

	/** Set once the native libraries are actually loaded by prewarm(). */
	static volatile boolean timidityLoaded;
	static volatile boolean soxLoaded;

	/**
	 * Process-wide context for the few places that must resolve a preference
	 * without an Activity or Service at hand (the engine selection read by
	 * JNIHandler.init). Always the Application, never a leaked Activity.
	 */
	private static volatile Context appContext;

	/** @return the Application context, or null before onCreate(). */
	public static Context appContext() {
		return appContext;
	}

	@Override
	public void onCreate() {
		super.onCreate();
		appContext = getApplicationContext();
		// Warm the disk-backed state before the first activity frame; see
		// prewarm(). StrictMode is installed afterwards on purpose: a miss
		// only means the old behaviour returns for that one launch.
		prewarm();
		CacheSweeper.sweepAsync(this);
		// Resolve Light / Dark / Follow system before any activity inflates.
		ThemeController.apply(this);
		installDynamicColor();
		installStrictMode();
		createPlaybackChannel(this);
	}

	@Override
	public void onTrimMemory(int level) {
		super.onTrimMemory(level);
		if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
			com.xperia64.timidityae.gui.MidiScoreCache.clear();
		}
	}

	/**
	 * Cold start used to read the disk on the main thread four times: the
	 * settings XML (theme, then the whole settings model), the volume stat
	 * behind getExternalFilesDir(), and one native-library probe per
	 * System.loadLibrary call. All of that runs on a worker here and the
	 * main thread waits for it with a short cap, so the same work no longer
	 * happens inside an activity or fragment frame.
	 */
	private void prewarm() {
		final CountDownLatch warmed = new CountDownLatch(1);
		Thread worker = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					android.content.SharedPreferences prefs =
							SettingsStorage.prefs(TimidityApplication.this);
					// getDefaultSharedPreferences() only starts the load; forcing one
					// read waits for the XML parse here instead of in the first activity.
					prefs.getAll();
					// Second preferences file read by the SoundFont library picker.
					SoundfontVault.getLibraryLabel(TimidityApplication.this);
					// Caches the app-specific external dir (volume stat).
					SettingsStorage.getDefaultDataRoot(TimidityApplication.this);
					// External-volume count used by the SD-card nag.
					SettingsStorage.probeExternalVolumeCount(TimidityApplication.this);
				} catch (Throwable ignored) {
				}
				try {
					System.loadLibrary("timidityplusplus");
					timidityLoaded = true;
				} catch (Throwable ignored) {
				}
				try {
					System.loadLibrary("soxhelper");
					soxLoaded = true;
				} catch (Throwable ignored) {
				}
				warmed.countDown();
			}
		}, "timidity-prewarm");
		worker.start();
		try {
			// Long enough for the native libraries on a cold debug build; the
			// same work would otherwise happen on the activity's thread.
			warmed.await(4000, TimeUnit.MILLISECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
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
		NotificationChannel channel = new NotificationChannel(id, "SynthDeck", NotificationManager.IMPORTANCE_LOW);
		channel.setDescription("SynthDeck Playback Controls");
		channel.enableVibration(false);
		channel.enableLights(false);
		channel.setShowBadge(false);
		nm.createNotificationChannel(channel);
	}
}
