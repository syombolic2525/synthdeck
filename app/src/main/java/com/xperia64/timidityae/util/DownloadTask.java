/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

import android.app.ProgressDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.os.AsyncTask;
import android.os.PowerManager;
import android.widget.Toast;

import com.xperia64.timidityae.R;
import com.xperia64.timidityae.TimidityActivity;
import com.xperia64.timidityae.TimidityApplication;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

/**
 * Foreground download used for dropping .mid/.sf2 files into the app cache.
 *
 * Rewritten for the audit items in C3:
 *  - the old code branched on startsWith("http") and cast everything else to
 *    HttpsURLConnection even for non-http URLs (ClassCastException at runtime),
 *  - the Cancel button only dismissed the dialog while the download kept running,
 *  - the partial wake lock was only released from onPostExecute, so a cancelled
 *    download leaked it,
 *  - there were no connect/read timeouts.
 */
public class DownloadTask extends AsyncTask<String, Integer, String> {

	private static final int CONNECT_TIMEOUT_MS = 30000;
	private static final int READ_TIMEOUT_MS = 30000;
	private static final long WAKELOCK_TIMEOUT_MS = 10L * 60L * 1000L;

	private final WeakReference<Context> contextRef;
	private PowerManager.WakeLock mWakeLock;
	private ProgressDialog prog;
	private volatile String theUrl = "";
	private volatile String theFilename = "";
	private volatile String savedFilename = "";
	private volatile File targetFile;

	public DownloadTask(Context context) {
		this.contextRef = new WeakReference<>(context);
	}

	private Context context() {
		Context context = contextRef.get();
		return context != null ? context : TimidityApplication.appContext();
	}

	@Override
	protected void onPreExecute() {
		super.onPreExecute();
		Context context = context();
		if (context == null) {
			cancel(true);
			return;
		}
		PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
		if (pm != null) {
			mWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, getClass().getName());
			mWakeLock.setReferenceCounted(false);
			mWakeLock.acquire(WAKELOCK_TIMEOUT_MS);
		}

		Context uiCtx = contextRef.get();
		if (uiCtx instanceof android.app.Activity
				&& !((android.app.Activity) uiCtx).isFinishing()
				&& !((android.app.Activity) uiCtx).isDestroyed()) {
			prog = new ProgressDialog(uiCtx);
			prog.setButton(DialogInterface.BUTTON_NEGATIVE, "Cancel", new DialogInterface.OnClickListener() {
				@Override
				public void onClick(DialogInterface dialog, int which) {
					cancel(true);
				}
			});
			prog.setOnCancelListener(new DialogInterface.OnCancelListener() {
				@Override
				public void onCancel(DialogInterface dialog) {
					cancel(true);
				}
			});
			prog.setTitle("Downloading file...");
			prog.setMessage("Downloading...");
			prog.setCancelable(true);
			prog.show();
		}
	}

	@Override
	protected void onProgressUpdate(Integer... progress) {
		super.onProgressUpdate(progress);
		if (prog == null || !prog.isShowing() || progress == null || progress.length == 0 || progress[0] == null) return;
		prog.setIndeterminate(false);
		prog.setMax(100);
		prog.setProgress(progress[0]);
	}

	private void releaseWakeLock() {
		if (mWakeLock != null && mWakeLock.isHeld()) {
			try {
				mWakeLock.release();
			} catch (RuntimeException ignored) {
			}
		}
		mWakeLock = null;
	}

	private void dismissDialog() {
		if (prog != null) {
			try {
				if (prog.isShowing()) prog.dismiss();
			} catch (RuntimeException ignored) {
			}
			prog = null;
		}
	}

	private void deletePartialFile() {
		if (targetFile != null && targetFile.exists()) {
			//noinspection ResultOfMethodCallIgnored
			targetFile.delete();
		}
	}

	@Override
	protected void onCancelled(String s) {
		releaseWakeLock();
		dismissDialog();
		deletePartialFile();
	}

	@Override
	protected void onCancelled() {
		releaseWakeLock();
		dismissDialog();
		deletePartialFile();
	}

	@Override
	protected void onPostExecute(String result) {
		releaseWakeLock();
		dismissDialog();
		Context context = context();
		if (result != null) {
			deletePartialFile();
			if (context != null) Toast.makeText(context, context.getString(R.string.err_download, result), Toast.LENGTH_LONG).show();
		} else if (context instanceof TimidityActivity) {
			TimidityActivity act = (TimidityActivity) context;
			if (!act.isFinishing() && !act.isDestroyed()) {
				String name = (savedFilename != null && !savedFilename.isEmpty()) ? savedFilename : theFilename;
				act.downloadFinished(theUrl, name);
			}
		}
	}

	@Override
	protected String doInBackground(String... sUrl) {
		if (sUrl == null || sUrl.length < 2 || sUrl[0] == null) {
			return "internal error: missing url or file name";
		}
		theUrl = sUrl[0];
		theFilename = sUrl[1];

		String lower = theUrl.toLowerCase(Locale.US);
		if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
			return "unsupported URL scheme (only http/https)";
		}

		HttpURLConnection connection = null;
		InputStream input = null;
		OutputStream output = null;
		boolean completed = false;
		try {
			URL url = new URL(theUrl);
			connection = (HttpURLConnection) url.openConnection();
			connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
			connection.setReadTimeout(READ_TIMEOUT_MS);
			connection.setInstanceFollowRedirects(true);
			connection.connect();

			int code = connection.getResponseCode();
			if (code != HttpURLConnection.HTTP_OK) {
				return "Server returned HTTP " + code + " " + connection.getResponseMessage();
			}

			long fileLength = connection.getContentLengthLong();
			input = connection.getInputStream();
		Context context = context();
		if (context == null) return "internal error: no context";
			File cacheDir = Globals.getExternalCacheDir(context);
			if (cacheDir == null) cacheDir = context.getCacheDir();
			String safeName = "download.mid";
			if (theFilename != null && !theFilename.trim().isEmpty()) {
				safeName = new File(theFilename.replace('\\', '/')).getName();
			}
			if (safeName == null || safeName.trim().isEmpty() || ".".equals(safeName) || "..".equals(safeName)) {
				safeName = "download.mid";
			}
			savedFilename = safeName;
			targetFile = new File(cacheDir, safeName);
			output = new FileOutputStream(targetFile);

			byte[] data = new byte[8192];
			long total = 0;
			int count;
			while ((count = input.read(data)) != -1) {
				if (isCancelled()) {
					return null;
				}
				total += count;
				if (fileLength > 0) {
					publishProgress((int) (total * 100 / fileLength));
				}
				output.write(data, 0, count);
			}
			output.flush();
			completed = !isCancelled();
		} catch (Exception e) {
			return e.toString();
		} finally {
			try {
				if (output != null) output.close();
			} catch (IOException ignored) {
			}
			try {
				if (input != null) input.close();
			} catch (IOException ignored) {
			}
			if (connection != null) connection.disconnect();
			if (!completed) deletePartialFile();
		}
		return null;
	}
}

