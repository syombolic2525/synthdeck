/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.dialogs;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import androidx.core.content.ContextCompat;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.Log;
import android.widget.Toast;

import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.util.AppBroadcast;
import com.xperia64.timidityae.util.BatchExportPlan;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.DocStage;
import com.xperia64.timidityae.util.WavSaver;
import com.xperia64.timidityae.util.WavWriter;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Batch WAV export from a SAF folder to a SAF folder.
 *
 * The inputs are opened as documents and handed to the engine as
 * {@code fd://N} stand-ins (see DocStage), so a multi-gigabyte collection is
 * never copied. The output document is created in the tree the user picks and
 * written through its descriptor by WavWriter. Rendering runs through the
 * normal MusicService write path, which renders in engine time.
 */
public class BatchExportDialog extends androidx.lifecycle.ViewModel {
	private void pickFolder(int requestCode) {
		Activity activity = owner.get();
		if (activity != null) { try { activity.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), requestCode); } catch (android.content.ActivityNotFoundException e) { toast(activity.getString(R.string.fb_no_picker)); } }
	}

	public static final int REQUEST_INPUT = 4301;
	public static final int REQUEST_OUTPUT = 4302;

	private static final String TAG = "BatchExport";
	private static final int MAX_FILES = 2000;
	private static final int MAX_DEPTH = 8;
	private static final int MAX_FAILURE_DETAILS = 5;

	private static final class Entry {
		final Uri uri;
		final String name;

		Entry(Uri uri, String name) {
			this.uri = uri;
			this.name = name;
		}
	}

	private java.lang.ref.WeakReference<Activity> owner = new java.lang.ref.WeakReference<>(null);
	private android.app.Application app;
	private ProgressDialog scan;
	private AlertDialog selection;
	private boolean[] choices;
	private boolean scanning;
	private int lastProgress;
	private String lastMessage;
	private final Handler ui = new Handler(Looper.getMainLooper());
	private final List<Entry> scanned = new ArrayList<>();
	private final List<Entry> selected = new ArrayList<>();
	private Uri outputTree;
	private Uri outputParent;
	private ProgressDialog progress;
	private volatile boolean cancelled;
	/** Guards against two queues writing to the same staging area at once. */
	private volatile boolean running;
	private volatile String lastRenderError;

	public boolean isRunning() {
		return running;
	}

	public void attach(Activity activity) {
		owner = new java.lang.ref.WeakReference<>(activity);
		app = activity.getApplication();
		if (running && !cancelled) showProgress();
		else if (scanning) showScan();
		else if (choices != null) showSelection();
	}

	public void detach() {
		if (progress != null) dismissQuietly(progress);
		if (scan != null) dismissQuietly(scan);
		if (selection != null) dismissQuietly(selection);
		progress = scan = null;
		selection = null;
		owner.clear();
	}

	@Override
	protected void onCleared() {
		cancelled = true;
		detach();
		// The queue worker cancels only its own URI, including during activity teardown.
		super.onCleared();
	}

	public void start() {
		if (running || scanning) return;
		pickFolder(REQUEST_INPUT);
	}

	public boolean onActivityResult(int requestCode, int resultCode, Intent data) {
		if (requestCode == REQUEST_INPUT) {
			if (running || scanning) return true;
			if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
				Uri tree = data.getData();
				try {
					app.getContentResolver().takePersistableUriPermission(tree,
							Intent.FLAG_GRANT_READ_URI_PERMISSION);
				} catch (Exception e) {
					Log.w(TAG, "read grant not persisted for " + tree, e);
				}
				scanTree(tree);
			}
			return true;
		}
		if (requestCode == REQUEST_OUTPUT) {
			if (running) return true;
			if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
				outputTree = data.getData();
				try {
					app.getContentResolver().takePersistableUriPermission(outputTree,
							Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
				} catch (Exception e) {
					Log.w(TAG, "write grant not persisted for " + outputTree, e);
				}
				// createDocument() wants the document inside the tree, not the
				// tree URI itself; the provider rejects the latter as invalid.
				try {
					outputParent = DocumentsContract.buildDocumentUriUsingTree(outputTree,
							DocumentsContract.getTreeDocumentId(outputTree));
				} catch (Exception e) {
					Log.w(TAG, "Invalid output tree URI: " + outputTree, e);
					return true;
				}
				if (outputParent == null) return true;
				startQueue();
			}
			return true;
		}
		return false;
	}

	private void scanTree(final Uri tree) {
		Activity activity = owner.get();
		if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
		scanning = true;
		showScan();
		new Thread(new Runnable() {
			@Override
			public void run() {
				final List<Entry> found = new ArrayList<>();
				try {
					collect(app.getContentResolver(), tree,
							DocumentsContract.getTreeDocumentId(tree), 0, found);
				} catch (Exception e) {
					Log.w(TAG, "Scan failed", e);
				}
				Collections.sort(found, new Comparator<Entry>() {
					@Override
					public int compare(Entry a, Entry b) {
						return a.name.toLowerCase(Locale.US).compareTo(b.name.toLowerCase(Locale.US));
					}
				});
				ui.post(new Runnable() {
					@Override
					public void run() {
						scanning = false;
						if (scan != null) dismissQuietly(scan);
						scan = null;
						scanned.clear();
						scanned.addAll(found);
						if (found.isEmpty()) {
							toast(app.getString(R.string.batch_export_empty));
						} else {
							choices = new boolean[found.size()];
							java.util.Arrays.fill(choices, true);
							showSelection();
						}
					}
				});
			}
		}, "batch-scan").start();
	}

	private void collect(ContentResolver r, Uri tree, String docId, int depth, List<Entry> out) {
		if (depth > MAX_DEPTH || out.size() >= MAX_FILES) return;
		Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
		Cursor c = null;
		try {
			c = r.query(children, new String[]{
					DocumentsContract.Document.COLUMN_DOCUMENT_ID,
					DocumentsContract.Document.COLUMN_DISPLAY_NAME,
					DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null);
			if (c == null) return;
			while (c.moveToNext()) {
				if (out.size() >= MAX_FILES) return;
				String id = c.getString(0);
				String name = c.getString(1);
				String mime = c.getString(2);
				if (id == null) continue;
				if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
					collect(r, tree, id, depth + 1, out);
				} else if (name != null && BatchExportPlan.isExportable(name)) {
					out.add(new Entry(DocumentsContract.buildDocumentUriUsingTree(tree, id), name));
				}
			}
		} catch (Exception e) {
			Log.w(TAG, "Scan failed at depth " + depth, e);
		} finally {
			if (c != null) c.close();
		}
	}

	private void showScan() {
		Activity activity = owner.get();
		if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
		if (scan != null) dismissQuietly(scan);
		scan = new ProgressDialog(activity);
		scan.setMessage(activity.getString(R.string.batch_export_scanning));
		scan.setCancelable(false);
		scan.show();
	}

	private void showSelection() {
		Activity activity = owner.get();
		if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
		final boolean[] state = choices;
		if (state == null || state.length != scanned.size() || scanned.isEmpty()) return;
		if (selection != null) dismissQuietly(selection);
		String[] names = new String[scanned.size()];
		for (int i = 0; i < scanned.size(); i++) {
			names[i] = scanned.get(i).name;
		}
		final AlertDialog dialog = new AlertDialog.Builder(activity)
				.setTitle(activity.getString(R.string.batch_export_select_title))
				.setMultiChoiceItems(names, state, new DialogInterface.OnMultiChoiceClickListener() {
					@Override
					public void onClick(DialogInterface d, int which, boolean isChecked) {
						state[which] = isChecked;
					}
				})
				.setPositiveButton(activity.getString(R.string.batch_export_start),
						new DialogInterface.OnClickListener() {
							@Override
							public void onClick(DialogInterface d, int which) {
								choices = null;
								selected.clear();
								for (int i = 0; i < state.length; i++) {
									if (state[i]) selected.add(scanned.get(i));
								}
								if (selected.isEmpty()) {
									toast(activity.getString(R.string.batch_export_none_selected));
									return;
								}
								pickFolder(REQUEST_OUTPUT);
							}
						})
				.setNegativeButton(android.R.string.cancel, (d, which) -> choices = null)
				.setOnCancelListener(d -> choices = null)
				.create();
		selection = dialog;
		dialog.show();
	}

	private void startQueue() {
		if (running || selected.isEmpty()) return;
		running = true;
		cancelled = false;
		Activity activity = owner.get();
		if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
			running = false;
			return;
		}
		lastProgress = 0;
		lastMessage = app.getString(R.string.batch_export_preparing);
		showProgress();
		final List<Entry> queueSnapshot = new ArrayList<>(selected);
		new Thread(new Runnable() {
			@Override
			public void run() {
				runQueue(queueSnapshot);
			}
		}, "batch-export").start();
	}
	private void showProgress() {
		Activity activity = owner.get();
		if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
		if (progress != null) dismissQuietly(progress);
		progress = new ProgressDialog(activity);
		progress.setTitle(activity.getString(R.string.batch_export_title));
		progress.setMessage(lastMessage);
		progress.setMax(selected.size() * 100);
		progress.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
		progress.setCancelable(false);
		progress.setButton(DialogInterface.BUTTON_NEGATIVE,
				activity.getString(R.string.batch_export_cancel),
				new DialogInterface.OnClickListener() {
					@Override
					public void onClick(DialogInterface d, int which) {
						cancelled = true;
					}
				});
		progress.show();
		progress.setProgress(lastProgress);
	}

	private static void recordFailure(List<String> failures, String name, String reason) {
		if (failures.size() < MAX_FAILURE_DETAILS) {
			String safeName = (name == null || name.isEmpty()) ? "?" : name;
			String safeReason = (reason == null || reason.isEmpty()) ? "failed" : reason;
			failures.add(safeName + ": " + safeReason);
		} else if (failures.size() == MAX_FAILURE_DETAILS) {
			failures.add("...");
		}
	}

	private void runQueue(final List<Entry> queue) {
		int ok = 0;
		final List<String> failures = new ArrayList<>();
		try {
		final List<String> names = new ArrayList<>(queue.size());
		for (Entry e : queue) names.add(e.name);
		final List<String> wavNames = BatchExportPlan.wavNamesFor(names, listExistingNames(outputParent));
		for (int i = 0; i < queue.size(); i++) {
			if (cancelled) break;
			final Entry e = queue.get(i);
			final int index = i;
			ui.post(new Runnable() {
				@Override
				public void run() {
					lastProgress = index * 100;
					lastMessage = app.getString(R.string.batch_export_rendering, index + 1, queue.size(), e.name);
					if (progress == null) return;
					progress.setProgress(lastProgress);
					progress.setMessage(lastMessage);
				}
			});
			String staged = DocStage.stage(app, e.uri);
			if (staged == null) {
				Log.w(TAG, "Could not stage " + e.uri);
				recordFailure(failures, e.name, "staging failed");
				continue;
			}
			if (!new File(staged).exists()) {
				// A token that vanished between staging and use would make the
				// engine play nothing; stage the document once more.
				DocStage.release(e.uri);
				staged = DocStage.stage(app, e.uri);
				if (staged == null || !new File(staged).exists()) {
					Log.w(TAG, "Staged token missing for " + e.name);
					recordFailure(failures, e.name, "staged file missing");
					if (staged != null) DocStage.release(e.uri);
					continue;
				}
			}
			if (cancelled) {
				DocStage.release(e.uri);
				break;
			}
			Log.i(TAG, "staged " + e.name + " -> " + staged
					+ " (exists=" + new File(staged).exists() + ")");
			Uri doc = null;
			String createError = null;
			try {
				doc = DocumentsContract.createDocument(app.getContentResolver(),
						outputParent, "audio/wav", wavNames.get(index));
			} catch (Exception ex) {
				Log.w(TAG, "Could not create " + wavNames.get(index), ex);
				createError = ex.getMessage();
			}
			if (doc == null) {
				recordFailure(failures, e.name,
						createError != null && !createError.isEmpty() ? createError : "could not create output file");
				DocStage.release(e.uri);
				continue;
			}
			lastRenderError = null;
			boolean done = renderOne(staged, doc, index);
			if (done) {
				// A provider can lag or deny read-back. Don't delete a successful write
				// or stop unrelated playback because verification was inconclusive.
				if (checkOutput(doc)) ok++;
				else {
					Log.w(TAG, "Could not verify completed export for " + e.name);
					recordFailure(failures, e.name, "output verification failed");
				}
			} else {
				if (!cancelled) {
					recordFailure(failures, e.name,
							lastRenderError != null ? lastRenderError : "render failed");
				}
				// A late callback or a failed probe must not erase a populated document.
				if (!WavSaver.hasDocumentContent(app, doc)) {
					try {
						DocumentsContract.deleteDocument(app.getContentResolver(), doc);
					} catch (Exception ignored) {}
				}
			}
			DocStage.release(e.uri);
		}
		} finally {
		DocStage.releaseAll();

		final int exported = ok;
		final boolean wasCancelled = cancelled;
		final String failureDetails = failures.isEmpty()
				? null
				: android.text.TextUtils.join("\n", failures);
		ui.post(new Runnable() {
			@Override
			public void run() {
				running = false;
				if (progress != null) dismissQuietly(progress);
				progress = null;
				String msg = wasCancelled
						? (exported > 0
							? app.getString(R.string.batch_export_cancelled_partial, exported, queue.size())
							: app.getString(R.string.batch_export_cancelled))
						: app.getString(R.string.batch_export_done, exported, queue.size());
				if (failureDetails != null) {
					msg = msg + "\n" + app.getString(R.string.batch_export_failed_details, failureDetails);
				}
				toast(msg);
			}
		});
		}
	}

	private boolean sendWrite(String staged, Uri doc) {
		Intent intent = new Intent();
		intent.setAction(Constants.msrv_rec);
		intent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_write_new);
		intent.putExtra(Constants.msrv_infile, staged);
		intent.putExtra(Constants.msrv_outuri, doc.toString());
		return dispatchWrite(ui::post, () -> {
			if (cancelled) return;
			Activity activity = owner.get();
			if (activity instanceof com.xperia64.timidityae.TimidityActivity) {
				((com.xperia64.timidityae.TimidityActivity) activity).sendServiceCommand(intent);
			} else {
				AppBroadcast.send(app, intent);
			}
		}, 2000L);
	}

	/** The UI and timeout race to claim the command. Only a dispatched job can finish. */
	static boolean dispatchWrite(java.util.concurrent.Executor ui, Runnable send, long timeoutMs) {
		java.util.concurrent.CountDownLatch dispatched = new java.util.concurrent.CountDownLatch(1);
		java.util.concurrent.atomic.AtomicBoolean pending = new java.util.concurrent.atomic.AtomicBoolean(true);
		ui.execute(() -> {
			if (!pending.getAndSet(false)) return;
			try {
				send.run();
			} finally {
				dispatched.countDown();
			}
		});
		try {
			if (dispatched.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)) return true;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		// If the UI has already taken the command, its result still belongs to this job.
		return !pending.getAndSet(false);
	}

	private void sendCancelWrite(Uri doc) {
		Intent intent = new Intent();
		intent.setAction(Constants.msrv_rec);
		intent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_stop);
		intent.putExtra(Constants.msrv_outuri, doc.toString());
		AppBroadcast.send(app, intent);
	}

	private boolean renderOne(String staged, Uri doc, int index) {
		// MusicService stops prior playback when it accepts the write command.
		if (cancelled) return false;
		final String expectedOutUri = doc.toString();
		final java.util.concurrent.CountDownLatch finishedLatch = new java.util.concurrent.CountDownLatch(1);
		final boolean[] exportHadError = { false };
		final BroadcastReceiver doneReceiver = new BroadcastReceiver() {
			@Override
			public void onReceive(Context context, Intent intent) {
				if (intent == null) return;
				if (intent.getIntExtra(Constants.ta_cmd, -1) != Constants.ta_cmd_special_notification_finished) return;
				String outUri = intent.getStringExtra(Constants.msrv_outuri);
				if (outUri == null || !outUri.equals(expectedOutUri)) return;
				exportHadError[0] = intent.getBooleanExtra("exportError", false);
				finishedLatch.countDown();
			}
		};
		Context appCtx = app;
		ContextCompat.registerReceiver(appCtx, doneReceiver, new IntentFilter(Constants.ta_rec), ContextCompat.RECEIVER_NOT_EXPORTED);
		try {
			Log.i(TAG, "render request for " + staged + " (exists=" + new File(staged).exists() + ")");
			if (!sendWrite(staged, doc)) {
				Log.w(TAG, "Write command expired before dispatch");
				lastRenderError = "write dispatch timed out";
				return false;
			}
			long deadline = android.os.SystemClock.elapsedRealtime() + 600000L;
			while (true) {
				try {
					if (finishedLatch.await(100, java.util.concurrent.TimeUnit.MILLISECONDS)) break;
				} catch (InterruptedException e) {
					cancelled = true;
					Thread.currentThread().interrupt();
				}
				if (cancelled || android.os.SystemClock.elapsedRealtime() > deadline) {
					if (!cancelled) {
						Log.w(TAG, "Render timed out for " + staged);
						lastRenderError = "render timed out";
					}
					sendCancelWrite(doc);
					JNIHandler.waitForStop();
					return false;
				}
				final int max = JNIHandler.maxTime;
				final int curr = JNIHandler.currTime;
				final int sub = max > 0 ? Math.min(99, (int) (curr * 100L / max)) : 0;
				ui.post(new Runnable() {
					@Override
					public void run() {
						lastProgress = index * 100 + sub;
						if (progress != null) progress.setProgress(lastProgress);
					}
				});
			}
			JNIHandler.waitForStop();
			Log.i(TAG, "render finished for " + staged + " err=" + exportHadError[0]);
			boolean okRender = !exportHadError[0] && JNIHandler.state != JNIHandler.PlaybackState.STATE_ERROR;
			if (!okRender) {
				lastRenderError = exportHadError[0] ? "export error" : "engine error";
			}
			return okRender;
		} finally {
			try {
				appCtx.unregisterReceiver(doneReceiver);
			} catch (Exception ignored) {
			}
		}
	}

	private java.util.Set<String> listExistingNames(Uri parentDoc) {
		java.util.Set<String> names = new java.util.HashSet<>();
		if (parentDoc == null || outputTree == null) return names;
		Cursor c = null;
		try {
			Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(
					outputTree, DocumentsContract.getDocumentId(parentDoc));
			c = app.getContentResolver().query(children,
					new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null);
			if (c != null) {
				while (c.moveToNext()) {
					String n = c.getString(0);
					if (n != null && !n.isEmpty()) names.add(n);
				}
			}
		} catch (Exception ignored) {
		} finally {
			if (c != null) c.close();
		}
		return names;
	}

	/** @return true when the exported WAV document contains a valid header and payload. */
	private boolean checkOutput(Uri doc) {
		try (java.io.InputStream in = app.getContentResolver().openInputStream(doc)) {
			return WavWriter.hasExportedFrame(in);
		} catch (Exception e) {
			Log.w(TAG, "Cannot verify exported WAV", e);
			return false;
		}
	}

	private void toast(final String msg) {
		final Context appCtx = app;
		ui.post(new Runnable() {
			@Override
			public void run() {
				Toast.makeText(appCtx, msg, Toast.LENGTH_LONG).show();
			}
		});
	}

	private void dismissQuietly(android.app.Dialog d) {
		try {
			d.dismiss();
		} catch (Exception ignored) {
		}
	}
}
