using System.Buffers.Binary;
using System.IO;
using System.Text;
namespace CfgStudio;

record Hit(int Note,int Velocity);
record Reading(double Level,double PeakDb,double[] Bands,double Spread);
static class Acoustics {
    public const int Rate=48000, Slot=38400;
    // A tick-zero attack can be truncated by TiMidity++ when another note follows.
    const int ProbeLeadMs=10;
    public static List<Hit> Phrase(Row row, bool perceptualBassRegister = false) {
        List<Hit> hits=[];
        int[] wantedNotes = (perceptualBassRegister && !row.Addr.Drum && row.Addr.Number is >= 32 and <= 39)
            ? [36, 48, 60]
            : [48, 60, 72];
        foreach(int vel in new[]{64,96,127}) {
            if(row.Addr.Drum){hits.Add(new(row.Addr.Number,vel));continue;}
            var keys=Enumerable.Range(0,128).Where(k=>row.Preset.Zones.Any(z=>z.Has(k,vel))).ToList();
            if(keys.Count==0)continue;
            var chosen=new HashSet<int>();
            foreach(int wanted in wantedNotes) chosen.Add(keys.MinBy(k=>Math.Abs(k-wanted)));
            hits.AddRange(chosen.Order().Select(k=>new Hit(k,vel)));
        }
        return hits;
    }
    public static void Midi(string file,bool drums,List<Hit> hits,bool gsReset=false) {
        if(hits.Count==0)throw new InvalidDataException("測定できる鍵域がありません。");
        using var track=new MemoryStream();
        void Event(int delta, params byte[] data) {
            if(delta<0)delta=0;
            int buf=delta&127; while((delta>>=7)>0)buf=(buf<<8)|((delta&127)|128);
            while(true){track.WriteByte((byte)buf);if((buf&128)==0)break;buf>>=8;}track.Write(data);
        }
        int ch=drums?9:0;byte cc=(byte)(176+ch);
        Event(0,255,81,3,7,161,32); // 500,000 microseconds per quarter, 1000 ticks per quarter
        if(gsReset)Event(0,240,10,65,16,66,18,64,0,127,0,65,247); // GS reset to match Sc88Recording velocity curve
        Event(0,cc,7,100); Event(0,cc,11,127);Event(0,cc,91,0);Event(0,cc,93,0);
        Event(0,(byte)(192+ch),0);
        int gap=ProbeLeadMs*2; // 1000 PPQ at 120 BPM
        foreach(var h in hits) {
            Event(gap,(byte)(144+ch),(byte)h.Note,(byte)h.Velocity);
            Event(1080,(byte)(128+ch),(byte)h.Note,0);Event(400,cc,120,0);gap=120;
        }
        Event(gap,255,47,0);
        using var output=File.Create(file);output.Write("MThd"u8);output.Write(new byte[]{0,0,0,6,0,0,0,1,3,232});output.Write("MTrk"u8);
        Span<byte> len=stackalloc byte[4];BinaryPrimitives.WriteInt32BigEndian(len,(int)track.Length);output.Write(len);track.Position=0;track.CopyTo(output);
    }
    public static byte[] Clip(string file,int seconds) {
        using var r=new BinaryReader(File.OpenRead(file));
        if(r.BaseStream.Length<12)throw new InvalidDataException("WAV が不完全です。");
        string Id()=>Encoding.ASCII.GetString(r.ReadBytes(4));
        if(Id()!="RIFF")throw new InvalidDataException("WAV 形式が不正です。");
        long end=8L+r.ReadUInt32();if(Id()!="WAVE"||end>r.BaseStream.Length)throw new InvalidDataException("WAV が不完全です。");
        bool pcm=false;long dataStart=-1,dataSize=0;
        while(r.BaseStream.Position+8<=end){
            string id=Id();long size=r.ReadUInt32(),start=r.BaseStream.Position;
            if(start+size>end)break;
            if(id=="fmt " && size>=16)pcm=r.ReadUInt16()==1&&r.ReadUInt16()==2&&r.ReadUInt32()==Rate&&r.ReadUInt32()==Rate*4&&r.ReadUInt16()==4&&r.ReadUInt16()==16;
            if(id=="data"){if(dataStart>=0)throw new InvalidDataException("WAV に複数の data チャンクがあります。");dataStart=start;dataSize=size;}
            r.BaseStream.Position=start+size+(size&1);
        }
        if(pcm&&dataStart>=0){
            long skip=(long)seconds*Rate*4;
            if(skip<0||skip>=dataSize)throw new InvalidDataException("試聴開始位置が曲の範囲外です。");
            r.BaseStream.Position=dataStart+skip;
            int n=(int)Math.Min(dataSize-skip,Rate*4*12);
            byte[] sample=r.ReadBytes(n);
            if(sample.Length!=n)throw new InvalidDataException("WAV データが途中で切れています。");
            using var result=new MemoryStream();using var w=new BinaryWriter(result);
            w.Write("RIFF"u8);w.Write(36+n);w.Write("WAVEfmt "u8);w.Write(16);w.Write((short)1);w.Write((short)2);
            w.Write(Rate);w.Write(Rate*4);w.Write((short)4);w.Write((short)16);w.Write("data"u8);w.Write(n);w.Write(sample);
            return result.ToArray();
        }
        throw new InvalidDataException("曲のステレオPCMが見つかりません。");
    }
    public static (double Lufs,double PeakDb) MixLoudness(string file) {
        using var r=new BinaryReader(File.OpenRead(file));
        if(r.BaseStream.Length<12)throw new InvalidDataException("WAV が不完全です。");
        string Id()=>Encoding.ASCII.GetString(r.ReadBytes(4));
        if(Id()!="RIFF")throw new InvalidDataException("WAV 形式が不正です。");
        long end=8L+r.ReadUInt32();if(Id()!="WAVE"||end>r.BaseStream.Length)throw new InvalidDataException("WAV が不完全です。");
        bool format=false;long dataStart=-1,dataSize=0;
        while(r.BaseStream.Position+8<=end) {
            string id=Id();long size=r.ReadUInt32();long start=r.BaseStream.Position;
            if(start+size>end)throw new InvalidDataException("WAV チャンクが不完全です。");
            if(id=="fmt "&&size>=16)format=r.ReadUInt16()==1&&r.ReadUInt16()==2&&r.ReadUInt32()==Rate&&
                r.ReadUInt32()==Rate*4&&r.ReadUInt16()==4&&r.ReadUInt16()==16;
            if(id=="data"){
                if(size>256L*1024*1024)throw new InvalidDataException("基準曲の WAV が長すぎます。");
                if(dataStart>=0)throw new InvalidDataException("WAV に複数の data チャンクがあります。");
                dataStart=start;dataSize=size;
            }
            r.BaseStream.Position=start+size+(size&1);
        }
        if(!format||dataStart<0)throw new InvalidDataException("基準曲のステレオ48 kHz WAV が不正です。");
        const int window=Rate*4/10,hop=Rate/10,chunkSize=64*1024;
        var left=new KFilter();var right=new KFilter();
        var ringL=new double[window];var ringR=new double[window];
        double sumL=0,sumR=0;var blocks=new List<double>();int peak=0;
        byte[] buf=new byte[chunkSize];
        r.BaseStream.Position=dataStart;
        long remaining=dataSize;
        int carry=0;
        long f=0;
        while(remaining>0) {
            int want=(int)Math.Min(remaining,chunkSize-carry);
            int read=r.BaseStream.Read(buf,carry,want);
            if(read==0)throw new InvalidDataException("WAV データが途中で切れています。");
            remaining-=read;
            int total=carry+read;
            int frameBytes=(total/4)*4;
            for(int pos=0;pos<frameBytes;pos+=4,f++) {
                int a=BinaryPrimitives.ReadInt16LittleEndian(buf.AsSpan(pos,2));
                int b=BinaryPrimitives.ReadInt16LittleEndian(buf.AsSpan(pos+2,2));
                peak=Math.Max(peak,Math.Max(Math.Abs(a),Math.Abs(b)));
                double l=left.Run(a/32768d),rr=right.Run(b/32768d);
                int j=(int)(f%window);
                sumL=Math.Max(0.0,sumL+l*l-ringL[j]);sumR=Math.Max(0.0,sumR+rr*rr-ringR[j]);ringL[j]=l*l;ringR[j]=rr*rr;
                if(f>=window-1 && (f-window+1)%hop==0)blocks.Add((sumL+sumR)/window);
            }
            carry=total-frameBytes;
            if(carry>0)Buffer.BlockCopy(buf,frameBytes,buf,0,carry);
        }
        if(blocks.Count==0)throw new InvalidDataException("基準曲の WAV が短すぎます。");
        double peakDb=20*Math.Log10(Math.Max(1,peak)/32768d);
        const double offset=-0.691;
        double absoluteEnergy=Math.Pow(10,(-70-offset)/10);
        var absolute=blocks.Where(e=>e>=absoluteEnergy).ToArray();
        if(absolute.Length==0)return(double.NegativeInfinity,peakDb);
        double first=offset+10*Math.Log10(absolute.Average());
        double relativeEnergy=Math.Pow(10,(first-10-offset)/10);
        var gated=absolute.Where(e=>e>=relativeEnergy).ToArray();
        if(gated.Length==0)return(double.NegativeInfinity,peakDb);
        double integrated=offset+10*Math.Log10(gated.Average());
        return(integrated,peakDb);
    }
    sealed class Biquad(double b0,double b1,double b2,double a1,double a2) {
        double z1,z2;
        public double Run(double x){double y=b0*x+z1;z1=b1*x-a1*y+z2;z2=b2*x-a2*y;return y;}
    }
    sealed class KFilter {
        readonly Biquad shelf=new(1.53512485958697,-2.69169618940638,1.19839281085285,-1.69065929318241,.73248077421585);
        readonly Biquad high=new(1,-2,1,-1.99004745483398,.99007225036621);
        public double Run(double x)=>high.Run(shelf.Run(x));
    }
    public static double Median(IEnumerable<double> src) {
        var a=src.Order().ToArray();return a.Length==0?double.NaN:(a[(a.Length-1)/2]+a[a.Length/2])/2;
    }
    public static Reading Measure(string file,List<Hit> hits,bool drum,bool requireAllBands=true) {
        using var r=new BinaryReader(File.OpenRead(file));
        if(r.BaseStream.Length<12)throw new InvalidDataException("WAV が不完全です。");
        string Id()=>Encoding.ASCII.GetString(r.ReadBytes(4));
        if(Id()!="RIFF")throw new InvalidDataException("WAV を読み込めません。");
        long end=8L+r.ReadUInt32();if(Id()!="WAVE"||end>r.BaseStream.Length)throw new InvalidDataException("WAV が不完全です。");
        bool format=false;byte[]? data=null;
        while(r.BaseStream.Position+8<=end) {
            string id=Id();uint size=r.ReadUInt32();long p=r.BaseStream.Position;
            if(p+size>end)throw new InvalidDataException("WAV チャンクが不完全です。");
            if(id=="fmt "&&size>=16)format=r.ReadUInt16()==1&&r.ReadUInt16()==2&&r.ReadUInt32()==Rate&&r.ReadUInt32()==Rate*4&&r.ReadUInt16()==4&&r.ReadUInt16()==16;
            if(id=="data"){if(size>64*1024*1024)throw new InvalidDataException("予期しないテスト音声長です。");if(data!=null)throw new InvalidDataException("WAV に複数の data チャンクがあります。");data=r.ReadBytes((int)size);if(data.Length!=size)throw new InvalidDataException("WAV データが途中で切れています。");}
            r.BaseStream.Position=p+size+(size&1);
        }
        if(!format||data==null)throw new InvalidDataException("測定用ステレオ48 kHz WAV の形式が不正です。");
        return MeasurePcm(data,hits,drum,requireAllBands,Rate*ProbeLeadMs/1000);
    }
    internal static Reading MeasurePcm(byte[] data,List<Hit> hits,bool drum,bool requireAllBands=true,int startFrame=0) {
        if(hits.Count==0||data.Length%4!=0||data.Length/4<(long)(hits.Count-1)*Slot+Rate/2+startFrame)throw new InvalidDataException("測定用ステレオ48 kHz WAV の長さが不正です。");
        int window=drum?Rate/10:Rate*4/10,peak=0;
        var left=new KFilter();var right=new KFilter();double[] ring=new double[window],maxima=new double[hits.Count];double sum=0;
        for(int f=0;f<data.Length/4-startFrame;f++) {
            int pos=(startFrame+f)*4;
            int a=BinaryPrimitives.ReadInt16LittleEndian(data.AsSpan(pos)), b=BinaryPrimitives.ReadInt16LittleEndian(data.AsSpan(pos+2));
            peak=Math.Max(peak,Math.Max(Math.Abs(a),Math.Abs(b)));
            double l=left.Run(a/32768d),rr=right.Run(b/32768d),energy=(l*l+rr*rr)*.5;
            int j=f%window;sum=Math.Max(0.0,sum+energy-ring[j]);ring[j]=energy;
            int h=f/Slot, t=f%Slot;
            if(h<hits.Count && t>=window-1 && t<Rate*.54)maxima[h]=Math.Max(maxima[h],sum/window);
        }
        var db=maxima.Select(x=>10*Math.Log10(Math.Max(x,1e-16))).ToArray();
        var bands=new[]{64,96,127}.Select(v=>Median(hits.Select((h,i)=>(h,i)).Where(x=>x.h.Velocity==v).Select(x=>db[x.i]))).ToArray();
        double peakDb=20*Math.Log10(Math.Max(1,peak)/32768d);
        if(requireAllBands){
            if(bands.Any(v=>!double.IsFinite(v)||v < -70))throw new InvalidDataException("無音または薄いレイヤー（測定保留）");
            return new(Median(bands),peakDb,bands,db.Max()-db.Min());
        }
        var audibleBands=bands.Where(v=>double.IsFinite(v)&&v >= -70).ToArray();
        if(!double.IsFinite(peakDb)||peakDb < -60)throw new InvalidDataException("無音または薄いレイヤー（測定保留）");
        return new(audibleBands.Length==0?peakDb:Median(audibleBands),peakDb,bands,db.Max()-db.Min());
    }
}
