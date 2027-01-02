using System.Globalization;
using System.IO;
using System.Text;
using System.Text.RegularExpressions;

namespace CfgStudio;

record Address(bool Drum,int Bank,int Number) {
    public string Code => $"{(Drum?"D":"B")}{Bank:000} · {Number:000}";
    public string Family => !Drum ? (Bank==0?Families[Number/8]:$"Bank {Bank} / {Number/8*8:000}–{Number/8*8+7:000}") :
        Number switch {35 or 36=>"キック",37=>"サイドスティック",38 or 40=>"スネア",39=>"クラップ",41 or 43 or 45 or 47 or 48 or 50=>"タム",
            42 or 44 or 46=>"ハイハット",49 or 57=>"クラッシュ",51 or 59=>"ライド",52=>"チャイナ",53=>"ライドベル",55=>"スプラッシュ",
            54=>"タンバリン",56=>"カウベル",58=>"ヴィブラスラップ",60 or 61=>"ボンゴ",>=62 and <=64=>"コンガ",65 or 66=>"ティンバレス",
            67 or 68=>"アゴゴ",69=>"カバサ",70=>"マラカス",71 or 72=>"ホイッスル",73 or 74=>"ギロ",75=>"クラベス",
            76 or 77=>"ウッドブロック",78 or 79=>"クイーカ",80 or 81=>"トライアングル",_=>$"打楽器 {Number}"};
    static readonly string[] Families=["ピアノ","鍵盤打楽器","オルガン","ギター","ベース","ストリングス","アンサンブル","ブラス","リード","パイプ","シンセリード","シンセパッド","シンセFX","民族楽器","打楽器音色","効果音"];
}

sealed class Row {
    public required Address Addr {get;init;}
    public string? FontPath {get;init;}
    public required Preset Preset {get;init;}
    public int? SourceKey {get;init;}
    public int? Original {get;init;}
    public int? Proposed {get;set;}
    public int? Manual {get;set;}
    public bool KeepOriginal {get;set;}
    public string Options {get;init;}="";
    public string Label {get;init;}="";
    public int Line {get;init;}=-1;
    public Reading? Input {get;set;}
    public Reading? At100 {get;set;}
    public Reading? Reference {get;set;}
    public Reading? Verified {get;set;}
    public int? VerifiedAmp {get;set;}
    public double? TargetDb {get;set;}
    public double? AfterPeakDb {get;set;}
    public bool AfterIsKWeighted {get;set;}
    public string Basis {get;set;}="";
    public string DisplayBasis=>KeepOriginal?"元に固定":Manual.HasValue?"手動設定":Basis;
    public string Detail {get;set;}="未測定";
    public int? Final => KeepOriginal ? Original : Manual ?? Proposed ?? Original;
    public string AddressLabel => Addr.Code;
    public string Name => string.IsNullOrWhiteSpace(Label)?(Addr.Drum?$"{Preset.Name} · Key {Addr.Number}":Preset.Name):Label;
    public string Family => Addr.Family;
    public string OldAmp => Original?.ToString()??"SF2";
    public string NewAmp => Final?.ToString()??"SF2";
    public string Level => Input?.Level.ToString("0.0")??"—";
    public string Peak => Input?.PeakDb.ToString("0.0")??"—";
    public double? ResidualErrorDb => AfterPeakDb.HasValue && TargetDb.HasValue ? AfterPeakDb.Value - TargetDb.Value : null;
    public string ErrorLabel => ResidualErrorDb is double err && double.IsFinite(err) ? err.ToString("+0.00;-0.00;0.00") : "—";
    public string Status => KeepOriginal ? "元の設定を固定" : Verified!=null&&VerifiedAmp==Final ?
        (Verified.PeakDb>=-0.1?"ピーク注意":Input!=null && double.TryParse(Change,out double predicted) && Math.Abs(Verified.Level-Input.Level-predicted)>1?"検算差あり":"検算済み") : Manual.HasValue&&Basis==""?"手動":Detail;
    public string Change {
        get {
            if (Final is int a && a > 0) {
                if (Original is > 0) return (20 * Math.Log10((double)a / Original.Value)).ToString("+0.0;-0.0;0.0");
                if (At100 is { } raw && Input is { } b) return (raw.Level + 20 * Math.Log10(a / 100d) - b.Level).ToString("+0.0;-0.0;0.0");
                if (AfterPeakDb is double after && Input is { } inp) {
                    double baseDb = AfterIsKWeighted ? inp.Level : inp.PeakDb;
                    if (double.IsFinite(after) && double.IsFinite(baseDb))
                        return (after - baseDb).ToString("+0.0;-0.0;0.0");
                }
            }
            return "—";
        }
    }
    public string Mapping(string filename,int? amp) => $"%font {Cfg.Quote(filename)} {Preset.Bank} {Preset.Program}"+
        (SourceKey is int k?$" {k}":"")+(string.IsNullOrEmpty(Options)?"":Options)+(amp is int n?$" amp={n}":"");
}

sealed class Cfg {
    static readonly Regex Map = new(@"^(?<lead>\s*(?<slot>\d+)\s+%font\s+)(?<file>""[^""]+""|[^\s#]+)\s+(?<b>\d+)\s+(?<p>\d+)(?:\s+(?<k>\d+)(?=\s|#|$))?(?<opts>[^#]*)(?<comment>#.*)?$",RegexOptions.IgnoreCase);
    static readonly Regex Amp = new(@"(?<!\S)amp=(\d+)(?=\s|$)",RegexOptions.IgnoreCase);
    static readonly Regex Header = new(@"^\s*(bank|drumset)\s+(\d+)\s*(?:#.*)?$",RegexOptions.IgnoreCase);
    public required SoundFont Font {get;init;}
    public IReadOnlyList<SoundFont> LoadedFonts {get;init;}=[];
    public string FontFor(Row row)=>row.FontPath??Font.Path;
    public Cfg Reimport(string path)=>Import(LoadedFonts.Count>0?LoadedFonts:[Font],path);
    public Cfg CloneFresh() {
        if (Template != null) return Reimport(Template);
        var clonedRows = Rows.Select(r => new Row {
            Addr = r.Addr,
            FontPath = FontFor(r),
            Preset = r.Preset,
            SourceKey = r.SourceKey,
            Original = r.Original,
            Options = r.Options,
            Label = r.Label,
            Line = r.Line
        }).ToList();
        return new Cfg {
            Font = Font,
            LoadedFonts = LoadedFonts.Count > 0 ? LoadedFonts : [Font],
            Rows = clonedRows,
            SourcePath = SourcePath,
            MissingSources = MissingSources,
            Newline = Newline,
            Encoding = Encoding
        };
    }
    public required List<Row> Rows {get;init;}
    public string? Template {get;init;}
    public string? SourcePath {get;init;}
    public IReadOnlyList<string> MissingSources {get;init;}=[];
    public string? OriginalText {get;init;}
    public string[]? Lines {get;init;}
    public string Newline {get;init;}="\r\n";
    public Encoding Encoding {get;init;}=new UTF8Encoding(false);
    public int Skipped {get;private set;}
    public int Relinked {get;private set;}
    public bool OtherPaths {get;private set;}
    public static string Quote(string s) => "\""+s.Replace('\\','/').Replace("\"","").Replace('\r',' ').Replace('\n',' ')+"\"";
    public static Cfg FromFont(SoundFont sf)=>FromFonts([sf]);
    public static Cfg FromFonts(IReadOnlyList<SoundFont> fonts) {
        if (fonts.Count == 0) throw new InvalidDataException("SoundFont が指定されていません。");
        var byAddress = new Dictionary<Address, Row>();
        foreach (var sf in fonts) AddFontPresets(sf, byAddress);
        var rows = byAddress.Values.OrderBy(r => r.Addr.Drum ? 1 : 0).ThenBy(r => r.Addr.Bank).ThenBy(r => r.Addr.Number).ToList();
        return new Cfg { Font = fonts[0], LoadedFonts = fonts.ToList(), Rows = rows };
    }
    public static Cfg Combine(IReadOnlyList<Cfg> docs) {
        if (docs.Count == 0) throw new InvalidDataException("音源が指定されていません。");
        if (docs.Count == 1) return docs[0];
        var byAddress = new Dictionary<Address, Row>();
        var fontByPath = new Dictionary<string, SoundFont>(StringComparer.OrdinalIgnoreCase);
        foreach (var doc in docs) {
            foreach (var sf in doc.LoadedFonts.Count > 0 ? doc.LoadedFonts : [doc.Font])
                fontByPath.TryAdd(sf.Path, sf);
            foreach (var r in doc.Rows) {
                byAddress[r.Addr] = new Row {
                    Addr = r.Addr,
                    FontPath = doc.FontFor(r),
                    Preset = r.Preset,
                    SourceKey = r.SourceKey,
                    Original = r.Original,
                    Options = r.Options,
                    Label = r.Label
                };
            }
        }
        if (byAddress.Count == 0 || fontByPath.Count == 0)
            throw new InvalidDataException("統合できる音色が見つかりません。");
        var rows = byAddress.Values.OrderBy(r => r.Addr.Drum ? 1 : 0).ThenBy(r => r.Addr.Bank).ThenBy(r => r.Addr.Number).ToList();
        var loaded = fontByPath.Values.ToList();
        var missing = docs.SelectMany(d => d.MissingSources).Distinct(StringComparer.OrdinalIgnoreCase).ToList();
        return new Cfg { Font = loaded[0], LoadedFonts = loaded, Rows = rows, SourcePath = docs[0].Template ?? docs[0].SourcePath, MissingSources = missing };
    }
    static void AddFontPresets(SoundFont sf, Dictionary<Address, Row> byAddress) {
        foreach (var p in sf.Presets.Values.OrderBy(x => x.Bank).ThenBy(x => x.Program)) {
            if (p.Program > 127 || p.Bank > 128) continue;
            if (p.Bank != 128) {
                var addr = new Address(false, p.Bank, p.Program);
                byAddress[addr] = new Row { Addr = addr, FontPath = sf.Path, Preset = p };
            } else {
                foreach (int k in Enumerable.Range(0, 128).Where(k => p.Zones.Any(z => z.Low <= k && z.High >= k))) {
                    var addr = new Address(true, p.Program, k);
                    byAddress[addr] = new Row { Addr = addr, FontPath = sf.Path, Preset = p, SourceKey = k, Label = $"{p.Name} · {k}" };
                }
            }
        }
    }
    static string NormalizeOptions(string opts) {
        string cleaned = Regex.Replace(Amp.Replace(opts, ""), @"\s+", " ").Trim();
        return cleaned.Length > 0 ? " " + cleaned : "";
    }
    static readonly Regex BadHeader = new(@"^\s*(?:bank|drumset)\b", RegexOptions.IgnoreCase);
    static readonly Regex Assignment = new(@"^\s*(\d+)\s+");
    static readonly Regex AmpAny = new(@"(?<!\S)amp=", RegexOptions.IgnoreCase);
    static readonly Regex Directive = new(@"^\s*(source|trysource|dir|soundfont)\s+(""[^""]+""|[^\s#]+)", RegexOptions.IgnoreCase);
    public static bool HasExpandableDirectives(string file) {
        var (text, _) = ReadText(file);
        foreach (string raw in Regex.Split(text, "\r\n|\n|\r")) {
            var d = Directive.Match(raw);
            if (d.Success && !d.Groups[1].Value.Equals("dir", StringComparison.OrdinalIgnoreCase)) return true;
        }
        return false;
    }
    static string? ResolveFromDirs(string refPath, IReadOnlyList<string> baseDirs) {
        foreach (string baseDir in baseDirs) {
            try {
                foreach (string candidate in new[] { Path.GetFullPath(refPath, baseDir), Path.Combine(baseDir, Path.GetFileName(refPath)) }) {
                    if (File.Exists(candidate)) return candidate;
                }
            } catch (Exception ex) when (ex is ArgumentException or NotSupportedException or PathTooLongException) {
                continue;
            }
        }
        return null;
    }
    static void ImportExpandedNode(string cfgPath, List<string> inheritedDirs, HashSet<string> visited, int depth,
        Dictionary<string, SoundFont> loadedFonts, Dictionary<Address, Row> byAddress, List<string> missingSources) {
        string full = Path.GetFullPath(cfgPath);
        if (depth > 4 || !visited.Add(full) || !File.Exists(full)) return;
        string currentDir = Path.GetDirectoryName(full)!;
        var searchDirs = new List<string>(inheritedDirs);
        searchDirs.RemoveAll(d => string.Equals(d, currentDir, StringComparison.OrdinalIgnoreCase));
        searchDirs.Insert(0, currentDir);
        int bank = -1;
        bool drum = false;
        var (text, _) = ReadText(full);
        foreach (string raw in Regex.Split(text, "\r\n|\n|\r")) {
            string trimmed = raw.Trim();
            if (trimmed.Length == 0 || trimmed.StartsWith('#')) continue;
            var h = Header.Match(raw);
            if (h.Success) {
                if (int.TryParse(h.Groups[2].Value, out int parsedBank) && parsedBank is >= 0 and <= 127) {
                    bank = parsedBank;
                    drum = h.Groups[1].Value.Equals("drumset", StringComparison.OrdinalIgnoreCase);
                } else {
                    bank = -1;
                }
                continue;
            }
            if (BadHeader.IsMatch(raw)) {
                bank = -1;
                continue;
            }
            var d = Directive.Match(raw);
            if (d.Success) {
                string kind = d.Groups[1].Value;
                string arg = d.Groups[2].Value.Trim('"');
                if (string.IsNullOrWhiteSpace(arg)) continue;
                if (kind.Equals("dir", StringComparison.OrdinalIgnoreCase)) {
                    try {
                        string resolvedDir = Path.GetFullPath(arg, currentDir);
                        if (Directory.Exists(resolvedDir)) {
                            searchDirs.RemoveAll(x => string.Equals(x, resolvedDir, StringComparison.OrdinalIgnoreCase));
                            searchDirs.Insert(0, resolvedDir);
                        }
                    } catch { }
                    continue;
                }
                if (kind.Equals("soundfont", StringComparison.OrdinalIgnoreCase)) {
                    string? sfResolved = ResolveFromDirs(arg, searchDirs);
                    if (sfResolved == null) continue;
                    if (!loadedFonts.TryGetValue(sfResolved, out var baseSf)) {
                        try { baseSf = SoundFont.Open(sfResolved); loadedFonts[sfResolved] = baseSf; } catch { continue; }
                    }
                    AddFontPresets(baseSf, byAddress);
                    continue;
                }
                bool required = kind.Equals("source", StringComparison.OrdinalIgnoreCase);
                string? subPath = ResolveFromDirs(arg, searchDirs);
                if (subPath != null) {
                    ImportExpandedNode(subPath, searchDirs, visited, depth + 1, loadedFonts, byAddress, missingSources);
                } else if (required && !missingSources.Contains(arg, StringComparer.OrdinalIgnoreCase)) {
                    missingSources.Add(arg);
                }
                continue;
            }
            var m = Map.Match(raw);
            if (!m.Success) {
                if (bank >= 0) {
                    var am = Assignment.Match(raw);
                    if (am.Success && int.TryParse(am.Groups[1].Value, out int shadowSlot) && shadowSlot is >= 0 and <= 127) {
                        byAddress.Remove(new Address(drum, bank, shadowSlot));
                    }
                }
                continue;
            }
            if (bank < 0 || bank > 127) continue;
            string name = m.Groups["file"].Value.Trim('"');
            if (string.IsNullOrWhiteSpace(name)) continue;
            string? resolved = ResolveFromDirs(name, searchDirs);
            if (resolved == null) continue;
            if (!loadedFonts.TryGetValue(resolved, out var sf)) {
                try { sf = SoundFont.Open(resolved); loadedFonts[resolved] = sf; } catch { continue; }
            }
            var opts = m.Groups["opts"].Value;
            var amp = Amp.Matches(opts);
            if (!int.TryParse(m.Groups["slot"].Value, out int slot) || slot is < 0 or > 127) continue;
            if (!int.TryParse(m.Groups["b"].Value, out int pb) || pb is < 0 or > 128
                || !int.TryParse(m.Groups["p"].Value, out int pp) || pp is < 0 or > 127) continue;
            if (AmpAny.Matches(opts).Count != amp.Count || amp.Count > 1
                || (amp.Count > 0 && (!int.TryParse(amp[0].Groups[1].Value, out int g) || g is < 0 or > 800))) continue;
            int? sk = null;
            if (m.Groups["k"].Success) {
                if (!int.TryParse(m.Groups["k"].Value, out int k) || k is < 0 or > 127) continue;
                sk = k;
            }
            if (!sf.Presets.TryGetValue((pb, pp), out var p)) continue;
            var addr = new Address(drum, bank, slot);
            byAddress[addr] = new Row {
                FontPath = sf.Path, Addr = addr, Preset = p,
                Original = amp.Count > 0 ? int.Parse(amp[0].Groups[1].Value) : null,
                SourceKey = sk, Options = NormalizeOptions(opts),
                Label = m.Groups["comment"].Value.TrimStart('#', ' ')
            };
        }
    }
    public static Cfg? TryImportExpandedSources(string file) {
        string full = Path.GetFullPath(file);
        var loadedFonts = new Dictionary<string, SoundFont>(StringComparer.OrdinalIgnoreCase);
        var byAddress = new Dictionary<Address, Row>();
        var missingSources = new List<string>();
        ImportExpandedNode(full, [], new HashSet<string>(StringComparer.OrdinalIgnoreCase), 0, loadedFonts, byAddress, missingSources);
        if (byAddress.Count == 0 || loadedFonts.Count == 0) return null;
        var fontList = loadedFonts.Values.ToList();
        var rows = byAddress.Values.OrderBy(r => r.Addr.Drum ? 1 : 0).ThenBy(r => r.Addr.Bank).ThenBy(r => r.Addr.Number).ToList();
        return new Cfg { Font = fontList[0], LoadedFonts = fontList, Rows = rows, SourcePath = full, MissingSources = missingSources };
    }
    public static (string Text,Encoding Enc) ReadText(string path) {
        byte[] bytes=File.ReadAllBytes(path);
        if(bytes.AsSpan().StartsWith(Encoding.UTF8.Preamble)) return (Encoding.UTF8.GetString(bytes,3,bytes.Length-3),new UTF8Encoding(true));
        if(bytes.AsSpan().StartsWith(Encoding.Unicode.Preamble)) return (Encoding.Unicode.GetString(bytes,2,bytes.Length-2),Encoding.Unicode);
        if(bytes.AsSpan().StartsWith(Encoding.BigEndianUnicode.Preamble)) return (Encoding.BigEndianUnicode.GetString(bytes,2,bytes.Length-2),Encoding.BigEndianUnicode);
        try {var enc=new UTF8Encoding(false,true);return(enc.GetString(bytes),enc);}
        catch(DecoderFallbackException){Encoding.RegisterProvider(CodePagesEncodingProvider.Instance);var cp=Encoding.GetEncoding(932,EncoderFallback.ExceptionFallback,DecoderFallback.ExceptionFallback);return(cp.GetString(bytes),cp);}
    }
    public static List<string> NearbyFonts(string cfg) {
        var (text,_)=ReadText(cfg);
        string dir=Path.GetDirectoryName(Path.GetFullPath(cfg))!;
        var files=new List<string>();
        var seen=new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach(string l in text.Split('\n')) {
            var m=Map.Match(l.TrimEnd('\r')); if(!m.Success)continue;
            string name=m.Groups["file"].Value.Trim('"');
            if(string.IsNullOrWhiteSpace(name)||!seen.Add(name))continue;
            foreach(string path in new[]{Path.GetFullPath(name,dir),Path.Combine(dir,Path.GetFileName(name))}) {
                if(File.Exists(path)){if(!files.Contains(path,StringComparer.OrdinalIgnoreCase))files.Add(path);break;}
            }
        }
        return files;
    }
    public static Cfg Import(SoundFont sf,string file)=>Import([sf],file);
    public static Cfg Import(IReadOnlyList<SoundFont> fonts,string file) {
        var paths=new Dictionary<string,SoundFont>(StringComparer.OrdinalIgnoreCase);
        foreach(var f in fonts) paths.TryAdd(f.Path,f);
        var byName=fonts.GroupBy(f=>Path.GetFileName(f.Path),StringComparer.OrdinalIgnoreCase)
            .Where(g=>g.Count()==1).ToDictionary(g=>g.Key,g=>g.First(),StringComparer.OrdinalIgnoreCase);
        string dir=Path.GetDirectoryName(Path.GetFullPath(file))!;
        var (text,enc)=ReadText(file);
        string[] lines=Regex.Split(text,"\r\n|\n|\r");
        var doc=new Cfg(){Font=fonts[0],LoadedFonts=fonts,Template=file,OriginalText=text,Lines=lines,Newline=text.Contains("\r\n")?"\r\n":text.Contains('\n')?"\n":"\r",Rows=[],Encoding=enc};
        int bank=-1; bool drum=false;
        var lastAssignments=new Dictionary<Address,int>();
        for(int i=0;i<lines.Length;i++) {
            string l=lines[i];var h=Header.Match(l);
            if(h.Success){
                if(int.TryParse(h.Groups[2].Value,out int parsedBank)&&parsedBank is >=0 and <=127){
                    bank=parsedBank;
                    drum=h.Groups[1].Value.Equals("drumset",StringComparison.OrdinalIgnoreCase);
                } else {bank=-1;doc.OtherPaths=true;}
                continue;
            }
            if(Regex.IsMatch(l,@"^\s*(?:bank|drumset)\b",RegexOptions.IgnoreCase)){bank=-1;doc.OtherPaths=true;continue;}
            var assignment=Regex.Match(l,@"^\s*(\d+)\s+");
            if(bank>=0 && assignment.Success && int.TryParse(assignment.Groups[1].Value,out int dest) && dest is >=0 and <=127)
                lastAssignments[new Address(drum,bank,dest)]=i;
            if(Regex.IsMatch(l,@"^\s*(?:source|trysource|dir|soundfont|[0-9]+\s+[^%])\b",RegexOptions.IgnoreCase))doc.OtherPaths=true;
            var m=Map.Match(l);if(!m.Success){if(assignment.Success)doc.OtherPaths=true;if(l.Contains("%font",StringComparison.OrdinalIgnoreCase)&&!l.TrimStart().StartsWith('#'))doc.Skipped++;continue;}
            string name=m.Groups["file"].Value.Trim('"');
            if(string.IsNullOrWhiteSpace(name)){doc.Skipped++;doc.OtherPaths=true;continue;}
            string resolved=Path.GetFullPath(name,dir);
            bool same=paths.TryGetValue(resolved,out var sf);
            bool recover=!same && !File.Exists(resolved) && byName.TryGetValue(Path.GetFileName(name),out sf);
            var opts=m.Groups["opts"].Value;var amp=Amp.Matches(opts);
            bool badSlot=!int.TryParse(m.Groups["slot"].Value,out int slot)||slot is <0 or >127;
            int presetProg=0; bool badPreset=!int.TryParse(m.Groups["b"].Value,out int presetBank)||!int.TryParse(m.Groups["p"].Value,out presetProg)||presetBank is <0 or >128||presetProg is <0 or >127;
            bool badAmp=Regex.Matches(opts,@"(?<!\S)amp=",RegexOptions.IgnoreCase).Count!=amp.Count||
                (amp.Count>0&&(!int.TryParse(amp[0].Groups[1].Value,out int gain)||gain is <0 or >800));
            if(bank<0||bank>127||badSlot||(!same&&!recover)||amp.Count>1||badAmp||badPreset||
               (m.Groups["k"].Success&&(!int.TryParse(m.Groups["k"].Value,out int key)||key is <0 or >127))||
               sf==null||!sf.Presets.TryGetValue((presetBank,presetProg),out var p)) {
                doc.Skipped++;doc.OtherPaths=true;continue;
            }
            if(recover)doc.Relinked++;
            string label=m.Groups["comment"].Value.TrimStart('#',' ');
            var row=new Row(){Line=i,FontPath=sf.Path,Addr=new(drum,bank,slot),Preset=p,Original=amp.Count>0?int.Parse(amp[0].Groups[1].Value):null,
                SourceKey=m.Groups["k"].Success?int.Parse(m.Groups["k"].Value):null,Options=NormalizeOptions(opts),Label=label};
            doc.Rows.Add(row);
        }
        int shadowed=doc.Rows.RemoveAll(r=>lastAssignments[r.Addr]!=r.Line);
        doc.Skipped+=shadowed;
        if(doc.Rows.Count==0) throw new InvalidDataException("このSF2を直接参照する %font 行が見つかりません。source の場合は参照先のCFGを開いてください。");
        return doc;
    }
    public void Save(string target) {
        if(!Path.GetExtension(target).Equals(".cfg",StringComparison.OrdinalIgnoreCase))
            throw new IOException("書き出し先には .cfg を指定してください。");
        if(Template!=null && string.Equals(Path.GetFullPath(Template),Path.GetFullPath(target),StringComparison.OrdinalIgnoreCase)
            && File.Exists(target) && ReadText(target).Text!=(OriginalText??string.Join(Newline,Lines!)))
            throw new IOException("元のCFGが他で更新されています。別の名前で保存してください。");
        string dir=Path.GetDirectoryName(Path.GetFullPath(target))!;
        if(OtherPaths && Template!=null && !string.Equals(dir,Path.GetDirectoryName(Path.GetFullPath(Template)),StringComparison.OrdinalIgnoreCase))
            throw new IOException("他の音源や source の相対参照があるため、元のCFGと同じフォルダーに保存してください。");
        string relative=Path.GetRelativePath(dir,Font.Path).Replace('\\','/');
        string result;
        if(Lines!=null) {
            var copy=(string[])Lines.Clone();
            foreach(var r in Rows) {
                string line=copy[r.Line];var m=Map.Match(line);var opts=m.Groups["opts"];
                if(r.Final is int n && n!=r.Original) {
                    var a=Amp.Match(opts.Value);
                    if(a.Success){var digits=a.Groups[1];line=line.Remove(opts.Index+digits.Index,digits.Length).Insert(opts.Index+digits.Index,n.ToString());}
                    else line=line.Insert(opts.Index+opts.Value.TrimEnd().Length," amp="+n+(m.Groups["comment"].Success&&opts.Value.Length==opts.Value.TrimEnd().Length?" ":""));
                }
                var f=m.Groups["file"];string source=FontFor(r);
                if(!string.Equals(Path.GetFullPath(f.Value.Trim('"'),dir),source,StringComparison.OrdinalIgnoreCase))
                    line=line.Remove(f.Index,f.Length).Insert(f.Index,Quote(Path.GetRelativePath(dir,source)));
                copy[r.Line]=line;
            }
            result=string.Join(Newline,copy);
        } else {
            var sb=new StringBuilder();
            foreach(var g in Rows.GroupBy(r=>(r.Addr.Drum,r.Addr.Bank))) {
                sb.AppendLine((g.Key.Drum?"drumset ":"bank ")+g.Key.Bank);
                foreach(var r in g) {
                    string rowRel=Path.GetRelativePath(dir,FontFor(r)).Replace('\\','/');
                    sb.AppendLine($"{r.Addr.Number,3} {r.Mapping(rowRel,r.Final)}  # {r.Name.Replace('\r',' ').Replace('\n',' ')}");
                }
                sb.AppendLine();
            }
            result=sb.ToString();
        }
        string tmp=Path.Combine(dir,".cfgstudio-"+Guid.NewGuid().ToString("N")+".tmp");
        try {
            File.WriteAllText(tmp,result,Encoding);
            if(File.Exists(target))File.Replace(tmp,target,target+"."+DateTime.Now.ToString("yyyyMMdd-HHmmss-fffffff")+".bak");
            else File.Move(tmp,target);
        } finally {File.Delete(tmp);}
    }
}
