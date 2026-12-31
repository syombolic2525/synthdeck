/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

import android.content.Context;
import android.database.Cursor;
import android.provider.DocumentsContract;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import com.xperia64.timidityae.JNIHandler;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Discovers SoundFonts (.sf2/.sf3) and TiMidity configs (.cfg) available on the
 * device, indexes their presets lazily with an in-memory cache, matches candidates
 * for a MIDI channel's current program/drum kit, and applies a chosen candidate
 * live to a single channel without disturbing other channels.
 */
public final class SoundfontCatalog {

	private static final String TAG = "SoundfontCatalog";
	private static final int MAX_CFG_BYTES = 2 * 1024 * 1024;
	private static final int MAX_CFG_DEPTH = 6;
	private static final int MAX_SF_INDEX = 120;

	public static final int KIND_SF2 = 1;
	public static final int KIND_GUS_PAT = 2;

	private SoundfontCatalog() {}

	/** Discovered SoundFont or .cfg source. */
	public static final class SourceItem {
		public final String ref;
		public final String displayName;
		public final String shortName;
		public final boolean isCfg;
		public final boolean isSf3;
		public final boolean activeInConfig;
		public final long sizeHint;

		public SourceItem(String ref, String displayName, boolean isCfg, boolean isSf3,
		                  boolean activeInConfig, long sizeHint) {
			this.ref = ref;
			this.displayName = displayName;
			this.shortName = stripExt(displayName);
			this.isCfg = isCfg;
			this.isSf3 = isSf3;
			this.activeInConfig = activeInConfig;
			this.sizeHint = sizeHint;
		}
	}

	/** Single selectable preset candidate from another SoundFont or .cfg. */
	public static final class SwapCandidate {
		public final String key;
		public final String sourceRef;
		public final String sourceName;
		public final String shortSource;
		public final String presetName;
		public final String detailTag;
		public final boolean isCfg;
		public final boolean isDrum;
		public final boolean activeInConfig;
		/** 0 = exact (bank, prog), 1 = same GM prog bank 0, 2 = same prog variation bank, 3 = other */
		public final int matchTier;
		public final int sfBank;
		public final int sfPreset;
		public final int sfKey;
		public final int amp;
		public final int pan;
		public final int note;
		/** 0 = direct SF2/SF3, 1 = CFG %font/soundfont, 2 = CFG GUS .pat, 3 = CFG multi-note drumset */
		public final int cfgEntryKind;
		public final String cfgTargetFile;
		public final int cfgBankOrKit;
		public final int cfgProgram;

		public SwapCandidate(String key, String sourceRef, String sourceName, String shortSource,
		                     String presetName, String detailTag, boolean isCfg, boolean isDrum,
		                     boolean activeInConfig, int matchTier,
		                     int sfBank, int sfPreset, int sfKey, int amp, int pan, int note,
		                     int cfgEntryKind, String cfgTargetFile, int cfgBankOrKit, int cfgProgram) {
			this.key = key;
			this.sourceRef = sourceRef;
			this.sourceName = sourceName;
			this.shortSource = shortSource;
			this.presetName = presetName;
			this.detailTag = detailTag;
			this.isCfg = isCfg;
			this.isDrum = isDrum;
			this.activeInConfig = activeInConfig;
			this.matchTier = matchTier;
			this.sfBank = sfBank;
			this.sfPreset = sfPreset;
			this.sfKey = sfKey;
			this.amp = amp;
			this.pan = pan;
			this.note = note;
			this.cfgEntryKind = cfgEntryKind;
			this.cfgTargetFile = cfgTargetFile;
			this.cfgBankOrKit = cfgBankOrKit;
			this.cfgProgram = cfgProgram;
		}

		public String meterDisplayLabel() {
			String p = (presetName != null && !presetName.isEmpty()) ? presetName : ("#" + sfPreset);
			if (shortSource != null && !shortSource.isEmpty()) {
				return p + " [" + shortSource + "]";
			}
			return p;
		}
	}

	/** Parsed summary of a .cfg file for fast candidate matching without staging. */
	public static final class CfgSummary {
		public static final class PatchDef {
			public final boolean isDrum;
			public final int bank;
			public final int program; // melodic program or drum note (0..127)
			public final int kind;    // KIND_SF2 (%font) or KIND_GUS_PAT
			public final String targetFile;
			public final int sfBank;
			public final int sfPreset;
			public final int sfKey;
			public final int amp;
			public final int pan;
			public final int note;

			public PatchDef(boolean isDrum, int bank, int program, int kind, String targetFile,
			                int sfBank, int sfPreset, int sfKey, int amp, int pan, int note) {
				this.isDrum = isDrum;
				this.bank = bank;
				this.program = program;
				this.kind = kind;
				this.targetFile = targetFile;
				this.sfBank = sfBank;
				this.sfPreset = sfPreset;
				this.sfKey = sfKey;
				this.amp = amp;
				this.pan = pan;
				this.note = note;
			}
		}

		public final List<String> soundfontRefs = new ArrayList<>();
		public final List<PatchDef> melodic = new ArrayList<>();
		public final Map<Integer, List<PatchDef>> drumsets = new LinkedHashMap<>();
		public final List<String> dirs = new ArrayList<>();
	}

	private static final class CacheEntry<T> {
		final long stamp;
		final T value;
		CacheEntry(long stamp, T value) {
			this.stamp = stamp;
			this.value = value;
		}
	}

	private static final Map<String, CacheEntry<List<SoundfontInfo.PresetEntry>>> sf2Cache = new HashMap<>();
	private static final Map<String, CacheEntry<CfgSummary>> cfgCache = new HashMap<>();

	public static synchronized void clearCache() {
		sf2Cache.clear();
		cfgCache.clear();
	}

	/**
	 * Returns only the SoundFonts / .cfg files currently registered in the user's
	 * SoundFont manager list, preserving their exact configured order.
	 */
	public static List<SourceItem> listConfiguredSources(Context context, boolean allowSf3) {
        if (context == null) return Collections.emptyList();
        return configuredRows(SettingsStorage.getSoundfontList(context),
                ref -> SoundfontVault.prettyName(context, ref));
    }

    // Manager visibility is independent of direct filesystem access and current engine.
    // Keep the original ref for toggling, including disabled and legacy path entries.
    static List<SourceItem> configuredRows(List<String> configured,
            java.util.function.Function<String, String> displayName) {
        return configuredRows(configured, displayName, null);
    }

    static List<SourceItem> configuredRows(List<String> configured,
            java.util.function.Function<String, String> displayName,
            java.util.function.ToLongFunction<String> sizeResolver) {
        Map<String, SourceItem> rows = new LinkedHashMap<>();
        for (String raw : configured) {
            if (raw == null) continue;
            String clean = raw.trim();
            boolean enabled = !clean.startsWith("#");
            if (!enabled) clean = clean.substring(1).trim();
            if (clean.isEmpty()) continue;
            String key = normalizeDedupKey(clean);
            SourceItem old = rows.get(key);
            if (old != null && (!enabled || old.activeInConfig)) continue;
            String name = displayName.apply(clean);
            if (name == null || name.isEmpty()) name = clean;
            String lower = name.toLowerCase(Locale.ROOT);
            File file = clean.startsWith("content://") ? null : new File(clean);
            long sizeHint = file != null && file.isFile() ? file.length() : -1L;
            if (sizeHint <= 0 && sizeResolver != null) {
                sizeHint = sizeResolver.applyAsLong(clean);
            }
            rows.put(key, new SourceItem(clean, name, lower.endsWith(".cfg"), lower.endsWith(".sf3"),
                    enabled, sizeHint));
        }
        return new ArrayList<>(rows.values());
    }

	/**
	 * Discovers all selectable SoundFont (.sf2, plus .sf3 when {@code allowSf3}) and
	 * user .cfg files across: configured list (enabled + disabled), SAF library, and
	 * app SoundFont directories.
	 */
	public static List<SourceItem> discoverSources(Context context, boolean allowSf3) {
		if (context == null) return Collections.emptyList();
		Map<String, SourceItem> byKey = new LinkedHashMap<>();
		Map<String, String> keyByLowerName = new HashMap<>();
		Map<String, Integer> configuredOrder = new HashMap<>();
		Set<String> activeRefs = new HashSet<>();

		List<String> configured = SettingsStorage.getSoundfontList(context);
		int cfgOrderIdx = 0;
		for (String raw : configured) {
			if (raw == null) continue;
			String trimmed = raw.trim();
			if (trimmed.isEmpty()) continue;
			boolean enabled = !trimmed.startsWith("#");
			String clean = enabled ? trimmed : trimmed.substring(1).trim();
			if (clean.isEmpty()) continue;
			String normKey = normalizeDedupKey(clean);
			if (!configuredOrder.containsKey(normKey)) {
				configuredOrder.put(normKey, cfgOrderIdx++);
			}
			if (enabled) activeRefs.add(normKey);
			addSourceIfEligible(context, byKey, keyByLowerName, clean, null, enabled, -1L, allowSf3);
		}

		// Bookmarked SAF SoundFont library (fast listing without per-file describe I/O)
		if (SoundfontVault.hasLibrary(context)) {
			try {
				List<SoundfontVault.Entry> lib = SoundfontVault.listLibraryFast(context);
				for (SoundfontVault.Entry e : lib) {
					if (e == null || e.uri == null) continue;
					boolean active = activeRefs.contains(normalizeDedupKey(e.uri));
					addSourceIfEligible(context, byKey, keyByLowerName, e.uri, e.name, active, e.size, allowSf3);
				}
			} catch (Exception e) {
				Log.w(TAG, "Library scan skipped", e);
			}
		}

		// Local app data soundfonts folder + internal built-in TimGM6mb folder
		List<File> localDirs = new ArrayList<>();
		if (SettingsStorage.dataFolder != null && !SettingsStorage.dataFolder.isEmpty()) {
			localDirs.add(new File(SettingsStorage.dataFolder, "soundfonts"));
			localDirs.add(new File(SettingsStorage.dataFolder, "timidity"));
		}
		File defaultRoot = SettingsStorage.getDefaultDataRoot(context);
		if (defaultRoot != null) {
			localDirs.add(new File(defaultRoot, "soundfonts"));
		}
		File filesDir = context.getFilesDir();
		if (filesDir != null) {
			localDirs.add(new File(filesDir, "soundfonts"));
		}

		Set<String> visitedDirs = new HashSet<>();
		for (File dir : localDirs) {
			if (dir == null || !dir.isDirectory()) continue;
			String canonDir;
			try { canonDir = dir.getCanonicalPath(); } catch (IOException e) { canonDir = dir.getAbsolutePath(); }
			if (!visitedDirs.add(canonDir)) continue;
			File[] children = dir.listFiles();
			if (children == null) continue;
			for (File f : children) {
				if (f == null || !f.isFile()) continue;
				String name = f.getName();
				// Skip auto-generated master timidity.cfg
				if ("timidity.cfg".equalsIgnoreCase(name)) continue;
				String path = f.getAbsolutePath();
				boolean active = activeRefs.contains(normalizeDedupKey(path));
				addSourceIfEligible(context, byKey, keyByLowerName, path, name, active, f.length(), allowSf3);
			}
		}

		List<SourceItem> out = new ArrayList<>(byKey.values());
		Collections.sort(out, (a, b) -> {
			Integer oa = configuredOrder.get(normalizeDedupKey(a.ref));
			Integer ob = configuredOrder.get(normalizeDedupKey(b.ref));
			if (oa != null && ob != null) return Integer.compare(oa, ob);
			if (oa != null) return -1;
			if (ob != null) return 1;
			if (a.isCfg != b.isCfg) return a.isCfg ? 1 : -1;
			return a.displayName.compareToIgnoreCase(b.displayName);
		});
		return out;
	}

	private static void addSourceIfEligible(Context context, Map<String, SourceItem> byKey,
	                                        Map<String, String> keyByLowerName,
	                                        String ref, String knownName, boolean active,
	                                        long sizeHint, boolean allowSf3) {
		String name = knownName;
		if (name == null || name.isEmpty()) {
			name = SoundfontVault.prettyName(context, ref);
		}
		if (name == null || name.isEmpty()) return;
		String lower = name.toLowerCase(Locale.ROOT);
		boolean isSf2 = lower.endsWith(".sf2");
		boolean isSf3 = lower.endsWith(".sf3");
		boolean isCfg = lower.endsWith(".cfg");
		if (!isSf2 && !(isSf3 && allowSf3) && !isCfg) return;
		if (!ref.startsWith("content://")) {
			File f = new File(ref);
			if (!f.isFile() || !f.canRead()) return;
			if (sizeHint < 0) sizeHint = f.length();
		}
		String key = normalizeDedupKey(ref);
		SourceItem existing = byKey.get(key);
		// Do not merge different paths/URIs by filename alone: distinct folders can share names.
		if (existing == null || (active && !existing.activeInConfig)) {
			byKey.put(key, new SourceItem(ref, name, isCfg, isSf3, active, sizeHint));
			if (keyByLowerName != null && !keyByLowerName.containsKey(lower)) {
				keyByLowerName.put(lower, key);
			}
		}
	}

	private static String normalizeDedupKey(String ref) {
		if (ref == null) return "";
		if (ref.startsWith("content://")) return ref;
		try {
			return new File(ref).getCanonicalPath();
		} catch (Exception e) {
			return ref;
		}
	}

	/**
	 * Queries matching presets across all discovered SoundFonts and .cfg files for a channel.
	 *
	 * @param sameProgramOnly true to return only matching program / drum kit candidates (across all banks)
	 * @param sourceFilterRef optional specific {@link SourceItem#ref} to inspect (null = all sources)
	 */
	public static List<SwapCandidate> findCandidates(Context context, List<SourceItem> sources,
	                                                 int targetBank, int targetProgram, boolean isDrum,
	                                                 boolean sameProgramOnly, String sourceFilterRef,
	                                                 boolean allowGusPat) {
		if (context == null || sources == null || sources.isEmpty()) return Collections.emptyList();
		List<SwapCandidate> out = new ArrayList<>();
		Map<String, List<SourceItem>> byLowerName = new HashMap<>();
		for (SourceItem s : sources) {
			if (s != null && s.displayName != null) {
				String key = s.displayName.toLowerCase(Locale.ROOT);
				List<SourceItem> bucket = byLowerName.get(key);
				if (bucket == null) {
					bucket = new ArrayList<>();
					byLowerName.put(key, bucket);
				}
				bucket.add(s);
			}
		}

		int indexed = 0;
		Set<String> seenGlobal = new HashSet<>();
		for (SourceItem src : sources) {
			if (src == null) continue;
			if (sourceFilterRef != null && !sourceFilterRef.equals(src.ref)) continue;
			if (++indexed > MAX_SF_INDEX) break;

			if (!src.isCfg) {
				List<SoundfontInfo.PresetEntry> presets = getSf2Presets(context, src);
				if (presets.isEmpty()) continue;
				for (SoundfontInfo.PresetEntry p : presets) {
					boolean presetIsDrum = (p.bank >= 128);
					if (presetIsDrum != isDrum) continue;
					int tier;
					if (isDrum) {
						if (p.preset == targetProgram) tier = 0;
						else if (p.preset == 0) tier = 1;
						else tier = 3;
					} else {
						if (p.bank == targetBank && p.preset == targetProgram) tier = 0;
						else if (p.bank == 0 && p.preset == targetProgram) tier = 1;
						else if (p.preset == targetProgram) tier = 2;
						else tier = 3;
					}
					if (sameProgramOnly && tier > 2) continue;
					String dedup = "sf|" + normalizeDedupKey(src.ref) + "|" + p.bank + "|" + p.preset;
					if (!seenGlobal.add(dedup)) continue;
					String key = "sf2|" + src.ref + "|" + p.bank + "|" + p.preset;
					String tag = isDrum
							? String.format(Locale.US, "SF2 · Kit #%03d", p.preset)
							: String.format(Locale.US, "%s · Bank %03d #%03d", src.isSf3 ? "SF3" : "SF2", p.bank, p.preset);
					out.add(new SwapCandidate(
							key, src.ref, src.displayName, src.shortName,
							p.name, tag, false, isDrum, src.activeInConfig, tier,
							p.bank, p.preset, -1, -1, -1, -1,
							0, null, p.bank, p.preset));
				}
			} else {
				CfgSummary cfg = getCfgSummary(context, src, byLowerName);
				if (cfg == null) continue;
				Set<String> seenCfgKeys = new HashSet<>();
				Set<String> coveredCfgSlots = new HashSet<>();
				if (!isDrum) {
					for (CfgSummary.PatchDef d : cfg.melodic) {
						if (d.kind == KIND_GUS_PAT && !allowGusPat) continue;
						int tier;
						if (d.bank == targetBank && d.program == targetProgram) tier = 0;
						else if (d.bank == 0 && d.program == targetProgram) tier = 1;
						else if (d.program == targetProgram) tier = 2;
						else tier = 3;
						if (sameProgramOnly && tier > 2) continue;
						String key = "cfg|" + src.ref + "|m|" + d.bank + "|" + d.program + "|" + d.targetFile + "|" + d.sfBank + "|" + d.sfPreset;
						if (!seenCfgKeys.add(key)) continue;
						coveredCfgSlots.add(d.bank + "|" + d.program);
						String presetLabel = describeCfgPatch(d);
						String tag = d.kind == KIND_GUS_PAT
								? String.format(Locale.US, "CFG .pat · Bank %03d #%03d", d.bank, d.program)
								: String.format(Locale.US, "CFG %%font · Bank %03d #%03d", d.bank, d.program);
						out.add(new SwapCandidate(
								key, src.ref, src.displayName, src.shortName,
								presetLabel, tag, true, false, src.activeInConfig, tier,
								d.sfBank, d.sfPreset, d.sfKey, d.amp, d.pan, d.note,
								d.kind, d.targetFile, d.bank, d.program));
					}
				} else {
					for (Map.Entry<Integer, List<CfgSummary.PatchDef>> entry : cfg.drumsets.entrySet()) {
						int kit = entry.getKey();
						List<CfgSummary.PatchDef> defs = entry.getValue();
						if (defs == null || defs.isEmpty()) continue;
						boolean hasUsable = false;
						for (CfgSummary.PatchDef d : defs) {
							if (d.kind == KIND_SF2 || allowGusPat) {
								hasUsable = true;
								break;
							}
						}
						if (!hasUsable) continue;
						int tier = (kit == targetProgram) ? 0 : (kit == 0 ? 1 : 3);
						if (sameProgramOnly && tier > 1) continue;
						String key = "cfg|" + src.ref + "|d|" + kit;
						if (!seenCfgKeys.add(key)) continue;
						coveredCfgSlots.add("d|" + kit);
						String label = String.format(Locale.US, "Drumset #%03d (%d keys)", kit, defs.size());
						String tag = String.format(Locale.US, "CFG Drumset · Kit #%03d", kit);
						out.add(new SwapCandidate(
								key, src.ref, src.displayName, src.shortName,
								label, tag, true, true, src.activeInConfig, tier,
								128, kit, -1, -1, -1, -1,
								3, null, kit, kit));
					}
				}
				// Also inspect `soundfont <file>` directives inside this .cfg
				for (String sfRef : cfg.soundfontRefs) {
					SourceItem linked = resolveUniqueByRef(byLowerName, sfRef, false);
					if (linked == null) continue;
					List<SoundfontInfo.PresetEntry> presets = getSf2Presets(context, linked);
					for (SoundfontInfo.PresetEntry p : presets) {
						boolean presetIsDrum = (p.bank >= 128);
						if (presetIsDrum != isDrum) continue;
						// Skip if this .cfg already overrides the same (bank, program) or drum kit
						String slot = isDrum ? ("d|" + p.preset) : (p.bank + "|" + p.preset);
						if (coveredCfgSlots.contains(slot)) continue;
						int tier;
						if (isDrum) {
							tier = (p.preset == targetProgram) ? 0 : (p.preset == 0 ? 1 : 3);
						} else {
							if (p.bank == targetBank && p.preset == targetProgram) tier = 0;
							else if (p.bank == 0 && p.preset == targetProgram) tier = 1;
							else if (p.preset == targetProgram) tier = 2;
							else tier = 3;
						}
						if (sameProgramOnly && tier > 2) continue;
						String key = "cfg-sf|" + src.ref + "|" + linked.ref + "|" + p.bank + "|" + p.preset;
						if (!seenCfgKeys.add(key)) continue;
						String tag = isDrum
								? String.format(Locale.US, "CFG -> %s · Kit #%03d", linked.shortName, p.preset)
								: String.format(Locale.US, "CFG -> %s · Bank %03d #%03d", linked.shortName, p.bank, p.preset);
						out.add(new SwapCandidate(
								key, src.ref, src.displayName, src.shortName,
								p.name, tag, true, isDrum, src.activeInConfig, tier,
								p.bank, p.preset, -1, -1, -1, -1,
								1, sfRef, p.bank, p.preset));
					}
				}
			}
		}

		Collections.sort(out, new Comparator<SwapCandidate>() {
			@Override
			public int compare(SwapCandidate a, SwapCandidate b) {
				if (a.matchTier != b.matchTier) return Integer.compare(a.matchTier, b.matchTier);
				if (a.isCfg != b.isCfg) return a.isCfg ? 1 : -1;
				int s = a.sourceName.compareToIgnoreCase(b.sourceName);
				if (s != 0) return s;
				if (a.sfBank != b.sfBank) return Integer.compare(a.sfBank, b.sfBank);
				return Integer.compare(a.sfPreset, b.sfPreset);
			}
		});
		return out;
	}

	/**
	 * Materializes/stages the selected candidate lazily and applies it live to channel {@code ch}.
	 * Must be called off the UI thread.
	 */
	public static boolean applyCandidate(Context context, int ch, SwapCandidate cand) {
		if (context == null || cand == null) return false;
		String label = cand.meterDisplayLabel();
		if (!cand.isCfg) {
			String enginePath = SoundfontVault.enginePathFor(context, cand.sourceRef);
			if (enginePath == null || enginePath.isEmpty()) return false;
			File sfFile = new File(enginePath);
			if (!sfFile.isFile() || sfFile.length() <= 0L) return false;
			return JNIHandler.setChannelExternalInstrumentOverride(
					ch, KIND_SF2, enginePath, cand.isDrum,
					cand.isDrum ? 128 : cand.sfBank, cand.sfPreset, -1,
					cand.amp, cand.pan, cand.note, label, cand.key,
					SongMixPresetStore.ExternalInstrumentSpec.fromCandidate(cand));
		}

		// Stage .cfg (and all its referenced SF2/.pat/source files) via SoundfontVault
		String stagedCfgPath = SoundfontVault.enginePathFor(context, cand.sourceRef);
		if (stagedCfgPath == null || stagedCfgPath.isEmpty()) return false;
		File stagedCfgFile = new File(stagedCfgPath);
		if (!stagedCfgFile.isFile()) return false;
		CfgSummary staged = parseCfgFile(stagedCfgFile);
		if (staged == null) return false;
		File stageRoot = SoundfontVault.stagedRoot(context, stagedCfgFile);
		List<File> searchDirs = buildSearchDirs(stagedCfgFile.getParentFile(), staged.dirs);

		if (cand.cfgEntryKind == 3 && cand.isDrum) {
			List<CfgSummary.PatchDef> defs = staged.drumsets.get(cand.cfgBankOrKit);
			if (defs == null || defs.isEmpty()) return false;
			List<Integer> keys = new ArrayList<>();
			List<Integer> kinds = new ArrayList<>();
			List<String> paths = new ArrayList<>();
			List<Integer> sfBanks = new ArrayList<>();
			List<Integer> sfPresets = new ArrayList<>();
			List<Integer> sfKeys = new ArrayList<>();
			List<Integer> amps = new ArrayList<>();
			List<Integer> pans = new ArrayList<>();
			List<Integer> notes = new ArrayList<>();
			boolean allowPat = !JNIHandler.isUsingFluidSynth();
			for (CfgSummary.PatchDef d : defs) {
				if (d.kind == KIND_GUS_PAT && !allowPat) continue;
				File target = resolveInDirs(d.targetFile, searchDirs, stageRoot);
				if (target == null) continue;
				keys.add(d.program);
				kinds.add(d.kind);
				paths.add(target.getAbsolutePath());
				sfBanks.add(d.sfBank);
				sfPresets.add(d.sfPreset);
				sfKeys.add(d.sfKey >= 0 ? d.sfKey : d.program);
				amps.add(d.amp);
				pans.add(d.pan);
				notes.add(d.note);
			}
			if (keys.isEmpty()) return false;
			return JNIHandler.setChannelExternalDrumKitOverride(
					ch, toIntArray(keys), toIntArray(kinds), paths.toArray(new String[0]),
					toIntArray(sfBanks), toIntArray(sfPresets), toIntArray(sfKeys),
					toIntArray(amps), toIntArray(pans), toIntArray(notes),
					label, cand.key,
					SongMixPresetStore.ExternalInstrumentSpec.fromCandidate(cand));
		}

		// Single melodic/drum %font, soundfont, or .pat inside the staged .cfg
		File resolved = resolveInDirs(cand.cfgTargetFile, searchDirs, stageRoot);
		if (resolved == null && !staged.soundfontRefs.isEmpty()) {
			// Fallback to matching soundfont directive inside staged cfg
			String wantBase = cand.cfgTargetFile != null
					? new File(cand.cfgTargetFile.replace('\\', '/')).getName() : "";
			for (String ref : staged.soundfontRefs) {
				File f = resolveInDirs(ref, searchDirs, stageRoot);
				if (f != null && (wantBase.isEmpty() || matchesStagedBaseName(f.getName(), wantBase))) {
					resolved = f;
					break;
				}
			}
		}
		if (resolved == null) {
			// Also match by (bank, prog) inside staged melodic patches (since staging rewrites paths)
			for (CfgSummary.PatchDef d : staged.melodic) {
				if (d.bank == cand.cfgBankOrKit && d.program == cand.cfgProgram && d.kind == cand.cfgEntryKind) {
					resolved = resolveInDirs(d.targetFile, searchDirs, stageRoot);
					if (resolved != null) break;
				}
			}
		}
		if (resolved == null) return false;
		int kind = (cand.cfgEntryKind == KIND_GUS_PAT) ? KIND_GUS_PAT : KIND_SF2;
		return JNIHandler.setChannelExternalInstrumentOverride(
				ch, kind, resolved.getAbsolutePath(), cand.isDrum,
				cand.isDrum ? 128 : cand.sfBank, cand.sfPreset, cand.sfKey,
				cand.amp, cand.pan, cand.note, label, cand.key,
				SongMixPresetStore.ExternalInstrumentSpec.fromCandidate(cand));
	}

	/**
	 * Finds a unique .cfg source matching a saved patch after the original file was renamed
	 * or its URI changed. Matching uses structural patch coordinates (bank, program and
	 * target font) rather than the filename, and returns null when zero or multiple cfg
	 * files match so a different instrument is never substituted silently.
	 */
	public static SourceItem findRenamedCfgSource(Context context, List<SourceItem> sources,
	                                              boolean isDrum, int cfgEntryKind,
	                                              String cfgTargetFile, int cfgBankOrKit,
	                                              int cfgProgram, int sfBank, int sfPreset,
	                                              String oldSourceName) {
		if (sources == null || sources.isEmpty()) return null;
		Map<String, List<SourceItem>> byLowerName = new HashMap<>();
		for (SourceItem s : sources) {
			if (s == null || s.displayName == null) continue;
			String key = s.displayName.toLowerCase(Locale.ROOT);
			List<SourceItem> bucket = byLowerName.get(key);
			if (bucket == null) {
				bucket = new ArrayList<>();
				byLowerName.put(key, bucket);
			}
			bucket.add(s);
		}
		List<SourceItem> matches = new ArrayList<>();
		Set<String> seenRefs = new HashSet<>();
		for (SourceItem src : sources) {
			if (src == null || !src.isCfg) continue;
			CfgSummary cfg = getCfgSummary(context, src, byLowerName);
			if (cfg == null || !matchesSavedPatch(cfg, isDrum, cfgEntryKind, cfgTargetFile,
					cfgBankOrKit, cfgProgram, sfBank, sfPreset)) continue;
			if (seenRefs.add(src.ref)) matches.add(src);
		}
		if (matches.isEmpty()) return null;
		if (matches.size() == 1) return matches.get(0);
		return pickBestNamedMatch(matches, oldSourceName);
	}

	/**
	 * Multiple cfg files can contain the same target SF2 patch (for example a single-font
	 * cfg and a combined multi-font cfg). Pick the candidate whose filename is clearly
	 * closest to the saved original name, and return null when that choice is ambiguous.
	 */
	private static SourceItem pickBestNamedMatch(List<SourceItem> matches, String oldName) {
		String oldStem = cfgStem(oldName);
		if (oldStem.isEmpty()) return null;
		SourceItem best = null;
		double bestScore = -1.0;
		double secondScore = -1.0;
		boolean tied = false;
		for (SourceItem src : matches) {
			double score = nameSimilarity(oldStem, cfgStem(src.displayName));
			if (score > bestScore) {
				secondScore = bestScore;
				bestScore = score;
				best = src;
				tied = false;
			} else if (score == bestScore) {
				tied = true;
			} else if (score > secondScore) {
				secondScore = score;
			}
		}
		if (best == null || tied || bestScore < 0.55) return null;
		if (secondScore >= 0.0 && bestScore - secondScore < 0.08) return null;
		return best;
	}

	private static String cfgStem(String pathOrName) {
		String base = cfgBaseName(pathOrName).toLowerCase(Locale.ROOT);
		int dot = base.lastIndexOf('.');
		return dot > 0 ? base.substring(0, dot) : base;
	}

	private static double nameSimilarity(String a, String b) {
		if (a == null || b == null || a.isEmpty() || b.isEmpty()) return 0.0;
		if (a.equals(b)) return 1.0;
		int max = Math.max(a.length(), b.length());
		return 1.0 - ((double) levenshtein(a, b) / max);
	}

	private static int levenshtein(String a, String b) {
		int[] prev = new int[b.length() + 1];
		int[] cur = new int[b.length() + 1];
		for (int j = 0; j <= b.length(); j++) prev[j] = j;
		for (int i = 1; i <= a.length(); i++) {
			cur[0] = i;
			for (int j = 1; j <= b.length(); j++) {
				int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
				cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
			}
			int[] tmp = prev;
			prev = cur;
			cur = tmp;
		}
		return prev[b.length()];
	}

	private static boolean matchesSavedPatch(CfgSummary cfg, boolean isDrum, int cfgEntryKind,
	                                         String cfgTargetFile, int cfgBankOrKit,
	                                         int cfgProgram, int sfBank, int sfPreset) {
		if (cfg == null) return false;
		if (cfgEntryKind == 3 && isDrum) {
			List<CfgSummary.PatchDef> defs = cfg.drumsets.get(cfgBankOrKit);
			if (defs == null || defs.isEmpty()) return false;
			if (cfgTargetFile == null || cfgTargetFile.isEmpty()) return true;
			for (CfgSummary.PatchDef d : defs) {
				if (patchTargetMatches(d, cfgTargetFile, sfBank, sfPreset)) return true;
			}
			return false;
		}
		if (isDrum) {
			List<CfgSummary.PatchDef> defs = cfg.drumsets.get(cfgBankOrKit);
			if (defs == null) return false;
			for (CfgSummary.PatchDef d : defs) {
				if (d.program == cfgProgram && d.kind == cfgEntryKind
						&& patchTargetMatches(d, cfgTargetFile, sfBank, sfPreset)) return true;
			}
			return false;
		}
		for (CfgSummary.PatchDef d : cfg.melodic) {
			if (d.bank == cfgBankOrKit && d.program == cfgProgram && d.kind == cfgEntryKind
					&& patchTargetMatches(d, cfgTargetFile, sfBank, sfPreset)) return true;
		}
		return false;
	}

	private static boolean patchTargetMatches(CfgSummary.PatchDef d, String wantTarget,
	                                          int sfBank, int sfPreset) {
		if (d == null) return false;
		if (wantTarget == null || wantTarget.isEmpty()) return true;
		String wantBase = cfgBaseName(wantTarget);
		String haveBase = cfgBaseName(d.targetFile);
		if (!wantBase.isEmpty() && !haveBase.isEmpty()) {
			return haveBase.equalsIgnoreCase(wantBase)
					|| matchesStagedBaseName(haveBase, wantBase)
					|| matchesStagedBaseName(wantBase, haveBase);
		}
		return sfBank >= 0 && d.sfBank == sfBank && d.sfPreset == sfPreset;
	}

	static String decodePercent(String s) {
		if (s == null || s.indexOf('%') < 0) return s;
		int len = s.length();
		java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream(len);
		for (int i = 0; i < len; ) {
			char c = s.charAt(i);
			if (c == '%' && i + 2 < len) {
				int hi = Character.digit(s.charAt(i + 1), 16);
				int lo = Character.digit(s.charAt(i + 2), 16);
				if (hi >= 0 && lo >= 0) {
					bytes.write((hi << 4) | lo);
					i += 3;
					continue;
				}
			}
			int cp = s.codePointAt(i);
			int cc = Character.charCount(cp);
			byte[] utf8 = s.substring(i, i + cc).getBytes(java.nio.charset.StandardCharsets.UTF_8);
			bytes.write(utf8, 0, utf8.length);
			i += cc;
		}
		return new String(bytes.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
	}

	private static String cfgBaseName(String path) {
		if (path == null || path.isEmpty()) return "";
		boolean isContentUri = path.startsWith("content://");
		String norm = decodePercent(path).replace('\\', '/');
		int slash = norm.lastIndexOf('/');
		if (slash >= 0) norm = norm.substring(slash + 1);
		if (isContentUri) {
			int colon = norm.lastIndexOf(':');
			return colon >= 0 ? norm.substring(colon + 1) : norm;
		}
		return norm;
	}

	private static List<SoundfontInfo.PresetEntry> getSf2Presets(Context context, SourceItem src) {
		long stamp = stampOf(context, src);
		synchronized (SoundfontCatalog.class) {
			CacheEntry<List<SoundfontInfo.PresetEntry>> cached = sf2Cache.get(src.ref);
			if (stamp != Long.MIN_VALUE && cached != null && cached.stamp == stamp) return cached.value;
		}
		List<SoundfontInfo.PresetEntry> parsed = Collections.emptyList(); boolean readOk = false;
		if (src.ref.startsWith("content://")) {
			try (ParcelFileDescriptor pfd = context.getContentResolver().openFileDescriptor(Uri.parse(src.ref), "r")) {
				if (pfd != null) {
					try (FileInputStream fis = new FileInputStream(pfd.getFileDescriptor())) {
						parsed = SoundfontInfo.listSf2Presets(fis); readOk = true;
					}
				}
			} catch (Exception e) {
				Log.w(TAG, "SF2 header scan failed for " + src.displayName, e);
			}
		} else {
			File f = new File(src.ref);
			if (f.isFile()) {
				try (FileInputStream fis = new FileInputStream(f)) {
					parsed = SoundfontInfo.listSf2Presets(fis); readOk = true;
				} catch (Exception e) {
					Log.w(TAG, "SF2 header scan failed for " + src.displayName, e);
				}
			}
		}
		synchronized (SoundfontCatalog.class) {
			if (sf2Cache.size() > 256) sf2Cache.clear();
			if (readOk && stamp != Long.MIN_VALUE) sf2Cache.put(src.ref, new CacheEntry<>(stamp, parsed));
		}
		return parsed;
	}

	static SourceItem resolveUniqueByRef(Map<String, List<SourceItem>> byLowerName, String ref, boolean wantCfg) {
		if (byLowerName == null || ref == null || ref.isEmpty()) return null;
		String normRef = ref.replace('\\', '/');
		String baseName = new File(normRef).getName().toLowerCase(Locale.ROOT);
		List<SourceItem> bucket = byLowerName.get(baseName);
		if (bucket == null || bucket.isEmpty()) return null;
		List<SourceItem> matching = new ArrayList<>();
		for (SourceItem item : bucket) {
			if (item != null && item.isCfg == wantCfg) matching.add(item);
		}
		if (matching.isEmpty()) return null;
		if (matching.size() == 1) return matching.get(0);
		String suffixLower = SoundfontVault.stripDriveAndLeadingSlashes(normRef).toLowerCase(Locale.ROOT);
		String slashSuffix = "/" + suffixLower;
		SourceItem unique = null;
		for (SourceItem item : matching) {
			if (item.ref == null) continue;
			String refLower = decodePercent(item.ref).replace('\\', '/').toLowerCase(Locale.ROOT);
			if (refLower.equals(suffixLower) || refLower.endsWith(slashSuffix)
					|| refLower.endsWith(":" + suffixLower)) {
				if (unique != null && !unique.ref.equals(item.ref)) return null;
				unique = item;
			}
		}
		return unique;
	}

	private static CfgSummary getCfgSummary(Context context, SourceItem src, Map<String, List<SourceItem>> byLowerName) {
		long stamp = stampOf(context, src);
		synchronized (SoundfontCatalog.class) {
			CacheEntry<CfgSummary> cached = cfgCache.get(src.ref);
			if (stamp != Long.MIN_VALUE && cached != null && cached.stamp == stamp) return cached.value;
		}
		CfgSummary parsed = null;
		if (src.ref.startsWith("content://")) {
			parsed = parseCfgSaf(context, src.ref, byLowerName, new CfgState(), 0);
		} else {
			File f = new File(src.ref);
			if (f.isFile()) {
				parsed = parseCfgFile(f);
			}
		}
		if (parsed == null) return new CfgSummary();
		synchronized (SoundfontCatalog.class) {
			if (cfgCache.size() > 256) cfgCache.clear();
			if (stamp != Long.MIN_VALUE) cfgCache.put(src.ref, new CacheEntry<>(stamp, parsed));
		}
		return parsed;
	}

	// TiMidity keeps progbase across source calls, but each file selects its own bank.
	private static final class CfgState {
		final Set<String> visited = new HashSet<>();
		int progBase;
	}

	private static CfgSummary parseCfgSaf(Context context, String uriStr, Map<String, List<SourceItem>> byLowerName,
	                                      CfgState state, int depth) {
		if (context == null || uriStr == null || depth > MAX_CFG_DEPTH || !state.visited.add(uriStr)) return null;
		try {
			String text;
			try (InputStream in = context.getContentResolver().openInputStream(Uri.parse(uriStr))) {
				if (in == null) return null;
				byte[] raw = readBounded(in, MAX_CFG_BYTES);
				text = TextDecoder.stripBom(TextDecoder.decodeAuto(raw, 0, raw.length));
			} catch (Exception e) {
				Log.w(TAG, "CFG SAF scan failed", e);
				return null;
			}
			if (byLowerName == null || depth >= MAX_CFG_DEPTH) return parseCfgText(text, null, state);
			return parseCfgText(text, rel -> {
				SourceItem child = resolveUniqueByRef(byLowerName, rel, true);
				if (child == null) return null;
				return child.ref.startsWith("content://")
						? parseCfgSaf(context, child.ref, byLowerName, state, depth + 1)
						: parseCfgFile(new File(child.ref), state, depth + 1);
			}, state);
		} finally {
			state.visited.remove(uriStr);
		}
	}

	private static void mergeCfgSummary(CfgSummary dst, CfgSummary sub, String subRelDir) {
		boolean hasRelDir = subRelDir != null && !subRelDir.isEmpty();
		if (hasRelDir && !dst.dirs.contains(subRelDir)) dst.dirs.add(subRelDir);
		for (String d : sub.dirs) {
			String adj = (hasRelDir && !d.startsWith("/") && !(d.length() >= 2 && d.charAt(1) == ':'))
					? subRelDir + "/" + d : d;
			if (!dst.dirs.contains(adj)) dst.dirs.add(adj);
		}
		for (String sf : sub.soundfontRefs) {
			String adj = (hasRelDir && !sf.startsWith("/") && !(sf.length() >= 2 && sf.charAt(1) == ':'))
					? subRelDir + "/" + sf : sf;
			if (!dst.soundfontRefs.contains(adj)) dst.soundfontRefs.add(adj);
		}
		for (CfgSummary.PatchDef p : sub.melodic) {
			addCfgPatch(dst, adjustPatchSubdir(p, hasRelDir ? subRelDir : null));
		}
		for (Map.Entry<Integer, List<CfgSummary.PatchDef>> e : sub.drumsets.entrySet()) {
			for (CfgSummary.PatchDef p : e.getValue()) {
				addCfgPatch(dst, adjustPatchSubdir(p, hasRelDir ? subRelDir : null));
			}
		}
	}

	private static CfgSummary.PatchDef adjustPatchSubdir(CfgSummary.PatchDef p, String subRelDir) {
		if (subRelDir == null || subRelDir.isEmpty() || p.targetFile == null) return p;
		String tf = p.targetFile.replace('\\', '/');
		if (tf.startsWith("/") || (tf.length() >= 2 && tf.charAt(1) == ':')) return p;
		return new CfgSummary.PatchDef(p.isDrum, p.bank, p.program, p.kind,
				subRelDir + "/" + tf, p.sfBank, p.sfPreset, p.sfKey, p.amp, p.pan, p.note);
	}

	/** Pure-Java .cfg text parser for indexing & JVM unit tests. */
	public static CfgSummary parseCfgText(String text) {
		return parseCfgText(text, null);
	}

	interface SourceLoader {
		CfgSummary load(String ref);
	}

	static CfgSummary parseCfgText(String text, SourceLoader sourceLoader) {
		return parseCfgText(text, sourceLoader, new CfgState());
	}

	private static CfgSummary parseCfgText(String text, SourceLoader sourceLoader, CfgState state) {
		CfgSummary out = new CfgSummary();
		if (text == null || text.isEmpty()) return out;
		parseCfgTextInto(text, out, null, state, 0, sourceLoader);
		return out;
	}

	public static CfgSummary parseCfgFile(File cfgFile) {
		return parseCfgFile(cfgFile, new CfgState(), 0);
	}

	private static CfgSummary parseCfgFile(File cfgFile, CfgState state, int depth) {
		if (cfgFile == null || !cfgFile.isFile() || depth > MAX_CFG_DEPTH) return null;
		String canon;
		try { canon = cfgFile.getCanonicalPath(); } catch (IOException e) { canon = cfgFile.getAbsolutePath(); }
		if (!state.visited.add(canon)) return null;
		try (FileInputStream fis = new FileInputStream(cfgFile)) {
			CfgSummary out = new CfgSummary();
			byte[] raw = readBounded(fis, MAX_CFG_BYTES);
			String text = TextDecoder.stripBom(TextDecoder.decodeAuto(raw, 0, raw.length));
			parseCfgTextInto(text, out, cfgFile.getParentFile(), state, depth, null);
			return out;
		} catch (Exception ignored) {
			return null;
		} finally {
			state.visited.remove(canon);
		}
	}

	private static void parseCfgTextInto(String text, CfgSummary out, File baseDir,
	                                     CfgState state, int depth, SourceLoader sourceLoader) {
		boolean inDrum = false;
		int curBank = 0;
		for (String rawLine : text.split("\\r?\\n")) {
			String line = stripComment(rawLine).trim();
			if (line.isEmpty() || line.startsWith(";")) continue;
			List<String> toks = java.util.Arrays.asList(SoundfontVault.tokenize(line));
			if (toks.isEmpty()) continue;
			String head = toks.get(0).toLowerCase(Locale.ROOT);
			if ("dir".equals(head) && toks.size() >= 2) {
				for (int ti = 1; ti < toks.size(); ti++) {
					out.dirs.add(toks.get(ti));
				}
			} else if ("progbase".equals(head) && toks.size() >= 2) {
				Integer v = tryInt(toks.get(1));
				if (v != null) state.progBase = v;
			} else if (("bank".equals(head) || "drumset".equals(head)) && toks.size() >= 2) {
				boolean drum = "drumset".equals(head);
				int index = 1;
				Integer number = tryInt(toks.get(index));
				if (number == null && toks.size() >= 3) number = tryInt(toks.get(++index)); // map ID
				if (number == null) continue;
				int bank = drum ? number - state.progBase : number;
				if (bank < 0 || bank > 127) continue;
				if (index + 1 == toks.size()) {
					inDrum = drum;
					curBank = bank;
				} else {
					// An inline assignment applies to this patch only, not the current section.
					parseCfgPatch(out, toks.subList(index + 1, toks.size()), drum, bank, state.progBase);
				}
			} else if ("soundfont".equals(head) && toks.size() >= 2) {
				String sf = toks.get(1);
				if (!out.soundfontRefs.contains(sf)) out.soundfontRefs.add(sf);
			} else if (("source".equals(head) || "trysource".equals(head)) && toks.size() >= 2 && depth < MAX_CFG_DEPTH) {
				for (int ti = 1; ti < toks.size(); ti++) {
					String srcTarget = toks.get(ti);
					if (baseDir != null) {
						List<File> dirs = buildSearchDirs(baseDir, out.dirs);
						File child = resolveInDirs(srcTarget, dirs);
						if (child != null) {
							String subRel = null;
							File childParent = child.getParentFile();
							if (childParent != null && !childParent.equals(baseDir)) {
								try {
									String bp = baseDir.getCanonicalPath();
									String cp = childParent.getCanonicalPath();
									if (cp.startsWith(bp + File.separator)) {
										subRel = cp.substring(bp.length() + 1).replace(File.separatorChar, '/');
									}
								} catch (IOException ignored) {}
							}
							CfgSummary sub = parseCfgFile(child, state, depth + 1);
							if (sub != null) mergeCfgSummary(out, sub, subRel);
						}
					} else if (sourceLoader != null) {
						// Resolve SAF includes in place so later parent overrides still win.
						CfgSummary sub = sourceLoader.load(srcTarget);
						if (sub == null) continue;
						String rel = srcTarget.replace('\\', '/');
						int slash = rel.lastIndexOf('/');
						mergeCfgSummary(out, sub, slash > 0 ? rel.substring(0, slash) : null);
					}
				}
			} else {
				parseCfgPatch(out, toks, inDrum, curBank, state.progBase);
			}
		}
	}

	private static void parseCfgPatch(CfgSummary out, List<String> toks, boolean inDrum, int curBank, int progBase) {
		Integer elemRaw = tryInt(toks.get(0));
		if (elemRaw == null || toks.size() < 2) return;
		int elem = inDrum ? elemRaw : (elemRaw - progBase);
		if (elem < 0 || elem > 127) return;

		String second = toks.get(1);
		if ("%font".equalsIgnoreCase(second) && toks.size() >= 5) {
			String sfFile = toks.get(2);
			Integer sfBank = tryInt(toks.get(3));
			Integer sfPreset = tryInt(toks.get(4));
			if (sfBank == null || sfPreset == null) return;
			int optStart = 5;
			int sfKey = -1;
			if (toks.size() >= 6 && !toks.get(5).contains("=")) {
				Integer maybeKey = tryInt(toks.get(5));
				if (maybeKey != null) {
					sfKey = maybeKey;
					optStart = 6;
				}
			}
			int[] opts = parsePatchOptions(toks, optStart);
			addCfgPatch(out, new CfgSummary.PatchDef(
					inDrum, curBank, elem, KIND_SF2, sfFile,
					sfBank, sfPreset, sfKey, opts[0], opts[1], opts[2]));
		} else if (!second.startsWith("%") && !second.contains("=")) {
			int[] opts = parsePatchOptions(toks, 2);
			addCfgPatch(out, new CfgSummary.PatchDef(
					inDrum, curBank, elem, KIND_GUS_PAT, second,
					0, elem, -1, opts[0], opts[1], opts[2]));
		}
	}

	private static void addCfgPatch(CfgSummary out, CfgSummary.PatchDef def) {
		if (def.isDrum) {
			List<CfgSummary.PatchDef> list = out.drumsets.get(def.bank);
			if (list == null) {
				list = new ArrayList<>();
				out.drumsets.put(def.bank, list);
			}
			// Replace previous entry for same note in same drumset
			for (int i = 0; i < list.size(); i++) {
				if (list.get(i).program == def.program) {
					list.set(i, def);
					return;
				}
			}
			list.add(def);
		} else {
			for (int i = 0; i < out.melodic.size(); i++) {
				CfgSummary.PatchDef p = out.melodic.get(i);
				if (p.bank == def.bank && p.program == def.program) {
					out.melodic.set(i, def);
					return;
				}
			}
			out.melodic.add(def);
		}
	}

	private static int[] parsePatchOptions(List<String> toks, int startIdx) {
		int amp = -1, pan = -1, note = -1;
		for (int i = startIdx; i < toks.size(); i++) {
			String t = toks.get(i);
			int eq = t.indexOf('=');
			if (eq <= 0) continue;
			String k = t.substring(0, eq).toLowerCase(Locale.ROOT);
			String v = t.substring(eq + 1);
			if ("amp".equals(k)) {
				Integer n = tryInt(v);
				if (n != null && n >= 0) amp = n;
			} else if ("pan".equals(k)) {
				int parsed = CfgPan.parse(v);
				if (parsed >= 0) pan = parsed;
			} else if ("note".equals(k)) {
				Integer n = tryInt(v);
				if (n != null && n >= 0 && n <= 127) note = n;
			}
		}
		return new int[]{amp, pan, note};
	}

	private static String describeCfgPatch(CfgSummary.PatchDef d) {
		if (d == null || d.targetFile == null) return "";
		String fileName = new File(d.targetFile.replace('\\', '/')).getName();
		String stem = stripExt(fileName);
		if (d.kind == KIND_GUS_PAT) {
			return stem;
		}
		return String.format(Locale.US, "%s (B%d:%d)", stem, d.sfBank, d.sfPreset);
	}

	private static List<File> buildSearchDirs(File baseDir, List<String> cfgDirs) {
		Set<File> dirs = new LinkedHashSet<>();
		if (baseDir != null) dirs.add(baseDir);
		if (cfgDirs != null) {
			for (String raw : cfgDirs) {
				if (raw == null || raw.isEmpty()) continue;
				File f = new File(raw);
				if (f.isAbsolute() && f.isDirectory()) {
					dirs.add(f);
				} else if (baseDir != null) {
					File rel = new File(baseDir, raw);
					if (rel.isDirectory()) dirs.add(rel);
				}
			}
		}
		return new ArrayList<>(dirs);
	}

	private static File resolveInDirs(String rawPath, List<File> dirs) {
		return resolveInDirs(rawPath, dirs, null);
	}

	static File resolveInDirs(String rawPath, List<File> dirs, File stageRoot) {
		if (rawPath == null || rawPath.isEmpty() || dirs == null) return null;
		String norm = rawPath.replace('\\', '/');
		File direct = new File(norm);
		if (direct.isAbsolute() && direct.isFile()) return direct;
		for (File d : dirs) {
			if (d == null) continue;
			String dirCanon;
			try {
				dirCanon = d.getCanonicalPath();
			} catch (IOException e) {
				continue;
			}
			String dirPrefix = dirCanon.endsWith(File.separator) ? dirCanon : (dirCanon + File.separator);
			File candidate = new File(d, norm);
			if (candidate.isFile() && isAllowedTarget(candidate, dirPrefix, stageRoot)) return candidate;
			if (!norm.toLowerCase(Locale.ROOT).endsWith(".pat")) {
				File withPat = new File(d, norm + ".pat");
				if (withPat.isFile() && isAllowedTarget(withPat, dirPrefix, stageRoot)) return withPat;
			}
		}
		return null;
	}

	private static boolean isAllowedTarget(File file, String dirPrefix, File stageRoot) {
		try {
			if (file.getCanonicalPath().startsWith(dirPrefix)) return true;
			// Vault stages large SF2/PAT files as leaf links. Only trust a link
			// whose parent is still inside this CFG's private staging tree.
			if (stageRoot == null || !dirPrefix.startsWith(stageRoot.getPath() + File.separator)) return false;
			String parent = file.getParentFile().getCanonicalPath() + File.separator;
			return parent.startsWith(dirPrefix) && file.canRead();
		} catch (IOException e) {
			return false;
		}
	}

	private static long stampOf(Context context, SourceItem src) {
		if (!src.ref.startsWith("content://")) {
			File f = new File(src.ref);
			return f.lastModified() ^ (f.length() * 31L);
		}
		if (context == null) return Long.MIN_VALUE;
		try (Cursor cursor = context.getContentResolver().query(
				Uri.parse(src.ref),
				new String[]{
						DocumentsContract.Document.COLUMN_SIZE,
						DocumentsContract.Document.COLUMN_LAST_MODIFIED
				}, null, null, null)) {
			if (cursor != null && cursor.moveToFirst()) {
				boolean hasSize = !cursor.isNull(0);
				boolean hasMod = !cursor.isNull(1);
				if (hasSize || hasMod) {
					long size = hasSize ? cursor.getLong(0) : -1L;
					long mod = hasMod ? cursor.getLong(1) : -1L;
					long combined = mod ^ (size * 31L);
					return combined == Long.MIN_VALUE ? Long.MIN_VALUE + 1L : combined;
				}
			}
		} catch (Exception ignored) {
		}
		return Long.MIN_VALUE;
	}

	private static String stripComment(String line) {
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

	private static Integer tryInt(String s) {
		if (s == null || s.isEmpty()) return null;
		try {
			return Integer.parseInt(s.trim());
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private static boolean matchesStagedBaseName(String stagedName, String wantBase) {
		if (stagedName == null || wantBase == null) return false;
		if (stagedName.equalsIgnoreCase(wantBase)) return true;
		if (stagedName.length() > 13 && stagedName.charAt(12) == '_') {
			boolean hex = true;
			for (int i = 0; i < 12; i++) {
				char c = stagedName.charAt(i);
				if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) {
					hex = false;
					break;
				}
			}
			if (hex && stagedName.substring(13).equalsIgnoreCase(wantBase)) return true;
		}
		return false;
	}

	private static String stripExt(String name) {
		if (name == null) return "";
		int dot = name.lastIndexOf('.');
		return dot > 0 ? name.substring(0, dot) : name;
	}

	private static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		byte[] buf = new byte[8192];
		int left = maxBytes;
		while (left > 0) {
			int n = in.read(buf, 0, Math.min(buf.length, left));
			if (n <= 0) break;
			out.write(buf, 0, n);
			left -= n;
		}
		return out.toByteArray();
	}

	private static int[] toIntArray(List<Integer> list) {
		int[] a = new int[list.size()];
		for (int i = 0; i < a.length; i++) a[i] = list.get(i);
		return a;
	}
}
