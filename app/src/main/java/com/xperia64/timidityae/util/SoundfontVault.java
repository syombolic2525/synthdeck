/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.app.Activity;
import android.widget.Toast;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import androidx.documentfile.provider.DocumentFile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Bridges the user's own SoundFont library into the native TiMidity++ engine.
 *
 * <p>The primary way this app is used is "point me at my SoundFont folder";
 * those folders routinely hold multi-gigabyte SF2 files that must never be
 * copied into app storage and must keep working across reboots and app
 * restarts.</p>
 *
 * <p>Everything therefore goes through one of three routes:</p>
 * <ol>
 *   <li><b>Direct path</b> - the file is already readable by this process
 *       (app-specific folders, Android 9 and older, or the optional
 *       MANAGE_EXTERNAL_STORAGE opt-in). The engine opens it directly.</li>
 *   <li><b>SAF document</b> - the file lives behind a persisted tree grant.
 *       We keep a {@link ParcelFileDescriptor} open and expose the descriptor
 *       as {@code /proc/self/fd/N} through an app-private symlink that keeps
 *       the original file extension, so the engine can open and seek it in
 *       place without copying.</li>
 *   <li><b>Copy</b> - only used when the provider hands out a non-seekable
 *       pipe (cloud/zip providers). Local folders never hit this path.</li>
 * </ol>
 */
public final class SoundfontVault {

	private static final String TAG = "SfVault";
	private static final String PREFS = "sf_vault";
	private static final String KEY_TREE = "library_tree";
	private static final String KEY_TREE_LABEL = "library_tree_label";
	private static final String LEGACY_SDCARD_ALIAS = File.separator + "sdcard";
	private static final String[] WALK_PROJECTION = {
			DocumentsContract.Document.COLUMN_DOCUMENT_ID,
			DocumentsContract.Document.COLUMN_DISPLAY_NAME,
			DocumentsContract.Document.COLUMN_MIME_TYPE,
			DocumentsContract.Document.COLUMN_SIZE,
			DocumentsContract.Document.COLUMN_LAST_MODIFIED
	};

	/** Extensions shown in the SoundFont picker UI (excludes raw .pat files). */
	public static final String[] SUPPORTED_EXT = {"sf2", "sf3", "sfz", "dls", "cfg"};

	private static final Map<String, ParcelFileDescriptor> openFds = new HashMap<>();
	/**
	 * Descriptors retired by a re-stage. They stay open until the process ends
	 * on purpose: a stand-in file written for an earlier stage may still be on
	 * disk (the staged config, a copy made before the rename) and closing the
	 * old descriptor would turn it into a dangling "fd://N" that the engine
	 * reads as an empty SoundFont instead of failing loudly.
	 */
	private static final List<ParcelFileDescriptor> retiredFds = new ArrayList<>();

	private static final class MaterializedEntry {
		final File file;
		final long size;
		final long lastModified;
		final boolean isDirect;

		MaterializedEntry(File file, long size, long lastModified, boolean isDirect) {
			this.file = file;
			this.size = size;
			this.lastModified = lastModified;
			this.isDirect = isDirect;
		}
	}

	private static final Map<String, MaterializedEntry> materialized = new HashMap<>();

	/**
	 * Number of entries the last {@link #resolveAll} had to drop, and the last
	 * name it dropped. Silently writing a config without them is how the old
	 * build "lost" a whole SoundFont library, so the UI gets a chance to say
	 * something instead.
	 */
	private static volatile int lastSkippedCount;
	private static volatile String lastSkippedName;

	/** @return how many entries were dropped by the most recent resolveAll(). */
	public static int getLastSkippedCount() {
		return lastSkippedCount;
	}

	/** @return the name of the last dropped entry, or null. */
	public static String getLastSkippedName() {
		return lastSkippedName;
	}

	private SoundfontVault() {
	}

	private static SharedPreferences prefs(Context c) {
		return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
	}

	// ------------------------------------------------------------------
	// Library folder bookmark
	// ------------------------------------------------------------------

	/** @return the persisted library tree URI, or null when nothing was picked. */
	public static Uri getLibraryTree(Context c) {
		String s = prefs(c).getString(KEY_TREE, null);
		if (s == null || s.length() == 0) return null;
		Uri uri = Uri.parse(s);
		if (!hasReadPermission(c, uri)) {
			Log.w(TAG, "Library tree grant is gone: " + uri);
			return null;
		}
		return uri;
	}

	public static String getLibraryLabel(Context c) {
		return prefs(c).getString(KEY_TREE_LABEL, null);
	}

	public static boolean hasLibrary(Context c) {
		return getLibraryTree(c) != null;
	}

	/** Persists the tree grant. Returns false when the grant could not be kept. */
	public static boolean setLibraryTree(Context c, Uri tree) {
		if (c == null || tree == null || !DocumentsContract.isTreeUri(tree)) return false;
		try {
			c.getContentResolver().takePersistableUriPermission(tree,
					Intent.FLAG_GRANT_READ_URI_PERMISSION);
		} catch (SecurityException e) {
			Log.w(TAG, "takePersistableUriPermission failed", e);
		}
		if (!hasReadPermission(c, tree)) return false;
		String label = null;
		try {
			DocumentFile df = DocumentFile.fromTreeUri(c, tree);
			if (df != null) label = df.getName();
		} catch (Exception ignored) {
		}
		prefs(c).edit().putString(KEY_TREE, tree.toString())
				.putString(KEY_TREE_LABEL, label).apply();
		clearStagedCaches();
		return hasReadPermission(c, tree);
	}

	public static void clearLibraryTree(Context c) {
		Uri old = getLibraryTree(c);
		prefs(c).edit().remove(KEY_TREE).remove(KEY_TREE_LABEL).apply();
		if (old != null && !old.equals(MidiFolderVault.getTreeUri(c))
				&& !old.equals(DocumentFileUtils.docFileDevice)) {
			try {
				c.getContentResolver().releasePersistableUriPermission(old,
						Intent.FLAG_GRANT_READ_URI_PERMISSION);
			} catch (Exception ignored) {
			}
		}
		clearStagedCaches();
	}

	// ------------------------------------------------------------------
	// Folder & single-file picker plumbing
	// ------------------------------------------------------------------

	public static final int REQ_PICK_TREE = 51234;
	public static final int REQ_PICK_FILE = 51236;
	private static Runnable pendingPickerCallback;
	private static FilePickerCallback pendingFileCallback;

	public interface FilePickerCallback {
		void onFilesPicked(List<Uri> uris);
	}

	/** Launches the system SAF document picker for one or more SoundFont files. */
	public static void launchFilePicker(Activity a, FilePickerCallback callback) {
		if (a == null || a.isFinishing() || a.isDestroyed()) return;
		pendingFileCallback = callback;
		Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
		i.addCategory(Intent.CATEGORY_OPENABLE);
		i.setType("*/*");
		i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
		i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
				| Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
		try {
			a.startActivityForResult(i, REQ_PICK_FILE);
		} catch (Exception e) {
			Log.w(TAG, "No document picker available for SoundFont files", e);
			Toast.makeText(a, com.xperia64.timidityae.R.string.fb_no_picker, Toast.LENGTH_LONG).show();
			pendingFileCallback = null;
		}
	}

	/** Asks the user for their SoundFont folder; the grant survives reboots. */
	public static void launchLibraryPicker(Activity a, Runnable onDone) {
		pendingPickerCallback = onDone;
		Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
		i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
				| Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
				| Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
		// Open where the user last picked, else at primary storage, instead of
		// whatever "Recent" happens to show. Re-picking a library is common
		// enough that making the user re-navigate from scratch every time is
		// just friction.
		String last = prefs(a).getString(KEY_TREE, null);
		try {
			if (last != null) {
				i.putExtra("android.provider.extra.INITIAL_URI", Uri.parse(last));
			} else {
				i.putExtra("android.provider.extra.INITIAL_URI",
						Uri.parse("content://com.android.externalstorage.documents/root/primary"));
			}
		} catch (Exception ignored) {
		}
		try {
			a.startActivityForResult(i, REQ_PICK_TREE);
		} catch (Exception e) {
			Log.w(TAG, "No document provider available", e);
			Toast.makeText(a, com.xperia64.timidityae.R.string.sf_vault_no_picker, Toast.LENGTH_LONG).show();
			pendingPickerCallback = null;
		}
	}

	/**
	 * Call this first from every Activity's onActivityResult.
	 *
	 * @return true when the result belonged to the library picker.
	 */
	public static boolean handleActivityResult(Activity a, int requestCode, int resultCode, Intent data) {
		if (requestCode == REQ_PICK_FILE) {
			FilePickerCallback cb = pendingFileCallback;
			pendingFileCallback = null;
			if (resultCode == Activity.RESULT_OK && data != null) {
				ArrayList<Uri> picked = new ArrayList<>();
				if (data.getClipData() != null) {
					int count = data.getClipData().getItemCount();
					for (int idx = 0; idx < count; idx++) {
						Uri u = data.getClipData().getItemAt(idx).getUri();
						if (u != null) picked.add(u);
					}
				} else if (data.getData() != null) {
					picked.add(data.getData());
				}
				for (Uri u : picked) {
					try {
						a.getContentResolver().takePersistableUriPermission(
								u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
					} catch (SecurityException e) {
						Log.w(TAG, "takePersistableUriPermission failed for SoundFont file: " + u, e);
					}
				}
				if (!picked.isEmpty() && cb != null) {
					cb.onFilesPicked(picked);
				}
			}
			return true;
		}
		if (requestCode != REQ_PICK_TREE) return false;
		Runnable cb = pendingPickerCallback;
		pendingPickerCallback = null;
		if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
			boolean ok = setLibraryTree(a, data.getData());
			Toast.makeText(a, ok ? com.xperia64.timidityae.R.string.sf_vault_saved : com.xperia64.timidityae.R.string.sf_vault_grant_failed,
					Toast.LENGTH_LONG).show();
			if (ok && cb != null) cb.run();
		}
		return true;
	}

	public static boolean hasReadPermission(Context c, Uri uri) {
		try {
			for (android.content.UriPermission p : c.getContentResolver().getPersistedUriPermissions()) {
				if (p.isReadPermission() && p.getUri().equals(uri)) return true;
			}
		} catch (Exception e) {
			Log.w(TAG, "getPersistedUriPermissions failed", e);
		}
		// A fresh grant in this session counts as well.
		try {
			c.getContentResolver().openFileDescriptor(uri, "r").close();
			return true;
		} catch (Exception e) {
			return false;
		}
	}

	// ------------------------------------------------------------------
	// Library enumeration
	// ------------------------------------------------------------------

	public static final class Entry {
		public final String uri;
		public final String relativePath;
		public final String name;
		public final long size;
		/** Presets (SF2/SF3) or %font bank directives (.cfg); UNKNOWN if not read. */
		public final int presets;

		Entry(String uri, String relativePath, String name, long size) {
			this(uri, relativePath, name, size, SoundfontInfo.UNKNOWN);
		}

		Entry(String uri, String relativePath, String name, long size, int presets) {
			this.uri = uri;
			this.relativePath = relativePath;
			this.name = name;
			this.size = size;
			this.presets = presets;
		}

		@Override
		public String toString() {
			return relativePath;
		}
	}

	public static boolean isSupportedName(String name) {
		if (name == null) return false;
		String lower = name.toLowerCase(Locale.US);
		for (String ext : SUPPORTED_EXT) {
			if (lower.endsWith("." + ext)) return true;
		}
		return false;
	}

	/**
	 * Walks the bookmarked library. Depth and entry count are bounded so a
	 * huge (or maliciously deep) tree cannot stall the UI thread; callers are
	 * expected to run this off the main thread.
	 */
	public static List<Entry> listLibrary(Context c) {
		ArrayList<Entry> out = listLibraryInternal(c, true, MAX_DEPTH, MAX_ENTRIES);
		describe(c, out);
		return out;
	}

	/** Fast library listing without per-file header inspection (for cached catalog scans). */
	public static List<Entry> listLibraryFast(Context c) {
		return listLibraryInternal(c, true, MAX_DEPTH, MAX_ENTRIES);
	}

	private static List<Entry> listLibraryForStaging(Context c) {
		return listLibraryInternal(c, false, MAX_RESOLVE_DEPTH, MAX_RESOLVE_ENTRIES);
	}

	/** Returns absolute paths of currently materialized cache files for safe sweeping. */
	static synchronized Set<String> getActiveCachePaths() {
		Set<String> out = new HashSet<>();
		for (MaterializedEntry entry : materialized.values()) {
			if (entry != null && entry.file != null) {
				out.add(entry.file.getAbsolutePath());
			}
		}
		return out;
	}

	private static ArrayList<Entry> listLibraryInternal(Context c, boolean supportedOnly, int maxDepth, int maxEntries) {
		ArrayList<Entry> out = new ArrayList<>();
		Uri tree = getLibraryTree(c);
		if (tree == null) return out;
		String rootDocId = null;
		try {
			rootDocId = DocumentsContract.getTreeDocumentId(tree);
		} catch (Exception e) {
			Log.w(TAG, "Cannot resolve library tree document ID", e);
		}
		if (rootDocId != null && !rootDocId.isEmpty()) {
			walk(c, tree, rootDocId, "", 0, maxDepth, maxEntries, supportedOnly, out);
			return out;
		}
		DocumentFile root;
		try {
			root = DocumentFile.fromTreeUri(c, tree);
		} catch (Exception e) {
			Log.w(TAG, "Cannot open library tree", e);
			return out;
		}
		if (root == null) return out;
		walkDocumentFile(root, "", 0, maxDepth, maxEntries, supportedOnly, out);
		return out;
	}

	/**
	 * Fills in preset counts for the first few dozen SoundFonts. Reading a
	 * header is cheap, but a library can hold thousands of files and this runs
	 * while the user waits for the picker, so the work is bounded.
	 */
	private static void describe(Context c, List<Entry> entries) {
		int budget = 80;
		for (int i = 0; i < entries.size() && budget > 0; i++) {
			Entry e = entries.get(i);
			int presets = countPresets(c, e);
			if (presets == SoundfontInfo.UNKNOWN) continue;
			entries.set(i, new Entry(e.uri, e.relativePath, e.name, e.size, presets));
			budget--;
		}
	}

	private static int countPresets(Context c, Entry e) {
		if (e.size <= 0) return SoundfontInfo.UNKNOWN;
		String lower = e.name.toLowerCase(Locale.US);
		boolean sf2 = lower.endsWith(".sf2") || lower.endsWith(".sf3");
		boolean cfg = lower.endsWith(".cfg");
		if (!sf2 && !cfg) return SoundfontInfo.UNKNOWN;
		if (cfg && e.size > 4L * 1024 * 1024) return SoundfontInfo.UNKNOWN;
		InputStream in = null;
		ParcelFileDescriptor pfd = null;
		try {
			if (sf2) {
				// A seekable descriptor turns the multi-hundred-megabyte sdta
				// skip into one lseek instead of a read of the whole chunk.
				pfd = c.getContentResolver().openFileDescriptor(Uri.parse(e.uri), "r");
				if (pfd == null) return SoundfontInfo.UNKNOWN;
				in = new FileInputStream(pfd.getFileDescriptor());
			} else {
				in = c.getContentResolver().openInputStream(Uri.parse(e.uri));
			}
			if (in == null) return SoundfontInfo.UNKNOWN;
			if (sf2) return SoundfontInfo.countSf2Presets(in);
			byte[] data = readUpTo(in, (int) Math.min(e.size, 4L * 1024 * 1024));
			return SoundfontInfo.countCfgFonts(data, data.length);
		} catch (Exception ex) {
			return SoundfontInfo.UNKNOWN;
		} finally {
			if (in != null) try {
				in.close();
			} catch (IOException ignored) {
			}
			if (pfd != null) try {
				pfd.close();
			} catch (IOException ignored) {
			}
		}
	}

	private static byte[] readUpTo(InputStream in, int cap) throws IOException {
		byte[] buf = new byte[Math.max(cap, 64)];
		int done = 0;
		while (done < cap) {
			int n = in.read(buf, done, cap - done);
			if (n <= 0) break;
			done += n;
		}
		byte[] out = new byte[done];
		System.arraycopy(buf, 0, out, 0, done);
		return out;
	}

	private static final int MAX_DEPTH = 6;
	private static final int MAX_ENTRIES = 4000;
	private static final int MAX_RESOLVE_DEPTH = 12;
	private static final int MAX_RESOLVE_ENTRIES = 20000;

	private static boolean isIgnoredForStaging(String name) {
		if (name == null) return true;
		String lower = name.toLowerCase(Locale.US);
		return lower.endsWith(".mid") || lower.endsWith(".midi") || lower.endsWith(".kar")
				|| lower.endsWith(".rmi") || lower.endsWith(".smf")
				|| lower.endsWith(".mp3") || lower.endsWith(".flac") || lower.endsWith(".m4a")
				|| lower.endsWith(".aac") || lower.endsWith(".opus")
				|| lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png")
				|| lower.endsWith(".gif") || lower.endsWith(".webp") || lower.endsWith(".bmp")
				|| lower.endsWith(".txt") || lower.endsWith(".md") || lower.endsWith(".pdf")
				|| lower.endsWith(".zip") || lower.endsWith(".7z") || lower.endsWith(".rar");
	}

	private static void walk(Context c, Uri treeUri, String parentDocId, String prefix,
			int depth, int maxDepth, int maxEntries, boolean supportedOnly, List<Entry> out) {
		if (depth > maxDepth || out.size() >= maxEntries) return;
		ArrayList<String[]> subDirs = new ArrayList<>();
		ArrayList<Entry> localEntries = new ArrayList<>();
		boolean queryOk = false;
		try {
			Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
			try (Cursor cursor = c.getContentResolver().query(childrenUri, WALK_PROJECTION, null, null, null)) {
				android.os.Bundle extras = cursor != null ? cursor.getExtras() : null;
				if (cursor != null && (extras == null || extras.getString(DocumentsContract.EXTRA_ERROR) == null)) {
					int remaining = maxEntries - out.size();
					while (cursor.moveToNext()) {
						if (localEntries.size() >= remaining) break;
						String childId = cursor.getString(0);
						String name = cursor.getString(1);
						String mime = cursor.getString(2);
						long size = cursor.isNull(3) ? 0L : cursor.getLong(3);
						// cursor column 4 is COLUMN_LAST_MODIFIED
						if (childId == null || name == null || name.isEmpty()) continue;
						String rel = prefix.isEmpty() ? name : prefix + "/" + name;
						if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
							subDirs.add(new String[]{childId, rel});
						} else if (supportedOnly ? isSupportedName(name) : !isIgnoredForStaging(name)) {
							Uri childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId);
							localEntries.add(new Entry(childUri.toString(), rel, name, size));
						}
					}
					queryOk = true;
				}
			}
		} catch (Exception e) {
			Log.w(TAG, "Fast library walk failed for " + parentDocId + ", falling back to DocumentFile", e);
			queryOk = false;
		}
		if (queryOk) {
			out.addAll(localEntries);
			for (String[] sub : subDirs) {
				if (out.size() >= maxEntries) return;
				walk(c, treeUri, sub[0], sub[1], depth + 1, maxDepth, maxEntries, supportedOnly, out);
			}
			return;
		}
		DocumentFile dir = resolveDocumentFile(c, treeUri, prefix);
		if (dir != null) {
			walkDocumentFile(dir, prefix, depth, maxDepth, maxEntries, supportedOnly, out);
		}
	}

	private static DocumentFile resolveDocumentFile(Context c, Uri treeUri, String prefix) {
		try {
			DocumentFile df = DocumentFile.fromTreeUri(c, treeUri);
			if (df == null || prefix == null || prefix.isEmpty()) return df;
			for (String seg : prefix.split("/")) {
				if (seg.isEmpty()) continue;
				df = df.findFile(seg);
				if (df == null) return null;
			}
			return df;
		} catch (Exception e) {
			return null;
		}
	}

	private static void walkDocumentFile(DocumentFile dir, String prefix, int depth, int maxDepth, int maxEntries,
			boolean supportedOnly, List<Entry> out) {
		if (depth > maxDepth || out.size() >= maxEntries) return;
		DocumentFile[] children;
		try {
			children = dir.listFiles();
		} catch (Exception e) {
			return;
		}
		if (children == null) return;
		for (DocumentFile f : children) {
			if (f == null) continue;
			if (out.size() >= maxEntries) return;
			String name = f.getName();
			if (name == null) continue;
			String rel = prefix.isEmpty() ? name : prefix + "/" + name;
			if (f.isDirectory()) {
				walkDocumentFile(f, rel, depth + 1, maxDepth, maxEntries, supportedOnly, out);
			} else if (supportedOnly ? isSupportedName(name) : !isIgnoredForStaging(name)) {
				long len;
				try {
					len = f.length();
				} catch (Exception e) {
					len = 0;
				}
				out.add(new Entry(f.getUri().toString(), rel, name, len));
			}
		}
	}

	// ------------------------------------------------------------------
	// Path resolution for the engine
	// ------------------------------------------------------------------

	/**
	 * Resolves every stored soundfont entry to a path the native engine can
	 * open. Unresolvable entries are returned as {@code null} so the caller
	 * can skip them instead of writing a broken directive.
	 */
	public static ArrayList<String> resolveAll(Context c, List<String> stored) {
		ArrayList<String> out = new ArrayList<>();
		int skipped = 0;
		String skippedName = null;
		if (stored == null) return out;
		@SuppressWarnings("unchecked")
		List<Entry>[] libCache = new List[1];
		for (String s : stored) {
			if (s == null) continue;
			String trimmed = s.trim();
			if (trimmed.startsWith("#")) {
				out.add(trimmed);
				continue;
			}
			String resolved;
			try {
				resolved = enginePathFor(c, trimmed, libCache);
			} catch (Exception e) {
				Log.w(TAG, "Cannot resolve soundfont " + trimmed, e);
				resolved = null;
			}
			if (resolved == null) {
				Log.w(TAG, "Skipping unresolvable soundfont: " + trimmed);
				skipped++;
				skippedName = prettyName(c, trimmed);
				continue;
			}
			out.add(resolved);
		}
		lastSkippedCount = skipped;
		lastSkippedName = skippedName;
		return out;
	}

	private static List<Entry> getCachedResolveLib(Context c, List<Entry>[] libCache) {
		if (libCache[0] == null) {
			libCache[0] = listLibraryForStaging(c);
		}
		return libCache[0];
	}

	/** Turns a stored entry (URI or path) into something the engine can open. */
	public static String enginePathFor(Context c, String stored) {
		@SuppressWarnings("unchecked")
		List<Entry>[] libCache = new List[1];
		return enginePathFor(c, stored, libCache);
	}

	private static String enginePathFor(Context c, String stored, List<Entry>[] libCache) {
		if (stored == null || stored.isEmpty()) return null;
		if (stored.startsWith("content://")) {
			if (isCfgName(prettyName(c, stored))) {
				String staged = stageCfgWithLazyLibrary(c, stored, libCache);
				if (staged != null) return staged;
			}
			return materialize(c, Uri.parse(stored));
		}
		if (stored.startsWith("/")) {
			File direct = new File(stored);
			if (direct.canRead()) {
				if (isCfgName(stored) && !isInCfgStagingDir(c, direct)) {
					String staged = stageCfgWithLazyLibrary(c, stored, libCache);
					if (staged != null) return staged;
				}
				return isSafeForCfg(stored) ? stored : linkDirectFile(c, direct);
			}
            // Prefer an exact persisted Android document grant before trying moved files.
            Uri exact = SafPathResolver.toDocumentUri(c, stored);
            if (exact != null) return enginePathFor(c, exact.toString(), libCache);
        }
        Entry moved = matchRegisteredFile(stored, getCachedResolveLib(c, libCache));
        return moved == null ? null : enginePathFor(c, moved.uri, libCache);
    }

    /** A retry via the library must never silently pick the first same-named file. */
    static Entry matchRegisteredFile(String ref, List<Entry> entries) {
        String path = ref.replace('\\', '/');
        String name = path.substring(path.lastIndexOf('/') + 1);
        Entry candidate = null;
        int best = 0;
        boolean ambiguous = false;
        for (Entry entry : entries) {
            if (!entry.name.equalsIgnoreCase(name)) continue;
            String rel = entry.relativePath;
            int score = (path.equals(rel) || path.endsWith("/" + rel)) ? 4 + rel.length() :
                    (path.equalsIgnoreCase(rel) || path.toLowerCase(Locale.ROOT).endsWith("/" + rel.toLowerCase(Locale.ROOT))) ?
                            3 : entry.name.equals(name) ? 2 : 1;
            if (score > best) {
                best = score;
                candidate = entry;
                ambiguous = false;
            } else if (score == best && !entry.uri.equals(candidate.uri)) {
                ambiguous = true;
            }
        }
        return ambiguous ? null : candidate;
    }

    /** Resolve access without opening the synth, copying large files, or rewriting preferences. */
    public static String readableReference(Context context, String stored, List<Entry> library) {
        if (stored == null || stored.isEmpty()) return null;
        try {
            if (stored.startsWith("content://")) {
                Uri doc = Uri.parse(stored);
                try (ParcelFileDescriptor fd = context.getContentResolver().openFileDescriptor(doc, "r")) {
                    return fd != null ? stored : null;
                }
            }
            File file = new File(stored);
            if (file.isFile() && file.canRead()) return stored;
            Uri exact = SafPathResolver.toDocumentUri(context, stored);
            if (exact != null) return exact.toString();
            Entry moved = matchRegisteredFile(stored, library);
            return moved == null ? null : moved.uri;
        } catch (Exception unavailable) {
            return null;
        }
    }

    /**
     * Resolve file byte length for either a direct file path or a SAF {@code content://} URI,
     * falling back through library metadata, {@link DocumentFile}, {@link OpenableColumns#SIZE},
     * and {@link ParcelFileDescriptor#getStatSize()}.
     */
    public static long resolveByteSize(Context context, String ref, String readableRef, List<Entry> library) {
        if (library != null && !library.isEmpty()) {
            for (Entry entry : library) {
                if (entry == null || entry.uri == null || entry.size <= 0) continue;
                if (entry.uri.equals(readableRef) || entry.uri.equals(ref)) {
                    return entry.size;
                }
            }
            if (ref != null && !ref.startsWith("content://")) {
                Entry matched = matchRegisteredFile(ref, library);
                if (matched != null && matched.size > 0) {
                    return matched.size;
                }
            }
        }
        String fileCandidate = (readableRef != null && !readableRef.startsWith("content://")) ? readableRef
                : (ref != null && !ref.startsWith("content://") ? ref : null);
        if (fileCandidate != null && !fileCandidate.isEmpty()) {
            File f = new File(fileCandidate);
            if (f.isFile()) {
                long len = f.length();
                if (len > 0) return len;
            }
        }
        if (context == null) return -1L;
        String uriCandidate = (readableRef != null && readableRef.startsWith("content://")) ? readableRef
                : (ref != null && ref.startsWith("content://") ? ref : null);
        if (uriCandidate == null) return -1L;
        return queryContentSize(context, Uri.parse(uriCandidate));
    }

    private static long queryContentSize(Context context, Uri uri) {
        if (context == null || uri == null) return -1L;
        try {
            DocumentFile doc = DocumentFile.fromSingleUri(context, uri);
            if (doc != null) {
                long len = doc.length();
                if (len > 0) return len;
            }
        } catch (Exception ignored) {
        }
        try (Cursor cursor = context.getContentResolver().query(
                uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                long len = cursor.getLong(0);
                if (len > 0) return len;
            }
        } catch (Exception ignored) {
        }
        try (ParcelFileDescriptor fd = context.getContentResolver().openFileDescriptor(uri, "r")) {
            if (fd != null) {
                long stat = fd.getStatSize();
                if (stat > 0) return stat;
            }
        } catch (Exception ignored) {
        }
        return -1L;
    }

	static File stagedRoot(Context c, File cfg) {
		try {
			File vault = new File(c.getFilesDir(), "sf-cfg").getCanonicalFile();
			File dir = cfg.getCanonicalFile().getParentFile();
			while (dir != null && !vault.equals(dir.getParentFile())) dir = dir.getParentFile();
			return dir;
		} catch (IOException e) {
			return null;
		}
	}

	private static boolean isInCfgStagingDir(Context c, File f) {
		try {
			String cfgRoot = new File(c.getFilesDir(), "sf-cfg").getCanonicalPath() + File.separator;
			return f.getCanonicalPath().startsWith(cfgRoot);
		} catch (IOException e) {
			return false;
		}
	}

	private static synchronized String linkDirectFile(Context c, File direct) {
		String ext = extensionOf(direct.getName()).replaceAll("[^a-z0-9]", "");
		if (ext.length() > 16) ext = ext.substring(0, 16);
		File dir = linkDir(c);
		File link = new File(dir, sha1(direct.getAbsolutePath()) + (ext.isEmpty() ? "" : "." + ext));
		String target = direct.getAbsolutePath();
		String linkPath = link.getAbsolutePath();
		try {
			if (target.equals(Os.readlink(linkPath))) return linkPath;
		} catch (ErrnoException | RuntimeException ignored) {
		}
		File tmp = null;
		try {
			tmp = File.createTempFile(".link-", ".tmp", dir);
			String tmpPath = tmp.getAbsolutePath();
			Os.remove(tmpPath);
			Os.symlink(target, tmpPath);
			Os.rename(tmpPath, linkPath);
			return linkPath;
		} catch (IOException | ErrnoException | RuntimeException e) {
			Log.w(TAG, "Cannot symlink direct file " + direct, e);
			return null;
		} finally {
			if (tmp != null) tmp.delete();
		}
	}

	private static File linkDir(Context c) {
		File dir = new File(c.getFilesDir(), "sf-links");
		if (!dir.isDirectory() && !dir.mkdirs()) {
			Log.w(TAG, "Cannot create " + dir);
		}
		return dir;
	}

	private static String sha1(String s) {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-1");
			byte[] d = md.digest(s.getBytes("UTF-8"));
			StringBuilder sb = new StringBuilder(d.length * 2);
			for (byte b : d) sb.append(String.format(Locale.US, "%02x", b));
			return sb.toString();
		} catch (Exception e) {
			return Integer.toHexString(s.hashCode());
		}
	}

	/**
	 * Returns a stable, ASCII-only path for a SAF document. The path is a
	 * symlink onto {@code /proc/self/fd/N}, which the engine opens and seeks
	 * exactly like a normal file; the original document stays where it is.
	 */
	/**
	 * Returns a stable, ASCII-only stand-in path the engine can open for a
	 * SAF document: a tiny file whose content is {@code fd://N}. The native
	 * file layer dups that descriptor and reads through it (mmap when the
	 * provider's file is seekable), so the document, however large, stays
	 * where it is. Re-opening {@code /proc/self/fd/N} by path is not used:
	 * scoped storage re-validates the path on open and answers EACCES.
	 */
	static boolean isSafeForCfg(String path) {
		if (path == null || path.isEmpty()) return false;
		if (path.indexOf('$') >= 0 || path.indexOf('\n') >= 0 || path.indexOf('\r') >= 0) {
			return false;
		}
		return !(path.indexOf('"') >= 0 && path.indexOf('\'') >= 0);
	}

	private static long[] queryDocMeta(Context c, Uri doc) {
		long[] meta = new long[]{-1L, -1L};
		Cursor cursor = null;
		try {
			cursor = c.getContentResolver().query(doc,
					new String[]{
							DocumentsContract.Document.COLUMN_SIZE,
							DocumentsContract.Document.COLUMN_LAST_MODIFIED
					}, null, null, null);
			if (cursor != null && cursor.moveToFirst()) {
				if (!cursor.isNull(0)) meta[0] = cursor.getLong(0);
				if (!cursor.isNull(1)) meta[1] = cursor.getLong(1);
			}
		} catch (Exception ignored) {
		} finally {
			if (cursor != null) {
				try {
					cursor.close();
				} catch (Exception ignored) {
				}
			}
		}
		return meta;
	}

	public static synchronized String materialize(Context c, Uri doc) {
		if (c == null || doc == null) return null;
		String key = doc.toString();
		long[] meta = queryDocMeta(c, doc);
		MaterializedEntry existing = materialized.get(key);
		if (existing != null && existing.file.exists()) {
			if (existing.isDirect) {
				if (isSafeForCfg(existing.file.getAbsolutePath()) && existing.file.canRead()
						&& existing.lastModified > 0
						&& existing.size == existing.file.length()
						&& existing.lastModified == existing.file.lastModified()) {
					return existing.file.getAbsolutePath();
				}
			} else if (meta[0] >= 0 && meta[0] == existing.size
					&& ((meta[1] > 0 && meta[1] == existing.lastModified)
						|| (meta[1] <= 0 && existing.lastModified <= 0 && openFds.containsKey(key)))) {
				return existing.file.getAbsolutePath();
			}
		}

		String ext = extensionOf(displayName(c, doc)).replaceAll("[^a-z0-9]", "");
		if (ext.length() > 16) ext = ext.substring(0, 16);
		String id = sha1(key);
		File link = new File(linkDir(c), id + (ext.isEmpty() ? "" : "." + ext));

		// If the provider exposes a real path (external storage volume) and we
		// are allowed to read it directly, prefer the plain path: zero copies,
		// zero descriptors, and the engine's own file handling is happiest.
		// Paths with '$' or both quote characters cannot be represented in
		// timidity.cfg, so those fall through to an ASCII sf-links stand-in.
		String directPath = directPathFor(c, doc);
		if (directPath != null && isSafeForCfg(directPath)) {
			File direct = new File(directPath);
			if (direct.canRead()) {
				materialized.put(key, new MaterializedEntry(
						direct, direct.length(), direct.lastModified(), true));
				return directPath;
			}
		}

		ParcelFileDescriptor pfd;
		try {
			pfd = c.getContentResolver().openFileDescriptor(doc, "r");
		} catch (Exception e) {
			Log.w(TAG, "openFileDescriptor failed for " + doc, e);
			return null;
		}
		if (pfd == null) return null;
		int fd = pfd.getFd();

		boolean seekable = true;
		try {
			// Seekability probe: pipes (cloud/zip providers) fail with ESPIPE.
			Os.lseek(pfd.getFileDescriptor(), 0, 1 /* SEEK_CUR */);
		} catch (Exception e) {
			seekable = false;
		}

		if (!seekable) {
			// Non-seekable provider: fall back to a single copy so the engine
			// can still random-access the font.
			try {
				pfd.close();
			} catch (IOException ignored) {
			}
			File copy = copyToAppStorage(c, doc, id, ext);
			if (copy != null) {
				materialized.put(key, new MaterializedEntry(copy, meta[0], meta[1], false));
				return copy.getAbsolutePath();
			}
			return null;
		}

		// A plain-ASCII stand-in keeps the engine on its normal file path and
		// also makes the path safe for the generated timidity.cfg, whatever
		// characters the real folder name contains.
		if (!writeFdRef(link, fd)) {
			try {
				pfd.close();
			} catch (IOException ignored) {}
			return null;
		}
		ParcelFileDescriptor previous = openFds.put(key, pfd);
		if (previous != null) {
			retiredFds.add(previous);
		}
		FileInputStream probe = null;
		try {
			probe = new FileInputStream(link);
		} catch (IOException e) {
			Log.w(TAG, "Link is not readable: " + link, e);
			ParcelFileDescriptor cur = openFds.remove(key);
			if (cur != null) {
				try {
					cur.close();
				} catch (IOException ignored) {}
			}
			return null;
		} finally {
			if (probe != null) {
				try {
					probe.close();
				} catch (IOException ignored) {
				}
			}
		}
		materialized.put(key, new MaterializedEntry(link, meta[0], meta[1], false));
		return link.getAbsolutePath();
	}
	private static void replaceFileAtomically(File tmp, File dst) throws IOException {
		Throwable renameErr = null;
		try {
			Os.rename(tmp.getAbsolutePath(), dst.getAbsolutePath());
			if (!tmp.exists()) return;
		} catch (ErrnoException | RuntimeException e) {
			renameErr = e;
		}
		if (tmp.renameTo(dst)) return;
		if (android.os.Build.VERSION.SDK_INT >= 26) {
			replaceWithNio(tmp, dst);
			return;
		}
		if (dst.exists() && dst.delete() && tmp.renameTo(dst)) return;
		throw new IOException("Rename failed for " + dst, renameErr);
	}

	@androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.O)
	private static void replaceWithNio(File tmp, File dst) throws IOException {
		java.nio.file.Files.move(tmp.toPath(), dst.toPath(),
				java.nio.file.StandardCopyOption.REPLACE_EXISTING);
	}

	/** Writes the tiny {@code fd://N} stand-in the native file layer understands. */
	private static boolean writeFdRef(File ref, int fd) {
		File parent = ref.getParentFile();
		if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) return false;
		File tmp = null;
		try {
			tmp = File.createTempFile(".fdref-", ".tmp", parent);
			try (FileOutputStream fos = new FileOutputStream(tmp)) {
				fos.write(("fd://" + fd + "\n").getBytes(StandardCharsets.US_ASCII));
			}
			replaceFileAtomically(tmp, ref);
			return true;
		} catch (IOException e) {
			Log.w(TAG, "Cannot write descriptor reference " + ref, e);
			return false;
		} finally {
			if (tmp != null) tmp.delete();
		}
	}

	private static File copyToAppStorage(Context c, Uri doc, String id, String ext) {
		File dir = new File(c.getFilesDir(), "sf-cache");
		if (!dir.isDirectory() && !dir.mkdirs()) return null;
		File out = new File(dir, id + (ext.isEmpty() ? "" : "." + ext));
		File tmp = null;
		boolean committed = false;
		InputStream in = null;
		FileOutputStream fos = null;
		try {
			in = c.getContentResolver().openInputStream(doc);
			if (in == null) return null;
			tmp = File.createTempFile(id + "-", ".tmp", dir);
			fos = new FileOutputStream(tmp);
			byte[] buf = new byte[1 << 16];
			int n;
			while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
			fos.flush();
			fos.close();
			fos = null;
			replaceFileAtomically(tmp, out);
			committed = true;
			Log.i(TAG, "Copied non-seekable document to " + out);
			return out;
		} catch (Exception e) {
			Log.w(TAG, "Copy failed for " + doc, e);
			return null;
		} finally {
			try {
				if (in != null) in.close();
			} catch (IOException ignored) {
			}
			try {
				if (fos != null) fos.close();
			} catch (IOException ignored) {
			}
			if (!committed && tmp != null) {
				tmp.delete();
			}
		}
	}

	/**
	 * Maps a SAF document back to a POSIX path when that is possible:
	 * external-storage volumes, and only when this process may read them.
	 */
	// ------------------------------------------------------------------
	// User config (.cfg) staging
	// ------------------------------------------------------------------

	static boolean isCfgName(String name) {
		return name != null && extensionOf(name).equals("cfg");
	}

	/**
	 * A TiMidity/GUS config is only useful together with the soundfonts it
	 * names, and those names are usually relative ("%font ESFM.SF2 0 0") and
	 * resolved against the config's own directory. A SAF document has no
	 * directory we can hand to the engine, so this builds a shared app-private
	 * root under {@code sf-cfg/<root_sha1>/}: rewritten UTF-8 configs plus links
	 * to every file they reference. The fonts themselves are never copied.
	 *
	 * @return absolute path of the staged config, or null when unreadable.
	 */
	public static String stageCfg(Context c, String stored) {
		@SuppressWarnings("unchecked")
		List<Entry>[] libCache = new List[1];
		return stageCfgWithLazyLibrary(c, stored, libCache);
	}

	// SAF may grant only two individual documents, without a readable parent.
	// Remember the source privately, leaving the exported CFG portable.
	public static boolean rememberStudioSource(Context context, String cfg, byte[] contents,
			String name, String font) {
		return rememberStudioSources(context, cfg, contents,
				java.util.Collections.singletonList(name), java.util.Collections.singletonList(font));
	}

	/** Remembers every font name used by a combined CFG and its original document URI. */
	public static boolean rememberStudioSources(Context context, String cfg, byte[] contents,
			List<String> names, List<String> fonts) {
		if (context == null || cfg == null || contents == null || names == null || fonts == null
				|| names.isEmpty() || names.size() != fonts.size()) return false;
		StringBuilder binding = new StringBuilder(sha1(new String(contents,
				java.nio.charset.StandardCharsets.UTF_8)));
		for (int i = 0; i < names.size(); i++) {
			String name = names.get(i), font = fonts.get(i);
			if (name == null || name.isEmpty() || font == null || font.isEmpty()
					|| name.indexOf('\n') >= 0 || name.indexOf('\r') >= 0
					|| font.indexOf('\n') >= 0 || font.indexOf('\r') >= 0) return false;
			binding.append('\n').append(name).append('\n').append(font);
		}
		return context.getSharedPreferences("cfg_studio_sources", Context.MODE_PRIVATE).edit()
				.putString(sha1(cfg), binding.toString()).commit();
	}

	/** Reads valid persisted SAF source bindings for a CFG if its contents still match. */
	public static Map<String, String> readStudioSourceBindings(Context context, String cfg, byte[] contents) {
		Map<String, String> out = new java.util.LinkedHashMap<>();
		if (context == null || cfg == null || !cfg.startsWith("content://") || contents == null) return out;
		String binding = context.getSharedPreferences("cfg_studio_sources", Context.MODE_PRIVATE)
				.getString(sha1(cfg), null);
		if (binding == null) return out;
		String[] parts = binding.split("\n", -1);
		if (parts.length >= 3 && parts[0].equals(sha1(new String(contents,
				java.nio.charset.StandardCharsets.UTF_8)))) {
			for (int i = 1; i + 1 < parts.length; i += 2) {
				if (!parts[i].isEmpty() && !parts[i + 1].isEmpty()) {
					out.put(parts[i], parts[i + 1]);
				}
			}
		}
		return out;
	}

	/**
	 * Returns true if {@code targetUri} refers to the same document as {@code ref},
	 * comparing both raw URI strings and resolved external-storage POSIX paths.
	 */
	public static boolean isSameDocument(Context context, Uri targetUri, String ref) {
		if (targetUri == null || ref == null || ref.isEmpty()) return false;
		String uriStr = targetUri.toString();
		if (uriStr.equals(ref)) return true;
		String targetPath = normalizeComparablePath(directPathFor(context, targetUri));
		String refPath = ref.startsWith("content://")
				? normalizeComparablePath(directPathFor(context, Uri.parse(ref)))
				: normalizeComparablePath(ref);
		return targetPath != null && targetPath.equalsIgnoreCase(refPath);
	}

	private static String normalizeComparablePath(String path) {
		if (path == null || path.isEmpty()) return null;
		String norm = path.trim().replace('\\', '/');
		if (norm.startsWith(LEGACY_SDCARD_ALIAS + "/")) {
			norm = Environment.getExternalStorageDirectory().getAbsolutePath().replace('\\', '/')
					+ norm.substring(LEGACY_SDCARD_ALIAS.length());
		}
		try {
			return new File(norm).getCanonicalPath();
		} catch (IOException ignored) {
			return norm;
		}
	}

	/**
	 * Resolves a relative or absolute reference inside a {@code .cfg} file to a readable
	 * POSIX path or SAF {@code content://} URI using the same sibling, studio-binding,
	 * and lazy-library lookup rules as {@link #stageCfg}.
	 */
	public static String resolveCfgReference(Context c, String cfgSourceRef,
			Map<String, String> studioBindings, List<String> activeDirs, String ref,
			List<Entry>[] lazyLibCache, Map<String, List<Entry>> safDirCache) {
		if (c == null || cfgSourceRef == null || cfgSourceRef.isEmpty() || ref == null || ref.isEmpty()) {
			return null;
		}
		if (studioBindings != null) {
			String boundTarget = studioBindings.get(ref);
			if (boundTarget != null) {
				String readable = readableReference(c, boundTarget, java.util.Collections.emptyList());
				if (readable != null) return readable;
			}
		}
		List<String> dirs = activeDirs != null ? activeDirs : java.util.Collections.emptyList();
		if (!cfgSourceRef.startsWith("content://")) {
			File localFile = resolveLocalFile(new File(cfgSourceRef).getParentFile(), dirs, ref);
			if (localFile != null) return canonicalOrAbsolute(localFile);
		}
		String rootSafDir = cfgSourceRef.startsWith("content://")
				? parentPosixPath(directPathFor(c, Uri.parse(cfgSourceRef)))
				: parentPosixPath(cfgSourceRef);
		Map<String, List<Entry>> dirCache = safDirCache != null ? safDirCache : new HashMap<>();
		StagedTarget safSibling = resolveSafSiblingTarget(
				c, cfgSourceRef, rootSafDir, dirs, ref, isCfgName(ref), dirCache);
		if (safSibling != null && safSibling.payload != null) {
			return safSibling.payload;
		}
		List<Entry> lib = getCachedResolveLib(c, lazyLibCache);
		String cfgRelDir = "";
		for (Entry e : lib) {
			if (cfgSourceRef.equals(e.uri)) {
				cfgRelDir = parentRelDir(e.relativePath);
				break;
			}
		}
		Entry match = findEntry(lib, cfgRelDir, dirs, ref);
		return match != null ? match.uri : null;
	}

	private static String stageCfgWithLazyLibrary(final Context c, String stored, final List<Entry>[] libCache) {
		if (stored == null || stored.isEmpty()) return null;
		File rootDir = new File(c.getFilesDir(), "sf-cfg/" + sha1(stored));
		final String rootSafDir = stored.startsWith("content://")
				? parentPosixPath(directPathFor(c, Uri.parse(stored)))
				: parentPosixPath(stored);
		final File rootLocalDir = stored.startsWith("content://") ? null : new File(stored).getParentFile();
		final Map<String, Entry> libByUri = new HashMap<>();
		final boolean[] libIndexed = {false};
		final Map<String, List<Entry>> safDirCache = new HashMap<>();

		final Runnable ensureLibIndexed = new Runnable() {
			@Override
			public void run() {
				if (libIndexed[0]) return;
				libIndexed[0] = true;
				List<Entry> lib = getCachedResolveLib(c, libCache);
				if (lib != null) {
					for (Entry e : lib) {
						libByUri.put(e.uri, e);
					}
				}
			}
		};

		CfgStagingBackend backend = new CfgStagingBackend() {
			private final Map<String, Map<String, String>> studioBindingsByCfg = new HashMap<>();

			@Override
			public byte[] readConfigBytes(String sourceKey) {
				byte[] data = readAllBytes(c, sourceKey);
				if (data != null && sourceKey != null && sourceKey.startsWith("content://")) {
					String binding = c.getSharedPreferences("cfg_studio_sources", Context.MODE_PRIVATE)
							.getString(sha1(sourceKey), null);
					if (binding != null) {
						String[] parts = binding.split("\n", -1);
						if (parts.length >= 3 && parts[0].equals(sha1(new String(data,
								java.nio.charset.StandardCharsets.UTF_8)))) {
							Map<String, String> map = new HashMap<>();
							for (int i = 1; i + 1 < parts.length; i += 2) {
								if (!parts[i].isEmpty() && !parts[i + 1].isEmpty()) {
									map.put(parts[i], parts[i + 1]);
								}
							}
							if (!map.isEmpty()) studioBindingsByCfg.put(sourceKey, map);
						}
					}
				}
				return data;
			}

			@Override
			public String configRelDir(String sourceKey) {
				Entry e = libByUri.get(sourceKey);
				return e != null ? parentRelDir(e.relativePath) : "";
			}

			@Override
			public String configFileName(String sourceKey) {
				Entry e = libByUri.get(sourceKey);
				if (e != null && !e.name.isEmpty()) return e.name;
				String name = prettyName(c, sourceKey);
				return (name == null || name.isEmpty()) ? "config.cfg" : name;
			}

			@Override
			public StagedTarget resolveRef(String sourceKey, String cfgRelDir, List<String> activeDirs,
					String ref, boolean isConfigRef) {
				Map<String, String> bound = studioBindingsByCfg.get(sourceKey);
				if (bound != null) {
					String boundTarget = bound.get(ref);
					if (boundTarget != null) {
						boolean targetIsCfg = isConfigRef || isCfgName(ref);
						if (targetIsCfg) {
							String path = readableReference(c, boundTarget, java.util.Collections.emptyList());
							if (path != null) return new StagedTarget(path, sanitizeFileName(ref), path, true);
						} else {
							String path = readableReference(c, boundTarget, java.util.Collections.emptyList());
							if (path != null) return new StagedTarget(path, sanitizeFileName(ref), path, false);
						}
					}
				}
				// 1. Fast O(1) sibling resolution next to the .cfg (works for both POSIX and SAF
				//    without walking unrelated 40,000+ file MIDI folders or needing sf_vault KEY_TREE).
				if (!sourceKey.startsWith("content://")) {
					File localFile = resolveLocalFile(new File(sourceKey).getParentFile(), activeDirs, ref);
					if (localFile != null) {
						String canon = canonicalOrAbsolute(localFile);
						String rel = localStagedRelPath(rootLocalDir, localFile, canon);
						return new StagedTarget(canon, rel, canon, isConfigRef || isCfgName(localFile.getName()));
					}
				}
				StagedTarget safSibling = resolveSafSiblingTarget(
						c, sourceKey, rootSafDir, activeDirs, ref, isConfigRef, safDirCache);
				if (safSibling != null) {
					return safSibling;
				}
				// 2. Fallback: search the configured SoundFont library tree lazily.
				ensureLibIndexed.run();
				List<Entry> lib = libCache[0];
				String resolvedCfgRelDir = cfgRelDir;
				if ((resolvedCfgRelDir == null || resolvedCfgRelDir.isEmpty()) && libByUri.containsKey(sourceKey)) {
					resolvedCfgRelDir = parentRelDir(libByUri.get(sourceKey).relativePath);
				}
				Entry match = findEntry(lib, resolvedCfgRelDir, activeDirs, ref);
				if (match != null) {
					return new StagedTarget(match.uri, sanitizeRelPath(match.relativePath),
							match.uri, isConfigRef || isCfgName(match.name));
				}
				Log.w(TAG, "Config references a file that is not in the library: " + ref);
				return null;
			}

			@Override
			public boolean placeTarget(File dir, String stagedRelPath, StagedTarget target) {
				String resolved = target.payload.startsWith("content://")
						? materialize(c, Uri.parse(target.payload))
						: target.payload;
				if (resolved == null) return false;
				return linkInto(dir, stagedRelPath, resolved);
			}
		};
		return stageCfgTree(rootDir, stored, backend);
	}

	static String parentPosixPath(String path) {
		if (path == null || path.isEmpty()) return null;
		String norm = path.replace('\\', '/');
		while (norm.length() > 1 && norm.endsWith("/")) {
			norm = norm.substring(0, norm.length() - 1);
		}
		int slash = norm.lastIndexOf('/');
		return slash > 0 ? norm.substring(0, slash) : null;
	}

	static List<String> buildSafCandidatePaths(String cfgParentPath, List<String> activeDirs, String ref) {
		ArrayList<String> out = new ArrayList<>();
		if (ref == null || ref.isEmpty()) return out;
		addSafCandidatePathsExact(cfgParentPath, activeDirs, ref, out);
		if (!ref.toLowerCase(Locale.ROOT).endsWith(".pat")) {
			int slash = Math.max(ref.lastIndexOf('/'), ref.lastIndexOf('\\'));
			int dot = ref.lastIndexOf('.');
			if (dot <= slash) {
				addSafCandidatePathsExact(cfgParentPath, activeDirs, ref + ".pat", out);
			}
		}
		return out;
	}

	private static void addSafCandidatePathsExact(String cfgParentPath, List<String> activeDirs,
			String ref, List<String> out) {
		String norm = ref.replace('\\', '/');
		if (!isAbsoluteOrDrivePath(norm)) {
			if (cfgParentPath != null) {
				addUniquePath(out, joinPosixPath(cfgParentPath, norm));
			}
			if (activeDirs != null) {
				for (int i = activeDirs.size() - 1; i >= 0; i--) {
					String d = activeDirs.get(i).replace('\\', '/');
					if (isAbsoluteOrDrivePath(d)) {
						if (d.startsWith("/")) {
							addUniquePath(out, joinPosixPath(d, norm));
						}
					} else if (cfgParentPath != null) {
						String baseDir = joinPosixPath(cfgParentPath, d);
						if (baseDir != null) {
							addUniquePath(out, joinPosixPath(baseDir, norm));
						}
					}
				}
			}
		} else if (norm.startsWith("/")) {
			addUniquePath(out, norm);
		}
		String stripped = stripDriveAndLeadingSlashes(norm);
		int slash = stripped.lastIndexOf('/');
		String base = slash >= 0 ? stripped.substring(slash + 1) : stripped;
		if (cfgParentPath != null && !base.isEmpty()) {
			addUniquePath(out, joinPosixPath(cfgParentPath, base));
		}
	}

	private static void addUniquePath(List<String> out, String path) {
		if (path != null && !path.isEmpty() && !out.contains(path)) {
			out.add(path);
		}
	}

	static String joinPosixPath(String baseDir, String rel) {
		if (baseDir == null || baseDir.isEmpty() || rel == null || rel.isEmpty()) return null;
		String baseNorm = baseDir.replace('\\', '/');
		if (!baseNorm.startsWith("/")) return null;
		String combined = resolveRelativePath(baseNorm.substring(1), rel);
		return combined == null ? null : "/" + combined;
	}

	static String safStagedRelPath(String rootSafDir, String candidatePath) {
		if (rootSafDir != null && candidatePath != null) {
			String rootNorm = rootSafDir.replace('\\', '/');
			if (!rootNorm.endsWith("/")) rootNorm = rootNorm + "/";
			String candNorm = candidatePath.replace('\\', '/');
			if (candNorm.length() > rootNorm.length()
					&& candNorm.regionMatches(true, 0, rootNorm, 0, rootNorm.length())) {
				String rel = sanitizeRelPath(candNorm.substring(rootNorm.length()));
				if (!rel.isEmpty()) return rel;
			}
		}
		String name = sanitizeFileName(candidatePath);
		String h = sha1(candidatePath == null ? name : candidatePath);
		return "_ext/" + h.substring(0, Math.min(12, h.length())) + "_" + name;
	}

	private static StagedTarget resolveSafSiblingTarget(Context c, String sourceKey, String rootSafDir,
			List<String> activeDirs, String ref, boolean isConfigRef, Map<String, List<Entry>> safDirCache) {
		String cfgParentPath = sourceKey.startsWith("content://")
				? parentPosixPath(directPathFor(c, Uri.parse(sourceKey)))
				: parentPosixPath(sourceKey);
		if (cfgParentPath == null) return null;

		List<String> candidates = buildSafCandidatePaths(cfgParentPath, activeDirs, ref);
		for (String candPath : candidates) {
			Uri docUri = SafPathResolver.toDocumentUri(c, candPath);
			if (docUri != null) {
				String rel = safStagedRelPath(rootSafDir, candPath);
				String name = sanitizeFileName(candPath);
				return new StagedTarget(docUri.toString(), rel, docUri.toString(),
						isConfigRef || isCfgName(name));
			}
			File f = new File(candPath);
			if (f.isFile() && f.canRead()) {
				String canon = canonicalOrAbsolute(f);
				String rel = safStagedRelPath(rootSafDir, canon);
				return new StagedTarget(canon, rel, canon, isConfigRef || isCfgName(f.getName()));
			}
		}

		// Case-insensitive single-directory fallback inside cfgParentPath (never walks MIDI trees).
		List<Entry> dirEntries = listSingleSafDirectory(c, cfgParentPath, safDirCache);
		if (dirEntries != null && !dirEntries.isEmpty()) {
			Entry match = findEntry(dirEntries, "", activeDirs, ref);
			if (match != null) {
				String matchPath = joinPosixPath(cfgParentPath, match.relativePath);
				String rel = safStagedRelPath(rootSafDir, matchPath != null ? matchPath : match.relativePath);
				return new StagedTarget(match.uri, rel, match.uri, isConfigRef || isCfgName(match.name));
			}
		}
		return null;
	}

	private static List<Entry> listSingleSafDirectory(Context c, String dirPosixPath,
			Map<String, List<Entry>> cache) {
		if (dirPosixPath == null || dirPosixPath.isEmpty()) return null;
		if (cache.containsKey(dirPosixPath)) return cache.get(dirPosixPath);
		ArrayList<Entry> out = new ArrayList<>();
		cache.put(dirPosixPath, out);
		Uri dirUri = SafPathResolver.toDocumentUri(c, dirPosixPath);
		if (dirUri == null || !DocumentsContract.isTreeUri(dirUri)) return out;
		try {
			String parentDocId = DocumentsContract.getDocumentId(dirUri);
			Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(dirUri, parentDocId);
			String[] cols = {
					DocumentsContract.Document.COLUMN_DOCUMENT_ID,
					DocumentsContract.Document.COLUMN_DISPLAY_NAME,
					DocumentsContract.Document.COLUMN_MIME_TYPE,
					DocumentsContract.Document.COLUMN_SIZE
			};
			try (Cursor cursor = c.getContentResolver().query(childrenUri, cols, null, null, null)) {
				if (cursor == null) return out;
				while (cursor.moveToNext()) {
					String docId = cursor.getString(0);
					String name = cursor.getString(1);
					String mime = cursor.getString(2);
					long size = cursor.isNull(3) ? 0L : cursor.getLong(3);
					if (docId == null || name == null) continue;
					if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) continue;
					Uri childUri = DocumentsContract.buildDocumentUriUsingTree(dirUri, docId);
					out.add(new Entry(childUri.toString(), name, name, size));
				}
			}
		} catch (Exception e) {
			Log.w(TAG, "Single-dir SAF listing failed for " + dirPosixPath, e);
		}
		return out;
	}

	private static File resolveLocalFile(File cfgParent, List<String> activeDirs, String ref) {
		File exact = resolveLocalFileExact(cfgParent, activeDirs, ref);
		if (exact != null) return exact;
		if (ref != null && !ref.isEmpty() && !ref.toLowerCase(Locale.ROOT).endsWith(".pat")) {
			int slash = Math.max(ref.lastIndexOf('/'), ref.lastIndexOf('\\'));
			int dot = ref.lastIndexOf('.');
			if (dot <= slash) {
				return resolveLocalFileExact(cfgParent, activeDirs, ref + ".pat");
			}
		}
		return null;
	}

	private static File resolveLocalFileExact(File cfgParent, List<String> activeDirs, String ref) {
		if (ref == null || ref.isEmpty()) return null;
		String norm = ref.replace('\\', '/');
		if (!isAbsoluteOrDrivePath(norm)) {
			if (cfgParent != null) {
				File f = new File(cfgParent, norm);
				if (f.isFile() && f.canRead()) return f;
			}
			if (activeDirs != null) {
				for (int i = activeDirs.size() - 1; i >= 0; i--) {
					String d = activeDirs.get(i).replace('\\', '/');
					File dirFile = isAbsoluteOrDrivePath(d) ? new File(d)
							: (cfgParent != null ? new File(cfgParent, d) : new File(d));
					File f = new File(dirFile, norm);
					if (f.isFile() && f.canRead()) return f;
				}
			}
		} else if (norm.startsWith("/")) {
			File f = new File(norm);
			if (f.isFile() && f.canRead()) return f;
		}
		// Suffix / basename fallback inside cfgParent or activeDirs for Windows paths
		String stripped = stripDriveAndLeadingSlashes(norm);
		int slash = stripped.lastIndexOf('/');
		String base = slash >= 0 ? stripped.substring(slash + 1) : stripped;
		if (cfgParent != null && !base.isEmpty()) {
			File f = new File(cfgParent, base);
			if (f.isFile() && f.canRead()) return f;
		}
		return null;
	}

	private static String canonicalOrAbsolute(File f) {
		try {
			return f.getCanonicalPath();
		} catch (IOException e) {
			return f.getAbsolutePath();
		}
	}

	private static String localStagedRelPath(File rootLocalDir, File file, String canon) {
		if (rootLocalDir != null) {
			try {
				String rootCanon = rootLocalDir.getCanonicalPath();
				String prefix = rootCanon.endsWith(File.separator) ? rootCanon : rootCanon + File.separator;
				if (canon.startsWith(prefix)) {
					return sanitizeRelPath(canon.substring(prefix.length()));
				}
			} catch (IOException ignored) {
			}
		}
		String h = sha1(canon);
		return "_ext/" + h.substring(0, Math.min(12, h.length())) + "_" + sanitizeFileName(file.getName());
	}

	interface CfgStagingBackend {
		byte[] readConfigBytes(String sourceKey);
		String configRelDir(String sourceKey);
		String configFileName(String sourceKey);
		StagedTarget resolveRef(String sourceKey, String cfgRelDir, List<String> activeDirs,
				String ref, boolean isConfigRef);
		boolean placeTarget(File rootDir, String stagedRelPath, StagedTarget target);
	}

	static final class StagedTarget {
		final String key;
		final String stagedRelPath;
		final String payload;
		final boolean isConfig;

		StagedTarget(String key, String stagedRelPath, String payload, boolean isConfig) {
			this.key = key;
			this.stagedRelPath = stagedRelPath;
			this.payload = payload;
			this.isConfig = isConfig;
		}
	}

	private static final int MAX_CFG_DEPTH = 12;

	static synchronized String stageCfgTree(File rootDir, String rootKey, CfgStagingBackend backend) {
		if (rootDir == null || rootKey == null || rootKey.isEmpty() || backend == null) return null;
		if (!rootDir.isDirectory() && !rootDir.mkdirs()) return null;
		Set<String> keepRelPaths = new HashSet<>();
		Map<String, String> stagedCfgRelPaths = new HashMap<>();
		Map<String, String> stagedFileKeys = new HashMap<>();
		Set<String> activeStack = new HashSet<>();
		String rootRel = stageCfgNode(rootDir, rootKey, null, backend, new ArrayList<String>(),
				stagedCfgRelPaths, stagedFileKeys, activeStack, keepRelPaths, 0);
		if (rootRel == null) return null;
		cleanStaleEntries(rootDir, rootDir, keepRelPaths);
		return new File(rootDir, rootRel).getAbsolutePath();
	}

	private static String stageCfgNode(File rootDir, String sourceKey, String forcedStagedRel,
			CfgStagingBackend backend, List<String> activeDirs, Map<String, String> stagedCfgRelPaths,
			Map<String, String> stagedFileKeys, Set<String> activeStack, Set<String> keepRelPaths, int depth) {
		if (sourceKey == null || sourceKey.isEmpty() || depth > MAX_CFG_DEPTH) return null;
		String already = stagedCfgRelPaths.get(sourceKey);
		if (already != null) return already;
		if (!activeStack.add(sourceKey)) return null;

		String cfgLibDir = backend.configRelDir(sourceKey);
		String stagedCfgRel = forcedStagedRel;
		if (stagedCfgRel == null || stagedCfgRel.isEmpty()) {
			String dir = sanitizeRelPath(cfgLibDir);
			String name = sanitizeFileName(backend.configFileName(sourceKey));
			stagedCfgRel = dir.isEmpty() ? name : dir + "/" + name;
		} else {
			stagedCfgRel = sanitizeRelPath(stagedCfgRel);
		}
		String claimedKey = stagedFileKeys.get(stagedCfgRel);
		if (claimedKey != null && !sourceKey.equals(claimedKey)) {
			String h = sha1(sourceKey);
			stagedCfgRel = "_ext/" + h.substring(0, Math.min(12, h.length())) + "_" + sanitizeFileName(stagedCfgRel);
		}
		boolean reservedRel = !stagedFileKeys.containsKey(stagedCfgRel);
		if (reservedRel) {
			stagedFileKeys.put(stagedCfgRel, sourceKey);
		}

		byte[] raw = backend.readConfigBytes(sourceKey);
		if (raw == null) {
			if (reservedRel) stagedFileKeys.remove(stagedCfgRel);
			activeStack.remove(sourceKey);
			return null;
		}
		// Defer caching stagedCfgRelPaths until write succeeds.

		String text = TextDecoder.stripBom(TextDecoder.decodeAuto(raw, 0, raw.length));
		String cfgStagedDir = parentRelDir(stagedCfgRel);
		StringBuilder rewritten = new StringBuilder(text.length() + 64);
		Map<String, StagedTarget> resolvedFileRefs = new HashMap<>();

		String[] lines = text.split("\r?\n", -1);
		for (int li = 0; li < lines.length; li++) {
			String line = lines[li];
			if (li == lines.length - 1 && line.isEmpty()) break;
			String trimmed = line.trim();
			if (trimmed.isEmpty() || trimmed.startsWith("#")) {
				// Preserves comments and #extension / #@extension directives verbatim.
				rewritten.append(line).append('\n');
				continue;
			}
			String codePart = stripInlineComment(line);
			String[] tok = tokenize(codePart);
			if (tok.length == 0) {
				rewritten.append(line).append('\n');
				continue;
			}
			if ("dir".equalsIgnoreCase(tok[0])) {
				resolvedFileRefs.clear();
				boolean hasAbsOrDrive = false;
				for (int k = 1; k < tok.length; k++) {
					String normDir = tok[k].replace('\\', '/');
					if (!normDir.isEmpty()) {
						activeDirs.add(normDir);
						if (isAbsoluteOrDrivePath(normDir)) hasAbsOrDrive = true;
					}
					tok[k] = normDir;
				}
				if (hasAbsOrDrive) {
					rewritten.append("# ").append(line).append('\n');
				} else {
					rewritten.append(joinCfgTokens(tok)).append('\n');
				}
				continue;
			}
			if ("source".equalsIgnoreCase(tok[0]) || "trysource".equalsIgnoreCase(tok[0])) {
				for (int k = 1; k < tok.length; k++) {
					String ref = tok[k];
					if (ref.isEmpty() || ref.startsWith("#")) continue;
					StagedTarget child = backend.resolveRef(sourceKey, cfgLibDir, activeDirs, ref, true);
					if (child != null) {
						String childRel = stageCfgNode(rootDir, child.key, child.stagedRelPath, backend,
								new ArrayList<>(activeDirs), stagedCfgRelPaths, stagedFileKeys,
								activeStack, keepRelPaths, depth + 1);
						if (childRel != null) {
							tok[k] = computeRelativePath(cfgStagedDir, childRel);
						} else {
							tok[k] = ref.replace('\\', '/');
						}
					} else {
						tok[k] = ref.replace('\\', '/');
					}
				}
				rewritten.append(joinCfgTokens(tok)).append('\n');
				continue;
			}

			int fileIdx = findFileTokenIndex(tok);
			if (fileIdx >= 0) {
				String ref = tok[fileIdx];
				if (!ref.isEmpty() && !ref.startsWith("#")) {
					StagedTarget target;
					if (resolvedFileRefs.containsKey(ref)) {
						target = resolvedFileRefs.get(ref);
					} else {
						target = backend.resolveRef(sourceKey, cfgLibDir, activeDirs, ref, false);
						resolvedFileRefs.put(ref, target);
					}
					if (target != null) {
						if (target.isConfig) {
							String childRel = stageCfgNode(rootDir, target.key, target.stagedRelPath, backend,
										new ArrayList<>(activeDirs), stagedCfgRelPaths, stagedFileKeys,
										activeStack, keepRelPaths, depth + 1);
							if (childRel != null) {
								tok[fileIdx] = computeRelativePath(cfgStagedDir, childRel);
							} else {
								tok[fileIdx] = ref.replace('\\', '/');
							}
						} else {
							String rel = target.stagedRelPath;
							String stagedKey = stagedFileKeys.get(rel);
							if (stagedKey != null && !target.key.equals(stagedKey)) {
								String h = sha1(target.key);
								rel = "_ext/" + h.substring(0, Math.min(12, h.length())) + "_" + sanitizeFileName(rel);
								stagedKey = stagedFileKeys.get(rel);
							}
							if (stagedKey == null && backend.placeTarget(rootDir, rel, target)) {
								stagedKey = target.key;
								stagedFileKeys.put(rel, stagedKey);
								keepRelPaths.add(rel);
							}
							if (target.key.equals(stagedKey)) {
								tok[fileIdx] = computeRelativePath(cfgStagedDir, rel);
							} else {
								tok[fileIdx] = ref.replace('\\', '/');
							}
						}
					} else {
						tok[fileIdx] = ref.replace('\\', '/');
					}
				}
				rewritten.append(joinCfgTokens(tok)).append('\n');
				continue;
			}

			rewritten.append(line).append('\n');
		}

		File stagedCfg = cfgStagingDestination(rootDir, stagedCfgRel);
		if (stagedCfg == null) {
			if (reservedRel) stagedFileKeys.remove(stagedCfgRel);
			activeStack.remove(sourceKey);
			return null;
		}
		File parent = stagedCfg.getParentFile();
		if (parent == null || !createStagingDirectories(parent)) {
			if (reservedRel) stagedFileKeys.remove(stagedCfgRel);
			activeStack.remove(sourceKey);
			return null;
		}
		File tmp = null;
		try {
			tmp = File.createTempFile(".cfg-", ".tmp", parent);
			try (FileOutputStream fos = new FileOutputStream(tmp)) {
				fos.write(rewritten.toString().getBytes(StandardCharsets.UTF_8));
			}
			replaceFileAtomically(tmp, stagedCfg);
		} catch (IOException e) {
			if (reservedRel) stagedFileKeys.remove(stagedCfgRel);
			activeStack.remove(sourceKey);
			return null;
		} finally {
			if (tmp != null) tmp.delete();
		}
		stagedCfgRelPaths.put(sourceKey, stagedCfgRel);
		keepRelPaths.add(stagedCfgRel);
		activeStack.remove(sourceKey);
		return stagedCfgRel;
	}

	private static void cleanStaleEntries(File rootDir, File dir, Set<String> keepRelPaths) {
		File[] children = dir.listFiles();
		if (children == null) return;
		for (File child : children) {
			boolean descend = child.isDirectory();
			if (descend) {
				try {
					File directChild = new File(dir.getCanonicalFile(), child.getName());
					descend = directChild.equals(child.getCanonicalFile());
				} catch (IOException unknownTarget) {
					continue;
				}
			}
			if (descend) {
				cleanStaleEntries(rootDir, child, keepRelPaths);
				File[] remaining = child.listFiles();
				if (remaining == null || remaining.length == 0) {
					child.delete();
				}
			} else {
				String rel = relativeToDir(rootDir, child);
				if (rel == null || !keepRelPaths.contains(rel)) {
					child.delete();
				}
			}
		}
	}

	private static String relativeToDir(File rootDir, File file) {
		String rootPath = rootDir.getAbsolutePath();
		String filePath = file.getAbsolutePath();
		String prefix = rootPath.endsWith(File.separator) ? rootPath : rootPath + File.separator;
		if (!filePath.startsWith(prefix)) return null;
		return filePath.substring(prefix.length()).replace('\\', '/');
	}

	private static byte[] readAllBytes(Context c, String stored) {
		InputStream in = null;
		try {
			if (stored.startsWith("content://")) {
				in = c.getContentResolver().openInputStream(Uri.parse(stored));
			} else {
				in = new FileInputStream(stored);
			}
			if (in == null) return null;
			java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
			byte[] buf = new byte[8192];
			int total = 0;
			int n;
			while ((n = in.read(buf)) > 0) {
				total += n;
				if (total > 4 * 1024 * 1024) {
					Log.w(TAG, "Config exceeds 4 MiB limit: " + stored);
					return null;
				}
				bos.write(buf, 0, n);
			}
			return bos.toByteArray();
		} catch (Exception e) {
			Log.w(TAG, "Cannot read " + stored, e);
			return null;
		} finally {
			try {
				if (in != null) in.close();
			} catch (IOException ignored) {
			}
		}
	}

	/** Directives whose arguments are file names. */
	private static final String[] FILE_DIRECTIVES =
			{"%font", "%sample", "source", "trysource", "soundfont", "default"};

	/**
	 * Extracts the file names a config mentions: both the plain directive form
	 * ("source x.cfg", "%font x.sf2 0 0", "default x.pat") and the GUS element
	 * form ("0 %font x.sf2 0 0", "0 x.pat", "bank 0 0 %font x.sf2 0 0").
	 * Numeric arguments, {@code dir}, {@code bank [map] num}, and {@code #}
	 * comments are skipped.
	 */
	public static List<String> referencedFiles(String text) {
		ArrayList<String> out = new ArrayList<>();
		if (text == null) return out;
		text = TextDecoder.stripBom(text);
		for (String line : text.split("\r?\n")) {
			String stripped = stripInlineComment(line).trim();
			if (stripped.isEmpty()) continue;
			String[] tok = tokenize(stripped);
			if (tok.length < 2) continue;
			if ("source".equalsIgnoreCase(tok[0]) || "trysource".equalsIgnoreCase(tok[0])) {
				for (int k = 1; k < tok.length; k++) {
					String f = tok[k];
					if (!f.isEmpty() && !isNumber(f) && !f.startsWith("#") && !out.contains(f)) {
						out.add(f);
					}
				}
				continue;
			}
			int fileIdx = findFileTokenIndex(tok);
			if (fileIdx < 0 || fileIdx >= tok.length) continue;
			String file = tok[fileIdx];
			if (file == null || file.isEmpty() || isNumber(file) || file.startsWith("#")) continue;
			if (!out.contains(file)) out.add(file);
		}
		return out;
	}

	private static int findFileTokenIndex(String[] tok) {
		if (tok.length < 2) return -1;
		if ("bank".equalsIgnoreCase(tok[0]) || "drumset".equalsIgnoreCase(tok[0])) {
			for (int i = 2; i + 1 < tok.length; i++) {
				if ("%font".equalsIgnoreCase(tok[i]) || "%sample".equalsIgnoreCase(tok[i])) {
					return i + 1;
				}
			}
			return -1;
		}
		int start = isNumber(tok[0]) ? 1 : 0;
		if (start >= tok.length) return -1;
		String d = tok[start];
		if (isFileDirective(d)) {
			return (start + 1 < tok.length) ? start + 1 : -1;
		}
		if (start == 1 && !isFileDirective(tok[0]) && !d.startsWith("%")) {
			// GUS element line: "<program> <patch-file> [options]". Skip non-file % directives (e.g. %remove).
			return start;
		}
		return -1;
	}

	/**
	 * Strips {@code #} comments at start of line or preceded by whitespace,
	 * preserving {@code #} inside single or double quotes. Quotes only open at
	 * token boundaries so mid-token apostrophes (e.g. {@code Bob's.sf2}) do
	 * not enter quote mode.
	 */
	static String stripInlineComment(String line) {
		if (line == null) return "";
		char quote = 0;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (quote != 0) {
				if (c == quote) quote = 0;
			} else if ((c == '"' || c == '\'') && (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) {
				quote = c;
			} else if (c == '#' && (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) {
				return line.substring(0, i);
			}
		}
		return line;
	}

	private static boolean isFileDirective(String s) {
		for (String d : FILE_DIRECTIVES) {
			if (d.equalsIgnoreCase(s)) return true;
		}
		return false;
	}

	private static boolean isNumber(String s) {
		if (s == null || s.isEmpty()) return false;
		for (int i = 0; i < s.length(); i++) {
			if (!Character.isDigit(s.charAt(i))) return false;
		}
		return true;
	}

	/**
	 * Splits a config line into tokens, honouring quoted strings that open at
	 * token boundaries while keeping mid-token quotes literal (e.g. {@code Bob's.sf2}).
	 */
	static String[] tokenize(String line) {
		ArrayList<String> out = new ArrayList<>();
		if (line == null) return new String[0];
		StringBuilder cur = new StringBuilder();
		char quote = 0;
		for (int i = 0; i < line.length(); i++) {
			char ch = line.charAt(i);
			if (quote != 0) {
				if (ch == quote) quote = 0;
				else cur.append(ch);
			} else if ((ch == '"' || ch == '\'')
					&& cur.length() == 0
					&& (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) {
				quote = ch;
			} else if (Character.isWhitespace(ch)) {
				if (cur.length() > 0) {
					out.add(cur.toString());
					cur.setLength(0);
				}
			} else {
				cur.append(ch);
			}
		}
		if (cur.length() > 0) out.add(cur.toString());
		return out.toArray(new String[0]);
	}

	private static String joinCfgTokens(String[] tok) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < tok.length; i++) {
			if (i > 0) sb.append(' ');
			sb.append(quoteCfgToken(tok[i]));
		}
		return sb.toString();
	}

	static String quoteCfgToken(String t) {
		if (t == null || t.isEmpty()) return "\"\"";
		if (t.indexOf('\r') >= 0 || t.indexOf('\n') >= 0) {
			t = t.replace('\r', ' ').replace('\n', ' ');
		}
		boolean needsQuote = false;
		for (int i = 0; i < t.length(); i++) {
			char c = t.charAt(i);
			if (Character.isWhitespace(c) || c == '#' || c == '"' || c == '\'') {
				needsQuote = true;
				break;
			}
		}
		if (!needsQuote) return t;
		if (t.indexOf('"') < 0) return '"' + t + '"';
		if (t.indexOf('\'') < 0) return '\'' + t + '\'';
		return '"' + t.replace("\"", "") + '"';
	}

	private static String parentRelDir(String relPath) {
		if (relPath == null || relPath.isEmpty()) return "";
		int slash = relPath.lastIndexOf('/');
		return slash > 0 ? relPath.substring(0, slash) : "";
	}

	static boolean isAbsoluteOrDrivePath(String p) {
		if (p == null || p.isEmpty()) return false;
		if (p.startsWith("/")) return true;
		return p.length() >= 2 && Character.isLetter(p.charAt(0)) && p.charAt(1) == ':';
	}

	static String stripDriveAndLeadingSlashes(String p) {
		if (p == null) return "";
		String s = p.replace('\\', '/');
		if (s.length() >= 2 && Character.isLetter(s.charAt(0)) && s.charAt(1) == ':') {
			s = s.substring(2);
		}
		while (s.startsWith("/")) s = s.substring(1);
		return s;
	}

	static String resolveRelativePath(String baseDir, String rel) {
		if (rel == null) return null;
		String norm = rel.replace('\\', '/');
		if (isAbsoluteOrDrivePath(norm)) return null;
		ArrayList<String> parts = new ArrayList<>();
		if (baseDir != null && !baseDir.isEmpty()) {
			for (String seg : baseDir.replace('\\', '/').split("/")) {
				if (seg.isEmpty() || ".".equals(seg)) continue;
				if ("..".equals(seg)) {
					if (parts.isEmpty()) return null;
					parts.remove(parts.size() - 1);
				} else {
					parts.add(seg);
				}
			}
		}
		for (String seg : norm.split("/")) {
			if (seg.isEmpty() || ".".equals(seg)) continue;
			if ("..".equals(seg)) {
				if (parts.isEmpty()) return null;
				parts.remove(parts.size() - 1);
			} else {
				parts.add(seg);
			}
		}
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < parts.size(); i++) {
			if (i > 0) sb.append('/');
			sb.append(parts.get(i));
		}
		return sb.toString();
	}

	static String computeRelativePath(String fromDir, String toFile) {
		String[] fromParts = (fromDir == null || fromDir.isEmpty()) ? new String[0] : fromDir.split("/");
		if (toFile == null) return "";
		String[] toParts = toFile.split("/");
		int common = 0;
		while (common < fromParts.length && common < toParts.length - 1
				&& fromParts[common].equals(toParts[common])) {
			common++;
		}
		StringBuilder sb = new StringBuilder();
		for (int i = common; i < fromParts.length; i++) {
			if (fromParts[i].isEmpty()) continue;
			if (sb.length() > 0) sb.append('/');
			sb.append("..");
		}
		for (int i = common; i < toParts.length; i++) {
			if (toParts[i].isEmpty()) continue;
			if (sb.length() > 0) sb.append('/');
			sb.append(toParts[i]);
		}
		return sb.toString();
	}

	private static String sanitizeSegmentChars(String s) {
		return s.replace('$', '_').replace('"', '_').replace('\'', '_').replace('\r', '_').replace('\n', '_');
	}

	private static String sanitizeRelPath(String rel) {
		if (rel == null) return "";
		String s = stripDriveAndLeadingSlashes(rel);
		StringBuilder sb = new StringBuilder();
		for (String seg : s.split("/")) {
			if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)) continue;
			if (sb.length() > 0) sb.append('/');
			sb.append(sanitizeSegmentChars(seg));
		}
		return sb.toString();
	}

	private static String sanitizeFileName(String name) {
		if (name == null || name.isEmpty()) return "config.cfg";
		String s = name.replace('\\', '/');
		int slash = s.lastIndexOf('/');
		if (slash >= 0) s = s.substring(slash + 1);
		if (s.isEmpty() || ".".equals(s) || "..".equals(s)) return "config.cfg";
		return sanitizeSegmentChars(s);
	}

	static Entry findEntry(List<Entry> lib, String cfgDir, List<String> activeDirs, String ref) {
		Entry exact = findEntryExact(lib, cfgDir, activeDirs, ref);
		if (exact != null) return exact;
		if (ref != null && !ref.isEmpty() && !ref.toLowerCase(Locale.ROOT).endsWith(".pat")) {
			int slash = Math.max(ref.lastIndexOf('/'), ref.lastIndexOf('\\'));
			int dot = ref.lastIndexOf('.');
			if (dot <= slash) {
				return findEntryExact(lib, cfgDir, activeDirs, ref + ".pat");
			}
		}
		return null;
	}

	static Entry findEntryExact(List<Entry> lib, String cfgDir, List<String> activeDirs, String ref) {
		if (lib == null || lib.isEmpty() || ref == null || ref.isEmpty()) return null;
		String want = ref.replace('\\', '/');
		if (!isAbsoluteOrDrivePath(want)) {
			String exactRel = resolveRelativePath(cfgDir, want);
			Entry exact = matchExactRel(lib, exactRel);
			if (exact != null) return exact;
			if (activeDirs != null) {
				for (int i = activeDirs.size() - 1; i >= 0; i--) {
					String d = activeDirs.get(i).replace('\\', '/');
					if (!isAbsoluteOrDrivePath(d)) {
						String combinedDir = resolveRelativePath(cfgDir, d);
						Entry m = matchExactRel(lib, resolveRelativePath(combinedDir, want));
						if (m != null) return m;
						m = matchExactRel(lib, resolveRelativePath(d, want));
						if (m != null) return m;
					} else {
						String dStripped = stripDriveAndLeadingSlashes(d);
						String combined = resolveRelativePath(dStripped, want);
						Entry m = matchLongestSuffix(lib, combined);
						if (m != null) return m;
					}
				}
			}
		} else {
			String stripped = stripDriveAndLeadingSlashes(want);
			Entry exact = matchExactRel(lib, stripped);
			if (exact != null) return exact;
			Entry suffix = matchLongestSuffix(lib, stripped);
			if (suffix != null) return suffix;
		}
		// Final basename fallback (handles Windows/moved-folder refs cleanly, but rejects ambiguity).
		String stripped = stripDriveAndLeadingSlashes(want);
		int slash = stripped.lastIndexOf('/');
		String baseName = slash >= 0 ? stripped.substring(slash + 1) : stripped;
		Entry unique = null;
		for (Entry e : lib) {
			if (e.name.equalsIgnoreCase(baseName)) {
				if (unique != null && !unique.uri.equals(e.uri)) return null;
				unique = e;
			}
		}
		return unique;
	}

	private static Entry matchExactRel(List<Entry> lib, String rel) {
		if (rel == null || rel.isEmpty()) return null;
		for (Entry e : lib) {
			if (e.relativePath.equalsIgnoreCase(rel)) return e;
		}
		return null;
	}

	private static Entry matchLongestSuffix(List<Entry> lib, String path) {
		if (path == null || path.isEmpty()) return null;
		String[] parts = path.split("/");
		for (int start = 0; start < parts.length; start++) {
			StringBuilder sb = new StringBuilder();
			for (int i = start; i < parts.length; i++) {
				if (parts[i].isEmpty()) continue;
				if (sb.length() > 0) sb.append('/');
				sb.append(parts[i]);
			}
			String suffix = sb.toString();
			if (suffix.isEmpty()) continue;
			String slashSuffix = "/" + suffix.toLowerCase(Locale.US);
			String lowerSuffix = suffix.toLowerCase(Locale.US);
			Entry unique = null;
			boolean ambiguous = false;
			for (Entry e : lib) {
				String relLower = e.relativePath.toLowerCase(Locale.US);
				if (relLower.equals(lowerSuffix) || relLower.endsWith(slashSuffix)) {
					if (unique != null && !unique.uri.equals(e.uri)) {
						ambiguous = true;
						break;
					}
					unique = e;
				}
			}
			if (ambiguous) return null;
			if (unique != null) return unique;
		}
		return null;
	}

	static File cfgStagingDestination(File dir, String ref) {
		if (ref == null || ref.isEmpty() || !ref.equals(sanitizeRelPath(ref))) return null;
		File destination = new File(dir, ref);
		try {
			String root = dir.getCanonicalPath();
			String prefix = root.endsWith(File.separator) ? root : root + File.separator;
			// Check the existing ancestor even when some subdirectories need creation.
			// The leaf itself can be a link to a font outside the staging tree.
			File ancestor = destination.getParentFile();
			while (ancestor != null && !ancestor.equals(dir) && !ancestor.exists()) ancestor = ancestor.getParentFile();
			if (ancestor == null) return null;
			String parent = ancestor.getCanonicalPath();
			if (!parent.equals(root) && !parent.startsWith(prefix)) {
				Log.w(TAG, "Refusing path-traversal reference in cfg: " + ref);
				return null;
			}
		} catch (IOException e) {
			Log.w(TAG, "Cannot canonicalize cfg reference: " + ref, e);
			return null;
		}
		return destination;
	}

	private static boolean createStagingDirectories(File dir) {
		if (dir.isDirectory()) return true;
		File parent = dir.getParentFile();
		// Create each component in place so a dangling directory link cannot redirect mkdirs().
		return parent != null && createStagingDirectories(parent) && (dir.mkdir() || dir.isDirectory());
	}

	static boolean linkInto(File dir, String ref, String target) {
		File link = cfgStagingDestination(dir, ref);
		if (link == null) return false;
		File parent = link.getParentFile();
		if (!createStagingDirectories(parent)) return false;
		String linkPath = link.getAbsolutePath();
		byte[] fdRef = readFdRef(target);
		File replacement = null;
		try {
			if (fdRef == null) {
				try {
					Os.symlink(target, linkPath);
					return true;
				} catch (ErrnoException e) {
					if (e.errno != OsConstants.EEXIST) throw e;
				}
				try {
					if (target.equals(Os.readlink(linkPath))) return true;
				} catch (ErrnoException e) {
					if (e.errno != OsConstants.EINVAL && e.errno != OsConstants.ENOENT) throw e;
				}
			}
			// Rename over a stale or dangling leaf without opening its target.
			replacement = File.createTempFile(".stage-", ".tmp", parent);
			String replacementPath = replacement.getAbsolutePath();
			if (fdRef == null) {
				Os.remove(replacementPath);
				Os.symlink(target, replacementPath);
			} else {
				// Only the tiny descriptor marker is copied; the font stays external.
				try (FileOutputStream out = new FileOutputStream(replacement)) {
					out.write(fdRef);
				}
			}
			Os.rename(replacementPath, linkPath);
			return true;
		} catch (IOException | ErrnoException e) {
			Log.w(TAG, "Cannot stage cfg reference " + link + " -> " + target, e);
			return false;
		} finally {
			if (replacement != null) replacement.delete();
		}
	}
	/** @return the bytes of a stand-in file whose content is "fd://N", or null. */
	private static byte[] readFdRef(String path) {
		FileInputStream in = null;
		try {
			File f = new File(path);
			long len = f.length();
			if (len < 6 || len > 64) return null;
			in = new FileInputStream(f);
			byte[] buf = new byte[(int) len];
			int off = 0;
			while (off < buf.length) {
				int n = in.read(buf, off, buf.length - off);
				if (n < 0) break;
				off += n;
			}
			if (off != buf.length) return null;
			if (buf[0] != 'f' || buf[1] != 'd' || buf[2] != ':'
					|| buf[3] != '/' || buf[4] != '/') return null;
			return buf;
		} catch (Exception e) {
			return null;
		} finally {
			try {
				if (in != null) in.close();
			} catch (IOException ignored) {
			}
		}
	}

	private static String directPathFor(Context c, Uri doc) {
		try {
			if (!"com.android.externalstorage.documents".equals(doc.getAuthority())) return null;
			String docId = DocumentsContract.getDocumentId(doc);
			if (docId == null) return null;
			int colon = docId.indexOf(':');
			if (colon < 0) return null;
			String volume = docId.substring(0, colon);
			String rel = docId.substring(colon + 1);
			if (volume.isEmpty() || volume.contains("/") || volume.contains("\\") || volume.contains("..")) return null;
			if (rel.equals("..") || rel.startsWith("../") || rel.endsWith("/..") || rel.contains("/../") || rel.contains("\\")) return null;
			String base;
			if ("primary".equalsIgnoreCase(volume)) {
				base = Environment.getExternalStorageDirectory().getAbsolutePath();
			} else if ("home".equalsIgnoreCase(volume)) {
				base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS).getAbsolutePath();
			} else {
				base = resolveVolumeRoot(c, volume);
			}
			return rel.isEmpty() ? base : base + "/" + rel;
		} catch (Exception e) {
			return null;
		}
	}

	private static String resolveVolumeRoot(Context c, String volume) {
		if (c != null) {
			File[] dirs = c.getExternalFilesDirs(null);
			if (dirs != null) {
				String marker = File.separator + "Android" + File.separator;
				String suffix = File.separator + volume;
				for (File d : dirs) {
					if (d == null) continue;
					String p = d.getAbsolutePath();
					int idx = p.indexOf(marker);
					if (idx > 0) {
						String root = p.substring(0, idx);
						if (root.endsWith(suffix)) return root;
					}
				}
			}
		}
		return File.separator + "storage" + File.separator + volume;
	}

	public static String displayName(Context c, Uri doc) {
		try {
			DocumentFile df = DocumentFile.fromSingleUri(c, doc);
			if (df != null && df.getName() != null) return df.getName();
		} catch (Exception ignored) {
		}
		String p = doc.getLastPathSegment();
		if (p == null) return doc.toString();
		int slash = p.lastIndexOf('/');
		return slash >= 0 ? p.substring(slash + 1) : p;
	}

	/** Friendly label for a stored soundfont entry (URI or path). */
	public static String prettyName(Context c, String stored) {
		if (stored == null) return "";
		String s = stored.startsWith("#") ? stored.substring(1) : stored;
		if (s.startsWith("content://")) {
			try {
				return displayName(c, Uri.parse(s));
			} catch (Exception e) {
				return s;
			}
		}
		int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
		return slash >= 0 ? s.substring(slash + 1) : s;
	}

	private static final class SummaryCache {
		final String raw;
		final String value;

		SummaryCache(String raw, String value) {
			this.raw = raw;
			this.value = value;
		}
	}

	private static volatile SummaryCache cachedSummary = null;


	/** Short summary of the currently enabled SoundFont(s) for the Studio Deck subtitle. */
	@SuppressWarnings("unchecked")
	public static String activeSummary(Context c) {
		if (c == null) return "";
		try {
			String raw = SettingsStorage.prefs(c).getString("tplusSoundfonts", "");
			if (raw == null || raw.isEmpty()) {
				cachedSummary = new SummaryCache("", "");

				return "";
			}
			SummaryCache snap = cachedSummary;
			if (snap != null && raw.equals(snap.raw)) {
				return snap.value;
			}
			Object obj = ObjectSerializer.deserialize(raw);
			if (!(obj instanceof java.util.List)) return "";
			java.util.List<?> list = (java.util.List<?>) obj;
			String first = null;
			int activeCount = 0;
			for (Object o : list) {
				if (!(o instanceof String)) continue;
				String entry = (String) o;
				if (entry.isEmpty() || entry.startsWith("#")) continue;
				if (first == null) first = prettyName(c, entry);
				activeCount++;
			}
			String summary = first == null ? "" : (activeCount > 1 ? first + " +" + (activeCount - 1) : first);
			cachedSummary = new SummaryCache(raw, summary);

			return summary;
		} catch (Exception ignored) {
			return "";
		}
	}

	public static String extensionOf(String name) {
		if (name == null) return "";
		int dot = name.lastIndexOf('.');
		if (dot < 0 || dot == name.length() - 1) return "";
		return name.substring(dot + 1).toLowerCase(Locale.US);
	}

	/**
	 * Invalidates cached materialization entries so subsequent {@link #resolveAll}
	 * or {@link #stageCfg} calls re-check storage metadata and re-open changed files.
	 * Active descriptors remain open until {@link #releaseAll()} so ongoing playback
	 * is never broken.
	 */
	public static synchronized void clearStagedCaches() {
		materialized.clear();
		cachedSummary = null;
	}

	/** Closes descriptors retired by earlier cache invalidations (safe after engine unload). */
	public static synchronized void releaseRetiredFds() {
		for (ParcelFileDescriptor p : retiredFds) {
			try {
				p.close();
			} catch (IOException ignored) {
			}
		}
		retiredFds.clear();
	}

	/** Releases every descriptor held for the engine. */
	public static synchronized void releaseAll() {
		for (ParcelFileDescriptor p : openFds.values()) {
			try {
				p.close();
			} catch (IOException ignored) {
			}
		}
		for (ParcelFileDescriptor p : retiredFds) {
			try {
				p.close();
			} catch (IOException ignored) {
			}
		}
		retiredFds.clear();
		openFds.clear();
		materialized.clear();
	}
}

