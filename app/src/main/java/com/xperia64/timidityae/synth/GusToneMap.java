/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors.
 * <p>
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 as published
 * by the Free Software Foundation.
 ******************************************************************************/
package com.xperia64.timidityae.synth;

import android.util.Log;

import com.xperia64.timidityae.util.CfgPan;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * GUS/timidity {@code %font} element map, used to give the FluidSynth backend
 * the same bank, program, amplification, pan, drum keynote, and SoundFont
 * isolation TiMidity++ applies to a user config.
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
 * through the default bank). For drum {@code %font} entries, an optional
 * fourth numeric {@code font_keynote} argument is preserved in {@code sfKey}
 * so native playback triggers the exact SoundFont key.</p>
 */
public final class GusToneMap {

	private static final String TAG = "GusToneMap";

	/** Width of the legacy 4-int native entry tuple. */
	private static final int LEGACY_STRIDE = 4;
	/** Width of the full 8-int native entry tuple with sfontId, amp, pan, sfKey. */
	public static final int ENTRY_STRIDE = 8;
	/** Maximum config file size read into memory (4 MB). */
	static final int MAX_CFG_BYTES = 4 * 1024 * 1024;

	/** Parsed {@code %font} directive entry. */
	public static final class Mapping {
		public final int bank;
		public final int element;
		public final int sfBank;
		public final int sfPreset;
		public final int amp;
		public final int pan;
		public final int sfKey;
		public final File sfFile;
		public final String mapId;

		Mapping(int bank, int element, int sfBank, int sfPreset, int amp, int pan, int sfKey, File sfFile) {
			this(bank, element, sfBank, sfPreset, amp, pan, sfKey, sfFile, "");
		}

		Mapping(int bank, int element, int sfBank, int sfPreset, int amp, int pan, int sfKey, File sfFile, String mapId) {
			this.bank = bank;
			this.element = element;
			this.sfBank = sfBank;
			this.sfPreset = sfPreset;
			this.amp = amp;
			this.pan = pan;
			this.sfKey = sfKey;
			this.sfFile = sfFile;
			this.mapId = mapId == null ? "" : mapId;
		}
	}

	private static final class ParseState {
		final List<File> searchDirs = new ArrayList<>();
		int progbase = 0;
	}

	/** Melodic mappings (tone bank, program -> SF2 preset + attributes). */
	private final List<Mapping> melodic = new ArrayList<>();
	/** Drum mappings (drumset, note -> SF2 preset + attributes). */
	private final List<Mapping> drums = new ArrayList<>();

	private boolean mapped;

	private GusToneMap() {
	}

	/** Parses a config, following {@code source}/{@code trysource} once. */
	public static GusToneMap parse(File cfg) {
		GusToneMap map = new GusToneMap();
		if (cfg != null) map.collect(cfg, 0, new HashSet<String>(), new ParseState());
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

	/** Flat {toneBank, program, sfBank, sfPreset} table. */
	public int[] melodicTable() {
		return flattenLegacy(melodic);
	}

	/** Flat {drumset, note, sfBank, sfPreset} table. */
	public int[] drumTable() {
		return flattenLegacy(drums);
	}

	/** Flat {toneBank, program, sfBank, sfPreset, sfontId, amp, pan, sfKey} table for native playback. */
	public int[] melodicTable(Map<String, Integer> sfontIds) {
		return flattenWithSfont(melodic, sfontIds);
	}

	/** Flat {drumset, note, sfBank, sfPreset, sfontId, amp, pan, sfKey} table for native playback. */
	public int[] drumTable(Map<String, Integer> sfontIds) {
		return flattenWithSfont(drums, sfontIds);
	}

	/** Highest {@code amp=} value across all parsed entries (at least 100). */
	public int maxAmp() {
		int max = 100;
		for (Mapping m : melodic) {
			if (m.amp > max) max = m.amp;
		}
		for (Mapping m : drums) {
			if (m.amp > max) max = m.amp;
		}
		return max;
	}

	private static boolean isStandardMapId(String mapId) {
		return mapId == null || mapId.isEmpty()
				|| "gs".equals(mapId)
				|| "sc88pro".equals(mapId)
				|| "sc88".equals(mapId)
				|| "sc8850".equals(mapId)
				|| "sc55".equals(mapId);
	}

	/** Emit alternate mapid entries (e.g. gm2/xg) before standard entries for native last-wins parity. */
	private static List<Mapping> orderedForLastWins(List<Mapping> entries) {
		boolean hasAlt = false;
		for (int i = 0; i < entries.size(); i++) {
			if (!isStandardMapId(entries.get(i).mapId)) {
				hasAlt = true;
				break;
			}
		}
		if (!hasAlt) return entries;
		List<Mapping> ordered = new ArrayList<>(entries.size());
		for (int i = 0; i < entries.size(); i++) {
			Mapping m = entries.get(i);
			if (!isStandardMapId(m.mapId)) ordered.add(m);
		}
		for (int i = 0; i < entries.size(); i++) {
			Mapping m = entries.get(i);
			if (isStandardMapId(m.mapId)) ordered.add(m);
		}
		return ordered;
	}

	private static int[] flattenLegacy(List<Mapping> entries) {
		List<Mapping> ordered = orderedForLastWins(entries);
		int[] out = new int[ordered.size() * LEGACY_STRIDE];
		for (int i = 0; i < ordered.size(); i++) {
			Mapping m = ordered.get(i);
			int off = i * LEGACY_STRIDE;
			out[off] = m.bank;
			out[off + 1] = m.element;
			out[off + 2] = m.sfBank;
			out[off + 3] = m.sfPreset;
		}
		return out;
	}

	private static int[] flattenWithSfont(List<Mapping> entries, Map<String, Integer> sfontIds) {
		List<Mapping> ordered = orderedForLastWins(entries);
		boolean filterUnresolved = (sfontIds != null && !sfontIds.isEmpty());
		int[] tmp = new int[ordered.size() * ENTRY_STRIDE];
		int count = 0;
		for (int i = 0; i < ordered.size(); i++) {
			Mapping m = ordered.get(i);
			int sfId = resolveSfontId(m.sfFile, sfontIds);
			if (filterUnresolved && sfId < 0) continue;
			int off = count * ENTRY_STRIDE;
			tmp[off] = m.bank;
			tmp[off + 1] = m.element;
			tmp[off + 2] = m.sfBank;
			tmp[off + 3] = m.sfPreset;
			tmp[off + 4] = sfId;
			tmp[off + 5] = m.amp;
			tmp[off + 6] = m.pan;
			tmp[off + 7] = m.sfKey;
			count++;
		}
		if (count == ordered.size()) return tmp;
		int[] out = new int[count * ENTRY_STRIDE];
		System.arraycopy(tmp, 0, out, 0, out.length);
		return out;
	}

	private static int resolveSfontId(File sfFile, Map<String, Integer> sfontIds) {
		if (sfFile == null || sfontIds == null || sfontIds.isEmpty()) return -1;
		Integer direct = sfontIds.get(sfFile.getAbsolutePath());
		if (direct != null) return direct;
		try {
			Integer canon = sfontIds.get(sfFile.getCanonicalPath());
			if (canon != null) return canon;
		} catch (Exception ignored) {
		}
		return -1;
	}

	/**
	 * Resolves a melodic program exactly like TiMidity: use the requested
	 * tone bank when the config knows it, otherwise fall back to bank 0.
	 *
	 * @return {sfBank, sfPreset} or null when nothing is mapped.
	 */
	public int[] melodic(int toneBank, int program) {
		Mapping hit = melodicEntry(toneBank, program);
		return hit == null ? null : new int[]{hit.sfBank, hit.sfPreset};
	}

	/** Resolves a melodic mapping including amp, pan, and sfFile. */
	public Mapping melodicEntry(int toneBank, int program) {
		Mapping hit = find(melodic, toneBank, program);
		if (hit == null && toneBank != 0) hit = find(melodic, 0, program);
		return hit;
	}

	/** Same fallback for drums: unknown drumset falls back to drumset 0. */
	public int[] drum(int drumset, int note) {
		Mapping hit = drumEntry(drumset, note);
		return hit == null ? null : new int[]{hit.sfBank, hit.sfPreset};
	}

	/** Resolves a drum mapping including amp, pan, and sfFile. */
	public Mapping drumEntry(int drumset, int note) {
		Mapping hit = find(drums, drumset, note);
		if (hit == null && drumset != 0) hit = find(drums, 0, note);
		return hit;
	}

	/* Last-wins lookup preferring default/untagged/GS/sc88pro mappings over alternate mapids (gm2/xg). */
	private static Mapping find(List<Mapping> entries, int bank, int element) {
		Mapping fallback = null;
		for (int i = entries.size() - 1; i >= 0; i--) {
			Mapping e = entries.get(i);
			if (e.bank == bank && e.element == element) {
				if (isStandardMapId(e.mapId)) return e;
				if (fallback == null) fallback = e;
			}
		}
		return fallback;
	}

	private void collect(File cfg, int depth, Set<String> seen, ParseState state) {
		if (cfg == null || depth > 8 || !cfg.isFile()) return;
		if (!seen.add(canonicalKey(cfg))) return;
		String text = readCfgText(cfg);
		if (text == null) return;
		// Each sourced file has its own current section. Search paths and progbase are shared.
		int bank = 0;
		boolean drumSection = false;
		String mapId = "";
		File base = cfg.getParentFile();
		File canonicalBase = canonicalParent(cfg);
		for (String raw : text.split("\r?\n")) {
			String extBody = stripExtensionPrefix(raw);
			if (extBody != null) {
				String[] extTok = tokenize(stripComment(extBody));
				if (bank >= 0 && bank <= 127 && extTok.length > 1 && isNumber(extTok[1])) {
					if ("copydrumset".equals(extTok[0])) {
						int src = Integer.parseInt(extTok[1]);
						if (src >= 0 && src <= 127) {
							copySectionEntries(drums, src, drumSection ? drums : melodic, bank, mapId);
						}
					} else if ("copybank".equals(extTok[0])) {
						int src = Integer.parseInt(extTok[1]);
						if (src >= 0 && src <= 127) {
							copySectionEntries(melodic, src, drumSection ? drums : melodic, bank, mapId);
						}
					}
				}
				continue;
			}
			String line = stripComment(raw);
			String[] tok = tokenize(line);
			if (tok.length == 0) continue;
			if ("dir".equals(tok[0])) {
				for (int i = 1; i < tok.length; i++) {
					File d = resolveCfgDir(state.searchDirs, base, canonicalBase, tok[i]);
					if (d != null && d.isDirectory()) state.searchDirs.add(0, d);
				}
				continue;
			}
			if ("progbase".equals(tok[0])) {
				if (tok.length > 1 && isNumber(tok[1])) {
					state.progbase = Integer.parseInt(tok[1]);
				}
				continue;
			}
			if ("bank".equals(tok[0]) || "drumset".equals(tok[0])) {
				boolean isDrum = "drumset".equals(tok[0]);
				int argIdx = 1;
				String parsedMapId = "";
				if (argIdx < tok.length && !isNumber(tok[argIdx])) {
					// Preserve optional mapid (e.g. "sc88pro", "gm2", "gs", "xg")
					parsedMapId = tok[argIdx].toLowerCase(Locale.US);
					argIdx++;
				}
				if (argIdx < tok.length && isNumber(tok[argIdx])) {
					int parsedBank = Integer.parseInt(tok[argIdx]);
					if (isDrum) parsedBank -= state.progbase;
					if (argIdx + 1 == tok.length) {
						bank = (parsedBank >= 0 && parsedBank <= 127) ? parsedBank : -1;
						drumSection = isDrum;
						mapId = parsedMapId;
					} else if (parsedBank >= 0 && parsedBank <= 127) {
						addFontMapping(tok, argIdx + 1, parsedBank, isDrum, parsedMapId,
								state.progbase, state.searchDirs, base, canonicalBase);
					}
				} else {
					bank = -1;
					drumSection = isDrum;
					mapId = parsedMapId;
				}
				continue;
			}
			if ("source".equals(tok[0]) || "trysource".equals(tok[0])) {
				for (int i = 1; i < tok.length; i++) {
					File sub = resolveCfgFile(state.searchDirs, base, canonicalBase, tok[i]);
					collect(sub, depth + 1, seen, state);
				}
				continue;
			}
			addFontMapping(tok, 0, bank, drumSection, mapId,
					state.progbase, state.searchDirs, base, canonicalBase);
		}
	}

	private void copySectionEntries(List<Mapping> srcList, int srcBank, List<Mapping> dstList, int dstBank, String dstMapId) {
		if (srcList == dstList && srcBank == dstBank) return;
		Map<Integer, Mapping> effective = new LinkedHashMap<>();
		for (Mapping m : srcList) {
			if (m.bank == srcBank && !isStandardMapId(m.mapId)) {
				effective.put(m.element, m);
			}
		}
		for (Mapping m : srcList) {
			if (m.bank == srcBank && isStandardMapId(m.mapId)) {
				effective.put(m.element, m);
			}
		}
		String targetMap = (dstMapId != null) ? dstMapId : "";
		for (Mapping m : effective.values()) {
			dstList.add(new Mapping(dstBank, m.element, m.sfBank, m.sfPreset, m.amp, m.pan, m.sfKey, m.sfFile, targetMap));
		}
		if (!effective.isEmpty()) mapped = true;
	}

	private void addFontMapping(String[] tok, int elemIdx, int targetBank, boolean targetIsDrum,
								String mapId, int progbase, List<File> searchDirs, File base, File canonicalBase) {
		if (targetBank < 0 || targetBank > 127) return;
		if (elemIdx + 4 >= tok.length) return;
		if (!"%font".equals(tok[elemIdx + 1])) return;
		if (!isNumber(tok[elemIdx]) || !isNumber(tok[elemIdx + 3]) || !isNumber(tok[elemIdx + 4])) return;
		int element = Integer.parseInt(tok[elemIdx]);
		if (!targetIsDrum) {
			element -= progbase;
		}
		if (element < 0 || element > 127) return;
		int sfBank = Integer.parseInt(tok[elemIdx + 3]);
		int sfPreset = Integer.parseInt(tok[elemIdx + 4]);
		File sfFile = resolveCfgFile(searchDirs, base, canonicalBase, tok[elemIdx + 2]);
		int optStart = elemIdx + 5;
		int sfKey = -1;
		if (optStart < tok.length && isNumber(tok[optStart])) {
			int parsedKey = Integer.parseInt(tok[optStart]);
			if (targetIsDrum && parsedKey >= 0 && parsedKey <= 127) {
				sfKey = parsedKey;
			}
			optStart++;
		}
		int amp = 100;
		int pan = -1;
		for (int i = optStart; i < tok.length; i++) {
			String opt = tok[i];
			int eq = opt.indexOf('=');
			if (eq <= 0) continue;
			String optName = opt.substring(0, eq).toLowerCase(Locale.US);
			String optVal = opt.substring(eq + 1);
			if ("amp".equals(optName)) {
				Integer parsed = parseSignedInt(optVal);
				if (parsed != null) {
					amp = Math.max(0, Math.min(1000, parsed));
				}
			} else if ("pan".equals(optName)) {
				int parsedPan = CfgPan.parse(optVal);
				if (parsedPan >= 0) pan = parsedPan;
			}
		}
		Mapping entry = new Mapping(targetBank, element, sfBank, sfPreset, amp, pan, sfKey, sfFile, mapId);
		if (targetIsDrum) {
			drums.add(entry);
		} else {
			melodic.add(entry);
		}
		mapped = true;
	}

	/**
	 * Returns the remainder of a {@code #extension} or {@code #@extension}
	 * directive line, or {@code null} if the line is not an extension line.
	 */
	static String stripExtensionPrefix(String raw) {
		if (raw == null) return null;
		int i = 0;
		while (i < raw.length() && Character.isWhitespace(raw.charAt(i))) i++;
		String prefix = null;
		if (raw.startsWith("#extension", i)) prefix = "#extension";
		else if (raw.startsWith("#@extension", i)) prefix = "#@extension";
		if (prefix == null) return null;
		int after = i + prefix.length();
		if (after == raw.length() || Character.isWhitespace(raw.charAt(after))) {
			return raw.substring(after);
		}
		return null;
	}

	/**
	 * Strips {@code #} comments that start the line or follow any whitespace
	 * (space or tab), while ignoring {@code #} inside single or double quotes
	 * opened at token start.
	 */
	static String stripComment(String line) {
		if (line == null) return "";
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

	private static Integer parseSignedInt(String s) {
		if (s == null || s.isEmpty()) return null;
		int start = (s.charAt(0) == '-' || s.charAt(0) == '+') ? 1 : 0;
		if (start >= s.length()) return null;
		for (int i = start; i < s.length(); i++) {
			if (!Character.isDigit(s.charAt(i))) return null;
		}
		try {
			return Integer.parseInt(s);
		} catch (NumberFormatException e) {
			return null;
		}
	}

	static String canonicalKey(File f) {
		try {
			return f.getCanonicalPath();
		} catch (Exception e) {
			return f.getAbsolutePath();
		}
	}

	static File canonicalParent(File cfg) {
		if (cfg == null) return null;
		try {
			File canonParent = cfg.getCanonicalFile().getParentFile();
			File rawParent = cfg.getParentFile();
			if (canonParent != null && !canonParent.equals(rawParent)) {
				return canonParent;
			}
		} catch (Exception ignored) {
		}
		return null;
	}

	static File resolveCfgFile(List<File> dirs, File base, File canonicalBase, String name) {
		return resolvePath(dirs, base, canonicalBase, name, false);
	}

	static File resolveCfgDir(List<File> dirs, File base, File canonicalBase, String name) {
		return resolvePath(dirs, base, canonicalBase, name, true);
	}

	private static boolean matchesType(File f, boolean wantDir) {
		return wantDir ? f.isDirectory() : f.isFile();
	}

	private static boolean hasWindowsDrive(String norm) {
		return norm.length() >= 2
				&& Character.isLetter(norm.charAt(0))
				&& norm.charAt(1) == ':';
	}

	private static String stripDrivePrefix(String norm) {
		String s = norm.substring(2);
		while (s.startsWith("/")) {
			s = s.substring(1);
		}
		return s;
	}

	private static File findInRoots(File base, File canonicalBase, List<File> dirs, String rel, boolean wantDir) {
		if (rel == null || rel.isEmpty()) return null;
		if (base != null) {
			File direct = new File(base, rel);
			if (matchesType(direct, wantDir)) return direct;
		}
		if (canonicalBase != null && !canonicalBase.equals(base)) {
			File canon = new File(canonicalBase, rel);
			if (matchesType(canon, wantDir)) return canon;
		}
		if (dirs != null) {
			for (File d : dirs) {
				File candidate = new File(d, rel);
				if (matchesType(candidate, wantDir)) return candidate;
			}
		}
		return null;
	}

	/**
	 * Resolves relative and Windows/Unix config paths against the config's raw
	 * parent, its canonical parent (for symlinked staged configs), and active
	 * {@code dir} search paths.
	 */
	private static File resolvePath(List<File> dirs, File base, File canonicalBase, String rawName, boolean wantDir) {
		if (rawName == null || rawName.isEmpty()) return null;
		String norm = rawName.replace('\\', '/');
		if (norm.startsWith("/")) {
			File abs = new File(norm);
			if (matchesType(abs, wantDir)) return abs;
			if (!wantDir) {
				int slash = norm.lastIndexOf('/');
				String basename = slash >= 0 ? norm.substring(slash + 1) : norm;
				File byName = findInRoots(base, canonicalBase, dirs, basename, false);
				if (byName != null) return byName;
			}
			return abs;
		}

		File hit = findInRoots(base, canonicalBase, dirs, norm, wantDir);
		if (hit != null) return hit;

		if (hasWindowsDrive(norm)) {
			String noDrive = stripDrivePrefix(norm);
			if (!noDrive.isEmpty()) {
				hit = findInRoots(base, canonicalBase, dirs, noDrive, wantDir);
				if (hit != null) return hit;
				int slash = noDrive.lastIndexOf('/');
				if (!wantDir && slash >= 0) {
					String basename = noDrive.substring(slash + 1);
					hit = findInRoots(base, canonicalBase, dirs, basename, false);
					if (hit != null) return hit;
				}
			}
			String clean = noDrive.isEmpty() ? norm : noDrive;
			return base != null ? new File(base, clean) : new File(clean);
		}

		File fallbackRoot = (canonicalBase != null && (base == null || !new File(base, norm).exists()))
				? canonicalBase
				: base;
		return fallbackRoot == null ? new File(norm) : new File(fallbackRoot, norm);
	}

	static boolean isNumber(String s) {
		if (s == null || s.isEmpty() || s.length() > 9) return false;
		for (int i = 0; i < s.length(); i++) {
			if (!Character.isDigit(s.charAt(i))) return false;
		}
		return true;
	}

	/** Splits a config line on whitespace, honouring double and single quotes opened at token start. */
	static String[] tokenize(String line) {
		if (line == null) return new String[0];
		List<String> out = new ArrayList<>();
		StringBuilder cur = new StringBuilder();
		char quote = 0;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (quote != 0) {
				if (c == quote) quote = 0;
				else cur.append(c);
			} else if ((c == '"' || c == '\'') && cur.length() == 0) {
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

	static String readCfgText(File f) {
		InputStream in = null;
		try {
			if (f != null && f.length() > MAX_CFG_BYTES) {
				Log.w(TAG, "config file exceeds " + MAX_CFG_BYTES + " bytes, skipping: " + f);
				return null;
			}
			in = new FileInputStream(f);
			ByteArrayOutputStream bos = new ByteArrayOutputStream();
			byte[] buf = new byte[8192];
			int n;
			int total = 0;
			while ((n = in.read(buf)) > 0) {
				total += n;
				if (total > MAX_CFG_BYTES) {
					Log.w(TAG, "config stream exceeds " + MAX_CFG_BYTES + " bytes, skipping: " + f);
					return null;
				}
				bos.write(buf, 0, n);
			}
			String text = com.xperia64.timidityae.util.TextDecoder.decodeAuto(bos.toByteArray(), 0, bos.size());
			return com.xperia64.timidityae.util.TextDecoder.stripBom(text);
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
