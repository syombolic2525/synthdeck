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
		createPlaybackChannel(this);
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

