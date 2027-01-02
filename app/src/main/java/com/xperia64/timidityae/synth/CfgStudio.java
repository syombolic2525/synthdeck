package com.xperia64.timidityae.synth;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Single-font CFG data, SF2 preset ranges and the SC-88Pro volume table. */
public final class CfgStudio {
    private CfgStudio() {}
    private static final int MAX_TABLE_BYTES = 1024 * 1024;
    private static final int MAX_SF2_TABLE_BYTES = 32 * 1024 * 1024;

    public static final class Zone {
        public static final Zone ALL = new Zone(0, 127, 0, 127);
        public final int low, high, soft, loud;

        public Zone(int low, int high, int soft, int loud) {
            this.low = low;
            this.high = high;
            this.soft = soft;
            this.loud = loud;
        }

        public Zone intersect(Zone other) {
            return new Zone(Math.max(low, other.low), Math.min(high, other.high),
                    Math.max(soft, other.soft), Math.min(loud, other.loud));
        }

        public boolean has(int key, int velocity) {
            return key >= low && key <= high && velocity >= soft && velocity <= loud;
        }

        boolean coversKey(int key) {
            return key >= low && key <= high;
        }
    }

    public static final class DrumLayer {
        public final Zone zone;
        public final int sample;
        public final String presetSettings;
        public final String instSettings;

        DrumLayer(Zone zone, int sample, String presetSettings, String instSettings) {
            this.zone = zone;
            this.sample = sample;
            this.presetSettings = presetSettings;
            this.instSettings = instSettings;
        }
    }

    public static final class DrumSound {
        public final Object owner;
        public final List<DrumLayer> layers;

        DrumSound(Object owner, List<DrumLayer> layers) {
            this.owner = owner;
            this.layers = layers;
        }

        private static int compareLayerTuple(DrumLayer a, DrumLayer b) {
            int cmp = Integer.compare(a.sample, b.sample);
            if (cmp != 0) return cmp;
            String ap = a.presetSettings == null ? "" : a.presetSettings;
            String bp = b.presetSettings == null ? "" : b.presetSettings;
            cmp = ap.compareTo(bp);
            if (cmp != 0) return cmp;
            String ai = a.instSettings == null ? "" : a.instSettings;
            String bi = b.instSettings == null ? "" : b.instSettings;
            return ai.compareTo(bi);
        }

        private static List<DrumLayer> activeAt(List<DrumLayer> zones, int vel) {
            List<DrumLayer> active = new ArrayList<>();
            for (DrumLayer l : zones) {
                if (l.zone.soft <= vel && vel <= l.zone.loud) {
                    active.add(l);
                }
            }
            Collections.sort(active, DrumSound::compareLayerTuple);
            return active;
        }

        public boolean matches(int key, DrumSound other, int otherKey) {
            if (other == null || owner != other.owner) return false;
            List<DrumLayer> left = new ArrayList<>();
            for (DrumLayer l : layers) {
                if (l.zone.low <= key && key <= l.zone.high) left.add(l);
            }
            List<DrumLayer> right = new ArrayList<>();
            for (DrumLayer l : other.layers) {
                if (l.zone.low <= otherKey && otherKey <= l.zone.high) right.add(l);
            }
            // Layer membership can only change at these velocity boundaries (MIDI note-on is 1..127).
            java.util.TreeSet<Integer> velocities = new java.util.TreeSet<>();
            velocities.add(1);
            for (DrumLayer l : left) {
                if (l.zone.soft >= 1 && l.zone.soft <= 127) velocities.add(l.zone.soft);
                int after = l.zone.loud + 1;
                if (after >= 1 && after <= 127) velocities.add(after);
            }
            for (DrumLayer l : right) {
                if (l.zone.soft >= 1 && l.zone.soft <= 127) velocities.add(l.zone.soft);
                int after = l.zone.loud + 1;
                if (after >= 1 && after <= 127) velocities.add(after);
            }
            boolean any = false;
            for (int vel : velocities) {
                List<DrumLayer> a = activeAt(left, vel);
                List<DrumLayer> b = activeAt(right, vel);
                if (a.size() != b.size()) return false;
                for (int i = 0; i < a.size(); i++) {
                    if (compareLayerTuple(a.get(i), b.get(i)) != 0) return false;
                }
                if (!a.isEmpty()) any = true;
            }
            return any;
        }
    }

    public static final class Preset {
        public final int bank;
        public final int program;
        public final String name;
        public final List<Zone> zones;
        public final DrumSound drumSound;

        Preset(int bank, int program, String name, List<Zone> zones) {
            this(bank, program, name, zones, null);
        }

        Preset(int bank, int program, String name, List<Zone> zones, DrumSound drumSound) {
            this.bank = bank;
            this.program = program;
            this.name = name;
            this.zones = Collections.unmodifiableList(zones);
            this.drumSound = drumSound;
        }
    }

    public static final class SoundFont {
        public final File file;
        public final TreeMap<Integer, Preset> presets;
        public final String displayName;
        public final String sourceKey;
        public final long fileBytes;

        SoundFont(File file, TreeMap<Integer, Preset> presets) {
            this(file, presets, file == null ? null : file.getName(),
                    file == null ? null : file.getAbsolutePath());
        }

        SoundFont(File file, TreeMap<Integer, Preset> presets, String displayName) {
            this(file, presets, displayName, file == null ? displayName : file.getAbsolutePath());
        }

        public SoundFont(File file, TreeMap<Integer, Preset> presets, String displayName, String sourceKey) {
            this(file, presets, displayName, sourceKey, file != null && file.isFile() ? file.length() : 0L);
        }

        public SoundFont(File file, TreeMap<Integer, Preset> presets, String displayName, String sourceKey,
                         long fileBytes) {
            this.file = file;
            this.presets = presets;
            this.displayName = displayName == null || displayName.trim().isEmpty()
                    ? (file == null ? null : file.getName()) : displayName;
            this.sourceKey = sourceKey != null && !sourceKey.isEmpty()
                    ? sourceKey
                    : (file != null ? file.getAbsolutePath() : (this.displayName != null ? this.displayName : ""));
            this.fileBytes = Math.max(0L, fileBytes);
        }

        public static SoundFont open(File file) throws IOException {
            return open(file, file == null ? null : file.getName());
        }

        public static SoundFont open(File file, String displayName) throws IOException {
            if (file == null) throw new IOException("SoundFont ファイルが指定されていません。");
            File abs = file.getAbsoluteFile();
            try (RandomAccessFile raf = new RandomAccessFile(abs, "r")) {
                return open(raf.getChannel(), abs, displayName, abs.getAbsolutePath());
            }
        }

        public static SoundFont open(FileChannel ch, File backingFile, String displayName, String sourceKey)
                throws IOException {
            if (ch == null) throw new IOException("SoundFont ファイルが指定されていません。");
            try {
                long fileLen = ch.size();
                byte[] riff = new byte[12];
                readFully(ch, 0L, riff);
                if (!tag(riff, 0, "RIFF") || !tag(riff, 8, "sfbk")) {
                    throw new IOException("RIFF SoundFont ではありません。");
                }
                long end = 8L + u32(riff, 4);
                if (end < 12 || end > fileLen) throw new IOException("SoundFont ヘッダーが不正です。");
                Map<String, byte[]> tables = new HashMap<>();
                for (Chunk c : chunks(ch, 12, end)) {
                    if (!"LIST".equals(c.id) || c.length < 4) continue;
                    byte[] type = new byte[4];
                    readFully(ch, c.start, type);
                    if (!tag(type, 0, "pdta")) continue;
                    for (Chunk t : chunks(ch, c.start + 4, c.start + c.length)) {
                        if (!(t.id.equals("phdr") || t.id.equals("pbag") || t.id.equals("pmod") || t.id.equals("pgen")
                                || t.id.equals("inst") || t.id.equals("ibag") || t.id.equals("imod") || t.id.equals("igen")
                                || t.id.equals("shdr"))) continue;
                        if (t.length > MAX_SF2_TABLE_BYTES) throw new IOException("SoundFont のテーブルが大きすぎます。");
                        byte[] data = new byte[(int) t.length];
                        readFully(ch, t.start, data);
                        if (tables.containsKey(t.id)) throw new IOException("SoundFont に重複したテーブルがあります: " + t.id);
                        tables.put(t.id, data);
                    }
                }
                byte[] phdr = table(tables, "phdr", 38);
                byte[] pbag = table(tables, "pbag", 4);
                byte[] pgen = table(tables, "pgen", 4);
                byte[] inst = table(tables, "inst", 22);
                byte[] ibag = table(tables, "ibag", 4);
                byte[] igen = table(tables, "igen", 4);
                byte[] shdr = table(tables, "shdr", 46);
                byte[] pmod = tables.get("pmod");
                byte[] imod = tables.get("imod");
                boolean haveMods = pmod != null && imod != null && pmod.length % 10 == 0 && imod.length % 10 == 0;
                int sampleCount = shdr.length / 46 - 1;
                TreeMap<Integer, Preset> result = new TreeMap<>();
                Object owner = new Object();
                Map<Integer, List<InstrumentZone>> instrumentZones = new HashMap<>();
                Map<Integer, List<InstrumentZone>> detailedInstrumentZones = new HashMap<>();
                int presetCount = phdr.length / 38 - 1;
                int instCount = inst.length / 22 - 1;
                for (int i = 0; i < presetCount; i++) {
                    int base = i * 38;
                    int bank = u16(phdr, base + 22);
                    int program = u16(phdr, base + 20);
                    int firstBag = u16(phdr, base + 24);
                    int lastBag = u16(phdr, base + 62);
                    List<Zone> zones = new ArrayList<>();
                    List<DrumLayer> layers = (bank == 128 && haveMods) ? new ArrayList<>() : null;
                    for (ChainZone pz : readZones(firstBag, lastBag, pbag, pgen, 41, instCount, layers != null ? pmod : null)) {
                        Map<Integer, List<InstrumentZone>> cache = layers != null ? detailedInstrumentZones : instrumentZones;
                        List<InstrumentZone> izs = cache.get(pz.target);
                        if (izs == null) {
                            izs = new ArrayList<>();
                            int ibase = pz.target * 22;
                            int firstIbag = u16(inst, ibase + 20);
                            int lastIbag = u16(inst, ibase + 42);
                            for (ChainZone iz : readZones(firstIbag, lastIbag, ibag, igen, 53, sampleCount, layers != null ? imod : null)) {
                                izs.add(new InstrumentZone(iz.target, iz.range, iz.settings));
                            }
                            cache.put(pz.target, izs);
                        }
                        for (InstrumentZone iz : izs) {
                            Zone z = pz.range.intersect(iz.range);
                            if (z.low <= z.high && z.soft <= z.loud) {
                                zones.add(z);
                                if (layers != null) layers.add(new DrumLayer(z, iz.target, pz.settings, iz.settings));
                            }
                        }
                    }
                    String name = new String(phdr, base, 20, StandardCharsets.ISO_8859_1);
                    int nul = name.indexOf('\0');
                    if (nul >= 0) name = name.substring(0, nul);
                    name = name.trim();
                    if (bank <= 128 && program <= 127) {
                        DrumSound ds = layers != null ? new DrumSound(owner, layers) : null;
                        result.put(bank * 128 + program, new Preset(bank, program, name, zones, ds));
                    }
                }
                if (result.isEmpty()) throw new IOException("プリセットがありません。");
                return new SoundFont(backingFile, result, displayName, sourceKey, fileLen);
            } catch (EOFException e) {
                throw new IOException("SoundFont が途中で終了しています。", e);
            }
        }

        /** Address of the terminal EOP bank/program when it is nonzero. */
        public static long nonzeroEndAddress(File file) throws IOException {
            try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                return nonzeroEndAddress(raf.getChannel());
            }
        }

        /** Address of the terminal EOP bank/program when it is nonzero. */
        public static long nonzeroEndAddress(FileChannel ch) throws IOException {
            try {
                long fileLen = ch.size();
                if (fileLen < 12) return -1;
                byte[] head = new byte[12];
                readFully(ch, 0L, head);
                if (!tag(head, 0, "RIFF") || !tag(head, 8, "sfbk")) return -1;
                long end = 8L + u32(head, 4);
                if (end < 12 || end > fileLen) return -1;
                for (Chunk list : chunks(ch, 12, end)) {
                    if (!"LIST".equals(list.id) || list.length < 4) continue;
                    byte[] type = new byte[4];
                    readFully(ch, list.start, type);
                    if (!tag(type, 0, "pdta")) continue;
                    for (Chunk t : chunks(ch, list.start + 4, list.start + list.length)) {
                        if (!"phdr".equals(t.id) || t.length < 38 || t.length % 38 != 0) continue;
                        long last = t.start + t.length - 38;
                        byte[] eop = new byte[24];
                        readFully(ch, last, eop);
                        if (!tag(eop, 0, "EOP\0")) return -1;
                        long address = last + 20;
                        return u32(eop, 20) == 0 ? -1 : address;
                    }
                }
                return -1;
            } catch (EOFException e) {
                return -1;
            }
        }

        private static byte[] table(Map<String, byte[]> tables, String id, int width) throws IOException {
            byte[] a = tables.get(id);
            if (a == null || a.length < width || a.length % width != 0) {
                throw new IOException("不正な " + id + " テーブルです。");
            }
            return a;
        }

        private static final class ChainZone {
            final int target;
            final Zone range;
            final String settings;
            ChainZone(int target, Zone range, String settings) { this.target = target; this.range = range; this.settings = settings; }
        }

        private static final class InstrumentZone {
            final int target;
            final Zone range;
            final String settings;
            InstrumentZone(int target, Zone range, String settings) { this.target = target; this.range = range; this.settings = settings; }
        }

        private static final char[] HEX = "0123456789ABCDEF".toCharArray();

        private static void appendHex(StringBuilder sb, byte[] bytes, int off, int len) {
            for (int i = off; i < off + len; i++) {
                int v = bytes[i] & 0xff;
                sb.append(HEX[v >>> 4]).append(HEX[v & 0x0f]);
            }
        }

        private static List<ChainZone> readZones(int first, int last, byte[] bags, byte[] gens,
                                                 int link, int limit, byte[] mods) throws IOException {
            if (first > last || last >= bags.length / 4) throw new IOException("不正なゾーン番号です。");
            List<ChainZone> out = new ArrayList<>();
            Zone global = Zone.ALL;
            String globalSettings = "";
            for (int n = first; n < last; n++) {
                int lo = u16(bags, n * 4);
                int hi = u16(bags, (n + 1) * 4);
                if (lo > hi || hi > gens.length / 4) throw new IOException("不正なジェネレータ番号です。");
                Zone range = global;
                int target = -1;
                for (int i = lo; i < hi; i++) {
                    int op = u16(gens, i * 4);
                    int a = gens[i * 4 + 2] & 0xff;
                    int b = gens[i * 4 + 3] & 0xff;
                    if (op == 43) range = new Zone(a, b, range.soft, range.loud);
                    else if (op == 44) range = new Zone(range.low, range.high, a, b);
                    else if (op == link) target = u16(gens, i * 4 + 2);
                }
                String local = "";
                if (mods != null) {
                    int start = u16(bags, n * 4 + 2);
                    int stop = u16(bags, (n + 1) * 4 + 2);
                    if (stop < start || stop > mods.length / 10) throw new IOException("不正なモジュレータ番号です。");
                    StringBuilder settings = new StringBuilder();
                    for (int i = lo; i < hi; i++) {
                        int op = u16(gens, i * 4);
                        if (op != 43 && op != 44 && op != link) appendHex(settings, gens, i * 4, 4);
                    }
                    settings.append('/');
                    appendHex(settings, mods, start * 10, (stop - start) * 10);
                    local = settings.toString();
                }
                if (target < 0 && n == first) { global = range; globalSettings = local; }
                if (target >= limit) throw new IOException("参照先の楽器・サンプルがありません。");
                if (target >= 0) out.add(new ChainZone(target, range, globalSettings + "|" + local));
            }
            return out;
        }
    }

    private static final class Chunk {
        final String id;
        final long start;
        final long length;
        Chunk(String id, long start, long length) { this.id = id; this.start = start; this.length = length; }
    }

    private static void readFully(FileChannel ch, long pos, byte[] dst) throws IOException {
        ByteBuffer buf = ByteBuffer.wrap(dst);
        long p = pos;
        while (buf.hasRemaining()) {
            int n = ch.read(buf, p);
            if (n < 0) throw new EOFException();
            p += n;
        }
    }

    private static Iterable<Chunk> chunks(FileChannel ch, long begin, long end) throws IOException {
        List<Chunk> out = new ArrayList<>();
        byte[] head = new byte[8];
        for (long p = begin; p < end; ) {
            if (end - p < 8) throw new IOException("RIFF チャンクのヘッダーが途中で終了しています。");
            readFully(ch, p, head);
            String id = new String(head, 0, 4, StandardCharsets.ISO_8859_1);
            long n = u32(head, 4);
            if (n > end - p - 8) throw new IOException("RIFF チャンクがファイルの範囲を超えています。");
            out.add(new Chunk(id, p + 8, n));
            p += 8 + n + (n & 1);
        }
        return out;
    }

    private static boolean tag(byte[] b, int off, String s) {
        for (int i = 0; i < s.length(); i++) if ((b[off + i] & 0xff) != s.charAt(i)) return false;
        return true;
    }

    private static int u16(byte[] b, int off) {
        return (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8);
    }

    private static long u32(byte[] b, int off) {
        return (b[off] & 0xffL) | ((b[off + 1] & 0xffL) << 8) | ((b[off + 2] & 0xffL) << 16)
                | ((b[off + 3] & 0xffL) << 24);
    }

    public static final class Reading {
        public final double level;
        public final double peakDb;
        public final double[] bands;
        public final double spread;

        public Reading(double level, double peakDb, double[] bands, double spread) {
            this.level = level;
            this.peakDb = peakDb;
            this.bands = bands;
            this.spread = spread;
        }
    }

    public static final class Row {
        public final boolean drum;
        public final int bank;
        public final int number;
        public final Preset preset;
        public final Integer sourceKey;
        public final String label;
        public final SoundFont font;
        public Integer manual;
        public Integer proposed;
        public final Integer original;
        public final String options;
        public Reading input;
        public Reading at100;

        Row(boolean drum, int bank, int number, Preset preset, Integer sourceKey, String label) {
            this(drum, bank, number, preset, sourceKey, label, null, null, "");
        }

        Row(boolean drum, int bank, int number, Preset preset, Integer sourceKey, String label,
                SoundFont font) {
            this(drum, bank, number, preset, sourceKey, label, font, null, "");
        }

        Row(boolean drum, int bank, int number, Preset preset, Integer sourceKey, String label,
                SoundFont font, Integer original, String options) {
            this.drum = drum;
            this.bank = bank;
            this.number = number;
            this.preset = preset;
            this.sourceKey = sourceKey;
            this.label = label;
            this.font = font;
            this.original = original;
            this.options = options == null ? "" : options.trim();
        }

        public Integer finalAmp() {
            if (manual != null) return manual;
            if (proposed != null) return proposed;
            return original;
        }

        public String addressLabel() {
            return String.format(Locale.ROOT, "%s%03d · %03d", drum ? "D" : "B", bank, number);
        }

        public String name() {
            if (label != null && !label.trim().isEmpty()) return label;
            if (!drum) return preset.name;
            return preset.name + " · Key " + number;
        }

        public String mapping(String filename, Integer amp) {
            String safe = filename == null ? "" : filename.replace('\\', '/').replace("\"", "")
                    .replace('\r', ' ').replace('\n', ' ');
            String quoted = "\"" + safe + "\"";
            StringBuilder sb = new StringBuilder("%font ").append(quoted).append(' ')
                    .append(preset.bank).append(' ').append(preset.program);
            if (sourceKey != null) sb.append(' ').append(sourceKey);
            if (!options.isEmpty()) sb.append(' ').append(options);
            if (amp != null) sb.append(" amp=").append(Math.max(0, Math.min(800, amp)));
            return sb.toString();
        }
    }

    public static final class CfgTextSource {
        public final String text;
        public final String cfgDirHint;
        public final String canonicalKey;

        public CfgTextSource(String text, String cfgDirHint, String canonicalKey) {
            this.text = text;
            this.cfgDirHint = cfgDirHint == null ? "" : cfgDirHint;
            this.canonicalKey = canonicalKey == null ? "" : canonicalKey;
        }
    }

    public interface CfgFontResolver {
        SoundFont openFont(String ref, List<String> activeDirs, String currentCfgDir) throws IOException;
        CfgTextSource openSourceCfg(String ref, List<String> activeDirs, String currentCfgDir) throws IOException;
    }

    public static String decodeCfgBytes(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "";
        if (bytes.length >= 3 && (bytes[0] & 0xff) == 0xEF
                && (bytes[1] & 0xff) == 0xBB && (bytes[2] & 0xff) == 0xBF) {
            return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        }
        if (bytes.length >= 2 && (bytes[0] & 0xff) == 0xFF && (bytes[1] & 0xff) == 0xFE) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
        }
        if (bytes.length >= 2 && (bytes[0] & 0xff) == 0xFE && (bytes[1] & 0xff) == 0xFF) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException fallback) {
            try {
                return Charset.forName("MS932").decode(ByteBuffer.wrap(bytes)).toString();
            } catch (Exception ignored) {
                return new String(bytes, StandardCharsets.UTF_8);
            }
        }
    }

    public static final class CfgDoc {
        private static final Pattern CFG_HEADER = Pattern.compile(
                "^\\s*(bank|drumset)\\s+(\\d+)\\s*(?:#.*)?$", Pattern.CASE_INSENSITIVE);
        private static final Pattern CFG_BAD_HEADER = Pattern.compile(
                "^\\s*(?:bank|drumset)\\b", Pattern.CASE_INSENSITIVE);
        private static final Pattern CFG_ASSIGNMENT = Pattern.compile(
                "^\\s*(\\d+)\\s+");
        private static final Pattern CFG_MAP = Pattern.compile(
                "^\\s*(\\d+)\\s+%font\\s+(\"[^\"]+\"|[^\\s#]+)\\s+(\\d+)\\s+(\\d+)(?:\\s+(\\d+)(?=\\s|#|$))?([^#]*)(#.*)?$",
                Pattern.CASE_INSENSITIVE);
        private static final Pattern CFG_AMP = Pattern.compile(
                "(?<!\\S)amp=(\\d+)(?=\\s|$)", Pattern.CASE_INSENSITIVE);
        private static final Pattern CFG_AMP_ANY = Pattern.compile(
                "(?<!\\S)amp=", Pattern.CASE_INSENSITIVE);
        private static final Pattern CFG_DIRECTIVE = Pattern.compile(
                "^\\s*(dir|source|trysource|soundfont)\\s+(\"[^\"]+\"|[^\\s#]+)",
                Pattern.CASE_INSENSITIVE);
        private static final int MAX_CFG_DEPTH = 4;

        public final SoundFont font;
        public final List<Row> rows = new ArrayList<>();
        public final List<String> missingSources;
        private Map<String, String> fontNameOverrides = Collections.emptyMap();

        CfgDoc(SoundFont font) {
            this(font, Collections.<String>emptyList());
        }

        CfgDoc(SoundFont font, List<String> missingSources) {
            this.font = font;
            this.missingSources = missingSources == null || missingSources.isEmpty()
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(missingSources));
        }

        void setFontNameOverrides(Map<String, String> overrides) {
            this.fontNameOverrides = overrides == null || overrides.isEmpty()
                    ? Collections.<String, String>emptyMap()
                    : new HashMap<>(overrides);
        }

        public SoundFont fontFor(Row row) {
            return row.font != null ? row.font : font;
        }

        public static CfgDoc fromFont(SoundFont font) {
            CfgDoc doc = new CfgDoc(font);
            for (Preset preset : font.presets.values()) {
                if (preset.program > 127 || preset.bank > 128) continue;
                if (preset.bank != 128) {
                    doc.rows.add(new Row(false, preset.bank, preset.program, preset, null, "", font));
                } else {
                    for (int key = 0; key < 128; key++) {
                        boolean covered = false;
                        for (Zone zone : preset.zones) {
                            if (zone.coversKey(key)) { covered = true; break; }
                        }
                        if (covered) {
                            doc.rows.add(new Row(true, preset.program, key, preset, key,
                                    preset.name + " · " + key, font));
                        }
                    }
                }
            }
            return doc;
        }

        /**
         * Combines documents in selection order. A later document replaces an earlier
         * one at the same bank/program or drumset/key, matching TiMidity++'s last-wins rules.
         */
        public static CfgDoc combine(List<CfgDoc> docs) {
            if (docs == null || docs.isEmpty()) throw new IllegalArgumentException("no docs");
            if (docs.size() == 1) return docs.get(0);
            Map<Long, Row> effective = new LinkedHashMap<>();
            java.util.LinkedHashSet<String> missingSources = new java.util.LinkedHashSet<>();
            SoundFont primary = null;
            for (CfgDoc candidate : docs) {
                if (candidate == null) continue;
                if (primary == null && candidate.font != null) primary = candidate.font;
                missingSources.addAll(candidate.missingSources);
                for (Row row : candidate.rows) {
                    if (primary == null && row.font != null) primary = row.font;
                    long key = rowAddressKey(row.drum, row.bank, row.number);
                    effective.put(key, row);
                }
            }
            CfgDoc doc = new CfgDoc(primary, new ArrayList<>(missingSources));
            List<Row> sorted = new ArrayList<>(effective.values());
            sorted.sort((a, b) -> {
                int cmp = Boolean.compare(a.drum, b.drum);
                if (cmp != 0) return cmp;
                cmp = Integer.compare(a.bank, b.bank);
                if (cmp != 0) return cmp;
                return Integer.compare(a.number, b.number);
            });
            doc.rows.addAll(sorted);
            return doc;
        }

        /**
         * Combines fonts in selection order. A later font replaces an earlier one at
         * the same bank/program or drumset/key, matching TiMidity++'s last-wins rules.
         */
        public static CfgDoc fromFonts(List<SoundFont> fonts) {
            if (fonts == null || fonts.isEmpty()) throw new IllegalArgumentException("no fonts");
            if (fonts.size() == 1) return fromFont(fonts.get(0));
            List<CfgDoc> docs = new ArrayList<>(fonts.size());
            for (SoundFont candidate : fonts) {
                docs.add(fromFont(candidate));
            }
            return combine(docs);
        }

        /**
         * Imports an existing TiMidity++ {@code .cfg} file (supporting {@code %font},
         * {@code soundfont}, {@code dir}, {@code source}/{@code trysource},
         * {@code bank}/{@code drumset}, {@code amp=}, and extra patch options).
         */
        public static CfgDoc importCfg(String text, String cfgDirHint, String canonicalKey,
                                       CfgFontResolver resolver) throws IOException {
            if (text == null || resolver == null) throw new IOException("CFG を読み込めません。");
            Map<Long, Row> effective = new LinkedHashMap<>();
            Set<String> visited = new HashSet<>();
            List<String> missingSources = new ArrayList<>();
            int[] missingFonts = new int[1];
            String[] firstMissing = new String[1];
            SoundFont[] firstFont = new SoundFont[1];
            importCfgNode(text, cfgDirHint == null ? "" : cfgDirHint,
                    canonicalKey == null ? "" : canonicalKey,
                    new ArrayList<String>(), 0, visited, resolver, effective,
                    firstFont, missingFonts, firstMissing, missingSources);
            if (effective.isEmpty()) {
                if (missingFonts[0] > 0) {
                    throw new IOException("CFG 内の参照 SF2 を開けません（例: " + firstMissing[0]
                            + "）。サウンドフォントフォルダを登録するか、同じフォルダに SF2 を置いてください。");
                }
                if (!missingSources.isEmpty()) {
                    throw new IOException("CFG 内の参照 source を開けません（例: " + missingSources.get(0) + "）。");
                }
                throw new IOException("CFG 内に測定できる %font / soundfont 行が見つかりません。");
            }
            List<Row> sorted = new ArrayList<>(effective.values());
            Collections.sort(sorted, (a, b) -> {
                if (a.drum != b.drum) return a.drum ? 1 : -1;
                if (a.bank != b.bank) return Integer.compare(a.bank, b.bank);
                return Integer.compare(a.number, b.number);
            });
            CfgDoc doc = new CfgDoc(firstFont[0] != null ? firstFont[0] : sorted.get(0).font, missingSources);
            doc.rows.addAll(sorted);
            return doc;
        }

        private static void importCfgNode(String text, String currentCfgDir, String canonicalKey,
                                          List<String> inheritedDirs, int depth, Set<String> visited,
                                          CfgFontResolver resolver, Map<Long, Row> effective,
                                          SoundFont[] firstFont, int[] missingFonts, String[] firstMissing,
                                          List<String> missingSources)
                throws IOException {
            if (depth > MAX_CFG_DEPTH) return;
            if (canonicalKey != null && !canonicalKey.isEmpty() && !visited.add(canonicalKey)) return;
            List<String> activeDirs = new ArrayList<>(inheritedDirs);
            int currentBank = -1;
            boolean currentDrum = false;
            String[] lines = text.split("\\r\\n|\\n|\\r");
            for (String raw : lines) {
                if (raw == null) continue;
                String trimmed = raw.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;

                Matcher hm = CFG_HEADER.matcher(raw);
                if (hm.matches()) {
                    try {
                        int b = Integer.parseInt(hm.group(2));
                        if (b >= 0 && b <= 127) {
                            currentBank = b;
                            currentDrum = "drumset".equalsIgnoreCase(hm.group(1));
                        } else {
                            currentBank = -1;
                        }
                    } catch (NumberFormatException ignored) {
                        currentBank = -1;
                    }
                    continue;
                }
                if (CFG_BAD_HEADER.matcher(raw).find()) {
                    currentBank = -1;
                    continue;
                }

                Matcher dm = CFG_DIRECTIVE.matcher(raw);
                if (dm.find()) {
                    String kw = dm.group(1).toLowerCase(Locale.ROOT);
                    String arg = unquoteCfg(dm.group(2));
                    if (arg.isEmpty()) continue;
                    if ("dir".equals(kw)) {
                        activeDirs.remove(arg);
                        activeDirs.add(0, arg);
                    } else if ("source".equals(kw) || "trysource".equals(kw)) {
                        boolean required = "source".equals(kw);
                        CfgTextSource sub = null;
                        try {
                            sub = resolver.openSourceCfg(arg, activeDirs, currentCfgDir);
                        } catch (IOException ignored) {
                            sub = null;
                        }
                        if (sub != null && sub.text != null) {
                            importCfgNode(sub.text, sub.cfgDirHint, sub.canonicalKey, activeDirs,
                                    depth + 1, visited, resolver, effective,
                                    firstFont, missingFonts, firstMissing, missingSources);
                        } else if (required && !missingSources.contains(arg)) {
                            missingSources.add(arg);
                        }
                    } else if ("soundfont".equals(kw)) {
                        SoundFont sf = openFontSafe(resolver, arg, activeDirs, currentCfgDir,
                                missingFonts, firstMissing);
                        if (sf != null) {
                            if (firstFont[0] == null) firstFont[0] = sf;
                            for (Row row : fromFont(sf).rows) {
                                effective.put(rowAddressKey(row.drum, row.bank, row.number), row);
                            }
                        }
                    }
                    continue;
                }

                Matcher mm = CFG_MAP.matcher(raw);
                if (!mm.matches()) {
                    if (currentBank >= 0) {
                        Matcher am = CFG_ASSIGNMENT.matcher(raw);
                        if (am.find()) {
                            try {
                                int slot = Integer.parseInt(am.group(1));
                                if (slot >= 0 && slot <= 127) {
                                    effective.remove(rowAddressKey(currentDrum, currentBank, slot));
                                }
                            } catch (NumberFormatException ignored) { }
                        }
                    }
                    continue;
                }
                if (currentBank < 0) continue;
                int slot, presetBank, presetProg;
                Integer sourceKey = null;
                try {
                    slot = Integer.parseInt(mm.group(1));
                    presetBank = Integer.parseInt(mm.group(3));
                    presetProg = Integer.parseInt(mm.group(4));
                    if (mm.group(5) != null) sourceKey = Integer.parseInt(mm.group(5));
                } catch (NumberFormatException ignored) {
                    continue;
                }
                if (slot < 0 || slot > 127 || presetBank < 0 || presetBank > 128
                        || presetProg < 0 || presetProg > 127
                        || (sourceKey != null && (sourceKey < 0 || sourceKey > 127))) {
                    continue;
                }
                String fontRef = unquoteCfg(mm.group(2));
                if (fontRef.isEmpty()) continue;
                String opts = mm.group(6) == null ? "" : mm.group(6);
                int ampAnyCount = 0;
                Matcher anyM = CFG_AMP_ANY.matcher(opts);
                while (anyM.find()) ampAnyCount++;
                Integer originalAmp = null;
                int ampValidCount = 0;
                Matcher ampM = CFG_AMP.matcher(opts);
                while (ampM.find()) {
                    ampValidCount++;
                    try {
                        int g = Integer.parseInt(ampM.group(1));
                        if (g >= 0 && g <= 800) originalAmp = g;
                        else ampValidCount = -1;
                    } catch (NumberFormatException ignored) {
                        ampValidCount = -1;
                    }
                }
                if (ampValidCount < 0 || ampValidCount != ampAnyCount || ampValidCount > 1) continue;
                String cleanedOpts = CFG_AMP.matcher(opts).replaceAll("").trim().replaceAll("\\s+", " ");
                String comment = mm.group(7) == null ? "" : mm.group(7).replaceFirst("^#+\\s*", "").trim();

                SoundFont sf = openFontSafe(resolver, fontRef, activeDirs, currentCfgDir,
                        missingFonts, firstMissing);
                if (sf == null) continue;
                Preset preset = sf.presets.get(presetBank * 128 + presetProg);
                if (preset == null) continue;
                if (firstFont[0] == null) firstFont[0] = sf;
                Row row = new Row(currentDrum, currentBank, slot, preset, sourceKey, comment,
                        sf, originalAmp, cleanedOpts);
                effective.put(rowAddressKey(currentDrum, currentBank, slot), row);
            }
        }

        private static SoundFont openFontSafe(CfgFontResolver resolver, String ref,
                                              List<String> activeDirs, String currentCfgDir,
                                              int[] missingFonts, String[] firstMissing) {
            try {
                SoundFont sf = resolver.openFont(ref, activeDirs, currentCfgDir);
                if (sf != null) return sf;
            } catch (IOException ignored) {
            }
            missingFonts[0]++;
            if (firstMissing[0] == null) firstMissing[0] = ref;
            return null;
        }

        private static String unquoteCfg(String token) {
            if (token == null) return "";
            String t = token.trim();
            if (t.length() >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
                return t.substring(1, t.length() - 1).trim();
            }
            return t;
        }

        private static long rowAddressKey(boolean drum, int bank, int number) {
            return (drum ? 1L : 0L) << 40
                    | ((long) bank & 0xffL) << 16
                    | (number & 0xffffL);
        }

        private String fontNameFor(Row row) {
            SoundFont source = fontFor(row);
            if (source != null) {
                String override = fontNameOverrides.get(source.sourceKey);
                if (override != null && !override.isEmpty()) return override;
                if (source.displayName != null && !source.displayName.isEmpty()) {
                    return source.displayName;
                }
                if (source.file != null) return source.file.getName();
            }
            return "font.sf2";
        }

        public byte[] saveCfg(String fontName) {
            Map<Long, List<Row>> groups = new LinkedHashMap<>();
            for (Row row : rows) {
                long key = (row.drum ? 1L : 0L) << 32 | (row.bank & 0xffffffffL);
                List<Row> group = groups.get(key);
                if (group == null) { group = new ArrayList<>(); groups.put(key, group); }
                group.add(row);
            }
            StringBuilder sb = new StringBuilder();
            for (List<Row> group : groups.values()) {
                Row first = group.get(0);
                sb.append(first.drum ? "drumset " : "bank ").append(first.bank).append("\r\n");
                for (Row row : group) {
                    String name = fontName != null ? fontName : fontNameFor(row);
                    String comment = row.name().replace('\r', ' ').replace('\n', ' ');
                    sb.append(String.format(Locale.ROOT, "%3d %s  # %s\r\n",
                            row.number, row.mapping(name, row.finalAmp()), comment));
                }
                sb.append("\r\n");
            }
            return sb.toString().getBytes(StandardCharsets.UTF_8);
        }
    }

    public static final class Table {
        private final double[] inverse = new double[256 * 128];

        public static Table parse(byte[] csv) throws IOException {
            Table table = new Table();
            if (csv.length > MAX_TABLE_BYTES) throw new IOException("音量データが大きすぎます。");
            String text = new String(csv, StandardCharsets.UTF_8);
            if (text.startsWith("\ufeff")) text = text.substring(1);
            try {
                for (String line : text.split("\n")) {
                    if (line.trim().isEmpty()) continue;
                    String[] fields = line.trim().split(",", -1);
                    if (fields.length != 3) throw new IOException("音量データの形式が不正です。");
                    int bank = Integer.parseInt(fields[0].trim());
                    int index = Integer.parseInt(fields[1].trim());
                    double value = Double.parseDouble(fields[2].trim());
                    if (bank < 0 || bank > 255 || index < 0 || index > 127
                            || !Double.isFinite(value) || value <= 0) {
                        throw new IOException("音量データの値が不正です。");
                    }
                    int id = bank * 128 + index;
                    if (table.inverse[id] != 0) throw new IOException("音量データに重複があります。");
                    table.inverse[id] = value;
                }
            } catch (NumberFormatException e) {
                throw new IOException("音量データを数値として読み取れません。", e);
            }
            for (int i = 0; i < 128; i++) {
                if (table.inverse[i] == 0) throw new IOException("音量データの基本音色が不足しています。");
            }
            return table;
        }

        public boolean has(int bank, int number) {
            if (bank < 0 || bank > 255 || number < 0 || number > 127) return false;
            return inverse[bank * 128 + number] > 0;
        }

        public double inverse(int bank, int number) {
            if (bank < 0 || bank > 255 || number < 0 || number > 127) return 0;
            return inverse[bank * 128 + number];
        }
    }

    public static final class ImportedTable {
        public final byte[] bytes;
        public final Table table;

        ImportedTable(byte[] bytes, Table table) {
            this.bytes = bytes;
            this.table = table;
        }
    }

    public static byte[] importTable(InputStream in) throws IOException {
        return importTableParsed(in).bytes;
    }

    public static ImportedTable importTableParsed(InputStream in) throws IOException {
        byte[] data = bounded(in);
        if (data.length >= 4 && data[0] == 'P' && data[1] == 'K') {
            try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(data))) {
                int remaining = MAX_TABLE_BYTES;
                boolean found = false;
                for (int i = 0; i < 4096; i++) {
                    ZipEntry entry = zip.getNextEntry();
                    if (entry == null) break;
                    if (entry.isDirectory()) continue;
                    byte[] contents = bounded(zip);
                    remaining -= contents.length;
                    if (remaining < 0) throw new IOException("ZIP 内のデータが大きすぎます。");
                    String entryName = entry.getName();
                    int slash = Math.max(entryName.lastIndexOf('/'), entryName.lastIndexOf('\\'));
                    String baseName = slash >= 0 ? entryName.substring(slash + 1) : entryName;
                    if ("vol8p.csv".equalsIgnoreCase(baseName)) {
                        data = contents;
                        found = true;
                        break;
                    }
                }
                if (!found) throw new IOException("ZIP 内に vol8p.csv がありません。");
            }
        }
        Table parsed = Table.parse(data);
        return new ImportedTable(data, parsed);
    }

    private static byte[] bounded(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = in.read(buffer)) != -1; ) {
            if (out.size() + n > MAX_TABLE_BYTES) throw new IOException("音量データが大きすぎます。");
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    public static final class Inputs {
        public final SoundFont font;
        public final List<SoundFont> fonts;
        public final CfgDoc doc;
        public final Table table;
        public final Set<Integer> nativeAddresses;
        public Inputs(SoundFont font, Table table, Set<Integer> nativeAddresses) {
            this(Collections.singletonList(font), table, nativeAddresses);
        }
        public Inputs(List<SoundFont> fonts, Table table, Set<Integer> nativeAddresses) {
            if (fonts == null || fonts.isEmpty()) throw new IllegalArgumentException("no fonts");
            this.fonts = Collections.unmodifiableList(new ArrayList<>(fonts));
            this.font = this.fonts.get(0);
            this.doc = null;
            this.table = table;
            this.nativeAddresses = nativeAddresses == null
                    ? Collections.<Integer>emptySet() : nativeAddresses;
        }
        public Inputs(CfgDoc doc, Table table, Set<Integer> nativeAddresses) {
            if (doc == null || doc.rows.isEmpty()) throw new IllegalArgumentException("no rows");
            LinkedHashMap<String, SoundFont> unique = new LinkedHashMap<>();
            if (doc.font != null) unique.put(doc.font.sourceKey, doc.font);
            for (Row row : doc.rows) {
                SoundFont sf = doc.fontFor(row);
                if (sf != null && !unique.containsKey(sf.sourceKey)) {
                    unique.put(sf.sourceKey, sf);
                }
            }
            if (unique.isEmpty()) throw new IllegalArgumentException("no fonts");
            this.fonts = Collections.unmodifiableList(new ArrayList<>(unique.values()));
            this.font = this.fonts.get(0);
            this.doc = doc;
            this.table = table;
            this.nativeAddresses = nativeAddresses == null
                    ? Collections.<Integer>emptySet() : nativeAddresses;
        }
    }

    public static boolean isInvalidFileName(String sourceName) {
        if (sourceName == null || sourceName.trim().isEmpty()) return false;
        if (sourceName.length() > 255) return true;
        return sourceName.matches("(?s).*[\\p{Cntrl}/\\\\\"$].*") || sourceName.startsWith("#");
    }

    /**
     * Preserves a relative directory prefix when a bare SF2 reference is resolved
     * from an active {@code dir} subdirectory so same-basename files stay distinct.
     */
    public static String relativeDisplayRef(String ref, String resolvedPath, List<String> activeDirs) {
        String normalized = ref == null ? "" : ref.replace('\\', '/').trim();
        if (normalized.isEmpty() || normalized.indexOf('/') >= 0 || resolvedPath == null) {
            return normalized;
        }
        String normResolved = resolvedPath.replace('\\', '/');
        try {
            int q = normResolved.indexOf('?');
            if (q >= 0) normResolved = normResolved.substring(0, q);
            normResolved = java.net.URLDecoder.decode(normResolved, StandardCharsets.UTF_8.name())
                    .replace('\\', '/');
        } catch (Exception ignored) { }
        if (activeDirs != null) {
            String lowerResolved = normResolved.toLowerCase(Locale.ROOT);
            for (String dir : activeDirs) {
                if (dir == null) continue;
                String cleanDir = dir.replace('\\', '/').replaceAll("^/+|/+$", "");
                if (cleanDir.isEmpty()) continue;
                String needle = "/" + cleanDir + "/" + normalized;
                if (lowerResolved.endsWith(needle.toLowerCase(Locale.ROOT))) {
                    return cleanDir + "/" + normalized;
                }
            }
        }
        return normalized;
    }

    /**
     * Builds exact {@code (bindingName -> sourceRef)} entries for every unique SoundFont in {@code doc}.
     * When two distinct fonts share the same basename/display name, escalates trailing directory
     * segments from their source refs to disambiguate them, and updates {@code doc}'s saved CFG
     * font name overrides so written {@code %font} lines match the persisted bindings.
     */
    public static LinkedHashMap<String, String> disambiguateFontBindings(
            CfgDoc doc, Map<String, String> sourceRefByFontKey) {
        LinkedHashMap<String, SoundFont> uniqueFonts = new LinkedHashMap<>();
        if (doc != null) {
            for (Row row : doc.rows) {
                SoundFont sf = doc.fontFor(row);
                if (sf != null && !uniqueFonts.containsKey(sf.sourceKey)) {
                    uniqueFonts.put(sf.sourceKey, sf);
                }
            }
        }
        LinkedHashMap<String, String> initialNames = new LinkedHashMap<>();
        Map<String, List<String>> keysByLowerName = new LinkedHashMap<>();
        for (Map.Entry<String, SoundFont> e : uniqueFonts.entrySet()) {
            SoundFont sf = e.getValue();
            String origRef = sourceRefByFontKey == null ? null : sourceRefByFontKey.get(sf.sourceKey);
            if (origRef == null || origRef.isEmpty()) continue;
            String base = sf.displayName != null && !sf.displayName.isEmpty()
                    ? sf.displayName : (sf.file != null ? sf.file.getName() : null);
            if (base == null || base.isEmpty()) continue;
            base = base.replace('\\', '/');
            initialNames.put(sf.sourceKey, base);
            String lower = base.toLowerCase(Locale.ROOT);
            List<String> list = keysByLowerName.get(lower);
            if (list == null) { list = new ArrayList<>(); keysByLowerName.put(lower, list); }
            list.add(sf.sourceKey);
        }

        Map<String, String> overrides = new HashMap<>();
        LinkedHashMap<String, String> bindings = new LinkedHashMap<>();
        Set<String> usedLower = new HashSet<>();
        for (Map.Entry<String, String> e : initialNames.entrySet()) {
            String fontKey = e.getKey();
            String name = e.getValue();
            String lower = name.toLowerCase(Locale.ROOT);
            List<String> group = keysByLowerName.get(lower);
            String origRef = sourceRefByFontKey.get(fontKey);
            if (group != null && group.size() <= 1 && !usedLower.contains(lower)) {
                usedLower.add(lower);
                bindings.put(name, origRef);
            }
        }
        for (Map.Entry<String, String> e : initialNames.entrySet()) {
            String fontKey = e.getKey();
            String name = e.getValue();
            String lower = name.toLowerCase(Locale.ROOT);
            String origRef = sourceRefByFontKey.get(fontKey);
            if (bindings.containsKey(name) && origRef.equals(bindings.get(name))) continue;
            List<String> group = keysByLowerName.get(lower);
            if (group == null || group.size() <= 1) continue;
            String fileName = baseNameOf(name);
            String[] dirs = parentDirSegments(origRef);
            String chosen = null;
            for (int depth = 1; depth <= dirs.length; depth++) {
                StringBuilder sb = new StringBuilder();
                for (int i = dirs.length - depth; i < dirs.length; i++) {
                    sb.append(dirs[i]).append('/');
                }
                sb.append(fileName);
                String candidate = sb.toString();
                if (!usedLower.contains(candidate.toLowerCase(Locale.ROOT))) {
                    chosen = candidate;
                    break;
                }
            }
            if (chosen == null) {
                int idx = 1;
                while (usedLower.contains(("sf" + idx + "/" + fileName).toLowerCase(Locale.ROOT))) idx++;
                chosen = "sf" + idx + "/" + fileName;
            }
            usedLower.add(chosen.toLowerCase(Locale.ROOT));
            overrides.put(fontKey, chosen);
            bindings.put(chosen, origRef);
        }
        if (doc != null && !overrides.isEmpty()) {
            doc.setFontNameOverrides(overrides);
        }
        return bindings;
    }

    /** Looks up a binding by exact normalized relative path, falling back to unique basename. */
    public static String resolveBindingByNameOrPath(Map<String, String> bindings, String ref) {
        if (bindings == null || bindings.isEmpty() || ref == null || ref.isEmpty()) return null;
        String norm = ref.replace('\\', '/');
        String exact = bindings.get(norm);
        if (exact != null) return exact;
        for (Map.Entry<String, String> e : bindings.entrySet()) {
            if (e.getKey() != null && e.getKey().replace('\\', '/').equalsIgnoreCase(norm)) {
                return e.getValue();
            }
        }
        String targetBase = baseNameOf(norm);
        String uniqueMatch = null;
        int matchCount = 0;
        for (Map.Entry<String, String> e : bindings.entrySet()) {
            if (e.getKey() != null && baseNameOf(e.getKey()).equalsIgnoreCase(targetBase)) {
                uniqueMatch = e.getValue();
                matchCount++;
            }
        }
        return matchCount == 1 ? uniqueMatch : null;
    }

    private static String baseNameOf(String path) {
        String norm = path.replace('\\', '/');
        int slash = norm.lastIndexOf('/');
        return slash >= 0 ? norm.substring(slash + 1) : norm;
    }

    private static String[] parentDirSegments(String ref) {
        String decoded = ref == null ? "" : ref;
        try {
            int q = decoded.indexOf('?');
            if (q >= 0) decoded = decoded.substring(0, q);
            decoded = java.net.URLDecoder.decode(decoded, StandardCharsets.UTF_8.name());
        } catch (Exception ignored) { }
        if (decoded.startsWith("content://")) {
            int docIdx = decoded.indexOf("/document/");
            if (docIdx >= 0) {
                decoded = decoded.substring(docIdx + "/document/".length());
                int colon = decoded.indexOf(':');
                if (colon >= 0) decoded = decoded.substring(colon + 1);
            }
        }
        String norm = decoded.replace('\\', '/');
        int slash = norm.lastIndexOf('/');
        if (slash <= 0) return new String[0];
        String parent = norm.substring(0, slash);
        String[] raw = parent.split("/");
        List<String> segs = new ArrayList<>();
        for (String s : raw) {
            if (s != null && !s.isEmpty() && !".".equals(s) && !"..".equals(s) && !s.endsWith(":")) {
                segs.add(s);
            }
        }
        return segs.toArray(new String[0]);
    }

    public static boolean isSupportedSourceName(String sourceName) {
        if (sourceName == null || sourceName.length() <= 4) return false;
        String lower = sourceName.toLowerCase(Locale.ROOT);
        return lower.endsWith(".sf2") || lower.endsWith(".cfg");
    }

    public static String outputName(String sourceName) throws IOException {
        if (sourceName == null || sourceName.length() <= 4 || sourceName.length() > 255
                || !sourceName.toLowerCase(Locale.ROOT).endsWith(".sf2")
                || sourceName.matches("(?s).*[\\p{Cntrl}/\\\\\"$].*")
                || sourceName.startsWith("#")) {
            throw new IOException("ファイル名に使用できない文字が含まれています。");
        }
        String out = sourceName.substring(0, sourceName.length() - 4) + "_SC88Pro.cfg";
        if (out.getBytes(StandardCharsets.UTF_8).length > 255) throw new IOException("ファイル名が長すぎます。");
        return out;
    }

    public static String outputName(String sourceName, int fontCount) throws IOException {
        String single = outputName(sourceName);
        if (fontCount <= 1) return single;
        String combined = single.substring(0, single.length() - 4) + "_" + fontCount + "fonts.cfg";
        if (combined.getBytes(StandardCharsets.UTF_8).length > 255) throw new IOException("ファイル名が長すぎます。");
        return combined;
    }

    public static String outputNameForSource(String sourceName) throws IOException {
        return outputNameForSource(sourceName, 1);
    }

    public static String outputNameForSource(String sourceName, int sourceCount) throws IOException {
        if (sourceName == null || sourceName.length() <= 4 || sourceName.length() > 255
                || !isSupportedSourceName(sourceName)
                || sourceName.matches("(?s).*[\\p{Cntrl}/\\\\\"$].*")
                || sourceName.startsWith("#")) {
            throw new IOException("ファイル名に使用できない文字が含まれています。");
        }
        if (sourceName.toLowerCase(Locale.ROOT).endsWith(".sf2")) {
            return outputName(sourceName, sourceCount);
        }
        String stem = sourceName.substring(0, sourceName.length() - 4);
        boolean alreadySc88 = stem.toLowerCase(Locale.ROOT).endsWith("_sc88pro");
        String out;
        if (sourceCount <= 1) {
            out = alreadySc88 ? stem + "_tuned.cfg" : stem + "_SC88Pro.cfg";
        } else {
            out = (alreadySc88 ? stem : stem + "_SC88Pro") + "_" + sourceCount + "sources.cfg";
        }
        if (out.getBytes(StandardCharsets.UTF_8).length > 255) throw new IOException("ファイル名が長すぎます。");
        return out;
    }

    /** Optional SC-88Pro.imd / native address table reader. */
    public static Set<Integer> readNativeAddresses(InputStream in, String name) throws IOException {
        byte[] bytes = boundedLarge(in, 2 * 1024 * 1024);
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (text.startsWith("\ufeff")) text = text.substring(1);
        Set<Integer> out = new HashSet<>();
        if (name != null && name.toLowerCase(Locale.ROOT).endsWith(".csv")) {
            for (String raw : text.split("\r?\n")) {
                String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] c = line.split(",", -1);
                if (c.length >= 2) {
                    try {
                        int bank = Integer.parseInt(c[0].trim());
                        int program = Integer.parseInt(c[1].trim());
                        if (bank > 0 && bank < 128 && program >= 0 && program < 128) {
                            out.add(bank * 128 + program);
                        }
                    } catch (NumberFormatException ignored) { }
                }
            }
            return out;
        }
        Set<String> melodicSections = new HashSet<>();
        for (int i = 0; i < 16; i++) melodicSections.add("[" + (8 * i + 1) + "to" + (8 * i + 8) + "]");
        boolean melodic = false;
        for (String raw : text.split("\r?\n")) {
            String line = raw.trim();
            if (line.startsWith("[")) {
                melodic = melodicSections.contains(line.toLowerCase(Locale.ROOT));
                continue;
            }
            if (!melodic) continue;
            int eq = line.indexOf('=');
            if (eq < 1) continue;
            try {
                Integer.parseInt(line.substring(0, eq).trim());
            } catch (NumberFormatException ignored) {
                continue;
            }
            String[] f = line.substring(eq + 1).split(",", -1);
            if (f.length >= 5 && "N".equals(f[0]) && "0".equals(f[2])) {
                try {
                    int bank = Integer.parseInt(f[1]);
                    int program = Integer.parseInt(f[3]);
                    if (bank > 0 && bank < 128 && program >= 0 && program < 128) out.add(bank * 128 + program);
                } catch (NumberFormatException ignored) { }
            }
        }
        return out;
    }

    private static byte[] boundedLarge(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) != -1; ) {
            if (out.size() + n > limit) throw new IOException("ファイルが大きすぎます。");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
}
