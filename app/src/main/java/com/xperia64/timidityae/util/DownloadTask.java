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

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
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

	private final Context context;
	private PowerManager.WakeLock mWakeLock;
	private ProgressDialog prog;
	private String theUrl = "";
	private String theFilename = "";
	private File targetFile;

	public DownloadTask(Context context) {
		this.context = context;
	}

	@Override
	protected void onPreExecute() {
		super.onPreExecute();
		PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
		mWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, getClass().getName());
		mWakeLock.setReferenceCounted(false);
		mWakeLock.acquire(WAKELOCK_TIMEOUT_MS);

		prog = new ProgressDialog(context);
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

	@Override
	protected void onProgressUpdate(Integer... progress) {
		super.onProgressUpdate(progress);
		if (prog == null || !prog.isShowing()) return;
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
		if (result != null) {
			deletePartialFile();
			Toast.makeText(context, context.getString(R.string.err_download, result), Toast.LENGTH_LONG).show();
		} else if (context instanceof TimidityActivity) {
			((TimidityActivity) context).downloadFinished(theUrl, theFilename);
		}
	}

	@Override
	protected String doInBackground(String... sUrl) {
		if (sUrl == null || sUrl.length < 2) {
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

			int fileLength = connection.getContentLength();
			input = connection.getInputStream();
			File cacheDir = Globals.getExternalCacheDir(context);
			if (cacheDir == null) cacheDir = context.getCacheDir();
			String safeName = (theFilename == null || theFilename.trim().isEmpty()) ? "download.mid" : new File(theFilename).getName();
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
		}
		return null;
	}
}

