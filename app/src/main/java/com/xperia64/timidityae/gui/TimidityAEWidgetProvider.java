/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Point;
import android.os.Build;
import android.view.Display;
import android.view.WindowManager;
import android.widget.RemoteViews;

import com.xperia64.timidityae.MusicService;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.TimidityActivity;
import com.xperia64.timidityae.util.AppBroadcast;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.SettingsStorage;

public class TimidityAEWidgetProvider extends AppWidgetProvider {

	String currTitle = "";
	boolean paused = true;
	boolean art = false;
	boolean setdeath = false;
	static double maxBitmap = -1;

	@Override
	public void onEnabled(Context context) {

		AppWidgetManager mgr = AppWidgetManager.getInstance(context);

		Intent i = new Intent(context, TimidityActivity.class);
		PendingIntent myPI = PendingIntent.getActivity(context, 99, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

		// Get the layout for the App Widget
		RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_layout);

		//attach the click listener for the service start command intent
		views.setOnClickPendingIntent(R.id.widget_container, myPI);

		//define the componenet for self
		ComponentName comp = new ComponentName(context.getPackageName(), TimidityAEWidgetProvider.class.getName());
		//tell the manager to update all instances of the toggle widget with the click listener
		mgr.updateAppWidget(comp, views);
	}

	private boolean hasStateExtra = false;

	public static final String ACTION_WIDGET_STOP = "com.xperia64.timidityae.ACTION_WIDGET_STOP";

	public static boolean shouldBroadcastStop(boolean serviceRunning) {
		return serviceRunning;
	}

	private static PendingIntent createStopPendingIntent(Context context) {
		Intent stopIntent = new Intent(context, TimidityAEWidgetProvider.class)
				.setAction(ACTION_WIDGET_STOP);
		return PendingIntent.getBroadcast(context, 9, stopIntent,
				PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
	}

	@Override
	public void onReceive(Context context, Intent intent) {
		if (intent != null && ACTION_WIDGET_STOP.equals(intent.getAction())) {
			if (shouldBroadcastStop(MusicService.isRunning())) {
				Intent stopCmd = new Intent(Constants.msrv_rec);
				stopCmd.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_stop);
				stopCmd.putExtra(Constants.msrv_hard_stop, true);
				AppBroadcast.send(context, stopCmd);
			} else {
				hasStateExtra = true;
				paused = true;
				currTitle = "";
				art = false;
				setdeath = true;
				AppWidgetManager mgr = AppWidgetManager.getInstance(context);
				int[] ids = mgr.getAppWidgetIds(new ComponentName(context, TimidityAEWidgetProvider.class));
				if (ids != null && ids.length > 0) {
					onUpdate(context, mgr, ids);
				} else {
					SettingsStorage.nukedWidgets = true;
				}
			}
			return;
		}
		if (intent != null && intent.getExtras() != null
				&& intent.hasExtra("com.xperia64.timidityae.timidityaewidgetprovider.title")) {
			hasStateExtra = true;
			paused = intent.getBooleanExtra("com.xperia64.timidityae.timidityaewidgetprovider.paused", true);
			currTitle = intent.getStringExtra("com.xperia64.timidityae.timidityaewidgetprovider.title");
			art = intent.getBooleanExtra("com.xperia64.timidityae.timidityaewidgetprovider.onlyart", false);
			setdeath = intent.getBooleanExtra("com.xperia64.timidityae.timidityaewidgetprovider.death", false);
			if (currTitle == null)
				currTitle = "";
		}
		super.onReceive(context, intent);
	}

	private static final int MAX_WIDGET_ART_PX = 256;

	public static Bitmap scaleDownBitmap(Bitmap photo) {
		if (photo == null || photo.isRecycled()) return null;
		int srcW = photo.getWidth();
		int srcH = photo.getHeight();
		if (srcW <= 0 || srcH <= 0) return null;
		if (srcW <= MAX_WIDGET_ART_PX && srcH <= MAX_WIDGET_ART_PX) {
			return photo;
		}
		float scale = Math.min((float) MAX_WIDGET_ART_PX / srcW, (float) MAX_WIDGET_ART_PX / srcH);
		int w = Math.max(1, Math.round(srcW * scale));
		int h = Math.max(1, Math.round(srcH * scale));
		return Bitmap.createScaledBitmap(photo, w, h, true);
	}

	@Override
	public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
		if (appWidgetIds == null) return;
		Bitmap scaledArt = (!setdeath && Globals.currArt != null) ? scaleDownBitmap(Globals.currArt) : null;
		if (art) {
			for (int appWidgetId : appWidgetIds) {
				RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_layout);
				if (scaledArt != null) {
					views.setImageViewBitmap(R.id.art_widget, scaledArt);
				} else {
					views.setImageViewResource(R.id.art_widget, R.drawable.timidity);
				}
				appWidgetManager.partiallyUpdateAppWidget(appWidgetId, views);
			}
			super.onUpdate(context, appWidgetManager, appWidgetIds);
			return;
		}

		if (!hasStateExtra && com.xperia64.timidityae.JNIHandler.isActive()) {
			paused = com.xperia64.timidityae.JNIHandler.state == com.xperia64.timidityae.JNIHandler.PlaybackState.STATE_PAUSED;
			String path = com.xperia64.timidityae.JNIHandler.currentSongPath;
			if (path != null && !path.isEmpty()) {
				int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
				currTitle = slash >= 0 ? path.substring(slash + 1) : path;
			}
		}
		String shownTitle = (currTitle == null || currTitle.trim().isEmpty())
				? context.getString(R.string.app_name) : currTitle;

		// Perform this loop procedure for each App Widget that belongs to this provider
		for (int appWidgetId : appWidgetIds) {
			//Get the layout for the App Widget and attach an on-click listener
			// to the button
			RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_layout);
			views.setTextViewText(R.id.titley_widget, shownTitle);
			views.setImageViewResource(R.id.notPause_widget, (paused) ? R.drawable.ic_studio_play : R.drawable.ic_studio_pause);
			if (scaledArt != null) {
				views.setImageViewBitmap(R.id.art_widget, scaledArt);
			} else {
				views.setImageViewResource(R.id.art_widget, R.drawable.timidity);
			}

			//retrieve a ref to the manager so we can pass a view update

			Intent configIntent = new Intent(context, TimidityActivity.class);

			PendingIntent configPendingIntent = PendingIntent.getActivity(context, 99, configIntent,
					PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

			views.setOnClickPendingIntent(R.id.widget_container, configPendingIntent);


			views.setOnClickPendingIntent(R.id.notPrev_widget,
					com.xperia64.timidityae.MusicService.createServiceCommandPendingIntent(context, 6, Constants.msrv_cmd_prev, true));
			views.setOnClickPendingIntent(R.id.notPause_widget,
					com.xperia64.timidityae.MusicService.createServiceCommandPendingIntent(context, 7, Constants.msrv_cmd_play_or_pause, true));
			views.setOnClickPendingIntent(R.id.notNext_widget,
					com.xperia64.timidityae.MusicService.createServiceCommandPendingIntent(context, 8, Constants.msrv_cmd_next, true));
			views.setOnClickPendingIntent(R.id.notStop_widget, createStopPendingIntent(context));
			// Tell the AppWidgetManager to perform an upd_widgetate on the current app widget
			appWidgetManager.updateAppWidget(appWidgetId, views);
		}
		if (setdeath)
			SettingsStorage.nukedWidgets = true;
		super.onUpdate(context, appWidgetManager, appWidgetIds);
	}
}
