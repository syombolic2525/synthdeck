package com.xperia64.timidityae.synth;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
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

        private String signature(int key) {
            List<String> items = new ArrayList<>();
            for (DrumLayer l : layers) {
                if (l.zone.low <= key && l.zone.high >= key) {
                    items.add(l.sample + ":" + l.zone.soft + "-" + l.zone.loud + ":" + l.presetSettings + ":" + l.instSettings);
                }
            }
            if (items.isEmpty()) return null;
            Collections.sort(items);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < items.size(); i++) {
                if (i > 0) sb.append(';');
                sb.append(items.get(i));
            }
            return sb.toString();
        }

        public boolean matches(int key, DrumSound other, int otherKey) {
            if (other == null || owner != other.owner) return false;
            String a = signature(key);
            if (a == null) return false;
            return a.equals(other.signature(otherKey));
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

        SoundFont(File file, TreeMap<Integer, Preset> presets) {
            this(file, presets, file == null ? null : file.getName());
        }

        SoundFont(File file, TreeMap<Integer, Preset> presets, String displayName) {
            this.file = file;
            this.presets = presets;
            this.displayName = displayName == null || displayName.trim().isEmpty()
                    ? (file == null ? null : file.getName()) : displayName;
        }

        public static SoundFont open(File file) throws IOException {
            return open(file, file == null ? null : file.getName());
        }

        public static SoundFont open(File file, String displayName) throws IOException {
            if (file == null) throw new IOException("SoundFont ファイルが指定されていません。");
            try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                byte[] riff = new byte[12];
                raf.readFully(riff);
                if (!tag(riff, 0, "RIFF") || !tag(riff, 8, "sfbk")) {
                    throw new IOException("RIFF SoundFont ではありません。");
                }
                long end = 8L + u32(riff, 4);
                if (end < 12 || end > raf.length()) throw new IOException("SoundFont ヘッダーが不正です。");
                Map<String, byte[]> tables = new HashMap<>();
                for (Chunk c : chunks(raf, 12, end)) {
                    if (!"LIST".equals(c.id) || c.length < 4) continue;
                    raf.seek(c.start);
                    byte[] type = new byte[4];
                    raf.readFully(type);
                    if (!tag(type, 0, "pdta")) continue;
                    for (Chunk t : chunks(raf, c.start + 4, c.start + c.length)) {
                        if (!(t.id.equals("phdr") || t.id.equals("pbag") || t.id.equals("pmod") || t.id.equals("pgen")
                                || t.id.equals("inst") || t.id.equals("ibag") || t.id.equals("imod") || t.id.equals("igen")
                                || t.id.equals("shdr"))) continue;
                        if (t.length > MAX_SF2_TABLE_BYTES) throw new IOException("SoundFont のテーブルが大きすぎます。");
                        raf.seek(t.start);
                        byte[] data = new byte[(int) t.length];
                        raf.readFully(data);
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
                return new SoundFont(file.getAbsoluteFile(), result, displayName);
            } catch (EOFException e) {
                throw new IOException("SoundFont が途中で終了しています。", e);
            }
        }

        /** Address of the terminal EOP bank/program when it is nonzero. */
        public static long nonzeroEndAddress(File file) throws IOException {
            try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                byte[] head = new byte[12];
                raf.readFully(head);
                if (!tag(head, 0, "RIFF") || !tag(head, 8, "sfbk")) return -1;
                long end = 8L + u32(head, 4);
                if (end < 12 || end > raf.length()) return -1;
                for (Chunk list : chunks(raf, 12, end)) {
                    if (!"LIST".equals(list.id) || list.length < 4) continue;
                    raf.seek(list.start);
                    byte[] type = new byte[4];
                    raf.readFully(type);
                    if (!tag(type, 0, "pdta")) continue;
                    for (Chunk t : chunks(raf, list.start + 4, list.start + list.length)) {
                        if (!"phdr".equals(t.id) || t.length < 38 || t.length % 38 != 0) continue;
                        long last = t.start + t.length - 38;
                        raf.seek(last);
                        byte[] eop = new byte[24];
                        raf.readFully(eop);
                        if (!tag(eop, 0, "EOP\0")) return -1;
                        long address = last + 20;
                        raf.seek(address);
                        byte[] bankProgram = new byte[4];
                        raf.readFully(bankProgram);
                        return u32(bankProgram, 0) == 0 ? -1 : address;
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

    private static Iterable<Chunk> chunks(RandomAccessFile raf, long begin, long end) throws IOException {
        List<Chunk> out = new ArrayList<>();
        for (long p = begin; p < end; ) {
            if (end - p < 8) throw new IOException("RIFF チャンクのヘッダーが途中で終了しています。");
            raf.seek(p);
            byte[] head = new byte[8];
            raf.readFully(head);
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
        public final Integer original = null;
        public Reading input;
        public Reading at100;

        Row(boolean drum, int bank, int number, Preset preset, Integer sourceKey, String label) {
            this(drum, bank, number, preset, sourceKey, label, null);
        }

        Row(boolean drum, int bank, int number, Preset preset, Integer sourceKey, String label,
                SoundFont font) {
            this.drum = drum;
            this.bank = bank;
            this.number = number;
            this.preset = preset;
            this.sourceKey = sourceKey;
            this.label = label;
            this.font = font;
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
            if (amp != null) sb.append(" amp=").append(Math.max(0, Math.min(800, amp)));
            return sb.toString();
        }
    }

    public static final class CfgDoc {
        public final SoundFont font;
        public final List<Row> rows = new ArrayList<>();

        CfgDoc(SoundFont font) { this.font = font; }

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
         * Combines fonts in selection order. A later font replaces an earlier one at
         * the same bank/program or drumset/key, matching TiMidity++'s last-wins rules.
         */
        public static CfgDoc fromFonts(List<SoundFont> fonts) {
            if (fonts == null || fonts.isEmpty()) throw new IllegalArgumentException("no fonts");
            if (fonts.size() == 1) return fromFont(fonts.get(0));
            Map<Long, Row> effective = new LinkedHashMap<>();
            for (SoundFont candidate : fonts) {
                for (Row row : fromFont(candidate).rows) {
                    long key = (row.drum ? 1L : 0L) << 40
                            | ((long) row.bank & 0xffL) << 16
                            | (row.number & 0xffffL);
                    effective.put(key, row);
                }
            }
            CfgDoc doc = new CfgDoc(fonts.get(0));
            doc.rows.addAll(effective.values());
            return doc;
        }

        private String fontNameFor(Row row) {
            SoundFont source = fontFor(row);
            if (source != null && source.displayName != null && !source.displayName.isEmpty()) {
                return source.displayName;
            }
            return source != null && source.file != null ? source.file.getName() : "font.sf2";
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

    public static byte[] importTable(InputStream in) throws IOException {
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
        Table.parse(data);
        return data;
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
        public final Table table;
        public final Set<Integer> nativeAddresses;
        public Inputs(SoundFont font, Table table, Set<Integer> nativeAddresses) {
            this(Collections.singletonList(font), table, nativeAddresses);
        }
        public Inputs(List<SoundFont> fonts, Table table, Set<Integer> nativeAddresses) {
            if (fonts == null || fonts.isEmpty()) throw new IllegalArgumentException("no fonts");
            this.fonts = Collections.unmodifiableList(new ArrayList<>(fonts));
            this.font = this.fonts.get(0);
            this.table = table;
            this.nativeAddresses = nativeAddresses == null
                    ? Collections.<Integer>emptySet() : nativeAddresses;
        }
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
