/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.system.Os;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Stages SAF documents for the native engine without copying them: the
 * returned path is a tiny file whose content is {@code fd://N}, which the
 * native file layer resolves by duplicating the descriptor the app holds.
 *
 * The batch exporter uses this for its MIDI inputs. Unlike SoundfontVault's
 * long-lived store, this one is deliberately short-lived: release() closes
 * the descriptor and removes the token as soon as one file is rendered, so a
 * hundred-file batch does not accumulate a hundred descriptors.
 */
public final class DocStage {
	private static final String TAG = "DocStage";
	private static final Map<String, ParcelFileDescriptor> openFds = new HashMap<>();
	private static final Map<String, File> refs = new HashMap<>();
	private static final int COPY_BUFFER = 64 * 1024;

	private DocStage() {
	}

	/** @return an engine-openable path for the document, or null on failure. */
	private static final java.util.Set<String> copiedDocuments = new java.util.HashSet<>();

	/** Reopen the original document independently when the score display needs to read it. */
	public static synchronized Uri documentForPath(String path) {
		if (path == null) return null;
		for (java.util.Map.Entry<String, File> entry : refs.entrySet())
			if (entry.getValue().getAbsolutePath().equals(path)) return Uri.parse(entry.getKey());
		return null;
	}

	public static synchronized String stage(Context c, Uri doc) {
		if (c == null || doc == null) return null;
		String key = doc.toString();
		File existing = refs.get(key);
		if (existing != null && existing.exists() && (openFds.containsKey(key) || copiedDocuments.contains(key))) {
			return existing.getAbsolutePath();
		}
		File dir = new File(c.getCacheDir(), "docstage");
		if (!dir.exists() && !dir.mkdirs()) {
			Log.w(TAG, "Cannot create " + dir);
			return null;
		}
		String ext = extensionOf(displayName(c, doc));
		File ref = new File(dir, sha1(key) + ext);

		ParcelFileDescriptor pfd;
		try {
			pfd = c.getContentResolver().openFileDescriptor(doc, "r");
		} catch (Exception e) {
			Log.w(TAG, "openFileDescriptor failed for " + doc, e);
			return null;
		}
		if (pfd == null) return null;

		boolean seekable = true;
		try {
			// Pipes (cloud/zip providers) answer ESPIPE; the engine needs to
			// seek inside a MIDI file, so those fall back to a small copy.
			Os.lseek(pfd.getFileDescriptor(), 0, 1 /* SEEK_CUR */);
		} catch (Exception e) {
			seekable = false;
		}
		if (!seekable) {
			closeQuietly(pfd);
			if (!copyTo(c, doc, ref)) {
				deleteQuietly(ref);
				return null;
			}
			ParcelFileDescriptor stale = openFds.remove(key);
			if (stale != null) closeQuietly(stale);
			copiedDocuments.add(key);
			refs.put(key, ref);
			return ref.getAbsolutePath();
		}
		if (!writeFdRef(ref, pfd.getFd())) {
			closeQuietly(pfd);
			return null;
		}
		copiedDocuments.remove(key);
		ParcelFileDescriptor previous = openFds.put(key, pfd);
		if (previous != null) closeQuietly(previous);
		refs.put(key, ref);
		return ref.getAbsolutePath();
	}

	/** Closes the descriptor behind the token and removes the token/copy. */
	public static synchronized void release(Uri doc) {
		if (doc == null) return;
		String key = doc.toString();
		ParcelFileDescriptor p = openFds.remove(key);
		if (p != null) closeQuietly(p);
		copiedDocuments.remove(key);
		File f = refs.remove(key);
		if (f != null) deleteQuietly(f);
	}

	public static synchronized void releaseAll() {
		for (ParcelFileDescriptor p : openFds.values()) closeQuietly(p);
		openFds.clear();
		for (File f : refs.values()) deleteQuietly(f);
		refs.clear();
		copiedDocuments.clear();
	}

	private static boolean writeFdRef(File ref, int fd) {
		FileOutputStream fos = null;
		try {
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

	private static boolean copyTo(Context c, Uri doc, File dst) {
		InputStream in = null;
		FileOutputStream out = null;
		try {
			in = c.getContentResolver().openInputStream(doc);
			if (in == null) return false;
			out = new FileOutputStream(dst);
			byte[] buf = new byte[COPY_BUFFER];
			int n;
			while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
			out.flush();
			return true;
		} catch (Exception e) {
			Log.w(TAG, "Cannot copy " + doc, e);
			return false;
		} finally {
			try {
				if (in != null) in.close();
			} catch (IOException ignored) {
			}
			try {
				if (out != null) out.close();
			} catch (IOException ignored) {
			}
		}
	}

	private static String displayName(Context c, Uri doc) {
		Cursor cur = null;
		try {
			cur = c.getContentResolver().query(doc, new String[]{OpenableColumns.DISPLAY_NAME},
					null, null, null);
			if (cur != null && cur.moveToFirst()) {
				return cur.getString(0);
			}
		} catch (Exception ignored) {
		} finally {
			if (cur != null) cur.close();
		}
		String last = doc.getLastPathSegment();
		return last == null ? "" : last;
	}

	private static String extensionOf(String name) {
		if (name == null) return "";
		int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
		int dot = name.lastIndexOf('.');
		if (dot <= slash || dot == name.length() - 1) return "";
		String ext = name.substring(dot).toLowerCase(Locale.US);
		return ext.length() <= 12 ? ext : "";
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

	private static void closeQuietly(ParcelFileDescriptor p) {
		try {
			p.close();
		} catch (IOException ignored) {
		}
	}

	private static void deleteQuietly(File f) {
		try {
			Os.remove(f.getAbsolutePath());
		} catch (Exception ignored) {
		}
	}
}
