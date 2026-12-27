using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Runtime.InteropServices;
using System.Text;

namespace CfgStudio;

sealed class RendererExitException(string message) : IOException(message);

sealed class FontStageCache : IDisposable {
    readonly string dir;
    readonly SemaphoreSlim gate = new(1, 1);
    readonly Dictionary<string, string> staged = new(StringComparer.OrdinalIgnoreCase);
    public FontStageCache() {
        dir = Path.Combine(Path.GetTempPath(), "SynthDeckCfgStudio", "cache-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(dir);
    }
    public async Task<string> GetOrStage(string sf, CancellationToken ct) {
        string full = Path.GetFullPath(sf);
        await gate.WaitAsync(ct);
        try {
            if (staged.TryGetValue(full, out var existing) && File.Exists(existing)) return existing;
            string dest = Path.Combine(dir, "font" + staged.Count + ".sf2");
            long? terminal = SoundFont.NonzeroEndAddress(full);
            if (terminal.HasValue || !RenderSession.TryHardLink(dest, full)) {
                try {
                    using var input = File.OpenRead(full);
                    using var output = File.Create(dest);
                    await input.CopyToAsync(output, 1024 * 1024, ct);
                    // The EOP's bank and program are unused. Write only to our private copy.
                    if (terminal is long address) { output.Position = address; output.Write(new byte[4]); }
                } catch {
                    try { if (File.Exists(dest)) File.Delete(dest); } catch { }
                    throw;
                }
            }
            staged[full] = dest;
            return dest;
        } finally {
            gate.Release();
        }
    }
    public void Dispose() {
        gate.Dispose();
        for (int attempt = 0; Directory.Exists(dir); attempt++) {
            try { Directory.Delete(dir, true); return; }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException) {
                if (attempt >= 6) return;
                Thread.Sleep(30 << attempt);
            }
        }
    }
}

sealed class RenderSession : IDisposable {
    public string Dir {get;}
    readonly string bin;
    readonly FontStageCache? cache;
    readonly Dictionary<string,string> fonts=new(StringComparer.OrdinalIgnoreCase);
    [DllImport("kernel32.dll",CharSet=CharSet.Unicode,SetLastError=true)]
    static extern bool CreateHardLink(string link,string existing,IntPtr reserved);
    internal static bool TryHardLink(string link,string existing) => CreateHardLink(link,existing,IntPtr.Zero);
    public RenderSession(string engine, FontStageCache? cache = null) {
        if(!File.Exists(engine))throw new FileNotFoundException("TiMidity++ の実行ファイルを設定してください。",engine);
        this.cache = cache;
        Dir=Path.Combine(Path.GetTempPath(),"SynthDeckCfgStudio",Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(Dir);
        bin=Path.Combine(Dir,"timidity.exe");
        try { File.Copy(engine,bin); File.WriteAllText(Path.Combine(Dir,"timidity.cfg"),"# SynthDeck CFG Studio\n",Encoding.ASCII); }
        catch {Dispose();throw;}
    }
    string Name(string f)=>Path.Combine(Dir,f);
    async Task<string> Stage(string sf,CancellationToken ct) {
        if(fonts.TryGetValue(sf,out var existing))return existing;
        string basename="font"+fonts.Count+".sf2";string dest=Name(basename);
        if (cache != null) {
            string shared = await cache.GetOrStage(sf, ct);
            if (!TryHardLink(dest, shared)) {
                try {
                    using var input = File.OpenRead(shared);
                    using var output = File.Create(dest);
                    await input.CopyToAsync(output, 1024 * 1024, ct);
                } catch { try { if (File.Exists(dest)) File.Delete(dest); } catch { } throw; }
            }
            fonts.Add(sf, basename);
            return basename;
        }
        long? terminal=SoundFont.NonzeroEndAddress(sf);
        if(terminal.HasValue || !CreateHardLink(dest,sf,IntPtr.Zero)){
            try {
                using var input=File.OpenRead(sf);using var output=File.Create(dest);
                await input.CopyToAsync(output,1024*1024,ct);
                // The EOP's bank and program are unused. Write only to our private copy.
                if(terminal is long address){output.Position=address;output.Write(new byte[4]);}
            }catch{try{if(File.Exists(dest))File.Delete(dest);}catch{}throw;}
        }
        fonts.Add(sf,basename);return basename;
    }
    public async Task<(Reading? Reading,byte[]? Wave)> Render(string sf,Row row,int? amp,List<Hit> phrase,bool preview,CancellationToken ct,bool requireAllBands=true) {
        ct.ThrowIfCancellationRequested();
        string font=await Stage(sf,ct);
        string cfg=(row.Addr.Drum?"drumset 0\n"+row.Addr.Number:"bank 0\n0")+" "+row.Mapping(font,amp)+"\n";
        File.WriteAllText(Name("probe.cfg"),cfg,Encoding.ASCII);
        Acoustics.Midi(Name("probe.mid"),row.Addr.Drum,phrase,gsReset:requireAllBands);
        await Run(ct);
        if(preview)return (null,await File.ReadAllBytesAsync(Name("probe.wav"),ct));
        return (Acoustics.Measure(Name("probe.wav"),phrase,row.Addr.Drum,requireAllBands),null);
    }
    public async Task<byte[]> SongClip(Cfg doc,bool corrected,string midi,int seconds,CancellationToken ct) {
        if(doc.OtherPaths||doc.Skipped>0)throw new InvalidDataException("他の音源や source を含むCFGは、音色単位で試聴してください。曲試聴には単一SF2の直接割当を使用します。");
        var sb=new StringBuilder();
        foreach(var group in doc.Rows.GroupBy(r=>(r.Addr.Drum,r.Addr.Bank))){
            sb.AppendLine((group.Key.Drum?"drumset ":"bank ")+group.Key.Bank);
            foreach(var r in group){
                string alias=await Stage(doc.FontFor(r),ct);
                sb.AppendLine(r.Addr.Number+" "+r.Mapping(alias,corrected?r.Final:r.Original));
            }
        }
        File.WriteAllText(Name("probe.cfg"),sb.ToString(),Encoding.ASCII);
        File.Copy(midi,Name("probe.mid"),true);await Run(ct);
        return Acoustics.Clip(Name("probe.wav"),seconds);
    }
    public async Task<(double Lufs,double PeakDb)> RenderMix(Cfg doc,string midi,CancellationToken ct) {
        var sb=new StringBuilder();
        foreach(var group in doc.Rows.GroupBy(r=>(r.Addr.Drum,r.Addr.Bank))){
            sb.AppendLine((group.Key.Drum?"drumset ":"bank ")+group.Key.Bank);
            foreach(var r in group){
                string alias=await Stage(doc.FontFor(r),ct);
                sb.AppendLine(r.Addr.Number+" "+r.Mapping(alias,r.Final));
            }
        }
        File.WriteAllText(Name("probe.cfg"),sb.ToString(),Encoding.ASCII);
        File.Copy(midi,Name("probe.mid"),true);
        await Run(ct);
        return Acoustics.MixLoudness(Name("probe.wav"));
    }
    async Task Run(CancellationToken ct) {
        File.Delete(Name("probe.wav"));
        var psi=new ProcessStartInfo(bin){WorkingDirectory=Dir,UseShellExecute=false,CreateNoWindow=true,RedirectStandardOutput=true,RedirectStandardError=true};
        // Disable TiMidity's pre-resample cache for reproducible measurements: its
        // greedy cache selection depends on sample addresses, so the same note can
        // otherwise render with or without cached resampling on different runs.
        foreach(string arg in new[]{"-c","probe.cfg","-Ow","--resample=g","-S","0","-s","48000","-A70,100","-EFreverb=d","-EFchorus=d","-EFdelay=d","--preserve-silence","-o","probe.wav","probe.mid"})psi.ArgumentList.Add(arg);
        using var proc=Process.Start(psi)??throw new IOException("TiMidity++ を起動できません。");
        static async Task<string> DrainCapped(StreamReader reader){
            var sb=new StringBuilder();var buf=new char[4096];int n;
            while((n=await reader.ReadAsync(buf,0,buf.Length))>0){
                int remain=65536-sb.Length;
                if(remain>0)sb.Append(buf,0,Math.Min(n,remain));
            }
            return sb.ToString();
        }
        var stdout=DrainCapped(proc.StandardOutput);var stderr=DrainCapped(proc.StandardError);
        using var timeout=CancellationTokenSource.CreateLinkedTokenSource(ct);
        timeout.CancelAfter(TimeSpan.FromMinutes(4));
        try {await proc.WaitForExitAsync(timeout.Token);}
        catch(OperationCanceledException){
            try{if(!proc.HasExited)proc.Kill(true);}
            catch(Exception ex) when(ex is InvalidOperationException or System.ComponentModel.Win32Exception){}
            using var killWait=new CancellationTokenSource(TimeSpan.FromSeconds(5));
            try{await proc.WaitForExitAsync(killWait.Token);}catch{}
            await Task.WhenAny(Task.WhenAll(stdout,stderr),Task.Delay(TimeSpan.FromSeconds(2)));
            ct.ThrowIfCancellationRequested();throw new IOException("TiMidity++ の測定がタイムアウトしました。");
        }
        string report=(await stderr)+"\n"+(await stdout);
        if(proc.ExitCode!=0)throw new RendererExitException($"TiMidity++: exit {proc.ExitCode}: "+report.Trim()[..Math.Min(report.Trim().Length,360)]);
        if(!File.Exists(Name("probe.wav")) || report.Contains("syntax error",StringComparison.OrdinalIgnoreCase)
            || report.Contains("bad patch option",StringComparison.OrdinalIgnoreCase)||report.Contains("can't open",StringComparison.OrdinalIgnoreCase)
            ||report.Contains("No such file",StringComparison.OrdinalIgnoreCase))throw new IOException("TiMidity++: "+report.Trim()[..Math.Min(report.Trim().Length,420)]);
    }
    public void Dispose(){
        for(int attempt=0;Directory.Exists(Dir);attempt++){
            try{Directory.Delete(Dir,true);return;}
            catch(Exception error) when(error is IOException or UnauthorizedAccessException){
                if(attempt>=6)return;
                // Windows can briefly keep an exited renderer's image mapped.
                Thread.Sleep(30<<attempt);
            }
        }
    }
}

enum Profile { Family, Reference, Legacy, Sc88Pro }
sealed class Balance {
    public Dictionary<(int,int),double> Table {get;}=[];
    public string? TableError {get;}
    public string? TableSource {get;}
    public Sc88Recording? Recording {get;private set;}
    Dictionary<Address,Reading> recorded=[];
    public bool UseRecording {get;set;}=true;
    public void SetRecording(Sc88Recording? value) {
        Recording=value;recorded=value?.Levels.ToDictionary(x=>x.Address,x=>x.Value)??[];
    }
    public Balance(string engine, string? explicitTablePath = null) {
        string? chosen = !string.IsNullOrWhiteSpace(explicitTablePath) && File.Exists(explicitTablePath)
            ? Path.GetFullPath(explicitTablePath) : null;
        if (chosen == null && !File.Exists(engine)) {
            TableError = "「初期設定」で timidity.exe と音量表を選んでください。";
            return;
        }
        try {
            if (chosen != null) {
                ReadTableFromPath(chosen);
                TableSource = chosen;
            } else {
                var dir = Path.GetDirectoryName(Path.GetFullPath(engine))!;
                var csv = Path.Combine(dir, "vol8p.csv");
                var zip = Path.Combine(dir, "data030403.zip");
                if (File.Exists(csv)) {
                    ReadTableFromPath(csv);
                    TableSource = csv;
                } else if (File.Exists(zip)) {
                    ReadTableFromPath(zip);
                    TableSource = zip;
                } else {
                    TableError = "SC-88Pro 音量表（data030403.zip または vol8p.csv）が見つかりません。「初期設定」から選択するか、timidity.exe と同じフォルダーに置いてください。";
                }
            }
        } catch (Exception ex) when (ex is IOException or InvalidDataException or UnauthorizedAccessException) {
            Table.Clear();
            TableSource = null;
            TableError = $"音量表を読み込めません。{ex.Message}";
        }
    }

    void ReadTableFromPath(string path) {
        if (path.EndsWith(".zip", StringComparison.OrdinalIgnoreCase)) {
            using var archive = ZipFile.OpenRead(path);
            var entry = archive.GetEntry("vol8p.csv")
                ?? archive.Entries.FirstOrDefault(e => Path.GetFileName(e.FullName).Equals("vol8p.csv", StringComparison.OrdinalIgnoreCase));
            if (entry == null || entry.Length > 1024 * 1024)
                throw new InvalidDataException("ZIP 内の vol8p.csv を確認してください。");
            using var file = entry.Open();
            ReadTable(file);
        } else {
            using var file = File.OpenRead(path);
            ReadTable(file);
        }
    }

    void ReadTable(Stream stream) {
        using var reader = new StreamReader(stream);
        while (reader.ReadLine() is string line) {
            if (string.IsNullOrWhiteSpace(line)) continue;
            var c = line.Split(',');
            if (c.Length != 3 || !int.TryParse(c[0], out int b) || b is < 0 or > 255 ||
                !int.TryParse(c[1], out int p) || p is < 0 or > 127 ||
                !double.TryParse(c[2], System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out double v) ||
                !double.IsFinite(v) || v <= 0 || !Table.TryAdd((b,p), v))
                throw new InvalidDataException("vol8p.csv の形式または値が正しくありません。");
        }
        if (!Enumerable.Range(0, 128).All(p => Table.ContainsKey((0, p))))
            throw new InvalidDataException("vol8p.csv の基本音色が不足しています。");
    }
    public static async Task Scan(Cfg doc,Cfg? reference,RenderSession render,IProgress<(int Done,string Name)>? progress,CancellationToken ct) {
        var refs=reference?.Rows.GroupBy(x=>x.Addr).Where(g=>g.Count()==1).ToDictionary(g=>g.Key,g=>g.First());
        int done=0;
        foreach(var r in doc.Rows) {
            ct.ThrowIfCancellationRequested();
            if(r.Original==0){r.Detail="ミュートを保持";progress?.Report((++done,r.Name));continue;}
            var phrase=Acoustics.Phrase(r);
            try {
                var at100=(await render.Render(doc.FontFor(r),r,100,phrase,false,ct)).Reading!;
                var before=r.Original==100?at100:(await render.Render(doc.FontFor(r),r,r.Original,phrase,false,ct)).Reading!;
                r.Input=before;r.At100=at100;r.Detail="測定済み";
                if(refs!=null&&refs.TryGetValue(r.Addr,out var other)){
                    try {r.Reference=(await render.Render(reference!.FontFor(other),other,other.Original,phrase,false,ct)).Reading;}
                    catch(Exception x) when(x is IOException or InvalidDataException){r.Detail="基準音源を測定できません";}
                }
            }catch(Exception x) when(x is IOException or InvalidDataException){r.Detail=x.Message;}
            progress?.Report((++done,r.Name));
        }
    }
    public void Suggest(List<Row> rows,Profile profile,double amount,double limit){
        foreach(var r in rows){
            r.Proposed=null;
            r.Basis=profile!=Profile.Sc88Pro?"":r.Original==0?"ミュート":r.Input==null||r.At100==null?
                (r.Detail=="未測定"?"未測定":"測定不能"):"参照なし";
        }
        var measured=rows.Where(r=>r.Input!=null&&r.At100!=null).ToList();
        double? TargetOffset(Row r){
            if(profile==Profile.Reference && r.Reference is {} paired)
                return Acoustics.Median(paired.Bands.Zip(r.Input!.Bands,(a,b)=>a-b));
            if(profile==Profile.Legacy && Table.TryGetValue((r.Addr.Bank+(r.Addr.Drum?128:0),r.Addr.Number),out var v))
                return -20*Math.Log10(v)-r.Input!.Level;
            if(profile==Profile.Sc88Pro && Sc88Calibration.Supports(r.Addr)){
                if(UseRecording&&Recording!=null){
                    if(!recorded.TryGetValue(r.Addr,out var sample)||!Acoustics.Phrase(r).SequenceEqual(Sc88Calibration.Hits(r.Addr)))return null;
                    return Acoustics.Median(sample.Bands.Zip(r.Input!.Bands,(a,b)=>a-b));
                }
                if(Table.TryGetValue((r.Addr.Drum?128:0,r.Addr.Number),out var inverse))
                    return -20*Math.Log10(inverse)-r.Input!.PeakDb;
            }
            return null;
        }
        var direct=profile==Profile.Sc88Pro?measured.Where(r=>TargetOffset(r).HasValue).ToHashSet():[];
        foreach(var r in direct)r.Basis="直接参照";
        // Align each reference to the input's melodic/drum median; its master gain is arbitrary.
        foreach(var group in measured.GroupBy(r=>profile==Profile.Family?(r.Addr.Drum,r.Addr.Bank,r.Family):(profile!=Profile.Sc88Pro&&r.Addr.Drum,-1,""))) {
            var g=group.ToList();double center=profile==Profile.Family?Acoustics.Median(g.Select(r=>r.Input!.Level)):Acoustics.Median(g.Select(TargetOffset).OfType<double>());
            if(profile==Profile.Sc88Pro && g.Count(r=>TargetOffset(r)!=null)<2){foreach(var row in g)row.Detail="比較できるSC-88Pro音色が2件未満";continue;}
            foreach(var r in g) {
                if(amount<=0){r.Detail="元の設定";continue;}
                if(profile==Profile.Family && ((!r.Addr.Drum && (r.Addr.Bank!=0||r.Addr.Number>=120)) || (r.Addr.Drum && r.Addr.Bank!=0))){
                    r.Detail="役割が異なるため保持";continue;
                }
                if(profile==Profile.Family&&g.Count<3){r.Detail="同群が3件未満";continue;}
                double? delta=profile==Profile.Family?center-r.Input!.Level:TargetOffset(r)-center;
                if(delta is not double d||!double.IsFinite(d)){r.Detail="対応する基準なし";continue;}
                // Allow for small differences between a full recording and separate renders.
                if(profile==Profile.Sc88Pro&&UseRecording&&Recording!=null&&Math.Abs(d)<.5){r.Detail="録音基準との差が0.5 dB未満";continue;}
                // Keep a dead band in the family profile; differences between musical roles are intentional.
                if(profile==Profile.Family)d=Math.CopySign(Math.Max(0,Math.Abs(d)-2),d);
                double desired=Math.Clamp(d*amount,-limit,limit);
                bool peakLimited=desired>0 && desired> -3-r.Input!.PeakDb;
                if(peakLimited)desired=Math.Max(0,-3-r.Input!.PeakDb);
                if(Math.Abs(desired)<.1){r.Detail=peakLimited?"ピーク余裕なし":"補正不要";continue;}
                double baseline=r.Original??(100*Math.Pow(10,(r.Input!.Level-r.At100!.Level)/20));
                if(!double.IsFinite(baseline)||baseline<=0){r.Detail="基準音量が不正";continue;}
                int amp=(int)Math.Clamp(Math.Round(baseline*Math.Pow(10,desired/20)),1,800);
                r.Proposed=amp;r.Detail=peakLimited?"ピーク制限":amp==800?"amp上限":"補正案";
            }
        }
        if(profile!=Profile.Sc88Pro || amount<=0 || direct.Count<2)return;
        var parents=direct.Where(r=>r.Addr.Drum && r.Addr.Bank==0 && !r.KeepOriginal && !r.Manual.HasValue)
            .GroupBy(r=>r.Addr.Number).Where(g=>g.Count()==1).ToDictionary(g=>g.Key,g=>g.Single());
        foreach(var r in measured) {
            if(!r.Addr.Drum || r.Addr.Bank==0 || !parents.TryGetValue(r.Addr.Number,out var parent) ||
               !SameDrum(r,parent))continue;
            double parentBase=Baseline(parent),childBase=Baseline(r);
            double ratio=parent.Proposed is int adjusted?adjusted/parentBase:1;
            r.Basis="同じ音から継承";
            int? amp=InheritedAmp(childBase,ratio,r.Input!.PeakDb);
            r.Proposed=amp;
            r.Detail=$"標準キット キー {parent.Addr.Number} の補正 {20*Math.Log10(ratio):+0.00;-0.00;0.00} dB を参照"+
                (amp==null?"（元の設定を保持）":$" → amp {amp}");
        }
    }
    static double Baseline(Row r)=>r.Original??100*Math.Pow(10,(r.Input!.Level-r.At100!.Level)/20);

    internal static bool SameDrum(Row child,Row parent) {
        if(!child.Addr.Drum || child.Addr.Bank==0 || !parent.Addr.Drum || parent.Addr.Bank!=0 ||
           child.Addr.Number!=parent.Addr.Number || !Sc88Calibration.Supports(parent.Addr) ||
           !string.Equals(child.Options.Trim(),parent.Options.Trim(),StringComparison.Ordinal))return false;
        int key=child.SourceKey??child.Addr.Number;
        return key==(parent.SourceKey??parent.Addr.Number) && child.Preset.DrumSound is {} a &&
            parent.Preset.DrumSound is {} b && a.Matches(b,key);
    }
    // Null means keep the current amp, including an implicit SF2 gain.
    internal static int? InheritedAmp(double original,double ratio,double peakDb) {
        if(!double.IsFinite(original)||original<=0||!double.IsFinite(ratio)||ratio<=0||
           !double.IsFinite(peakDb)||ratio==1)return null;
        double wanted=Math.Round(original*ratio);
        if(ratio>1) {
            double ceiling=Math.Floor(original*Math.Pow(10,(-3-peakDb)/20));
            wanted=Math.Min(wanted,ceiling);
            if(wanted<=original)return null;
        }
        int amp=(int)Math.Clamp(wanted,1,800);
        return Math.Abs(amp-original)<1e-8?null:amp;
    }
}
