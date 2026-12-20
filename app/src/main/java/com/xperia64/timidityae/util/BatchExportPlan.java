/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure helpers behind the batch exporter: which documents it can render and
 * what the destination documents are called. Kept free of Android types so
 * the rules are covered by JVM tests.
 */
public final class BatchExportPlan {
	private BatchExportPlan() {
	}

	public static boolean isExportable(String displayName) {
		return Globals.isTimidityRenderable(displayName);
	}

	/** "song.mid" -> "song.wav", with characters a SAF provider rejects replaced. */
	public static String wavNameFor(String displayName) {
		String base = displayName == null ? "" : displayName;
		int slash = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
		if (slash >= 0) base = base.substring(slash + 1);
		int dot = base.lastIndexOf('.');
		if (dot >= 0) base = base.substring(0, dot);
		StringBuilder sb = new StringBuilder(base.length());
		for (int i = 0; i < base.length(); i++) {
			char ch = base.charAt(i);
			if (ch < 0x20 || ch == 0x7F || ch == ':' || ch == '*' || ch == '?' || ch == '"'
					|| ch == '<' || ch == '>' || ch == '|' || ch == '\\' || ch == '/') {
				ch = '_';
			}
			sb.append(ch);
		}
		String clean = sb.toString().trim();
		if (clean.isEmpty() || clean.equals(".") || clean.equals("..")) clean = "track";
		// Leave room for a numeric collision suffix and the extension.
		int end = 0, bytes = 0;
		while (end < clean.length()) {
			int cp = clean.codePointAt(end);
			int next = end + Character.charCount(cp);
			bytes += cp < 128 ? 1 : cp < 2048 ? 2 : cp < 65536 ? 3 : 4;
			if (next > 120 || bytes > 240) break;
			end = next;
		}
		clean = clean.substring(0, end).trim();
		if (clean.isEmpty() || clean.equals(".") || clean.equals("..")) clean = "track";
		return clean + ".wav";
	}

	/**
	 * Maps the selected displays names to unique output names so a batch
	 * cannot create two documents with the same title.
	 */
	public static List<String> wavNamesFor(List<String> displayNames) {
		return wavNamesFor(displayNames, null);
	}

	/**
	 * Maps the selected display names to unique output names, avoiding collisions
	 * both within the batch and with {@code existingNames} already in the target folder.
	 */
	public static List<String> wavNamesFor(List<String> displayNames, Set<String> existingNames) {
		List<String> out = new ArrayList<>(displayNames.size());
		Set<String> used = new HashSet<>();
		if (existingNames != null) {
			for (String existing : existingNames) {
				if (existing != null && !existing.isEmpty()) {
					used.add(existing.toLowerCase(Locale.US));
				}
			}
		}
		for (String name : displayNames) {
			String base = wavNameFor(name);
			String candidate = base;
			int n = 2;
			while (!used.add(candidate.toLowerCase(Locale.US))) {
				candidate = base.substring(0, base.length() - 4) + "-" + n + ".wav";
				n++;
			}
			out.add(candidate);
		}
		return out;
	}
}
