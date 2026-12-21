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
import android.net.Uri;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Reads the sequence title (SMF meta event 0x03) from a MIDI file without
 * loading the whole file. Only the first track is examined: format 1 track 0
 * carries the sequence name, while later tracks contain instrument names.
 */
public final class MidiTitleReader {

	private static final int MAX_PREFIX_BYTES = 64 * 1024;
	private static final int MAX_HEADER_SCAN = 4096;
	private static final int MAX_TITLE_CHARS = 200;

	private MidiTitleReader() {
	}

	/** True for file types whose SMF/RIFF header can contain a MIDI title. */
	public static boolean isMidiPath(String path) {
		if (path == null) return false;
		String clean = path.trim();
		if (clean.isEmpty()) return false;
		String ext = Globals.getFileExtension(clean);
		return ".mid".equals(ext) || ".midi".equals(ext) || ".smf".equals(ext)
				|| ".kar".equals(ext) || ".rmi".equals(ext);
	}

	/** Returns the embedded title, or null when the file has none or cannot be read. */
	public static String read(Context context, String path) {
		if (context == null || path == null || !isMidiPath(path)) return null;
		try (InputStream in = open(context, path)) {
			return in == null ? null : read(in);
		} catch (Exception ignored) {
			return null;
		}
	}

	private static InputStream open(Context context, String path) throws IOException {
		String clean = path.trim();
		if (clean.startsWith("content://")) {
			return context.getContentResolver().openInputStream(Uri.parse(clean));
		}
		if (clean.startsWith("file://")) {
			Uri uri = Uri.parse(clean);
			String filePath = uri.getPath();
			if (filePath != null) {
				File file = new File(filePath);
				if (file.isFile() && file.canRead()) return new FileInputStream(file);
			}
		}
		File direct = new File(clean);
		if (direct.isFile() && direct.canRead()) return new FileInputStream(direct);
		Uri source = MusicDocument.source(context, clean);
		if (source != null) return context.getContentResolver().openInputStream(source);
		Uri saf = SafPathResolver.toDocumentUri(context, clean);
		if (saf != null) return context.getContentResolver().openInputStream(saf);
		return null;
	}

	/** Reads at most 64 KiB; the title meta event normally lives near track start. */
	public static String read(InputStream input) throws IOException {
		if (input == null) return null;
		byte[] buffer = new byte[MAX_PREFIX_BYTES];
		int length = 0;
		while (length < buffer.length) {
			int count = input.read(buffer, length, buffer.length - length);
			if (count <= 0) break;
			length += count;
		}
		return parse(buffer, length);
	}

	/** Parses SMF bytes (or a RIFF RMID wrapper) and returns the sequence title. */
	public static String parse(byte[] data) {
		return data == null ? null : parse(data, data.length);
	}

	private static String parse(byte[] data, int length) {
		if (data == null || length < 14 || length > data.length) return null;
		int header = findMThd(data, length);
		if (header < 0 || header + 14 > length) return null;
		long headerLengthLong = readU32(data, header + 4);
		if (headerLengthLong < 6 || headerLengthLong > 65535) return null;
		int headerLength = (int) headerLengthLong;
		long headerEndLong = (long) header + 8L + headerLength;
		if (headerEndLong > length) return null;
		int format = readU16(data, header + 8);
		if (format != 0 && format != 1) return null;
		int pos = (int) headerEndLong;
		while (pos + 8 <= length) {
			long chunkLength = readU32(data, pos + 4);
			int chunkStart = pos + 8;
			if (chunkLength < 0) return null;
			if (isTag(data, pos, 'M', 'T', 'r', 'k')) {
				long trackEndLong = (long) chunkStart + chunkLength;
				int trackEnd = (int) Math.min((long) length, trackEndLong);
				return parseFirstTrack(data, chunkStart, trackEnd);
			}
			long next = (long) chunkStart + chunkLength;
			if (next > length || next <= pos) break;
			pos = (int) next;
		}
		return null;
	}

	private static String parseFirstTrack(byte[] data, int start, int end) {
		int[] pos = {start};
		int runningStatus = 0;
		while (pos[0] < end) {
			int delta = readVarLen(data, pos, end);
			if (delta < 0) return null;
			if (pos[0] >= end) break;
			int status = data[pos[0]] & 0xFF;
			if (status >= 0x80) {
				pos[0]++;
				runningStatus = status < 0xF0 ? status : 0;
			} else {
				status = runningStatus;
				if (status < 0x80) break;
			}
			if (status == 0xFF) {
				if (pos[0] >= end) break;
				int type = data[pos[0]++] & 0xFF;
				int metaLength = readVarLen(data, pos, end);
				if (metaLength < 0 || metaLength > end - pos[0]) return null;
				if (type == 0x03) {
					String title = cleanTitle(TextDecoder.decodeAuto(data, pos[0], metaLength));
					if (title != null) return title;
				} else if (type == 0x2F) {
					break;
				}
				pos[0] += metaLength;
			} else if (status == 0xF0 || status == 0xF7) {
				int sysexLength = readVarLen(data, pos, end);
				if (sysexLength < 0 || sysexLength > end - pos[0]) return null;
				pos[0] += sysexLength;
				runningStatus = 0;
			} else {
				int high = status & 0xF0;
				int dataLength = (high == 0xC0 || high == 0xD0) ? 1
						: (high == 0x80 || high == 0x90 || high == 0xA0 || high == 0xB0 || high == 0xE0) ? 2 : 0;
				if (dataLength == 0 || pos[0] + dataLength > end) break;
				pos[0] += dataLength;
			}
		}
		return null;
	}

	private static int readVarLen(byte[] data, int[] pos, int end) {
		int value = 0;
		for (int i = 0; i < 4; i++) {
			if (pos[0] >= end) return -1;
			int b = data[pos[0]++] & 0xFF;
			value = (value << 7) | (b & 0x7F);
			if ((b & 0x80) == 0) return value;
		}
		return -1;
	}

	private static int findMThd(byte[] data, int length) {
		int limit = Math.min(length - 4, MAX_HEADER_SCAN);
		for (int i = 0; i <= limit; i++) {
			if (isTag(data, i, 'M', 'T', 'h', 'd')) return i;
		}
		return -1;
	}

	private static boolean isTag(byte[] data, int pos, char a, char b, char c, char d) {
		return pos >= 0 && pos + 3 < data.length && data[pos] == a && data[pos + 1] == b
				&& data[pos + 2] == c && data[pos + 3] == d;
		}

	private static int readU16(byte[] data, int pos) {
		return ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
	}

	private static long readU32(byte[] data, int pos) {
		return ((long) (data[pos] & 0xFF) << 24) | ((data[pos + 1] & 0xFF) << 16)
				| ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
	}

	/** Collapses whitespace/control characters and returns null for an empty title. */
	public static String cleanTitle(String raw) {
		if (raw == null) return null;
		String value = TextDecoder.stripBom(raw);
		StringBuilder out = new StringBuilder(Math.min(value.length(), MAX_TITLE_CHARS));
		boolean pendingSpace = false;
		for (int i = 0; i < value.length() && out.length() < MAX_TITLE_CHARS; ) {
			int cp = value.codePointAt(i);
			i += Character.charCount(cp);
			if (cp == 0xFEFF) continue;
			if (cp < 0x20 || cp == 0x7F || Character.isWhitespace(cp)) {
				if (out.length() > 0) pendingSpace = true;
				continue;
			}
			if (pendingSpace && out.length() < MAX_TITLE_CHARS) {
				out.append(' ');
			}
			pendingSpace = false;
			if (out.length() < MAX_TITLE_CHARS) out.appendCodePoint(cp);
		}
		String title = out.toString().trim();
		if (title.isEmpty() || isPlaceholderTitle(title)) return null;
		return title;
	}

	/** "Track 0" and "untitled" are common sequence placeholders, not song titles. */
	private static boolean isPlaceholderTitle(String title) {
		String lower = title.toLowerCase(java.util.Locale.ROOT);
		if ("untitled".equals(lower)) return true;
		if (!lower.startsWith("track")) return false;
		int i = 5;
		while (i < lower.length() && Character.isWhitespace(lower.charAt(i))) i++;
		if (i < lower.length() && lower.charAt(i) == '#') i++;
		if (i >= lower.length()) return false;
		for (; i < lower.length(); i++) {
			if (!Character.isDigit(lower.charAt(i))) return false;
		}
		return true;
	}
}
