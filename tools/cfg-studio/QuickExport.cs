using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using Microsoft.Win32;

namespace CfgStudio;

sealed class QueuedFile(string path) : INotifyPropertyChanged {
    static readonly Brush NeutralBrush = new SolidColorBrush(Color.FromRgb(148, 163, 184));
    static readonly Brush SuccessBrush = new SolidColorBrush(Color.FromRgb(52, 211, 153));
    static readonly Brush ErrorBrush = new SolidColorBrush(Color.FromRgb(251, 191, 36));
    static readonly Brush AccentBg = new SolidColorBrush(Color.FromRgb(18, 53, 45));
    static readonly Brush AccentFg = new SolidColorBrush(Color.FromRgb(45, 212, 191));
    static readonly Brush MutedBg = new SolidColorBrush(Color.FromRgb(30, 41, 59));
    static readonly Brush MutedFg = new SolidColorBrush(Color.FromRgb(203, 213, 225));

    string detail = Path.GetDirectoryName(path) ?? "";
    string? output;
    bool error;
    string badgeText = "";
    bool highlightBadge;
    bool showReorder;

    public string Source { get; } = Path.GetFullPath(path);
    public string Name => Path.GetFileName(Source);
    public bool IsSf2 => Source.EndsWith(".sf2", StringComparison.OrdinalIgnoreCase);

    public string Detail {
        get => detail;
        set { detail = value; Notify(nameof(Detail)); }
    }
    public string? Output {
        get => output;
        set { output = value; Notify(nameof(Output)); Notify(nameof(OutputVisibility)); Notify(nameof(DetailBrush)); }
    }
    public bool Failed {
        get => error;
        set { error = value; Notify(nameof(Failed)); Notify(nameof(DetailBrush)); }
    }
    public string BadgeText {
        get => badgeText;
        set { badgeText = value; Notify(nameof(BadgeText)); Notify(nameof(BadgeVisibility)); }
    }
    public bool HighlightBadge {
        get => highlightBadge;
        set { highlightBadge = value; Notify(nameof(BadgeBg)); Notify(nameof(BadgeFg)); }
    }
    public bool ShowReorder {
        get => showReorder;
        set { showReorder = value; Notify(nameof(ReorderVisibility)); }
    }

    public Visibility OutputVisibility => Output != null ? Visibility.Visible : Visibility.Collapsed;
    public Visibility BadgeVisibility => string.IsNullOrEmpty(BadgeText) ? Visibility.Collapsed : Visibility.Visible;
    public Visibility ReorderVisibility => showReorder ? Visibility.Visible : Visibility.Collapsed;
    public Brush DetailBrush => Failed ? ErrorBrush : Output != null ? SuccessBrush : NeutralBrush;
    public Brush BadgeBg => HighlightBadge ? AccentBg : MutedBg;
    public Brush BadgeFg => HighlightBadge ? AccentFg : MutedFg;

    public event PropertyChangedEventHandler? PropertyChanged;
    void Notify(string name) => PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
}

public partial class MainWindow {
    readonly ObservableCollection<QueuedFile> queue = [];
    string? lastSavedOutputPath;
    Cfg? lastExportedDoc;
    PrecisionReport? lastExportedReport;

    bool IsCombineMode => queue.Count >= 2 && ModeCombineRadio.IsChecked == true;

    static string NextOutput(string source) {
        string dir = Path.GetDirectoryName(source)!;
        string stem = Path.GetFileNameWithoutExtension(source);
        string first = Path.Combine(dir, stem + "_SC88Pro.cfg");
        if (!File.Exists(first)) return first;
        for (int n = 2; n < 1000; n++) {
            string candidate = Path.Combine(dir, $"{stem}_SC88Pro ({n}).cfg");
            if (!File.Exists(candidate)) return candidate;
        }
        throw new IOException("保存先のファイル名を決められません。");
    }

    static string CombinedSuffix(IReadOnlyList<QueuedFile> items) =>
        items.All(f => f.IsSf2) ? $"{items.Count}fonts" : $"{items.Count}sources";

    static string CombinedOutputName(IReadOnlyList<QueuedFile> items) {
        string stem = Path.GetFileNameWithoutExtension(items[0].Source);
        return $"{stem}_SC88Pro_{CombinedSuffix(items)}.cfg";
    }

    static string NextCombinedOutput(IReadOnlyList<QueuedFile> items) {
        string dir = Path.GetDirectoryName(items[0].Source)!;
        string stem = Path.GetFileNameWithoutExtension(items[0].Source);
        string suffix = CombinedSuffix(items);
        string first = Path.Combine(dir, $"{stem}_SC88Pro_{suffix}.cfg");
        if (!File.Exists(first)) return first;
        for (int n = 2; n < 1000; n++) {
            string candidate = Path.Combine(dir, $"{stem}_SC88Pro_{suffix} ({n}).cfg");
            if (!File.Exists(candidate)) return candidate;
        }
        throw new IOException("保存先のファイル名を決められません。");
    }

    void SwitchPage(object s, RoutedEventArgs e) {
        if (!ready) return;
        bool quick = QuickTab.IsChecked == true;
        QuickPage.Visibility = quick ? Visibility.Visible : Visibility.Collapsed;
        EditPage.Visibility = quick ? Visibility.Collapsed : Visibility.Visible;
        Refresh();
    }

    void WindowDragOver(object s, DragEventArgs e) {
        if (work != null || !e.Data.GetDataPresent(DataFormats.FileDrop)) {
            e.Effects = DragDropEffects.None;
            e.Handled = true;
            return;
        }
        e.Effects = DragDropEffects.Copy;
        if (DropBorder != null) DropBorder.BorderBrush = new SolidColorBrush(Color.FromRgb(45, 212, 191));
        e.Handled = true;
    }

    void WindowDragLeave(object s, DragEventArgs e) {
        if (DropBorder != null) DropBorder.BorderBrush = new SolidColorBrush(Color.FromRgb(51, 65, 85));
    }

    void DropFile(object s, DragEventArgs e) {
        if (DropBorder != null) DropBorder.BorderBrush = new SolidColorBrush(Color.FromRgb(51, 65, 85));
        if (work != null || e.Data.GetData(DataFormats.FileDrop) is not string[] dropped || dropped.Length == 0) return;

        // Expand any dropped directories into their .sf2 / .cfg files.
        var files = new List<string>();
        foreach (string raw in dropped) {
            if (Directory.Exists(raw)) {
                files.AddRange(Directory.EnumerateFiles(raw, "*.*", SearchOption.TopDirectoryOnly)
                    .Where(f => {
                        string e = Path.GetExtension(f);
                        return e.Equals(".sf2", StringComparison.OrdinalIgnoreCase) || e.Equals(".cfg", StringComparison.OrdinalIgnoreCase);
                    })
                    .OrderBy(x => x, StringComparer.OrdinalIgnoreCase));
            } else if (File.Exists(raw)) {
                files.Add(raw);
            }
        }
        if (files.Count == 0) { Notify("フォルダー内に SF2 / CFG ファイルが見つかりませんでした。"); return; }

        if (EditTab.IsChecked == true) {
            if (files.Count > 1) {
                QuickTab.IsChecked = true;
                AddFiles(files);
                return;
            }
            string ext = Path.GetExtension(files[0]);
            if (ext.Equals(".mid", StringComparison.OrdinalIgnoreCase) || ext.Equals(".midi", StringComparison.OrdinalIgnoreCase)
                || ext.Equals(".kar", StringComparison.OrdinalIgnoreCase)) {
                SetAuditionSong(files[0]);
                return;
            }
            LoadFile(files[0]);
            return;
        }
        AddFiles(files);
    }

    void AddFiles(IEnumerable<string> paths) {
        int added = 0, skippedSf3 = 0, skippedOther = 0;
        foreach (string raw in paths) {
            if (!File.Exists(raw)) continue;
            string full = Path.GetFullPath(raw);
            string ext = Path.GetExtension(full);
            if (ext.Equals(".sf3", StringComparison.OrdinalIgnoreCase)) { skippedSf3++; continue; }
            if (!ext.Equals(".sf2", StringComparison.OrdinalIgnoreCase) && !ext.Equals(".cfg", StringComparison.OrdinalIgnoreCase)) { skippedOther++; continue; }
            if (queue.Any(x => x.Source.Equals(full, StringComparison.OrdinalIgnoreCase))) continue;
            queue.Add(new QueuedFile(full));
            prefs.Last = full;
            added++;
        }
        if (added > 0) {
            try { prefs.Save(); } catch (IOException) { }
            if (queue.Count >= 2) {
                ModeCombineRadio.IsChecked = prefs.CombineMultiple;
                ModeBatchRadio.IsChecked = !prefs.CombineMultiple;
            }
            InvalidateQueueOutputs();
            Notify(skippedSf3 > 0
                ? $"{added} 件を追加しました（SF3 {skippedSf3} 件は非対応のため除外 — SF2 に変換してご利用ください）。"
                : skippedOther > 0
                    ? $"{added} 件を追加しました（SF2 / CFG 以外の {skippedOther} 件を除外）。"
                    : queue.Count >= 2 && IsCombineMode
                        ? $"{queue.Count} 件の音源を重ね合わせ統合モードで準備しました。"
                        : $"{added} 件を追加しました。");
        } else if (skippedSf3 > 0) {
            Notify("SF3 は TiMidity++ 測定エンジン非対応です。Polyphone 等で SF2 に変換してから追加してください。");
        } else if (skippedOther > 0) {
            Notify("SF2 または CFG ファイルを選んでください。");
        }
        RefreshQuick();
    }

    void InvalidateQueueOutputs() {
        foreach (var item in queue) {
            item.Output = null;
            item.Failed = false;
            item.Detail = Path.GetDirectoryName(item.Source) ?? "";
        }
        QuickResultCard.Visibility = Visibility.Collapsed;
    }

    void MultiModeChanged(object s, RoutedEventArgs e) {
        if (!ready) return;
        if (queue.Count >= 2) {
            prefs.CombineMultiple = ModeCombineRadio.IsChecked == true;
            try { prefs.Save(); } catch (IOException) { }
        }
        InvalidateQueueOutputs();
        RefreshQuick();
    }

    void QuickAdd(object s, RoutedEventArgs e) {
        var dlg = new OpenFileDialog {
            Title = "SC-88Pro に揃える SF2 / CFG を選ぶ（複数可）",
            Filter = Filter,
            Multiselect = true,
            CheckFileExists = true
        };
        if (Path.GetDirectoryName(prefs.Last) is string dir && Directory.Exists(dir)) dlg.InitialDirectory = dir;
        if (dlg.ShowDialog(this) == true) AddFiles(dlg.FileNames);
    }

    void QuickAddLast(object s, RoutedEventArgs e) {
        if (File.Exists(prefs.Last)) AddFiles([prefs.Last]);
    }

    void QuickRemove(object s, RoutedEventArgs e) {
        if (work != null || s is not FrameworkElement { Tag: QueuedFile item }) return;
        queue.Remove(item);
        InvalidateQueueOutputs();
        RefreshQuick();
    }

    void QuickMoveUp(object s, RoutedEventArgs e) {
        if (work != null || s is not FrameworkElement { Tag: QueuedFile item }) return;
        int idx = queue.IndexOf(item);
        if (idx <= 0) return;
        queue.Move(idx, idx - 1);
        InvalidateQueueOutputs();
        RefreshQuick();
    }

    void QuickMoveDown(object s, RoutedEventArgs e) {
        if (work != null || s is not FrameworkElement { Tag: QueuedFile item }) return;
        int idx = queue.IndexOf(item);
        if (idx < 0 || idx >= queue.Count - 1) return;
        queue.Move(idx, idx + 1);
        InvalidateQueueOutputs();
        RefreshQuick();
    }

    void QuickClear(object s, RoutedEventArgs e) {
        if (work != null) return;
        queue.Clear();
        QuickResultCard.Visibility = Visibility.Collapsed;
        RefreshQuick();
    }

    void QuickOpen(object s, RoutedEventArgs e) {
        if (s is FrameworkElement { Tag: QueuedFile { Output: string path } } && File.Exists(path))
            Process.Start(new ProcessStartInfo("explorer.exe", $"/select,\"{path}\"") { UseShellExecute = true });
    }

    void OpenLastOutputFolder(object s, RoutedEventArgs e) {
        if (lastSavedOutputPath != null && File.Exists(lastSavedOutputPath))
            Process.Start(new ProcessStartInfo("explorer.exe", $"/select,\"{lastSavedOutputPath}\"") { UseShellExecute = true });
    }

    void RefreshQuick() {
        bool idle = work == null;
        bool hasEngine = File.Exists(prefs.Engine);
        bool hasTable = balance.Table.Count > 0;
        bool engineReady = hasEngine && hasTable;

        // Warning banner
        EngineWarning.Visibility = engineReady ? Visibility.Collapsed : Visibility.Visible;
        if (!hasEngine) EngineWarningText.Text = "測定用の timidity.exe が未設定です。「初期設定を開く」から選んでください。";
        else if (!hasTable) EngineWarningText.Text = balance.TableError ?? "SC-88Pro 音量表（data030403.zip / vol8p.csv）が未設定です。";

        // Drop area vs file list
        bool any = queue.Count > 0;
        DropArea.Visibility = any ? Visibility.Collapsed : Visibility.Visible;
        FilePanel.Visibility = any ? Visibility.Visible : Visibility.Collapsed;
        FilePanel.IsEnabled = idle;

        bool canCombine = queue.Count >= 2;
        MultiModeBar.Visibility = canCombine ? Visibility.Visible : Visibility.Collapsed;
        ModeCombineRadio.IsEnabled = canCombine;
        bool combine = IsCombineMode;

        // Update priority / role badges & reorder visibility
        for (int i = 0; i < queue.Count; i++) {
            var item = queue[i];
            item.ShowReorder = combine;
            if (combine) {
                string kind = item.IsSf2 ? "SF2" : "CFG";
                item.BadgeText = i == queue.Count - 1 ? $"#{i + 1} 最優先 · {kind}" : i == 0 ? $"#1 ベース · {kind}" : $"#{i + 1} 上書き · {kind}";
                item.HighlightBadge = i == queue.Count - 1;
            } else {
                item.BadgeText = item.IsSf2 ? "SF2" : "CFG";
                item.HighlightBadge = false;
            }
        }

        if (combine) {
            QueueTitleText.Text = $"{queue.Count} 件の音源（SF2 / CFG）を 1 つの CFG に統合";
            QueueSubtitleText.Text = "上から順に重ね、下の音源ほど優先されます（↑↓ で順番変更）";
            CombinePreviewText.Text = $"出力: {CombinedOutputName(queue)}";
        } else if (queue.Count >= 2) {
            QueueTitleText.Text = $"{queue.Count} 件を一括変換（ファイルごと）";
            QueueSubtitleText.Text = "各ファイルと同じフォルダーに *_SC88Pro.cfg を作成します";
            CombinePreviewText.Text = "";
        } else if (queue.Count == 1) {
            QueueTitleText.Text = "対象の音源（1 件）";
            QueueSubtitleText.Text = "さらに SF2 や CFG をドロップすると重ね合わせ統合もできます";
        }

        bool hasLast = File.Exists(prefs.Last);
        QuickLastBtn.Visibility = hasLast ? Visibility.Visible : Visibility.Collapsed;
        if (hasLast) QuickLastBtn.Content = "前回を追加: " + Path.GetFileName(prefs.Last);

        QuickAddBtn.IsEnabled = QuickLastBtn.IsEnabled = QuickAddMoreBtn.IsEnabled = QuickClearBtn.IsEnabled = idle;
        QuickLevelShift.IsEnabled = idle;
        FitModePerceptualRadio.IsEnabled = FitModePeakRadio.IsEnabled = idle;

        int pending = combine ? (queue.All(x => x.Output != null) ? 0 : 1) : queue.Count(x => x.Output == null);
        QuickBtn.IsEnabled = idle && engineReady && any;
        QuickBtn.Content = !any ? "SC-88Pro に揃えて CFG を作成"
            : combine ? (pending == 0 ? "設定変更後に再作成" : $"{queue.Count} 音源を 1 つの CFG に作成")
            : queue.Count == 1 ? (pending == 0 ? "もう 1 つ別名で作成" : "SC-88Pro に揃えて CFG を作成")
            : pending == 0 ? "すべて再作成" : $"{pending} 件を SC-88Pro に揃えて作成";
    }

    async void QuickRun(object s, RoutedEventArgs e) {
        if (work != null || queue.Count == 0 || !File.Exists(prefs.Engine) || balance.Table.Count == 0) return;
        if (!TryGetLevelShift(QuickLevelShift, out double levelShift)) return;

        bool combine = IsCombineMode;
        double targetAnchor = CfgLevel.TargetAnchorDb(levelShift);
        double targetLufs = CfgLevel.TargetLufs(levelShift);
        string? tablePath = string.IsNullOrWhiteSpace(prefs.TablePath) ? null : prefs.TablePath;
        string? nativePath = string.IsNullOrWhiteSpace(prefs.NativePath) ? null : prefs.NativePath;
        Sc88Recording? rec = prefs.UseCapture ? balance.Recording : null;
        FitMode fitMode = FitModePeakRadio.IsChecked == true ? FitMode.Peak : FitMode.Perceptual;

        // If all items were already saved and user clicked again, reset outputs so they re-run cleanly.
        if ((combine && queue.All(x => x.Output != null)) || (!combine && queue.All(x => x.Output != null)))
            InvalidateQueueOutputs();

        var cancel = work = new();
        StopPlayer();
        QuickResultCard.Visibility = Visibility.Collapsed;
        Refresh();

        try {
            if (combine) {
                var items = queue.ToList();
                var sfOverrides = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
                var preloadedDocs = new Dictionary<string, Cfg>(StringComparer.OrdinalIgnoreCase);
                foreach (var it in items) {
                    if (!it.IsSf2 && Cfg.NearbyFonts(it.Source).Count == 0) {
                        var expanded = await Task.Run(() => Cfg.TryImportExpandedSources(it.Source));
                        if (expanded != null) {
                            preloadedDocs[Path.GetFullPath(it.Source)] = expanded;
                        } else {
                            string? chosen = Pick($"「{it.Name}」が参照する SF2 を選択", "SoundFont|*.sf2", Path.GetDirectoryName(it.Source));
                            if (chosen == null) {
                                Notify("SF2 が未選択のため統合を中止しました。");
                                return;
                            }
                            sfOverrides[it.Source] = chosen;
                        }
                    }
                }
                string output = NextCombinedOutput(items);
                foreach (var it in items) { it.Failed = false; it.Detail = "重ね合わせて測定中…"; }
                var prog = new Progress<(int Done, int Total, string Phase)>(p => {
                    if (work != cancel) return;
                    ProgressBar.Maximum = Math.Max(1, p.Total);
                    ProgressBar.Value = Math.Min(ProgressBar.Maximum, p.Done);
                    string text = p.Total > 0 ? $"{p.Phase}  {p.Done}/{p.Total}" : p.Phase;
                    Notify($"統合中（{items.Count} 音源）  {text}");
                });

                var (doc, result) = await Task.Run(async () => {
                    var combined = App.OpenCombinedSources(items.Select(x => x.Source).ToList(), sfOverrides, preloadedDocs);
                    var rep = await PrecisionFit.Export(combined, prefs.Engine, output, prog, cancel.Token,
                        targetAnchor, false, false, targetLufs, tablePath, nativePath, rec, applyToSource: true, fitMode: fitMode);
                    return (combined, rep);
                });

                foreach (var it in items) {
                    it.Output = output;
                    it.Detail = $"統合完了 → {Path.GetFileName(output)}";
                }
                ShowQuickResult(doc, result, output, items.Count);
            } else {
                var todo = queue.Where(x => x.Output == null).ToList();
                int index = 0, okCount = 0;
                Cfg? finalDoc = null;
                PrecisionReport? finalRep = null;
                string? finalOut = null;

                foreach (var item in todo) {
                    cancel.Token.ThrowIfCancellationRequested();
                    index++;
                    item.Failed = false;
                    item.Detail = "SC-88Pro 基準で精密測定中…";
                    ProgressBar.Value = 0;
                    var prog = new Progress<(int Done, int Total, string Phase)>(p => {
                        if (work != cancel) return;
                        ProgressBar.Maximum = Math.Max(1, p.Total);
                        ProgressBar.Value = Math.Min(ProgressBar.Maximum, p.Done);
                        string text = p.Total > 0 ? $"{p.Phase}  {p.Done}/{p.Total}" : p.Phase;
                        item.Detail = text;
                        Notify($"{index}/{todo.Count}  {item.Name}  {text}");
                    });

                    try {
                        string? sfOverride = null;
                        Cfg? preloadedDoc = null;
                        if (item.Source.EndsWith(".cfg", StringComparison.OrdinalIgnoreCase) && Cfg.NearbyFonts(item.Source).Count == 0) {
                            // Try source expansion off the UI thread before prompting user
                            var expanded = await Task.Run(() => Cfg.TryImportExpandedSources(item.Source));
                            if (expanded != null) {
                                preloadedDoc = expanded;
                            } else {
                                sfOverride = Pick($"「{item.Name}」が参照する SF2 を選択", "SoundFont|*.sf2", Path.GetDirectoryName(item.Source));
                                if (sfOverride == null) { item.Failed = true; item.Detail = "SF2 が未選択のためスキップ"; continue; }
                            }
                        }
                        string output = NextOutput(item.Source);
                        var (doc, result) = await Task.Run(async () => {
                            var d = preloadedDoc ?? App.OpenDoc(item.Source, sfOverride);
                            var rep = await PrecisionFit.Export(d, prefs.Engine, output, prog, cancel.Token,
                                targetAnchor, false, false, targetLufs, tablePath, nativePath, rec, applyToSource: true, fitMode: fitMode);
                            return (d, rep);
                        });
                        item.Output = output;
                        string errSummary = result.MedianErrorDb.HasValue ? $" / 中央誤差 {result.MedianErrorDb.Value:0.00} dB" : "";
                        item.Detail = $"保存完了: {Path.GetFileName(output)}（{result.Measured} 音色測定{errSummary}）";
                        finalDoc = doc; finalRep = result; finalOut = output;
                        okCount++;
                    } catch (OperationCanceledException) {
                        item.Detail = "中止しました";
                        throw;
                    } catch (Exception ex) {
                        item.Failed = true;
                        item.Detail = ex.Message;
                    }
                }

                if (finalDoc != null && finalRep != null && finalOut != null) {
                    ShowQuickResult(finalDoc, finalRep, finalOut, 1);
                    Notify(okCount == todo.Count
                        ? $"完了しました（{okCount} 件保存）。音色チェックで元の音と聴き比べできます。"
                        : $"{okCount} 件を保存、{todo.Count - okCount} 件は失敗しました。");
                } else {
                    Notify("保存できたファイルがありません。一覧のエラーを確認してください。");
                }
            }
        } catch (OperationCanceledException) {
            Notify("処理を中止しました。");
        } catch (Exception ex) {
            Error(ex);
        } finally {
            work = null;
            cancel.Dispose();
            Refresh();
            if (closePending) { closePending = false; Close(); }
        }
    }

    void ShowQuickResult(Cfg doc, PrecisionReport result, string outputPath, int fontCount) {
        lastExportedDoc = doc;
        lastExportedReport = result;
        lastSavedOutputPath = outputPath;

        string levelText = result.LevelMode == "LUFS" && result.MixLufs.HasValue
            ? $"{result.MixLufs.Value:0.00} LUFS" + (result.TargetLufs.HasValue ? $"（目標 {result.TargetLufs.Value:0.00}）" : "")
            : $"{result.Anchor:+0.00;-0.00;0.00} dB";
        string errText = result.MedianErrorDb.HasValue && result.MaxErrorDb.HasValue
            ? $"中央誤差 {result.MedianErrorDb.Value:0.00} dB・最大 {result.MaxErrorDb.Value:0.00} dB"
            : "測定完了";
        string extras = "";
        if (result.Inherited > 0) extras += $"・ドラム継承 {result.Inherited} 行";
        if (result.ClampedCount > 0) extras += $"・amp上限/下限到達 {result.ClampedCount} 行";
        if (result.PeakLimited) extras += "・ピーク保護あり";

        QuickResultHeadline.Text = fontCount > 1
            ? $"完了: {fontCount} 音源を統合 → {Path.GetFileName(outputPath)}"
            : $"完了: {Path.GetFileName(outputPath)}";
        QuickResultDetail.Text = $"精密測定 {result.Measured} / {result.Rows.Count} 行（変更 {result.Changed} 行{extras}）  ·  SC-88Pro 精度: {errText}  ·  最終音量: {levelText}  ·  基準: {result.ReferenceSource}";
        QuickResultCard.Visibility = Visibility.Visible;
        Notify($"保存完了: {outputPath}");
    }

    void InspectLastResult(object s, RoutedEventArgs e) {
        if (work != null || lastExportedDoc == null) return;
        if (!Discard()) return;
        LoadInspectedDoc(lastExportedDoc, lastExportedReport, lastSavedOutputPath);
        EditTab.IsChecked = true;
    }
}
