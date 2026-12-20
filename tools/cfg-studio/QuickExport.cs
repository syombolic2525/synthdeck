using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Windows;
using Microsoft.Win32;

namespace CfgStudio;

sealed class QuickFile(string source) : INotifyPropertyChanged {
    public string Source { get; } = source;
    public string Name => Path.GetFileName(Source);
    public string Format => Path.GetExtension(Source).TrimStart('.').ToUpperInvariant();
    public string? Output { get; private set; }
    public string Message { get; private set; } = $"待機中　·　{Path.GetDirectoryName(source)}";
    public string Color { get; private set; } = "#AEC0CB";
    public string Detail => Output ?? Source + Environment.NewLine + Message;
    public Visibility SavedVisibility => Output == null ? Visibility.Collapsed : Visibility.Visible;
    public event PropertyChangedEventHandler? PropertyChanged;

    public void Update(string message, string? output = null, bool error = false) {
        Message = message;
        Output = output;
        Color = error ? "#FFBC95" : "#91E5CE";
        PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(null));
    }

    public string NewOutput() {
        string stem = Path.GetFileNameWithoutExtension(Source);
        if (!stem.EndsWith("_SC88Pro", StringComparison.OrdinalIgnoreCase))
            stem += "_SC88Pro";
        string prefix = Path.Combine(Path.GetDirectoryName(Source)!, stem);
        string path = prefix + ".cfg";
        for (int n = 2; File.Exists(path) || Directory.Exists(path); n++)
            path = $"{prefix} ({n}).cfg";
        return path;
    }
}

public partial class MainWindow {
    readonly ObservableCollection<QuickFile> queue = [];

    void PageChanged(object sender, RoutedEventArgs e) {
        if (!ready) return;
        StopPlayer();
        bool quick = QuickTab.IsChecked == true;
        QuickPage.Visibility = quick ? Visibility.Visible : Visibility.Collapsed;
        EditPage.Visibility = quick ? Visibility.Collapsed : Visibility.Visible;
        RefreshQuick();
        if (quick) {
            Notify(dirty ? "詳細調整の編集中です。おまかせでは元ファイルから調整します。" : QueueSummary());
            return;
        }

        // The editor keeps its own unsaved work across tab changes.
        string? path = (FileList.SelectedItem as QuickFile)?.Source ?? queue.FirstOrDefault()?.Source;
        if (!dirty && path != null && path != (document?.Template ?? document?.Font.Path))
            LoadFile(path, false);
        else if (document == null && File.Exists(prefs.Last))
            LoadFile(prefs.Last, false);
        else
            Notify(dirty ? "詳細調整に未保存の変更があります。" : "音色ごとの試聴と調整ができます。");
    }

    void ChooseFiles(object sender, RoutedEventArgs e) {
        if (work != null) return;
        var picker = new OpenFileDialog {
            Title = "音量を揃える SF2 または CFG を選択（複数可）",
            Filter = Filter, Multiselect = true, CheckFileExists = true
        };
        if (Directory.Exists(Path.GetDirectoryName(prefs.Last)))
            picker.InitialDirectory = Path.GetDirectoryName(prefs.Last);
        if (picker.ShowDialog(this) == true) AddFiles(picker.FileNames);
    }

    void DropFiles(object sender, DragEventArgs e) {
        if (work != null || e.Data.GetData(DataFormats.FileDrop) is not string[] paths) return;
        if (QuickTab.IsChecked == true) AddFiles(paths);
        else if (paths.Length == 1) LoadFile(paths[0], false);
        else Notify("詳細調整では1件ずつ開きます。まとめて処理するには「おまかせ」を選んでください。");
    }

    void AddLast(object sender, RoutedEventArgs e) => AddFiles([prefs.Last]);

    void AddFiles(IEnumerable<string> paths) {
        if (work != null) return;
        int skipped = 0;
        var known = queue.Select(file => file.Source).ToHashSet(StringComparer.OrdinalIgnoreCase);
        foreach (string path in paths) {
            if (string.IsNullOrWhiteSpace(path)) { skipped++; continue; }
            string full;
            try { full = Path.GetFullPath(path); }
            catch (Exception ex) when (ex is ArgumentException or NotSupportedException or PathTooLongException) {
                skipped++;
                continue;
            }
            string ext = Path.GetExtension(full).ToLowerInvariant();
            if (ext is not (".sf2" or ".cfg") || !File.Exists(full) || !known.Add(full)) {
                skipped++;
                continue;
            }
            queue.Add(new QuickFile(full));
        }
        if (queue.Count > 0 && FileList.SelectedIndex < 0) FileList.SelectedIndex = 0;
        RefreshQuick();
        Notify(skipped == 0 ? QueueSummary() : $"重複・対象外・見つからないファイルを {skipped} 件除きました。");
    }

    void ClearFiles(object sender, RoutedEventArgs e) {
        if (work != null) return;
        queue.Clear();
        RefreshQuick();
        Notify(QueueSummary());
    }

    void RemoveFile(object sender, RoutedEventArgs e) {
        if (work != null || sender is not FrameworkElement { DataContext: QuickFile file }) return;
        queue.Remove(file);
        RefreshQuick();
        Notify(QueueSummary());
    }

    void ShowResult(object sender, RoutedEventArgs e) {
        if (sender is not FrameworkElement { DataContext: QuickFile { Output: string path } }) return;
        try {
            if (!File.Exists(path)) throw new FileNotFoundException("保存した CFG が見つかりません。");
            Process.Start(new ProcessStartInfo("explorer.exe", $"/select,\"{path}\""));
        } catch (Exception ex) { Error(ex); }
    }

    string QueueSummary() {
        if (queue.Count == 0) return "SF2 または CFG を選んでください。";
        int done = queue.Count(file => file.Output != null);
        if (done == 0) return queue.Count == 1 ? "調整の準備ができました。" : $"{queue.Count} 件をまとめて調整できます。";
        if (done == queue.Count) return $"{done} 件の CFG を保存しました。";
        return $"{queue.Count} 件中 {done} 件を保存しました。残り {queue.Count - done} 件";
    }

    void RefreshQuick() {
        bool idle = work == null;
        int pending = queue.Count(file => file.Output == null);
        string warning = !File.Exists(prefs.Engine) ? "初回の準備　音量表を用意して「エンジン設定」で timidity.exe を選びます。"
            : balance.TableError ?? "";
        EngineWarning.Visibility = warning == "" ? Visibility.Collapsed : Visibility.Visible;
        EngineHint.Text = warning;
        EngineBtn.ToolTip = prefs.Engine;
        EmptyPanel.Visibility = queue.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        FilePanel.Visibility = queue.Count == 0 ? Visibility.Collapsed : Visibility.Visible;
        LastBtn.Visibility = File.Exists(prefs.Last) ? Visibility.Visible : Visibility.Collapsed;
        LastName.Text = $"前回の {Path.GetFileName(prefs.Last)} を追加";
        LastBtn.ToolTip = prefs.Last;
        FileCount.Text = $"ファイル  {queue.Count} 件";
        ChooseBtn.IsEnabled = AddBtn.IsEnabled = ClearBtn.IsEnabled = LastBtn.IsEnabled = idle;
        QuickBtn.IsEnabled = idle && pending > 0 && warning == "";
        if (!idle) QuickBtn.Content = "調整中…";
        else if (queue.Count == 0) QuickBtn.Content = "SC-88Pro に揃えて保存";
        else if (pending == 0) QuickBtn.Content = "保存済み";
        else if (pending < queue.Count) QuickBtn.Content = $"残り {pending} 件を揃えて保存";
        else QuickBtn.Content = $"{pending} 件を SC-88Pro に揃えて保存";
        OutputName.Text = queue.Count == 1
            ? Path.GetFileName(queue[0].Output ?? queue[0].NewOutput())
            : "ファイル名_SC88Pro.cfg ・ 同名の場合は連番";
    }

    async void RunQuick(object sender, RoutedEventArgs e) {
        if (work != null || !QuickBtn.IsEnabled) return;
        if (!TryGetLevelShift(QuickLevelShift, out double levelShift)) return;
        var pending = queue.Where(file => file.Output == null).ToArray();
        using var cancel = work = new CancellationTokenSource();
        StopPlayer();
        Refresh();
        int errors = 0;
        try {
            for (int index = 0; index < pending.Length; index++) {
                if (cancel.IsCancellationRequested) break;
                var file = pending[index];
                FileList.SelectedItem = file;
                FileList.ScrollIntoView(file);
                ProgressBar.IsIndeterminate = true;
                file.Update("音源を読み込み中…");
                string label = $"{index + 1} / {pending.Length}   {file.Name}";
                Notify(label);
                bool active = true;
                var progress = new Progress<(int Done, int Total, string Phase)>(p => {
                    if (!active || work != cancel || cancel.IsCancellationRequested) return;
                    ProgressBar.IsIndeterminate = p.Total <= 0;
                    ProgressBar.Maximum = Math.Max(1, p.Total);
                    ProgressBar.Value = Math.Clamp(p.Done, 0, p.Total);
                    file.Update(p.Total > 0 ? $"{p.Phase}   {p.Done} / {p.Total}" : p.Phase);
                });
                try {
                    string output = file.NewOutput();
                    var (report, skipped) = await Task.Run(async () => {
                        cancel.Token.ThrowIfCancellationRequested();
                        var doc = App.OpenDoc(file.Source);
                        cancel.Token.ThrowIfCancellationRequested();
                        var result = await PrecisionFit.Export(doc, prefs.Engine, output, progress,
                            cancel.Token, anchorTarget: CfgLevel.TargetAnchorDb(levelShift),
                            allowReplace: false, targetLufs: CfgLevel.TargetLufs(levelShift));
                        return (result, doc.Skipped);
                    });
                    string status = $"保存済み　{Path.GetFileName(output)}　·　個別測定 {report.Measured} / {report.Rows.Count} 音色";
                    if (skipped > 0) status += $"　·　対象外 {skipped} 行は原文を保持";
                    if (report.PeakLimited) status += "　·　ピーク保護で音量を制限";
                    file.Update(status, output);
                    prefs.Last = file.Source;
                } catch (OperationCanceledException) {
                    file.Update("中止しました。もう一度実行できます。");
                    break;
                } catch (Exception ex) {
                    errors++;
                    file.Update($"保存できませんでした　{ex.Message}", error: true);
                } finally {
                    active = false;
                }
            }
            string summary = QueueSummary();
            if (cancel.IsCancellationRequested) summary = "中止しました。 " + summary;
            else if (errors > 0) summary = $"保存できなかったファイルが {errors} 件あります。該当行を確認して再実行してください。";
            Notify(summary);
        } finally {
            ProgressBar.IsIndeterminate = false;
            work = null;
            Refresh();
            if (closePending) { closePending = false; Close(); }
        }
    }
}
