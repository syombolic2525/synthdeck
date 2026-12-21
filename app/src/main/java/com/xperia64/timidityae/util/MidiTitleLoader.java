/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 * <p>
 * This program is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation, either version 2 of the License, or (at your option) any later
 * version.
 ******************************************************************************/
package com.xperia64.timidityae.util;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Loads MIDI titles for visible list rows and the player on one background
 * worker. Results are kept in a small LRU cache; negative results are cached
 * as an empty string so scrolling does not re-read files without titles.
 */
public final class MidiTitleLoader {

	public interface Callback {
		void onTitle(String title);
	}

	private static final int MAX_CACHE_ENTRIES = 512;

	private static final LinkedHashMap<String, String> CACHE =
			new LinkedHashMap<String, String>(64, 0.75f, true) {
				@Override
				protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
					return size() > MAX_CACHE_ENTRIES;
				}
			};
	private static final Map<String, List<Callback>> WAITERS = new HashMap<>();
	private static final Handler MAIN = new Handler(Looper.getMainLooper());
	private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(runnable -> {
		Thread thread = new Thread(runnable, "midi-title-loader");
		thread.setDaemon(true);
		return thread;
	});

	private MidiTitleLoader() {
	}

	private static String keyOf(String path) {
		if (path == null) return "";
		String clean = Globals.stripUuidSuffix(path.trim());
		return clean == null ? "" : clean;
	}

	/** Returns null when unknown, an empty string when known to have no title. */
	public static String peek(String path) {
		String key = keyOf(path);
		if (key.isEmpty()) return "";
		synchronized (CACHE) {
			return CACHE.get(key);
		}
	}

	public static void request(Context context, String path, Callback callback) {
		if (callback == null) return;
		String key = keyOf(path);
		if (context == null || key.isEmpty() || !MidiTitleReader.isMidiPath(key)) {
			callback.onTitle("");
			return;
		}
		String cached;
		synchronized (CACHE) {
			cached = CACHE.get(key);
		}
		if (cached != null) {
			callback.onTitle(cached);
			return;
		}
		synchronized (WAITERS) {
			List<Callback> waiting = WAITERS.get(key);
			if (waiting != null) {
				waiting.add(callback);
				return;
			}
			waiting = new ArrayList<>();
			waiting.add(callback);
			WAITERS.put(key, waiting);
		}
		Context appContext = context.getApplicationContext();
		final Context loaderContext = appContext != null ? appContext : context;
		final String lookupPath = key;
		try {
			WORKER.execute(() -> {
				String loaded = MidiTitleReader.read(loaderContext, lookupPath);
				String value = loaded == null ? "" : loaded;
				synchronized (CACHE) {
					CACHE.put(lookupPath, value);
				}
				List<Callback> callbacks;
				synchronized (WAITERS) {
					callbacks = WAITERS.remove(lookupPath);
				}
				if (callbacks != null) {
					MAIN.post(() -> {
						for (Callback pending : callbacks) pending.onTitle(value);
					});
				}
			});
		} catch (RuntimeException rejected) {
			List<Callback> callbacks;
			synchronized (WAITERS) {
				callbacks = WAITERS.remove(key);
			}
			if (callbacks != null) {
				for (Callback pending : callbacks) pending.onTitle("");
			}
		}
	}

	/**
	 * Binds an optional MIDI-title line in a list/player row. Call only from
	 * the UI thread. The tag check prevents a recycled row from showing the
	 * title of the file it used to hold.
	 */
	public static void bindRow(TextView view, Context context, String sourcePath, String mainText) {
		if (view == null) return;
		String key = keyOf(sourcePath);
		if (context == null || key.isEmpty() || !MidiTitleReader.isMidiPath(key)) {
			clear(view);
			return;
		}
		view.setTag(key);
		String cached = peek(key);
		if (cached != null) {
			applyTitle(view, cached, mainText);
			return;
		}
		view.setText("");
		view.setVisibility(View.GONE);
		request(context, key, title -> {
			if (!key.equals(view.getTag())) return;
			applyTitle(view, title, mainText);
		});
	}

	public static void clear(TextView view) {
		if (view == null) return;
		view.setTag(null);
		view.setText("");
		view.setVisibility(View.GONE);
	}

	private static void applyTitle(TextView view, String title, String mainText) {
		String clean = MidiTitleReader.cleanTitle(title);
		if (clean == null || sameAsMainTitle(clean, mainText)) {
			view.setText("");
			view.setVisibility(View.GONE);
			return;
		}
		view.setText(clean);
		view.setVisibility(View.VISIBLE);
	}

	static boolean sameAsMainTitle(String title, String mainText) {
		if (title == null || mainText == null) return false;
		String main = mainText.trim();
		if (main.isEmpty()) return false;
		if (title.equalsIgnoreCase(main)) return true;
		int dot = main.lastIndexOf('.');
		if (dot > 0) {
			String stem = main.substring(0, dot).trim();
			return title.equalsIgnoreCase(stem);
		}
		return false;
	}
}
