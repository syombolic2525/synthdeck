package com.xperia64.timidityae.synth;

import com.xperia64.timidityae.synth.CfgStudio.Reading;
import com.xperia64.timidityae.synth.CfgStudio.Row;
import com.xperia64.timidityae.synth.CfgStudio.Zone;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;

/** PCM measurement and MIDI generation matching the Windows precision tool. */
public final class CfgAcoustics {
    private CfgAcoustics() {}
    public static final int RATE = 48000;
    public static final int SLOT = 38400;
    // TiMidity++ can truncate a tick-zero attack when another note follows.
    private static final int PROBE_LEAD_MS = 10;
    private static final int[] PROGRAMS = {24, 32, 50, 80, 10, 59, 4};
    private static final int KICK = 36, SNARE = 38, HAT = 42, CRASH = 49;

    static boolean referenceUses(Row row) {
        if (row.bank != 0) return false;
        int n = row.number;
        if (row.drum) return n == KICK || n == SNARE || n == HAT || n == CRASH;
        for (int program : PROGRAMS) if (n == program) return true;
        return false;
    }

    public static final class Hit {
        public final int note;
        public final int velocity;
        public Hit(int note, int velocity) { this.note = note; this.velocity = velocity; }
    }

    public static final class MixResult {
        public final double lufs;
        public final double peakDb;
        public MixResult(double lufs, double peakDb) { this.lufs = lufs; this.peakDb = peakDb; }
    }

    public static List<Hit> phrase(Row row) {
        return phrase(row, false);
    }

    public static List<Hit> phrase(Row row, boolean perceptualBassRegister) {
        List<Hit> hits = new ArrayList<>();
        if (row == null || (!row.drum && (row.preset == null || row.preset.zones == null))) return hits;
        int[] wantedNotes = (perceptualBassRegister && !row.drum && row.number >= 32 && row.number <= 39)
                ? new int[]{36, 48, 60}
                : new int[]{48, 60, 72};
        for (int vel : new int[]{64, 96, 127}) {
            if (row.drum) { hits.add(new Hit(row.number, vel)); continue; }
            List<Integer> keys = new ArrayList<>();
            for (int k = 0; k < 128; k++) {
                for (Zone z : row.preset.zones) {
                    if (z.has(k, vel)) { keys.add(k); break; }
                }
            }
            if (keys.isEmpty()) continue;
            TreeSet<Integer> chosen = new TreeSet<>();
            for (int wanted : wantedNotes) {
                int best = keys.get(0);
                int bestDiff = Math.abs(best - wanted);
                for (int k : keys) {
                    int diff = Math.abs(k - wanted);
                    if (diff < bestDiff) { best = k; bestDiff = diff; }
                }
                chosen.add(best);
            }
            for (int k : chosen) hits.add(new Hit(k, vel));
        }
        return hits;
    }

    private static void event(ByteArrayOutputStream out, int delta, int... data) {
        if (delta < 0) delta = 0;
        int buf = delta & 127;
        while ((delta >>= 7) > 0) buf = (buf << 8) | ((delta & 127) | 128);
        while (true) {
            out.write(buf & 0xff);
            if ((buf & 128) == 0) break;
            buf >>= 8;
        }
        for (int b : data) out.write(b & 0xff);
    }

    public static void writeMidi(File target, boolean drums, List<Hit> hits) throws IOException {
        if (hits.isEmpty()) throw new IOException("測定できる鍵域がありません。");
        ByteArrayOutputStream track = new ByteArrayOutputStream();
        int ch = drums ? 9 : 0;
        int cc = 176 + ch;
        event(track, 0, 255, 81, 3, 7, 161, 32);
        event(track, 0, cc, 7, 100);
        event(track, 0, cc, 11, 127);
        event(track, 0, cc, 91, 0);
        event(track, 0, cc, 93, 0);
        event(track, 0, 192 + ch, 0);
        int gap = PROBE_LEAD_MS * 2; // 1000 PPQ at 120 BPM
        for (Hit h : hits) {
            event(track, gap, 144 + ch, h.note, h.velocity);
            event(track, 1080, 128 + ch, h.note, 0);
            event(track, 400, cc, 120, 0);
            gap = 120;
        }
        event(track, gap, 255, 47, 0);
        byte[] body = track.toByteArray();
        try (FileOutputStream out = new FileOutputStream(target)) {
            out.write(new byte[]{'M', 'T', 'h', 'd', 0, 0, 0, 6, 0, 0, 0, 1, 3, (byte) 232});
            out.write(new byte[]{'M', 'T', 'r', 'k'});
            out.write(new byte[]{(byte) (body.length >>> 24), (byte) (body.length >>> 16),
                    (byte) (body.length >>> 8), (byte) body.length});
            out.write(body);
        }
    }

    private static final class Biquad {
        final double b0, b1, b2, a1, a2;
        double z1, z2;
        Biquad(double b0, double b1, double b2, double a1, double a2) {
            this.b0 = b0; this.b1 = b1; this.b2 = b2; this.a1 = a1; this.a2 = a2;
        }
        double run(double x) {
            double y = b0 * x + z1;
            z1 = b1 * x - a1 * y + z2;
            z2 = b2 * x - a2 * y;
            return y;
        }
    }

    private static final class KFilter {
        final Biquad shelf = new Biquad(1.53512485958697, -2.69169618940638, 1.19839281085285,
                -1.69065929318241, 0.73248077421585);
        final Biquad high = new Biquad(1.0, -2.0, 1.0, -1.99004745483398, 0.99007225036621);
        double run(double x) { return high.run(shelf.run(x)); }
    }

    private static int le16s(byte[] data, int off) {
        return (short) ((data[off] & 0xff) | ((data[off + 1] & 0xff) << 8));
    }

    private static long u32le(byte[] b, int off) {
        return (b[off] & 0xffL) | ((b[off + 1] & 0xffL) << 8) | ((b[off + 2] & 0xffL) << 16)
                | ((b[off + 3] & 0xffL) << 24);
    }

    private static int u16le(byte[] b, int off) {
        return (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8);
    }

    private static byte[] readWavData(byte[] bytes, boolean limit) throws IOException {
        if (bytes.length < 12 || !tag(bytes, 0, "RIFF") || !tag(bytes, 8, "WAVE")) {
            throw new IOException("WAV 形式が不正です。");
        }
        long end = 8L + u32le(bytes, 4);
        if (end > bytes.length) throw new IOException("WAV が不完全です。");
        boolean format = false;
        byte[] data = null;
        int p = 12;
        while (p + 8 <= end) {
            String id = new String(bytes, p, 4, java.nio.charset.StandardCharsets.ISO_8859_1);
            long size = u32le(bytes, p + 4);
            int start = p + 8;
            if (start + size > end) throw new IOException("WAV チャンクが不完全です。");
            if (id.equals("fmt ") && size >= 16) {
                format = u16le(bytes, start) == 1
                        && u16le(bytes, start + 2) == 2
                        && u32le(bytes, start + 4) == RATE
                        && u32le(bytes, start + 8) == RATE * 4L
                        && u16le(bytes, start + 12) == 4
                        && u16le(bytes, start + 14) == 16;
            } else if (id.equals("data")) {
                if (data != null) throw new IOException("WAV の data チャンクが重複しています。");
                if (limit && size > 256L * 1024 * 1024) throw new IOException("WAV が長すぎます。");
                if (size > Integer.MAX_VALUE) throw new IOException("WAV が長すぎます。");
                data = new byte[(int) size];
                System.arraycopy(bytes, start, data, 0, (int) size);
            }
            p = start + (int) size + ((int) size & 1);
        }
        if (!format || data == null) throw new IOException("48 kHz ステレオ 16-bit WAV ではありません。");
        return data;
    }

    private static boolean tag(byte[] b, int off, String s) {
        if (off + s.length() > b.length) return false;
        for (int i = 0; i < s.length(); i++) if ((b[off + i] & 0xff) != s.charAt(i)) return false;
        return true;
    }

    public static double median(double[] src) {
        if (src.length == 0) return Double.NaN;
        double[] a = src.clone();
        java.util.Arrays.sort(a);
        return (a[(a.length - 1) / 2] + a[a.length / 2]) / 2.0;
    }

    public static double median(List<Double> src) {
        double[] a = new double[src.size()];
        for (int i = 0; i < a.length; i++) a[i] = src.get(i);
        return median(a);
    }

    public static Reading measure(File wav, List<Hit> hits, boolean drum) throws IOException {
        return measure(wav, hits, drum, true);
    }

    public static Reading measure(File wav, List<Hit> hits, boolean drum, boolean requireAllBands) throws IOException {
        byte[] bytes = readAll(wav);
        byte[] data = readWavData(bytes, false);
        return measurePcm(data, hits, drum, requireAllBands, RATE * PROBE_LEAD_MS / 1000);
    }

    public static Reading measurePcm(byte[] data, List<Hit> hits, boolean drum) throws IOException {
        return measurePcm(data, hits, drum, true);
    }

    public static Reading measurePcm(byte[] data, List<Hit> hits, boolean drum, boolean requireAllBands) throws IOException {
        return measurePcm(data, hits, drum, requireAllBands, 0);
    }

    private static Reading measurePcm(byte[] data, List<Hit> hits, boolean drum, boolean requireAllBands,
                                      int startFrame) throws IOException {
        if (hits.isEmpty() || data.length % 4 != 0
                || data.length / 4 < (long) (hits.size() - 1) * SLOT + RATE / 2 + startFrame) {
            throw new IOException("測定用 WAV の長さが不正です。");
        }
        int window = drum ? RATE / 10 : RATE * 4 / 10;
        int peak = 0;
        KFilter left = new KFilter(), right = new KFilter();
        double[] ring = new double[window];
        double[] maxima = new double[hits.size()];
        double sum = 0;
        int frames = data.length / 4 - startFrame;
        for (int f = 0; f < frames; f++) {
            int pos = (startFrame + f) * 4;
            int a = le16s(data, pos);
            int b = le16s(data, pos + 2);
            peak = Math.max(peak, Math.max(Math.abs(a), Math.abs(b)));
            double l = left.run(a / 32768.0);
            double rr = right.run(b / 32768.0);
            double energy = (l * l + rr * rr) * 0.5;
            int j = f % window;
            sum = Math.max(0.0, sum + energy - ring[j]);
            ring[j] = energy;
            int h = f / SLOT;
            int t = f % SLOT;
            if (h < hits.size() && t >= window - 1 && t < RATE * 0.54) {
                maxima[h] = Math.max(maxima[h], sum / window);
            }
        }
        double[] db = new double[maxima.length];
        for (int i = 0; i < db.length; i++) db[i] = 10.0 * Math.log10(Math.max(maxima[i], 1e-16));
        double[] bands = new double[3];
        int[] velocities = {64, 96, 127};
        List<Double> audibleBands = new ArrayList<>();
        for (int bi = 0; bi < 3; bi++) {
            List<Double> values = new ArrayList<>();
            for (int i = 0; i < hits.size(); i++) {
                if (hits.get(i).velocity == velocities[bi]) values.add(db[i]);
            }
            bands[bi] = median(values);
            if (requireAllBands && (!Double.isFinite(bands[bi]) || bands[bi] < -70)) {
                throw new IOException("無音または薄いレイヤー（測定保留）");
            }
            if (Double.isFinite(bands[bi]) && bands[bi] >= -70) {
                audibleBands.add(bands[bi]);
            }
        }
        double peakDb = 20.0 * Math.log10(Math.max(1, peak) / 32768.0);
        if (!requireAllBands && (!Double.isFinite(peakDb) || peakDb < -60)) {
            throw new IOException("無音または薄いレイヤー（測定保留）");
        }
        double maxDb = db[0], minDb = db[0];
        for (double v : db) { maxDb = Math.max(maxDb, v); minDb = Math.min(minDb, v); }
        double level = requireAllBands ? median(bands)
                : (audibleBands.isEmpty() ? peakDb : median(audibleBands));
        return new Reading(level, peakDb, bands, maxDb - minDb);
    }

    private static long[] locateWavData(RandomAccessFile raf, boolean limit) throws IOException {
        long fileLen = raf.length();
        if (fileLen < 12) throw new IOException("WAV 形式が不正です。");
        byte[] riff = new byte[12];
        raf.readFully(riff);
        if (!tag(riff, 0, "RIFF") || !tag(riff, 8, "WAVE")) {
            throw new IOException("WAV 形式が不正です。");
        }
        long end = 8L + u32le(riff, 4);
        if (end > fileLen) throw new IOException("WAV が不完全です。");
        boolean format = false;
        long dataStart = -1;
        long dataSize = -1;
        byte[] head = new byte[8];
        long p = 12;
        while (p + 8 <= end) {
            raf.seek(p);
            raf.readFully(head);
            String id = new String(head, 0, 4, java.nio.charset.StandardCharsets.ISO_8859_1);
            long size = u32le(head, 4);
            long start = p + 8;
            if (start + size > end) throw new IOException("WAV チャンクが不完全です。");
            if (id.equals("fmt ") && size >= 16) {
                byte[] fmt = new byte[16];
                raf.readFully(fmt);
                format = u16le(fmt, 0) == 1
                        && u16le(fmt, 2) == 2
                        && u32le(fmt, 4) == RATE
                        && u32le(fmt, 8) == RATE * 4L
                        && u16le(fmt, 12) == 4
                        && u16le(fmt, 14) == 16;
            } else if (id.equals("data")) {
                if (dataStart >= 0) throw new IOException("WAV の data チャンクが重複しています。");
                if (limit && size > 256L * 1024 * 1024) throw new IOException("WAV が長すぎます。");
                dataStart = start;
                dataSize = size;
            }
            p = start + size + (size & 1L);
        }
        if (!format || dataStart < 0) throw new IOException("48 kHz ステレオ 16-bit WAV ではありません。");
        return new long[]{dataStart, dataSize};
    }

    public static MixResult mixLoudness(File wav) throws IOException {
        int window = RATE * 4 / 10;
        int hop = RATE / 10;
        KFilter left = new KFilter(), right = new KFilter();
        double[] ringL = new double[window];
        double[] ringR = new double[window];
        double sumL = 0, sumR = 0;
        List<Double> blocks = new ArrayList<>();
        int peak = 0;
        try (RandomAccessFile raf = new RandomAccessFile(wav, "r")) {
            long[] span = locateWavData(raf, true);
            long remaining = span[1] - (span[1] % 4L);
            raf.seek(span[0]);
            byte[] buf = new byte[65536];
            long f = 0;
            while (remaining > 0) {
                int toRead = (int) Math.min(buf.length, remaining);
                toRead -= toRead % 4;
                if (toRead <= 0) break;
                raf.readFully(buf, 0, toRead);
                remaining -= toRead;
                for (int off = 0; off < toRead; off += 4) {
                    int a = le16s(buf, off);
                    int b = le16s(buf, off + 2);
                    peak = Math.max(peak, Math.max(Math.abs(a), Math.abs(b)));
                    double l = left.run(a / 32768.0);
                    double rr = right.run(b / 32768.0);
                    int j = (int) (f % window);
                    sumL = Math.max(0.0, sumL + l * l - ringL[j]);
                    sumR = Math.max(0.0, sumR + rr * rr - ringR[j]);
                    ringL[j] = l * l;
                    ringR[j] = rr * rr;
                    if (f >= window - 1 && (f - window + 1) % hop == 0) {
                        blocks.add((sumL + sumR) / window);
                    }
                    f++;
                }
            }
        } catch (EOFException e) {
            throw new IOException("WAV が不完全です。", e);
        }
        if (blocks.isEmpty()) throw new IOException("基準曲の WAV が短すぎます。");
        double peakDb = 20.0 * Math.log10(Math.max(1, peak) / 32768.0);
        final double offset = -0.691;
        double absoluteEnergy = Math.pow(10.0, (-70.0 - offset) / 10.0);
        List<Double> absolute = new ArrayList<>();
        for (double e : blocks) if (e >= absoluteEnergy) absolute.add(e);
        if (absolute.isEmpty()) return new MixResult(Double.NEGATIVE_INFINITY, peakDb);
        double first = offset + 10.0 * Math.log10(mean(absolute));
        double relativeEnergy = Math.pow(10.0, (first - 10.0 - offset) / 10.0);
        List<Double> gated = new ArrayList<>();
        for (double e : absolute) if (e >= relativeEnergy) gated.add(e);
        if (gated.isEmpty()) return new MixResult(Double.NEGATIVE_INFINITY, peakDb);
        double integrated = offset + 10.0 * Math.log10(mean(gated));
        return new MixResult(integrated, peakDb);
    }

    private static double mean(List<Double> values) {
        double sum = 0;
        for (double v : values) sum += v;
        return sum / values.size();
    }

    private static byte[] readAll(File file) throws IOException {
        if (file.length() > 256L * 1024 * 1024) throw new IOException("音声ファイルが大きすぎます。");
        ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.max(16, file.length()));
        try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
            byte[] buffer = new byte[65536];
            for (int n; (n = in.read(buffer)) != -1; ) out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    private static final class Event {
        final int tick, order;
        final byte[] data;
        Event(int tick, int order, byte[] data) { this.tick = tick; this.order = order; this.data = data; }
    }

    private static final byte[] bytes(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; i++) out[i] = (byte) values[i];
        return out;
    }

    /** Deterministic General MIDI mix used only for overall loudness alignment. */
    public static void writeReferenceMix(File target) throws IOException {
        final int ppq = 480;
        List<Event> events = new ArrayList<>();
        class Helper {
            void add(int tick, int order, int... data) { events.add(new Event(tick, order, bytes(data))); }
            void note(double beat, int channel, int note, int velocity, double length) {
                int tick = (int) Math.rint(beat * ppq);
                int end = (int) Math.rint((beat + length) * ppq);
                add(tick, 2, 0x90 | channel, note, velocity);
                add(end, 1, 0x80 | channel, note, 0);
            }
        }
        Helper h = new Helper();
        h.add(0, 0, 0xff, 0x51, 0x03, 0x07, 0xa1, 0x20);
        h.add(0, 0, 0xff, 0x58, 0x04, 0x04, 0x02, 0x18, 0x08);
        for (int ch = 0; ch < PROGRAMS.length; ch++) {
            h.add(0, 1, 0xc0 | ch, PROGRAMS[ch]);
            h.add(0, 1, 0xb0 | ch, 7, 105);
            h.add(0, 1, 0xb0 | ch, 11, 127);
            h.add(0, 1, 0xb0 | ch, 10, 64);
        }
        h.add(0, 1, 0xb9, 7, 105);
        h.add(0, 1, 0xb9, 11, 127);
        int[][] chords = {{60, 64, 67}, {55, 59, 62}, {57, 60, 64}, {53, 57, 60}};
        int[] roots = {48, 43, 45, 41};
        int[] melody = {76, 76, 79, 76, 74, 72, 71, 74, 74, 74, 77, 74, 72, 71, 69, 72,
                72, 72, 76, 72, 71, 69, 67, 71, 69, 71, 72, 74, 76, 79, 81, 79};
        for (int bar = 0; bar < 8; bar++) {
            int baseBeat = bar * 4;
            int chord = bar % 4;
            for (int step = 0; step < 8; step++) {
                h.note(baseBeat + step * 0.5, 0, chords[chord][step % 3] + 12, 72, 0.4);
            }
            int root = roots[chord];
            h.note(baseBeat, 1, root, 100, 0.9);
            h.note(baseBeat + 0.5, 1, root, 82, 0.4);
            h.note(baseBeat + 1, 1, root + 7, 88, 0.6);
            h.note(baseBeat + 2, 1, root, 96, 0.9);
            h.note(baseBeat + 2.5, 1, root, 80, 0.4);
            h.note(baseBeat + 3, 1, root + 7, 88, 0.8);
            for (int note : chords[chord]) {
                h.note(baseBeat, 2, note + 12, 76, 3.8);
                h.note(baseBeat, 6, note, 58, 0.55);
            }
            for (int step = 0; step < 8; step++) {
                if (step == 3 || step == 7) continue;
                h.note(baseBeat + step * 0.5, 3, melody[(bar % 4) * 8 + step], 88, 0.42);
                h.note(baseBeat + step * 0.5, 4, melody[(bar % 4) * 8 + step] + 12, 66, 0.42);
            }
            h.note(baseBeat, 5, chords[chord][0] + 12, 86, 0.8);
            h.note(baseBeat + 2, 5, chords[chord][2] + 12, 84, 0.7);
            h.note(baseBeat, 9, KICK, 110, 0.2);
            h.note(baseBeat + 2, 9, KICK, 105, 0.2);
            h.note(baseBeat + 1, 9, SNARE, 100, 0.2);
            h.note(baseBeat + 3, 9, SNARE, 100, 0.2);
            for (int step = 0; step < 8; step++) h.note(baseBeat + step * 0.5, 9, HAT, 72, 0.15);
            if (bar == 0 || bar == 4) h.note(baseBeat, 9, CRASH, 92, 0.9);
        }
        h.add(8 * 4 * ppq, 99, 0xff, 0x2f, 0x00);
        Collections.sort(events, new Comparator<Event>() {
            @Override public int compare(Event a, Event b) {
                if (a.tick != b.tick) return Integer.compare(a.tick, b.tick);
                return Integer.compare(a.order, b.order);
            }
        });
        ByteArrayOutputStream track = new ByteArrayOutputStream();
        int previous = 0;
        for (Event e : events) {
            event(track, e.tick - previous, toInts(e.data));
            previous = e.tick;
        }
        byte[] body = track.toByteArray();
        try (FileOutputStream out = new FileOutputStream(target)) {
            out.write(new byte[]{'M', 'T', 'h', 'd', 0, 0, 0, 6, 0, 0, 0, 1, 1, (byte) 0xe0});
            out.write(new byte[]{'M', 'T', 'r', 'k'});
            out.write(new byte[]{(byte) (body.length >>> 24), (byte) (body.length >>> 16),
                    (byte) (body.length >>> 8), (byte) body.length});
            out.write(body);
        }
    }

    private static int[] toInts(byte[] data) {
        int[] out = new int[data.length];
        for (int i = 0; i < data.length; i++) out[i] = data[i] & 0xff;
        return out;
    }
}
