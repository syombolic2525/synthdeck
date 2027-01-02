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
import android.net.Uri;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.util.Log;

import androidx.documentfile.provider.DocumentFile;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Locale;

public class DocumentFileUtils {

	/**
	 * The DocumentFileUtils class is used to simplify some operations related to API21+'s external storage access.
	 */

	public static Uri docFileDevice = null;

	private static final String TAG = "TimidityAE Globals";

	private static String fixRepeatedSeparator(String filename) {
		return filename == null ? "" : filename.replaceAll(Globals.repeatedSeparatorString, File.separator);
	}

	private static String ensureTrailingSeparator(String path) {
		if (path == null || path.isEmpty()) return File.separator;
		return path.endsWith("/") ? path : (path + "/");
	}

	private static String normalizeSlashes(String path) {
		if (path == null) return "";
		String fixed = fixRepeatedSeparator(path).replace('\\', '/');
		while (fixed.contains("//")) {
			fixed = fixed.replace("//", "/");
		}
		return fixed;
	}

	private static ArrayList<String> splitSafeRelative(String rel) {
		ArrayList<String> parts = new ArrayList<>();
		if (rel == null || rel.isEmpty()) return parts;
		for (String seg : normalizeSlashes(rel).split("/")) {
			if (seg == null || seg.isEmpty() || ".".equals(seg)) continue;
			if ("..".equals(seg)) return null;
			parts.add(seg);
		}
		return parts;
	}

	/**
	 * Matches {@code filePath} against the full {@code rootPrefix} and returns
	 * the remaining relative path segments, or {@code null} if {@code filePath}
	 * does not reside strictly under {@code rootPrefix} or contains {@code ..}.
	 */
	static String[] relativeSegmentsFromPrefix(String filePath, String rootPrefix) {
		if (filePath == null || rootPrefix == null || rootPrefix.isEmpty()) return null;
		String normFile = normalizeSlashes(filePath);
		String normRoot = ensureTrailingSeparator(normalizeSlashes(rootPrefix));
		if (normFile.length() < normRoot.length()) {
			// Check exact match with root (ignoring trailing slash on filePath)
			String trimmedRoot = normRoot.length() > 1
					? normRoot.substring(0, normRoot.length() - 1)
					: normRoot;
			if (normFile.equalsIgnoreCase(trimmedRoot)) {
				return new String[0];
			}
			return null;
		}
		String fileHead = normFile.substring(0, normRoot.length());
		if (!fileHead.equals(normRoot) && !fileHead.equalsIgnoreCase(normRoot)) {
			return null;
		}
		String remainder = normFile.substring(normRoot.length());
		ArrayList<String> parts = splitSafeRelative(remainder);
		if (parts == null) return null;
		return parts.toArray(new String[0]);
	}

	private static String[] parseTreeDocId(Uri treeUri) {
		if (treeUri == null) return null;
		String treeDocId;
		try {
			treeDocId = DocumentsContract.getTreeDocumentId(treeUri);
		} catch (IllegalArgumentException e) {
			return null;
		}
		if (treeDocId == null) return null;
		int colon = treeDocId.indexOf(':');
		if (colon < 0) return new String[]{"", treeDocId};
		return new String[]{treeDocId.substring(0, colon), treeDocId.substring(colon + 1)};
	}

	private static String resolveTreeRootPrefix(Context c, Uri treeUri, String filename) {
		String[] parsed = parseTreeDocId(treeUri);
		if (parsed == null) return null;
		String volume = parsed[0];
		String treeRel = parsed[1];
		ArrayList<String> treeRelParts = splitSafeRelative(treeRel);
		if (treeRelParts == null) return null;

		String matchedRoot = null;
		String[] ext = getExternalFilePaths(c, filename);
		String volumeRoot = (ext != null && ext.length >= 2) ? normalizeSlashes(ext[1]) : "";
		if (!volumeRoot.isEmpty()) volumeRoot = ensureTrailingSeparator(volumeRoot);

		if ("primary".equalsIgnoreCase(volume)) {
			String primaryRoot = ensureTrailingSeparator(
					normalizeSlashes(Environment.getExternalStorageDirectory().getAbsolutePath()));
			if (relativeSegmentsFromPrefix(filename, primaryRoot) != null) {
				matchedRoot = primaryRoot;
			} else if (!volumeRoot.isEmpty()) {
				matchedRoot = volumeRoot;
			}
		} else if ("home".equalsIgnoreCase(volume)) {
			String homeRoot = ensureTrailingSeparator(
					normalizeSlashes(Environment.getExternalStoragePublicDirectory(
							Environment.DIRECTORY_DOCUMENTS).getAbsolutePath()));
			if (relativeSegmentsFromPrefix(filename, homeRoot) != null) {
				matchedRoot = homeRoot;
			}
		} else if (!volume.isEmpty()) {
			if (!volumeRoot.isEmpty()
					&& volumeRoot.toLowerCase(Locale.ROOT).endsWith("/" + volume.toLowerCase(Locale.ROOT) + "/")) {
				matchedRoot = volumeRoot;
			} else {
				return null;
			}
		} else {
			if (!volumeRoot.isEmpty()) {
				matchedRoot = volumeRoot;
			}
		}
		if (matchedRoot == null || matchedRoot.isEmpty()) return null;
		StringBuilder fullPrefix = new StringBuilder(matchedRoot);
		for (String seg : treeRelParts) {
			fullPrefix.append(seg).append('/');
		}
		return fullPrefix.toString();
	}

	private static String[] resolveRelativeSegments(Context c, Uri treeUri, String filename) {
		String fullPrefix = resolveTreeRootPrefix(c, treeUri, filename);
		if (fullPrefix == null) return null;
		return relativeSegmentsFromPrefix(filename, fullPrefix);
	}

	public static boolean tryToDeleteFile(Context c, String filename) {
		if (c == null || filename == null) return false;
		filename = fixRepeatedSeparator(filename);
		if (docFileDevice != null) {
			try {
				String[] rel = resolveRelativeSegments(c, docFileDevice, filename);
				if (rel != null && rel.length > 0) {
					DocumentFile df = DocumentFile.fromTreeUri(c, docFileDevice);
					for (String seg : rel) {
						if (df == null) break;
						df = df.findFile(seg);
					}
					// Why on earth is DocumentFile's delete method recursive by default?
					// Seriously. I wiped my sd card twice because of this.
					if (df != null && df.isFile() && !df.isDirectory() && df.delete()) {
						return true;
					} else {
						Log.e(TAG, "Delete file error (file not found)");
					}
				}
			} catch (SecurityException | IllegalArgumentException e) {
				Log.w(TAG, "Delete file error (SAF permission/URI)", e);
			}
		}
		File direct = new File(filename);
		if (direct.exists()) {
			return direct.delete();
		}
		return false;
	}

	public static boolean tryToCreateFile(Context context, String filename, String mimetype) {
		if (context == null || filename == null) return false;
		filename = fixRepeatedSeparator(filename);
		if (!(new File(filename).exists())) {
			if (docFileDevice != null) {
				try {
					String[] rel = resolveRelativeSegments(context, docFileDevice, filename);
					if (rel == null || rel.length == 0) return false;
					DocumentFile df = DocumentFile.fromTreeUri(context, docFileDevice);
					if (df == null) return false;
					for (int i = 0; i < rel.length - 1; i++) {
						df = df.findFile(rel[i]);
						if (df == null) {
							Log.e(TAG, "Create file error.");
							return false;
						}
					}
					String leaf = rel[rel.length - 1];
					if (leaf.isEmpty()) return false;
					if (df.findFile(leaf) != null) return true;
					return df.createFile(mimetype, leaf) != null;
				} catch (SecurityException | IllegalArgumentException e) {
					Log.w(TAG, "Create file error (SAF permission/URI)", e);
					return false;
				}
			} else {
				try {
					return new File(filename).createNewFile();
				} catch (IOException e) {
					Log.w(TAG, "Create file error", e);
					return false;
				}
			}
		}
		return true; // I guess if it exists already it's technically created
	}

	private static boolean renameDocumentFile23(Context context, String from, String subTo) {
		if (context == null || from == null || subTo == null) return false;
		if (docFileDevice == null)
			return false;
		from = fixRepeatedSeparator(from);
		subTo = fixRepeatedSeparator(subTo);
		DocumentFile in;
		DocumentFile out;
		try {
			String[] inRel = resolveRelativeSegments(context, docFileDevice, from);
			if (inRel == null || inRel.length == 0) return false;
			in = DocumentFile.fromTreeUri(context, docFileDevice);
			if (in == null) return false;
			for (String seg : inRel) {
				in = in.findFile(seg);
				if (in == null) {
					Log.e(TAG, "Rename file error.");
					return false;
				}
			}
			if (!in.isFile() || in.isDirectory()) return false;

			ArrayList<String> outParts = splitSafeRelative(subTo);
			if (outParts == null || outParts.isEmpty()) return false;

			// Callers pass paths relative to either the volume root or the tree root.
			// Strip the tree root relative prefix when present to avoid duplicating folders.
			String[] parsedTree = parseTreeDocId(docFileDevice);
			if (parsedTree != null) {
				ArrayList<String> treeParts = splitSafeRelative(parsedTree[1]);
				if (treeParts != null && !treeParts.isEmpty() && outParts.size() > treeParts.size()) {
					boolean matchesPrefix = true;
					for (int i = 0; i < treeParts.size(); i++) {
						if (!treeParts.get(i).equals(outParts.get(i))) {
							matchesPrefix = false;
							break;
						}
					}
					if (matchesPrefix) {
						outParts = new ArrayList<>(outParts.subList(treeParts.size(), outParts.size()));
					}
				}
			}
			if (outParts.isEmpty()) return false;

			out = DocumentFile.fromTreeUri(context, docFileDevice);
			if (out == null) return false;
			for (int i = 0; i < outParts.size() - 1; i++) {
				DocumentFile child = out.findFile(outParts.get(i));
				if (child != null) {
					out = child;
				} else {
					out = out.createDirectory(outParts.get(i));
					if (out == null) return false;
				}
			}
			String targetName = outParts.get(outParts.size() - 1);
			if (out.findFile(targetName) != null) {
				Log.w(TAG, "Rename destination already exists: " + targetName);
				return false;
			}
			out = out.createFile("application/octet-stream", targetName);
			if (out == null) return false;
		} catch (SecurityException | IllegalArgumentException e) {
			Log.w(TAG, "Rename file error (SAF permission/URI)", e);
			return false;
		}

		boolean copied = false;
		try (InputStream rawIn = context.getContentResolver().openInputStream(in.getUri());
		     OutputStream rawOut = context.getContentResolver().openOutputStream(out.getUri())) {
			if (rawIn == null || rawOut == null) return false;
			byte[] buf = new byte[65536];
			int read;
			while ((read = rawIn.read(buf)) != -1) {
				rawOut.write(buf, 0, read);
			}
			rawOut.flush();
			copied = true;
		} catch (IOException | SecurityException | IllegalArgumentException e) {
			Log.w(TAG, "Rename copy error", e);
			copied = false;
		} finally {
			if (!copied) {
				try { out.delete(); } catch (Exception ignored) {}
			}
		}
		if (!copied) return false;
		try {
			in.delete();
		} catch (SecurityException | IllegalArgumentException e) {
			Log.w(TAG, "Delete source error after rename", e);
		}
		return true;
	}

	public static boolean renameDocumentFile(final Context context, final String from, final String subTo) {
		return renameDocumentFile23(context, from, subTo);
	}

	/**
	 * This method attempts to find the temporary folder on the filesystem containing parent.
	 *
	 * @param context the android context
	 * @param parent  the file/folder we want to find the storage device of
	 * @return String array in the form {Package-writable 'files' folder, Best guess at the path to the root of the storage device}
	 */
	public static String[] getExternalFilePaths(Context context, String parent) {
		if (context == null || parent == null) return null;

		parent = fixRepeatedSeparator(parent);
		String probablyTheDirectory = "";
		String probablyTheRoot = "";
		File par = new File(parent);
		String absoluteParent = par.getAbsolutePath();
		// Ensure that this ends with a separator
		// This helps edge cases such as files on root directories of filesystems.
		// Where we have folders like /storage/sdcard/ and /storage/sdcard1/
		if (!absoluteParent.endsWith(File.separator)) {
			absoluteParent = absoluteParent + File.separator;
		}
		File[] exf = context.getExternalFilesDirs(null);
		if (exf == null) return new String[]{probablyTheDirectory, probablyTheRoot};
		for (File f : exf) {
			if (f != null) {
				String ex = f.getAbsolutePath();
				if (!ex.contains("Android")) {
					continue;
				}
				int androidIdx = ex.indexOf("/Android/");
				if (androidIdx < 0) continue;
				ex = ex.substring(0, androidIdx + 1);
				String ss1;
				String ss2;
				int lastmatch = 1;
				while (lastmatch < absoluteParent.length() && lastmatch < ex.length()) {
					ss1 = ex.substring(0, lastmatch + 1);
					ss2 = absoluteParent.substring(0, lastmatch + 1);
					if (ss1.equals(ss2)) {
						lastmatch++;
					} else {
						break;
					}
				}
				if (lastmatch < ex.length()) {
					continue;
				}
				String theRoot = absoluteParent.substring(0, lastmatch);
				File testFile = new File(theRoot);
				// The root must have the path of a folder, exist, and actually be a folder
				if (theRoot.endsWith(File.separator) && testFile.exists() && testFile.isDirectory()) {
					probablyTheDirectory = f.getAbsolutePath();
					probablyTheRoot = theRoot;
					break;
				}
			}
		}
		String[] rets = new String[2];
		rets[0] = probablyTheDirectory;
		rets[1] = probablyTheRoot;
		return rets;
	}

}
