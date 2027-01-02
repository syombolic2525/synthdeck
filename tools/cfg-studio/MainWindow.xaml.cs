using System.ComponentModel;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Media;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Data;
using System.Windows.Media;
using Microsoft.Win32;

namespace CfgStudio;

public partial class MainWindow : Window {
    static readonly Brush OkBg = new SolidColorBrush(Color.FromRgb(18, 53, 45));
    static readonly Brush OkFg = new SolidColorBrush(Color.FromRgb(52, 211, 153));
    static readonly Brush WarnBg = new SolidColorBrush(Color.FromRgb(59, 36, 18));
    static readonly Brush WarnFg = new SolidColorBrush(Color.FromRgb(251, 191, 36));
    static readonly Brush NeutralBg = new SolidColorBrush(Color.FromRgb(30, 41, 59));
    static readonly Brush NeutralFg = new SolidColorBrush(Color.FromRgb(148, 163, 184));

    readonly Preferences prefs = Preferences.Load();
    Cfg? document;
    PrecisionReport? inspectReport;
    Balance balance;
    bool ready, dirty, closePending, previewing, syncingLevelShift;
    CancellationTokenSource? work;
    SoundPlayer? player;
    readonly Dictionary<(Cfg Font, Row? Row, int? Amp, string? Song, long Ticks, int Start, bool Corrected, bool Perceptual), byte[]> clips = [];
    string? song;
    MemoryStream? sound;
    FontStageCache? previewFontCache;

    const string Filter = "SoundFont / CFG (*.sf2;*.cfg)|*.sf2;*.cfg|SoundFont (*.sf2)|*.sf2|TiMidity CFG (*.cfg)|*.cfg";

    public MainWindow(string[] inputs) {
        InitializeComponent();
        prefs.LevelShiftDb = CfgLevel.SanitizeLevelShift(prefs.LevelShiftDb);
        syncingLevelShift = true;
        QuickLevelShift.Text = FormatLevelShift(prefs.LevelShiftDb);
        syncingLevelShift = false;
        UpdateLevelShiftHint();

        var area = SystemParameters.WorkArea;
        MinWidth = Math.Min(MinWidth, area.Width);
        MinHeight = Math.Min(MinHeight, area.Height);
        Width = Math.Min(Width, area.Width);
        Height = Math.Min(Height, area.Height);

        balance = NewBalance();
        UseCapture.IsChecked = prefs.UseCapture && balance.Recording != null;
        ModeCombineRadio.IsChecked = prefs.CombineMultiple;
        ModeBatchRadio.IsChecked = !prefs.CombineMultiple;
        bool usePerceptual = string.Equals(prefs.FitMode, "perceptual", StringComparison.OrdinalIgnoreCase);
        FitModePerceptualRadio.IsChecked = usePerceptual;
        FitModePeakRadio.IsChecked = !usePerceptual;
        FileList.ItemsSource = queue;
        ready = true;

        // Open setup drawer automatically on first run if engine or volume table is missing.
        if (!File.Exists(prefs.Engine) || balance.Table.Count == 0)
            SetupDrawer.Visibility = Visibility.Visible;

        Refresh();
        if (inputs.Length > 0) AddFiles(inputs);
        else Notify("SF2 または CFG をドロップして開始してください。複数 SF2 / CFG の重ね合わせ統合にも対応しています。");
    }

    Balance NewBalance() {
        string? tbl = string.IsNullOrWhiteSpace(prefs.TablePath) ? null : prefs.TablePath;
        var result = new Balance(prefs.Engine, tbl);
        try { result.SetRecording(Sc88Recording.Load(Sc88Recording.Installed)); }
        catch (Exception ex) when (ex is IOException or InvalidDataException or System.Text.Json.JsonException or UnauthorizedAccessException) {
            ScName.ToolTip = ex.Message;
        }
        return result;
    }

    void Notify(string text) { StatusText.Text = text; StatusText.ToolTip = text; }

    static string FormatLevelShift(double value) =>
        Math.Abs(value - Math.Round(value)) < 1e-9 ? value.ToString("0.0", CultureInfo.InvariantCulture)
            : value.ToString("0.##", CultureInfo.InvariantCulture);

    static bool TryParseLevelShift(string? text, out double value) {
        string raw = (text ?? "").Trim();
        if (raw.Length == 0) { value = 0; return true; }
        raw = raw.Replace(',', '.');
        if (!double.TryParse(raw, NumberStyles.Float, CultureInfo.InvariantCulture, out value) ||
            !double.IsFinite(value) || value < CfgLevel.MinLevelShiftDb || value > CfgLevel.MaxLevelShiftDb)
            return false;
        return true;
    }

    void UpdateLevelShiftHint() {
        if (LevelShiftHint == null) return;
        double shift = CfgLevel.SanitizeLevelShift(prefs.LevelShiftDb);
        LevelShiftHint.Text = $"目標: {CfgLevel.TargetLufs(shift):0.00} LUFS（フル構成） / {CfgLevel.TargetAnchorDb(shift):+0.00;-0.00;0.00} dB（一部構成）";
    }

    void FitModeChanged(object s, RoutedEventArgs e) {
        if (!ready || work != null) return;
        prefs.FitMode = FitModePeakRadio.IsChecked == true ? "peak" : "perceptual";
        try { prefs.Save(); } catch (IOException) { }
        InvalidateQueueOutputs();
        RefreshQuick();
    }

    void QuickLevelShiftChanged(object s, TextChangedEventArgs e) {
        if (!ready || syncingLevelShift) return;
        if (!TryParseLevelShift(QuickLevelShift.Text, out double value)) return;
        prefs.LevelShiftDb = value;
        try { prefs.Save(); } catch (IOException) { }
        UpdateLevelShiftHint();
        InvalidateQueueOutputs();
        RefreshQuick();
    }

    void ApplyLevelPreset(object s, RoutedEventArgs e) {
        if (work != null || s is not FrameworkElement { Tag: string tag }) return;
        if (!TryParseLevelShift(tag, out double value)) return;
        syncingLevelShift = true;
        QuickLevelShift.Text = FormatLevelShift(value);
        syncingLevelShift = false;
        prefs.LevelShiftDb = value;
        try { prefs.Save(); } catch (IOException) { }
        UpdateLevelShiftHint();
        InvalidateQueueOutputs();
        RefreshQuick();
    }

    bool TryGetLevelShift(TextBox source, out double value) {
        if (TryParseLevelShift(source.Text, out value)) {
            prefs.LevelShiftDb = value;
            try { prefs.Save(); } catch (IOException) { }
            UpdateLevelShiftHint();
            return true;
        }
        Notify($"全体音量の基準は {CfgLevel.MinLevelShiftDb:0.#}〜+{CfgLevel.MaxLevelShiftDb:0.#} dB の数値で入力してください。");
        source.Focus();
        source.SelectAll();
        value = 0;
        return false;
    }

    bool Discard() => !dirty || MessageBox.Show(this, "保存していない手動変更があります。このまま続行しますか？",
        "SynthDeck CFG Studio", MessageBoxButton.YesNo, MessageBoxImage.Question) == MessageBoxResult.Yes;

    string? Pick(string title, string filter, string? dir = null) {
        var dlg = new OpenFileDialog { Title = title, Filter = filter, CheckFileExists = true };
        if (dir != null && Directory.Exists(dir)) dlg.InitialDirectory = dir;
        return dlg.ShowDialog(this) == true ? dlg.FileName : null;
    }

    void Error(Exception e) {
        Notify(e.Message);
        MessageBox.Show(this, e.Message, "SynthDeck CFG Studio", MessageBoxButton.OK, MessageBoxImage.Information);
    }

    // --- Setup Drawer Actions ---
    void ToggleSetup(object s, RoutedEventArgs e) {
        SetupDrawer.Visibility = SetupDrawer.Visibility == Visibility.Visible ? Visibility.Collapsed : Visibility.Visible;
        SetupToggleBtn.Content = SetupDrawer.Visibility == Visibility.Visible ? "初期設定 ▴" : "初期設定 ▾";
    }

    void OpenSetupFromWarning(object s, RoutedEventArgs e) {
        SetupDrawer.Visibility = Visibility.Visible;
        SetupToggleBtn.Content = "初期設定 ▴";
    }

    void SetEngine(object s, RoutedEventArgs e) {
        var p = Pick("測定に使用する timidity.exe", "TiMidity++|timidity*.exe|実行ファイル|*.exe", Path.GetDirectoryName(prefs.Engine));
        if (p == null) return;
        StopPlayer(); clips.Clear();
        prefs.Engine = p;
        try { prefs.Save(); } catch (IOException) { }
        balance = NewBalance();
        Refresh();
        Notify($"測定エンジンを設定しました: {Path.GetFileName(p)}");
    }

    void SetTable(object s, RoutedEventArgs e) {
        var p = Pick("SC-88Pro 音量表（data030403.zip または vol8p.csv）",
            "SC-88Pro 音量表 (*.zip;*.csv)|*.zip;*.csv|ZIP アーカイブ|*.zip|CSV|*.csv",
            Path.GetDirectoryName(string.IsNullOrWhiteSpace(prefs.TablePath) ? prefs.Engine : prefs.TablePath));
        if (p == null) return;
        var test = new Balance(prefs.Engine, p);
        if (test.TableError != null) { Error(new InvalidDataException(test.TableError)); return; }
        prefs.TablePath = p;
        try { prefs.Save(); } catch (IOException) { }
        balance = NewBalance();
        Refresh();
        Notify($"SC-88Pro 音量表を読み込みました（{balance.Table.Count:N0} 項目）。");
    }

    void OpenTableSite(object s, RoutedEventArgs e) {
        try {
            Process.Start(new ProcessStartInfo("https://timidity.s11.xrea.com/storeroom.htm") { UseShellExecute = true });
        } catch (Exception ex) { Error(ex); }
    }

    void SetNative(object s, RoutedEventArgs e) {
        var p = Pick("SC-88Pro 拡張音色データ（Sc88pro.imd または CSV）",
            "拡張音色データ (*.imd;*.csv)|*.imd;*.csv|IMD|*.imd|CSV|*.csv",
            Path.GetDirectoryName(string.IsNullOrWhiteSpace(prefs.NativePath) ? prefs.Engine : prefs.NativePath));
        if (p == null) return;
        try {
            var set = CfgLevel.LoadNative(prefs.Engine, p);
            prefs.NativePath = p;
            try { prefs.Save(); } catch (IOException) { }
            Refresh();
            Notify($"拡張音色データを読み込みました（{set.Count} 音色）。");
        } catch (Exception ex) { Error(ex); }
    }

    void ClearNative(object s, RoutedEventArgs e) {
        prefs.NativePath = "";
        try { prefs.Save(); } catch (IOException) { }
        Refresh();
        Notify("拡張音色データの個別指定を解除しました。");
    }

    void SaveCalibration(object s, RoutedEventArgs e) {
        var dlg = new SaveFileDialog { Title = "SC-88Pro で鳴らす測定 MIDI", Filter = "MIDI|*.mid", FileName = "SC-88Pro-calibration-v1.mid" };
        if (dlg.ShowDialog(this) != true) return;
        try { Sc88Calibration.WriteMidi(dlg.FileName); Notify("測定 MIDI を保存しました。固定利得で 48 kHz ステレオ WAV に録音してください。"); }
        catch (Exception ex) { Error(ex); }
    }

    async void OpenCalibration(object s, RoutedEventArgs e) {
        var path = Pick("測定 MIDI を録音した 48 kHz WAV", "PCM WAV|*.wav");
        if (path == null || work != null) return;
        StopPlayer(); var cancel = work = new(); Refresh(); ProgressBar.Maximum = 175; ProgressBar.Value = 0;
        var progress = new Progress<int>(n => { if (work == cancel) { ProgressBar.Value = n; Notify($"SC-88Pro 実機録音を解析中  {n} / 175"); } });
        try {
            var result = await Task.Run(() => Sc88Calibration.Analyze(path, Path.GetFileName(path), cancel.Token, progress));
            cancel.Token.ThrowIfCancellationRequested();
            result.Save(Sc88Recording.Installed);
            balance.SetRecording(result);
            prefs.UseCapture = true;
            UseCapture.IsChecked = true;
            try { prefs.Save(); } catch (IOException) { }
            Notify($"実機録音基準を登録しました（{result.Levels.Count}/175 音色・利得差 {result.MarkerGainDifferenceDb:+0.0;-0.0;0.0} dB）。");
        } catch (OperationCanceledException) { Notify("録音の解析を中止しました。"); }
        catch (Exception ex) { Error(ex); }
        finally { work = null; cancel.Dispose(); Refresh(); if (closePending) { closePending = false; Close(); } }
    }

    void OptionsChanged(object s, RoutedEventArgs e) {
        if (!ready) return;
        prefs.UseCapture = UseCapture.IsChecked == true;
        try { prefs.Save(); } catch (IOException) { }
        InvalidateQueueOutputs();
        Refresh();
    }

    // --- Inspector (Page 2) ---
    void OpenInput(object s, RoutedEventArgs e) {
        var p = Pick("チェック・微調整する SF2 または CFG", Filter, Path.GetDirectoryName(prefs.Last));
        if (p != null) LoadFile(p);
    }

    void LoadFile(string path) {
        if (work != null || !Discard()) return;
        try {
            path = Path.GetFullPath(path);
            string? sf = null;
            if (path.EndsWith(".cfg", StringComparison.OrdinalIgnoreCase) && Cfg.NearbyFonts(path).Count == 0
                && Cfg.TryImportExpandedSources(path) == null) {
                sf = Pick("この CFG が参照する SF2 を選択", "SoundFont|*.sf2", Path.GetDirectoryName(path));
                if (sf == null) return;
            }
            var doc = App.OpenDoc(path, sf);
            LoadInspectedDoc(doc, null, path);
            prefs.Last = path;
            try { prefs.Save(); } catch (IOException) { }
            Notify(doc.MissingSources.Count > 0
                ? $"{doc.Rows.Count} 音色を読み込みました（未検出 source: {string.Join(", ", doc.MissingSources)}）。"
                : $"{doc.Rows.Count} 音色を読み込みました。「SC-88Pro 精密測定を実行」でバランスを計算できます。");
        } catch (Exception ex) { Error(ex); }
    }

    void LoadInspectedDoc(Cfg doc, PrecisionReport? report, string? displayPath) {
        StopPlayer(); clips.Clear();
        previewFontCache?.Dispose();
        previewFontCache = new FontStageCache();
        document = doc;
        inspectReport = report;
        dirty = false;
        string fontDesc = doc.LoadedFonts.Count > 1
            ? $"{doc.LoadedFonts.Count} 音源統合（{Path.GetFileName(doc.Font.Path)} ほか）"
            : Path.GetFileName(doc.Font.Path);
        SourceName.Text = displayPath != null && displayPath.EndsWith(".cfg", StringComparison.OrdinalIgnoreCase)
            ? $"{Path.GetFileName(displayPath)}  ·  {fontDesc}"
            : fontDesc;
        SourceName.ToolTip = displayPath ?? doc.Font.Path;
        Search.Clear();
        FilterAll.IsChecked = true;
        GridRows.ItemsSource = doc.Rows;
        CollectionViewSource.GetDefaultView(doc.Rows).Filter = Matches;
        GridRows.SelectedIndex = doc.Rows.Count > 0 ? 0 : -1;
        Refresh(rowsChanged: true);
    }

    bool Matches(object item) {
        var r = (Row)item;
        if (FilterChangedOnly.IsChecked == true && r.Final == r.Original) return false;
        if (FilterDrumsOnly.IsChecked == true && !r.Addr.Drum) return false;
        if (FilterOutliersOnly.IsChecked == true && !(r.ResidualErrorDb is double err && Math.Abs(err) > 0.5)) return false;
        if (FilterManualOnly.IsChecked == true && !r.Manual.HasValue && !r.KeepOriginal) return false;
        string q = Search.Text.Trim();
        return q.Length == 0 || new[] { r.Name, r.Family, r.AddressLabel, r.Status, r.DisplayBasis }
            .Any(t => t.Contains(q, StringComparison.OrdinalIgnoreCase));
    }

    void FilterChanged(object s, TextChangedEventArgs e) {
        if (ready && document != null) CollectionViewSource.GetDefaultView(document.Rows).Refresh();
    }

    void FilterOptionChanged(object s, RoutedEventArgs e) {
        if (ready && document != null) CollectionViewSource.GetDefaultView(document.Rows).Refresh();
    }

    async void RunPrecisionInspect(object s, RoutedEventArgs e) {
        if (work != null || document == null || !File.Exists(prefs.Engine) || balance.Table.Count == 0) return;
        if (!TryGetLevelShift(QuickLevelShift, out double levelShift)) return;

        var doc = document;
        var cancel = work = new();
        StopPlayer(); clips.Clear(); Refresh(); ProgressBar.Value = 0;
        var prog = new Progress<(int Done, int Total, string Phase)>(p => {
            if (work != cancel) return;
            ProgressBar.Maximum = Math.Max(1, p.Total);
            ProgressBar.Value = Math.Min(ProgressBar.Maximum, p.Done);
            Notify(p.Total > 0 ? $"{p.Phase}  {p.Done}/{p.Total}" : p.Phase);
        });
        try {
            string? tablePath = string.IsNullOrWhiteSpace(prefs.TablePath) ? null : prefs.TablePath;
            string? nativePath = string.IsNullOrWhiteSpace(prefs.NativePath) ? null : prefs.NativePath;
            Sc88Recording? rec = prefs.UseCapture ? balance.Recording : null;
            var rep = await Task.Run(() => PrecisionFit.Export(
                doc, prefs.Engine, null, prog, cancel.Token,
                CfgLevel.TargetAnchorDb(levelShift), false, true,
                CfgLevel.TargetLufs(levelShift), tablePath, nativePath, rec, applyToSource: true,
                fitMode: FitModePeakRadio.IsChecked == true ? FitMode.Peak : FitMode.Perceptual));
            inspectReport = rep;
            dirty = true;
            string errInfo = rep.MedianErrorDb.HasValue ? $"・中央誤差 {rep.MedianErrorDb.Value:0.00} dB" : "";
            Notify($"SC-88Pro 精密測定完了  測定 {rep.Measured} 行・変更 {rep.Changed} 行{errInfo}。各音色を試聴・微調整して保存できます。");
        } catch (OperationCanceledException) {
            Notify("測定を中止しました。");
        } catch (Exception ex) {
            Error(ex);
        } finally {
            work = null; cancel.Dispose(); Refresh(rowsChanged: true);
            if (closePending) { closePending = false; Close(); }
        }
    }

    void SaveCfg(object s, RoutedEventArgs e) {
        if (document == null || work != null) return;
        string basePath = document.Template ?? document.SourcePath ?? document.Font.Path;
        string defaultName = document.LoadedFonts.Count > 1
            ? $"{Path.GetFileNameWithoutExtension(basePath)}_SC88Pro_{document.LoadedFonts.Count}fonts.cfg"
            : $"{Path.GetFileNameWithoutExtension(basePath)}_SC88Pro.cfg";
        var dlg = new SaveFileDialog {
            Title = "調整した CFG を保存",
            Filter = "TiMidity CFG|*.cfg",
            InitialDirectory = Path.GetDirectoryName(basePath),
            FileName = defaultName,
            DefaultExt = ".cfg",
            AddExtension = true
        };
        if (dlg.ShowDialog(this) != true) return;
        try {
            document.Save(dlg.FileName);
            dirty = false;
            lastSavedOutputPath = dlg.FileName;
            Notify($"保存完了: {dlg.FileName}");
        } catch (Exception ex) { Error(ex); }
    }

    void ApplyManual(object s, RoutedEventArgs e) {
        if (GridRows.SelectedItem is not Row r) return;
        if (!int.TryParse(ManualAmp.Text, out var n) || n < 0 || n > 800) {
            Notify("amp は 0〜800 の整数で入力してください。"); return;
        }
        r.KeepOriginal = false;
        r.Manual = n;
        r.AfterPeakDb = null;
        r.TargetDb = null;
        r.Detail = "手動変更";
        dirty = true;
        clips.Clear();
        Refresh(rowsChanged: true);
    }

    void HoldOriginal(object s, RoutedEventArgs e) {
        if (GridRows.SelectedItem is not Row r) return;
        r.Manual = null;
        r.KeepOriginal = true;
        r.AfterPeakDb = null;
        r.TargetDb = null;
        r.Detail = "元の設定を固定";
        dirty = true;
        clips.Clear();
        Refresh(rowsChanged: true);
    }

    void UndoManual(object s, RoutedEventArgs e) {
        if (GridRows.SelectedItem is not Row r) return;
        r.Manual = null;
        r.KeepOriginal = false;
        r.Detail = string.IsNullOrEmpty(r.Basis) ? "未測定" : r.Basis;
        dirty = true;
        clips.Clear();
        Refresh(rowsChanged: true);
    }

    // --- Audition ---
    void PickSong(object s, RoutedEventArgs e) {
        var path = Pick("実曲 MIDI で聴き比べる", "MIDI|*.mid;*.midi;*.kar", Path.GetDirectoryName(song ?? prefs.Last));
        if (path != null) SetAuditionSong(path);
    }

    void SetAuditionSong(string path) {
        StopPlayer();
        song = path;
        AuditionLabel.Text = "実曲: " + Path.GetFileName(path);
        StartBox.Visibility = Visibility.Visible;
        Refresh();
    }

    void ClearSong(object s, RoutedEventArgs e) {
        StopPlayer();
        song = null;
        AuditionLabel.Text = "試聴: 音色フレーズ（弱 / 中 / 強）";
        StartBox.Visibility = Visibility.Collapsed;
        Refresh();
    }

    void StopPlayer() { player?.Stop(); player?.Dispose(); player = null; sound?.Dispose(); sound = null; }
    void StopAudio(object s, RoutedEventArgs e) { if (previewing) work?.Cancel(); StopPlayer(); }
    void PreviewBefore(object s, RoutedEventArgs e) => Preview(false);
    void PreviewAfter(object s, RoutedEventArgs e) => Preview(true);

    async void Preview(bool corrected) {
        if (work != null || document == null) return;
        var r = GridRows.SelectedItem as Row;
        if (song == null && r == null) return;
        int seconds = 0;
        if (song != null && (!int.TryParse(ClipTime.Text, out seconds) || seconds < 0)) {
            Notify("開始位置は 0 以上の秒数で入力してください。"); return;
        }
        StopPlayer(); var cancel = work = new(); previewing = true; Refresh();
        Notify("試聴用の音声を生成中…");
        try {
            var amp = corrected ? r?.Final : r?.Original;
            bool perceptual = FitModePerceptualRadio.IsChecked == true;
            var key = (document, song == null ? r : null, song == null ? amp : null, song,
                song == null ? 0L : File.GetLastWriteTimeUtc(song).Ticks, seconds, corrected, song == null && perceptual);
            if (!clips.TryGetValue(key, out var bytes)) {
                var stageCache = previewFontCache ??= new FontStageCache();
                bytes = await Task.Run(async () => {
                    using var session = new RenderSession(prefs.Engine, stageCache);
                    if (song != null) return await session.SongClip(document, corrected, song, seconds, cancel.Token);
                    return (await session.Render(document.FontFor(r!), r!, amp, Acoustics.Phrase(r!, perceptual), true, cancel.Token)).Wave!;
                });
                cancel.Token.ThrowIfCancellationRequested();
                if (clips.Count >= 4) clips.Remove(clips.Keys.First());
                clips[key] = bytes;
            }
            cancel.Token.ThrowIfCancellationRequested();
            sound = new MemoryStream(bytes);
            player = new SoundPlayer(sound);
            player.Load();
            player.Play();
            Notify((corrected ? "補正後" : "元の音") + "を試聴中  " +
                (song == null ? r!.Name : $"{Path.GetFileName(song)}（{seconds} 秒から）"));
        } catch (OperationCanceledException) { Notify("試聴を中止しました。"); }
        catch (Exception ex) { Error(ex); }
        finally { previewing = false; work = null; cancel.Dispose(); Refresh(); if (closePending) { closePending = false; Close(); } }
    }

    // --- UI Refresh ---
    void Refresh(bool rowsChanged = false) {
        if (!ready) return;
        bool idle = work == null;
        bool hasDoc = document != null;
        bool hasEngine = File.Exists(prefs.Engine);
        bool hasTable = balance.Table.Count > 0;

        // Header badges & setup drawer readout
        EngineBadge.Background = hasEngine ? OkBg : WarnBg;
        EngineBadgeText.Foreground = hasEngine ? OkFg : WarnFg;
        EngineBadgeText.Text = hasEngine ? "エンジン OK" : "エンジン未設定";
        EnginePathText.Text = hasEngine ? prefs.Engine : "未設定 — timidity.exe を選んでください";

        TableBadge.Background = hasTable ? OkBg : WarnBg;
        TableBadgeText.Foreground = hasTable ? OkFg : WarnFg;
        TableBadgeText.Text = hasTable ? "音量表 OK" : "音量表未設定";
        TablePathText.Text = hasTable ? (balance.TableSource ?? "読み込み済み") : (balance.TableError ?? "未設定");

        string? resolvedNative = CfgLevel.ResolveNativePath(prefs.Engine, string.IsNullOrWhiteSpace(prefs.NativePath) ? null : prefs.NativePath);
        int nativeCount = 0;
        if (resolvedNative != null) {
            try { nativeCount = CfgLevel.LoadNative(prefs.Engine, resolvedNative).Count; } catch { resolvedNative = null; }
        }
        NativeBadge.Background = nativeCount > 0 ? OkBg : NeutralBg;
        NativeBadgeText.Foreground = nativeCount > 0 ? OkFg : NeutralFg;
        NativeBadgeText.Text = nativeCount > 0 ? $"拡張 ON ({nativeCount})" : "拡張: 任意";
        NativePathText.Text = nativeCount > 0 ? $"{Path.GetFileName(resolvedNative)}（{nativeCount} 音色）" : "未設定（通常は不要・バンク0以外も揃える場合のみ）";
        NativeClearBtn.IsEnabled = idle && !string.IsNullOrWhiteSpace(prefs.NativePath);

        ScName.Text = balance.Recording is { } rec
            ? $"登録済み: {rec.Source}（{rec.Levels.Count}/175 音色）"
            : "未登録（通常は vol8p.csv を使用します）";
        UseCapture.IsEnabled = idle && balance.Recording != null;

        PageSwitch.IsEnabled = idle;
        SetupDrawer.IsEnabled = idle;
        CancelBtn.Visibility = ProgressBar.Visibility = idle ? Visibility.Collapsed : Visibility.Visible;
        CancelBtn.IsEnabled = !idle;

        // Inspector controls
        OpenBtn.IsEnabled = idle;
        ScanBtn.IsEnabled = idle && hasDoc && hasEngine && hasTable;
        SaveBtn.IsEnabled = idle && hasDoc;
        SongBtn.IsEnabled = idle && hasDoc;
        PhraseBtn.IsEnabled = idle && song != null;

        if (hasDoc) {
            var rows = document!.Rows;
            string errInfo = inspectReport?.MedianErrorDb is double me ? $" · 中央誤差 {me:0.00} dB" : "";
            Summary.Text = $"{rows.Count} 音色 · 変更 {rows.Count(r => r.Final != r.Original)} · 手動/固定 {rows.Count(r => r.Manual != null || r.KeepOriginal)}{errInfo}";
            if (rowsChanged) GridRows.Items.Refresh();
        } else {
            Summary.Text = "音源を開くと音色一覧が表示されます";
        }

        RefreshQuick();
        Details();
    }

    void Selection(object s, SelectionChangedEventArgs e) { if (ready) Details(); }

    void Details() {
        var r = GridRows.SelectedItem as Row;
        bool ok = r != null && work == null;
        bool canPlay = work == null && document != null && File.Exists(prefs.Engine) && (song != null || r != null);
        BeforeBtn.IsEnabled = AfterBtn.IsEnabled = canPlay;
        ApplyBtn.IsEnabled = HoldBtn.IsEnabled = UndoBtn.IsEnabled = ok;

        SelectedName.Text = r == null ? "音色を選択してください" : $"{r.AddressLabel}   {r.Name}";
        if (r == null) {
            Metrics.Text = "";
            ManualAmp.Text = "";
            return;
        }
        var parts = new List<string> { r.Family };
        string unit = r.AfterIsKWeighted ? "dB (K)" : "dBFS";
        if (r.Input != null) parts.Add(r.AfterIsKWeighted ? $"元音量 {r.Input.Level:0.0} {unit}" : $"元ピーク {r.Input.PeakDb:0.0} {unit}");
        if (r.AfterPeakDb.HasValue) parts.Add($"補正後 {r.AfterPeakDb.Value:0.0} {unit}");
        if (r.TargetDb.HasValue) parts.Add($"SC-88Pro目標 {r.TargetDb.Value:0.0} {unit}");
        if (r.ResidualErrorDb is double err && double.IsFinite(err)) parts.Add($"誤差 {err:+0.00;-0.00;0.00} dB");
        Metrics.Text = string.Join("  ·  ", parts);
        ManualAmp.Text = r.Final?.ToString() ?? "";
    }

    void CancelScan(object s, RoutedEventArgs e) => work?.Cancel();

    void ClosingWindow(object? s, CancelEventArgs e) {
        if (work != null) { closePending = true; work.Cancel(); e.Cancel = true; return; }
        if (!Discard()) { e.Cancel = true; return; }
        StopPlayer();
        previewFontCache?.Dispose();
        previewFontCache = null;
        try { prefs.Save(); } catch (IOException) { }
    }
}
