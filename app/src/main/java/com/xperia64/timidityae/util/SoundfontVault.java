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
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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

	/** Extensions the engine or the sfArk extractor can actually consume. */
	public static final String[] SUPPORTED_EXT = {"sf2", "sfark", "sf3", "sfz", "dls", "cfg", "pat"};

	private static final Map<String, ParcelFileDescriptor> openFds = new HashMap<>();
	/**
	 * Descriptors retired by a re-stage. They stay open until the process ends
	 * on purpose: a stand-in file written for an earlier stage may still be on
	 * disk (the staged config, a copy made before the rename) and closing the
	 * old descriptor would turn it into a dangling "fd://N" that the engine
	 * reads as an empty SoundFont instead of failing loudly.
	 */
	private static final List<ParcelFileDescriptor> retiredFds = new ArrayList<>();
	private static final Map<String, File> materialized = new HashMap<>();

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
		if (tree == null) return false;
		try {
			c.getContentResolver().takePersistableUriPermission(tree,
					Intent.FLAG_GRANT_READ_URI_PERMISSION);
		} catch (SecurityException e) {
			Log.w(TAG, "takePersistableUriPermission failed", e);
		}
		String label = null;
		try {
			DocumentFile df = DocumentFile.fromTreeUri(c, tree);
			if (df != null) label = df.getName();
		} catch (Exception ignored) {
		}
		prefs(c).edit().putString(KEY_TREE, tree.toString())
				.putString(KEY_TREE_LABEL, label).apply();
		return hasReadPermission(c, tree);
	}

	public static void clearLibraryTree(Context c) {
		Uri old = getLibraryTree(c);
		if (old != null) {
			try {
				c.getContentResolver().releasePersistableUriPermission(old,
						Intent.FLAG_GRANT_READ_URI_PERMISSION);
			} catch (Exception ignored) {
			}
		}
		prefs(c).edit().remove(KEY_TREE).remove(KEY_TREE_LABEL).apply();
	}

	// ------------------------------------------------------------------
	// Folder picker plumbing
	// ------------------------------------------------------------------

	public static final int REQ_PICK_TREE = 51234;
	private static Runnable pendingPickerCallback;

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
			Toast.makeText(a, "No file manager available to pick a folder", Toast.LENGTH_LONG).show();
			pendingPickerCallback = null;
		}
	}

	/**
	 * Call this first from every Activity's onActivityResult.
	 *
	 * @return true when the result belonged to the library picker.
	 */
	public static boolean handleActivityResult(Activity a, int requestCode, int resultCode, Intent data) {
		if (requestCode != REQ_PICK_TREE) return false;
		Runnable cb = pendingPickerCallback;
		pendingPickerCallback = null;
		if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
			boolean ok = setLibraryTree(a, data.getData());
			Toast.makeText(a, ok ? "SoundFont folder saved" : "Could not keep access to that folder",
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
		if (lower.endsWith(".sfark.exe")) return true;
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
		ArrayList<Entry> out = new ArrayList<>();
		Uri tree = getLibraryTree(c);
		if (tree == null) return out;
		DocumentFile root;
		try {
			root = DocumentFile.fromTreeUri(c, tree);
		} catch (Exception e) {
			Log.w(TAG, "Cannot open library tree", e);
			return out;
		}
		if (root == null) return out;
		walk(root, "", 0, out);
		describe(c, out);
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

	private static void walk(DocumentFile dir, String prefix, int depth, List<Entry> out) {
		if (depth > MAX_DEPTH || out.size() >= MAX_ENTRIES) return;
		DocumentFile[] children;
		try {
			children = dir.listFiles();
		} catch (Exception e) {
			return;
		}
		if (children == null) return;
		for (DocumentFile f : children) {
			if (out.size() >= MAX_ENTRIES) return;
			String name = f.getName();
			if (name == null) continue;
			String rel = prefix.isEmpty() ? name : prefix + "/" + name;
			if (f.isDirectory()) {
				walk(f, rel, depth + 1, out);
			} else if (isSupportedName(name)) {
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
		for (String s : stored) {
			if (s == null) continue;
			boolean disabled = s.startsWith("#");
			String raw = disabled ? s.substring(1) : s;
			String resolved;
			try {
				resolved = enginePathFor(c, raw);
			} catch (Exception e) {
				Log.w(TAG, "Cannot resolve soundfont " + raw, e);
				resolved = null;
			}
			if (resolved == null) {
				Log.w(TAG, "Skipping unresolvable soundfont: " + raw);
				skipped++;
				skippedName = prettyName(c, raw);
				continue;
			}
			out.add(disabled ? "#" + resolved : resolved);
		}
		lastSkippedCount = skipped;
		lastSkippedName = skippedName;
		return out;
	}

	/** Turns a stored entry (URI or path) into something the engine can open. */
	public static String enginePathFor(Context c, String stored) {
		if (stored == null || stored.isEmpty()) return null;
		if (stored.startsWith("content://")) {
			if (isCfgName(prettyName(c, stored))) {
				String staged = stageCfg(c, stored);
				if (staged != null) return staged;
			}
			return materialize(c, Uri.parse(stored));
		}
		if (stored.startsWith("/")) {
			File direct = new File(stored);
			if (direct.canRead()) return stored;
			// Legacy absolute path that this process can no longer read:
			// try to find it inside a renamed/moved library tree.
			String name = direct.getName();
			List<Entry> lib = listLibrary(c);
			for (Entry e : lib) {
				if (e.name.equalsIgnoreCase(name)) {
					if (isCfgName(e.name)) {
						String staged = stageCfg(c, e.uri);
						if (staged != null) return staged;
					}
					return materialize(c, Uri.parse(e.uri));
				}
			}
			return null;
		}
		// Bare relative name inside the library.
		for (Entry e : listLibrary(c)) {
			if (e.relativePath.equalsIgnoreCase(stored) || e.name.equalsIgnoreCase(stored)) {
				return materialize(c, Uri.parse(e.uri));
			}
		}
		return null;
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
	public static synchronized String materialize(Context c, Uri doc) {
		String key = doc.toString();
		File existing = materialized.get(key);
		if (existing != null && existing.exists()) return existing.getAbsolutePath();

		String ext = extensionOf(displayName(c, doc));
		String id = sha1(key);
		File link = new File(linkDir(c), id + (ext.isEmpty() ? "" : "." + ext));

		// If the provider exposes a real path (external storage volume) and we
		// are allowed to read it directly, prefer the plain path: zero copies,
		// zero descriptors, and the engine's own file handling is happiest.
		String directPath = directPathFor(c, doc);
		if (directPath != null) {
			File direct = new File(directPath);
			if (direct.canRead()) {
				materialized.put(key, direct);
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
				materialized.put(key, copy);
				return copy.getAbsolutePath();
			}
			return null;
		}

		if (link.exists() && !link.delete()) {
			Log.w(TAG, "Cannot refresh link " + link);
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
		materialized.put(key, link);
		return link.getAbsolutePath();
	}
	/** Writes the tiny {@code fd://N} stand-in the native file layer understands. */
	private static boolean writeFdRef(File ref, int fd) {
		FileOutputStream fos = null;
		try {
			// Replace whatever is there (including a stale symlink) rather than
			// writing through it into the file it points at.
			Os.remove(ref.getAbsolutePath());
		} catch (Exception ignored) {
		}
		try {
			fos = new FileOutputStream(ref);
			fos.write(("fd://" + fd + "\n").getBytes("US-ASCII"));
			return true;
		} catch (IOException e) {
			Log.w(TAG, "Cannot write descriptor reference " + ref, e);
			return false;
		} finally {
			try {
				if (fos != null) fos.close();
			} catch (IOException ignored) {
			}
		}
	}

	private static File copyToAppStorage(Context c, Uri doc, String id, String ext) {
		File dir = new File(c.getFilesDir(), "sf-cache");
		if (!dir.isDirectory() && !dir.mkdirs()) return null;
		File out = new File(dir, id + (ext.isEmpty() ? "" : "." + ext));
		InputStream in = null;
		FileOutputStream fos = null;
		try {
			in = c.getContentResolver().openInputStream(doc);
			if (in == null) return null;
			fos = new FileOutputStream(out);
			byte[] buf = new byte[1 << 16];
			int n;
			while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
			fos.flush();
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
	 * directory we can hand to the engine, so this builds a small app-private
	 * one: a copy of the config plus a link to every file it references. The
	 * fonts themselves are never copied.
	 *
	 * @return absolute path of the staged config, or null when unreadable.
	 */
	public static String stageCfg(Context c, String stored) {
		return stageCfgInternal(c, stored, new java.util.HashSet<String>(), 0);
	}

	private static String stageCfgInternal(Context c, String stored, java.util.Set<String> seen, int depth) {
		if (stored == null || stored.isEmpty() || depth > 8 || !seen.add(stored)) return null;
		String cfgName = prettyName(c, stored);
		if (cfgName == null || cfgName.isEmpty()) cfgName = "config.cfg";
		File dir = new File(c.getFilesDir(), "sf-cfg/" + sha1(stored));
		if (!dir.isDirectory() && !dir.mkdirs()) {
			Log.w(TAG, "Cannot create cfg staging directory " + dir);
			return null;
		}
		byte[] raw = readAllBytes(c, stored);
		if (raw == null) {
			Log.w(TAG, "Cannot read config " + stored);
			return null;
		}
		String text = TextDecoder.decode(raw, 0, raw.length);
		File stagedCfg = new File(dir, cfgName);
		FileOutputStream fos = null;
		try {
			fos = new FileOutputStream(stagedCfg);
			fos.write(text.getBytes("UTF-8"));
		} catch (IOException e) {
			Log.w(TAG, "Cannot write staged config " + stagedCfg, e);
			return null;
		} finally {
			try {
				if (fos != null) fos.close();
			} catch (IOException ignored) {
			}
		}
		List<Entry> lib = listLibrary(c);
		String cfgDir = relativeDirOf(lib, stored);
		for (String ref : referencedFiles(text)) {
			if (ref.isEmpty() || ref.startsWith("/") || ref.startsWith("#")) continue;
			Entry match = findEntry(lib, cfgDir, ref);
			if (match == null) {
				Log.w(TAG, "Config references a file that is not in the library: " + ref);
				continue;
			}
			String target = isCfgName(match.name)
					? stageCfgInternal(c, match.uri, seen, depth + 1)
					: materialize(c, Uri.parse(match.uri));
			if (target == null) continue;
			linkInto(dir, ref, target);
		}
		return stagedCfg.getAbsolutePath();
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
			int n;
			while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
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

	/** Directives whose first argument is a file name. */
	private static final String[] FILE_DIRECTIVES =
			{"%font", "%sample", "source", "trysource", "soundfont", "bank", "drumset"};

	/**
	 * Extracts the relative file names a config mentions: both the plain
	 * directive form ("source x.cfg", "%font x.sf2 0 0") and the GUS element
	 * form ("0 %font x.sf2 0 0", "0 x.pat"). Numeric arguments are skipped.
	 */
	public static List<String> referencedFiles(String text) {
		ArrayList<String> out = new ArrayList<>();
		if (text == null) return out;
		for (String line : text.split("\r?\n")) {
			String trimmed = line.trim();
			if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
			int hash = trimmed.indexOf(" #");
			if (hash > 0) trimmed = trimmed.substring(0, hash).trim();
			String[] tok = tokenize(trimmed);
			if (tok.length < 2) continue;
			int start = isNumber(tok[0]) ? 1 : 0;
			if (start >= tok.length) continue;
			String file = null;
			String d = tok[start];
			if (isFileDirective(d)) {
				if (start + 1 < tok.length) file = tok[start + 1];
			} else if (start == 1 && !isFileDirective(tok[0])) {
				// GUS element line: "<program> <patch-file> [options]".
				file = d;
			}
			if (file == null || file.isEmpty() || isNumber(file) || file.startsWith("#")) continue;
			if (!out.contains(file)) out.add(file);
		}
		return out;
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

	/** Splits a config line into tokens, honouring "quoted strings". */
	static String[] tokenize(String line) {
		ArrayList<String> out = new ArrayList<>();
		StringBuilder cur = new StringBuilder();
		char quote = 0;
		for (int i = 0; i < line.length(); i++) {
			char ch = line.charAt(i);
			if (quote != 0) {
				if (ch == quote) quote = 0;
				else cur.append(ch);
			} else if (ch == '"' || ch == '\'') {
				quote = ch;
			} else if (ch == ' ' || ch == '\t') {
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

	private static String relativeDirOf(List<Entry> lib, String stored) {
		for (Entry e : lib) {
			if (e.uri.equals(stored)) {
				int slash = e.relativePath.lastIndexOf('/');
				return slash > 0 ? e.relativePath.substring(0, slash) : "";
			}
		}
		return "";
	}

	private static Entry findEntry(List<Entry> lib, String dirPrefix, String ref) {
		String want = ref.replace('\\', '/');
		String full = (dirPrefix == null || dirPrefix.isEmpty()) ? want : dirPrefix + "/" + want;
		int slash = want.lastIndexOf('/');
		String baseName = slash >= 0 ? want.substring(slash + 1) : want;
		Entry byName = null;
		for (Entry e : lib) {
			if (e.relativePath.equalsIgnoreCase(full)) return e;
			if (byName == null && e.name.equalsIgnoreCase(baseName)) byName = e;
		}
		return byName;
	}

	private static void linkInto(File dir, String ref, String target) {
		String rel = ref.replace('\\', '/');
		while (rel.startsWith("/")) rel = rel.substring(1);
		File link = new File(dir, rel);
		try {
			String baseCanon = dir.getCanonicalPath() + File.separator;
			String linkCanon = link.getCanonicalPath();
			if (!linkCanon.startsWith(baseCanon)) {
				Log.w(TAG, "Refusing path-traversal reference in cfg: " + ref);
				return;
			}
		} catch (IOException e) {
			Log.w(TAG, "Cannot canonicalize cfg reference: " + ref, e);
			return;
		}
		File parent = link.getParentFile();
		if (parent != null && !parent.isDirectory() && !parent.mkdirs()) return;
		if (link.exists()) {
			try {
				Os.remove(link.getAbsolutePath());
			} catch (ErrnoException ignored) {
			}
		}
		// A descriptor reference is a tiny text file; copy its content so the
		// config's plain relative name ("%font ESFM.SF2 0 0") resolves to the
		// live descriptor instead of a path the process cannot re-open.
		byte[] fdRef = readFdRef(target);
		if (fdRef != null) {
			FileOutputStream fos = null;
			try {
				fos = new FileOutputStream(link);
				fos.write(fdRef);
			} catch (IOException e) {
				Log.w(TAG, "Cannot write descriptor reference " + link, e);
			} finally {
				try {
					if (fos != null) fos.close();
				} catch (IOException ignored) {
				}
			}
			return;
		}
		try {
			Os.symlink(target, link.getAbsolutePath());
		} catch (ErrnoException e) {
			// Copying the font would defeat the point of the library folder,
			// so leave the reference unresolved and let the engine report it.
			Log.w(TAG, "Cannot link " + link + " -> " + target, e);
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
			String base;
			if ("primary".equalsIgnoreCase(volume)) {
				base = Environment.getExternalStorageDirectory().getAbsolutePath();
			} else {
				base = "/storage/" + volume;
			}
			return base + "/" + rel;
		} catch (Exception e) {
			return null;
		}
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

	/** Short summary of the currently enabled SoundFont(s) for the Studio Deck subtitle. */
	@SuppressWarnings("unchecked")
	public static String activeSummary(Context c) {
		if (c == null) return "";
		try {
			String raw = SettingsStorage.prefs(c).getString("tplusSoundfonts", "");
			if (raw == null || raw.isEmpty()) return "";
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
			if (first == null) return "";
			return activeCount > 1 ? first + " +" + (activeCount - 1) : first;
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

