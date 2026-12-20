using System.ComponentModel;
using System.Globalization;
using System.IO;
using System.Media;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Data;
using Microsoft.Win32;
namespace CfgStudio;

public partial class MainWindow:Window {
    readonly Preferences prefs=Preferences.Load();
    readonly Dictionary<int,PublicSample> publicSamples=PublicSample.Read();
    Cfg? document,reference;
    Balance balance;
    bool ready,dirty,closePending,previewing;
    bool syncingLevelShift;
    CancellationTokenSource? work;
    SoundPlayer? player;
    readonly Dictionary<(Cfg Font,Row? Row,int? Amp,string? Song,long Ticks,int Start,bool Corrected),byte[]> clips=[];
    string? song;
    MemoryStream? sound;
    const string Filter="SoundFont と設定 (*.sf2;*.cfg)|*.sf2;*.cfg|SoundFont (*.sf2)|*.sf2|TiMidity 設定 (*.cfg)|*.cfg";
    public MainWindow(string[] inputs) {
        InitializeComponent();
        prefs.LevelShiftDb=CfgLevel.SanitizeLevelShift(prefs.LevelShiftDb);
        syncingLevelShift=true;
        LevelShift.Text=FormatLevelShift(prefs.LevelShiftDb);
        QuickLevelShift.Text=FormatLevelShift(prefs.LevelShiftDb);
        syncingLevelShift=false;
        UpdateLevelShiftHint();
        var area = SystemParameters.WorkArea;
        MinWidth = Math.Min(MinWidth, area.Width);
        MinHeight = Math.Min(MinHeight, area.Height);
        Width = Math.Min(Width, area.Width);
        Height = Math.Min(Height, area.Height);
        DropArea.SizeChanged += (_, _) => DropIcon.Visibility = DropArea.ActualHeight >= 230 ? Visibility.Visible : Visibility.Collapsed;
        balance=NewBalance();Strength.Value=Math.Clamp(prefs.Strength*100,0,100);
        UseCapture.IsChecked=prefs.UseCapture;Modes.SelectedIndex=Math.Clamp(prefs.Mode,0,3);ready=true;
        FileList.ItemsSource=queue;
        Refresh();
        if(inputs.Length>0)AddFiles(inputs);
        else Notify("SF2 または CFG を選んでください。");
    }
    Balance NewBalance(){
        var result=new Balance(prefs.Engine);
        try{result.SetRecording(Sc88Recording.Load(Sc88Recording.Installed));}
        catch(Exception ex) when(ex is IOException or InvalidDataException or System.Text.Json.JsonException or UnauthorizedAccessException){ScName.ToolTip=ex.Message;}
        return result;
    }
    void SaveCalibration(object s,RoutedEventArgs e){
        var dlg=new SaveFileDialog(){Title="SC-88Proで鳴らす測定MIDI",Filter="MIDI|*.mid",FileName="SC-88Pro-calibration-v1.mid"};
        if(dlg.ShowDialog(this)!=true)return;
        try{Sc88Calibration.WriteMidi(dlg.FileName);Notify("測定MIDIを保存しました。1回の固定利得で全曲をステレオ48 kHz WAVに録音してください。");}catch(Exception ex){Error(ex);}
    }
    async void OpenCalibration(object s,RoutedEventArgs e){
        var path=Pick("測定MIDIを通して録音した48 kHz WAV","PCM WAV|*.wav");
        if(path==null||work!=null)return;
        StopPlayer();var cancel=work=new();Refresh();ProgressBar.Maximum=175;ProgressBar.Value=0;
        var progress=new Progress<int>(n=>{if(work==cancel){ProgressBar.Value=n;Notify($"SC-88Pro基準を測定中   {n} / 175");}});
        try{
            var result=await Task.Run(()=>Sc88Calibration.Analyze(path,Path.GetFileName(path),cancel.Token,progress));
            cancel.Token.ThrowIfCancellationRequested();result.Save(Sc88Recording.Installed);balance.SetRecording(result);
            UseCapture.IsChecked=true;Recalculate();dirty=document?.Rows.Any(r=>r.Input!=null)==true;
            Notify($"録音基準を保存   {result.Levels.Count}/175音色　開始・終了の利得差 {result.MarkerGainDifferenceDb:+0.0;-0.0;0.0} dB");
        }catch(OperationCanceledException){Notify("録音の測定を中止しました。");}catch(Exception ex){Error(ex);}
        finally{work=null;cancel.Dispose();Refresh();if(closePending){closePending=false;Close();}}
    }
    void Notify(string text){StatusText.Text=text;StatusText.ToolTip=text;}
    static string FormatLevelShift(double value) =>
        Math.Abs(value-Math.Round(value))<1e-9 ? value.ToString("0.0",CultureInfo.InvariantCulture)
            : value.ToString("0.##",CultureInfo.InvariantCulture);
    static bool TryParseLevelShift(string? text,out double value){
        string raw=(text??"").Trim();
        if(raw.Length==0){value=0;return true;}
        raw=raw.Replace(',','.');
        if(!double.TryParse(raw,NumberStyles.Float,CultureInfo.InvariantCulture,out value) ||
           !double.IsFinite(value) || value<CfgLevel.MinLevelShiftDb || value>CfgLevel.MaxLevelShiftDb)
            return false;
        return true;
    }
    void UpdateLevelShiftHint(){
        if(LevelShiftHint==null)return;
        double shift=CfgLevel.SanitizeLevelShift(prefs.LevelShiftDb);
        LevelShiftHint.Text=$"現在: {CfgLevel.TargetLufs(shift):0.00} LUFS（フル構成） / {CfgLevel.TargetAnchorDb(shift):+0.00;-0.00;0.00} dB（一部構成）";
    }
    void LevelShiftChanged(object s,TextChangedEventArgs e)=>SyncLevelShift(LevelShift);
    void QuickLevelShiftChanged(object s,TextChangedEventArgs e)=>SyncLevelShift(QuickLevelShift);
    void SyncLevelShift(TextBox source){
        if(!ready||syncingLevelShift)return;
        if(!TryParseLevelShift(source.Text,out double value))return;
        prefs.LevelShiftDb=value;
        try{prefs.Save();}catch(IOException){}
        syncingLevelShift=true;
        var other=ReferenceEquals(source,LevelShift)?QuickLevelShift:LevelShift;
        if(other!=null)other.Text=FormatLevelShift(value);
        syncingLevelShift=false;
        UpdateLevelShiftHint();
    }
    bool TryGetLevelShift(TextBox source,out double value){
        if(TryParseLevelShift(source.Text,out value)){
            prefs.LevelShiftDb=value;
            try{prefs.Save();}catch(IOException){}
            UpdateLevelShiftHint();
            return true;
        }
        string message=$"全体音量の基準は {CfgLevel.MinLevelShiftDb:0.#}〜+{CfgLevel.MaxLevelShiftDb:0.#} dB の数値で入力してください。";
        Notify(message);source.Focus();source.SelectAll();value=0;return false;
    }
    bool Discard()=>!dirty||MessageBox.Show(this,"書き出していない補正があります。閉じてもよいですか？","SynthDeck CFG Studio",MessageBoxButton.YesNo,MessageBoxImage.Question)==MessageBoxResult.Yes;
    string? Pick(string title,string filter,string? dir=null){
        var dlg=new OpenFileDialog(){Title=title,Filter=filter,CheckFileExists=true};
        if(dir!=null&&Directory.Exists(dir))dlg.InitialDirectory=dir;
        return dlg.ShowDialog(this)==true?dlg.FileName:null;
    }
    void LoadFile(string path,bool asRef) {
        if(work!=null||(!asRef&&!Discard()))return;
        try {
            path=Path.GetFullPath(path);
            string? sf=null;
            if(Path.GetExtension(path).Equals(".cfg",StringComparison.OrdinalIgnoreCase)&&Cfg.NearbyFonts(path).Count==0){
                sf=Pick("このCFGが参照するSF2を選択","SoundFont|*.sf2",Path.GetDirectoryName(path));if(sf==null)return;
            }
            var doc=App.OpenDoc(path,sf);
            bool restored=false;
            StopPlayer();clips.Clear();
            if(asRef) {
                reference=doc;RefName.Text=Path.GetFileName(path);RefName.ToolTip=path;
                if(document!=null)foreach(var r in document.Rows)r.Reference=null;
                Modes.SelectedIndex=1;
            } else {
                document=doc;prefs.Last=path;dirty=false;
                reference=null;RefName.Text="基準音源は未選択";RefName.ToolTip=null;
                if(MeasurementSession.Restore(MeasurementSession.Last,prefs.Engine,doc,out var paired)){
                    reference=paired;RefName.Text=paired==null?"基準音源は未選択":Path.GetFileName(paired.Template??paired.Font.Path);
                    RefName.ToolTip=paired?.Font.Path;restored=true;
                }
                SourceName.Text=(doc.LoadedFonts.Count>1?$"{doc.LoadedFonts.Count} 音源":Path.GetFileName(doc.Font.Path))+(doc.Template!=null?"   /   "+Path.GetFileName(doc.Template):"   /   SF2から新規作成");
                SourceName.ToolTip=path;
                Search.Clear();GridRows.ItemsSource=doc.Rows;
                CollectionViewSource.GetDefaultView(doc.Rows).Filter=Matches;
                GridRows.SelectedIndex=doc.Rows.Count>0?0:-1;
            }
            Recalculate();Notify(asRef?"基準音源を変更しました。「全音色を測定」で比較できます。":
                $"{doc.Rows.Count} 行を読み込みました。"+(restored?"前回の測定を復元。":"")+(doc.Skipped>0?$"対象外の割当 {doc.Skipped} 行を原文保持。":"")+(doc.Relinked>0?$"移動済みの音源参照 {doc.Relinked} 行を再接続。":""));
        }catch(Exception ex){Error(ex);}
    }
    void Error(Exception e){Notify(e.Message);MessageBox.Show(this,e.Message,"SynthDeck CFG Studio",MessageBoxButton.OK,MessageBoxImage.Information);}
    void OpenInput(object s,RoutedEventArgs e){var p=Pick("編集するSF2またはCFG",Filter,Path.GetDirectoryName(prefs.Last));if(p!=null)LoadFile(p,false);}
    void OpenReference(object s,RoutedEventArgs e){var p=Pick("比較に使用するSF2またはCFG",Filter,Path.GetDirectoryName(prefs.Last));if(p!=null)LoadFile(p,true);}
    void ShowSetup(object s, RoutedEventArgs e) {
        MessageBox.Show(this,
            "1. 信頼できる配布元から Windows 用の TiMidity++ を用意します。\n" +
            "2. 音量表の data030403.zip をそのまま timidity.exe の隣に置きます。\n" +
            "3. 「エンジン設定」でその timidity.exe を選びます。\n\n" +
            "入手先と拡張音色の設定は、同梱の README.md にあります。",
            "初回の準備", MessageBoxButton.OK, MessageBoxImage.Information);
    }
    void SetEngine(object s,RoutedEventArgs e){
        var p=Pick("測定に使用する timidity.exe","TiMidity++|timidity*.exe|実行ファイル|*.exe",Path.GetDirectoryName(prefs.Engine));
        if(p==null)return;
        StopPlayer();clips.Clear();prefs.Engine=p;balance=NewBalance();
        if(document!=null)foreach(var r in document.Rows){r.Input=r.At100=r.Reference=r.Verified=null;r.Proposed=null;r.Detail="未測定";}
        Recalculate();Notify("測定エンジンを変更しました。");
    }
    bool Matches(object item){var r=(Row)item;string q=Search.Text.Trim();return q==""||new[]{r.Name,r.Family,r.AddressLabel,r.Status,r.DisplayBasis}.Any(t=>t.Contains(q,StringComparison.OrdinalIgnoreCase));}
    void FilterChanged(object s,TextChangedEventArgs e){if(ready&&document!=null)CollectionViewSource.GetDefaultView(document.Rows).Refresh();}
    void OptionsChanged(object s,RoutedEventArgs e){if(!ready)return;Recalculate();if(document?.Rows.Any(r=>r.Input!=null)==true)dirty=true;}
    void Recalculate(){clips.Clear();balance.UseRecording=UseCapture.IsChecked==true;if(document!=null)balance.Suggest(document.Rows,(Profile)Modes.SelectedIndex,Strength.Value/100,Limit.Value);Refresh(rowsChanged:true);}
    void Refresh(bool rowsChanged=false){
        if(!ready)return;
        bool idle=work==null, has=document!=null;
        RefreshQuick();
        PageSwitch.IsEnabled=idle;
        CancelBtn.Visibility=ProgressBar.Visibility=idle?Visibility.Collapsed:Visibility.Visible;
        OpenBtn.IsEnabled=EngineBtn.IsEnabled=RefBtn.IsEnabled=Modes.IsEnabled=Strength.IsEnabled=Limit.IsEnabled=idle;
        BasisCol.Visibility=Modes.SelectedIndex==3?Visibility.Visible:Visibility.Collapsed;
        ScPanel.Visibility=Modes.SelectedIndex==3?Visibility.Visible:Visibility.Collapsed;
        ScPanel.IsEnabled=idle;UseCapture.IsEnabled=balance.Recording!=null;
        RefBtn.Visibility=RefName.Visibility=Modes.SelectedIndex==3?Visibility.Collapsed:Visibility.Visible;
        ScName.Text=balance.Recording is {} rec?$"録音　{rec.Source}（{rec.Levels.Count}/175）":"録音基準は未登録";
        bool needsTable=Modes.SelectedIndex==2||Modes.SelectedIndex==3&&!(balance.UseRecording&&balance.Recording!=null);
        SaveBtn.IsEnabled=has&&idle;
        PreciseBtn.IsEnabled=has&&idle&&File.Exists(prefs.Engine)&&balance.Table.Count>0;
        AlignLevelCheck.IsEnabled=has&&idle;
        LevelBtn.IsEnabled=has&&idle&&File.Exists(prefs.Engine)&&balance.Table.Count>0;
        ScanBtn.IsEnabled=has&&idle&&File.Exists(prefs.Engine)&&(Modes.SelectedIndex!=1||reference!=null)&&(!needsTable||balance.Table.Count>0);
        CancelBtn.IsEnabled=!idle;
        Percent.Text=$"{Strength.Value:0} %";LimitText.Text=$"±{Limit.Value:0} dB";
        CheckBtn.IsEnabled=idle&&document?.Rows.Any(r=>r.Input!=null)==true;
        SongBtn.IsEnabled=has&&idle;PhraseBtn.IsEnabled=idle&&song!=null;
        ModeHint.Text=Modes.SelectedIndex switch {
            0=>"同じ楽器群の中央値から 2 dB を超えて離れた音色を調整します。",
            1=>"基準音源と同じ音を鳴らし、旋律とドラムをそれぞれ比較します。",
            2=>$"旧方式で SC-88Pro の測定表（{balance.Table.Count:N0} 項目）と比較します。",
            _=>balance.Recording!=null&&balance.UseRecording
                ?"録音した弱・中・強の音量に合わせます。"
                :"基準表で旋律128音色とドラム47鍵を比較します。録音は任意です。"
        };
        if(has){var rows=document!.Rows;Summary.Text=$"{rows.Count} 音色   /   測定 {rows.Count(r=>r.Input!=null)}\n変更 {rows.Count(r=>r.Final!=r.Original)}   /   手動 {rows.Count(r=>r.Manual!=null||r.KeepOriginal)}";if(rowsChanged)GridRows.Items.Refresh();}
        else Summary.Text="音源を開くと割当を表示します。";
        if(needsTable&&balance.TableError!=null)ModeHint.Text=balance.TableError;
        Details();
    }
    void Selection(object s,SelectionChangedEventArgs e){if(ready)Details();}
    void Details(){
        var r=GridRows.SelectedItem as Row;bool ok=r!=null&&work==null;
        BeforeBtn.IsEnabled=AfterBtn.IsEnabled=ApplyBtn.IsEnabled=HoldBtn.IsEnabled=UndoBtn.IsEnabled=ok;
        RefPlayBtn.Visibility=Modes.SelectedIndex==3?Visibility.Collapsed:Visibility.Visible;
        RefPlayBtn.IsEnabled=ok&&Modes.SelectedIndex!=3&&reference?.Rows.Any(a=>a.Addr==r!.Addr)==true;
        PublicComparison.Visibility=Visibility.Collapsed;
        if(Modes.SelectedIndex==3 && r?.Addr is { Drum:false,Bank:0 } a && publicSamples.TryGetValue(a.Number,out var pub)){
            string old=balance.Table.TryGetValue((0,0),out var piano)&&balance.Table.TryGetValue((0,a.Number),out var inv)
                ?$"　旧表 {20*Math.Log10(piano/inv):+0.0;-0.0;0.0} dB":"";
            PublicComparison.Text=$"{pub.Name}（Piano 1比）　公開録音 {pub.RelativePeak:+0.0;-0.0;0.0} dB{old}";
            PublicComparison.Visibility=Visibility.Visible;
        }
        SelectedName.Text=r==null?"音色を選択":r.AddressLabel+"   "+r.Name;
        Metrics.Text=r==null?"":r.Input==null?$"{r.Family}  ·  {r.Status}":$"{r.Family}  ·  K加重 {r.Level} dB  ·  ピーク {r.Peak} dBFS  ·  弱/中/強 {string.Join(" / ",r.Input.Bands.Select(b=>b.ToString("0.0")))}";
        BasisInfo.Text=r?.DisplayBasis=="同じ音から継承"?r.Detail:"";
        BasisInfo.Visibility=BasisInfo.Text.Length>0?Visibility.Visible:Visibility.Collapsed;
        Metrics.ToolTip=r?.Detail;
        if(r?.Verified!=null&&r.VerifiedAmp==r.Final)Metrics.Text+=$"  ·  検算 {r.Verified.Level:0.0} dB / ピーク {r.Verified.PeakDb:0.0} dBFS";
        ManualAmp.Text=r?.Final?.ToString()??"";
    }
    async void StartScan(object s,RoutedEventArgs e){
        if(work!=null||document==null)return;
        StopPlayer();var cancel=work=new();
        ProgressBar.Maximum=document.Rows.Count;ProgressBar.Value=0;
        var prog=new Progress<(int Done,string Name)>(p=>{if(work==cancel){ProgressBar.Value=p.Done;Notify($"測定中   {p.Done} / {ProgressBar.Maximum}    {p.Name}");}});
        Refresh();
        try{
            var src=document;
            var measured=await Task.Run(async()=>{
                var copy=src.Template!=null?src.Reimport(src.Template):Cfg.FromFont(src.Font);
                using var session=new RenderSession(prefs.Engine);
                await Balance.Scan(copy,reference,session,prog,cancel.Token);return copy;
            });
            // Only commit a complete pass for the same mapping; keep hand edits intact on cancel.
            if(measured.Rows.Count!=src.Rows.Count || !measured.Rows.Zip(src.Rows).All(p=>p.First.Addr==p.Second.Addr&&p.First.Preset==p.Second.Preset&&p.First.Options==p.Second.Options&&p.First.Original==p.Second.Original&&p.First.SourceKey==p.Second.SourceKey))
                throw new IOException("測定中にCFGが変更されました。開き直してください。");
            for(int i=0;i<src.Rows.Count;i++){var r=src.Rows[i];var m=measured.Rows[i];r.Input=m.Input;r.At100=m.At100;r.Reference=m.Reference;r.Verified=null;r.Detail=m.Detail;}
            Recalculate();dirty=true;Notify($"測定完了   {src.Rows.Count(r=>r.Input!=null)} / {src.Rows.Count} 音色。補正案は試聴してから書き出せます。");
            SaveMeasurement(src);
        }catch(OperationCanceledException){Notify("測定を中止しました。前回の結果を保持しています。");}catch(Exception ex){Error(ex);}
        finally{work=null;cancel.Dispose();Refresh();if(closePending){closePending=false;Close();}}
    }
    async void ExportPrecise(object sender,RoutedEventArgs e){
        if(document==null||work!=null)return;
        if(!TryGetLevelShift(LevelShift,out double levelShift))return;
        var doc=document;
        var src=doc.Template??doc.Font.Path;
        var dlg=new SaveFileDialog{Title="SC-88Pro 精密調整CFG",Filter="TiMidity CFG|*.cfg",InitialDirectory=Path.GetDirectoryName(src),
            FileName=Path.GetFileNameWithoutExtension(src)+"_Precise.cfg",DefaultExt=".cfg",AddExtension=true};
        if(dlg.ShowDialog(this)!=true)return;
        var cancel=work=new();StopPlayer();Refresh();ProgressBar.Value=0;
        var prog=new Progress<(int Done,int Total,string Phase)>(p=>{
            if(work!=cancel)return;
            ProgressBar.Maximum=Math.Max(1,p.Total);
            ProgressBar.Value=p.Done;
            Notify(p.Total>0?$"{p.Phase}   {p.Done}/{p.Total}":p.Phase);
        });
        try{
            bool align=AlignLevelCheck.IsChecked==true;
            var result=await Task.Run(()=>PrecisionFit.Export(doc,prefs.Engine,dlg.FileName,prog,cancel.Token,
                align?CfgLevel.TargetAnchorDb(levelShift):null,!align,true,
                align?CfgLevel.TargetLufs(levelShift):null));
            Notify($"精密CFGを保存   測定 {result.Measured} 行・変更 {result.Changed} 行・全体調整 {result.MasterShift:+0.0;-0.0;0.0} dB ({result.LevelMode})   {dlg.FileName}");
        }catch(OperationCanceledException){Notify("精密調整を中止しました。");}catch(Exception ex){Error(ex);}
        finally{work=null;cancel.Dispose();Refresh();if(closePending){closePending=false;Close();}}
    }
    async void ExportLevelAligned(object sender,RoutedEventArgs e){
        if(document==null||work!=null)return;
        if(!TryGetLevelShift(LevelShift,out double levelShift))return;
        var doc=document;
        var src=doc.Template??doc.Font.Path;
        var dlg=new SaveFileDialog{Title="全体音量を揃えたCFG",Filter="TiMidity CFG|*.cfg",InitialDirectory=Path.GetDirectoryName(src),
            FileName=Path.GetFileNameWithoutExtension(src)+"_Level.cfg",DefaultExt=".cfg",AddExtension=true};
        if(dlg.ShowDialog(this)!=true)return;
        var cancel=work=new();StopPlayer();Refresh();ProgressBar.Value=0;
        var prog=new Progress<(int Done,int Total,string Phase)>(p=>{
            if(work!=cancel)return;
            ProgressBar.Maximum=Math.Max(1,p.Total);ProgressBar.Value=Math.Min(ProgressBar.Maximum,p.Done);
            Notify($"{p.Phase}   {p.Done}/{Math.Max(1,p.Total)}");
        });
        try{
            var result=await Task.Run(()=>CfgLevel.Align(doc,prefs.Engine,dlg.FileName,prog,cancel.Token,
                CfgLevel.TargetAnchorDb(levelShift),CfgLevel.TargetLufs(levelShift)));
            string limited=result.PeakLimited?"・ピーク余裕のため上限":"";
            string unit=result.Metric=="LUFS"?"LUFS":"dB";
            Notify($"全体音量を揃えて保存   {unit} {result.SourceAnchor:0.0} → {result.TargetAnchor:0.0}"+
                $"・調整 {result.AppliedShift:+0.0;-0.0;0.0} dB・{result.Shifted} 行{limited}   {dlg.FileName}");
        }catch(OperationCanceledException){Notify("全体音量の調整を中止しました。");}catch(Exception ex){Error(ex);}
        finally{work=null;cancel.Dispose();Refresh();if(closePending){closePending=false;Close();}}
    }
    void CancelScan(object s,RoutedEventArgs e)=>work?.Cancel();
    void SaveMeasurement(Cfg doc) {
        try{MeasurementSession.Save(MeasurementSession.Last,prefs.Engine,doc,reference);}
        catch(Exception ex) when(ex is IOException or UnauthorizedAccessException){Notify("測定結果は画面にあります。履歴保存に失敗しました: "+ex.Message);}
    }
    async void CheckOutput(object s,RoutedEventArgs e) {
        if(work!=null||document==null)return;
        var doc=document;var cancel=work=new();StopPlayer();Refresh();ProgressBar.Value=0;
        var rows=doc.Rows.Where(r=>r.Input!=null).ToList();ProgressBar.Maximum=rows.Count;
        try {
            await Task.Run(async()=>{
                using var render=new RenderSession(prefs.Engine);
                int n=0;
                foreach(var r in rows) {
                    cancel.Token.ThrowIfCancellationRequested();
                    var amp=r.Final;
                    Reading? reading=r.Input;
                    if(amp!=r.Original)
                        reading=amp==0?null:(await render.Render(doc.FontFor(r),r,amp,Acoustics.Phrase(r),false,cancel.Token)).Reading;
                    await Dispatcher.InvokeAsync(()=>{
                        r.Verified=reading;
                        r.VerifiedAmp=amp;
                        ProgressBar.Value=++n;
                        Notify($"実音で検算中   {n} / {rows.Count}");
                    });
                }
            });
            Notify($"検算完了   差が1 dB超 {rows.Count(r=>r.Status=="検算差あり")} 件   /   ピーク注意 {rows.Count(r=>r.Status=="ピーク注意")} 件");
            SaveMeasurement(doc);
        }catch(OperationCanceledException){Notify("検算を中止しました。");}catch(Exception ex){Error(ex);}
        finally{work=null;cancel.Dispose();Refresh(rowsChanged:true);if(closePending){closePending=false;Close();}}
    }
    void PickSong(object s,RoutedEventArgs e) {
        var path=Pick("実曲で聴き比べる","MIDI|*.mid;*.midi;*.kar",Path.GetDirectoryName(song??prefs.Last));
        if(path==null)return;StopPlayer();song=path;AuditionLabel.Text=Path.GetFileName(path);StartBox.Visibility=Visibility.Visible;Refresh();
    }
    void ClearSong(object s,RoutedEventArgs e){StopPlayer();song=null;AuditionLabel.Text="音色フレーズ  ·  弱 / 中 / 強";StartBox.Visibility=Visibility.Collapsed;Refresh();}
    void ApplyManual(object s,RoutedEventArgs e){
        if(GridRows.SelectedItem is not Row r)return;
        if(!int.TryParse(ManualAmp.Text,out var n)||n<0||n>800){Notify("amp は0〜800の整数で指定してください。");return;}
        r.KeepOriginal=false;r.Manual=n;dirty=true;Recalculate();
    }
    void HoldOriginal(object s,RoutedEventArgs e){if(GridRows.SelectedItem is Row r){r.Manual=null;r.KeepOriginal=true;dirty=true;Recalculate();}}
    void UndoManual(object s,RoutedEventArgs e){if(GridRows.SelectedItem is Row r){r.Manual=null;r.KeepOriginal=false;dirty=true;Recalculate();}}
    async void SaveCfg(object s,RoutedEventArgs e){
        if(document==null||work!=null)return;
        bool align=AlignLevelCheck.IsChecked==true;
        double levelShift=0;
        if(align&&!TryGetLevelShift(LevelShift,out levelShift))return;
        string src=document.Template??document.Font.Path;
        var dlg=new SaveFileDialog(){Title="補正したCFGを書き出す",Filter="TiMidity CFG|*.cfg",InitialDirectory=Path.GetDirectoryName(src),FileName=Path.GetFileNameWithoutExtension(src)+"_Studio.cfg",DefaultExt="cfg",AddExtension=true};
        if(dlg.ShowDialog(this)!=true)return;
        if(!align){
            try{document.Save(dlg.FileName);dirty=false;Notify("書き出し完了   "+dlg.FileName);}catch(Exception ex){Error(ex);}
            return;
        }
        var doc=document;var cancel=work=new();StopPlayer();Refresh();ProgressBar.Value=0;
        var prog=new Progress<(int Done,int Total,string Phase)>(p=>{
            if(work!=cancel)return;
            ProgressBar.Maximum=Math.Max(1,p.Total);ProgressBar.Value=Math.Min(ProgressBar.Maximum,p.Done);
            Notify($"{p.Phase}   {p.Done}/{Math.Max(1,p.Total)}");
        });
        try{
            var result=await Task.Run(()=>CfgLevel.Align(doc,prefs.Engine,dlg.FileName,prog,cancel.Token,
                CfgLevel.TargetAnchorDb(levelShift),CfgLevel.TargetLufs(levelShift)));
            dirty=false;
            string limited=result.PeakLimited?"・ピーク余裕のため上限":"";
            string unit=result.Metric=="LUFS"?"LUFS":"dB";
            Notify($"書き出し完了   {unit} {result.SourceAnchor:0.0} → {result.TargetAnchor:0.0}・調整 {result.AppliedShift:+0.0;-0.0;0.0} dB{limited}   {dlg.FileName}");
        }catch(OperationCanceledException){Notify("書き出しを中止しました。");}catch(Exception ex){Error(ex);}
        finally{work=null;cancel.Dispose();Refresh();if(closePending){closePending=false;Close();}}
    }
    void StopPlayer(){player?.Stop();player?.Dispose();player=null;sound?.Dispose();sound=null;}
    void StopAudio(object s,RoutedEventArgs e){if(previewing)work?.Cancel();StopPlayer();}
    void PreviewBefore(object s,RoutedEventArgs e)=>Preview(0);
    void PreviewAfter(object s,RoutedEventArgs e)=>Preview(1);
    void PreviewReference(object s,RoutedEventArgs e)=>Preview(2);
    async void Preview(int mode){
        if(work!=null||document==null||GridRows.SelectedItem is not Row r)return;
        var font=mode==2?reference!:document;
        var entry=mode==2?font.Rows.FirstOrDefault(x=>x.Addr==r.Addr):r;
        if(entry==null){Notify("基準音源に同じ音色がありません。");return;}
        var amp=mode==1?r.Final:entry.Original;
        int seconds=0;if(song!=null&&(!int.TryParse(ClipTime.Text,out seconds)||seconds<0)){Notify("開始位置を0以上の秒数で入力してください。");return;}
        StopPlayer();var cancel=work=new();previewing=true;Refresh();Notify("試聴用フレーズを生成中…");
        try{
            // One clip per A/B/reference audition. Swapping the same two versions should be immediate.
            var key=(font,song==null?r:null,song==null?amp:null,song,song==null?0:File.GetLastWriteTimeUtc(song).Ticks,seconds,mode==1);
            if(!clips.TryGetValue(key,out var bytes)){
                bytes=await Task.Run(async()=>{
                    using var session=new RenderSession(prefs.Engine);
                    if(song!=null)return await session.SongClip(font,mode==1,song,seconds,cancel.Token);
                    return (await session.Render(font.FontFor(entry),entry,amp,Acoustics.Phrase(r),true,cancel.Token)).Wave!;
                });
                cancel.Token.ThrowIfCancellationRequested();
                if(clips.Count>=3)clips.Remove(clips.Keys.First());
                clips[key]=bytes;
            }
            cancel.Token.ThrowIfCancellationRequested();sound=new MemoryStream(bytes);player=new SoundPlayer(sound);player.Load();player.Play();
            Notify((mode==2?"基準音":mode==1?"補正後":"元の音")+"を試聴中   "+(song==null?r.Name:Path.GetFileName(song)+$"   {seconds} 秒から"));
        }catch(OperationCanceledException){Notify("試聴を中止しました。");}catch(Exception ex){Error(ex);}
        finally{previewing=false;work=null;cancel.Dispose();Refresh();if(closePending){closePending=false;Close();}}
    }
    void ClosingWindow(object? s,CancelEventArgs e){
        if(work!=null){closePending=true;work.Cancel();e.Cancel=true;return;}
        if(!Discard()){e.Cancel=true;return;}StopPlayer();prefs.Strength=Strength.Value/100;
        prefs.Mode=Modes.SelectedIndex;prefs.UseCapture=UseCapture.IsChecked==true;try{prefs.Save();}catch(IOException){}
    }
}
