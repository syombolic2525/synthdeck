/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.widget.Toast;

import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.TimidityActivity;

public class WavSaver implements TimidityActivity.SpecialAction {
	private final Activity context;
	private final String song;
	private final boolean current;
	private final Handler handler = new Handler(Looper.getMainLooper());
	private Uri target;
	private ProgressDialog progress;
	private final Runnable tick = new Runnable() {
		@Override public void run() {
			if (progress == null || !progress.isShowing() || context.isFinishing() || context.isDestroyed()) return;
			progress.setMax(Math.max(1, JNIHandler.maxTime));
			progress.setProgress(JNIHandler.currTime);
			handler.postDelayed(this, 250);
		}
	};

	public WavSaver(Activity context, String song, boolean current) {
		this.context = context;
		this.song = song;
		this.current = current;
	}

	public void writeDocument(Uri uri) {
		target = uri;
		progress = new ProgressDialog(context);
		progress.setTitle(R.string.export_wav_title);
		progress.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
		progress.setCancelable(false);
		progress.setButton(DialogInterface.BUTTON_NEGATIVE, context.getString(android.R.string.cancel), (dialog, which) -> {
			Intent stop = new Intent(Constants.msrv_rec);
			stop.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_stop);
			stop.putExtra(Constants.msrv_outuri, uri.toString());
			AppBroadcast.send(context, stop);
			target = null;
			if (!SettingsStorage.keepPartialWav) {
				new Thread(() -> {
					JNIHandler.waitForStop();
					try { DocumentsContract.deleteDocument(context.getContentResolver(), uri); }
					catch (Exception ignored) {}
				}, "wav-cancel").start();
			}
		});
		progress.show();
		Intent request = new Intent(Constants.msrv_rec);
		request.putExtra(Constants.msrv_cmd, current ? Constants.msrv_cmd_write_curr : Constants.msrv_cmd_write_new);
		request.putExtra(Constants.msrv_infile, song);
		request.putExtra(Constants.msrv_outuri, uri.toString());
		AppBroadcast.send(context, request);
		handler.post(tick);
	}

	public void finishDocument(String uri, boolean failed) {
		if (target == null || !target.toString().equals(uri)) return;
		target = null;
		handler.removeCallbacks(tick);
		if (context.isDestroyed() || context.isFinishing()) return;
		if (progress.isShowing()) progress.dismiss();
		String message = failed ? context.getString(R.string.wav_error) : context.getString(R.string.export_wav_done);
		Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
	}

	@Override public AlertDialog getAlertDialog() { return progress; }
	@Override public void setLocalFinished(boolean ignored) {}
}
