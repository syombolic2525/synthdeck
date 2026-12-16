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

import com.xperia64.timidityae.R;
import com.xperia64.timidityae.TimidityActivity;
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

	@Override
	public void onReceive(Context context, Intent intent) {
		if (intent != null && intent.getExtras() != null) {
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

		// Perform this loop procedure for each App Widget that belongs to this provider
		for (int appWidgetId : appWidgetIds) {
			// Create an Intent to launch ExampleActivity

			//Get the layout for the App Widget and attach an on-click listener
			// to the button
			RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_layout);
			views.setTextViewText(R.id.titley_widget, currTitle);
			views.setImageViewResource(R.id.notPause_widget, (paused) ? R.drawable.ic_media_play : R.drawable.ic_media_pause);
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


			Intent new_intent = new Intent();
			//new_intent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
			new_intent.setPackage(context.getPackageName());
			new_intent.setAction(Constants.msrv_rec);
			new_intent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_prev);
			PendingIntent pendingNotificationIntent = PendingIntent.getBroadcast(context, 6, new_intent,
					PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
			views.setOnClickPendingIntent(R.id.notPrev_widget, pendingNotificationIntent);
			// Play/Pause
			new_intent = new Intent();
			//new_intent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
			new_intent.setPackage(context.getPackageName());
			new_intent.setAction(Constants.msrv_rec);
			new_intent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_play_or_pause);
			pendingNotificationIntent = PendingIntent.getBroadcast(context, 7, new_intent,
					PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
			views.setOnClickPendingIntent(R.id.notPause_widget, pendingNotificationIntent);
			// Next
			new_intent = new Intent();
			//new_intent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
			new_intent.setPackage(context.getPackageName());
			new_intent.setAction(Constants.msrv_rec);
			new_intent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_next);
			pendingNotificationIntent = PendingIntent.getBroadcast(context, 8, new_intent,
					PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
			views.setOnClickPendingIntent(R.id.notNext_widget, pendingNotificationIntent);
			// Stop
			new_intent = new Intent();
			//new_intent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
			new_intent.setPackage(context.getPackageName());
			new_intent.setAction(Constants.msrv_rec);
			new_intent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_stop);
			pendingNotificationIntent = PendingIntent.getBroadcast(context, 9, new_intent,
					PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
			views.setOnClickPendingIntent(R.id.notStop_widget, pendingNotificationIntent);
			// Tell the AppWidgetManager to perform an upd_widgetate on the current app widget
			appWidgetManager.updateAppWidget(appWidgetId, views);
		}
		if (setdeath)
			SettingsStorage.nukedWidgets = true;
		super.onUpdate(context, appWidgetManager, appWidgetIds);
	}
}
