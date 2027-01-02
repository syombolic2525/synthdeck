package com.xperia64.timidityae.synth;

import com.xperia64.timidityae.synth.CfgStudio.CfgDoc;
import com.xperia64.timidityae.synth.CfgStudio.Inputs;
import com.xperia64.timidityae.synth.CfgStudio.Reading;
import com.xperia64.timidityae.synth.CfgStudio.Row;
import com.xperia64.timidityae.synth.CfgStudio.Table;
import com.xperia64.timidityae.synth.CfgRenderSession.CfgCancelledException;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Port of the Windows CFG Studio precision measurement and LUFS alignment. */
public final class CfgPrecisionFit {
    private CfgPrecisionFit() {}

    public static final double SHARED_ANCHOR_DB = -9.516;
    public static final double SHARED_LUFS = -23.68;
    public static final double MIN_LEVEL_SHIFT_DB = -60.0;
    public static final double MAX_LEVEL_SHIFT_DB = 24.0;
    private static final double SAFE_FIT_CEILING_DB = -3.5;
    private static final double PEAK_HEADROOM_DB = -3.0;
    private static final double SILENT_TABLE_INVERSE_LIMIT = 100.0;
    private static final long LARGE_PACK_BYTES = 512L * 1024L * 1024L;
    private static final long HUGE_PACK_BYTES = 2L * 1024L * 1024L * 1024L;

    static int effectiveWorkerCount(Inputs inputs, int jobCount, int availableProcessors) {
        long totalBytes = 0L;
        if (inputs != null && inputs.fonts != null) {
            Set<String> seen = new HashSet<>();
            for (CfgStudio.SoundFont sf : inputs.fonts) {
                if (sf == null) continue;
                String key = sf.sourceKey != null ? sf.sourceKey : "";
                if (!seen.add(key)) continue;
                long bytes = sf.fileBytes > 0L ? sf.fileBytes
                        : (sf.file != null && sf.file.isFile() ? sf.file.length() : 0L);
                totalBytes += bytes;
            }
        }
        int cap = totalBytes > HUGE_PACK_BYTES ? 1 : (totalBytes > LARGE_PACK_BYTES ? 2 : 6);
        return Math.max(1, Math.min(cap, Math.min(Math.max(1, availableProcessors), Math.max(1, jobCount))));
    }

    static int clampNextAmpForHeadroom(int currentAmp, int candidateNext, double currentPeakDb) {
        if (candidateNext <= currentAmp || !Double.isFinite(currentPeakDb)) {
            return clamp(candidateNext, 1, 800);
        }
        double maxDeltaDb = PEAK_HEADROOM_DB - currentPeakDb;
        if (maxDeltaDb <= 0.0) {
            return currentAmp;
        }
        double projectedDeltaDb = 20.0 * Math.log10((double) candidateNext / currentAmp);
        if (projectedDeltaDb > maxDeltaDb) {
            int safeMax = clamp((int) Math.floor(currentAmp * Math.pow(10.0, maxDeltaDb / 20.0)), 1, 800);
            return Math.min(clamp(candidateNext, 1, 800), Math.max(currentAmp, safeMax));
        }
        return clamp(candidateNext, 1, 800);
    }

    /** Balance measurement mode: classic vol8p peak or crest-calibrated K-weighted perceptual loudness. */
    public enum FitMode {
        PEAK,
        PERCEPTUAL
    }

    /**
     * Expected SC-88Pro K-weighted crest factor (PeakDb - K-RMS) per GM instrument role.
     * Subtracted from vol8p.csv peak targets in {@link FitMode#PERCEPTUAL} mode so SoundFonts
     * with deeper/longer kicks, basses, or pads match perceived loudness rather than raw peak.
     */
    public static double expectedCrestDb(boolean drum, int number) {
        if (drum) {
            if (number == 35 || number == 36 || number == 41 || number == 43 || number == 45) return 18.0;
            if (number == 47 || number == 48 || number == 50) return 16.5;
            if (number == 42 || number == 44 || number == 46
                    || number == 51 || number == 53 || number == 59
                    || number == 69 || number == 70 || number == 80 || number == 81) return 20.5;
            if (number == 49 || number == 52 || number == 55 || number == 57) return 15.5;
            return 15.0;
        }
        if (number >= 16 && number <= 23) return 14.0;
        if (number == 29 || number == 30 || (number >= 80 && number <= 87)) return 10.0;
        return 15.0;
    }

    /** Validates the user-selected offset from the standard overall reference. */
    public static double validateLevelShiftDb(double levelShiftDb) {
        if (!Double.isFinite(levelShiftDb) || levelShiftDb < MIN_LEVEL_SHIFT_DB
                || levelShiftDb > MAX_LEVEL_SHIFT_DB) {
            throw new IllegalArgumentException("level shift out of range");
        }
        return levelShiftDb;
    }

    public static double targetAnchorDb(double levelShiftDb) {
        return SHARED_ANCHOR_DB + validateLevelShiftDb(levelShiftDb);
    }

    public static double targetLufs(double levelShiftDb) {
        return SHARED_LUFS + validateLevelShiftDb(levelShiftDb);
    }

    public static double parseLevelShift(String text) {
        if (text == null || text.trim().isEmpty()) return 0.0;
        String normalized = text.trim().replace(',', '.');
        double value;
        try {
            value = Double.parseDouble(normalized);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid level shift", e);
        }
        return validateLevelShiftDb(value);
    }

    public interface Progress {
        void update(String phase, int done, int total);
    }

    public static final class Result {
        public final byte[] cfg;
        public final int measured;
        public final int totalRows;
        public final int changed;
        public final int inherited;
        public final int clampedCount;
        public final Double medianErrorDb;
        public final Double maxErrorDb;
        public final boolean peakLimited;
        public final String levelMode;
        public final Double mixLufs;
        public final double masterShift;
        public final double levelShiftDb;
        public final double targetAnchorDb;
        public final Double targetLufs;

        Result(byte[] cfg, int measured, int totalRows, int changed, int inherited,
               int clampedCount, Double medianErrorDb, Double maxErrorDb, boolean peakLimited,
               String levelMode, Double mixLufs, double masterShift,
               double levelShiftDb, double targetAnchorDb, Double targetLufs) {
            this.cfg = cfg;
            this.measured = measured;
            this.totalRows = totalRows;
            this.changed = changed;
            this.inherited = inherited;
            this.clampedCount = clampedCount;
            this.medianErrorDb = medianErrorDb;
            this.maxErrorDb = maxErrorDb;
            this.peakLimited = peakLimited;
            this.levelMode = levelMode;
            this.mixLufs = mixLufs;
            this.masterShift = masterShift;
            this.levelShiftDb = levelShiftDb;
            this.targetAnchorDb = targetAnchorDb;
            this.targetLufs = targetLufs;
        }
    }

    private static final class Probe {
        final Row row;
        final List<CfgAcoustics.Hit> phrase;
        final double reference;
        final boolean useKWeighted;
        Double before;
        Double beforePeakDb;
        Double after;
        Integer finalAmp;
        Double unclampedAmp;
        final Map<Integer, Double> samples = new LinkedHashMap<>();
        final Map<Integer, Double> recordedPeaks = new LinkedHashMap<>();
        Integer refined;
        String status = "測定済み";

        Probe(Row row, List<CfgAcoustics.Hit> phrase, double reference, boolean useKWeighted) {
            this.row = row;
            this.phrase = phrase;
            this.reference = reference;
            this.useKWeighted = useKWeighted;
            this.finalAmp = row.original;
        }
    }

    private static final class RenderKey {
        final String mapping;
        final String fontKey;
        final int note, targetBank, targetNumber;
        RenderKey(String mapping, String fontKey, int note, int targetBank, int targetNumber) {
            this.mapping = mapping; this.fontKey = fontKey; this.note = note; this.targetBank = targetBank; this.targetNumber = targetNumber;
        }
        @Override public boolean equals(Object o) {
            if (!(o instanceof RenderKey)) return false;
            RenderKey k = (RenderKey) o;
            return note == k.note && targetBank == k.targetBank && targetNumber == k.targetNumber
                    && mapping.equals(k.mapping) && fontKey.equals(k.fontKey);
        }
        @Override public int hashCode() {
            int h = mapping.hashCode();
            h = 31 * h + fontKey.hashCode();
            h = 31 * h + note;
            h = 31 * h + targetBank;
            return 31 * h + targetNumber;
        }
    }

    private static final class ImplicitKey {
        final String mapping;
        final String fontKey;
        final boolean drum;
        final int number;
        ImplicitKey(String mapping, String fontKey, boolean drum, int number) {
            this.mapping = mapping; this.fontKey = fontKey; this.drum = drum; this.number = number;
        }
        @Override public boolean equals(Object o) {
            if (!(o instanceof ImplicitKey)) return false;
            ImplicitKey k = (ImplicitKey) o;
            return drum == k.drum && number == k.number && mapping.equals(k.mapping)
                    && fontKey.equals(k.fontKey);
        }
        @Override public int hashCode() {
            int h = mapping.hashCode();
            h = 31 * h + fontKey.hashCode();
            h = 31 * h + (drum ? 1 : 0);
            return 31 * h + number;
        }
    }

    private static String fontKey(Row row) {
        if (row.font == null) return "";
        if (row.font.sourceKey != null && !row.font.sourceKey.isEmpty()) return row.font.sourceKey;
        return row.font.file != null ? row.font.file.getAbsolutePath() : "";
    }

    public static Result export(Inputs inputs, String fontName, String cliPath,
                                File workBase, Progress progress, AtomicBoolean cancelled) throws IOException {
        return export(inputs, fontName, cliPath, workBase, progress, cancelled, 0.0);
    }

    public static Result export(Inputs inputs, String fontName, String cliPath,
                                File workBase, Progress progress, AtomicBoolean cancelled,
                                double levelShiftDb) throws IOException {
        return export(inputs, fontName, cliPath, workBase, progress, cancelled, levelShiftDb, FitMode.PEAK);
    }

    public static Result export(Inputs inputs, String fontName, String cliPath,
                                File workBase, Progress progress, AtomicBoolean cancelled,
                                double levelShiftDb, FitMode fitMode) throws IOException {
        return export(inputs, fontName, cliPath, workBase, progress, cancelled, levelShiftDb, fitMode, null);
    }

    public static Result export(Inputs inputs, String fontName, String cliPath,
                                File workBase, Progress progress, AtomicBoolean cancelled,
                                double levelShiftDb, FitMode fitMode,
                                CfgRenderSession.FontStager stager) throws IOException {
        final boolean perceptual = fitMode == FitMode.PERCEPTUAL;
        final double shiftDb = validateLevelShiftDb(levelShiftDb);
        if (inputs == null || inputs.fonts == null || inputs.fonts.isEmpty()
                || inputs.fonts.get(0) == null
                || (stager == null && inputs.fonts.get(0).file == null)) {
            throw new IllegalArgumentException("no fonts");
        }
        final CfgDoc doc = inputs.doc != null ? inputs.doc : CfgDoc.fromFonts(inputs.fonts);
        final File fallbackFont = inputs.fonts.get(0).file;
        final Table table = inputs.table;
        final Set<Integer> nativeAddresses = inputs.nativeAddresses;
        final Map<RenderKey, Probe> unique = new LinkedHashMap<>();
        final Map<Row, Probe> selected = new LinkedHashMap<>();
        for (Row row : doc.rows) {
            if (row.original != null && row.original == 0) continue;
            Integer bank = referenceBank(row, nativeAddresses);
            if (bank == null || !table.has(bank, row.number)) continue;
            RenderKey key = new RenderKey(row.mapping("", row.original), fontKey(row), row.number, bank, row.number);
            Probe probe = unique.get(key);
            if (probe == null) {
                double inv = table.inverse(bank, row.number);
                if (!Double.isFinite(inv) || inv <= 0.0 || inv >= SILENT_TABLE_INVERSE_LIMIT) continue;
                double ref = -20.0 * Math.log10(inv);
                if (perceptual) ref -= expectedCrestDb(row.drum, row.number);
                if (!Double.isFinite(ref)) continue;
                probe = new Probe(row, CfgAcoustics.phrase(row, perceptual), ref, perceptual);
                unique.put(key, probe);
            }
            selected.put(row, probe);
        }
        final Probe[] jobs = unique.values().toArray(new Probe[0]);
        if (jobs.length == 0) throw new IOException("測定できる基準音色がありません。");
        final int workerCount = effectiveWorkerCount(inputs, jobs.length, Runtime.getRuntime().availableProcessors());

        pass(false, 0, doc, jobs, fallbackFont, cliPath, workBase, cancelled, progress, workerCount, selected, false, stager);
        int pass1Measured = 0;
        for (Probe p : jobs) {
            if (p.before != null) pass1Measured++;
        }
        if (pass1Measured == 0) throw new IOException("測定できる基準音色がありません。");
        List<Double> baseline = baselineOffsets(jobs);
        double sourceAnchor;
        if (baseline.size() >= 2) sourceAnchor = CfgAcoustics.median(baseline);
        else if (baseline.size() == 1) sourceAnchor = baseline.get(0);
        else sourceAnchor = SHARED_ANCHOR_DB;
        double requestedAnchor = targetAnchorDb(shiftDb);

        // Headroom-safe fitAnchor: prevent per-voice -3.5 dBFS clipping during relative fitting.
        double maxPeakRef = -3.5;
        boolean hasMaxRef = false;
        for (Probe p : jobs) {
            if (p.before != null) {
                double crest = (p.useKWeighted && p.beforePeakDb != null && Double.isFinite(p.beforePeakDb))
                        ? Math.max(0.0, p.beforePeakDb - p.before) : 0.0;
                double peakRef = p.reference + crest;
                if (!hasMaxRef || peakRef > maxPeakRef) {
                    maxPeakRef = peakRef;
                    hasMaxRef = true;
                }
            }
        }
        double fitAnchor = Math.min(requestedAnchor, SAFE_FIT_CEILING_DB - maxPeakRef);

        pass(true, fitAnchor, doc, jobs, fallbackFont, cliPath, workBase, cancelled, progress, workerCount, selected, false, stager);
        for (Map.Entry<Row, Probe> entry : selected.entrySet()) {
            if (entry.getValue().finalAmp != null) entry.getKey().manual = entry.getValue().finalAmp;
        }

        // Shared-sample drum inheritance (SameDrum), preferring Standard Kit (bank 0).
        final Map<Row, Row> inheritedRows = new LinkedHashMap<>();
        List<Map.Entry<Row, Probe>> measuredDrums = new ArrayList<>();
        for (Map.Entry<Row, Probe> entry : selected.entrySet()) {
            Row r = entry.getKey();
            Probe p = entry.getValue();
            if (r.drum && p.after != null && p.finalAmp != null && p.finalAmp > 0
                    && r.preset != null) {
                measuredDrums.add(entry);
            }
        }
        Collections.sort(measuredDrums, (a, b) -> {
            int ap = a.getKey().bank == 0 ? 0 : 1;
            int bp = b.getKey().bank == 0 ? 0 : 1;
            if (ap != bp) return Integer.compare(ap, bp);
            return Integer.compare(a.getKey().bank, b.getKey().bank);
        });
        for (Row row : doc.rows) {
            if (selected.containsKey(row) || (row.original != null && row.original == 0)
                    || !row.drum || row.preset == null) continue;
            int targetKey = row.sourceKey != null ? row.sourceKey : row.number;
            String fKey = fontKey(row);
            String rowOpts = row.options == null ? "" : row.options.trim();
            for (Map.Entry<Row, Probe> cand : measuredDrums) {
                Row src = cand.getKey();
                if (!fKey.equalsIgnoreCase(fontKey(src))) continue;
                String srcOpts = src.options == null ? "" : src.options.trim();
                if (!rowOpts.equals(srcOpts)) continue;
                int srcKey = src.sourceKey != null ? src.sourceKey : src.number;
                if (targetKey != srcKey) continue;
                boolean samePreset = row.preset.bank == src.preset.bank
                        && row.preset.program == src.preset.program
                        && (row.sourceKey == null ? src.sourceKey == null : row.sourceKey.equals(src.sourceKey));
                boolean sameSample = row.preset.drumSound != null && src.preset.drumSound != null
                        && row.preset.drumSound.matches(targetKey, src.preset.drumSound, srcKey);
                if (samePreset || sameSample) {
                    row.manual = cand.getValue().finalAmp;
                    inheritedRows.put(row, src);
                    break;
                }
            }
        }

        // Per-(Font, IsDrum) baseline anchors for unmeasured rows so stacked multi-SF2 configs scale accurately.
        Map<String, List<Double>> bucketGroups = new LinkedHashMap<>();
        Map<String, List<Double>> fontMelGroups = new LinkedHashMap<>();
        List<Double> globalDrumOffsets = new ArrayList<>();
        for (Probe p : jobs) {
            if (p.before == null) continue;
            double off = p.before - p.reference;
            String fk = fontKey(p.row).toLowerCase(java.util.Locale.ROOT);
            String bkey = fk + "|" + (p.row.drum ? "D" : "M");
            List<Double> list = bucketGroups.get(bkey);
            if (list == null) { list = new ArrayList<>(); bucketGroups.put(bkey, list); }
            list.add(off);
            if (p.row.drum) {
                globalDrumOffsets.add(off);
            } else if (p.row.bank == 0) {
                List<Double> mlist = fontMelGroups.get(fk);
                if (mlist == null) { mlist = new ArrayList<>(); fontMelGroups.put(fk, mlist); }
                mlist.add(off);
            }
        }
        Map<String, Double> bucketAnchors = new LinkedHashMap<>();
        for (Map.Entry<String, List<Double>> e : bucketGroups.entrySet()) {
            if (e.getValue().size() >= 2) bucketAnchors.put(e.getKey(), CfgAcoustics.median(e.getValue()));
        }
        Map<String, Double> fontMelAnchors = new LinkedHashMap<>();
        for (Map.Entry<String, List<Double>> e : fontMelGroups.entrySet()) {
            if (e.getValue().size() >= 2) fontMelAnchors.put(e.getKey(), CfgAcoustics.median(e.getValue()));
        }
        Double globalDrumAnchor = globalDrumOffsets.size() >= 2 ? CfgAcoustics.median(globalDrumOffsets) : null;

        double masterDelta = fitAnchor - sourceAnchor;
        Map<Long, List<Row>> masterByDelta = new LinkedHashMap<>();
        for (Row row : doc.rows) {
            if (selected.containsKey(row) || inheritedRows.containsKey(row)
                    || (row.finalAmp() != null && row.finalAmp() == 0)) continue;
            String fk = fontKey(row).toLowerCase(java.util.Locale.ROOT);
            Double rowSrc = bucketAnchors.get(fk + "|" + (row.drum ? "D" : "M"));
            if (rowSrc == null && row.drum) rowSrc = globalDrumAnchor;
            if (rowSrc == null) rowSrc = fontMelAnchors.get(fk);
            if (rowSrc == null) rowSrc = sourceAnchor;
            double delta = fitAnchor - rowSrc;
            long bucket = Math.round(delta * 10000.0);
            List<Row> grp = masterByDelta.get(bucket);
            if (grp == null) { grp = new ArrayList<>(); masterByDelta.put(bucket, grp); }
            grp.add(row);
        }
        for (Map.Entry<Long, List<Row>> entry : masterByDelta.entrySet()) {
            double delta = entry.getKey() / 10000.0;
            if (Math.abs(delta) > 1e-9 && !entry.getValue().isEmpty()) {
                scaleRows(fallbackFont, cliPath, workBase, entry.getValue(), delta, cancelled, progress, null, stager, workerCount);
            }
        }

        File referenceMidi = new File(workBase, "reference-mix.mid");
        CfgAcoustics.writeReferenceMix(referenceMidi);
        double totalMasterShift = masterDelta;
        double finalAnchor = fitAnchor;
        String levelMode = "dB";
        Double mixLufs = null;
        boolean peakLimited = false;
        double bestMixPeak = Double.NEGATIVE_INFINITY;
        Double requestedLufs = isFullMix(doc) ? targetLufs(shiftDb) : null;
        if (requestedLufs != null) {
            CfgRenderSession mixSession = new CfgRenderSession(cliPath, fallbackFont,
                    CfgRenderSession.createWorkerDir(workBase, "mix"), cancelled, stager);
            try {
                CfgAcoustics.MixResult mix = mixSession.renderMix(doc, referenceMidi);
                if (!Double.isFinite(mix.lufs)) throw new IOException("基準曲のラウドネスを測定できません。");

                // Snapshot base amps (using unclamped ideal amp for boundary-clamped measured rows)
                // to eliminate cumulative integer rounding drift and prevent clamp lock-in on downward shifts.
                Map<Row, Double> baseAmps = new LinkedHashMap<>();
                Map<Row, Probe> probeByRow = selected;
                List<Row> unresolvedImplicit = new ArrayList<>();
                for (Row row : doc.rows) {
                    Integer a = row.finalAmp();
                    if (a != null && a == 0) continue;
                    if (a != null) {
                        Row sourceRow = inheritedRows.containsKey(row) ? inheritedRows.get(row) : row;
                        Probe pr = probeByRow.get(sourceRow);
                        double base = (pr != null && pr.unclampedAmp != null && Double.isFinite(pr.unclampedAmp))
                                ? pr.unclampedAmp : a.doubleValue();
                        baseAmps.put(row, base);
                    } else {
                        unresolvedImplicit.add(row);
                    }
                }

                // Track best iteration so low-amp quantization oscillation never exits on a worse step.
                double bestDist = Math.abs(requestedLufs - mix.lufs);
                double bestTotal = 0.0;
                double bestMixLufs = mix.lufs;
                bestMixPeak = mix.peakDb;
                Map<Row, Integer> bestSnapshot = new LinkedHashMap<>();
                for (Row row : doc.rows) {
                    Integer a = row.finalAmp();
                    if (a == null || a != 0) bestSnapshot.put(row, row.manual);
                }

                double loudnessTotal = 0;
                for (int iteration = 0; iteration < 6; iteration++) {
                    double loudnessDelta = requestedLufs - mix.lufs;
                    if (Math.abs(loudnessDelta) <= 0.03) break;
                    if (loudnessDelta > 0 && Double.isFinite(mix.peakDb)) {
                        double headroom = -3.0 - mix.peakDb;
                        if (loudnessDelta > headroom) {
                            loudnessDelta = Math.max(0, headroom);
                            peakLimited = true;
                        }
                    }
                    if (Math.abs(loudnessDelta) <= 1e-9) break;
                    if (baseAmps.isEmpty() && unresolvedImplicit.isEmpty()) break;

                    if (!unresolvedImplicit.isEmpty()) {
                        Map<Row, Double> unclampedOut = new LinkedHashMap<>();
                        scaleRows(fallbackFont, cliPath, workBase, unresolvedImplicit, loudnessDelta, cancelled, progress, unclampedOut, stager, workerCount);
                        double invFactor = Math.pow(10.0, -loudnessDelta / 20.0);
                        for (Row row : unresolvedImplicit) {
                            Double rawBase = unclampedOut.get(row);
                            if (rawBase != null && Double.isFinite(rawBase) && rawBase > 0.0) {
                                baseAmps.put(row, rawBase);
                            } else if (row.manual != null) {
                                int resAmp = clamp((int) Math.rint(row.manual * invFactor), 1, 800);
                                baseAmps.put(row, (double) resAmp);
                            }
                        }
                        unresolvedImplicit.clear();
                    }

                    double nextTotal = loudnessTotal + loudnessDelta;
                    double totalFactor = Math.pow(10.0, nextTotal / 20.0);
                    int changedCount = 0;
                    for (Map.Entry<Row, Double> kv : baseAmps.entrySet()) {
                        int nextAmp = clamp((int) Math.rint(kv.getValue() * totalFactor), 1, 800);
                        Integer cur = kv.getKey().finalAmp();
                        if (cur == null || cur != nextAmp) {
                            kv.getKey().manual = nextAmp;
                            changedCount++;
                        }
                    }
                    if (changedCount == 0) break;
                    loudnessTotal = nextTotal;
                    if (progress != null) progress.update("lufs", iteration + 1, 6);
                    mix = mixSession.renderMix(doc, referenceMidi);
                    if (!Double.isFinite(mix.lufs)) throw new IOException("補正後の全体音量を確認できません。");
                    double dist = Math.abs(requestedLufs - mix.lufs);
                    if (dist < bestDist - 1e-6) {
                        bestDist = dist;
                        bestTotal = loudnessTotal;
                        bestMixLufs = mix.lufs;
                        bestMixPeak = mix.peakDb;
                        for (Row row : bestSnapshot.keySet()) {
                            bestSnapshot.put(row, row.manual);
                        }
                    }
                }
                for (Map.Entry<Row, Integer> kv : bestSnapshot.entrySet()) {
                    kv.getKey().manual = kv.getValue();
                }
                mixLufs = bestMixLufs;
                totalMasterShift += bestTotal;
                finalAnchor += bestTotal;
                levelMode = "LUFS";
            } finally {
                mixSession.close();
            }
        } else {
            double remainingDelta = requestedAnchor - fitAnchor;
            if (remainingDelta > 1e-9) {
                double maxAfter = -12.0;
                boolean hasAfter = false;
                for (Probe p : jobs) {
                    if (p.after != null) {
                        double afterPeak;
                        if (p.useKWeighted) {
                            Double recPk = p.finalAmp != null ? p.recordedPeaks.get(p.finalAmp) : null;
                            afterPeak = recPk != null ? recPk : (p.beforePeakDb != null ? p.beforePeakDb : p.after);
                        } else {
                            afterPeak = p.after;
                        }
                        if (!hasAfter || afterPeak > maxAfter) {
                            maxAfter = afterPeak;
                            hasAfter = true;
                        }
                    }
                }
                double headroom = -3.0 - maxAfter;
                if (remainingDelta > headroom) {
                    remainingDelta = Math.max(0, headroom);
                    peakLimited = true;
                }
                if (remainingDelta > 1e-9) {
                    List<Row> shiftRows = new ArrayList<>();
                    for (Row row : doc.rows) {
                        Integer a = row.finalAmp();
                        if (a == null || a != 0) {
                            shiftRows.add(row);
                        }
                    }
                    scaleRows(fallbackFont, cliPath, workBase, shiftRows, remainingDelta, cancelled, progress, null, stager, workerCount);
                    totalMasterShift += remainingDelta;
                    finalAnchor += remainingDelta;
                }
            }
        }
        if (finalAnchor != fitAnchor) {
            pass(true, finalAnchor, doc, jobs, fallbackFont, cliPath, workBase, cancelled, progress, workerCount, selected, true, stager);
            Map<Row, Probe> proposals = new LinkedHashMap<>();
            for (Map.Entry<Row, Probe> entry : selected.entrySet()) {
                if (entry.getValue().refined != null) proposals.put(entry.getKey(), entry.getValue());
            }
            for (Map.Entry<Row, Row> entry : inheritedRows.entrySet()) {
                Probe parent = proposals.get(entry.getValue());
                if (parent != null) proposals.put(entry.getKey(), parent);
            }

            // An entire shared probe (including inherited drums) must move or roll back together.
            Map<Row, Integer> saved = new LinkedHashMap<>();
            for (Row row : proposals.keySet()) saved.put(row, row.manual);
            for (Map.Entry<Row, Probe> entry : proposals.entrySet()) {
                entry.getKey().manual = entry.getValue().refined;
            }
            if (!proposals.isEmpty() && requestedLufs != null && mixLufs != null) {
                Double acceptedLufs = measureAcceptedMix(doc, fallbackFont, cliPath, workBase, referenceMidi,
                        cancelled, requestedLufs, mixLufs, bestMixPeak, stager);
                if (acceptedLufs == null) {
                    Set<Probe> protectedProbes = new HashSet<>();
                    for (Map.Entry<Row, Probe> entry : proposals.entrySet()) {
                        if (CfgAcoustics.referenceUses(entry.getKey())) protectedProbes.add(entry.getValue());
                    }
                    for (Map.Entry<Row, Probe> entry : proposals.entrySet()) {
                        if (protectedProbes.contains(entry.getValue())) {
                            entry.getKey().manual = saved.get(entry.getKey());
                        }
                    }
                    if (!protectedProbes.isEmpty()) {
                        acceptedLufs = measureAcceptedMix(doc, fallbackFont, cliPath, workBase, referenceMidi,
                                cancelled, requestedLufs, mixLufs, bestMixPeak, stager);
                    }
                    if (acceptedLufs == null) {
                        for (Map.Entry<Row, Integer> entry : saved.entrySet()) {
                            entry.getKey().manual = entry.getValue();
                        }
                    }
                }
                if (acceptedLufs != null) mixLufs = acceptedLufs;
            }
            for (Probe p : jobs) {
                if (p.refined != null && p.refined.equals(p.row.finalAmp())) {
                    p.after = p.samples.get(p.refined);
                }
            }
        }
        int measured = 0;
        int changed = 0;
        int clampedCount = 0;
        List<Double> absErrors = new ArrayList<>();
        double maxErr = 0.0;
        for (Row row : doc.rows) {
            Probe p = selected.get(row);
            Integer fin = row.finalAmp();
            if (p != null && p.before != null) {
                measured++;
                if (p.after != null && Double.isFinite(p.after)) {
                    double err = Math.abs(p.after - (finalAnchor + p.reference));
                    absErrors.add(err);
                    if (err > maxErr) maxErr = err;
                }
                if (fin != null && (fin == 1 || fin == 800) && !fin.equals(row.original)) clampedCount++;
            }
            if (row.original == null ? fin != null : !row.original.equals(fin)) changed++;
        }
        if (measured == 0) throw new IOException("測定できる基準音色がありません。");
        Double medianErr = absErrors.isEmpty() ? null : CfgAcoustics.median(absErrors);
        Double maxErrObj = absErrors.isEmpty() ? null : maxErr;
        if (progress != null) progress.update("verify", 1, 1);
        byte[] cfg = doc.saveCfg((inputs.doc != null || inputs.fonts.size() > 1) ? null : fontName);
        return new Result(cfg, measured, doc.rows.size(), changed, inheritedRows.size(),
                clampedCount, medianErr, maxErrObj, peakLimited, levelMode,
                mixLufs, totalMasterShift, shiftDb, finalAnchor, requestedLufs);
    }

    private static void pass(final boolean fitting, final double anchor, final CfgDoc doc,
                             final Probe[] jobs, final File fallbackFont, final String cliPath,
                             final File workBase, final AtomicBoolean cancelled,
                             final Progress progress, int workers, final Map<Row, Probe> selected,
                             final boolean verify, final CfgRenderSession.FontStager stager) throws IOException {
        if (jobs.length == 0) return;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        final AtomicInteger completed = new AtomicInteger();
        List<Future<Void>> futures = new ArrayList<>();
        final String phase = verify ? "verify" : fitting ? "fit" : "measure";
        for (int worker = 0; worker < workers; worker++) {
            final int workerIndex = worker;
            futures.add(pool.submit(new Callable<Void>() {
                @Override public Void call() throws Exception {
                    CfgRenderSession session = new CfgRenderSession(cliPath, fallbackFont,
                            CfgRenderSession.createWorkerDir(workBase, workerIndex), cancelled, stager);
                    try {
                        for (int i = workerIndex; i < jobs.length; i += workers) {
                            if (cancelled.get()) throw new CfgCancelledException();
                            Probe p = jobs[i];
                            try {
                                if (verify) {
                                    if (p.before != null) verifyAmp(p, anchor + p.reference, session, cancelled);
                                } else if (!fitting) {
                                    if (p.phrase.isEmpty()) throw new IOException("発音鍵域なし");
                                    Reading r = session.render(p.row, p.row.original, p.phrase, false);
                                    double val = p.useKWeighted ? r.level : r.peakDb;
                                    if (!Double.isFinite(val)) throw new IOException("無音");
                                    p.before = val;
                                    p.beforePeakDb = r.peakDb;
                                    p.after = val;
                                    if (p.row.original != null) {
                                        p.samples.put(p.row.original, val);
                                        if (p.useKWeighted) p.recordedPeaks.put(p.row.original, r.peakDb);
                                    }
                                } else if (p.before != null) {
                                    fitOne(p, anchor + p.reference, session, cancelled);
                                }
                            } catch (CfgCancelledException e) {
                                throw e;
                            } catch (IOException e) {
                                if (!isMeasurementError(e)) throw e;
                                p.status = e.getMessage();
                            }
                            int done = completed.incrementAndGet();
                            if (progress != null) progress.update(phase, done, jobs.length);
                        }
                    } finally {
                        session.close();
                    }
                    return null;
                }
            }));
        }
        pool.shutdown();
        try {
            for (Future<Void> future : futures) {
                try {
                    future.get();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    cancelled.set(true);
                    throw new CfgCancelledException();
                } catch (ExecutionException e) {
                    cancelled.set(true);
                    Throwable cause = e.getCause();
                    if (cause instanceof CfgCancelledException) throw (CfgCancelledException) cause;
                    if (cause instanceof IOException) throw (IOException) cause;
                    if (cause instanceof RuntimeException) throw (RuntimeException) cause;
                    throw new IOException(cause);
                }
            }
        } finally {
            pool.shutdownNow();
            boolean interrupted = Thread.interrupted();
            try {
                pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                interrupted = true;
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    private static boolean isMeasurementError(IOException e) {
        String m = e.getMessage();
        return m == null || m.contains("無音") || m.contains("発音鍵域なし")
                || m.startsWith("TiMidity++:");
    }

    private static void fitOne(final Probe p, final double target, final CfgRenderSession session,
                               final AtomicBoolean cancelled) throws IOException {
        if (p.before == null || !Double.isFinite(p.before) || !Double.isFinite(target)) return;
        final Map<Integer, Double> peaks = p.samples;
        double bestError = Math.abs(p.before - target);
        if (p.row.original != null) {
            peaks.put(p.row.original, p.before);
            if (p.useKWeighted && p.beforePeakDb != null && Double.isFinite(p.beforePeakDb)) {
                p.recordedPeaks.put(p.row.original, p.beforePeakDb);
            }
        }
        int amp = p.row.original != null ? p.row.original : 100;
        for (int step = 0; step < 8; step++) {
            double pk;
            try {
                pk = measurePeak(p, amp, session, cancelled);
            } catch (CfgCancelledException e) {
                throw e;
            } catch (IOException e) {
                if (isMeasurementError(e) && !peaks.isEmpty()) break;
                throw e;
            }
            if (!Double.isFinite(pk)) break;
            int rawNext = clamp((int) Math.rint(amp * Math.pow(10.0, (target - pk) / 20.0)), 1, 800);
            double currentPeak = p.useKWeighted ? p.recordedPeaks.getOrDefault(amp, pk) : pk;
            int next = clampNextAmpForHeadroom(amp, rawNext, currentPeak);
            if (peaks.containsKey(next)) break;
            amp = next;
        }
        if (peaks.isEmpty()) return;
        int center = closestAmp(peaks, target);
        double centerVal = peaks.get(center);
        for (int direction : new int[]{-1, 1}) {
            double prevErr = Math.abs(centerVal - target);
            for (int j = 1; j <= 8; j++) {
                int a = center + j * direction;
                if (a < 1 || a > 800) break;
                double pk;
                try {
                    pk = measurePeak(p, a, session, cancelled);
                } catch (CfgCancelledException e) {
                    throw e;
                } catch (IOException e) {
                    if (isMeasurementError(e)) break;
                    throw e;
                }
                double measPeak = p.useKWeighted ? p.recordedPeaks.getOrDefault(a, pk) : pk;
                if (direction > 0 && Double.isFinite(measPeak) && measPeak > PEAK_HEADROOM_DB) break;
                double err = Math.abs(pk - target);
                boolean flat = Math.abs(pk - centerVal) <= 0.001;
                boolean improving = err + 1e-6 < prevErr;
                if (!flat && !improving) break;
                if (!flat && j >= 4) break;
                prevErr = Math.min(prevErr, err);
            }
        }
        int best = closestAmp(peaks, target);
        Double bestValueObj = peaks.get(best);
        if (bestValueObj == null || !Double.isFinite(bestValueObj)) return;
        double bestValue = bestValueObj;
        if (Math.abs(bestValue - target) + 1e-8 < bestError) {
            p.finalAmp = best;
            p.after = bestValue;
        }
        if (p.finalAmp != null && p.after != null && Double.isFinite(p.after)) {
            if ((p.finalAmp == 800 && p.after < target) || (p.finalAmp == 1 && p.after > target)) {
                double ideal = p.finalAmp * Math.pow(10.0, (target - p.after) / 20.0);
                if (Double.isFinite(ideal) && ideal > 0) p.unclampedAmp = ideal;
            }
        }
    }

    private static double measurePeak(Probe p, int amp,
                                      CfgRenderSession session, AtomicBoolean cancelled) throws IOException {
        Double known = p.samples.get(amp);
        if (known != null) return known;
        Reading reading = session.render(p.row, amp, p.phrase, false);
        double val = p.useKWeighted ? reading.level : reading.peakDb;
        if (!Double.isFinite(val)) throw new IOException("無音");
        p.samples.put(amp, val);
        if (p.useKWeighted) p.recordedPeaks.put(amp, reading.peakDb);
        return val;
    }

    // Re-measure the final integer amp and step to a better neighbour if the global shift changed it.
    private static void verifyAmp(final Probe p, final double target, final CfgRenderSession session,
                                  final AtomicBoolean cancelled) throws IOException {
        Integer ampObj = p.row.finalAmp();
        if (ampObj == null || ampObj <= 0) return;
        int amp = ampObj;
        // Do not display a ratio estimate if this particular rendering fails.
        p.after = null;
        double actual = measurePeak(p, amp, session, cancelled);
        p.after = actual;
        double error = Math.abs(actual - target);
        int direction = target >= actual ? 1 : -1;
        for (int step = 1; step <= 8 && error > 0.01; step++) {
            int next = amp + direction * step;
            if (next < 1 || next > 800) break;
            double candidate;
            try {
                candidate = measurePeak(p, next, session, cancelled);
            } catch (CfgCancelledException e) {
                throw e;
            } catch (IOException e) {
                if (isMeasurementError(e)) break;
                throw e;
            }
            double diff = Math.abs(candidate - target);
            double peak = p.useKWeighted ? p.recordedPeaks.getOrDefault(next, candidate) : candidate;
            if (diff >= error - 1e-6 || (direction > 0 && peak > -3.0)) break;
            p.refined = next;
            error = diff;
            if ((candidate - target) * direction >= 0) break;
        }
    }

    private static Double measureAcceptedMix(CfgDoc doc, File fallbackFont, String cliPath, File workBase,
                                             File referenceMidi, AtomicBoolean cancelled,
                                             double goal, double baselineLufs, double baselinePeak,
                                             CfgRenderSession.FontStager stager) throws IOException {
        CfgRenderSession check = new CfgRenderSession(cliPath, fallbackFont,
                CfgRenderSession.createWorkerDir(workBase, "mixcheck"), cancelled, stager);
        try {
            CfgAcoustics.MixResult trial = check.renderMix(doc, referenceMidi);
            return acceptTrialMix(trial.lufs, trial.peakDb, goal, baselineLufs, baselinePeak) ? trial.lufs : null;
        } finally {
            check.close();
        }
    }

    static boolean acceptTrialMix(double trialLufs, double trialPeakDb, double goalLufs,
                                  double baselineLufs, double baselinePeakDb) {
        return Double.isFinite(trialLufs) && Double.isFinite(trialPeakDb)
                && Math.abs(trialLufs - goalLufs) <= Math.abs(baselineLufs - goalLufs) + 1e-6
                && trialPeakDb <= Math.max(-3.0, baselinePeakDb) + 1e-6;
    }

    private static int closestAmp(Map<Integer, Double> peaks, double target) {
        int bestKey = 0;
        double bestDiff = Double.POSITIVE_INFINITY;
        for (Map.Entry<Integer, Double> e : peaks.entrySet()) {
            Double v = e.getValue();
            if (v == null || !Double.isFinite(v)) continue;
            double diff = Math.abs(v - target);
            if (diff < bestDiff) { bestDiff = diff; bestKey = e.getKey(); }
        }
        return bestKey;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static void scaleRows(final File fallbackFont, final String cliPath, final File workBase,
                                  List<Row> rows, double delta, final AtomicBoolean cancelled,
                                  final Progress progress, final Map<Row, Double> unclampedBaseOut,
                                  final CfgRenderSession.FontStager stager) throws IOException {
        scaleRows(fallbackFont, cliPath, workBase, rows, delta, cancelled, progress, unclampedBaseOut, stager, 6);
    }

    private static void scaleRows(final File fallbackFont, final String cliPath, final File workBase,
                                  List<Row> rows, double delta, final AtomicBoolean cancelled,
                                  final Progress progress, final Map<Row, Double> unclampedBaseOut,
                                  final CfgRenderSession.FontStager stager, int maxWorkers) throws IOException {
        if (rows.isEmpty() || !Double.isFinite(delta) || Math.abs(delta) < 1e-9) return;
        double factor = Math.pow(10.0, delta / 20.0);
        int shifted = 0, held = 0;
        Map<ImplicitKey, List<Row>> pending = new LinkedHashMap<>();
        Map<ImplicitKey, Row> samples = new LinkedHashMap<>();
        for (Row row : rows) {
            Integer amp = row.finalAmp();
            if (amp != null && amp == 0) continue;
            if (amp != null) {
                int current = amp;
                if (unclampedBaseOut != null && !unclampedBaseOut.containsKey(row)) {
                    unclampedBaseOut.put(row, (double) current);
                }
                int next = clamp((int) Math.rint(current * factor), 1, 800);
                if (next != current) { row.manual = next; shifted++; }
            } else if (row.original != null && row.original == 0) {
                continue;
            } else if (row.input != null && row.at100 != null) {
                double baseline = 100.0 * Math.pow(10.0, (row.input.level - row.at100.level) / 20.0);
                if (Double.isFinite(baseline) && baseline > 0) {
                    if (unclampedBaseOut != null && !unclampedBaseOut.containsKey(row)) {
                        unclampedBaseOut.put(row, baseline);
                    }
                    row.manual = clamp((int) Math.rint(baseline * factor), 1, 800);
                    shifted++;
                } else held++;
            } else {
                ImplicitKey key = new ImplicitKey(row.mapping("", null), fontKey(row), row.drum, row.number);
                List<Row> group = pending.get(key);
                if (group == null) { group = new ArrayList<>(); pending.put(key, group); samples.put(key, row); }
                group.add(row);
            }
        }
        if (pending.isEmpty()) return;
        final List<Map.Entry<ImplicitKey, List<Row>>> work = new ArrayList<>(pending.entrySet());
        final int workers = Math.max(1, Math.min(Math.max(1, maxWorkers), Math.min(Runtime.getRuntime().availableProcessors(), work.size())));
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        final AtomicInteger done = new AtomicInteger();
        List<Future<int[]>> futures = new ArrayList<>();
        for (int w = 0; w < workers; w++) {
            final int wi = w;
            futures.add(pool.submit(new Callable<int[]>() {
                @Override public int[] call() throws Exception {
                    CfgRenderSession session = new CfgRenderSession(cliPath, fallbackFont,
                            CfgRenderSession.createWorkerDir(workBase, "s" + wi), cancelled, stager);
                    int localShifted = 0, localHeld = 0;
                    try {
                        for (int i = wi; i < work.size(); i += workers) {
                            if (cancelled.get()) throw new CfgCancelledException();
                            Map.Entry<ImplicitKey, List<Row>> entry = work.get(i);
                            Row sample = samples.get(entry.getKey());
                            try {
                                List<CfgAcoustics.Hit> phrase = CfgAcoustics.phrase(sample);
                                if (phrase.isEmpty()) throw new IOException("発音鍵域なし");
                                Reading original = session.render(sample, null, phrase, false);
                                Reading at100 = session.render(sample, 100, phrase, false);
                                double baseline = 100.0 * Math.pow(10.0, (original.level - at100.level) / 20.0);
                                if (!Double.isFinite(baseline) || baseline <= 0) throw new IOException("音量を測定できません");
                                int next = clamp((int) Math.rint(baseline * factor), 1, 800);
                                for (Row row : entry.getValue()) {
                                    row.manual = next;
                                    if (unclampedBaseOut != null) {
                                        synchronized (unclampedBaseOut) {
                                            unclampedBaseOut.put(row, baseline);
                                        }
                                    }
                                }
                                localShifted += entry.getValue().size();
                            } catch (CfgCancelledException e) {
                                throw e;
                            } catch (IOException e) {
                                String message = e.getMessage();
                                if (!isMeasurementError(e) && (message == null || !message.contains("音量"))) throw e;
                                localHeld += entry.getValue().size();
                            }
                            int count = done.incrementAndGet();
                            if (progress != null) progress.update("master", count, work.size());
                        }
                    } finally {
                        session.close();
                    }
                    return new int[]{localShifted, localHeld};
                }
            }));
        }
        pool.shutdown();
        try {
            for (Future<int[]> future : futures) {
                try {
                    future.get();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    cancelled.set(true);
                    throw new CfgCancelledException();
                } catch (ExecutionException e) {
                    cancelled.set(true);
                    Throwable cause = e.getCause();
                    if (cause instanceof CfgCancelledException) throw (CfgCancelledException) cause;
                    if (cause instanceof IOException) throw (IOException) cause;
                    if (cause instanceof RuntimeException) throw (RuntimeException) cause;
                    throw new IOException(cause);
                }
            }
        } finally {
            pool.shutdownNow();
            boolean interrupted = Thread.interrupted();
            try {
                pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                interrupted = true;
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    private static List<Double> baselineOffsets(Probe[] jobs) {
        List<Probe> primary = new ArrayList<>();
        for (Probe p : jobs) {
            if (!p.row.drum && p.row.bank == 0 && p.before != null) primary.add(p);
        }
        if (primary.size() < 2) {
            List<Probe> melodic = new ArrayList<>();
            for (Probe p : jobs) {
                if (!p.row.drum && p.before != null) melodic.add(p);
            }
            if (!melodic.isEmpty()) primary = melodic;
            else {
                primary.clear();
                for (Probe p : jobs) {
                    if (p.row.drum && p.before != null) primary.add(p);
                }
            }
        }
        List<Double> offsets = new ArrayList<>(primary.size());
        for (Probe p : primary) offsets.add(p.before - p.reference);
        return offsets;
    }

    public static Integer referenceBank(Row row, Set<Integer> nativeAddresses) {
        if (!row.drum) {
            if (row.bank == 0 || nativeAddresses.contains(row.bank * 128 + row.number)) return row.bank;
            return null;
        }
        if (row.number < 25 || row.number > 88 || row.preset == null) return null;
        int program;
        if (row.preset.bank == 128) {
            if (row.sourceKey == null || row.sourceKey != row.number) return null;
            program = row.preset.program;
            if (program == 9 && row.preset.name != null && row.preset.name.toLowerCase(java.util.Locale.ROOT).contains("room")) program = 8;
        } else {
            // Non-bank-128 drum SF2 (e.g. single-kit pack stored at bank 0 prog 0):
            // TiMidity++ requires omitting the 4th sourceKey argument and plays the zone at row.number.
            if (row.sourceKey != null) return null;
            program = row.bank;
        }
        if (program == 0 || program == 1 || program == 2 || program == 8 || program == 9
                || program == 10 || program == 11 || program == 16 || program == 24 || program == 25
                || program == 26 || program == 27 || program == 28 || program == 29 || program == 30
                || program == 32 || program == 40 || program == 48 || program == 49 || program == 50
                || program == 52 || program == 53 || program == 56 || program == 57 || program == 58
                || program == 127) {
            return 128 + program;
        }
        return null;
    }

    public static boolean isFullMix(CfgDoc doc) {
        Set<Integer> melodic = new HashSet<>();
        Set<Integer> drums = new HashSet<>();
        for (Row row : doc.rows) {
            Integer amp = row.finalAmp();
            boolean nonZero = amp == null || amp != 0;
            if (!row.drum && row.bank == 0 && nonZero) melodic.add(row.number);
            if (row.drum && row.bank == 0 && nonZero && row.number >= 35 && row.number <= 81) drums.add(row.number);
        }
        return melodic.size() >= 120 && drums.size() >= 35;
    }
}
