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
import android.net.Uri;
import android.os.Build;
import android.util.Log;

import com.xperia64.timidityae.JNIHandler;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * Persistent per-song channel instrument & volume override store.
 *
 * <p>Stores one UTF-8 properties file per song under app-private internal storage
 * ({@code context.getFilesDir()/song-mix-presets/<sha256>.mix}), never writing
 * anything into the user's song folders (fully compatible with SAF-only public builds).</p>
 *
 * <p>Songs are keyed primarily by content SHA-256 + byte length ({@code mid:<sha256>:<len>})
 * so identical files opened via SAF or local path match reliably while different songs
 * sharing a filename in different folders never collide.</p>
 */
public final class SongMixPresetStore {

    private static final String TAG = "SongMixPresetStore";
    private static final String DIR_NAME = "song-mix-presets";
    private static final String FILE_EXT = ".mix";
    private static final int CURRENT_SCHEMA_VERSION = 1;
    private static final long MAX_HASH_BYTES = 32L * 1024L * 1024L;
    private static final long MAX_PRESET_FILE_BYTES = 256L * 1024L;
    private static final int MAX_CHANNELS = 64;

    private static final Object STORE_LOCK = new Object();
    private static final AtomicLong deleteAllGeneration = new AtomicLong(0L);
    private static final ThreadLocal<Boolean> ON_IO_THREAD = new ThreadLocal<>();
    private static final ExecutorService IO_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(() -> {
            ON_IO_THREAD.set(Boolean.TRUE);
            r.run();
        }, "synthdeck-mix-store");
        t.setDaemon(true);
        return t;
    });

    // Small cache mapping (path + mtime + size) -> resolved songKey to avoid re-hashing
    private static final Map<String, String> keyCache = new HashMap<>();
    private static final Object SKIPPED_LOCK = new Object();
    private static String lastAppliedSongKey = null;
    private static final java.util.Set<Integer> lastSkippedChannels = new java.util.HashSet<>();
    private static final java.util.Set<Integer> lastSkippedInstChannels = new java.util.HashSet<>();
    private static final Map<Integer, ExternalInstrumentSpec> lastRelocatedExtSpecs = new HashMap<>();

    private static final Object CACHE_LOCK = new Object();
    private static final Map<String, SongMixPreset> cachedByPath = new HashMap<>();
    private static final java.util.Set<String> cachedKnownPaths = new java.util.HashSet<>();
    private static final AtomicLong cacheVersion = new AtomicLong(0L);

    public interface PresetCallback {
        void onResult(SongMixPreset preset);
    }

    public interface SaveCallback {
        void onComplete(boolean success, SongMixPreset preset);
    }

    public interface DeleteCallback {
        void onComplete(boolean success);
    }

    public static long getCacheVersion() {
        return cacheVersion.get();
    }

    public static boolean hasCachedState(String rawPathOrUri) {
        if (rawPathOrUri == null || rawPathOrUri.isEmpty()) return false;
        synchronized (CACHE_LOCK) {
            return cachedKnownPaths.contains(rawPathOrUri);
        }
    }

    public static SongMixPreset peekCachedPreset(String rawPathOrUri) {
        if (rawPathOrUri == null || rawPathOrUri.isEmpty()) return null;
        synchronized (CACHE_LOCK) {
            return cachedByPath.get(rawPathOrUri);
        }
    }

    private static void updateCachedState(String rawPathOrUri, SongMixPreset preset) {
        if (rawPathOrUri == null || rawPathOrUri.isEmpty()) return;
        synchronized (CACHE_LOCK) {
            cachedKnownPaths.add(rawPathOrUri);
            if (preset == null || preset.isEmpty()) {
                cachedByPath.remove(rawPathOrUri);
            } else {
                cachedByPath.put(rawPathOrUri, preset);
            }
            cacheVersion.incrementAndGet();
        }
    }

    private static void updateCachedStateForSongKey(String songKey, SongMixPreset updated) {
        if (songKey == null || songKey.isEmpty() || updated == null || updated.isEmpty()) return;
        synchronized (CACHE_LOCK) {
            boolean changed = false;
            for (Map.Entry<String, SongMixPreset> entry : cachedByPath.entrySet()) {
                SongMixPreset cur = entry.getValue();
                if (cur != null && songKey.equals(cur.songKey)) {
                    entry.setValue(updated);
                    changed = true;
                }
            }
            if (changed) {
                cacheVersion.incrementAndGet();
            }
        }
    }

    private static void clearAllCachedState() {
        synchronized (CACHE_LOCK) {
            cachedByPath.clear();
            cachedKnownPaths.clear();
            cacheVersion.incrementAndGet();
        }
    }

    private SongMixPresetStore() {}

    public enum InstrumentMode {
        NONE,
        GM_PROGRAM,
        EXTERNAL_SF2,
        EXTERNAL_CFG_SINGLE,
        EXTERNAL_CFG_DRUMSET
    }

    /** Serializable logical reference for an external SF2/SF3/CFG instrument swap. */
    public static final class ExternalInstrumentSpec {
        public final String key;
        public final String sourceRef;
        public final String sourceName;
        public final String shortSource;
        public final String presetName;
        public final String displayLabel;
        public final boolean isCfg;
        public final boolean isDrum;
        public final int sfBank;
        public final int sfPreset;
        public final int sfKey;
        public final int amp;
        public final int pan;
        public final int note;
        public final int cfgEntryKind;
        public final String cfgTargetFile;
        public final int cfgBankOrKit;
        public final int cfgProgram;

        public ExternalInstrumentSpec(String key, String sourceRef, String sourceName, String shortSource,
                                      String presetName, String displayLabel, boolean isCfg, boolean isDrum,
                                      int sfBank, int sfPreset, int sfKey, int amp, int pan, int note,
                                      int cfgEntryKind, String cfgTargetFile, int cfgBankOrKit, int cfgProgram) {
            this.key = nonNull(key);
            this.sourceRef = nonNull(sourceRef);
            this.sourceName = nonNull(sourceName);
            this.shortSource = nonNull(shortSource);
            this.presetName = nonNull(presetName);
            this.displayLabel = nonNull(displayLabel);
            this.isCfg = isCfg;
            this.isDrum = isDrum;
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

        public static ExternalInstrumentSpec fromCandidate(SoundfontCatalog.SwapCandidate c) {
            if (c == null) return null;
            return new ExternalInstrumentSpec(
                    c.key, c.sourceRef, c.sourceName, c.shortSource,
                    c.presetName, c.meterDisplayLabel(), c.isCfg, c.isDrum,
                    c.sfBank, c.sfPreset, c.sfKey, c.amp, c.pan, c.note,
                    c.cfgEntryKind, c.cfgTargetFile, c.cfgBankOrKit, c.cfgProgram);
        }

        public SoundfontCatalog.SwapCandidate toCandidate(String overrideSourceRef) {
            return toCandidate(overrideSourceRef, null);
        }

        public SoundfontCatalog.SwapCandidate toCandidate(String overrideSourceRef, String overrideSourceName) {
            boolean overridden = (overrideSourceRef != null && !overrideSourceRef.isEmpty() && !overrideSourceRef.equals(sourceRef));
            String ref = overridden ? overrideSourceRef : sourceRef;
            String name = (overrideSourceName != null && !overrideSourceName.isEmpty())
                    ? overrideSourceName : sourceName;
            String shortSrc = shortSource;
            if (overrideSourceName != null && !overrideSourceName.isEmpty()) {
                int dot = name.lastIndexOf('.');
                shortSrc = dot > 0 ? name.substring(0, dot) : name;
            }
            String candKey = key;
            if (overridden && !sourceRef.isEmpty()) {
                int idx = key.indexOf(sourceRef);
                if (idx >= 0) {
                    candKey = key.substring(0, idx) + ref + key.substring(idx + sourceRef.length());
                }
            }
            return new SoundfontCatalog.SwapCandidate(
                    candKey, ref, name, shortSrc,
                    presetName, "", isCfg, isDrum, false, 0,
                    sfBank, sfPreset, sfKey, amp, pan, note,
                    cfgEntryKind, cfgTargetFile, cfgBankOrKit, cfgProgram);
        }

        public InstrumentMode resolveMode() {
            if (!isCfg) return InstrumentMode.EXTERNAL_SF2;
            if (cfgEntryKind == 3 && isDrum) return InstrumentMode.EXTERNAL_CFG_DRUMSET;
            return InstrumentMode.EXTERNAL_CFG_SINGLE;
        }

        public boolean sameSpec(ExternalInstrumentSpec o) {
            if (this == o) return true;
            if (o == null) return false;
            return isCfg == o.isCfg && isDrum == o.isDrum
                    && sfBank == o.sfBank && sfPreset == o.sfPreset && sfKey == o.sfKey
                    && amp == o.amp && pan == o.pan && note == o.note
                    && cfgEntryKind == o.cfgEntryKind
                    && cfgBankOrKit == o.cfgBankOrKit && cfgProgram == o.cfgProgram
                    && key.equals(o.key)
                    && sourceRef.equals(o.sourceRef)
                    && nonNull(cfgTargetFile).equals(nonNull(o.cfgTargetFile));
        }
    }

    /** Per-channel persistent override (instrument and/or volume; mute/solo are intentionally transient). */
    public static final class ChannelOverride {
        public final int channel;
        public final InstrumentMode instMode;
        public final int program; // -1 if not overridden
        public final ExternalInstrumentSpec external; // non-null for EXTERNAL_*
        public final int volume; // -1 if not overridden

        public ChannelOverride(int channel, InstrumentMode instMode, int program,
                               ExternalInstrumentSpec external, int volume) {
            this.channel = channel;
            this.program = (program >= 0 && program <= 127) ? program : -1;
            this.external = external;
            InstrumentMode resolved = (instMode != null) ? instMode : InstrumentMode.NONE;
            if (resolved == InstrumentMode.GM_PROGRAM && this.program < 0) {
                resolved = InstrumentMode.NONE;
            } else if ((resolved == InstrumentMode.EXTERNAL_SF2
                    || resolved == InstrumentMode.EXTERNAL_CFG_SINGLE
                    || resolved == InstrumentMode.EXTERNAL_CFG_DRUMSET) && external == null) {
                resolved = InstrumentMode.NONE;
            }
            this.instMode = resolved;
            this.volume = (volume >= 0 && volume <= 127) ? volume : -1;
        }

        public boolean isDefault() {
            return instMode == InstrumentMode.NONE && volume < 0;
        }

        public boolean sameOverride(ChannelOverride o) {
            if (this == o) return true;
            if (o == null) return false;
            if (channel != o.channel || instMode != o.instMode
                    || program != o.program || volume != o.volume) {
                return false;
            }
            if (external == null) return o.external == null;
            return external.sameSpec(o.external);
        }
    }

    /** Complete saved preset for a single song. */
    public static final class SongMixPreset {
        public final int schemaVersion;
        public final String songKey;
        public final String displayName;
        public final long updatedAtMs;
        public final Map<Integer, ChannelOverride> channels;

        public SongMixPreset(int schemaVersion, String songKey, String displayName,
                             long updatedAtMs, Map<Integer, ChannelOverride> channels) {
            this.schemaVersion = schemaVersion;
            this.songKey = nonNull(songKey);
            this.displayName = nonNull(displayName);
            this.updatedAtMs = updatedAtMs;
            Map<Integer, ChannelOverride> copy = new LinkedHashMap<>();
            if (channels != null) {
                List<Integer> keys = new ArrayList<>(channels.keySet());
                Collections.sort(keys);
                for (Integer k : keys) {
                    if (k == null || k < 0 || k >= MAX_CHANNELS) continue;
                    ChannelOverride ov = channels.get(k);
                    if (ov != null && !ov.isDefault()) {
                        copy.put(k, ov);
                    }
                }
            }
            this.channels = Collections.unmodifiableMap(copy);
        }

        public boolean isEmpty() {
            return channels.isEmpty();
        }

        public ChannelOverride getChannel(int ch) {
            return channels.get(ch);
        }
    }

    public static final class PresetSummary {
        public final String songKey;
        public final String displayName;
        public final int modifiedChannelCount;
        public final long updatedAtMs;

        public PresetSummary(String songKey, String displayName, int modifiedChannelCount, long updatedAtMs) {
            this.songKey = songKey;
            this.displayName = displayName;
            this.modifiedChannelCount = modifiedChannelCount;
            this.updatedAtMs = updatedAtMs;
        }
    }

    public static final class ApplyReport {
        public final int appliedChannelCount;
        public final int skippedExternalCount;
        public final List<String> skippedLabels;

        public ApplyReport(int appliedChannelCount, int skippedExternalCount, List<String> skippedLabels) {
            this.appliedChannelCount = appliedChannelCount;
            this.skippedExternalCount = skippedExternalCount;
            this.skippedLabels = Collections.unmodifiableList(
                    skippedLabels != null ? new ArrayList<>(skippedLabels) : Collections.emptyList());
        }

        public boolean hasWarnings() {
            return skippedExternalCount > 0;
        }
    }

    // -------------------------------------------------------------------------
    // Directory & Song Key Resolution
    // -------------------------------------------------------------------------

    public static File getStoreDir(Context context) {
        if (context == null) return null;
        Context app = context.getApplicationContext();
        File filesDir = (app != null ? app : context).getFilesDir();
        return filesDir != null ? new File(filesDir, DIR_NAME) : null;
    }

    /**
     * Resolves a stable, collision-resistant key for {@code rawPathOrUri}.
     * Prefers content SHA-256 + byte size so SAF and direct paths for the same MIDI
     * produce identical keys, while distinct songs with the same filename never collide.
     */
    public static String resolveSongKey(Context context, String rawPathOrUri) {
        if (rawPathOrUri == null) return null;
        String trimmed = rawPathOrUri.trim();
        if (trimmed.isEmpty()) return null;

        // 0. If this is a DocStage stub (e.g. 8-byte "fd://N\n"), hash the underlying SAF document stream
        if (context != null && !trimmed.startsWith("content://")) {
            try {
                Uri doc = DocStage.documentForPath(trimmed);
                if (doc != null) {
                    String docKey = hashContentUriCached(context, doc.toString());
                    if (docKey != null) return docKey;
                }
            } catch (Throwable ignored) {}
        }

        // 1. Direct readable file (including MusicDocument cached local copy)
        if (!trimmed.startsWith("content://")) {
            File f = new File(trimmed);
            if (f.isFile() && f.canRead()) {
                long len = f.length();
                long mtime = f.lastModified();
                String cacheTag = "f|" + trimmed + "|" + len + "|" + mtime;
                synchronized (keyCache) {
                    String cached = keyCache.get(cacheTag);
                    if (cached != null) return cached;
                }
                String contentKey = computeContentSongKey(f);
                if (contentKey != null) {
                    synchronized (keyCache) {
                        if (keyCache.size() > 256) keyCache.clear();
                        keyCache.put(cacheTag, contentKey);
                    }
                    return contentKey;
                }
            } else if (context != null) {
                // Cache file missing/evicted: hash the original MusicDocument SAF URI if available
                try {
                    Uri src = MusicDocument.source(context, trimmed);
                    if (src != null) {
                        String srcKey = hashContentUriCached(context, src.toString());
                        if (srcKey != null) return srcKey;
                    }
                } catch (Throwable ignored) {}
            }
        }

        // 2. SAF content:// URI -> hash stream content if accessible
        if (context != null && trimmed.startsWith("content://")) {
            String uriKey = hashContentUriCached(context, trimmed);
            if (uriKey != null) return uriKey;
        }

        // 3. Fallback: resolve staging/cache paths back to durable URI or canonical file path
        return normalizeFallbackKey(context, trimmed);
    }

    private static String hashContentUriCached(Context context, String uriStr) {
        if (context == null || uriStr == null || uriStr.isEmpty()) return null;
        Uri uri = Uri.parse(uriStr);
        long size = -1L;
        long mtime = -1L;
        try (android.database.Cursor c = context.getContentResolver().query(
                uri,
                new String[]{
                        android.provider.OpenableColumns.SIZE,
                        android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED
                },
                null, null, null)) {
            if (c != null && c.moveToFirst()) {
                if (!c.isNull(0)) size = c.getLong(0);
                if (!c.isNull(1)) mtime = c.getLong(1);
            }
        } catch (Exception ignored) {}
        boolean hasMeta = (size >= 0L || mtime > 0L);
        String cacheTag = hasMeta ? ("u|" + uriStr + "|" + size + "|" + mtime) : null;
        if (cacheTag != null) {
            synchronized (keyCache) {
                String cached = keyCache.get(cacheTag);
                if (cached != null) return cached;
            }
        }
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in != null) {
                String contentKey = computeStreamSongKey(in);
                if (contentKey != null) {
                    if (cacheTag != null) {
                        synchronized (keyCache) {
                            if (keyCache.size() > 256) keyCache.clear();
                            keyCache.put(cacheTag, contentKey);
                        }
                    }
                    return contentKey;
                }
            }
        } catch (Exception ignored) {
            // Fall back to normalized URI key
        }
        return null;
    }

    /** Pure-Java content key helper (suitable for JVM unit tests). */
    public static String computeContentSongKey(File file) {
        if (file == null || !file.isFile() || !file.canRead()) return null;
        long len = file.length();
        if (len <= 0 || len > MAX_HASH_BYTES) return null;
        try (InputStream in = new BufferedInputStream(new FileInputStream(file), 16384)) {
            return computeStreamSongKey(in);
        } catch (Exception e) {
            return null;
        }
    }

    public static String computeStreamSongKey(InputStream in) {
        if (in == null) return null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[16384];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > MAX_HASH_BYTES) return null;
                md.update(buf, 0, n);
            }
            if (total <= 0) return null;
            return "mid:" + toHex(md.digest()) + ":" + total;
        } catch (Exception e) {
            return null;
        }
    }

    private static String normalizeFallbackKey(Context context, String raw) {
        if (context != null) {
            try {
                Uri src = MusicDocument.source(context, raw);
                if (src != null) return "uri:" + src.toString();
            } catch (Throwable ignored) {}
            try {
                Uri doc = DocStage.documentForPath(raw);
                if (doc != null) return "uri:" + doc.toString();
            } catch (Throwable ignored) {}
        }
        if (raw.startsWith("content://")) {
            return "uri:" + raw;
        }
        // Avoid keying on unmapped ephemeral cache paths
        if (raw.contains("/music-documents/") || raw.contains("/docstage/")) {
            return null;
        }
        try {
            return "file:" + new File(raw).getCanonicalPath();
        } catch (Exception e) {
            return "file:" + new File(raw).getAbsolutePath();
        }
    }

    // -------------------------------------------------------------------------
    // High-Level Context-Aware API
    // -------------------------------------------------------------------------

    private static void flushPendingIo() {
        if (Boolean.TRUE.equals(ON_IO_THREAD.get())) return;
        try {
            IO_EXECUTOR.submit(() -> {}).get(2, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }
    }

    public static boolean hasPreset(Context context, String rawPathOrUri) {
        flushPendingIo();
        String key = resolveSongKey(context, rawPathOrUri);
        return key != null && loadFromDir(getStoreDir(context), key) != null;
    }

    public static SongMixPreset load(Context context, String rawPathOrUri) {
        flushPendingIo();
        long genAtStart = deleteAllGeneration.get();
        String key = resolveSongKey(context, rawPathOrUri);
        if (key == null) return null;
        SongMixPreset loaded = loadFromDir(getStoreDir(context), key);
        if (genAtStart == deleteAllGeneration.get()) {
            updateCachedState(rawPathOrUri, loaded);
        }
        return loaded;
    }

    public static List<PresetSummary> listAll(Context context) {
        flushPendingIo();
        return listAllInDir(getStoreDir(context));
    }

    public static int countSavedSongs(Context context) {
        flushPendingIo();
        return listAllInDir(getStoreDir(context)).size();
    }

    public static boolean save(Context context, SongMixPreset preset) {
        flushPendingIo();
        return saveToDir(getStoreDir(context), preset);
    }

    public static boolean delete(Context context, String rawPathOrUri) {
        flushPendingIo();
        String key = resolveSongKey(context, rawPathOrUri);
        if (key == null) return false;
        boolean ok = deleteFromDir(getStoreDir(context), key);
        if (ok) {
            updateCachedState(rawPathOrUri, null);
            synchronized (SKIPPED_LOCK) {
                if (key.equals(lastAppliedSongKey)) {
                    lastAppliedSongKey = null;
                    lastSkippedChannels.clear();
                    lastSkippedInstChannels.clear();
                    lastRelocatedExtSpecs.clear();
                }
            }
        }
        return ok;
    }

    public static int deleteAll(Context context) {
        deleteAllGeneration.incrementAndGet();
        final File dir = getStoreDir(context);
        final java.util.concurrent.Callable<Integer> work = () -> {
            deleteAllGeneration.incrementAndGet();
            clearAllCachedState();
            synchronized (SKIPPED_LOCK) {
                lastAppliedSongKey = null;
                lastSkippedChannels.clear();
                lastSkippedInstChannels.clear();
                lastRelocatedExtSpecs.clear();
            }
            return deleteAllInDir(dir);
        };
        if (Boolean.TRUE.equals(ON_IO_THREAD.get())) {
            try {
                return work.call();
            } catch (Exception e) {
                Log.w(TAG, "deleteAll failed on IO thread", e);
                return 0;
            }
        }
        try {
            return IO_EXECUTOR.submit(work).get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            Log.w(TAG, "deleteAll timed out or interrupted", e);
            return 0;
        }
    }

    /**
     * Captures the current runtime channel overrides from {@link JNIHandler}.
     * Returns an empty preset (zero channels) when everything is at song default.
     */
    public static Map<Integer, ChannelOverride> snapshotCurrentRuntime() {
        Map<Integer, ChannelOverride> map = new LinkedHashMap<>();
        int limit = JNIHandler.isUsingFluidSynth() ? 16 : Math.min(MAX_CHANNELS, JNIHandler.MAX_CHANNELS);
        synchronized (JNIHandler.channelStateLock) {
            for (int ch = 0; ch < limit; ch++) {
                boolean instOv = JNIHandler.isChannelInstOverridden(ch);
                boolean volOv = JNIHandler.isChannelVolOverridden(ch);
                if (!instOv && !volOv) continue;
                InstrumentMode mode = InstrumentMode.NONE;
                int prog = -1;
                ExternalInstrumentSpec ext = null;
                if (instOv) {
                    ext = JNIHandler.getChannelExternalSpec(ch);
                    if (ext != null) {
                        mode = ext.resolveMode();
                        prog = ext.sfPreset;
                    } else {
                        mode = InstrumentMode.GM_PROGRAM;
                        prog = JNIHandler.getChannelProgram(ch);
                    }
                }
                int vol = volOv ? JNIHandler.getChannelVolume(ch) : -1;
                ChannelOverride ov = new ChannelOverride(ch, mode, prog, ext, vol);
                if (!ov.isDefault()) map.put(ch, ov);
            }
        }
        return map;
    }

    public static void markChannelInstUserCleared(int ch) {
        synchronized (SKIPPED_LOCK) {
            lastSkippedInstChannels.remove(ch);
            lastSkippedChannels.remove(ch);
            lastRelocatedExtSpecs.remove(ch);
        }
    }

    public static void markChannelUserCleared(int ch) {
        synchronized (SKIPPED_LOCK) {
            lastSkippedChannels.remove(ch);
            lastSkippedInstChannels.remove(ch);
            lastRelocatedExtSpecs.remove(ch);
        }
    }

    public static void markAllChannelsUserCleared() {
        synchronized (SKIPPED_LOCK) {
            lastSkippedChannels.clear();
            lastSkippedInstChannels.clear();
            lastRelocatedExtSpecs.clear();
        }
    }

    /** Counts active runtime channel instrument/volume overrides (excluding Mute/Solo). */
    public static int countCurrentRuntimeOverrides() {
        return snapshotCurrentRuntime().size();
    }

    /**
     * Returns true when the current MIDI playback has unsaved channel instrument/volume
     * overrides that differ from the cached saved preset for {@code songPath}.
     */
    public static boolean hasUnsavedRuntimeChanges(String songPath) {
        if (songPath == null || songPath.isEmpty()) return false;
        boolean isMidi = JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY;
        int overrideCount = countCurrentRuntimeOverrides();
        SongMixPreset saved = peekCachedPreset(songPath);
        boolean matchesSaved = saved != null && !saved.isEmpty() && matchesRuntime(saved);
        return UnsavedMixPromptPolicy.hasUnsavedOverrides(
                isMidi,
                JNIHandler.isStartupPresetsPending(),
                JNIHandler.isExportingWav(),
                overrideCount,
                matchesSaved);
    }

    static boolean matchesOverrideWithRelocation(ChannelOverride rt, ChannelOverride sv,
                                                 ExternalInstrumentSpec relocatedExt) {
        if (rt == null || sv == null) return false;
        if (rt.sameOverride(sv)) return true;
        if (relocatedExt == null || rt.external == null || sv.external == null) return false;
        return rt.channel == sv.channel
                && rt.instMode == sv.instMode
                && rt.program == sv.program
                && rt.volume == sv.volume
                && rt.external.sameSpec(relocatedExt);
    }

    static SongMixPreset migrateRelocatedChannels(SongMixPreset preset,
                                                  Map<Integer, ExternalInstrumentSpec> relocatedSpecs) {
        if (preset == null || relocatedSpecs == null || relocatedSpecs.isEmpty()) return preset;
        Map<Integer, ChannelOverride> updated = new LinkedHashMap<>();
        boolean changed = false;
        for (Map.Entry<Integer, ChannelOverride> entry : preset.channels.entrySet()) {
            ChannelOverride ov = entry.getValue();
            if (ov == null) continue;
            ExternalInstrumentSpec rel = relocatedSpecs.get(ov.channel);
            if (rel != null && ov.external != null && !rel.sameSpec(ov.external)) {
                updated.put(ov.channel, new ChannelOverride(
                        ov.channel, ov.instMode, ov.program, rel, ov.volume));
                changed = true;
            } else {
                updated.put(ov.channel, ov);
            }
        }
        if (!changed) return preset;
        return new SongMixPreset(preset.schemaVersion, preset.songKey, preset.displayName,
                preset.updatedAtMs, updated);
    }

    /** Returns true if active runtime channels (0..limit-1) exactly match {@code saved}. */
    public static boolean matchesRuntime(SongMixPreset saved) {
        if (saved == null || saved.isEmpty()) return false;
        Map<Integer, ChannelOverride> runtime = snapshotCurrentRuntime();
        if (runtime.isEmpty()) return false;
        int limit = JNIHandler.isUsingFluidSynth() ? 16 : Math.min(MAX_CHANNELS, JNIHandler.MAX_CHANNELS);
        java.util.Set<Integer> skipped;
        java.util.Set<Integer> skippedInst;
        Map<Integer, ExternalInstrumentSpec> relocated;
        synchronized (SKIPPED_LOCK) {
            if (saved.songKey.equals(lastAppliedSongKey)) {
                skipped = new java.util.HashSet<>(lastSkippedChannels);
                skippedInst = new java.util.HashSet<>(lastSkippedInstChannels);
                relocated = new HashMap<>(lastRelocatedExtSpecs);
            } else {
                skipped = Collections.emptySet();
                skippedInst = Collections.emptySet();
                relocated = Collections.emptyMap();
            }
        }
        for (int ch = 0; ch < limit; ch++) {
            ChannelOverride rt = runtime.get(ch);
            ChannelOverride sv = saved.getChannel(ch);
            if (rt == null && sv == null) continue;
            if (rt == null && skipped.contains(ch)) continue;
            if (rt == null && sv != null && sv.volume < 0 && skippedInst.contains(ch)) continue;
            if (rt != null && sv != null && rt.instMode == InstrumentMode.NONE && skippedInst.contains(ch)) {
                if (rt.volume == sv.volume) continue;
                return false;
            }
            if (!matchesOverrideWithRelocation(rt, sv, relocated.get(ch))) return false;
        }
        return true;
    }

    public static void loadAsync(Context context, String rawPathOrUri, PresetCallback callback) {
        if (context == null || rawPathOrUri == null || rawPathOrUri.isEmpty()) {
            if (callback != null) callback.onResult(null);
            return;
        }
        final Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        final String path = rawPathOrUri;
        final long genAtEnqueue = deleteAllGeneration.get();
        IO_EXECUTOR.execute(() -> {
            SongMixPreset loaded = null;
            try {
                if (genAtEnqueue == deleteAllGeneration.get()) {
                    String key = resolveSongKey(appCtx, path);
                    if (key != null && genAtEnqueue == deleteAllGeneration.get()) {
                        loaded = loadFromDir(getStoreDir(appCtx), key);
                        if (genAtEnqueue == deleteAllGeneration.get()) {
                            updateCachedState(path, loaded);
                        } else {
                            loaded = null;
                        }
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Async load failed", e);
            }
            if (callback != null) callback.onResult(loaded);
        });
    }

    public static SongMixPreset captureFromRuntime(Context context, String rawPathOrUri, String displayName) {
        String songKey = resolveSongKey(context, rawPathOrUri);
        if (songKey == null) return null;
        Map<Integer, ChannelOverride> map = snapshotCurrentRuntime();
        String label = (displayName != null && !displayName.trim().isEmpty())
                ? displayName.trim()
                : deriveDisplayName(context, rawPathOrUri);
        return new SongMixPreset(CURRENT_SCHEMA_VERSION, songKey, label, System.currentTimeMillis(), map);
    }

    public static void saveCurrentRuntimeAsync(Context context, String rawPathOrUri, String displayName) {
        saveCurrentRuntimeAsync(context, rawPathOrUri, displayName, (SaveCallback) null);
    }

    /**
     * Captures the current runtime state synchronously on the caller thread, preserves any
     * skipped channels (>15 under FluidSynth or unavailable external SF2s) from the prior
     * saved preset, and persists (or deletes if empty) asynchronously.
     */
    public static void saveCurrentRuntimeAsync(Context context, String rawPathOrUri, String displayName,
                                               PresetCallback onComplete) {
        saveCurrentRuntimeAsync(context, rawPathOrUri, displayName,
                onComplete == null ? null : (ok, preset) -> onComplete.onResult(ok ? preset : null));
    }

    public static void saveCurrentRuntimeAsync(Context context, String rawPathOrUri, String displayName,
                                               SaveCallback onComplete) {
        if (context == null || rawPathOrUri == null || rawPathOrUri.isEmpty()) {
            if (onComplete != null) onComplete.onComplete(false, null);
            return;
        }
        final Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        final String path = rawPathOrUri;
        final String name = displayName;
        final int limit = JNIHandler.isUsingFluidSynth() ? 16 : Math.min(MAX_CHANNELS, JNIHandler.MAX_CHANNELS);
        final Map<Integer, ChannelOverride> snapshot = snapshotCurrentRuntime();
        final long genAtEnqueue = deleteAllGeneration.get();
        IO_EXECUTOR.execute(() -> {
            boolean success = false;
            SongMixPreset resultPreset = null;
            try {
                if (genAtEnqueue != deleteAllGeneration.get()) return;
                String songKey = resolveSongKey(appCtx, path);
                if (songKey == null) return;
                if (genAtEnqueue != deleteAllGeneration.get()) return;
                File dir = getStoreDir(appCtx);
                SongMixPreset prior = loadFromDir(dir, songKey);
                Map<Integer, ChannelOverride> merged = new LinkedHashMap<>(snapshot);
                if (prior != null) {
                    java.util.Set<Integer> skipped;
                    java.util.Set<Integer> skippedInst;
                    synchronized (SKIPPED_LOCK) {
                        if (songKey.equals(lastAppliedSongKey)) {
                            skipped = new java.util.HashSet<>(lastSkippedChannels);
                            skippedInst = new java.util.HashSet<>(lastSkippedInstChannels);
                        } else {
                            skipped = Collections.emptySet();
                            skippedInst = Collections.emptySet();
                        }
                    }
                    for (ChannelOverride oldOv : prior.channels.values()) {
                        if (oldOv == null) continue;
                        ChannelOverride curOv = merged.get(oldOv.channel);
                        if (oldOv.channel >= limit) {
                            merged.put(oldOv.channel, oldOv);
                        } else if (curOv == null) {
                            if (skipped.contains(oldOv.channel)) {
                                merged.put(oldOv.channel, oldOv);
                            } else if (skippedInst.contains(oldOv.channel) && oldOv.instMode != InstrumentMode.NONE) {
                                merged.put(oldOv.channel, new ChannelOverride(
                                        oldOv.channel, oldOv.instMode, oldOv.program, oldOv.external, -1));
                            }
                        } else if (curOv.instMode == InstrumentMode.NONE
                                && skippedInst.contains(oldOv.channel)
                                && oldOv.instMode != InstrumentMode.NONE) {
                            merged.put(oldOv.channel, new ChannelOverride(
                                    oldOv.channel, oldOv.instMode, oldOv.program, oldOv.external, curOv.volume));
                        }
                    }
                }
                if (merged.isEmpty()) {
                    success = deleteFromDir(dir, songKey);
                    if (success) {
                        updateCachedState(path, null);
                        synchronized (SKIPPED_LOCK) {
                            if (songKey.equals(lastAppliedSongKey)) {
                                lastAppliedSongKey = null;
                                lastSkippedChannels.clear();
                                lastSkippedInstChannels.clear();
                                lastRelocatedExtSpecs.clear();
                            }
                        }
                    }
                } else {
                    String label = (name != null && !name.trim().isEmpty())
                            ? name.trim()
                            : deriveDisplayName(appCtx, path);
                    SongMixPreset preset = new SongMixPreset(
                            CURRENT_SCHEMA_VERSION, songKey, label, System.currentTimeMillis(), merged);
                    if (saveToDir(dir, preset)) {
                        success = true;
                        resultPreset = preset;
                        updateCachedState(path, preset);
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Async save failed", e);
            } finally {
                if (onComplete != null) onComplete.onComplete(success, resultPreset);
            }
        });
    }

    public static void deleteAsync(Context context, String rawPathOrUri) {
        deleteAsync(context, rawPathOrUri, (DeleteCallback) null);
    }

    public static void deleteAsync(Context context, String rawPathOrUri, Runnable onComplete) {
        deleteAsync(context, rawPathOrUri, onComplete == null ? null : ok -> onComplete.run());
    }

    public static void deleteAsync(Context context, String rawPathOrUri, DeleteCallback onComplete) {
        if (context == null || rawPathOrUri == null || rawPathOrUri.isEmpty()) {
            if (onComplete != null) onComplete.onComplete(false);
            return;
        }
        final Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        final String path = rawPathOrUri;
        IO_EXECUTOR.execute(() -> {
            boolean success = false;
            try {
                success = delete(appCtx, path);
            } catch (Exception e) {
                Log.w(TAG, "Async delete failed", e);
            } finally {
                if (onComplete != null) onComplete.onComplete(success);
            }
        });
    }

    /**
     * Applies a saved {@link SongMixPreset} to the active synth engine.
     * Must be called off the UI thread. Missing external SF2/CFG files are skipped safely
     * per-channel without aborting other channels or deleting the saved preset.
     */
    public static ApplyReport applyToRuntime(Context context, SongMixPreset preset, BooleanSupplier isCancelled) {
        if (context == null || preset == null || preset.isEmpty()) {
            return new ApplyReport(0, 0, Collections.emptyList());
        }
        int applied = 0;
        int skippedExt = 0;
        List<String> skippedLabels = new ArrayList<>();
        boolean isFluid = JNIHandler.isUsingFluidSynth();
        int maxCh = isFluid ? 16 : Math.min(MAX_CHANNELS, JNIHandler.MAX_CHANNELS);
        List<SoundfontCatalog.SourceItem> fallbackSources = null;

        java.util.Set<Integer> skippedSet = new java.util.HashSet<>();
        java.util.Set<Integer> skippedInstSet = new java.util.HashSet<>();
        Map<Integer, ExternalInstrumentSpec> relocatedSpecs = new HashMap<>();
        long genAtStart = deleteAllGeneration.get();
        boolean cancelled = false;
        for (ChannelOverride ov : preset.channels.values()) {
            if (isCancelled != null && isCancelled.getAsBoolean()) {
                cancelled = true;
                break;
            }
            if (ov == null || ov.channel < 0) continue;
            if (ov.channel >= maxCh) {
                skippedSet.add(ov.channel);
                continue;
            }

            boolean instApplied = false;
            boolean volApplied = false;
            try {
                if (ov.instMode == InstrumentMode.GM_PROGRAM && ov.program >= 0) {
                    JNIHandler.setChannelProgramOverride(ov.channel, ov.program);
                    instApplied = true;
                } else if (ov.external != null && ov.instMode != InstrumentMode.NONE) {
                    ExternalInstrumentSpec ext = ov.external;
                    // Engine compatibility pre-check
                    boolean targetIsSf3 = ext.sourceName.toLowerCase(Locale.ROOT).endsWith(".sf3")
                            || (ext.cfgTargetFile != null && ext.cfgTargetFile.toLowerCase(Locale.ROOT).endsWith(".sf3"));
                    boolean engineIncompatible = (isFluid && ext.cfgEntryKind == SoundfontCatalog.KIND_GUS_PAT)
                            || (!isFluid && targetIsSf3);
                    boolean ok = false;
                    if (!engineIncompatible) {
                        SoundfontCatalog.SwapCandidate cand = ext.toCandidate(null);
                        ok = SoundfontCatalog.applyCandidate(context, ov.channel, cand);
                        // Fallback: resolve a moved/expired reference from discovered sources.
                        if (!ok && (!ext.sourceName.isEmpty() || ext.isCfg)) {
                            if (fallbackSources == null) {
                                fallbackSources = SoundfontCatalog.discoverSources(context, isFluid);
                            }
                            SoundfontCatalog.SourceItem fallback =
                                    findFallbackSource(context, fallbackSources, ext);
                            if (fallback != null) {
                                SoundfontCatalog.SwapCandidate relocated =
                                        ext.toCandidate(fallback.ref, fallback.displayName);
                                ok = SoundfontCatalog.applyCandidate(context, ov.channel, relocated);
                                if (ok) {
                                    ExternalInstrumentSpec relSpec = ExternalInstrumentSpec.fromCandidate(relocated);
                                    if (relSpec != null && !relSpec.sameSpec(ext)) {
                                        relocatedSpecs.put(ov.channel, relSpec);
                                    }
                                }
                            }
                        }
                    }
                    if (ok) {
                        instApplied = true;
                    } else {
                        skippedExt++;
                        skippedInstSet.add(ov.channel);
                        String lbl = !ext.displayLabel.isEmpty() ? ext.displayLabel : ext.sourceName;
                        if (!lbl.isEmpty()) skippedLabels.add(lbl);
                        Log.w(TAG, "Saved external instrument unavailable on ch " + ov.channel
                                + ": " + lbl + " (" + ext.sourceRef + ")");
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Instrument override apply failed on ch " + ov.channel, e);
                skippedExt++;
                skippedInstSet.add(ov.channel);
            }

            try {
                if (ov.volume >= 0) {
                    JNIHandler.setChannelVolumeOverride(ov.channel, ov.volume);
                    volApplied = true;
                }
            } catch (Exception e) {
                Log.w(TAG, "Volume override apply failed on ch " + ov.channel, e);
            }

            if (instApplied || volApplied) applied++;
            else if (ov.instMode != InstrumentMode.NONE) skippedSet.add(ov.channel);
        }
        if (!cancelled) {
            synchronized (SKIPPED_LOCK) {
                lastAppliedSongKey = preset.songKey;
                lastSkippedChannels.clear();
                lastSkippedChannels.addAll(skippedSet);
                lastSkippedInstChannels.clear();
                lastSkippedInstChannels.addAll(skippedInstSet);
                lastRelocatedExtSpecs.clear();
                lastRelocatedExtSpecs.putAll(relocatedSpecs);
            }
            if (!relocatedSpecs.isEmpty()) {
                final SongMixPreset migrated = migrateRelocatedChannels(preset, relocatedSpecs);
                if (migrated != preset) {
                    final Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
                    IO_EXECUTOR.execute(() -> {
                        if (genAtStart != deleteAllGeneration.get()) return;
                        try {
                            File dir = getStoreDir(appCtx);
                            SongMixPreset currentOnDisk = loadFromDir(dir, preset.songKey);
                            if (genAtStart == deleteAllGeneration.get()
                                    && currentOnDisk != null
                                    && currentOnDisk.updatedAtMs == preset.updatedAtMs) {
                                if (saveToDir(dir, migrated) && genAtStart == deleteAllGeneration.get()) {
                                    updateCachedStateForSongKey(preset.songKey, migrated);
                                }
                            }
                        } catch (Exception e) {
                            Log.w(TAG, "Relocated preset migration save failed", e);
                        }
                    });
                }
            }
        }
        return new ApplyReport(applied, skippedExt, skippedLabels);
    }

    /**
     * Picks a replacement source for a saved external instrument. A unique same-name file is
     * accepted for legacy moved references. When names are ambiguous or the .cfg was renamed,
     * matching falls back to the saved patch structure so a different instrument is never
     * substituted silently.
     */
    static SoundfontCatalog.SourceItem findFallbackSource(Context context,
                                                          List<SoundfontCatalog.SourceItem> sources,
                                                          ExternalInstrumentSpec ext) {
        if (sources == null || sources.isEmpty() || ext == null) return null;
        List<SoundfontCatalog.SourceItem> sameName = new ArrayList<>();
        if (!ext.sourceName.isEmpty()) {
            for (SoundfontCatalog.SourceItem src : sources) {
                if (src == null || src.isCfg != ext.isCfg) continue;
                if (!ext.sourceName.equalsIgnoreCase(src.displayName)) continue;
                if (src.ref.equals(ext.sourceRef)) continue;
                sameName.add(src);
            }
        }
        if (sameName.size() == 1) return sameName.get(0);
        if (ext.isCfg) {
            SoundfontCatalog.SourceItem renamed = SoundfontCatalog.findRenamedCfgSource(
                    context, sources, ext.isDrum, ext.cfgEntryKind, ext.cfgTargetFile,
                    ext.cfgBankOrKit, ext.cfgProgram, ext.sfBank, ext.sfPreset,
                    !ext.sourceName.isEmpty() ? ext.sourceName : ext.sourceRef);
            if (renamed != null) return renamed;
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Pure-Java Directory Storage API (used by both Android & JVM unit tests)
    // -------------------------------------------------------------------------

    public static boolean saveToDir(File dir, SongMixPreset preset) {
        if (dir == null || preset == null || preset.songKey.isEmpty()) return false;
        synchronized (STORE_LOCK) {
            if (preset.isEmpty()) {
                return deleteFromDir(dir, preset.songKey);
            }
            if (!dir.isDirectory() && !dir.mkdirs()) {
                return false;
            }
            File dst = presetFile(dir, preset.songKey);
            File tmp = new File(dir, dst.getName() + ".tmp");
            Properties props = serializeToProperties(preset);
            try (FileOutputStream fos = new FileOutputStream(tmp);
                 OutputStreamWriter osw = new OutputStreamWriter(fos, StandardCharsets.UTF_8)) {
                props.store(osw, "SynthDeck per-song mix preset");
                osw.flush();
                fos.getFD().sync();
            } catch (Exception e) {
                tmp.delete();
                return false;
            }
            if (!atomicReplace(tmp, dst)) {
                tmp.delete();
                return false;
            }
            return true;
        }
    }

    public static SongMixPreset loadFromDir(File dir, String songKey) {
        if (dir == null || songKey == null || songKey.isEmpty()) return null;
        synchronized (STORE_LOCK) {
            File f = presetFile(dir, songKey);
            if (!f.isFile() || f.length() <= 0 || f.length() > MAX_PRESET_FILE_BYTES) {
                return null;
            }
            SongMixPreset parsed = readPresetFile(f);
            if (parsed == null || !songKey.equals(parsed.songKey) || parsed.isEmpty()) {
                return null;
            }
            return parsed;
        }
    }

    public static boolean deleteFromDir(File dir, String songKey) {
        if (dir == null || songKey == null || songKey.isEmpty()) return false;
        synchronized (STORE_LOCK) {
            File f = presetFile(dir, songKey);
            return !f.exists() || f.delete();
        }
    }

    public static int deleteAllInDir(File dir) {
        if (dir == null || !dir.isDirectory()) return 0;
        synchronized (STORE_LOCK) {
            File[] files = dir.listFiles();
            if (files == null) return 0;
            int removed = 0;
            for (File f : files) {
                if (f != null && f.isFile() && (f.getName().endsWith(FILE_EXT) || f.getName().endsWith(".tmp"))) {
                    if (f.delete() && f.getName().endsWith(FILE_EXT)) {
                        removed++;
                    }
                }
            }
            return removed;
        }
    }

    public static List<PresetSummary> listAllInDir(File dir) {
        if (dir == null || !dir.isDirectory()) return Collections.emptyList();
        synchronized (STORE_LOCK) {
            File[] files = dir.listFiles();
            if (files == null || files.length == 0) return Collections.emptyList();
            List<PresetSummary> out = new ArrayList<>();
            for (File f : files) {
                if (f == null || !f.isFile() || !f.getName().endsWith(FILE_EXT)) continue;
                if (f.length() <= 0 || f.length() > MAX_PRESET_FILE_BYTES) continue;
                SongMixPreset p = readPresetFile(f);
                if (p != null && !p.isEmpty()) {
                    out.add(new PresetSummary(p.songKey, p.displayName, p.channels.size(), p.updatedAtMs));
                }
            }
            Collections.sort(out, new Comparator<PresetSummary>() {
                @Override
                public int compare(PresetSummary a, PresetSummary b) {
                    return Long.compare(b.updatedAtMs, a.updatedAtMs);
                }
            });
            return out;
        }
    }

    // -------------------------------------------------------------------------
    // Serialization / Deserialization (Pure Java UTF-8 Properties)
    // -------------------------------------------------------------------------

    private static Properties serializeToProperties(SongMixPreset preset) {
        Properties p = new Properties();
        p.setProperty("schemaVersion", Integer.toString(preset.schemaVersion));
        p.setProperty("songKey", preset.songKey);
        p.setProperty("displayName", preset.displayName);
        p.setProperty("updatedAtMs", Long.toString(preset.updatedAtMs));

        StringBuilder chList = new StringBuilder();
        for (ChannelOverride ov : preset.channels.values()) {
            if (ov.isDefault()) continue;
            if (chList.length() > 0) chList.append(',');
            chList.append(ov.channel);
            String prefix = "ch." + ov.channel + ".";
            p.setProperty(prefix + "instMode", ov.instMode.name());
            if (ov.program >= 0) p.setProperty(prefix + "program", Integer.toString(ov.program));
            if (ov.volume >= 0) p.setProperty(prefix + "volume", Integer.toString(ov.volume));
            if (ov.external != null && ov.instMode != InstrumentMode.NONE) {
                ExternalInstrumentSpec e = ov.external;
                p.setProperty(prefix + "ext.key", e.key);
                p.setProperty(prefix + "ext.sourceRef", e.sourceRef);
                p.setProperty(prefix + "ext.sourceName", e.sourceName);
                p.setProperty(prefix + "ext.shortSource", e.shortSource);
                p.setProperty(prefix + "ext.presetName", e.presetName);
                p.setProperty(prefix + "ext.displayLabel", e.displayLabel);
                p.setProperty(prefix + "ext.isCfg", Boolean.toString(e.isCfg));
                p.setProperty(prefix + "ext.isDrum", Boolean.toString(e.isDrum));
                p.setProperty(prefix + "ext.sfBank", Integer.toString(e.sfBank));
                p.setProperty(prefix + "ext.sfPreset", Integer.toString(e.sfPreset));
                p.setProperty(prefix + "ext.sfKey", Integer.toString(e.sfKey));
                p.setProperty(prefix + "ext.amp", Integer.toString(e.amp));
                p.setProperty(prefix + "ext.pan", Integer.toString(e.pan));
                p.setProperty(prefix + "ext.note", Integer.toString(e.note));
                p.setProperty(prefix + "ext.cfgEntryKind", Integer.toString(e.cfgEntryKind));
                if (e.cfgTargetFile != null) {
                    p.setProperty(prefix + "ext.cfgTargetFile", e.cfgTargetFile);
                }
                p.setProperty(prefix + "ext.cfgBankOrKit", Integer.toString(e.cfgBankOrKit));
                p.setProperty(prefix + "ext.cfgProgram", Integer.toString(e.cfgProgram));
            }
        }
        p.setProperty("channels", chList.toString());
        return p;
    }

    private static SongMixPreset readPresetFile(File f) {
        Properties p = new Properties();
        try (FileInputStream fis = new FileInputStream(f);
             InputStreamReader isr = new InputStreamReader(fis, StandardCharsets.UTF_8)) {
            p.load(isr);
        } catch (Exception e) {
            return null;
        }
        int schema = parseInt(p.getProperty("schemaVersion"), -1);
        if (schema != CURRENT_SCHEMA_VERSION) return null;
        String songKey = p.getProperty("songKey");
        if (songKey == null || songKey.isEmpty()) return null;
        String displayName = nonNull(p.getProperty("displayName"));
        long updatedAt = parseLong(p.getProperty("updatedAtMs"), 0L);

        Map<Integer, ChannelOverride> channels = new LinkedHashMap<>();
        String chRaw = p.getProperty("channels");
        if (chRaw != null && !chRaw.trim().isEmpty()) {
            for (String tok : chRaw.split(",")) {
                int ch = parseInt(tok.trim(), -1);
                if (ch < 0 || ch >= MAX_CHANNELS) continue;
                String prefix = "ch." + ch + ".";
                InstrumentMode mode = parseMode(p.getProperty(prefix + "instMode"));
                int prog = parseInt(p.getProperty(prefix + "program"), -1);
                int vol = parseInt(p.getProperty(prefix + "volume"), -1);
                ExternalInstrumentSpec ext = null;
                if (mode == InstrumentMode.EXTERNAL_SF2
                        || mode == InstrumentMode.EXTERNAL_CFG_SINGLE
                        || mode == InstrumentMode.EXTERNAL_CFG_DRUMSET) {
                    String srcRef = p.getProperty(prefix + "ext.sourceRef");
                    if (srcRef != null && !srcRef.isEmpty()) {
                        ext = new ExternalInstrumentSpec(
                                p.getProperty(prefix + "ext.key"),
                                srcRef,
                                p.getProperty(prefix + "ext.sourceName"),
                                p.getProperty(prefix + "ext.shortSource"),
                                p.getProperty(prefix + "ext.presetName"),
                                p.getProperty(prefix + "ext.displayLabel"),
                                Boolean.parseBoolean(p.getProperty(prefix + "ext.isCfg")),
                                Boolean.parseBoolean(p.getProperty(prefix + "ext.isDrum")),
                                parseInt(p.getProperty(prefix + "ext.sfBank"), 0),
                                parseInt(p.getProperty(prefix + "ext.sfPreset"), 0),
                                parseInt(p.getProperty(prefix + "ext.sfKey"), -1),
                                parseInt(p.getProperty(prefix + "ext.amp"), -1),
                                parseInt(p.getProperty(prefix + "ext.pan"), -1),
                                parseInt(p.getProperty(prefix + "ext.note"), -1),
                                parseInt(p.getProperty(prefix + "ext.cfgEntryKind"), 0),
                                p.getProperty(prefix + "ext.cfgTargetFile"),
                                parseInt(p.getProperty(prefix + "ext.cfgBankOrKit"), 0),
                                parseInt(p.getProperty(prefix + "ext.cfgProgram"), 0));
                    } else {
                        mode = InstrumentMode.NONE;
                    }
                } else if (mode == InstrumentMode.GM_PROGRAM && (prog < 0 || prog > 127)) {
                    mode = InstrumentMode.NONE;
                    prog = -1;
                }
                ChannelOverride ov = new ChannelOverride(ch, mode, prog, ext, vol);
                if (!ov.isDefault()) {
                    channels.put(ch, ov);
                }
            }
        }
        return new SongMixPreset(schema, songKey, displayName, updatedAt, channels);
    }

    private static File presetFile(File dir, String songKey) {
        return new File(dir, sha256Hex(songKey) + FILE_EXT);
    }

    private static boolean atomicReplace(File tmp, File dst) {
        if (tmp == null || dst == null || !tmp.isFile()) return false;
        // On Android API 21+, POSIX rename(2) atomically replaces dst in the same directory.
        // Verify !tmp.exists() && dst.isFile() so stubbed Android SDK Os.rename() in JVM unit tests falls through.
        try {
            android.system.Os.rename(tmp.getPath(), dst.getPath());
            if (!tmp.exists() && dst.isFile()) return true;
        } catch (Throwable ignored) {
            // JVM unit tests or non-Android environments fall through to NIO Files.move.
        }
        // java.nio.file is unavailable on API 24-25. Keep the tested POSIX
        // rename above as the primary path, then use the legacy backup flow.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                Files.move(tmp.toPath(), dst.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                return true;
            } catch (Throwable ignored) {
                try {
                    Files.move(tmp.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    return true;
                } catch (Throwable ignored2) {
                    // Fall through to the legacy replacement path.
                }
            }
        }
        if (tmp.renameTo(dst)) return true;
        if (!dst.exists()) return false;
        File backup = new File(dst.getParentFile(), dst.getName() + ".bak");
        if (backup.exists()) backup.delete();
        if (!dst.renameTo(backup)) return false;
        if (tmp.renameTo(dst)) {
            backup.delete();
            return true;
        }
        backup.renameTo(dst);
        return false;
    }

    private static String deriveDisplayName(Context context, String rawPathOrUri) {
        if (rawPathOrUri == null) return "";
        if (context != null) {
            try {
                String n = SoundfontVault.prettyName(context, rawPathOrUri);
                if (n != null && !n.isEmpty()) return n;
            } catch (Throwable ignored) {}
        }
        int slash = Math.max(rawPathOrUri.lastIndexOf('/'), rawPathOrUri.lastIndexOf('\\'));
        return (slash >= 0 && slash + 1 < rawPathOrUri.length())
                ? rawPathOrUri.substring(slash + 1)
                : rawPathOrUri;
    }

    private static InstrumentMode parseMode(String s) {
        if (s == null) return InstrumentMode.NONE;
        try {
            return InstrumentMode.valueOf(s.trim());
        } catch (IllegalArgumentException e) {
            return InstrumentMode.NONE;
        }
    }

    private static int parseInt(String s, int fallback) {
        if (s == null) return fallback;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static long parseLong(String s, long fallback) {
        if (s == null) return fallback;
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String nonNull(String s) {
        return s != null ? s : "";
    }

    private static String sha256Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return toHex(md.digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >>> 4) & 0xf, 16));
            sb.append(Character.forDigit(b & 0xf, 16));
        }
        return sb.toString();
    }
}
