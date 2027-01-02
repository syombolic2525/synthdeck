using System.IO;

namespace CfgStudio;

sealed record AnchorInfo(double Anchor, double MaxPeakDb, int Measured);
sealed record LevelReport(string Renderer, string Metric, double SourceAnchor, double TargetAnchor, double AppliedShift,
    int Measured, int Shifted, int Held, bool PeakLimited);

static class CfgLevel {
    public const double SharedAnchorDb = -9.516;
    public const double SharedLufs = -23.68; // Target for the built-in reference mix.
    public const double MinLevelShiftDb = -60.0;
    public const double MaxLevelShiftDb = 24.0;

    public static double SanitizeLevelShift(double value) =>
        double.IsFinite(value) && value >= MinLevelShiftDb && value <= MaxLevelShiftDb ? value : 0.0;

    public static double ValidateLevelShift(double value) {
        if (!double.IsFinite(value) || value < MinLevelShiftDb || value > MaxLevelShiftDb)
            throw new ArgumentException($"基準音量は {MinLevelShiftDb:0.#}〜+{MaxLevelShiftDb:0.#} dB の範囲で指定してください。", nameof(value));
        return value;
    }

    public static double TargetAnchorDb(double shiftDb) => SharedAnchorDb + ValidateLevelShift(shiftDb);
    public static double TargetLufs(double shiftDb) => SharedLufs + ValidateLevelShift(shiftDb);

    sealed record Key(string Font, string Mapping, int Note, int TargetBank, int TargetNumber);
    sealed record Probe(Row Row, List<Hit> Phrase, double Reference, int? Amp);
    sealed record ImplicitKey(string Font, string Mapping, bool Drum, int Number);

    internal static Dictionary<(int, int), double> LoadTable(string engine, string? tablePath = null) {
        var balance = new Balance(engine, tablePath);
        if (balance.TableError != null) throw new InvalidDataException(balance.TableError);
        return balance.Table;
    }

    internal static string? ResolveNativePath(string engine, string? explicitNativePath = null) {
        if (!string.IsNullOrWhiteSpace(explicitNativePath) && File.Exists(explicitNativePath))
            return Path.GetFullPath(explicitNativePath);
        if (string.IsNullOrWhiteSpace(engine) || !File.Exists(engine)) return null;
        string dir = Path.GetDirectoryName(Path.GetFullPath(engine))!;
        foreach (string name in new[] { "Sc88pro.imd", "SC88Pro-native-addresses.csv" }) {
            string p = Path.Combine(dir, name);
            if (File.Exists(p)) return p;
        }
        return null;
    }

    // Supports both Sc88pro.imd ([1To8]..[121To128] melodic sections) and CSV (bank,program) matching Android.
    internal static HashSet<(int, int)> LoadNative(string engine, string? explicitNativePath = null) {
        var addresses = new HashSet<(int, int)>();
        string? path = ResolveNativePath(engine, explicitNativePath);
        if (path == null) return addresses;
        if (path.EndsWith(".csv", StringComparison.OrdinalIgnoreCase)) {
            foreach (string raw in File.ReadLines(path, System.Text.Encoding.UTF8)) {
                string line = raw.Trim().TrimStart('\uFEFF');
                if (line.Length == 0 || line.StartsWith('#')) continue;
                var parts = line.Split(',');
                if (parts.Length >= 2 &&
                    int.TryParse(parts[0].Trim(), out int bank) && bank is > 0 and < 128 &&
                    int.TryParse(parts[1].Trim(), out int program) && program is >= 0 and < 128)
                    addresses.Add((bank, program));
            }
            if (addresses.Count == 0)
                throw new InvalidDataException("拡張音色 CSV からアドレスを読み取れません。bank,program 形式を確認してください。");
            return addresses;
        }
        var sections = Enumerable.Range(0, 16).Select(n => $"[{8*n+1}To{8*n+8}]")
            .ToHashSet(StringComparer.OrdinalIgnoreCase);
        bool melodic = false;
        foreach (string raw in File.ReadLines(path, System.Text.Encoding.ASCII)) {
            string line = raw.Trim();
            if (line.StartsWith('[')) {
                melodic = sections.Contains(line);
                continue;
            }
            if (!melodic) continue;
            int eq = line.IndexOf('=');
            if (eq < 1 || !int.TryParse(line.AsSpan(0, eq), out _)) continue;
            var fields = line[(eq + 1)..].Split(',', 5);
            if (fields.Length == 5 && fields[0] == "N" && fields[2] == "0" &&
                int.TryParse(fields[1], out int bank) && bank is > 0 and < 128 &&
                int.TryParse(fields[3], out int program) && program is >= 0 and < 128)
                addresses.Add((bank, program));
        }
        if (addresses.Count == 0)
            throw new InvalidDataException("Sc88pro.imd から拡張音色を読み取れません。形式を確認するか、ファイルを外してください。");
        return addresses;
    }

    public static bool IsFullMix(Cfg doc) {
        int melodic = doc.Rows.Where(r => !r.Addr.Drum && r.Addr.Bank == 0 && r.Final != 0)
            .Select(r => r.Addr.Number).Distinct().Count();
        int drums = doc.Rows.Where(r => r.Addr.Drum && r.Addr.Bank == 0 && r.Final != 0 &&
            r.Addr.Number is >= 35 and <= 81).Select(r => r.Addr.Number).Distinct().Count();
        return melodic >= 120 && drums >= 35;
    }

    public static async Task<(double Lufs, double PeakDb)> MeasureMixLoudness(Cfg doc, string engine,
        CancellationToken ct = default, FontStageCache? fontCache = null) {
        string dir = Path.Combine(Path.GetTempPath(), "SynthDeckCfgStudio");
        Directory.CreateDirectory(dir);
        string midi = Path.Combine(dir, "level-reference-" + Guid.NewGuid().ToString("N") + ".mid");
        try {
            ReferenceMix.WriteMidi(midi);
            using var session = new RenderSession(engine, fontCache);
            return await session.RenderMix(doc, midi, ct);
        } finally {
            try { File.Delete(midi); } catch { }
        }
    }

    public static async Task<AnchorInfo> Measure(Cfg doc, string engine, CancellationToken ct = default,
        IProgress<(int Done, int Total, string Phase)>? progress = null, Func<Row, int?>? ampOf = null,
        string? tablePath = null, string? nativePath = null, FontStageCache? fontCache = null) {
        ampOf ??= r => r.Final;
        var table = LoadTable(engine, tablePath);
        var native = LoadNative(engine, nativePath);
        var unique = new Dictionary<Key, Probe>();
        foreach (var row in doc.Rows) {
            int? bank = PrecisionFit.ReferenceBank(row, native);
            if (bank == null || !table.TryGetValue((bank.Value, row.Addr.Number), out double inverse) || !double.IsFinite(inverse) || inverse <= 0 || inverse >= 100.0) continue;
            int? amp = ampOf(row);
            if (amp == 0) continue;
            var key = new Key(doc.FontFor(row), row.Mapping("", amp), row.Addr.Number, bank.Value, row.Addr.Number);
            if (!unique.ContainsKey(key))
                unique[key] = new Probe(row, Acoustics.Phrase(row), -20 * Math.Log10(inverse), amp);
        }

        var values = unique.Values.ToArray();
        var primary = values.Where(p => !p.Row.Addr.Drum && p.Row.Addr.Bank == 0).ToArray();
        if (primary.Length < 2) {
            var melodic = values.Where(p => !p.Row.Addr.Drum).ToArray();
            if (melodic.Length > 0) primary = melodic;
            else primary = values.Where(p => p.Row.Addr.Drum).ToArray();
        }
        if (primary.Length == 0) throw new InvalidDataException("SC-88Pro参照で測定できる音色がありません。");

        var offsets = new double?[primary.Length];
        var peaks = new double?[primary.Length];
        int completed = 0;
        int workers = Math.Min(Math.Clamp(Environment.ProcessorCount, 1, 12), primary.Length);
        await Task.WhenAll(Enumerable.Range(0, workers).Select(async worker => {
            using var session = new RenderSession(engine, fontCache);
            for (int i = worker; i < primary.Length; i += workers) {
                ct.ThrowIfCancellationRequested();
                var probe = primary[i];
                try {
                    if (probe.Phrase.Count == 0) throw new InvalidDataException("発音鍵域なし");
                    var result = await session.Render(doc.FontFor(probe.Row), probe.Row, probe.Amp, probe.Phrase, false, ct, requireAllBands: false);
                    var reading = result.Reading ?? throw new InvalidDataException("測定結果がありません");
                    offsets[i] = reading.PeakDb - probe.Reference;
                    peaks[i] = reading.PeakDb;
                } catch (InvalidDataException) {
                } catch (IOException ex) when (ex.Message.StartsWith("TiMidity++:", StringComparison.Ordinal)) {
                }
                progress?.Report((Interlocked.Increment(ref completed), primary.Length, "全体音量の基準を測定"));
            }
        }));

        var finite = offsets.OfType<double>().Where(double.IsFinite).ToArray();
        if (finite.Length == 0) throw new InvalidDataException("全体音量の基準を測定できません。");
        var finitePeaks = peaks.OfType<double>().Where(double.IsFinite).ToArray();
        return new AnchorInfo(Acoustics.Median(finite), finitePeaks.Length > 0 ? finitePeaks.Max() : double.NaN,
            finite.Length);
    }

    public static async Task<LevelReport> Align(Cfg source, string engine, string output,
        IProgress<(int Done, int Total, string Phase)>? progress, CancellationToken ct,
        double targetAnchor = SharedAnchorDb, double? targetLufs = null,
        string? tablePath = null, string? nativePath = null) {
        if (!Path.GetExtension(output).Equals(".cfg", StringComparison.OrdinalIgnoreCase))
            throw new IOException("書き出し先には .cfg を指定してください。");
        if (!double.IsFinite(targetAnchor)) throw new ArgumentException("目標音量が不正です。", nameof(targetAnchor));
        if (targetLufs.HasValue && !double.IsFinite(targetLufs.Value))
            throw new ArgumentException("目標ラウドネスが不正です。", nameof(targetLufs));

        var doc = source.CloneFresh();
        if (doc.Rows.Count != source.Rows.Count)
            throw new IOException("入力CFGが変更されています。開き直してください。");
        var lockedRows = new HashSet<Row>();
        for (int i = 0; i < doc.Rows.Count; i++) {
            var current = doc.Rows[i];
            var edited = source.Rows[i];
            if (current.Addr != edited.Addr || current.Preset.Bank != edited.Preset.Bank ||
                current.Preset.Program != edited.Preset.Program || current.SourceKey != edited.SourceKey ||
                current.Options.Trim() != edited.Options.Trim() ||
                !string.Equals(doc.FontFor(current), source.FontFor(edited), StringComparison.OrdinalIgnoreCase))
                throw new IOException("入力CFGが変更されています。開き直してください。");
            current.KeepOriginal = edited.KeepOriginal;
            current.Manual = edited.KeepOriginal ? null : edited.Final;
            if (edited.KeepOriginal) lockedRows.Add(current);
            current.Input = edited.Input;
            current.At100 = edited.At100;
        }
        var scalableRows = doc.Rows.Where(r => !lockedRows.Contains(r)).ToList();

        var initialFinal = doc.Rows.Select(r => r.Final).ToArray();
        bool fullMix = IsFullMix(doc);
        using var fontCache = new FontStageCache();
        double sourceLevel, targetLevel, applied;
        int measured, shifted, held = 0;
        bool peakLimited = false;
        string metric;
        if (fullMix) {
            var mix = await MeasureMixLoudness(doc, engine, ct, fontCache);
            if (!double.IsFinite(mix.Lufs))
                throw new InvalidDataException("基準曲のラウドネスを測定できません。");
            sourceLevel = mix.Lufs;
            targetLevel = targetLufs ?? SharedLufs;
            measured = doc.Rows.Count(r => r.Final != 0);
            metric = "LUFS";
            var activeRows = scalableRows.Where(r => r.Final != 0).ToList();
            var baseAmps = new Dictionary<Row, double>();
            var unresolvedImplicit = new List<Row>();
            foreach (var r in activeRows) {
                if (r.Final is int a) baseAmps[r] = a;
                else unresolvedImplicit.Add(r);
            }
            double bestDist = Math.Abs(targetLevel - mix.Lufs);
            double bestTotal = 0.0;
            var bestSnapshot = activeRows.ToDictionary(r => r, r => r.Manual);
            double totalDelta = 0;
            for (int iteration = 0; iteration < 6; iteration++) {
                double step = targetLevel - mix.Lufs;
                if (Math.Abs(step) <= 0.03) break;
                if (step > 0 && double.IsFinite(mix.PeakDb)) {
                    double headroom = -3 - mix.PeakDb;
                    if (step > headroom) {
                        step = Math.Max(0, headroom);
                        peakLimited = true;
                    }
                }
                if (Math.Abs(step) <= 1e-9) break;
                if (activeRows.Count == 0) break;
                if (unresolvedImplicit.Count > 0) {
                    var unclampedOut = new Dictionary<Row, double>();
                    var result = await ScaleRows(doc, unresolvedImplicit, step, engine, ct, progress, unclampedOut, fontCache);
                    held = Math.Max(held, result.Held);
                    double invFactor = Math.Pow(10, -step / 20.0);
                    foreach (var r in unresolvedImplicit) {
                        if (unclampedOut.TryGetValue(r, out double rawBase) && double.IsFinite(rawBase) && rawBase > 0)
                            baseAmps[r] = rawBase;
                        else if (r.Manual is int resolved)
                            baseAmps[r] = Math.Clamp(Math.Round(resolved * invFactor), 1, 800);
                    }
                    unresolvedImplicit.Clear();
                }
                double nextTotal = totalDelta + step;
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
                totalDelta = nextTotal;
                mix = await MeasureMixLoudness(doc, engine, ct, fontCache);
                if (!double.IsFinite(mix.Lufs))
                    throw new InvalidDataException("基準曲のラウドネスを測定できません。");
                double dist = Math.Abs(targetLevel - mix.Lufs);
                if (dist < bestDist - 1e-6) {
                    bestDist = dist;
                    bestTotal = totalDelta;
                    foreach (var r in activeRows) bestSnapshot[r] = r.Manual;
                }
            }
            foreach (var kv in bestSnapshot) kv.Key.Manual = kv.Value;
            applied = bestTotal;
            shifted = doc.Rows.Where((r, i) => r.Final != initialFinal[i]).Count();
        } else {
            var measurement = await Measure(doc, engine, ct, progress, r => r.Final, tablePath, nativePath, fontCache);
            sourceLevel = measurement.Anchor;
            targetLevel = targetAnchor;
            applied = targetLevel - sourceLevel;
            measured = measurement.Measured;
            metric = "dB";
            if (applied > 0 && double.IsFinite(measurement.MaxPeakDb)) {
                double headroom = -3 - measurement.MaxPeakDb;
                if (applied > headroom) {
                    applied = Math.Max(0, headroom);
                    peakLimited = true;
                }
            }
            var result = Math.Abs(applied) < 1e-9
                ? (Shifted: 0, Held: 0)
                : await ScaleRows(doc, scalableRows, applied, engine, ct, progress, fontCache: fontCache);
            shifted = result.Shifted;
            held = result.Held;
        }

        var expected = doc.Rows.Select(r => r.Final).ToArray();
        string dir = Path.GetDirectoryName(Path.GetFullPath(output))!;
        Directory.CreateDirectory(dir);
        string temp = Path.Combine(dir, ".level-" + Guid.NewGuid().ToString("N") + ".cfg");
        try {
            doc.Save(temp);
            var reread = doc.Reimport(temp);
            if (reread.Rows.Count != doc.Rows.Count)
                throw new InvalidDataException("書き出した割当の検算に失敗しました。");
            for (int i = 0; i < doc.Rows.Count; i++) {
                var before = doc.Rows[i];
                var after = reread.Rows[i];
                if (after.Addr != before.Addr || after.Preset.Bank != before.Preset.Bank ||
                    after.Preset.Program != before.Preset.Program || after.SourceKey != before.SourceKey ||
                    after.Options.Trim() != before.Options.Trim() || after.Original != expected[i] ||
                    !string.Equals(reread.FontFor(after), doc.FontFor(before), StringComparison.OrdinalIgnoreCase))
                    throw new InvalidDataException("書き出した割当の検算に失敗しました。");
            }
            ct.ThrowIfCancellationRequested();
            if (source.Template != null &&
                string.Equals(Path.GetFullPath(output), Path.GetFullPath(source.Template), StringComparison.OrdinalIgnoreCase) &&
                File.Exists(output) &&
                Cfg.ReadText(output).Text != (source.OriginalText ?? string.Join(source.Newline, source.Lines!)))
                throw new IOException("元のCFGが測定中に変更されました。開き直してください。");
            if (File.Exists(output))
                File.Replace(temp, output, output + "." + DateTime.Now.ToString("yyyyMMdd-HHmmss-fffffff") + ".bak");
            else
                File.Move(temp, output);
        } finally {
            File.Delete(temp);
        }
        return new LevelReport(engine, metric, sourceLevel, targetLevel, applied, measured,
            shifted, held, peakLimited);
    }

    internal static async Task<(int Shifted, int Held)> ScaleRows(Cfg doc, IReadOnlyList<Row> rows,
        double delta, string engine, CancellationToken ct,
        IProgress<(int Done, int Total, string Phase)>? progress = null,
        Dictionary<Row, double>? unclampedBaseOut = null,
        FontStageCache? fontCache = null) {
        if (rows.Count == 0 || !double.IsFinite(delta) || Math.Abs(delta) < 1e-9) return (0, 0);
        double factor = Math.Pow(10, delta / 20);
        int shifted = 0, held = 0;
        var pending = new Dictionary<ImplicitKey, List<Row>>();
        var samples = new Dictionary<ImplicitKey, Row>();

        foreach (var row in rows) {
            int? amp = row.Final;
            if (amp == 0) continue;
            if (amp is int current) {
                unclampedBaseOut?.TryAdd(row, current);
                int next = (int)Math.Clamp(Math.Round(current * factor), 1, 800);
                if (next != current) {
                    row.Manual = next;
                    shifted++;
                }
            } else if (row.Original == 0) {
                continue;
            } else if (row.Input is { } input && row.At100 is { } at100) {
                double baseline = 100 * Math.Pow(10, (input.Level - at100.Level) / 20);
                if (double.IsFinite(baseline) && baseline > 0) {
                    unclampedBaseOut?.TryAdd(row, baseline);
                    row.Manual = (int)Math.Clamp(Math.Round(baseline * factor), 1, 800);
                    shifted++;
                } else {
                    held++;
                }
            } else {
                var key = new ImplicitKey(doc.FontFor(row), row.Mapping("", null), row.Addr.Drum, row.Addr.Number);
                if (!pending.TryGetValue(key, out var list)) {
                    pending[key] = list = [];
                    samples[key] = row;
                }
                list.Add(row);
            }
        }

        var work = pending.ToArray();
        if (work.Length > 0) {
            int completed = 0;
            int workers = Math.Min(Math.Clamp(Environment.ProcessorCount, 1, 12), work.Length);
            var results = await Task.WhenAll(Enumerable.Range(0, workers).Select(async worker => {
                using var session = new RenderSession(engine, fontCache);
                int localShifted = 0, localHeld = 0;
                var localBases = unclampedBaseOut != null ? new List<(Row Row, double Base)>() : null;
                for (int i = worker; i < work.Length; i += workers) {
                    ct.ThrowIfCancellationRequested();
                    var entry = work[i];
                    var sample = samples[entry.Key];
                    try {
                        var phrase = Acoustics.Phrase(sample);
                        if (phrase.Count == 0) throw new InvalidDataException("発音鍵域なし");
                        string font = doc.FontFor(sample);
                        var original = await session.Render(font, sample, null, phrase, false, ct, requireAllBands: false);
                        var at100 = await session.Render(font, sample, 100, phrase, false, ct, requireAllBands: false);
                        if (original.Reading == null || at100.Reading == null)
                            throw new InvalidDataException("音量を測定できません");
                        double baseline = 100 * Math.Pow(10, (original.Reading.Level - at100.Reading.Level) / 20);
                        if (!double.IsFinite(baseline) || baseline <= 0)
                            throw new InvalidDataException("音量を測定できません");
                        int next = (int)Math.Clamp(Math.Round(baseline * factor), 1, 800);
                        foreach (var row in entry.Value) {
                            row.Manual = next;
                            localBases?.Add((row, baseline));
                        }
                        localShifted += entry.Value.Count;
                    } catch (InvalidDataException) {
                        localHeld += entry.Value.Count;
                    } catch (IOException ex) when (ex.Message.StartsWith("TiMidity++:", StringComparison.Ordinal)) {
                        localHeld += entry.Value.Count;
                    }
                    progress?.Report((Interlocked.Increment(ref completed), work.Length, "全体音量を調整"));
                }
                return (Shifted: localShifted, Held: localHeld, Bases: localBases);
            }));
            foreach (var result in results) {
                shifted += result.Shifted;
                held += result.Held;
                if (unclampedBaseOut != null && result.Bases != null) {
                    foreach (var (row, b) in result.Bases) unclampedBaseOut[row] = b;
                }
            }
        }
        return (shifted, held);
    }
}
