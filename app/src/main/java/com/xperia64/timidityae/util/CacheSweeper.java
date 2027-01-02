/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

import android.content.Context;
import android.util.Log;

import com.xperia64.timidityae.JNIHandler;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bounded background cleanup for app-private staging and export caches.
 */
public final class CacheSweeper {
	private static final String TAG = "CacheSweeper";

	public static final long MUSIC_DOCS_MAX_BYTES = 512L * 1024L * 1024L;
	public static final long MUSIC_DOCS_MIN_AGE_MS = 5L * 60L * 1000L;
	public static final long WAV_TMP_MIN_AGE_MS = 60L * 60L * 1000L;
	public static final long SF_CACHE_MIN_AGE_MS = 24L * 60L * 60L * 1000L;

	private static final AtomicBoolean STARTED = new AtomicBoolean(false);

	private CacheSweeper() {}

	/**
	 * Deletes oldest regular files under {@code dir} until the remaining total size
	 * is at or below {@code maxBytes}. Files modified within {@code minAgeMs} of
	 * {@code nowMs} are never deleted.
	 *
	 * @return total bytes deleted
	 */
	public static long sweepLruDir(File dir, long maxBytes, long minAgeMs, long nowMs) {
		return sweepLruDir(dir, maxBytes, minAgeMs, nowMs, null);
	}

	static long sweepLruDir(File dir, long maxBytes, long minAgeMs, long nowMs, Set<String> skipPaths) {
		if (dir == null || !dir.isDirectory() || maxBytes < 0L) return 0L;
		ArrayList<File> files = new ArrayList<>();
		ArrayList<File> subDirs = new ArrayList<>();
		collectEntries(dir, files, subDirs);

		long totalBytes = 0L;
		for (File f : files) {
			totalBytes += Math.max(0L, f.length());
		}
		if (totalBytes <= maxBytes) return 0L;

		Collections.sort(files, new Comparator<File>() {
			@Override
			public int compare(File a, File b) {
				int cmp = Long.compare(a.lastModified(), b.lastModified());
				if (cmp != 0) return cmp;
				return a.getAbsolutePath().compareTo(b.getAbsolutePath());
			}
		});

		long deletedBytes = 0L;
		for (File f : files) {
			if (totalBytes <= maxBytes) break;
			if (isSkipped(f, skipPaths)) continue;
			long age = nowMs - f.lastModified();
			if (age < minAgeMs) continue;
			long len = Math.max(0L, f.length());
			if (f.delete()) {
				totalBytes -= len;
				deletedBytes += len;
			}
		}
		removeEmptySubDirs(subDirs);
		return deletedBytes;
	}

	/**
	 * Deletes regular files under {@code dir} matching {@code suffixOrNull} (or all
	 * files when null) whose modification age is at least {@code minAgeMs}.
	 *
	 * @return total bytes deleted
	 */
	public static long sweepStaleFiles(File dir, String suffixOrNull, long minAgeMs, long nowMs) {
		return sweepStaleFiles(dir, suffixOrNull, minAgeMs, nowMs, null);
	}

	static long sweepStaleFiles(File dir, String suffixOrNull, long minAgeMs, long nowMs,
			Set<String> skipPaths) {
		if (dir == null || !dir.isDirectory()) return 0L;
		ArrayList<File> files = new ArrayList<>();
		ArrayList<File> subDirs = new ArrayList<>();
		collectEntries(dir, files, subDirs);

		long deletedBytes = 0L;
		for (File f : files) {
			if (suffixOrNull != null && !f.getName().endsWith(suffixOrNull)) continue;
			if (isSkipped(f, skipPaths)) continue;
			long age = nowMs - f.lastModified();
			if (age < minAgeMs) continue;
			long len = Math.max(0L, f.length());
			if (f.delete()) {
				deletedBytes += len;
			}
		}
		removeEmptySubDirs(subDirs);
		return deletedBytes;
	}

	/**
	 * Runs cache maintenance once per process startup on a low-priority daemon thread.
	 */
	public static void sweepAsync(Context appContext) {
		if (appContext == null) return;
		if (!STARTED.compareAndSet(false, true)) return;
		final Context ctx = appContext.getApplicationContext() != null
				? appContext.getApplicationContext()
				: appContext;
		Thread t = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					long now = System.currentTimeMillis();
					Set<String> active = collectActivePaths();
					File cacheDir = ctx.getCacheDir();
					if (cacheDir != null) {
						long docsFreed = sweepLruDir(
								new File(cacheDir, "music-documents"),
								MUSIC_DOCS_MAX_BYTES,
								MUSIC_DOCS_MIN_AGE_MS,
								now,
								active);
						long wavFreed = sweepStaleFiles(
								new File(cacheDir, "wav-export"),
								".tmp",
								WAV_TMP_MIN_AGE_MS,
								now,
								active);
						if (docsFreed > 0L || wavFreed > 0L) {
							Log.i(TAG, "Cache sweep freed docs=" + docsFreed + " wavTmp=" + wavFreed);
						}
					}
					File filesDir = ctx.getFilesDir();
					if (filesDir != null) {
						long sfFreed = sweepStaleFiles(
								new File(filesDir, "sf-cache"),
								null,
								SF_CACHE_MIN_AGE_MS,
								now,
								active);
						if (sfFreed > 0L) {
							Log.i(TAG, "Cache sweep freed sfCache=" + sfFreed);
						}
					}
				} catch (Throwable tr) {
					Log.w(TAG, "Cache sweep failed", tr);
				}
			}
		}, "synthdeck-cache-sweeper");
		t.setDaemon(true);
		t.setPriority(Thread.MIN_PRIORITY);
		t.start();
	}

	private static Set<String> collectActivePaths() {
		Set<String> active = new HashSet<>();
		try {
			String current = JNIHandler.currentSongPath;
			if (current != null && !current.isEmpty()) {
				addCanonicalAndAbsolute(active, new File(current));
			}
		} catch (Throwable ignored) {
		}
		try {
			for (String path : SoundfontVault.getActiveCachePaths()) {
				if (path != null && !path.isEmpty()) {
					addCanonicalAndAbsolute(active, new File(path));
				}
			}
		} catch (Throwable ignored) {
		}
		return active;
	}

	private static void addCanonicalAndAbsolute(Set<String> set, File f) {
		set.add(f.getAbsolutePath());
		try {
			set.add(f.getCanonicalPath());
		} catch (IOException ignored) {
		}
	}

	private static boolean isSkipped(File f, Set<String> skipPaths) {
		if (skipPaths == null || skipPaths.isEmpty()) return false;
		if (skipPaths.contains(f.getAbsolutePath())) return true;
		try {
			return skipPaths.contains(f.getCanonicalPath());
		} catch (IOException ignored) {
			return false;
		}
	}

	private static void collectEntries(File dir, List<File> files, List<File> subDirs) {
		File[] children = dir.listFiles();
		if (children == null) return;
		for (File child : children) {
			if (child == null || isSymlink(child, dir)) continue;
			if (child.isDirectory()) {
				subDirs.add(child);
				collectEntries(child, files, subDirs);
			} else if (child.isFile()) {
				files.add(child);
			}
		}
	}

	private static boolean isSymlink(File file, File parent) {
		try {
			File canonParent = parent.getCanonicalFile();
			File expected = new File(canonParent, file.getName());
			File canonFile = expected.getCanonicalFile();
			return !canonFile.equals(expected);
		} catch (IOException e) {
			return true;
		}
	}

	private static void removeEmptySubDirs(List<File> subDirs) {
		for (int i = subDirs.size() - 1; i >= 0; i--) {
			File d = subDirs.get(i);
			File[] remaining = d.listFiles();
			if (remaining != null && remaining.length == 0) {
				d.delete();
			}
		}
	}
}
