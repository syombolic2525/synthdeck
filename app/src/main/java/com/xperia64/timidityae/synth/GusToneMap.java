/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors.
 * <p>
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 as published
 * by the Free Software Foundation.
 ******************************************************************************/
package com.xperia64.timidityae.synth;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * GUS/timidity {@code %font} element map, used to give the FluidSynth backend
 * the same bank and program resolution TiMidity++ applies to a user config.
 *
 * <p>TiMidity reads a MIDI file in GS mode: the tone bank is the MIDI bank
 * MSB (CC0) and the bank LSB (CC32) only selects a variation map, so a file
 * that asks for bank 43 / program 29 still plays element 29 of tone bank 0
 * when the config defines no bank 43. FluidSynth instead computes
 * {@code CC0<<7|CC32} as the SF2 bank and then substitutes whatever it finds,
 * which is where its "Instrument not found ... substituted" warnings come
 * from. This class parses the config once and hands the native player the
 * element table so the same MIDI picks the same instrument.</p>
 *
 * <p>Only the {@code %font} form is mapped; {@code %sample} and GUS patch
 * elements are sample references FluidSynth cannot load anyway, and
 * {@code soundfont} lines only load a font (their presets stay reachable
 * through the default bank). The optional keynote argument is parsed for
 * completeness but not applied: FluidSynth picks the sample zone from the
 * played note instead, and the configs in the wild (including the reference
 * ESFM.cfg) use keynote == note.</p>
 */
public final class GusToneMap {

	private static final String TAG = "GusToneMap";

	/** One melodic mapping: tone bank, program, SF2 bank, SF2 preset. */
	private final List<int[]> melodic = new ArrayList<>();
	/** One drum mapping: drumset, note, SF2 bank, SF2 preset. */
	private final List<int[]> drums = new ArrayList<>();

	private boolean mapped;

	private GusToneMap() {
	}

	/** Parses a config, following {@code source}/{@code trysource} once. */
	public static GusToneMap parse(File cfg) {
		GusToneMap map = new GusToneMap();
		if (cfg != null) map.collect(cfg, 0, new HashSet<String>());
		return map;
	}

	/**
	 * @return true when the config itself said which preset every element
	 * uses. A config that only lists {@code soundfont} files leaves the
	 * default bank resolution in place.
	 */
	public boolean isMapped() {
		return mapped;
	}

	/** Flat {toneBank, program, sfBank, sfPreset} table for the native side. */
	public int[] melodicTable() {
		return flatten(melodic, 4);
	}

	/** Flat {drumset, note, sfBank, sfPreset} table for the native side. */
	public int[] drumTable() {
		return flatten(drums, 4);
	}

	private static int[] flatten(List<int[]> entries, int width) {
		int[] out = new int[entries.size() * width];
		for (int i = 0; i < entries.size(); i++) {
			System.arraycopy(entries.get(i), 0, out, i * width, width);
		}
		return out;
	}

	/**
	 * Resolves a melodic program exactly like TiMidity: use the requested
	 * tone bank when the config knows it, otherwise fall back to bank 0.
	 *
	 * @return {sfBank, sfPreset} or null when nothing is mapped.
	 */
	public int[] melodic(int toneBank, int program) {
		int[] hit = find(melodic, 0, toneBank, 1, program);
		if (hit == null && toneBank != 0) hit = find(melodic, 0, 0, 1, program);
		return hit == null ? null : new int[]{hit[2], hit[3]};
	}

	/** Same fallback for drums: unknown drumset falls back to drumset 0. */
	public int[] drum(int drumset, int note) {
		int[] hit = find(drums, 0, drumset, 1, note);
		if (hit == null && drumset != 0) hit = find(drums, 0, 0, 1, note);
		return hit == null ? null : new int[]{hit[2], hit[3]};
	}

	private static int[] find(List<int[]> entries, int ka, int va, int kb, int vb) {
		for (int[] e : entries) {
			if (e[ka] == va && e[kb] == vb) return e;
		}
		return null;
	}

	private void collect(File cfg, int depth, Set<String> seen) {
		if (cfg == null || depth > 8 || !cfg.isFile()) return;
		String key;
		try {
			key = cfg.getCanonicalPath();
		} catch (Exception e) {
			key = cfg.getAbsolutePath();
		}
		if (!seen.add(key)) return;
		String text = readText(cfg);
		if (text == null) return;
		File base = cfg.getParentFile();
		List<File> searchDirs = new ArrayList<>();
		if (base != null) searchDirs.add(base);
		int bank = 0;
		boolean drumSection = false;
		for (String raw : text.split("\r?\n")) {
			String line = raw;
			int hash = line.indexOf('#');
			if (hash >= 0) line = line.substring(0, hash);
			String[] tok = tokenize(line);
			if (tok.length == 0) continue;
			if ("dir".equals(tok[0])) {
				if (tok.length > 1) {
					File d = resolve(base, tok[1]);
					if (d.isDirectory()) searchDirs.add(0, d);
				}
				continue;
			}
			if ("bank".equals(tok[0]) || "drumset".equals(tok[0])) {
				if (tok.length > 1 && isNumber(tok[1])) {
					bank = Integer.parseInt(tok[1]);
					drumSection = "drumset".equals(tok[0]);
				}
				continue;
			}
			if ("source".equals(tok[0]) || "trysource".equals(tok[0])) {
				if (tok.length > 1) {
					File sub = resolveInDirs(searchDirs, base, tok[1]);
					collect(sub, depth + 1, seen);
				}
				continue;
			}
			int at = isNumber(tok[0]) ? 1 : 0;
			if (at + 3 >= tok.length) continue;
			if (!"%font".equals(tok[at])) continue;
			int element = at == 1 ? Integer.parseInt(tok[0]) : -1;
			if (element < 0) continue;
			if (!isNumber(tok[at + 2]) || !isNumber(tok[at + 3])) continue;
			int sfBank = Integer.parseInt(tok[at + 2]);
			int sfPreset = Integer.parseInt(tok[at + 3]);
			if (drumSection || sfBank == 128) {
				drums.add(new int[]{bank, element, sfBank, sfPreset});
			} else {
				melodic.add(new int[]{bank, element, sfBank, sfPreset});
			}
			mapped = true;
		}
	}

	/** Resolves relative entries against dir directives first, then the config's directory. */
	private static File resolveInDirs(List<File> dirs, File base, String name) {
		if (name.startsWith("/") || dirs == null || dirs.isEmpty()) return resolve(base, name);
		for (File d : dirs) {
			File candidate = new File(d, name);
			if (candidate.isFile()) return candidate;
		}
		return resolve(base, name);
	}

	/** Resolves relative entries against the config's directory. */
	private static File resolve(File base, String name) {
		if (name.startsWith("/") || base == null) return new File(name);
		return new File(base, name);
	}

	private static boolean isNumber(String s) {
		if (s == null || s.isEmpty()) return false;
		for (int i = 0; i < s.length(); i++) {
			if (!Character.isDigit(s.charAt(i))) return false;
		}
		return true;
	}

	/** Splits a config line on whitespace, honouring double and single quotes. */
	static String[] tokenize(String line) {
		List<String> out = new ArrayList<>();
		StringBuilder cur = new StringBuilder();
		char quote = 0;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (quote != 0) {
				if (c == quote) quote = 0;
				else cur.append(c);
			} else if (c == '"' || c == '\'') {
				quote = c;
			} else if (Character.isWhitespace(c)) {
				if (cur.length() > 0) {
					out.add(cur.toString());
					cur.setLength(0);
				}
			} else {
				cur.append(c);
			}
		}
		if (cur.length() > 0) out.add(cur.toString());
		return out.toArray(new String[0]);
	}

	private static String readText(File f) {
		InputStream in = null;
		try {
			in = new FileInputStream(f);
			ByteArrayOutputStream bos = new ByteArrayOutputStream();
			byte[] buf = new byte[8192];
			int n;
			while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
			return com.xperia64.timidityae.util.TextDecoder.decode(bos.toByteArray(), 0, bos.size());
		} catch (Exception e) {
			Log.w(TAG, "cannot read " + f, e);
			return null;
		} finally {
			try {
				if (in != null) in.close();
			} catch (Exception ignored) {
			}
		}
	}
}
