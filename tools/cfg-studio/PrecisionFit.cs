using System.IO;
using System.Text.RegularExpressions;

namespace CfgStudio;

sealed record PrecisionResult(string Address, int? Original, int? Final, double? Before, double? After, double? Target, string Status);
sealed record PrecisionReport(string Renderer,double Anchor,double SourceAnchor,string LevelMode,double MasterShift,
    double? MixLufs,int Measured,int Changed,int Held,bool PeakLimited,List<PrecisionResult> Rows);

static class PrecisionFit {
    sealed record Key(string Font, string Mapping, int Note, int TargetBank, int TargetNumber);
    sealed class Probe(Row row, List<Hit> phrase, double reference) {
        public Row Row { get; } = row;
        public List<Hit> Phrase { get; } = phrase;
        public double Reference { get; } = reference;
        public double? Before, After;
        public int? Final = row.Original;
        public string Status = "測定済み";
    }

    static double[] BaselineOffsets(Probe[] jobs) {
        var primary=jobs.Where(p=>!p.Row.Addr.Drum&&p.Row.Addr.Bank==0&&p.Before.HasValue).ToArray();
        if(primary.Length<2) {
            var melodic=jobs.Where(p=>!p.Row.Addr.Drum&&p.Before.HasValue).ToArray();
            if(melodic.Length>0) primary=melodic;
            else primary=jobs.Where(p=>p.Row.Addr.Drum&&p.Before.HasValue).ToArray();
        }
        return primary.Select(p=>p.Before!.Value-p.Reference).ToArray();
    }

    internal static int? ReferenceBank(Row r, HashSet<(int,int)> native) {
        var a=r.Addr;
        if (!a.Drum) return a.Bank==0 || native.Contains((a.Bank,a.Number)) ? a.Bank : null;
        if (a.Number is <35 or >81 || r.SourceKey!=a.Number) return null;
        if (r.Preset == null) return null;
        int program=r.Preset.Program;
        if (program==9 && (r.Preset.Name ?? "").Contains("Room",StringComparison.OrdinalIgnoreCase)) program=8;
        return program is 0 or 1 or 2 or 8 or 9 or 10 or 11 or 16 or 24 or 25 or 26 or 27 or 28 or 29 or 30 or 32 or 40 or 48 or 56 ? 128+program : null;
    }

    static async Task FitOne(Probe p,double target,string font,RenderSession session,CancellationToken ct) {
        var peaks=new Dictionary<int,double>();
        async Task<double> Read(int a) {
            if (!peaks.TryGetValue(a,out double v)) {
                var result=await session.Render(font,p.Row,a,p.Phrase,false,ct);
                double peak=result.Reading!.PeakDb;
                if (!double.IsFinite(peak)) throw new InvalidDataException("無音のため測定できません。");
                peaks[a]=v=peak;
            }
            return v;
        }
        if(!p.Before.HasValue || !double.IsFinite(p.Before.Value) || !double.IsFinite(target)) return;
        double bestError=Math.Abs(p.Before.Value-target);
        if(p.Row.Original is int original) peaks[original]=p.Before.Value;
        int amp=p.Row.Original??100;
        for(int step=0;step<8;step++) {
            double pk;
            try { pk=await Read(amp); }
            catch(InvalidDataException) when(peaks.Count>0) { break; }
            catch(IOException ex) when(peaks.Count>0 && ex.Message.StartsWith("TiMidity++:",StringComparison.Ordinal)) { break; }
            if(!double.IsFinite(pk)) break;
            double scaled=amp*Math.Pow(10,(target-pk)/20);
            if(!double.IsFinite(scaled)) break;
            int next=(int)Math.Clamp(Math.Round(scaled),1,800);
            if(peaks.ContainsKey(next))break;
            amp=next;
        }
        if(peaks.Count==0) return;
        int center=peaks.MinBy(x=>Math.Abs(x.Value-target)).Key;
        foreach(int direction in new[]{-1,1}) {
            for(int j=1;j<=8;j++) {
                int a=center+j*direction;
                if(a is <1 or >800) break;
                double neighbour;
                try { neighbour=await Read(a); }
                catch(InvalidDataException) { break; }
                catch(IOException ex) when(ex.Message.StartsWith("TiMidity++:",StringComparison.Ordinal)) { break; }
                if(Math.Abs(neighbour-peaks[center])>.001) break;
            }
        }
        var best=peaks.MinBy(x=>Math.Abs(x.Value-target));
        if(Math.Abs(best.Value-target)+1e-8<bestError) {p.Final=best.Key;p.After=best.Value;}
    }

    public static async Task<PrecisionReport> Export(Cfg source,string engine,string output,
        IProgress<(int Done,int Total,string Phase)>? progress,CancellationToken ct,double? anchorTarget=null,
        bool preserveSourceLevel=false, bool allowReplace=true, double? targetLufs=null) {
        if(!Path.GetExtension(output).Equals(".cfg",StringComparison.OrdinalIgnoreCase))
            throw new IOException("保存先には .cfg を指定してください。");
        if(anchorTarget.HasValue && !double.IsFinite(anchorTarget.Value))
            throw new ArgumentException("目標音量が不正です。", nameof(anchorTarget));
        if(targetLufs.HasValue && !double.IsFinite(targetLufs.Value))
            throw new ArgumentException("目標ラウドネスが不正です。", nameof(targetLufs));
        var table=CfgLevel.LoadTable(engine);
        var native=CfgLevel.LoadNative(engine);
        var doc=source.Template!=null?source.Reimport(source.Template):Cfg.FromFont(source.Font);
        if(doc.Rows.Count!=source.Rows.Count || !doc.Rows.Zip(source.Rows).All(pair=>pair.First.Addr==pair.Second.Addr &&
           pair.First.Mapping(doc.FontFor(pair.First),pair.First.Original)==pair.Second.Mapping(source.FontFor(pair.Second),pair.Second.Original)))
            throw new IOException("入力CFGが変更されています。開き直してください。");
        var unique=new Dictionary<Key,Probe>();var selected=new Dictionary<Row,Probe>();var explicitRows=new HashSet<Row>();
        foreach(var (r,edit) in doc.Rows.Zip(source.Rows)) {
            r.Input=edit.Input;r.At100=edit.At100;
            if(edit.KeepOriginal || edit.Manual.HasValue){
                r.KeepOriginal=edit.KeepOriginal;r.Manual=edit.Manual;explicitRows.Add(r);continue;
            }
            int? bank=ReferenceBank(r,native);
            if(r.Original==0||bank==null||!table.TryGetValue((bank.Value,r.Addr.Number),out double inv)||!double.IsFinite(inv)||inv<=0)continue;
            double refDb=-20*Math.Log10(inv);
            if(!double.IsFinite(refDb))continue;
            var key=new Key(doc.FontFor(r),r.Mapping("",r.Original),r.Addr.Number,bank.Value,r.Addr.Number);
            if(!unique.TryGetValue(key,out var p))
                unique[key]=p=new Probe(r,Acoustics.Phrase(r),refDb);
            selected[r]=p;
        }
        var jobs=unique.Values.ToArray();int completed=0;
        if(jobs.Length==0)throw new InvalidDataException("測定できる基準音色が見つかりません。");
        async Task Pass(bool fitting,double anchor) {
            int workers=Math.Min(Math.Min(6,Environment.ProcessorCount),jobs.Length);
            using var passCts=CancellationTokenSource.CreateLinkedTokenSource(ct);
            var passCt=passCts.Token;
            await Task.WhenAll(Enumerable.Range(0,workers).Select(async worker=>{
                try {
                    using var session=new RenderSession(engine);
                    for(int i=worker;i<jobs.Length;i+=workers) {
                        passCt.ThrowIfCancellationRequested();var p=jobs[i];string sf=doc.FontFor(p.Row);
                        try {
                            if(!fitting){
                                if(p.Phrase.Count==0)throw new InvalidDataException("発音鍵域なし");
                                var result=await session.Render(sf,p.Row,p.Row.Original,p.Phrase,false,passCt);
                                double peak=result.Reading!.PeakDb;
                                if(!double.IsFinite(peak))throw new InvalidDataException("無音のため測定できません。");
                                p.Before=p.After=peak;
                            }else if(p.Before.HasValue)await FitOne(p,Math.Min(-3,anchor+p.Reference),sf,session,passCt);
                        }catch(InvalidDataException ex){p.Status=ex.Message;}
                        catch(IOException ex) when(ex.Message.StartsWith("TiMidity++:")){p.Status=ex.Message;}
                        progress?.Report((Interlocked.Increment(ref completed),2*jobs.Length,fitting?"音色のバランスを調整":"元の音量を測定"));
                    }
                } catch {
                    passCts.Cancel();
                    throw;
                }
            }));
        }
        await Pass(false,0);
        var baseline=BaselineOffsets(jobs);
        double sourceAnchor=baseline.Length>=2?Acoustics.Median(baseline):
            baseline.Length==1?baseline[0]:CfgLevel.SharedAnchorDb;
        double requestedAnchor=preserveSourceLevel?sourceAnchor:anchorTarget??CfgLevel.SharedAnchorDb;
        await Pass(true,requestedAnchor);ct.ThrowIfCancellationRequested();
        foreach(var pair in selected)pair.Key.Manual=pair.Value.Final;
        double masterDelta=requestedAnchor-sourceAnchor;
        var masterRows=doc.Rows.Where(r=>!selected.ContainsKey(r)&&!explicitRows.Contains(r)&&r.Final!=0).ToList();
        if(Math.Abs(masterDelta)>1e-9 && masterRows.Count>0)
            await CfgLevel.ScaleRows(doc,masterRows,masterDelta,engine,ct,progress);
        string levelMode="標準";
        double totalMasterShift=masterDelta;
        double? mixLufs=null;
        bool peakLimited=false;
        if(!preserveSourceLevel){
            if(CfgLevel.IsFullMix(doc)){
                progress?.Report((0,0,"基準曲で全体音量を測定"));
                var mix=await CfgLevel.MeasureMixLoudness(doc,engine,ct);
                if(!double.IsFinite(mix.Lufs))throw new InvalidDataException("基準曲のラウドネスを測定できません。");
                double loudnessTotal=0;
                for(int iteration=0;iteration<5;iteration++){
                    double loudnessDelta=(targetLufs??CfgLevel.SharedLufs)-mix.Lufs;
                    if(Math.Abs(loudnessDelta)<=0.03)break;
                    if(loudnessDelta>0 && double.IsFinite(mix.PeakDb)){
                        double headroom=-3-mix.PeakDb;
                        if(loudnessDelta>headroom){loudnessDelta=Math.Max(0,headroom);peakLimited=true;}
                    }
                    if(Math.Abs(loudnessDelta)<=1e-9)break;
                    var lufsRows=doc.Rows.Where(r=>!explicitRows.Contains(r)&&r.Final!=0).ToList();
                    if(lufsRows.Count==0)break;
                    await CfgLevel.ScaleRows(doc,lufsRows,loudnessDelta,engine,ct,progress);
                    foreach(var p in jobs)if(p.After.HasValue)p.After+=loudnessDelta;
                    loudnessTotal+=loudnessDelta;
                    progress?.Report((0,0,"基準曲で全体音量を確認"));
                    mix=await CfgLevel.MeasureMixLoudness(doc,engine,ct);
                    if(!double.IsFinite(mix.Lufs))throw new InvalidDataException("補正後の全体音量を確認できません。");
                }
                mixLufs=mix.Lufs;
                totalMasterShift+=loudnessTotal;
                levelMode="LUFS";
            }else levelMode="dB";
        }
        var rows=new List<PrecisionResult>();
        foreach(var r in doc.Rows) {
            selected.TryGetValue(r,out var p);
            rows.Add(new(r.AddressLabel,r.Original,r.Final,p?.Before,p?.After,p?.Before!=null?Math.Min(-3,requestedAnchor+p.Reference):null,
                p?.Status??(explicitRows.Contains(r)?"個別設定を保持":r.Final!=r.Original?"全体音量を調整":"対象外を保持")));
        }
        int measured=rows.Count(r=>r.Before.HasValue);
        if(measured==0)throw new InvalidDataException("測定できる基準音色がありません。");
        progress?.Report((0,0,"CFG の割り当てを確認"));
        string dir=Path.GetDirectoryName(Path.GetFullPath(output))!;
        string temp=Path.Combine(dir,".precision-"+Guid.NewGuid().ToString("N")+".cfg");
        try{
            doc.Save(temp);var reread=doc.Reimport(temp);
            if(reread.Rows.Count!=doc.Rows.Count||!reread.Rows.Zip(doc.Rows).All(pair=>pair.First.Addr==pair.Second.Addr&&
               pair.First.Preset.Bank==pair.Second.Preset.Bank && pair.First.Preset.Program==pair.Second.Preset.Program &&
               pair.First.Original==pair.Second.Final && pair.First.SourceKey==pair.Second.SourceKey &&
               pair.First.Options.Trim()==pair.Second.Options.Trim() &&
               string.Equals(reread.FontFor(pair.First),doc.FontFor(pair.Second),StringComparison.OrdinalIgnoreCase)))
                throw new InvalidDataException("書き出した割当の検算に失敗しました。");
            ct.ThrowIfCancellationRequested();
            if(source.Template!=null && string.Equals(Path.GetFullPath(output),Path.GetFullPath(source.Template),StringComparison.OrdinalIgnoreCase) &&
               File.Exists(output) && Cfg.ReadText(output).Text!=(source.OriginalText??string.Join(source.Newline,source.Lines!)))
                throw new IOException("元のCFGが測定中に変更されました。開き直してください。");
            if(allowReplace && File.Exists(output))File.Replace(temp,output,output+"."+DateTime.Now.ToString("yyyyMMdd-HHmmss-fffffff")+".bak");
            else File.Move(temp,output);
        }finally{try{if(File.Exists(temp))File.Delete(temp);}catch{}}
        return new(engine,requestedAnchor,sourceAnchor,levelMode,totalMasterShift,mixLufs,measured,
            rows.Count(r=>r.Original!=r.Final),rows.Count-measured,peakLimited,rows);
    }
}
