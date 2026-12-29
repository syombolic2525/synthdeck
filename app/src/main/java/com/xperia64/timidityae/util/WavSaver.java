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
	private final long soloMask;
	private final long userMuteMask;
	private final Handler handler = new Handler(Looper.getMainLooper());
	private Uri target;
	private java.util.concurrent.atomic.AtomicBoolean currentCompleted;
	private ProgressDialog progress;
	private final Runnable tick = new Runnable() {
		@Override public void run() {
			if (progress == null || !progress.isShowing() || context.isFinishing() || context.isDestroyed()) return;
			progress.setMax(Math.max(1, JNIHandler.maxTime));
			progress.setProgress(Math.max(0, Math.min(Math.max(1, JNIHandler.maxTime), JNIHandler.currTime)));
			handler.postDelayed(this, 250);
		}
	};

	public WavSaver(Activity context, String song, boolean current) {
		this(context, song, current, 0L, 0L);
	}

	public WavSaver(Activity context, String song, boolean current, long soloMask, long userMuteMask) {
		this.context = context;
		this.song = song;
		this.current = current;
		this.soloMask = soloMask;
		this.userMuteMask = userMuteMask;
	}

	public void writeDocument(Uri uri) {
		if (uri == null || context == null || context.isFinishing() || context.isDestroyed()) return;
		if (!current && (song == null || song.isEmpty())) return;
		if (target != null && !target.equals(uri)) {
			final Uri prev = target;
			final java.util.concurrent.atomic.AtomicBoolean prevCompleted = currentCompleted;
			Intent cancelPrev = new Intent(Constants.msrv_rec);
			cancelPrev.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_stop);
			cancelPrev.putExtra(Constants.msrv_outuri, prev.toString());
			AppBroadcast.send(context.getApplicationContext(), cancelPrev);
			if (!SettingsStorage.keepPartialWav) {
				final android.content.Context cleanupCtx = context.getApplicationContext();
				new Thread(() -> {
					JNIHandler.waitForStop();
					if (prevCompleted != null && prevCompleted.get()) return;
					try { DocumentsContract.deleteDocument(cleanupCtx.getContentResolver(), prev); }
					catch (Exception ignored) {}
				}, "wav-cancel-prev").start();
			}
		}
		final java.util.concurrent.atomic.AtomicBoolean exportCompleted = new java.util.concurrent.atomic.AtomicBoolean(false);
		target = uri;
		currentCompleted = exportCompleted;
		handler.removeCallbacks(tick); if (progress != null) { try { if (progress.isShowing()) progress.dismiss(); } catch (IllegalArgumentException ignored) {} progress = null; }
		final android.content.Context appCtx = context.getApplicationContext();
		progress = new ProgressDialog(context);
		progress.setTitle(R.string.export_wav_title);
		progress.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
		progress.setCancelable(false);
		progress.setButton(DialogInterface.BUTTON_NEGATIVE, context.getString(android.R.string.cancel), (dialog, which) -> {
			Intent stop = new Intent(Constants.msrv_rec);
			stop.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_stop);
			stop.putExtra(Constants.msrv_outuri, uri.toString());
			AppBroadcast.send(appCtx, stop);
			target = null;
			currentCompleted = null;
			handler.removeCallbacks(tick);
			if (!SettingsStorage.keepPartialWav) {
				new Thread(() -> {
					JNIHandler.waitForStop();
					if (exportCompleted.get()) return;
					try { DocumentsContract.deleteDocument(appCtx.getContentResolver(), uri); }
					catch (Exception ignored) {}
				}, "wav-cancel").start();
			}
		});
		progress.show();
		Intent request = new Intent(Constants.msrv_rec);
		request.putExtra(Constants.msrv_cmd, current ? Constants.msrv_cmd_write_curr : Constants.msrv_cmd_write_new);
		request.putExtra(Constants.msrv_infile, song);
		request.putExtra(Constants.msrv_outuri, uri.toString());
		if (soloMask != 0L || userMuteMask != 0L) {
			request.putExtra("exportSoloMask", soloMask);
			request.putExtra("exportMuteMask", userMuteMask);
		}
		if (context instanceof com.xperia64.timidityae.TimidityActivity) {
			((com.xperia64.timidityae.TimidityActivity) context).sendServiceCommand(request);
		} else {
			AppBroadcast.send(context, request);
		}
		handler.post(tick);
	}

	public void finishDocument(String uri, boolean failed) {
		if (target == null || !target.toString().equals(uri)) return;
		if (!failed && currentCompleted != null) currentCompleted.set(true);
		target = null;
		currentCompleted = null;
		handler.removeCallbacks(tick);
		if (context == null || context.isDestroyed() || context.isFinishing()) return;
		if (progress != null) { try { if (progress.isShowing()) progress.dismiss(); } catch (IllegalArgumentException ignored) {} progress = null; }
		String message = failed ? context.getString(R.string.wav_error) : context.getString(R.string.export_wav_done);
		Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
	}

	@Override public AlertDialog getAlertDialog() { return progress; }
	@Override public void setLocalFinished(boolean ignored) {}
}
