/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 * <p>
 * This program is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation, either version 2 of the License, or (at your option) any later
 * version.
 ******************************************************************************/
package com.xperia64.timidityae.synth;

import com.xperia64.timidityae.util.CfgPan;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Pure-Java builder that turns live mixer channel overrides (instrument swaps
 * and/or volume edits) into a clean, portable TiMidity++ / FluidSynth {@code .cfg}
 * without ever modifying the original base {@code .cfg} or SoundFont.
 */
public final class MixToCfgBuilder {

	public static final int MIN_AMP = 1;
	public static final int MAX_AMP = 800;
	public static final int MIN_SCALE_PERCENT = 10;
	public static final int MAX_SCALE_PERCENT = 400;

	public enum ExportMode {
		/** References the original base .cfg/.sf2 via source/soundfont and writes only overrides. */
		DIFF_SOURCE,
		/** Copies the single base .cfg text verbatim into a new file and appends overrides. */
		STANDALONE_COPY
	}

	/** Active base SoundFont or .cfg currently used by the engine. */
	public static final class BaseSource {
		public final String ref;
		public final String fileName;
		public final boolean isCfg;

		public BaseSource(String ref, String fileName, boolean isCfg) {
			this.ref = ref != null ? ref : "";
			this.fileName = sanitizeBaseName(fileName);
			this.isCfg = isCfg;
		}
	}

	/** One drum note entry inside a drumset override. */
	public static final class DrumKeyEntry {
		public final int key;
		public final boolean isPat;
		public final String targetFileName;
		public final String targetRef;
		public final int sfBank;
		public final int sfPreset;
		public final int sfKey;
		public final int baseAmp; // negative means default (100)
		public final int pan;     // -1 means omit
		public final int note;    // -1 means omit

		public DrumKeyEntry(int key, boolean isPat, String targetFileName, String targetRef,
		                    int sfBank, int sfPreset, int sfKey, int baseAmp, int pan, int note) {
			this.key = key;
			this.isPat = isPat;
			this.targetFileName = sanitizeBaseName(targetFileName);
			this.targetRef = targetRef != null ? targetRef : "";
			this.sfBank = sfBank;
			this.sfPreset = sfPreset;
			this.sfKey = sfKey >= 0 ? sfKey : key;
			this.baseAmp = baseAmp;
			this.pan = pan;
			this.note = note;
		}
	}

	/** One channel override candidate prepared for CFG export. */
	public static final class ChannelItem {
		public final int channel;
		public final boolean isDrum;
		/** Melodic tone bank (0..127), or drumset number (0..127) when {@code isDrum} is true. */
		public final int targetBank;
		/** Melodic program (0..127), or drumset number (0..127) when {@code isDrum} is true. */
		public final int targetProgram;
		public final String origLabel;
		public final String replacementLabel;
		public final boolean instrumentChanged;
		public final boolean volumeChanged;
		public final int origVolume;
		public final int overrideVolume;

		// Resolved melodic patch (used when !isDrum)
		public final boolean isPat;
		public final String targetFileName;
		public final String targetRef;
		public final int sfBank;
		public final int sfPreset;
		public final int baseAmp; // negative means unspecified (100)
		public final int pan;     // -1 means omit
		public final int note;    // -1 means omit

		// Resolved drumset keys (used when isDrum)
		public final List<DrumKeyEntry> drumKeys;

		// Editable UI state
		public boolean included = true;
		public int ampScalePercent;
		public boolean customAmpEdited = false;

		public ChannelItem(int channel, boolean isDrum, int targetBank, int targetProgram,
		                   String origLabel, String replacementLabel,
		                   boolean instrumentChanged, boolean volumeChanged,
		                   int origVolume, int overrideVolume,
		                   boolean isPat, String targetFileName, String targetRef,
		                   int sfBank, int sfPreset, int baseAmp, int pan, int note,
		                   List<DrumKeyEntry> drumKeys) {
			this.channel = channel;
			this.isDrum = isDrum;
			this.targetBank = Math.max(0, Math.min(127, targetBank));
			this.targetProgram = Math.max(0, Math.min(127, targetProgram));
			this.origLabel = origLabel != null ? origLabel : "";
			this.replacementLabel = replacementLabel != null ? replacementLabel : "";
			this.instrumentChanged = instrumentChanged;
			this.volumeChanged = volumeChanged;
			this.origVolume = origVolume;
			this.overrideVolume = overrideVolume;
			this.isPat = isPat;
			this.targetFileName = sanitizeBaseName(targetFileName);
			this.targetRef = targetRef != null ? targetRef : "";
			this.sfBank = sfBank;
			this.sfPreset = sfPreset;
			this.baseAmp = baseAmp;
			this.pan = pan;
			this.note = note;
			this.drumKeys = drumKeys != null
					? Collections.unmodifiableList(new ArrayList<>(drumKeys))
					: Collections.emptyList();
			this.ampScalePercent = volumeChanged
					? volumeScalePercent(origVolume, overrideVolume)
					: 100;
		}

		public boolean isExportable() {
			if (isDrum) {
				return !drumKeys.isEmpty();
			}
			return !targetFileName.isEmpty() && targetProgram >= 0 && targetProgram <= 127;
		}

		public int effectiveScale(boolean applyVolumeToAmp) {
			if (customAmpEdited) {
				return clampScale(ampScalePercent);
			}
			if (!applyVolumeToAmp) {
				return 100;
			}
			return volumeChanged ? clampScale(ampScalePercent) : 100;
		}

		public boolean hasEffectiveChange(boolean applyVolumeToAmp) {
			return instrumentChanged || effectiveScale(applyVolumeToAmp) != 100;
		}
	}

	public static final class BuildResult {
		public final String cfgText;
		public final byte[] cfgBytes;
		public final List<String> boundNames;
		public final List<String> boundRefs;
		public final int exportedCount;
		public final List<String> warnings;
		public final String suggestedFileName;

		public BuildResult(String cfgText, List<String> boundNames, List<String> boundRefs,
		                   int exportedCount, List<String> warnings, String suggestedFileName) {
			this.cfgText = cfgText;
			this.cfgBytes = cfgText.getBytes(StandardCharsets.UTF_8);
			this.boundNames = Collections.unmodifiableList(boundNames);
			this.boundRefs = Collections.unmodifiableList(boundRefs);
			this.exportedCount = exportedCount;
			this.warnings = Collections.unmodifiableList(warnings);
			this.suggestedFileName = suggestedFileName;
		}
	}

	private MixToCfgBuilder() {
	}

	/**
	 * Converts a MIDI CC#7 channel volume change into a TiMidity++ {@code amp=}
	 * percentage scale using the standard quadratic MIDI volume curve.
	 */
	public static int volumeScalePercent(int origVol, int newVol) {
		if (newVol < 0) return 100;
		int safeOrig = (origVol > 0 && origVol <= 127) ? origVol : 100;
		int safeNew = Math.max(1, Math.min(127, newVol));
		double ratio = (double) safeNew / (double) safeOrig;
		int pct = (int) Math.round(ratio * ratio * 100.0);
		return clampScale(pct);
	}

	public static int clampScale(int percent) {
		return Math.max(MIN_SCALE_PERCENT, Math.min(MAX_SCALE_PERCENT, percent));
	}

	public static int scaleAmp(int baseAmp, int scalePercent) {
		if (baseAmp == 0) return 0; // explicit silence in a source CFG
		int effBase = (baseAmp > 0) ? baseAmp : 100;
		int scaled = (int) Math.round(effBase * (clampScale(scalePercent) / 100.0));
		return Math.max(MIN_AMP, Math.min(MAX_AMP, scaled));
	}

	/** Produces a distinct output filename that never matches the base filename. */
	public static String suggestedFileName(List<BaseSource> bases) {
		String stem = "SynthDeck";
		if (bases != null && !bases.isEmpty()) {
			String name = bases.get(0).fileName;
			if (!name.isEmpty()) {
				int dot = name.lastIndexOf('.');
				stem = (dot > 0) ? name.substring(0, dot) : name;
			}
		}
		if (stem.toLowerCase(Locale.ROOT).endsWith("_mix")) {
			return stem + "2.cfg";
		}
		return stem + "_mix.cfg";
	}

	/** Builds the new CFG document and collects all SAF file bindings needed to stage it. */
	public static BuildResult build(List<BaseSource> bases, String standaloneBaseCfgText,
	                                List<ChannelItem> items, ExportMode mode,
	                                boolean applyVolumeToAmp) {
		List<BaseSource> safeBases = bases != null ? bases : Collections.emptyList();
		List<ChannelItem> safeItems = items != null ? items : Collections.emptyList();
		ExportMode effMode = (mode == ExportMode.STANDALONE_COPY
				&& standaloneBaseCfgText != null && !standaloneBaseCfgText.trim().isEmpty())
				? ExportMode.STANDALONE_COPY
				: ExportMode.DIFF_SOURCE;

		List<String> warnings = new ArrayList<>();
		Map<String, String> bindings = new LinkedHashMap<>(); // fileName -> ref
		StringBuilder out = new StringBuilder(2048);

		if (effMode == ExportMode.STANDALONE_COPY) {
			out.append(standaloneBaseCfgText);
			if (out.length() > 0 && out.charAt(out.length() - 1) != '\n') {
				out.append('\n');
			}
			out.append('\n');
			out.append("# ============================================================\n");
			out.append("# SynthDeck Mixer Overrides (appended to copied base CFG)\n");
			out.append("# ============================================================\n");
		} else {
			out.append("# Generated by SynthDeck (Mixer -> CFG export)\n");
			out.append("# Original base file is referenced read-only and never modified.\n");
			for (BaseSource b : safeBases) {
				if (b == null || b.fileName.isEmpty()) continue;
				String q = quoteToken(b.fileName);
				if (q == null) continue;
				out.append(b.isCfg ? "source " : "soundfont ").append(q).append('\n');
				registerBinding(bindings, b.fileName, b.ref, warnings);
			}
		}

		// Group included melodic items by bank, and drum items by drumset, preserving last-wins
		TreeMap<Integer, Map<Integer, ChannelItem>> melodicByBank = new TreeMap<>();
		TreeMap<Integer, ChannelItem> drumsByKit = new TreeMap<>();

		for (ChannelItem item : safeItems) {
			if (item == null || !item.included) continue;
			if (!item.hasEffectiveChange(applyVolumeToAmp)) continue;
			if (!item.isExportable()) {
				warnings.add("Ch " + (item.channel + 1) + " (" + item.origLabel + "): unresolved source skipped");
				continue;
			}
			if (item.isDrum) {
				ChannelItem prev = drumsByKit.put(item.targetBank, item);
				if (prev != null) {
					warnings.add("Ch " + (prev.channel + 1) + " & Ch " + (item.channel + 1)
							+ " share Drumset " + item.targetBank + "; Ch " + (item.channel + 1) + " used");
				}
			} else {
				Map<Integer, ChannelItem> bankMap = melodicByBank.computeIfAbsent(
						item.targetBank, k -> new TreeMap<>());
				ChannelItem prev = bankMap.put(item.targetProgram, item);
				if (prev != null) {
					warnings.add("Ch " + (prev.channel + 1) + " & Ch " + (item.channel + 1)
							+ " share Bank " + item.targetBank + " Prog " + item.targetProgram
							+ "; Ch " + (item.channel + 1) + " used");
				}
			}
		}

		// The copied/sourced base may use one-based program numbers.
		if (!melodicByBank.isEmpty() || !drumsByKit.isEmpty()) out.append("\nprogbase 0\n");
		int exported = 0;

		for (Map.Entry<Integer, Map<Integer, ChannelItem>> bankEntry : melodicByBank.entrySet()) {
			out.append("\nbank ").append(bankEntry.getKey()).append('\n');
			for (ChannelItem item : bankEntry.getValue().values()) {
				String qFile = quoteToken(item.targetFileName);
				if (qFile == null) {
					warnings.add("Ch " + (item.channel + 1) + ": invalid filename " + item.targetFileName);
					continue;
				}
				int scale = item.effectiveScale(applyVolumeToAmp);
				int finalAmp = scaleAmp(item.baseAmp, scale);
				boolean writeAmp = (finalAmp != 100) || (item.baseAmp > 0) || (scale != 100);

				out.append("# Ch ").append(item.channel + 1).append(": ")
						.append(sanitizeComment(item.origLabel))
						.append(" -> ").append(sanitizeComment(item.replacementLabel));
				if (scale != 100) {
					out.append(" (amp x").append(scale).append("%)");
				}
				out.append('\n');

				out.append(item.targetProgram).append(' ');
				if (item.isPat) {
					out.append(qFile);
				} else {
					out.append("%font ").append(qFile).append(' ')
							.append(item.sfBank).append(' ').append(item.sfPreset);
				}
				if (writeAmp) out.append(" amp=").append(finalAmp);
				if (item.pan >= 0) out.append(" pan=").append(CfgPan.fromMidi(item.pan));
				if (item.note >= 0) out.append(" note=").append(item.note);
				out.append('\n');

				registerBinding(bindings, item.targetFileName, item.targetRef, warnings);
				exported++;
			}
		}

		for (Map.Entry<Integer, ChannelItem> drumEntry : drumsByKit.entrySet()) {
			ChannelItem item = drumEntry.getValue();
			int scale = item.effectiveScale(applyVolumeToAmp);
			out.append("\ndrumset ").append(drumEntry.getKey()).append('\n');
			out.append("# Ch ").append(item.channel + 1).append(": ")
					.append(sanitizeComment(item.origLabel))
					.append(" -> ").append(sanitizeComment(item.replacementLabel));
			if (scale != 100) {
				out.append(" (amp x").append(scale).append("%)");
			}
			out.append('\n');

			List<DrumKeyEntry> sortedKeys = new ArrayList<>(item.drumKeys);
			Collections.sort(sortedKeys, Comparator.comparingInt(k -> k.key));
			int emittedKeys = 0;
			for (DrumKeyEntry dk : sortedKeys) {
				if (dk.key < 0 || dk.key > 127 || dk.targetFileName.isEmpty()) continue;
				String qFile = quoteToken(dk.targetFileName);
				if (qFile == null) continue;
				int finalAmp = scaleAmp(dk.baseAmp, scale);
				boolean writeAmp = (finalAmp != 100) || (dk.baseAmp > 0) || (scale != 100);

				out.append(dk.key).append(' ');
				if (dk.isPat) {
					out.append(qFile);
				} else {
					out.append("%font ").append(qFile).append(' ')
							.append(dk.sfBank).append(' ').append(dk.sfPreset)
							.append(' ').append(dk.sfKey);
				}
				if (writeAmp) out.append(" amp=").append(finalAmp);
				if (dk.pan >= 0) out.append(" pan=").append(CfgPan.fromMidi(dk.pan));
				if (dk.note >= 0) out.append(" note=").append(dk.note);
				out.append('\n');

				registerBinding(bindings, dk.targetFileName, dk.targetRef, warnings);
				emittedKeys++;
			}
			if (emittedKeys > 0) exported++;
		}

		List<String> boundNames = new ArrayList<>(bindings.size());
		List<String> boundRefs = new ArrayList<>(bindings.size());
		for (Map.Entry<String, String> e : bindings.entrySet()) {
			if (!e.getKey().isEmpty() && !e.getValue().isEmpty()) {
				boundNames.add(e.getKey());
				boundRefs.add(e.getValue());
			}
		}

		return new BuildResult(out.toString(), boundNames, boundRefs,
				exported, warnings, suggestedFileName(safeBases));
	}

	private static void registerBinding(Map<String, String> bindings, String fileName,
	                                    String ref, List<String> warnings) {
		if (fileName == null || fileName.isEmpty() || ref == null || ref.isEmpty()) return;
		String existing = bindings.get(fileName);
		if (existing == null) {
			bindings.put(fileName, ref);
		} else if (!existing.equals(ref)) {
			warnings.add("Duplicate filename binding ignored for " + fileName);
		}
	}

	static String sanitizeBaseName(String raw) {
		if (raw == null) return "";
		String norm = raw.trim().replace('\\', '/');
		int slash = norm.lastIndexOf('/');
		String base = slash >= 0 ? norm.substring(slash + 1) : norm;
		return base.replace("\r", "").replace("\n", "").trim();
	}

	private static String sanitizeComment(String raw) {
		if (raw == null) return "";
		return raw.replace('\r', ' ').replace('\n', ' ').trim();
	}

	/** TiMidity++-safe token quoting (no backslash escapes). */
	static String quoteToken(String token) {
		if (token == null || token.isEmpty()) return null;
		if (token.indexOf('$') >= 0 || token.indexOf('\n') >= 0 || token.indexOf('\r') >= 0) return null;
		boolean needsQuote = false;
		for (int i = 0; i < token.length(); i++) {
			char c = token.charAt(i);
			if (Character.isWhitespace(c) || c == '#' || c == '"' || c == '\'') {
				needsQuote = true;
				break;
			}
		}
		if (!needsQuote) return token;
		if (token.indexOf('"') < 0) return "\"" + token + "\"";
		if (token.indexOf('\'') < 0) return "'" + token + "'";
		return null;
	}
}
