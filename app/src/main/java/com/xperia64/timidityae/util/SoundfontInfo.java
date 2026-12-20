/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Reads just enough of a SoundFont to describe it. The sample data is never
 * touched, so counting the presets of a 2 GB SF2 costs a few kilobytes of
 * I/O - which is what makes this affordable to run over a whole library.
 */
public final class SoundfontInfo {

	public static final int UNKNOWN = -1;

	private SoundfontInfo() {
	}

	/** Single preset header parsed from an SF2/SF3 {@code phdr} chunk. */
	public static final class PresetEntry {
		public final int bank;
		public final int preset;
		public final String name;

		public PresetEntry(int bank, int preset, String name) {
			this.bank = bank;
			this.preset = preset;
			this.name = name != null ? name : "";
		}
	}

	/**
	 * Reads all preset headers ({@code bank}, {@code preset}, {@code name}) from an SF2/SF3
	 * without touching the sample data ({@code sdta}) chunk.
	 */
	public static List<PresetEntry> listSf2Presets(InputStream in) {
		if (in == null) return Collections.emptyList();
		try {
			byte[] hdr = new byte[12];
			if (!readFully(in, hdr, 0, 12)) return Collections.emptyList();
			if (!tag(hdr, 0, "RIFF") || !tag(hdr, 8, "sfbk")) return Collections.emptyList();
			byte[] chunk = new byte[8];
			int guard = 256;
			while (guard-- > 0) {
				if (!readFully(in, chunk, 0, 8)) return Collections.emptyList();
				long size = le32(chunk, 4);
				if (size < 0) return Collections.emptyList();
				if (tag(chunk, 0, "LIST")) {
					if (size < 4) return Collections.emptyList();
					byte[] type = new byte[4];
					if (!readFully(in, type, 0, 4)) return Collections.emptyList();
					if (tag(type, 0, "pdta")) return readPhdrPresets(in, size - 4);
					skipFully(in, size - 4);
					if ((size & 1) != 0) skipFully(in, 1);
				} else {
					skipFully(in, size + (size & 1));
				}
			}
		} catch (IOException ignored) {
		}
		return Collections.emptyList();
	}

	private static List<PresetEntry> readPhdrPresets(InputStream in, long bytes) throws IOException {
		byte[] chunk = new byte[8];
		long left = bytes;
		while (left >= 8) {
			if (!readFully(in, chunk, 0, 8)) return Collections.emptyList();
			left -= 8;
			long size = le32(chunk, 4);
			if (size < 0 || size > left) return Collections.emptyList();
			if (tag(chunk, 0, "phdr")) {
				if (size % 38 != 0) return Collections.emptyList();
				long records = size / 38;
				if (records <= 1 || records > 16384) return Collections.emptyList();
				int count = (int) (records - 1);
				List<PresetEntry> out = new ArrayList<>(count);
				byte[] rec = new byte[38];
				for (int i = 0; i < count; i++) {
					if (!readFully(in, rec, 0, 38)) return Collections.emptyList();
					int nameLen = 0;
					while (nameLen < 20 && rec[nameLen] != 0) nameLen++;
					String name = TextDecoder.decodeAuto(rec, 0, nameLen).trim();
					int preset = (rec[20] & 0xFF) | ((rec[21] & 0xFF) << 8);
					int bank = (rec[22] & 0xFF) | ((rec[23] & 0xFF) << 8);
					out.add(new PresetEntry(bank, preset, name));
				}
				return out;
			}
			long skip = size + (size & 1);
			if (skip > left) return Collections.emptyList();
			skipFully(in, skip);
			left -= skip;
		}
		return Collections.emptyList();
	}

	/** Preset count of an SF2 or SF3 file, or {@link #UNKNOWN}. */
	public static int countSf2Presets(InputStream in) {
		if (in == null) return UNKNOWN;
		try {
			byte[] hdr = new byte[12];
			if (!readFully(in, hdr, 0, 12)) return UNKNOWN;
			if (!tag(hdr, 0, "RIFF") || !tag(hdr, 8, "sfbk")) return UNKNOWN;
			byte[] chunk = new byte[8];
			int guard = 256; // the pdta list lives near the front
			while (guard-- > 0) {
				if (!readFully(in, chunk, 0, 8)) return UNKNOWN;
				long size = le32(chunk, 4);
				// A 2 GB SF2 has a correspondingly huge sdta chunk, and that
				// list usually sits in front of pdta. Skip, never read it.
				if (size < 0) return UNKNOWN;
				if (tag(chunk, 0, "LIST")) {
					if (size < 4) return UNKNOWN;
					byte[] type = new byte[4];
					if (!readFully(in, type, 0, 4)) return UNKNOWN;
					if (tag(type, 0, "pdta")) return scanPdta(in, size - 4);
					skipFully(in, size - 4);
					if ((size & 1) != 0) skipFully(in, 1);
				} else {
					skipFully(in, size + (size & 1));
				}
			}
		} catch (IOException ignored) {
		}
		return UNKNOWN;
	}

	private static int scanPdta(InputStream in, long bytes) throws IOException {
		byte[] chunk = new byte[8];
		long left = bytes;
		while (left >= 8) {
			if (!readFully(in, chunk, 0, 8)) return UNKNOWN;
			left -= 8;
			long size = le32(chunk, 4);
			if (size < 0 || size > left) return UNKNOWN;
			if (tag(chunk, 0, "phdr")) {
				if (size % 38 != 0) return UNKNOWN;
				long records = size / 38;
				// The last PHDR record is a terminator, not a preset.
				if (records <= 1 || records > 16384) return UNKNOWN;
				return (int) (records - 1);
			}
			long skip = size + (size & 1);
			if (skip > left) return UNKNOWN;
			skipFully(in, skip);
			left -= skip;
		}
		return UNKNOWN;
	}

	/**
	 * Number of {@code %font} directives in a GUS/timidity config. Each one
	 * maps a SoundFont bank, so this is the closest analogue of "presets".
	 */
	public static int countCfgFonts(byte[] data, int length) {
		if (data == null || length <= 0) return UNKNOWN;
		String text = TextDecoder.stripBom(TextDecoder.decodeAuto(data, 0, Math.min(length, data.length)));
		int count = 0;
		for (String raw : text.split("\\r?\\n")) {
			String line = stripCfgComment(raw).trim();
			if (line.isEmpty() || line.startsWith(";")) continue;
			for (String tok : SoundfontVault.tokenize(line)) {
				if ("%font".equalsIgnoreCase(tok)) {
					count++;
					break;
				}
			}
		}
		return count > 0 ? count : UNKNOWN;
	}

	private static String stripCfgComment(String line) {
		char quote = 0;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (quote != 0) {
				if (c == quote) quote = 0;
			} else if ((c == '"' || c == '\'') && (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) {
				quote = c;
			} else if (c == '#' && (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) {
				return line.substring(0, i);
			}
		}
		return line;
	}

	private static boolean tag(byte[] b, int off, String s) {
		byte[] want = s.getBytes(StandardCharsets.US_ASCII);
		for (int i = 0; i < want.length; i++) {
			if (b[off + i] != want[i]) return false;
		}
		return true;
	}

	private static long le32(byte[] b, int off) {
		return ((long) (b[off] & 0xFF))
				| ((long) (b[off + 1] & 0xFF) << 8)
				| ((long) (b[off + 2] & 0xFF) << 16)
				| ((long) (b[off + 3] & 0xFF) << 24);
	}

	private static boolean readFully(InputStream in, byte[] buf, int off, int len) throws IOException {
		int done = 0;
		while (done < len) {
			int n = in.read(buf, off + done, len - done);
			if (n <= 0) return false;
			done += n;
		}
		return true;
	}

	/** InputStream.skip may skip less than asked (SAF pipes do); loop. */
	static void skipFully(InputStream in, long count) throws IOException {
		long left = count;
		byte[] scratch = null;
		while (left > 0) {
			long n = in.skip(left);
			if (n > 0) {
				left -= n;
				continue;
			}
			if (scratch == null) scratch = new byte[8192];
			int want = (int) Math.min(left, scratch.length);
			int got = in.read(scratch, 0, want);
			if (got <= 0) return;
			left -= got;
		}
	}
}
