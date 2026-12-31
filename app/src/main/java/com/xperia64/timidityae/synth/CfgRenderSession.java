package com.xperia64.timidityae.synth;

import com.xperia64.timidityae.synth.CfgStudio.CfgDoc;
import com.xperia64.timidityae.synth.CfgStudio.Reading;
import com.xperia64.timidityae.synth.CfgStudio.Row;
import com.xperia64.timidityae.synth.CfgStudio.SoundFont;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Runs the unmodified TiMidity++ 2.15 renderer for individual precision probes. */
public final class CfgRenderSession implements AutoCloseable {
    /** Optional lazy staging hook for SAF-backed SoundFonts during external CLI renders. */
    public interface FontStager {
        File acquire(SoundFont font) throws IOException;
        void release(SoundFont font);
    }

    private final String cliPath;
    private final File fontFile;
    private final File dir;
    private final AtomicBoolean cancelled;
    private final FontStager stager;
    private volatile Process activeProcess;
    private volatile boolean closed;

    public CfgRenderSession(String cliPath, File fontFile, File workerDir, AtomicBoolean cancelled) {
        this(cliPath, fontFile, workerDir, cancelled, null);
    }

    public CfgRenderSession(String cliPath, File fontFile, File workerDir, AtomicBoolean cancelled,
                            FontStager stager) {
        this.cliPath = cliPath;
        this.fontFile = fontFile;
        this.dir = workerDir;
        this.cancelled = cancelled;
        this.stager = stager;
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IllegalStateException("作業フォルダーを作成できません。");
    }

    public static File createWorkerDir(File base, int worker) throws IOException {
        return createWorkerDir(base, "w" + worker);
    }

    public static File createWorkerDir(File base, String name) throws IOException {
        File dir = new File(base, name);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("作業フォルダーを作成できません。");
        return dir;
    }

    public Reading render(Row row, Integer amp, List<CfgAcoustics.Hit> phrase)
            throws IOException {
        return render(row, amp, phrase, true);
    }

    public Reading render(Row row, Integer amp, List<CfgAcoustics.Hit> phrase, boolean requireAllBands)
            throws IOException {
        checkCancelled();
        if (phrase.isEmpty()) throw new IOException("発音鍵域なし");
        SoundFont acquiredFont = null;
        File source;
        if (stager != null && row.font != null) {
            source = stager.acquire(row.font);
            acquiredFont = row.font;
        } else {
            source = fontFileFor(row);
        }
        if (source == null) {
            if (acquiredFont != null) stager.release(acquiredFont);
            throw new IOException("使用するSF2がありません。");
        }
        try {
            String cfg = (row.drum ? "drumset 0\n" + row.number : "bank 0\n0") + " "
                    + row.mapping(validatedFontPath(source), amp) + "\n";
            File cfgFile = new File(dir, "probe.cfg");
            File midiFile = new File(dir, "probe.mid");
            File wavFile = new File(dir, "probe.wav");
            writeText(cfgFile, cfg);
            CfgAcoustics.writeMidi(midiFile, row.drum, phrase);
            try {
                run(cfgFile.getName(), midiFile.getName(), wavFile.getName());
                return CfgAcoustics.measure(wavFile, phrase, row.drum, requireAllBands);
            } finally {
                wavFile.delete();
            }
        } finally {
            if (acquiredFont != null) stager.release(acquiredFont);
        }
    }

    public CfgAcoustics.MixResult renderMix(CfgDoc doc, File referenceMidi) throws IOException {
        checkCancelled();
        Map<Long, List<Row>> groups = new LinkedHashMap<>();
        for (Row row : doc.rows) {
            long key = (row.drum ? 1L : 0L) << 32 | (row.bank & 0xffffffffL);
            List<Row> group = groups.get(key);
            if (group == null) { group = new ArrayList<>(); groups.put(key, group); }
            group.add(row);
        }
        Map<SoundFont, File> acquired = new LinkedHashMap<>();
        try {
            StringBuilder sb = new StringBuilder();
            for (List<Row> group : groups.values()) {
                Row first = group.get(0);
                sb.append(first.drum ? "drumset " : "bank ").append(first.bank).append('\n');
                for (Row row : group) {
                    SoundFont sf = doc.fontFor(row);
                    File source;
                    if (stager != null && sf != null) {
                        source = acquired.get(sf);
                        if (source == null) {
                            source = stager.acquire(sf);
                            acquired.put(sf, source);
                        }
                    } else {
                        source = fontFileFor(row);
                        if (source == null && doc.font != null) source = doc.font.file;
                    }
                    if (source == null) throw new IOException("使用するSF2がありません。");
                    sb.append(row.number).append(' ')
                            .append(row.mapping(validatedFontPath(source), row.finalAmp())).append('\n');
                }
            }
            File cfgFile = new File(dir, "mix.cfg");
            File midiFile = new File(dir, "mix.mid");
            File wavFile = new File(dir, "mix.wav");
            writeText(cfgFile, sb.toString());
            copyFile(referenceMidi, midiFile);
            try {
                run(cfgFile.getName(), midiFile.getName(), wavFile.getName());
                return CfgAcoustics.mixLoudness(wavFile);
            } finally {
                wavFile.delete();
            }
        } finally {
            if (stager != null) {
                for (SoundFont sf : acquired.keySet()) {
                    stager.release(sf);
                }
            }
        }
    }

    private void run(String cfgName, String midiName, String wavName) throws IOException {
        checkCancelled();
        File wav = new File(dir, wavName);
        if (wav.exists()) wav.delete();
        List<String> command = buildCommand(cliPath, cfgName, midiName, wavName);
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(dir);
        pb.redirectErrorStream(true);
        Process process;
        try {
            process = pb.start();
        } catch (IOException e) {
            throw new IOException("TiMidity++ を起動できません: " + e.getMessage(), e);
        }
        activeProcess = process;
        if (closed || cancelled.get()) {
            destroyProcess(process);
            throw new CfgCancelledException();
        }
        try { process.getOutputStream().close(); } catch (IOException ignored) { }
        final InputStream stream = process.getInputStream();
        final ByteArrayOutputStream captured = new ByteArrayOutputStream();
        final int maxCaptureBytes = 64 * 1024;
        Thread reader = new Thread(new Runnable() {
            @Override public void run() {
                byte[] buf = new byte[1024];
                try (InputStream in = stream) {
                    for (int n; (n = in.read(buf)) != -1; ) {
                        int remaining = maxCaptureBytes - captured.size();
                        if (remaining > 0) captured.write(buf, 0, Math.min(n, remaining));
                    }
                } catch (IOException ignored) { }
            }
        }, "cfgprobe-output");
        reader.setDaemon(true);
        reader.start();
        long deadline = System.nanoTime() + 240_000_000_000L;
        int exit = -1;
        try {
            while (true) {
                if (closed || cancelled.get() || Thread.currentThread().isInterrupted()) {
                    destroyProcess(process);
                    throw new CfgCancelledException();
                }
                try {
                    exit = process.exitValue();
                    break;
                } catch (IllegalThreadStateException running) { }
                if (System.nanoTime() - deadline > 0L) {
                    destroyProcess(process);
                    throw new IOException("TiMidity++ の測定がタイムアウトしました。");
                }
                try {
                    Thread.sleep(25);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    destroyProcess(process);
                    throw new CfgCancelledException();
                }
            }
        } finally {
            activeProcess = null;
            boolean interrupted = Thread.interrupted();
            if (isProcessAlive(process)) {
                destroyProcess(process);
                long stopBy = System.currentTimeMillis() + 1000L;
                while (isProcessAlive(process) && System.currentTimeMillis() < stopBy) {
                    try { Thread.sleep(20); } catch (InterruptedException ignored) {
                        interrupted = true;
                        break;
                    }
                }
            }
            try { stream.close(); } catch (IOException ignored) { }
            try {
                reader.join(1000);
            } catch (InterruptedException ignored) {
                interrupted = true;
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
        checkCancelled();
        String report = stripDefaultConfigWarning(new String(captured.toByteArray(),
                java.nio.charset.StandardCharsets.UTF_8));
        String lower = report.toLowerCase(java.util.Locale.ROOT);
        if (exit != 0) {
            throw new IOException("TiMidity++: exit " + exit + ": " + report.trim());
        }
        if (!wav.isFile() || lower.contains("syntax error") || lower.contains("bad patch option")
                || lower.contains("can't open") || lower.contains("no such file")) {
            throw new IOException("TiMidity++: " + report.trim());
        }
    }

    // Disable TiMidity's pre-resample cache for reproducible measurements: its
    // greedy cache selection depends on sample addresses, so the same note can
    // otherwise render with or without cached resampling on different runs.
    static List<String> buildCommand(String cliPath, String cfgName, String midiName, String wavName) {
        return Arrays.asList(cliPath, "-c", cfgName, "-Ow", "--resample=g", "-S", "0", "-s", "48000",
                "-A70,100", "-EFreverb=d", "-EFchorus=d", "-EFdelay=d", "--preserve-silence",
                "-o", wavName, midiName);
    }

    private File fontFileFor(Row row) {
        if (row.font != null && row.font.file != null) return row.font.file;
        return fontFile;
    }

    /**
     * Stock TiMidity++ for Unix probes its compiled default timidity.cfg before
     * parsing -c. Android has no such system file, so that harmless diagnostic
     * must not be mistaken for a failure of the explicit probe.cfg/mix.cfg.
     */
    static String stripDefaultConfigWarning(String report) {
        if (report == null || report.isEmpty()) return "";
        String[] lines = report.split("\\r?\\n");
        StringBuilder kept = new StringBuilder(report.length());
        for (String line : lines) {
            String lower = line.toLowerCase(java.util.Locale.ROOT);
            boolean missingDefault = lower.contains("timidity.cfg")
                    && (lower.contains("no such file") || lower.contains("cannot open")
                    || lower.contains("can't open"));
            if (!missingDefault) {
                if (kept.length() > 0) kept.append('\n');
                kept.append(line);
            }
        }
        return kept.toString();
    }

    private void checkCancelled() throws CfgCancelledException {
        if (cancelled.get() || Thread.currentThread().isInterrupted()) throw new CfgCancelledException();
    }

    public void cancel() {
        cancelled.set(true);
        destroyProcess(activeProcess);
    }

    private static String validatedFontPath(File source) throws IOException {
        String path = source.getAbsolutePath();
        if (path.indexOf('"') >= 0 || path.indexOf('\r') >= 0
                || path.indexOf('\n') >= 0 || path.indexOf('\0') >= 0) {
            throw new IOException("使用するSF2のパスに不正な文字が含まれています。");
        }
        return path;
    }

    private static void writeText(File file, String text) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file, false)) {
            out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    private static void copyFile(File from, File to) throws IOException {
        try (FileInputStream in = new FileInputStream(from);
             FileOutputStream out = new FileOutputStream(to, false)) {
            byte[] buffer = new byte[65536];
            for (int n; (n = in.read(buffer)) != -1; ) out.write(buffer, 0, n);
        }
    }

    @Override public void close() {
        closed = true;
        Process p = activeProcess;
        if (isProcessAlive(p)) destroyProcess(p);
    }

    private static boolean isProcessAlive(Process process) {
        if (process == null) return false;
        try {
            process.exitValue();
            return false;
        } catch (IllegalThreadStateException running) {
            return true;
        }
    }

    /** Process.destroyForcibly/isAlive/waitFor(timeout) need API 26; keep API 24 compatibility. */
    private static void destroyProcess(Process process) {
        if (process == null) return;
        try {
            Process.class.getMethod("destroyForcibly").invoke(process);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            try { process.destroy(); } catch (RuntimeException ignored) { }
        }
    }

    public static final class CfgCancelledException extends IOException {
        public CfgCancelledException() { super("cancelled"); }
    }
}
