/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

import java.io.File;
import java.text.Collator;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

public class FileComparator implements Comparator<Object> {
	private Collator c = Collator.getInstance();
	/**
	 * Directory flags are cached by path: a plain comparator calls isDirectory()
	 * (a stat syscall) up to twice per comparison, which is tens of thousands of
	 * disk hits when a folder holds a few thousand files.
	 */
	private final Map<String, Boolean> dirFlags = new HashMap<>();

	public int compare(Object o1, Object o2) {
		if (o1 == o2)
			return 0;
		File f1 = (File) o1;
		File f2 = (File) o2;

		boolean d1 = isDirectory(f1);
		boolean d2 = isDirectory(f2);
		if (d1 && !d2)
			return -1;
		if (!d1 && d2)
			return 1;

		return c.compare(f1.getName(), f2.getName());
	}

	private boolean isDirectory(File f) {
		String key = f.getAbsolutePath();
		Boolean known = dirFlags.get(key);
		if (known == null) {
			known = f.isDirectory();
			dirFlags.put(key, known);
		}
		return known;
	}
}
