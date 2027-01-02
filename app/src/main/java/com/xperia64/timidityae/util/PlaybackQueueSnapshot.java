package com.xperia64.timidityae.util;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight persistence for MusicService's active playback queue.
 *
 * <p>When playback is stopped or paused for a while, Android stops the idle
 * background {@code MusicService}. Saving the current queue and track indices
 * both in memory and in a private preference lets a freshly restarted
 * {@code MusicService} immediately honor Play / Next / Previous without forcing
 * the user to reopen a song from the file browser.</p>
 */
public final class PlaybackQueueSnapshot {

	private static final String PREFS_FILE = "synthdeck_playback_queue";
	private static final String KEY_BLOB = "queueBlob";
	private static final String HEADER_VERSION = "v1";
	private static final String SEP_LINE = "---";
	static final int MAX_PERSISTED_ENTRIES = 2000;

	public static final class State {
		public final ArrayList<String> playList;
		public final int currSongNumber;
		public final int realSongNumber;
		public final int shuffleMode;
		public final int loopMode;
		public final String currFold;
		public final String currTitle;

		public State(List<String> playList, int currSongNumber, int realSongNumber,
				int shuffleMode, int loopMode, String currFold, String currTitle) {
			this.playList = new ArrayList<>();
			int adjustedCurr = currSongNumber;
			int adjustedReal = realSongNumber;
			if (playList != null) {
				for (int i = 0; i < playList.size(); i++) {
					String item = playList.get(i);
					if (Globals.isStoredPlaylistEntry(item)) {
						this.playList.add(item);
					} else {
						if (i < currSongNumber) adjustedCurr--;
						if (i < realSongNumber) adjustedReal--;
					}
				}
			}
			int size = this.playList.size();
			this.currSongNumber = size > 0 ? clamp(adjustedCurr, 0, size - 1) : -1;
			this.realSongNumber = size > 0 ? clamp(adjustedReal, 0, size - 1) : -1;
			this.shuffleMode = clamp(shuffleMode, 0, 2);
			this.loopMode = clamp(loopMode, 0, 2);
			this.currFold = currFold;
			this.currTitle = currTitle;
		}

		public boolean isValid() {
			return !playList.isEmpty() && currSongNumber >= 0 && currSongNumber < playList.size();
		}
	}

	private static volatile State cached;

	private PlaybackQueueSnapshot() {}

	public static synchronized void save(Context ctx, List<String> playList,
			int currSongNumber, int realSongNumber, int shuffleMode, int loopMode,
			String currFold, String currTitle) {
		if (playList == null || playList.isEmpty()) {
			clear(ctx);
			return;
		}
		State state = new State(playList, currSongNumber, realSongNumber,
				shuffleMode, loopMode, currFold, currTitle);
		if (!state.isValid()) {
			clear(ctx);
			return;
		}
		cached = state;
		if (ctx != null) {
			prefs(ctx).edit().putString(KEY_BLOB, serialize(state)).apply();
		}
	}

	public static synchronized State load(Context ctx) {
		State mem = cached;
		if (mem != null && mem.isValid()) {
			return mem;
		}
		if (ctx == null) return null;
		String raw = prefs(ctx).getString(KEY_BLOB, null);
		State parsed = parse(raw);
		if (parsed != null && parsed.isValid()) {
			cached = parsed;
			return parsed;
		}
		return null;
	}

	public static synchronized boolean hasSaved(Context ctx) {
		return load(ctx) != null;
	}

	public static synchronized void clear(Context ctx) {
		cached = null;
		if (ctx != null) {
			prefs(ctx).edit().remove(KEY_BLOB).apply();
		}
	}

	static String serialize(State state) {
		if (state == null || !state.isValid()) return "";
		int total = state.playList.size();
		int start = 0;
		int end = total;
		int curr = state.currSongNumber;
		int real = state.realSongNumber;
		if (total > MAX_PERSISTED_ENTRIES) {
			start = Math.max(0, curr - MAX_PERSISTED_ENTRIES / 2);
			if (start + MAX_PERSISTED_ENTRIES > total) {
				start = total - MAX_PERSISTED_ENTRIES;
			}
			end = start + MAX_PERSISTED_ENTRIES;
			curr = clamp(curr - start, 0, MAX_PERSISTED_ENTRIES - 1);
			real = clamp(real - start, 0, MAX_PERSISTED_ENTRIES - 1);
		}
		StringBuilder sb = new StringBuilder(256 + (end - start) * 48);
		sb.append(HEADER_VERSION).append('\n');
		sb.append("curr=").append(curr).append('\n');
		sb.append("real=").append(real).append('\n');
		sb.append("shuf=").append(state.shuffleMode).append('\n');
		sb.append("loop=").append(state.loopMode).append('\n');
		sb.append("fold=").append(escape(state.currFold)).append('\n');
		sb.append("title=").append(escape(state.currTitle)).append('\n');
		sb.append(SEP_LINE).append('\n');
		for (int i = start; i < end; i++) {
			String item = state.playList.get(i);
			if (Globals.isStoredPlaylistEntry(item)) {
				sb.append(escape(item)).append('\n');
			}
		}
		return sb.toString();
	}

	static State parse(String raw) {
		if (raw == null || raw.isEmpty()) return null;
		String[] lines = raw.split("\n", -1);
		if (lines.length < 2 || !HEADER_VERSION.equals(lines[0])) return null;
		int curr = 0;
		int real = 0;
		int shuf = 0;
		int loop = 1;
		String fold = null;
		String title = null;
		ArrayList<String> files = new ArrayList<>();
		boolean inFiles = false;
		for (int i = 1; i < lines.length; i++) {
			String line = lines[i];
			if (!inFiles) {
				if (SEP_LINE.equals(line)) {
					inFiles = true;
				} else if (line.startsWith("curr=")) {
					curr = parseInt(line.substring(5), 0);
				} else if (line.startsWith("real=")) {
					real = parseInt(line.substring(5), 0);
				} else if (line.startsWith("shuf=")) {
					shuf = parseInt(line.substring(5), 0);
				} else if (line.startsWith("loop=")) {
					loop = parseInt(line.substring(5), 1);
				} else if (line.startsWith("fold=")) {
					String v = unescape(line.substring(5));
					fold = v.isEmpty() ? null : v;
				} else if (line.startsWith("title=")) {
					String v = unescape(line.substring(6));
					title = v.isEmpty() ? null : v;
				}
			} else if (!line.isEmpty()) {
				files.add(unescape(line));
			}
		}
		if (files.isEmpty()) return null;
		return new State(files, curr, real, shuf, loop, fold, title);
	}

	private static SharedPreferences prefs(Context ctx) {
		Context app = ctx.getApplicationContext();
		return (app != null ? app : ctx).getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE);
	}

	private static int parseInt(String s, int def) {
		try {
			return Integer.parseInt(s.trim());
		} catch (NumberFormatException e) {
			return def;
		}
	}

	private static int clamp(int v, int min, int max) {
		return Math.max(min, Math.min(max, v));
	}

	private static String escape(String s) {
		if (s == null || s.isEmpty()) return "";
		return s.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r");
	}

	private static String unescape(String s) {
		if (s == null || s.isEmpty()) return "";
		StringBuilder sb = new StringBuilder(s.length());
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '\\' && i + 1 < s.length()) {
				char next = s.charAt(++i);
				if (next == 'n') sb.append('\n');
				else if (next == 'r') sb.append('\r');
				else sb.append(next);
			} else {
				sb.append(c);
			}
		}
		return sb.toString();
	}
}
