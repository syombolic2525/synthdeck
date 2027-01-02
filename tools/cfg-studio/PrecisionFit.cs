using System.IO;

namespace CfgStudio;

sealed record PrecisionResult(string Address, int? Original, int? Final, double? Before, double? After, double? Target, string Status);
sealed record PrecisionReport(string Renderer, double Anchor, double SourceAnchor, string LevelMode, double MasterShift,
    double? MixLufs, int Measured, int Changed, int Held, bool PeakLimited, List<PrecisionResult> Rows,
    int Inherited = 0, double? MedianErrorDb = null, double? MaxErrorDb = null, int ClampedCount = 0,
    double? TargetLufs = null, string ReferenceSource = "vol8p.csv");

enum FitMode { Peak, Perceptual }

static class PrecisionFit {
    const double SafeFitCeilingDb = -3.5;
    const double PeakHeadroomDb = -3.0;
    const double SilentTableInverseLimit = 100.0; // -40 dB floor in vol8p.csv

    static int ClampNextAmpForHeadroom(int currentAmp, int candidateNext, double currentPeakDb) {
        if (candidateNext <= currentAmp || !double.IsFinite(currentPeakDb))
            return Math.Clamp(candidateNext, 1, 800);
        double maxDeltaDb = PeakHeadroomDb - currentPeakDb;
        if (maxDeltaDb <= 0.0) return currentAmp;
        double projectedDeltaDb = 20.0 * Math.Log10((double)candidateNext / currentAmp);
        if (projectedDeltaDb > maxDeltaDb) {
            int safeMax = (int)Math.Clamp(Math.Floor(currentAmp * Math.Pow(10.0, maxDeltaDb / 20.0)), 1, 800);
            return Math.Min(Math.Clamp(candidateNext, 1, 800), Math.Max(currentAmp, safeMax));
        }
        return Math.Clamp(candidateNext, 1, 800);
    }

    internal static double ExpectedCrestDb(bool drum, int number) {
        if (drum) {
            if (number is 35 or 36 or 41 or 43 or 45) return 18.0;
            if (number is 47 or 48 or 50) return 16.5;
            if (number is 42 or 44 or 46 or 51 or 53 or 59 or 69 or 70 or 80 or 81) return 20.5;
            if (number is 49 or 52 or 55 or 57) return 15.5;
            return 15.0;
        }
        if (number is >= 16 and <= 23) return 14.0;
        if (number is 29 or 30 or (>= 80 and <= 87)) return 10.0;
        return 15.0;
    }

    sealed record Key(string Font, string Mapping, int Note, int TargetBank, int TargetNumber);
    sealed class Probe(Row row, List<Hit> phrase, double reference, bool useKWeighted, bool requireAllBands) {
        public Row Row { get; } = row;
        public List<Hit> Phrase { get; } = phrase;
        public double Reference { get; } = reference;
        public bool UseKWeighted { get; } = useKWeighted;
        public bool RequireAllBands { get; } = requireAllBands;
        public Reading? BeforeReading;
        public double? Before, After;
        public int? Final = row.Original;
        public double? UnclampedAmp;
        public readonly Dictionary<int, double> Samples = new();
        public readonly Dictionary<int, double> RecordedPeaks = new();
        public int? Refined;
        public string Status = "測定済み";
    }

    static double[] BaselineOffsets(Probe[] jobs) {
        var primary = jobs.Where(p => !p.Row.Addr.Drum && p.Row.Addr.Bank == 0 && p.Before.HasValue).ToArray();
        if (primary.Length < 2) {
            var melodic = jobs.Where(p => !p.Row.Addr.Drum && p.Before.HasValue).ToArray();
            if (melodic.Length > 0) primary = melodic;
            else primary = jobs.Where(p => p.Row.Addr.Drum && p.Before.HasValue).ToArray();
        }
        return primary.Select(p => p.Before!.Value - p.Reference).ToArray();
    }

    internal static int? ReferenceBank(Row r, HashSet<(int, int)> native) {
        var a = r.Addr;
        if (!a.Drum) return a.Bank == 0 || native.Contains((a.Bank, a.Number)) ? a.Bank : null;
        if (a.Number is < 25 or > 88 || r.Preset == null) return null;
        int program;
        if (r.Preset.Bank == 128) {
            if (r.SourceKey != a.Number) return null;
            program = r.Preset.Program;
            if (program == 9 && (r.Preset.Name ?? "").Contains("Room", StringComparison.OrdinalIgnoreCase)) program = 8;
        } else {
            // Non-bank-128 drum SF2 (e.g. single-kit pack stored at bank 0 prog 0):
            // TiMidity++ requires omitting the 4th sourceKey argument and plays the zone at a.Number.
            if (r.SourceKey.HasValue) return null;
            program = a.Bank;
        }
        return program is 0 or 1 or 2 or 8 or 9 or 10 or 11 or 16 or 24 or 25 or 26 or 27 or 28 or 29 or 30
            or 32 or 40 or 48 or 49 or 50 or 52 or 53 or 56 or 57 or 58 or 127 ? 128 + program : null;
    }

    // Reuse PCM readings across the initial search and the final integer check.
    static async Task<double> ReadAmp(Probe p, int amp, string font, RenderSession session, CancellationToken ct) {
        if (p.Samples.TryGetValue(amp, out double cached)) return cached;
        var r = (await session.Render(font, p.Row, amp, p.Phrase, false, ct, requireAllBands: p.RequireAllBands)).Reading!;
        double value = p.UseKWeighted ? r.Level : r.PeakDb;
        if (!double.IsFinite(value)) throw new InvalidDataException("無音のため測定できません。");
        if (p.UseKWeighted) p.RecordedPeaks[amp] = r.PeakDb;
        return p.Samples[amp] = value;
    }

    static async Task VerifyAmp(Probe p, double target, string font, RenderSession session, CancellationToken ct) {
        if (p.Row.Final is not int amp || amp <= 0) return;
        // Do not display a ratio estimate if this particular rendering fails.
        p.After = null;
        double actual = await ReadAmp(p, amp, font, session, ct);
        p.After = actual;
        double error = Math.Abs(actual - target);
        int direction = Math.Sign(target - actual);
        for (int step = 1; step <= 8 && error > 0.01; step++) {
            int next = amp + direction * step;
            if (next is < 1 or > 800) break;
            double candidate;
            try { candidate = await ReadAmp(p, next, font, session, ct); }
            catch (InvalidDataException) { break; }
            catch (IOException ex) when (ex.Message.StartsWith("TiMidity++:", StringComparison.Ordinal)) { break; }
            double diff = Math.Abs(candidate - target);
            double peak = p.UseKWeighted ? p.RecordedPeaks[next] : candidate;
            if (diff >= error - 1e-6 || (direction > 0 && peak > -3.0)) break;
            p.Refined = next;
            error = diff;
            if ((candidate - target) * direction >= 0) break;
        }
    }

    static async Task FitOne(Probe p, double target, string font, RenderSession session, CancellationToken ct) {
        var measured = p.Samples;
        Task<double> Read(int a) => ReadAmp(p, a, font, session, ct);
        if (!p.Before.HasValue || !double.IsFinite(p.Before.Value) || !double.IsFinite(target)) return;
        double bestError = Math.Abs(p.Before.Value - target);
        if (p.Row.Original is int original) {
            measured[original] = p.Before.Value;
            if (p.UseKWeighted && p.BeforeReading != null) p.RecordedPeaks[original] = p.BeforeReading.PeakDb;
        }
        int amp = p.Row.Original ?? 100;
        for (int step = 0; step < 8; step++) {
            double val;
            try { val = await Read(amp); }
            catch (InvalidDataException) when (measured.Count > 0) { break; }
            catch (IOException ex) when (measured.Count > 0 && ex.Message.StartsWith("TiMidity++:", StringComparison.Ordinal)) { break; }
            if (!double.IsFinite(val)) break;
            double scaled = amp * Math.Pow(10, (target - val) / 20);
            if (!double.IsFinite(scaled)) break;
            int rawNext = (int)Math.Clamp(Math.Round(scaled), 1, 800);
            double currentPeak = p.UseKWeighted && p.RecordedPeaks.TryGetValue(amp, out double rp) ? rp : val;
            int next = ClampNextAmpForHeadroom(amp, rawNext, currentPeak);
            if (measured.ContainsKey(next)) break;
            amp = next;
        }
        if (measured.Count == 0) return;
        int center = measured.MinBy(x => Math.Abs(x.Value - target)).Key;
        double centerVal = measured[center];
        foreach (int direction in new[] { -1, 1 }) {
            double prevErr = Math.Abs(centerVal - target);
            for (int j = 1; j <= 8; j++) {
                int a = center + j * direction;
                if (a is < 1 or > 800) break;
                double neighbour;
                try { neighbour = await Read(a); }
                catch (InvalidDataException) { break; }
                catch (IOException ex) when (ex.Message.StartsWith("TiMidity++:", StringComparison.Ordinal)) { break; }
                double measPeak = p.UseKWeighted && p.RecordedPeaks.TryGetValue(a, out double rp) ? rp : neighbour;
                if (direction > 0 && double.IsFinite(measPeak) && measPeak > PeakHeadroomDb) break;
                double err = Math.Abs(neighbour - target);
                bool flat = Math.Abs(neighbour - centerVal) <= 0.001;
                bool improving = err + 1e-6 < prevErr;
                if (!flat && !improving) break;
                if (!flat && j >= 4) break;
                prevErr = Math.Min(prevErr, err);
            }
        }
        var best = measured.MinBy(x => Math.Abs(x.Value - target));
        if (Math.Abs(best.Value - target) + 1e-8 < bestError) {
            p.Final = best.Key;
            p.After = best.Value;
        }
        if (p.Final is int fin && p.After is double finVal && double.IsFinite(finVal)) {
            if ((fin == 800 && finVal < target) || (fin == 1 && finVal > target)) {
                double ideal = fin * Math.Pow(10, (target - finVal) / 20.0);
                if (double.IsFinite(ideal) && ideal > 0) p.UnclampedAmp = ideal;
            }
        }
    }

    public static async Task<PrecisionReport> Export(
        Cfg source, string engine, string? output,
        IProgress<(int Done, int Total, string Phase)>? progress, CancellationToken ct,
        double? anchorTarget = null, bool preserveSourceLevel = false, bool allowReplace = true,
        double? targetLufs = null, string? tablePath = null, string? nativePath = null,
        Sc88Recording? recording = null, bool applyToSource = false, FitMode fitMode = FitMode.Peak) {
        bool perceptual = fitMode == FitMode.Perceptual;
        if (output != null && !Path.GetExtension(output).Equals(".cfg", StringComparison.OrdinalIgnoreCase))
            throw new IOException("保存先には .cfg を指定してください。");
        if (anchorTarget.HasValue && !double.IsFinite(anchorTarget.Value))
            throw new ArgumentException("目標音量が不正です。", nameof(anchorTarget));
        if (targetLufs.HasValue && !double.IsFinite(targetLufs.Value))
            throw new ArgumentException("目標ラウドネスが不正です。", nameof(targetLufs));

        var table = CfgLevel.LoadTable(engine, tablePath);
        var native = CfgLevel.LoadNative(engine, nativePath);
        var recMap = recording?.Levels.ToDictionary(x => x.Address, x => x.Value);
        var doc = source.CloneFresh();
        if (doc.Rows.Count != source.Rows.Count || !doc.Rows.Zip(source.Rows).All(pair =>
            pair.First.Addr == pair.Second.Addr &&
            pair.First.Mapping(doc.FontFor(pair.First), pair.First.Original) == pair.Second.Mapping(source.FontFor(pair.Second), pair.Second.Original)))
            throw new IOException("入力CFGが変更されています。開き直してください。");

        // When using a hardware SC-88Pro recording, align K-weighted recording median to vol8p reference
        // so recorded 175 tones and any extended vol8p tones share one seamless reference scale.
        double recToVolOffset = 0.0;
        if (recMap != null && recMap.Count > 0) {
            var diffs = new List<double>();
            foreach (var kv in recMap) {
                int bank = kv.Key.Drum ? 128 + kv.Key.Bank : kv.Key.Bank;
                if (table.TryGetValue((bank, kv.Key.Number), out double inv) && inv > 0 && inv < SilentTableInverseLimit)
                    diffs.Add((-20 * Math.Log10(inv)) - kv.Value.Level);
            }
            if (diffs.Count > 0) recToVolOffset = Acoustics.Median(diffs);
        }

        var unique = new Dictionary<Key, Probe>();
        var selected = new Dictionary<Row, Probe>();
        var explicitRows = new HashSet<Row>();
        int recordedUsed = 0;
        foreach (var (r, edit) in doc.Rows.Zip(source.Rows)) {
            r.Input = edit.Input;
            r.At100 = edit.At100;
            if (edit.KeepOriginal || edit.Manual.HasValue) {
                r.KeepOriginal = edit.KeepOriginal;
                r.Manual = edit.Manual;
                explicitRows.Add(r);
                continue;
            }
            if (r.Original == 0) continue;

            if (recMap != null && recMap.TryGetValue(r.Addr, out var recReading) && double.IsFinite(recReading.Level)) {
                double refDb = recReading.Level + recToVolOffset;
                int keyBank = r.Addr.Drum ? 128 + r.Addr.Bank : r.Addr.Bank;
                var key = new Key(doc.FontFor(r), r.Mapping("", r.Original), r.Addr.Number, keyBank, r.Addr.Number);
                if (!unique.TryGetValue(key, out var p))
                    unique[key] = p = new Probe(r, Acoustics.Phrase(r), refDb, true, true);
                selected[r] = p;
                recordedUsed++;
                continue;
            }

            int? bank = ReferenceBank(r, native);
            if (bank == null || !table.TryGetValue((bank.Value, r.Addr.Number), out double inv)
                || !double.IsFinite(inv) || inv <= 0 || inv >= SilentTableInverseLimit) continue;
            double volRefDb = -20 * Math.Log10(inv);
            if (perceptual) volRefDb -= ExpectedCrestDb(r.Addr.Drum, r.Addr.Number);
            if (!double.IsFinite(volRefDb)) continue;
            var volKey = new Key(doc.FontFor(r), r.Mapping("", r.Original), r.Addr.Number, bank.Value, r.Addr.Number);
            if (!unique.TryGetValue(volKey, out var probe))
                unique[volKey] = probe = new Probe(r, Acoustics.Phrase(r, perceptual), volRefDb, perceptual, false);
            selected[r] = probe;
        }

        var jobs = unique.Values.ToArray();
        int completed = 0;
        if (jobs.Length == 0) throw new InvalidDataException("測定できる基準音色が見つかりません。");
        using var fontCache = new FontStageCache();

        async Task Pass(bool fitting, double anchor, bool verify = false) {
            int workers = Math.Min(Math.Clamp(Environment.ProcessorCount, 1, 12), jobs.Length);
            using var passCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            var passCt = passCts.Token;
            await Task.WhenAll(Enumerable.Range(0, workers).Select(async worker => {
                try {
                    using var session = new RenderSession(engine, fontCache);
                    for (int i = worker; i < jobs.Length; i += workers) {
                        passCt.ThrowIfCancellationRequested();
                        var p = jobs[i];
                        string sf = doc.FontFor(p.Row);
                        try {
                            if (verify) {
                                if (p.Before.HasValue) await VerifyAmp(p, anchor + p.Reference, sf, session, passCt);
                            } else if (!fitting) {
                                if (p.Phrase.Count == 0) throw new InvalidDataException("発音鍵域なし");
                                var result = await session.Render(sf, p.Row, p.Row.Original, p.Phrase, false, passCt, requireAllBands: p.RequireAllBands);
                                var reading = result.Reading!;
                                double val = p.UseKWeighted ? reading.Level : reading.PeakDb;
                                if (!double.IsFinite(val)) throw new InvalidDataException("無音のため測定できません。");
                                p.BeforeReading = reading;
                                p.Before = p.After = val;
                            } else if (p.Before.HasValue) {
                                await FitOne(p, anchor + p.Reference, sf, session, passCt);
                            }
                        } catch (InvalidDataException ex) { p.Status = ex.Message; }
                        catch (IOException ex) when (ex.Message.StartsWith("TiMidity++:", StringComparison.Ordinal)) { p.Status = ex.Message; }
                        progress?.Report((Interlocked.Increment(ref completed), verify ? jobs.Length : 2 * jobs.Length,
                            verify ? "最終音量を検算" : fitting ? "音色のバランスを調整" : "元の音量を測定"));
                    }
                } catch {
                    passCts.Cancel();
                    throw;
                }
            }));
        }

        await Pass(false, 0);
        if (!jobs.Any(p => p.Before.HasValue))
            throw new InvalidDataException("測定できる基準音色が見つかりません。");
        var baseline = BaselineOffsets(jobs);
        double sourceAnchor = baseline.Length >= 2 ? Acoustics.Median(baseline)
            : baseline.Length == 1 ? baseline[0] : CfgLevel.SharedAnchorDb;
        double requestedAnchor = preserveSourceLevel ? sourceAnchor : anchorTarget ?? CfgLevel.SharedAnchorDb;

        // Guarantee ZERO premature per-voice clipping during FitOne relative balance fitting:
        // keep every job's predicted peak target <= SafeFitCeilingDb (-3.5 dBFS), then shift uniformly afterwards if needed.
        double maxPeakRef = jobs.Where(p => p.Before.HasValue)
            .Select(p => p.Reference + (p.UseKWeighted && p.BeforeReading != null
                ? Math.Max(0.0, p.BeforeReading.PeakDb - p.Before!.Value) : 0.0))
            .DefaultIfEmpty(-3.5).Max();
        double fitAnchor = Math.Min(requestedAnchor, SafeFitCeilingDb - maxPeakRef);

        await Pass(true, fitAnchor);
        ct.ThrowIfCancellationRequested();
        foreach (var pair in selected) pair.Key.Manual = pair.Value.Final;

        // Shared-sample drum inheritance (SameDrum): unmeasured drum rows sharing exact SF2 samples
        // with a measured drum row in the same font inherit its exact calibrated amp at fitAnchor.
        var inheritedRows = new Dictionary<Row, Row>();
        var measuredDrums = selected.Where(kv => kv.Key.Addr.Drum && kv.Value.After.HasValue && kv.Value.Final is > 0 && kv.Key.Preset != null)
            .OrderBy(kv => kv.Key.Addr.Bank == 0 ? 0 : 1)
            .ThenBy(kv => kv.Key.Addr.Bank)
            .ToList();
        foreach (var r in doc.Rows) {
            if (selected.ContainsKey(r) || explicitRows.Contains(r) || r.Original == 0 || !r.Addr.Drum || r.Preset == null) continue;
            int targetKey = r.SourceKey ?? r.Addr.Number;
            string font = doc.FontFor(r);
            string opts = r.Options.Trim();
            foreach (var cand in measuredDrums) {
                if (!string.Equals(doc.FontFor(cand.Key), font, StringComparison.OrdinalIgnoreCase)) continue;
                if (!string.Equals(cand.Key.Options.Trim(), opts, StringComparison.Ordinal)) continue;
                int srcKey = cand.Key.SourceKey ?? cand.Key.Addr.Number;
                if (targetKey != srcKey) continue;
                bool samePreset = r.Preset.Bank == cand.Key.Preset.Bank
                    && r.Preset.Program == cand.Key.Preset.Program
                    && r.SourceKey == cand.Key.SourceKey;
                bool sameSample = r.Preset.DrumSound != null && cand.Key.Preset.DrumSound != null
                    && r.Preset.DrumSound.Matches(cand.Key.Preset.DrumSound, targetKey);
                if (samePreset || sameSample) {
                    r.Manual = cand.Value.Final;
                    inheritedRows[r] = cand.Key;
                    break;
                }
            }
        }

        // Per-(Font, IsDrum) baseline anchors for unmeasured rows so stacked multi-SF2 configs scale each font cleanly.
        var bucketGroups = new Dictionary<(string Font, bool Drum), List<double>>();
        var fontMelGroups = new Dictionary<string, List<double>>(StringComparer.OrdinalIgnoreCase);
        var globalDrumOffsets = new List<double>();
        foreach (var p in jobs) {
            if (!p.Before.HasValue) continue;
            double off = p.Before.Value - p.Reference;
            string font = doc.FontFor(p.Row);
            var bkey = (font.ToLowerInvariant(), p.Row.Addr.Drum);
            if (!bucketGroups.TryGetValue(bkey, out var list)) bucketGroups[bkey] = list = [];
            list.Add(off);
            if (p.Row.Addr.Drum) globalDrumOffsets.Add(off);
            else if (p.Row.Addr.Bank == 0) {
                if (!fontMelGroups.TryGetValue(font, out var mlist)) fontMelGroups[font] = mlist = [];
                mlist.Add(off);
            }
        }
        var bucketAnchors = new Dictionary<(string Font, bool Drum), double>();
        foreach (var kv in bucketGroups)
            if (kv.Value.Count >= 2) bucketAnchors[kv.Key] = Acoustics.Median(kv.Value);
        var fontMelodicAnchors = new Dictionary<string, double>(StringComparer.OrdinalIgnoreCase);
        foreach (var kv in fontMelGroups)
            if (kv.Value.Count >= 2) fontMelodicAnchors[kv.Key] = Acoustics.Median(kv.Value);
        double? globalDrumAnchor = globalDrumOffsets.Count >= 2 ? Acoustics.Median(globalDrumOffsets) : null;

        double masterDelta = fitAnchor - sourceAnchor;
        var masterRows = doc.Rows.Where(r => !selected.ContainsKey(r) && !inheritedRows.ContainsKey(r) && !explicitRows.Contains(r) && r.Final != 0).ToList();
        if (masterRows.Count > 0) {
            foreach (var group in masterRows.GroupBy(r => {
                string fontKey = doc.FontFor(r).ToLowerInvariant();
                double rowSrc = bucketAnchors.TryGetValue((fontKey, r.Addr.Drum), out double b) ? b
                    : (r.Addr.Drum && globalDrumAnchor.HasValue ? globalDrumAnchor.Value
                    : (fontMelodicAnchors.TryGetValue(doc.FontFor(r), out double fm) ? fm : sourceAnchor));
                return Math.Round(fitAnchor - rowSrc, 4);
            })) {
                if (Math.Abs(group.Key) > 1e-9)
                    await CfgLevel.ScaleRows(doc, group.ToList(), group.Key, engine, ct, progress, fontCache: fontCache);
            }
        }

        string levelMode = "標準";
        double totalMasterShift = masterDelta;
        double finalAnchor = fitAnchor;
        double? mixLufs = null;
        double? effectiveTargetLufs = null;
        double bestMixPeak = double.NegativeInfinity;
        bool peakLimited = false;

        if (!preserveSourceLevel) {
            if (CfgLevel.IsFullMix(doc)) {
                effectiveTargetLufs = targetLufs ?? CfgLevel.SharedLufs;
                progress?.Report((0, 0, "基準曲で全体音量を測定"));
                var mix = await CfgLevel.MeasureMixLoudness(doc, engine, ct, fontCache);
                if (!double.IsFinite(mix.Lufs)) throw new InvalidDataException("基準曲のラウドネスを測定できません。");

                // Snapshot base amps (preserving unclamped ideal amp for boundary-clamped measured rows)
                // to eliminate cumulative integer rounding drift and clamp lock-in on downward shifts.
                var lufsRows = doc.Rows.Where(r => !explicitRows.Contains(r) && r.Final != 0).ToList();
                var baseAmps = new Dictionary<Row, double>();
                var unresolvedImplicit = new List<Row>();
                foreach (var r in lufsRows) {
                    if (r.Final is int a) {
                        var sourceRow = inheritedRows.GetValueOrDefault(r, r);
                        double baseVal = (selected.TryGetValue(sourceRow, out var pr) && pr.UnclampedAmp is double u && double.IsFinite(u))
                            ? u : a;
                        baseAmps[r] = baseVal;
                    } else {
                        unresolvedImplicit.Add(r);
                    }
                }

                // Keep best iteration snapshot so low-amp quantization oscillation never exits on a worse step.
                double bestDist = Math.Abs(effectiveTargetLufs.Value - mix.Lufs);
                double bestTotal = 0.0;
                double bestMixLufs = mix.Lufs;
                bestMixPeak = mix.PeakDb;
                var bestSnapshot = lufsRows.ToDictionary(r => r, r => r.Manual);

                double loudnessTotal = 0;
                for (int iteration = 0; iteration < 6; iteration++) {
                    double loudnessDelta = effectiveTargetLufs.Value - mix.Lufs;
                    if (Math.Abs(loudnessDelta) <= 0.03) break;
                    if (loudnessDelta > 0 && double.IsFinite(mix.PeakDb)) {
                        double headroom = -3.0 - mix.PeakDb;
                        if (loudnessDelta > headroom) {
                            loudnessDelta = Math.Max(0, headroom);
                            peakLimited = true;
                        }
                    }
                    if (Math.Abs(loudnessDelta) <= 1e-9) break;
                    if (lufsRows.Count == 0) break;

                    // Resolve any remaining implicit-amp rows once on first shift so they join baseAmps cleanly.
                    if (unresolvedImplicit.Count > 0) {
                        var unclampedOut = new Dictionary<Row, double>();
                        await CfgLevel.ScaleRows(doc, unresolvedImplicit, loudnessDelta, engine, ct, progress, unclampedOut, fontCache);
                        double invFactor = Math.Pow(10, -loudnessDelta / 20.0);
                        foreach (var r in unresolvedImplicit) {
                            if (unclampedOut.TryGetValue(r, out double rawBase) && double.IsFinite(rawBase) && rawBase > 0) {
                                baseAmps[r] = rawBase;
                            } else if (r.Manual is int resolved) {
                                baseAmps[r] = Math.Clamp(Math.Round(resolved * invFactor), 1, 800);
                            }
                        }
                        unresolvedImplicit.Clear();
                    }

                    double nextTotal = loudnessTotal + loudnessDelta;
                    double totalFactor = Math.Pow(10, nextTotal / 20.0);
                    int changedCount = 0;
                    foreach (var kv in baseAmps) {
                        int nextAmp = (int)Math.Clamp(Math.Round(kv.Value * totalFactor), 1, 800);
                        if (kv.Key.Final != nextAmp) {
                            kv.Key.Manual = nextAmp;
                            changedCount++;
                        }
                    }
                    if (changedCount == 0) break;
                    loudnessTotal = nextTotal;
                    progress?.Report((0, 0, "基準曲で全体音量を確認"));
                    mix = await CfgLevel.MeasureMixLoudness(doc, engine, ct, fontCache);
                    if (!double.IsFinite(mix.Lufs)) throw new InvalidDataException("補正後の全体音量を確認できません。");
                    double dist = Math.Abs(effectiveTargetLufs.Value - mix.Lufs);
                    if (dist < bestDist - 1e-6) {
                        bestDist = dist;
                        bestTotal = loudnessTotal;
                        bestMixLufs = mix.Lufs;
                        bestMixPeak = mix.PeakDb;
                        foreach (var r in lufsRows) bestSnapshot[r] = r.Manual;
                    }
                }
                foreach (var kv in bestSnapshot) kv.Key.Manual = kv.Value;
                mixLufs = bestMixLufs;
                totalMasterShift += bestTotal;
                finalAnchor += bestTotal;
                levelMode = "LUFS";
            } else {
                // Partial mix: if fitAnchor was pulled down to prevent per-voice clipping during FitOne,
                // apply remaining positive delta uniformly up to safe headroom (-3.0 dBFS peak across all measured jobs).
                double remainingDelta = requestedAnchor - fitAnchor;
                if (remainingDelta > 1e-9) {
                    double maxAfterPeak = jobs.Where(p => p.After.HasValue).Select(p =>
                        !p.UseKWeighted ? p.After!.Value : p.Final is int a ? p.RecordedPeaks[a] : p.BeforeReading!.PeakDb
                    ).DefaultIfEmpty(-12.0).Max();
                    double headroom = -3.0 - maxAfterPeak;
                    if (remainingDelta > headroom) {
                        remainingDelta = Math.Max(0, headroom);
                        peakLimited = true;
                    }
                    if (remainingDelta > 1e-9) {
                        var shiftRows = doc.Rows.Where(r => !explicitRows.Contains(r) && r.Final != 0).ToList();
                        await CfgLevel.ScaleRows(doc, shiftRows, remainingDelta, engine, ct, progress, fontCache: fontCache);
                        totalMasterShift += remainingDelta;
                        finalAnchor += remainingDelta;
                    }
                }
                levelMode = "dB";
            }
        }

        if (finalAnchor != fitAnchor) {
            completed = 0;
            await Pass(true, finalAnchor, verify: true);
            var proposals = new Dictionary<Row, Probe>();
            foreach (var (row, p) in selected)
                if (p.Refined.HasValue) proposals[row] = p;
            foreach (var (row, parent) in inheritedRows)
                if (proposals.TryGetValue(parent, out var p)) proposals[row] = p;

            // An entire shared probe (including inherited drums) must move or roll back together.
            var saved = proposals.Keys.ToDictionary(r => r, r => r.Manual);
            foreach (var (row, p) in proposals) row.Manual = p.Refined;
            if (proposals.Count > 0 && effectiveTargetLufs is double goal && mixLufs is double baselineLufs) {
                async Task<bool> AcceptMix() {
                    var trial = await CfgLevel.MeasureMixLoudness(doc, engine, ct, fontCache);
                    if (!AcceptTrialMix(trial.Lufs, trial.PeakDb, goal, baselineLufs, bestMixPeak)) return false;
                    mixLufs = trial.Lufs;
                    return true;
                }
                if (!await AcceptMix()) {
                    var protect = proposals.Where(kv => ReferenceMix.Uses(kv.Key.Addr)).Select(kv => kv.Value).ToHashSet();
                    foreach (var (row, p) in proposals)
                        if (protect.Contains(p)) row.Manual = saved[row];
                    if (protect.Count == 0 || !await AcceptMix())
                        foreach (var (row, manual) in saved) row.Manual = manual;
                }
            }
            foreach (var p in jobs)
                if (p.Refined is int a && p.Row.Final == a) p.After = p.Samples[a];
        }

        var rows = new List<PrecisionResult>();
        var absErrors = new List<double>();
        int clampedCount = 0;
        foreach (var r in doc.Rows) {
            selected.TryGetValue(r, out var p);
            double? rowTarget = p?.Before != null ? finalAnchor + p.Reference : null;
            if (p?.After != null && rowTarget.HasValue && double.IsFinite(p.After.Value))
                absErrors.Add(Math.Abs(p.After.Value - rowTarget.Value));
            if (r.Final is 1 or 800 && p?.Before != null && r.Final != r.Original) clampedCount++;
            string status;
            if (p != null) {
                status = p.Status != "測定済み" ? p.Status
                    : p.UseKWeighted ? "実機録音で精密調整"
                    : (!r.Addr.Drum && r.Addr.Bank > 0) ? "拡張音色を精密調整"
                    : "SC-88Pro 精密調整";
            } else if (inheritedRows.TryGetValue(r, out var srcDrum)) {
                status = $"ドラム継承 ({srcDrum.Addr.Code})";
            } else if (explicitRows.Contains(r)) {
                status = "個別設定を保持";
            } else if (r.Final == 0) {
                status = "ミュートを保持";
            } else if (r.Final != r.Original) {
                status = "全体基準に追従";
            } else {
                status = "対象外を保持";
            }
            rows.Add(new PrecisionResult(r.AddressLabel, r.Original, r.Final, p?.Before, p?.After, rowTarget, status));
        }

        int measured = rows.Count(r => r.Before.HasValue);
        if (measured == 0) throw new InvalidDataException("測定できる基準音色がありません。");
        double? medianErr = absErrors.Count > 0 ? Acoustics.Median(absErrors) : null;
        double? maxErr = absErrors.Count > 0 ? absErrors.Max() : null;

        if (applyToSource) {
            for (int i = 0; i < source.Rows.Count; i++) {
                var dst = source.Rows[i];
                var srcRow = doc.Rows[i];
                var res = rows[i];
                selected.TryGetValue(srcRow, out var p);
                if (p?.BeforeReading != null) dst.Input = p.BeforeReading;
                dst.Proposed = srcRow.Final;
                if (!explicitRows.Contains(srcRow)) {
                    dst.Manual = null;
                    dst.KeepOriginal = false;
                }
                dst.TargetDb = res.Target;
                dst.AfterPeakDb = res.After;
                dst.AfterIsKWeighted = p?.UseKWeighted ?? false;
                dst.Basis = res.Status;
                dst.Detail = res.Status;
            }
        }

        if (output != null) {
            progress?.Report((0, 0, "CFG の割り当てを確認"));
            string dir = Path.GetDirectoryName(Path.GetFullPath(output))!;
            Directory.CreateDirectory(dir);
            string temp = Path.Combine(dir, ".precision-" + Guid.NewGuid().ToString("N") + ".cfg");
            try {
                doc.Save(temp);
                var reread = doc.Reimport(temp);
                if (reread.Rows.Count != doc.Rows.Count || !reread.Rows.Zip(doc.Rows).All(pair =>
                    pair.First.Addr == pair.Second.Addr &&
                    pair.First.Preset.Bank == pair.Second.Preset.Bank && pair.First.Preset.Program == pair.Second.Preset.Program &&
                    pair.First.Original == pair.Second.Final && pair.First.SourceKey == pair.Second.SourceKey &&
                    pair.First.Options.Trim() == pair.Second.Options.Trim() &&
                    string.Equals(reread.FontFor(pair.First), doc.FontFor(pair.Second), StringComparison.OrdinalIgnoreCase)))
                    throw new InvalidDataException("書き出した割当の検算に失敗しました。");
                ct.ThrowIfCancellationRequested();
                if (source.Template != null && string.Equals(Path.GetFullPath(output), Path.GetFullPath(source.Template), StringComparison.OrdinalIgnoreCase) &&
                    File.Exists(output) && Cfg.ReadText(output).Text != (source.OriginalText ?? string.Join(source.Newline, source.Lines!)))
                    throw new IOException("元のCFGが測定中に変更されました。開き直してください。");
                if (allowReplace && File.Exists(output))
                    File.Replace(temp, output, output + "." + DateTime.Now.ToString("yyyyMMdd-HHmmss-fffffff") + ".bak");
                else
                    File.Move(temp, output);
            } finally {
                try { if (File.Exists(temp)) File.Delete(temp); } catch { }
            }
        }

        string refSource = recordedUsed > 0
            ? (recording!.Source + (measured > recordedUsed ? (perceptual ? " + vol8p.csv (聴感)" : " + vol8p.csv") : ""))
            : (perceptual ? "vol8p.csv (聴感ラウドネス)" : "vol8p.csv");

        return new PrecisionReport(engine, finalAnchor, sourceAnchor, levelMode, totalMasterShift, mixLufs, measured,
            rows.Count(r => r.Original != r.Final), rows.Count - measured, peakLimited, rows,
            inheritedRows.Count, medianErr, maxErr, clampedCount, effectiveTargetLufs, refSource);
    }

    internal static bool AcceptTrialMix(double trialLufs, double trialPeakDb, double goalLufs,
        double baselineLufs, double baselinePeakDb) {
        return double.IsFinite(trialLufs) && double.IsFinite(trialPeakDb)
            && Math.Abs(trialLufs - goalLufs) <= Math.Abs(baselineLufs - goalLufs) + 1e-6
            && trialPeakDb <= Math.Max(-3.0, baselinePeakDb) + 1e-6;
    }
}
