using System.Buffers.Binary;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace CfgStudio;

// The two different piano rhythms identify the score and measure the recording's start, clock drift and gain stability.
sealed record Sc88Patch(Address Address, int StartMs, List<Hit> Hits);
sealed record Sc88Level(Address Address, Reading Value);
sealed record Sc88Recording(int Protocol,string Source,string WaveSha256,double DriftPpm,double MarkerGainDifferenceDb,List<Sc88Level> Levels) {
    public static string Installed => Path.Combine(Path.GetDirectoryName(Preferences.FilePath)!,"sc88-recording-v1.json");
    public static Sc88Recording? Load(string file) {
        if(!File.Exists(file))return null;
        var result=JsonSerializer.Deserialize<Sc88Recording>(File.ReadAllText(file));
        if(result?.Protocol!=1||string.IsNullOrWhiteSpace(result.Source)||string.IsNullOrWhiteSpace(result.WaveSha256)||!double.IsFinite(result.DriftPpm)||!double.IsFinite(result.MarkerGainDifferenceDb)||result.Levels is not {Count:>=2 and <=175}||
            result.Levels.Any(x=>x?.Address==null||!Sc88Calibration.Supports(x.Address)||x.Value?.Bands is not {Length:3}||
                !x.Value.Bands.All(double.IsFinite)||!double.IsFinite(x.Value.Level)||!double.IsFinite(x.Value.PeakDb))||
            result.Levels.Select(x=>x.Address).Distinct().Count()!=result.Levels.Count)
            throw new InvalidDataException("SC-88Pro録音基準の形式が不正です。");
        return result;
    }
    public void Save(string file) {
        Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(file))!);
        var temp=file+"."+Guid.NewGuid().ToString("N")+".tmp";
        try{File.WriteAllText(temp,JsonSerializer.Serialize(this));File.Move(temp,file,true);}finally{try{if(File.Exists(temp))File.Delete(temp);}catch{}}
    }
}

static class Sc88Calibration {
    static readonly int[] Intro=[0,320,970,1410,2210,2750], Outro=[0,580,920,1700,2120,2760];
    const int IntroMs=800;
    public static bool Supports(Address a)=>a.Bank==0 && (a.Drum?a.Number is >=35 and <=81:a.Number is >=0 and <128);
    public static List<Hit> Hits(Address a) {
        int[] notes=a.Drum?[a.Number]:[48,60,72];
        return (from velocity in new[]{64,96,127} from note in notes select new Hit(note,velocity)).ToList();
    }
    static List<Sc88Patch> Score(out int endMarker) {
        var result=new List<Sc88Patch>();int time=4500;
        foreach(bool drum in new[]{false,true})
            for(int n=drum?35:0;n<=(drum?81:127);n++){
                var addr=new Address(drum,0,n);var hits=Hits(addr);
                result.Add(new(addr,time+160,hits));time+=160+800*hits.Count+180;
            }
        endMarker=time+500;return result;
    }
    public static void WriteMidi(string file) {
        using var track=new MemoryStream();int last=0;
        void Send(int at,params byte[] bytes) {
            int delta=at-last;if(delta<0)throw new InvalidDataException("MIDIイベントの順序が不正です。");
            Span<byte> data=stackalloc byte[5];int pos=4;data[pos]=(byte)(delta&127);
            while((delta>>=7)>0)data[--pos]=(byte)((delta&127)|128);
            track.Write(data[pos..]);track.Write(bytes);last=at;
        }
        void Select(int at,int ch,int program) {
            byte cc=(byte)(176+ch);
            Send(at,cc,120,0);Send(at,cc,0,0);Send(at,cc,32,3); // Native SC-88Pro map, bank 0
            Send(at,(byte)(192+ch),(byte)program);
            Send(at,cc,7,100);Send(at,cc,11,127);Send(at,cc,10,64);Send(at,cc,91,0);Send(at,cc,93,0);Send(at,cc,94,0);
        }
        void Marker(int at,int[] rhythm){
            Select(at-150,0,0);
            foreach(int step in rhythm){Send(at+step,144,72,100);Send(at+step+130,128,72,0);Send(at+step+140,176,120,0);}
        }
        Send(0,255,81,3,15,66,64); // one millisecond per tick
        Send(0,240,10,65,16,66,18,64,0,127,0,65,247); // GS reset
        Marker(IntroMs,Intro);
        var patches=Score(out int end);
        foreach(var patch in patches){
            int ch=patch.Address.Drum?9:0,at=patch.StartMs;
            Select(at-160,ch,patch.Address.Drum?0:patch.Address.Number);
            foreach(var hit in patch.Hits){
                Send(at,(byte)(144+ch),(byte)hit.Note,(byte)hit.Velocity);
                Send(at+540,(byte)(128+ch),(byte)hit.Note,0);Send(at+740,(byte)(176+ch),120,0);at+=800;
            }
        }
        Marker(end,Outro);Send(end+3600,255,47,0);
        using var m=new MemoryStream();m.Write("MThd"u8);m.Write(new byte[]{0,0,0,6,0,0,0,1,3,232});m.Write("MTrk"u8);
        Span<byte> size=stackalloc byte[4];BinaryPrimitives.WriteInt32BigEndian(size,(int)track.Length);m.Write(size);track.Position=0;track.CopyTo(m);
        Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(file))!);
        string tmp=file+"."+Guid.NewGuid().ToString("N")+".tmp";
        try{File.WriteAllBytes(tmp,m.ToArray());File.Move(tmp,file,true);}finally{try{if(File.Exists(tmp))File.Delete(tmp);}catch{}}
    }

    sealed class Wave : IDisposable {
        readonly BinaryReader input;
        readonly long start;
        readonly int width;
        public long Frames {get;}
        public Wave(string file) {
            input=new BinaryReader(File.OpenRead(file));
            try{
                if(input.BaseStream.Length<12)throw new InvalidDataException("WAVが不完全です。");
                string Id()=>Encoding.ASCII.GetString(input.ReadBytes(4));
                if(Id()!="RIFF")throw new InvalidDataException("RIFF WAVを選択してください。");
                long end=8L+input.ReadUInt32();if(Id()!="WAVE"||end>input.BaseStream.Length)throw new InvalidDataException("WAVが不完全です。");
                int bits=0;long dataStart=-1,dataCount=0;
                while(input.BaseStream.Position+8<=end){
                    string id=Id();long count=input.ReadUInt32(),p=input.BaseStream.Position;
                    if(p+count>end)throw new InvalidDataException("WAVのチャンク長が不正です。");
                    if(id=="fmt "&&count>=16){
                        int fmt=input.ReadUInt16(),channels=input.ReadUInt16();uint rate=input.ReadUInt32(),bytes=input.ReadUInt32();
                        int block=input.ReadUInt16();bits=input.ReadUInt16();
                        if(fmt==65534&&count>=40){input.BaseStream.Position=p+24;fmt=new Guid(input.ReadBytes(16))==new Guid("00000001-0000-0010-8000-00aa00389b71")?1:0;}
                        if(fmt!=1||channels!=2||rate!=48000||bits is not (16 or 24)||block!=2*bits/8||bytes!=rate*block)
                            throw new InvalidDataException("48 kHz・ステレオ・16または24 bit整数PCMで書き出してください。");
                    }
                    if(id=="data"&&dataStart<0){dataStart=p;dataCount=count;}
                    input.BaseStream.Position=p+count+(count&1);
                }
                if(bits!=0&&dataStart>=0){width=bits/8;start=dataStart;Frames=dataCount/(width*2);return;}
                throw new InvalidDataException("WAVのPCMデータがありません。");
            }catch{input.Dispose();throw;}
        }
        public byte[] Read(long frame,int count){
            if(frame<0||count<=0||frame>Frames-count)throw new InvalidDataException("録音が途中で切れています。");
            input.BaseStream.Position=start+frame*2*width;
            byte[] raw=input.ReadBytes(checked(count*2*width));
            if(raw.Length!=count*2*width)throw new EndOfStreamException();
            if(width==2)return raw;
            byte[] pcm=new byte[count*4];
            for(int i=0,j=0;i<raw.Length;i+=3){pcm[j++]=raw[i+1];pcm[j++]=raw[i+2];}
            return pcm;
        }
        public void Dispose()=>input.Dispose();
    }
    static (double Milliseconds,double Db) FindMarker(Wave wav,double earliest,double latest,int[] rhythm){
        int first=Math.Max(0,(int)Math.Floor(earliest/10)),last=(int)Math.Min(latest/10,wav.Frames/480-rhythm[^1]/10-30);
        if(last<first)throw new InvalidDataException("測定用MIDIの合図が入ったWAV全体を選んでください。");
        int blocks=last-first+rhythm[^1]/10+30;var pcm=wav.Read((long)first*480,blocks*480);
        var energy=new double[blocks+1];var saturated=new int[blocks+1];
        for(int i=0;i<blocks;i++){
            double e=0;int clips=0;
            for(int j=0;j<960;j++){int a=BinaryPrimitives.ReadInt16LittleEndian(pcm.AsSpan((i*960+j)*2));e+=(double)a*a;if(Math.Abs(a)>=32760)clips++;}
            energy[i+1]=energy[i]+e/960;saturated[i+1]=saturated[i]+clips;
        }
        double best=double.NegativeInfinity,level=0;int index=-1;
        for(int i=0;i<=last-first;i++){
            double minContrast=double.PositiveInfinity,onTotal=0;bool valid=true;
            foreach(int ms in rhythm){
                int t=i+ms/10;double on=(energy[t+11]-energy[t+3])/8,off=(energy[t+26]-energy[t+19])/7;
                if(saturated[t+13]!=saturated[t]||on<110){valid=false;break;}
                minContrast=Math.Min(minContrast,10*Math.Log10((on+1)/(off+1)));onTotal+=on;
            }
            if(valid&&minContrast>=12){
                double db=10*Math.Log10(onTotal/rhythm.Length/(32768d*32768));
                // A matched rhythm must have six distinct attacks, then choose the position with strongest on windows.
                if(db>best){best=db;index=i;level=db;}
            }
        }
        if(index<0)throw new InvalidDataException("同期用ピアノの6打を確認できません。先頭・末尾の合図、録音レベル、エフェクト設定を確認してください。");
        // The loudest 80 ms of a piano is near the attack. Using that window's nominal
        // start as the note-on can move every measurement 30 ms early on fast attacks.
        var onsets=new List<double>(rhythm.Length);
        foreach(int ms in rhythm){
            int t=index+ms/10;
            double on=(energy[t+11]-energy[t+3])/8,noise=(energy[t+26]-energy[t+19])/7;
            double threshold=Math.Max(on*.01,Math.Max(16,noise*8));
            int run=0;
            for(int offset=Math.Max(0,t*10-40);offset<=t*10+105;offset++){
                double e=0;
                for(int j=0;j<96;j++){
                    int sample=BinaryPrimitives.ReadInt16LittleEndian(pcm.AsSpan((offset*96+j)*2));
                    e+=(double)sample*sample;
                }
                run=e/96>=threshold?run+1:0;
                if(run==2){onsets.Add(first*10+offset-1-ms);break;}
            }
        }
        if(onsets.Count<4)throw new InvalidDataException("同期用ピアノの立ち上がりを特定できません。");
        return (Acoustics.Median(onsets),level);
    }
    public static Sc88Recording Analyze(string file,string source,CancellationToken token,IProgress<int>? progress=null){
        var patches=Score(out int end);
        using var wav=new Wave(file);
        var a=FindMarker(wav,0,IntroMs+5000,Intro);
        double expectedEnd=a.Milliseconds+end-IntroMs;
        var b=FindMarker(wav,expectedEnd-2500,expectedEnd+2500,Outro);
        double scale=(b.Milliseconds-a.Milliseconds)/(end-IntroMs),gain=b.Db-a.Db;
        if(!double.IsFinite(scale)||!double.IsFinite(gain)||Math.Abs(scale-1)>.002||Math.Abs(gain)>1.5)throw new InvalidDataException("開始・終了の合図で時計または録音利得が変わりすぎています。速度と録音レベルを固定してください。");
        var levels=new List<Sc88Level>();
        foreach(var patch in patches){
            token.ThrowIfCancellationRequested();
            long frame=(long)Math.Round((a.Milliseconds+(patch.StartMs-IntroMs)*scale)*48);
            var data=wav.Read(frame,patch.Hits.Count*Acoustics.Slot);
            try{
                var measured=Acoustics.MeasurePcm(data,patch.Hits,patch.Address.Drum);
                if(measured.PeakDb<-.1)levels.Add(new(patch.Address,measured));
            }catch(InvalidDataException){/* Silence or a missing velocity layer: leave this address uncalibrated. */}
            progress?.Report(patches.IndexOf(patch)+1);
        }
        if(levels.Count<2)throw new InvalidDataException("比較に使える録音音色が2件未満です。");
        using var stream=File.OpenRead(file);
        return new(1,source,Convert.ToHexString(SHA256.HashData(stream)),(scale-1)*1e6,gain,levels);
    }
}
