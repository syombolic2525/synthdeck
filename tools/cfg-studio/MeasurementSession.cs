using System.IO;
using System.Security.Cryptography;
using System.Text.Json;
namespace CfgStudio;

// SoundFonts can be gigabytes. Detect a replaced library by path, size and mtime;
// small CFGs and the renderer get a content hash. An explicit Scan always re-renders.
record Stamp(string Path,long Bytes,long Modified,string? Sha) {
    public static Stamp Of(string path,bool hash) {
        var f=new FileInfo(path);
        string? digest=null;
        if(hash){using var stream=f.OpenRead();digest=Convert.ToHexString(SHA256.HashData(stream));}
        return new(f.FullName,f.Length,f.LastWriteTimeUtc.Ticks,digest);
    }
    public bool Current()=>File.Exists(Path)&&this==Of(Path,Sha!=null);
}
record Inputs(Stamp Font,Stamp? Config,Stamp[]? Extra=null) {
    public static Inputs Of(Cfg doc)=>new(Stamp.Of(doc.Font.Path,false),doc.Template==null?null:Stamp.Of(doc.Template,true),doc.LoadedFonts.Count>1?doc.LoadedFonts.Skip(1).Select(f=>Stamp.Of(f.Path,false)).ToArray():null);
    public bool Matches(Inputs other)=>Font==other.Font && Config==other.Config && (Extra??[]).SequenceEqual(other.Extra??[]);
    public bool Current()=>Font is not null&&Font.Current()&&(Config?.Current()??true)&&(Extra?.All(x=>x is not null&&x.Current())??true);
}
record SampleRecord(Address Address,int? Original,Reading? Input,Reading? At100,Reading? Reference,Reading? Verified,int? VerifiedAmp,string State);
record MeasurementSession(int Schema,Stamp Engine,Inputs Source,Inputs? Comparison,List<SampleRecord> Samples) {
    public static string Last=>Path.Combine(Path.GetDirectoryName(Preferences.FilePath)!,"last-scan.json");
    public static void Save(string path,string engine,Cfg doc,Cfg? reference){
        var samples=doc.Rows.Select(r=>new SampleRecord(r.Addr,r.Original,r.Input,r.At100,r.Reference,r.Verified,r.VerifiedAmp,r.Detail)).ToList();
        var receipt=new MeasurementSession(2,Stamp.Of(engine,true),Inputs.Of(doc),reference==null?null:Inputs.Of(reference),samples);
        Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(path))!);
        var temp=path+"."+Guid.NewGuid().ToString("N")+".tmp";
        try{File.WriteAllText(temp,JsonSerializer.Serialize(receipt));File.Move(temp,path,true);}finally{try{if(File.Exists(temp))File.Delete(temp);}catch{}}
    }
    public static bool Restore(string path,string engine,Cfg doc,out Cfg? reference) {
        reference=null;
        try{
            if(!File.Exists(path)||new FileInfo(path).Length>64*1024*1024)return false;
            var data=JsonSerializer.Deserialize<MeasurementSession>(File.ReadAllText(path));
            if(data==null||data.Schema!=2||data.Source==null||data.Engine==null||data.Samples==null||
                !data.Source.Matches(Inputs.Of(doc))||data.Engine!=Stamp.Of(engine,true)||
                data.Samples.Count!=doc.Rows.Count||!data.Samples.Zip(doc.Rows).All(p=>p.First!=null&&p.First.Address==p.Second.Addr&&p.First.Original==p.Second.Original))return false;
            if(data.Comparison?.Current()==true){
                var pair=data.Comparison;reference=App.OpenDoc(pair.Config?.Path??pair.Font.Path,pair.Extra is {Length:>0}?null:pair.Font.Path);
                if(!pair.Matches(Inputs.Of(reference)))reference=null;
            }
            for(int i=0;i<doc.Rows.Count;i++){
                var r=doc.Rows[i];var saved=data.Samples[i];
                r.Input=saved.Input;r.At100=saved.At100;r.Reference=reference==null?null:saved.Reference;
                r.Verified=saved.Verified;r.VerifiedAmp=saved.VerifiedAmp;r.Detail=saved.State??"";
            }
            return true;
        }catch(Exception e) when(e is IOException or UnauthorizedAccessException or JsonException or ArgumentException or InvalidDataException){return false;}
    }
}
