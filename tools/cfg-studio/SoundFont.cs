using System.IO;
using System.Text;
using System.Buffers.Binary;

namespace CfgStudio;

record Zone(int Low, int High, int Soft, int Loud) {
    public static readonly Zone All = new(0,127,0,127);
    public Zone Intersect(Zone z) => new(Math.Max(Low,z.Low), Math.Min(High,z.High), Math.Max(Soft,z.Soft), Math.Min(Loud,z.Loud));
    public bool Has(int key, int vel) => key >= Low && key <= High && vel >= Soft && vel <= Loud;
}

record DrumLayer(Zone Range, int Sample, string PresetSettings, string InstrumentSettings);

sealed class DrumSound(object font, List<DrumLayer> layers) {
    readonly object owner=font;
    readonly List<DrumLayer> voices=layers;
    readonly Dictionary<(DrumSound,int),bool> matches=[];

    public bool Matches(DrumSound other,int key) {
        if(!ReferenceEquals(owner,other.owner))return false;
        if(matches.TryGetValue((other,key),out bool known))return known;
        var left=voices.Where(v=>v.Range.Low<=key && key<=v.Range.High).ToArray();
        var right=other.voices.Where(v=>v.Range.Low<=key && key<=v.Range.High).ToArray();
        // Layer membership can only change at these velocity boundaries (MIDI note-on is 1..127).
        var velocities=left.Concat(right).SelectMany(v=>new[]{v.Range.Soft,v.Range.Loud+1})
            .Append(1).Where(v=>v is >=1 and <=127).Distinct().Order();
        bool any=false;
        foreach(int vel in velocities) {
            var a=Active(left,vel);var b=Active(right,vel);
            if(!a.SequenceEqual(b))return matches[(other,key)]=false;
            if(a.Length>0)any=true;
        }
        return matches[(other,key)]=any;
    }
    static (int,string,string)[] Active(DrumLayer[] zones,int vel) =>
        zones.Where(v=>v.Range.Soft<=vel && vel<=v.Range.Loud)
            .Select(v=>(v.Sample,v.PresetSettings,v.InstrumentSettings))
            .OrderBy(t=>t.Sample)
            .ThenBy(t=>t.PresetSettings,StringComparer.Ordinal)
            .ThenBy(t=>t.InstrumentSettings,StringComparer.Ordinal)
            .ToArray();
}

record Preset(int Bank, int Program, string Name, List<Zone> Zones) {
    public DrumSound? DrumSound {get;init;}
}
sealed class SoundFont {
    public required string Path {get; init;}
    public required Dictionary<(int,int),Preset> Presets {get; init;}

    static int U16(byte[] a,int off) => BinaryPrimitives.ReadUInt16LittleEndian(a.AsSpan(off,2));
    static IEnumerable<(string Id,long Start,long Length)> Chunks(BinaryReader r,long begin,long end) {
        for(long p=begin;p<end;) {
            if(end-p<8) throw new InvalidDataException("RIFF チャンクのヘッダーが途中で終了しています。");
            r.BaseStream.Position=p;
            string id=Encoding.ASCII.GetString(r.ReadBytes(4)); long n=r.ReadUInt32();
            if(n>end-p-8) throw new InvalidDataException("RIFF チャンクがファイルの範囲を超えています。");
            yield return(id,p+8,n);
            p+=8+n+(n&1);
        }
    }

    internal static long? NonzeroEndAddress(string file) {
        using var r=new BinaryReader(File.OpenRead(file));
        if(r.BaseStream.Length<12)return null;
        if(!r.ReadBytes(4).SequenceEqual("RIFF"u8.ToArray()))return null;
        long end=8L+r.ReadUInt32();
        if(!r.ReadBytes(4).SequenceEqual("sfbk"u8.ToArray()) || end<12 || end>r.BaseStream.Length)return null;
        foreach(var list in Chunks(r,12,end)){
            if(list.Id!="LIST"||list.Length<4)continue;
            r.BaseStream.Position=list.Start;
            if(!r.ReadBytes(4).SequenceEqual("pdta"u8.ToArray()))continue;
            foreach(var t in Chunks(r,list.Start+4,list.Start+list.Length)){
                if(t.Id!="phdr"||t.Length<38||t.Length%38!=0)continue;
                long last=t.Start+t.Length-38;
                r.BaseStream.Position=last;
                if(!r.ReadBytes(4).SequenceEqual("EOP\0"u8.ToArray()))return null;
                r.BaseStream.Position=last+20;
                return r.ReadUInt32()==0?null:last+20;
            }
        }
        return null;
    }
    public static SoundFont Open(string file) {
        using var r=new BinaryReader(File.OpenRead(file));
        if(r.BaseStream.Length<12) throw new InvalidDataException("SoundFont ヘッダーが不正です。");
        string Four()=>Encoding.ASCII.GetString(r.ReadBytes(4));
        if(Four()!="RIFF") throw new InvalidDataException("RIFF SoundFont ではありません。");
        long end=8L+r.ReadUInt32();
        if(Four()!="sfbk" || end<12 || end>r.BaseStream.Length) throw new InvalidDataException("SoundFont ヘッダーが不正です。");
        var tables=new Dictionary<string,byte[]>();
        foreach(var c in Chunks(r,12,end)) {
            if(c.Id!="LIST" || c.Length<4) continue;
            r.BaseStream.Position=c.Start;
            if(Four()!="pdta") continue;
            foreach(var t in Chunks(r,c.Start+4,c.Start+c.Length)) {
                if(t.Id is not ("phdr" or "pbag" or "pmod" or "pgen" or "inst" or "ibag" or "imod" or "igen" or "shdr")) continue;
                if(t.Length>32*1024*1024) throw new InvalidDataException("SoundFont テーブルが大きすぎます。");
                r.BaseStream.Position=t.Start;
                if(!tables.TryAdd(t.Id,r.ReadBytes((int)t.Length)))
                    throw new InvalidDataException($"重複した {t.Id} テーブルがあります。");
            }
        }
        byte[] Table(string id,int width) {
            if(!tables.TryGetValue(id,out var a)||a.Length<width||a.Length%width!=0) throw new InvalidDataException($"不正な {id} テーブルです。");
            return a;
        }
        var presets=Table("phdr",38); var inst=Table("inst",22);
        var pb=Table("pbag",4); var ib=Table("ibag",4); var pg=Table("pgen",4); var ig=Table("igen",4);
        int samples=Table("shdr",46).Length/46-1;
        // Local key/velocity ranges override their global generator at each level.
        static IEnumerable<(int Target,Zone Range,string Settings)> ReadZones(int first,int last,byte[] bags,byte[] gens,int link,int limit,byte[]? mods) {
            if(first>last||last>=bags.Length/4) throw new InvalidDataException("不正なゾーン番号です。");
            Zone global=Zone.All;string globalSettings="";
            for(int n=first;n<last;n++) {
                int lo=U16(bags,n*4), hi=U16(bags,(n+1)*4), target=-1;
                if(lo>hi||hi>gens.Length/4) throw new InvalidDataException("不正なジェネレータ番号です。");
                var range=global;
                for(int i=lo;i<hi;i++) {
                    int op=U16(gens,i*4), a=gens[i*4+2], b=gens[i*4+3];
                    if(op==43) range=range with {Low=a,High=b};
                    if(op==44) range=range with {Soft=a,Loud=b};
                    if(op==link) target=U16(gens,i*4+2);
                }
                string local="";
                if(mods!=null) {
                    int start=U16(bags,n*4+2),stop=U16(bags,(n+1)*4+2);
                    if(stop<start || stop>mods.Length/10)throw new InvalidDataException("不正なモジュレータ番号です。");
                    // Keep generator order conservative. Ranges are compared by their active voices.
                    var settings=new StringBuilder();
                    for(int i=lo;i<hi;i++) {
                        int op=U16(gens,i*4);
                        if(op!=43 && op!=44 && op!=link)settings.Append(Convert.ToHexString(gens,i*4,4));
                    }
                    local=settings.Append('/').Append(Convert.ToHexString(mods,start*10,(stop-start)*10)).ToString();
                }
                if(target<0 && n==first){global=range;globalSettings=local;}
                if(target>=limit) throw new InvalidDataException("参照先の楽器・サンプルがありません。");
                if(target>=0) yield return(target,range,globalSettings+"|"+local);
            }
        }
        var result=new Dictionary<(int,int),Preset>();
        var owner=new object();
        var instrumentZones=new Dictionary<(int Index,bool Detailed),(int Target,Zone Range,string Settings)[]>();
        tables.TryGetValue("pmod",out var pm);tables.TryGetValue("imod",out var im);
        bool haveMods=pm!=null && im!=null && pm.Length%10==0 && im.Length%10==0;
        for(int i=0;i<presets.Length/38-1;i++) {
            int p=i*38, bank=U16(presets,p+22), program=U16(presets,p+20);
            var zones=new HashSet<Zone>();
            List<DrumLayer>? layers=bank==128 && haveMods?[]:null;
            foreach(var (idx,pr,ps) in ReadZones(U16(presets,p+24),U16(presets,p+62),pb,pg,41,inst.Length/22-1,layers==null?null:pm)) {
                var key=(idx,layers!=null);
                if(!instrumentZones.TryGetValue(key,out var instrument))
                    instrumentZones[key]=instrument=ReadZones(U16(inst,idx*22+20),U16(inst,(idx+1)*22+20),ib,ig,53,samples,layers==null?null:im).ToArray();
                foreach(var (sample,ir,ins) in instrument) {
                    Zone z=pr.Intersect(ir);
                    if(z.Low>z.High || z.Soft>z.Loud)continue;
                    zones.Add(z);layers?.Add(new(z,sample,ps,ins));
                }
            }
            string name=Encoding.Latin1.GetString(presets,p,20).Split('\0')[0].Trim();
            result[(bank,program)]=new(bank,program,name,zones.ToList()){DrumSound=layers==null?null:new(owner,layers)};
        }
        if(result.Count==0) throw new InvalidDataException("プリセットがありません。");
        return new(){Path=System.IO.Path.GetFullPath(file),Presets=result};
    }
}
