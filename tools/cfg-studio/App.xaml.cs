using System.IO;
using System.Windows;
using System.Text.Json;
using System.Globalization;
namespace CfgStudio;

sealed class Preferences {
    public string Engine {get;set;}="";
    public string TablePath {get;set;}="";
    public string NativePath {get;set;}="";
    public string Last {get;set;}="";
    public double Strength {get;set;}=.6;
    public int Mode {get;set;}=3;
    public bool UseCapture {get;set;}=false;
    public bool CombineMultiple {get;set;}=true;
    public double LevelShiftDb {get;set;}=0;
    public string FitMode {get;set;}="peak";
    public static string FilePath=>Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"SynthDeck CFG Studio","settings.json");
    public static Preferences Load(){try{var p=JsonSerializer.Deserialize<Preferences>(File.ReadAllText(FilePath))??new();p.LevelShiftDb=CfgLevel.SanitizeLevelShift(p.LevelShiftDb);return p;}catch{return new();}}
    public void Save(){
        Directory.CreateDirectory(Path.GetDirectoryName(FilePath)!);
        string temp=FilePath+"."+Guid.NewGuid().ToString("N");try{File.WriteAllText(temp,JsonSerializer.Serialize(this));File.Move(temp,FilePath,true);}finally{File.Delete(temp);}
    }
}
public partial class App:Application {
    internal static Cfg OpenDoc(string path,string? sf=null) {
        path=Path.GetFullPath(path);
        if(path.EndsWith(".sf2",StringComparison.OrdinalIgnoreCase))return Cfg.FromFont(SoundFont.Open(path));
        if(path.EndsWith(".sf3",StringComparison.OrdinalIgnoreCase))
            throw new InvalidDataException("SF3（Ogg 圧縮 SoundFont）は TiMidity++ 測定エンジン非対応のため CFG を生成できません。Polyphone 等で SF2 に変換してから読み込んでください。");
        if(!path.EndsWith(".cfg",StringComparison.OrdinalIgnoreCase))throw new InvalidDataException("SF2 または CFG を選んでください。");
        if(sf!=null)return Cfg.Import(SoundFont.Open(sf),path);
        if(Cfg.HasExpandableDirectives(path)) {
            var expandedFirst=Cfg.TryImportExpandedSources(path);
            if(expandedFirst!=null)return expandedFirst;
        }
        var files=Cfg.NearbyFonts(path);
        if(files.Count>0)return Cfg.Import(files.Select(SoundFont.Open).ToList(),path);
        var expanded=Cfg.TryImportExpandedSources(path);
        if(expanded!=null)return expanded;
        throw new FileNotFoundException("参照先の SF2 が見つかりません。CFG と同じフォルダーに SF2 を置くか、SF2 ファイルを直接選んでください。");
    }
    internal static Cfg OpenCombinedFonts(IReadOnlyList<string> paths) => OpenCombinedSources(paths);
    internal static Cfg OpenCombinedSources(IReadOnlyList<string> paths, IReadOnlyDictionary<string,string>? sfOverrides=null, IReadOnlyDictionary<string,Cfg>? preloadedDocs=null) {
        if(paths.Count==0)throw new InvalidDataException("SF2 または CFG ファイルを選んでください。");
        var docs=new List<Cfg>(paths.Count);
        foreach(string raw in paths){
            string full=Path.GetFullPath(raw);
            if(preloadedDocs!=null && preloadedDocs.TryGetValue(full,out var preloaded)){
                docs.Add(preloaded);
                continue;
            }
            if(full.EndsWith(".sf3",StringComparison.OrdinalIgnoreCase))
                throw new InvalidDataException($"SF3 は非対応です（{Path.GetFileName(full)}）。SF2 に変換してから重ねてください。");
            if(!full.EndsWith(".sf2",StringComparison.OrdinalIgnoreCase) && !full.EndsWith(".cfg",StringComparison.OrdinalIgnoreCase))
                throw new InvalidDataException($"重ね合わせ統合は SF2 / CFG ファイルで行えます（非対応: {Path.GetFileName(full)}）。");
            string? sf=sfOverrides!=null && sfOverrides.TryGetValue(full,out var chosen)?chosen:null;
            docs.Add(OpenDoc(full,sf));
        }
        return Cfg.Combine(docs);
    }
    protected override async void OnStartup(StartupEventArgs e) {
        base.OnStartup(e);
        if(!e.Args.Contains("--batch")){
            // Partial hardware redraws leave stale control surfaces on some Windows desktops.
            // Set this before creating any HWND, so drop-downs use the same renderer.
            System.Windows.Media.RenderOptions.ProcessRenderMode = System.Windows.Interop.RenderMode.SoftwareOnly;
            var win=new MainWindow(e.Args.Where(File.Exists).ToArray());MainWindow=win;win.Show();return;
        }
        ShutdownMode=ShutdownMode.OnExplicitShutdown;
        string? Arg(string n){int i=Array.IndexOf(e.Args,n);return i>=0&&i+1<e.Args.Length?e.Args[i+1]:null;}
        string? report=Arg("--report");
        static void WriteReportText(string path,string text){
            string full=Path.GetFullPath(path);
            if(Path.GetDirectoryName(full) is string dir)Directory.CreateDirectory(dir);
            File.WriteAllText(full,text);
        }
        try{
            await Task.Run(async()=>{
                if(Arg("--export-calibration") is string midi){
                    if(File.Exists(midi))throw new IOException("出力先が存在します。");
                    Sc88Calibration.WriteMidi(midi);return;
                }
                if(Arg("--analyze-calibration") is string wav){
                    string dest=Arg("--out")??throw new ArgumentException("基準の保存先 --out を指定してください。");
                    if(File.Exists(dest))throw new IOException("出力先が存在します。");
                    Sc88Calibration.Analyze(wav,Arg("--source-label")??Path.GetFileName(wav),CancellationToken.None).Save(dest);return;
                }
                if(Arg("--export-reference-mix") is string referenceMidi){
                    if(File.Exists(referenceMidi))throw new IOException("出力先が存在します。");
                    ReferenceMix.WriteMidi(referenceMidi);return;
                }
                List<string> AllArgs(string n){
                    var list=new List<string>();
                    for(int i=0;i+1<e.Args.Length;i++)if(e.Args[i]==n)list.Add(e.Args[i+1]);
                    return list;
                }
                var inputArgs=AllArgs("--input");
                if(inputArgs.Count==0)throw new ArgumentException("--input を指定してください。");
                var doc=inputArgs.Count>1||e.Args.Contains("--combine")?OpenCombinedSources(inputArgs):OpenDoc(inputArgs[0],Arg("--sf"));
                var savedPrefs=Preferences.Load();
                string engine=Arg("--engine")??savedPrefs.Engine;
                string? tableArg=Arg("--table")??(string.IsNullOrWhiteSpace(savedPrefs.TablePath)?null:savedPrefs.TablePath);
                string? nativeArg=Arg("--native")??(string.IsNullOrWhiteSpace(savedPrefs.NativePath)?null:savedPrefs.NativePath);
                if(!File.Exists(engine))throw new FileNotFoundException("測定用の timidity.exe を --engine で指定してください。",engine);
                engine=Path.GetFullPath(engine);
                double? ParseFiniteArg(string name,double min,double max){
                    int idx=Array.IndexOf(e.Args,name);
                    if(idx<0)return null;
                    if(Array.LastIndexOf(e.Args,name)!=idx)throw new ArgumentException($"{name} は複数指定できません。");
                    string? s=idx+1<e.Args.Length?e.Args[idx+1]:null;
                    if(string.IsNullOrWhiteSpace(s)||s.StartsWith("--",StringComparison.Ordinal)||
                       !double.TryParse(s,NumberStyles.Float,CultureInfo.InvariantCulture,out double value)||!double.IsFinite(value)||value<min||value>max)
                        throw new ArgumentException($"{name} の値が不正です。");
                    return value;
                }
                double? levelShiftArg=ParseFiniteArg("--level-shift",CfgLevel.MinLevelShiftDb,CfgLevel.MaxLevelShiftDb);
                double? RequestedAnchor()=>ParseFiniteArg("--anchor",-120.0,24.0)??(levelShiftArg.HasValue?CfgLevel.TargetAnchorDb(levelShiftArg.Value):null);
                double? RequestedLufs()=>ParseFiniteArg("--lufs",-120.0,0.0)??(levelShiftArg.HasValue?CfgLevel.TargetLufs(levelShiftArg.Value):null);
                if(e.Args.Contains("--measure-anchor")){
                    var info=await CfgLevel.Measure(doc,engine,CancellationToken.None,null,null,tableArg,nativeArg);
                    if(report!=null)WriteReportText(report,JsonSerializer.Serialize(info));
                    return;
                }
                if(e.Args.Contains("--measure-loudness")){
                    bool full=CfgLevel.IsFullMix(doc);
                    (double Lufs,double PeakDb)? mix=full?await CfgLevel.MeasureMixLoudness(doc,engine,CancellationToken.None):null;
                    double? peakAnchor=full?null:(await CfgLevel.Measure(doc,engine,CancellationToken.None,null,null,tableArg,nativeArg)).Anchor;
                    if(report!=null)WriteReportText(report,JsonSerializer.Serialize(new{
                        FullMix=full,Lufs=mix?.Lufs,MixPeakDb=mix?.PeakDb,PeakAnchor=peakAnchor}));
                    return;
                }
                if(e.Args.Contains("--align-level")){
                    string outputPath=Path.GetFullPath(Arg("--out")??throw new ArgumentException("--out が必要です。"));
                    if(File.Exists(outputPath))throw new IOException("出力先が存在します。");
                    var result=await CfgLevel.Align(doc,engine,outputPath,null,CancellationToken.None,
                        RequestedAnchor()??CfgLevel.SharedAnchorDb,RequestedLufs(),tableArg,nativeArg);
                    if(report!=null)WriteReportText(report,JsonSerializer.Serialize(result));
                    return;
                }
                if(e.Args.Contains("--precise")){
                    string outputPath=Path.GetFullPath(Arg("--out")??throw new ArgumentException("--out が必要です。"));
                    if(File.Exists(outputPath))throw new IOException("出力先が存在します。");
                    Sc88Recording? rec=Arg("--sc88-recording") is string capPath?Sc88Recording.Load(capPath):null;
                    FitMode fitMode=string.Equals(Arg("--fit-mode"),"perceptual",StringComparison.OrdinalIgnoreCase)?FitMode.Perceptual:FitMode.Peak;
                    var result=await PrecisionFit.Export(doc,engine,outputPath,null,CancellationToken.None,
                        RequestedAnchor(),false,true,RequestedLufs(),tableArg,nativeArg,rec,false,fitMode);
                    if(report!=null)WriteReportText(report,JsonSerializer.Serialize(result));
                    return;
                }
                var b=new Balance(engine,tableArg);
                if(Arg("--sc88-recording") is string captured)b.SetRecording(Sc88Recording.Load(captured)??throw new FileNotFoundException("指定の録音基準がありません。",captured));
                Cfg? reference=Arg("--reference") is string f?OpenDoc(f,Arg("--reference-sf")):null;
                var profile=Enum.Parse<Profile>(Arg("--profile")??"Family",true);
                if(profile==Profile.Reference&&reference==null)throw new ArgumentException("基準音源が必要です。");
                if((profile==Profile.Legacy||profile==Profile.Sc88Pro&&b.Recording==null)&&b.Table.Count==0)
                    throw new ArgumentException(b.TableError);
                string output=Path.GetFullPath(Arg("--out")??throw new ArgumentException("--out を指定してください。"));
                if(File.Exists(output))throw new IOException("出力先が存在します: "+output);
                using var session=new RenderSession(engine);
                if(Arg("--reuse-session") is string stored){
                    if(!MeasurementSession.Restore(stored,engine,doc,out var storedRef)||storedRef?.Font.Path!=reference?.Font.Path||storedRef?.Template!=reference?.Template)
                        throw new InvalidDataException("入力または基準音源が前回の測定と一致しません。");
                }else await Balance.Scan(doc,reference,session,null,CancellationToken.None);
                var choices=new Dictionary<Profile,int?[]>();
                foreach(var mode in Enum.GetValues<Profile>()){b.Suggest(doc.Rows,mode,.6,6);choices[mode]=doc.Rows.Select(x=>x.Final).ToArray();}
                b.Suggest(doc.Rows,profile,.6,6);
                // output already validated before scanning
                if(!doc.Rows.Any(r=>r.Input!=null))throw new InvalidDataException("測定成功が0件です。");
                string staging=Path.Combine(Path.GetDirectoryName(output)!,".cfgstudio-verify-"+Guid.NewGuid().ToString("N")+".cfg");
                try{
                doc.Save(staging);
                var exported=doc.Reimport(staging);
                if(exported.Rows.Count!=doc.Rows.Count)throw new InvalidDataException("CFG の行数を再確認してください。");
                List<object> results=[];
                for(int i=0;i<doc.Rows.Count;i++){
                    Row r=doc.Rows[i],actual=exported.Rows[i];
                    if(r.Addr!=actual.Addr||r.Preset!=actual.Preset||!string.Equals(doc.FontFor(r),exported.FontFor(actual),StringComparison.OrdinalIgnoreCase)||r.Final!=actual.Original)throw new InvalidDataException("CFG round-trip mismatch");
                    Reading? after=null;
                    if(e.Args.Contains("--verify")&&r.Input!=null)
                        after=(await session.Render(doc.FontFor(actual),actual,actual.Original,Acoustics.Phrase(actual),false,CancellationToken.None)).Reading;
                    if(after!=null){r.Verified=after;r.VerifiedAmp=actual.Original;}
                    results.Add(new{r.AddressLabel,r.Name,r.Family,r.Original,r.Final,r.Status,r.Basis,r.Detail,r.Input,r.At100,r.Reference,After=after,
                        FamilyAmp=choices[Profile.Family][i],ReferenceAmp=choices[Profile.Reference][i],CsvAmp=choices[Profile.Legacy][i]});
                }
                if(Arg("--song") is string song&&Arg("--clips") is string clips){
                    Directory.CreateDirectory(clips);
                    foreach(bool corrected in new[]{false,true}){
                        int startSec=0;
                        if(Arg("--start") is string startArg && (!int.TryParse(startArg,NumberStyles.Integer,CultureInfo.InvariantCulture,out startSec)||startSec<0))
                            throw new ArgumentException("--start は0以上の整数で指定してください。");
                        byte[] clip=await session.SongClip(corrected?exported:doc,false,song,startSec,CancellationToken.None);
                        File.WriteAllBytes(Path.Combine(clips,corrected?"after.wav":"before.wav"),clip);
                    }
                }
                File.Move(staging,output);
                if(report!=null)WriteReportText(report,JsonSerializer.Serialize(new{Source=doc.Font.Path,Profile=profile.ToString(),
                    Sc88Source=profile==Profile.Sc88Pro?b.Recording?.Source??"vol8p.csv (peak estimate)":null,Rows=results},new JsonSerializerOptions{WriteIndented=true}));
                if(Arg("--session") is string cache)MeasurementSession.Save(cache,engine,doc,reference);
                }finally{File.Delete(staging);}
            });Shutdown(0);
        }catch(Exception ex){if(report!=null){try{WriteReportText(report+".error.txt",ex.ToString());}catch{}}Shutdown(1);}
    }
}
