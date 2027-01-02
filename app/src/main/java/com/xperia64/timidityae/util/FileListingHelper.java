/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

import java.io.File;
import java.util.Arrays;

/**
 * Shared filesystem directory-listing helpers used by both
 * {@code FileBrowserDialog} and {@code FileBrowserFragment}.
 */
public final class FileListingHelper {

	private FileListingHelper() {}

	/** Returns the sorted directory entries, or {@code null} if {@code dir} cannot be listed. */
	public static File[] listSorted(File dir) {
		if (dir == null) return null;
		File[] files = dir.listFiles();
		if (files != null && files.length > 0) {
			Arrays.sort(files, new FileComparator());
		}
		return files;
	}

	/** Returns true when a parent {@code ../} row should be displayed for {@code currPath}. */
	public static boolean shouldShowParent(String currPath) {
		if (currPath == null) return false;
		if (currPath.matches(Globals.repeatedSeparatorString)) return false;
		String storage = File.separator + "storage";
		boolean atStorageRoot = currPath.equals(storage + File.separator) || currPath.equals(storage);
		return !(atStorageRoot && !new File(File.separator).canRead());
	}

	/** Resolves the readable parent directory path for a {@code ../} row. */
	public static String resolveParentPath(File dir) {
		if (dir != null && dir.getParent() != null && new File(dir.getParent()).canRead()) {
			return dir.getParent() + File.separator;
		}
		if (new File(File.separator).canRead()) {
			return File.separator;
		}
		return File.separator + "storage" + File.separator;
	}

	/** Returns true when {@code file} passes the hidden-file preference filter. */
	public static boolean isVisible(File file, boolean showHidden) {
		if (file == null) return false;
		return showHidden || !file.getName().startsWith(".");
	}

	/** Returns true when {@code file}'s extension matches the wildcard filter string. */
	public static boolean matchesExtension(File file, String allowedExtensions) {
		if (file == null || allowedExtensions == null) return false;
		String extension = Globals.getFileExtension(file);
		return extension != null && allowedExtensions.contains("*" + extension + "*");
	}
}
