/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.util.Log;
import android.widget.Toast;

import androidx.documentfile.provider.DocumentFile;

import com.xperia64.timidityae.R;

import java.lang.ref.WeakReference;
import java.util.Locale;

/**
 * Guides first-run users and creates the recommended {@code SynthDeck/} folder layout
 * ({@code midi/}, {@code soundfonts/}, {@code playlists/}) inside a user-selected SAF tree
 * without requesting All Files Access ({@code MANAGE_EXTERNAL_STORAGE}).
 *
 * <p>Only a READ-only persistable grant is retained after creating the subfolders so the
 * grant never collides with {@link DocumentFileUtils#docFileDevice} (which looks for
 * read+write grants).</p>
 */
public final class SynthDeckFolderSetup {
	private static final String TAG = "SynthDeckSetup";
	private static final String PREFS = "synthdeck_setup";
	private static final String KEY_GUIDE_SHOWN = "onboarding_guide_shown";

	public static final String ROOT_FOLDER_NAME = "SynthDeck";
	public static final String[] SUBFOLDERS = {"midi", "soundfonts", "playlists"};

	public static final int REQ_SETUP_FOLDER = 51237;

	private static Callback pendingCallback;

	public interface Callback {
		void onSetupComplete(Result result);
	}

	public static final class Result {
		public final boolean success;
		public final String label;
		public final int createdCount;
		public final int existingCount;

		public Result(boolean success, String label, int createdCount, int existingCount) {
			this.success = success;
			this.label = label == null ? "" : label;
			this.createdCount = createdCount;
			this.existingCount = existingCount;
		}
	}

	private SynthDeckFolderSetup() {
	}

	private static SharedPreferences prefs(Context c) {
		return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
	}

	public static boolean isGuideShown(Context c) {
		return c != null && prefs(c).getBoolean(KEY_GUIDE_SHOWN, false);
	}

	public static void markGuideShown(Context c) {
		if (c == null) return;
		prefs(c).edit().putBoolean(KEY_GUIDE_SHOWN, true).apply();
	}

	/**
	 * Pure-Java gate deciding whether the first-run setup guide should auto-open.
	 * Existing users upgrading from earlier versions already have {@code wasFirstRun == false},
	 * so they are never interrupted.
	 */
	public static boolean shouldAutoShowGuide(boolean wasFirstRun, boolean alreadyShown,
			boolean isViewIntent, boolean hasMidiFolder, boolean hasSfLibrary) {
		return wasFirstRun && !alreadyShown && !isViewIntent && !hasMidiFolder && !hasSfLibrary;
	}

	/**
	 * Returns {@code false} when the picked folder is already named {@code SynthDeck}
	 * (case-insensitive), {@code true} when a {@code SynthDeck} subfolder should be created
	 * inside it.
	 */
	public static boolean needsWrapperFolder(String pickedFolderName) {
		if (pickedFolderName == null) return true;
		return !ROOT_FOLDER_NAME.equalsIgnoreCase(pickedFolderName.trim());
	}

	/** Formats the human-readable path label shown after folder setup. */
	public static String formatCreatedPathLabel(String pickedLabel, boolean wrapped) {
		String base = pickedLabel == null ? "" : pickedLabel.trim();
		while (base.endsWith("/")) {
			base = base.substring(0, base.length() - 1);
		}
		if (base.isEmpty()) return ROOT_FOLDER_NAME;
		if (!wrapped) return base;
		return base + "/" + ROOT_FOLDER_NAME;
	}

	/** Launches the system SAF folder picker to create or select {@code SynthDeck/}. */
	public static void launchSetupPicker(Activity a, Callback callback) {
		if (a == null || a.isFinishing() || a.isDestroyed()) return;
		pendingCallback = callback;
		Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
		intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
				| Intent.FLAG_GRANT_WRITE_URI_PERMISSION
				| Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
				| Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
		try {
			intent.putExtra("android.provider.extra.INITIAL_URI",
					Uri.parse("content://com.android.externalstorage.documents/root/primary"));
		} catch (Exception ignored) {
		}
		try {
			a.startActivityForResult(intent, REQ_SETUP_FOLDER);
		} catch (Exception e) {
			Log.w(TAG, "No document provider available for folder setup", e);
			Toast.makeText(a, R.string.fb_no_picker, Toast.LENGTH_LONG).show();
			pendingCallback = null;
		}
	}

	public static void clearPendingCallback() {
		pendingCallback = null;
	}

	/**
	 * Call from every hosting Activity's {@code onActivityResult}.
	 *
	 * @return {@code true} when the result belonged to the folder setup picker.
	 */
	public static boolean handleActivityResult(Activity a, int requestCode, int resultCode, Intent data) {
		if (requestCode != REQ_SETUP_FOLDER) return false;
		final Callback cb = pendingCallback;
		pendingCallback = null;
		if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null || a == null) {
			return true;
		}
		final Uri treeUri = data.getData();
		if (!DocumentsContract.isTreeUri(treeUri)) {
			Toast.makeText(a, R.string.setup_folder_failed, Toast.LENGTH_LONG).show();
			return true;
		}
		final Context appCtx = a.getApplicationContext();
		final WeakReference<Activity> activityRef = new WeakReference<>(a);
		final Handler main = new Handler(Looper.getMainLooper());
		new Thread(() -> {
			final Result result = createAndRegister(appCtx, treeUri);
			main.post(() -> {
				Activity host = activityRef.get();
				if (host != null && !host.isFinishing() && !host.isDestroyed()) {
					if (result.success) {
						Toast.makeText(host,
								host.getString(R.string.setup_folder_done, result.label),
								Toast.LENGTH_LONG).show();
					} else {
						Toast.makeText(host, R.string.setup_folder_failed, Toast.LENGTH_LONG).show();
					}
					if (cb != null) cb.onSetupComplete(result);
				}
			});
		}, "synthdeck-folder-setup").start();
		return true;
	}

	private static Result createAndRegister(Context c, Uri treeUri) {
		boolean hadWrite = hasWritePermission(c, treeUri);
		boolean tookWrite = false;
		try {
			// Retain read access and borrow write access only while creating subfolders.
			int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
			try {
				c.getContentResolver().takePersistableUriPermission(treeUri, flags);
				tookWrite = !hadWrite;
			} catch (SecurityException e) {
				Log.w(TAG, "Persistable read+write grant unavailable; trying active intent grant", e);
				try {
					c.getContentResolver().takePersistableUriPermission(
							treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
				} catch (SecurityException ignored) {
				}
			}

			DocumentFile root = DocumentFile.fromTreeUri(c, treeUri);
			if (root == null || !root.isDirectory() || !root.canWrite()) {
				return new Result(false, "", 0, 0);
			}

			String rootName = root.getName();
			if (rootName == null || rootName.trim().isEmpty()) {
				rootName = deriveBaseName(treeUri);
			}
			boolean wrap = needsWrapperFolder(rootName);
			DocumentFile target = root;
			int created = 0;
			int existing = 0;

			if (wrap) {
				DocumentFile collision = findChildIgnoreCase(root, ROOT_FOLDER_NAME);
				if (collision != null) {
					if (!collision.isDirectory()) return new Result(false, "", 0, 0);
					target = collision;
					existing++;
				} else {
					target = root.createDirectory(ROOT_FOLDER_NAME);
					if (target == null || !target.isDirectory()
							|| target.getName() == null
							|| !ROOT_FOLDER_NAME.equalsIgnoreCase(target.getName().trim())) {
						return new Result(false, "", 0, 0);
					}
					created++;
				}
			}

			for (String sub : SUBFOLDERS) {
				DocumentFile collision = findChildIgnoreCase(target, sub);
				if (collision != null) {
					if (!collision.isDirectory()) return new Result(false, "", created, existing);
					existing++;
				} else {
					DocumentFile made = target.createDirectory(sub);
					if (made == null || !made.isDirectory()
							|| made.getName() == null
							|| !sub.equalsIgnoreCase(made.getName().trim())) {
						return new Result(false, "", created, existing);
					}
					created++;
				}
			}

			Uri prevMidiTree = MidiFolderVault.getTreeUri(c);
			String prevMidiLabel = prevMidiTree != null ? MidiFolderVault.getLabel(c) : null;
			boolean midiSaved = MidiFolderVault.saveFolder(c, treeUri);
			boolean sfSaved = midiSaved && SoundfontVault.setLibraryTree(c, treeUri);
			if (!midiSaved || !sfSaved) {
				if (midiSaved && !sfSaved) {
					MidiFolderVault.restoreState(c, prevMidiTree, prevMidiLabel);
				}
				return new Result(false, "", created, existing);
			}

			String label = formatCreatedPathLabel(deriveDisplayLabel(treeUri, rootName), wrap);
			return new Result(true, label, created, existing);
		} catch (RuntimeException e) {
			Log.w(TAG, "Failed to create SynthDeck folder layout", e);
			return new Result(false, "", 0, 0);
		} finally {
			// Release temporary write permission so MidiFolderVault / SoundfontVault stay read-only
			// and never collide with DocumentFileUtils.docFileDevice.
			if (tookWrite && hasWritePermission(c, treeUri)) {
				try {
					c.getContentResolver().releasePersistableUriPermission(
							treeUri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
				} catch (Exception ignored) {
				}
			}
		}
	}

	private static DocumentFile findChildIgnoreCase(DocumentFile parent, String name) {
		if (parent == null || name == null) return null;
		String want = name.toLowerCase(Locale.ROOT);
		DocumentFile[] children;
		try {
			children = parent.listFiles();
		} catch (Exception e) {
			return null;
		}
		if (children == null) return null;
		for (DocumentFile child : children) {
			if (child != null) {
				String childName = child.getName();
				if (childName != null && childName.trim().toLowerCase(Locale.ROOT).equals(want)) {
					return child;
				}
			}
		}
		return null;
	}

	private static boolean hasWritePermission(Context c, Uri uri) {
		try {
			for (UriPermission p : c.getContentResolver().getPersistedUriPermissions()) {
				if (p.isWritePermission() && uri.equals(p.getUri())) return true;
			}
		} catch (Exception ignored) {
		}
		return false;
	}

	private static String deriveBaseName(Uri treeUri) {
		String label = deriveDisplayLabel(treeUri, "");
		int slash = label.lastIndexOf('/');
		return slash >= 0 ? label.substring(slash + 1) : label;
	}

	private static String deriveDisplayLabel(Uri treeUri, String fallback) {
		try {
			String docId = DocumentsContract.getTreeDocumentId(treeUri);
			if (docId != null) {
				int colon = docId.indexOf(':');
				if (colon >= 0) {
					String rel = docId.substring(colon + 1);
					if (!rel.isEmpty()) return rel;
				}
			}
		} catch (Exception ignored) {
		}
		return fallback == null ? ROOT_FOLDER_NAME : fallback;
	}
}
