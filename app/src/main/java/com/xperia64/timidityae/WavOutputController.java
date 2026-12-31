package com.xperia64.timidityae;

import android.os.ParcelFileDescriptor;

import com.xperia64.timidityae.util.WavWriter;

import java.io.File;
import java.io.IOException;

/**
 * Owns the active WAV export writer, optional ParcelFileDescriptor, and explicit
 * export mixer snapshot on behalf of {@link JNIHandler}.
 *
 * <p>Extracting this state isolates export lifecycle locking and teardown from
 * live playback transport state and allows direct unit testing.</p>
 */
final class WavOutputController {
    private final Object lock = new Object();
    private volatile WavWriter writer = null;
    private volatile ParcelFileDescriptor outputPfd = null;
    private volatile JNIHandler.ExportMixerSnapshot pendingSnapshot = null;

    boolean isWriting() {
        WavWriter w = writer;
        return w != null && !w.finishedWriting;
    }

    WavWriter currentWriter() {
        return writer;
    }

    boolean setupFile(String filename, boolean mono, long sampleRate) {
        synchronized (lock) {
            abort();
            WavWriter w = new WavWriter();
            if (!w.setupOutputFile(filename, mono, sampleRate)) {
                writer = null;
                return false;
            }
            writer = w;
            return true;
        }
    }

    boolean setupPfd(ParcelFileDescriptor pfd, boolean mono, long sampleRate) {
        synchronized (lock) {
            abort();
            outputPfd = pfd;
            WavWriter w = new WavWriter();
            if (pfd == null || !w.setupOutputFile(pfd.getFileDescriptor(), mono, sampleRate)) {
                writer = null;
                closePfdLocked();
                return false;
            }
            writer = w;
            return true;
        }
    }

    boolean setupStaged(File stagingDir, boolean mono, long sampleRate,
                        boolean targetHadExistingContent, WavWriter.StagedCommitter committer) {
        synchronized (lock) {
            abort();
            WavWriter w = new WavWriter();
            if (!w.setupStagedOutput(stagingDir, mono, sampleRate, targetHadExistingContent, committer)) {
                writer = null;
                return false;
            }
            writer = w;
            return true;
        }
    }

    void writePcm(byte[] data, int offset, int length) throws IOException {
        WavWriter w = writer;
        if (w != null) {
            w.write(data, offset, length);
        }
    }

    /** A late cleanup from an earlier export must not close the next writer. */
    void abortIfCurrent(WavWriter expected) {
        synchronized (lock) {
            if (expected != null && expected == writer) abort();
        }
    }

    void abort() {
        synchronized (lock) {
            WavWriter w = writer;
            writer = null;
            pendingSnapshot = null;
            if (w != null && !w.finishedWriting) {
                try {
                    w.abortOutput();
                } catch (Exception ignored) {}
            }
            closePfdLocked();
        }
    }

    static final class FinishOutcome {
        final boolean hadWriter;
        final boolean ok;

        FinishOutcome(boolean hadWriter, boolean ok) {
            this.hadWriter = hadWriter;
            this.ok = ok;
        }
    }

    FinishOutcome finishAndClose(JNIHandler.PlaybackState endState, boolean keepPartial) {
        synchronized (lock) {
            WavWriter w = writer;
            boolean hadWriter = (w != null);
            boolean written = finishWriter(w, endState, keepPartial);
            writer = null;
            pendingSnapshot = null;
            boolean closed = closePfdLocked();
            return new FinishOutcome(hadWriter, closed && written);
        }
    }

    static boolean finishWriter(WavWriter w, JNIHandler.PlaybackState endState, boolean keepPartial) {
        if (w == null) return true;
        if (w.finishedWriting) return !w.hasFailed();
        if (endState == JNIHandler.PlaybackState.STATE_ERROR
                || (endState == JNIHandler.PlaybackState.STATE_REQSTOP && !(keepPartial && w.canKeepPartial()))) {
            // A requested discard is not an I/O failure. Preserve the original engine error, if any.
            boolean ok = !w.hasFailed();
            w.abortOutput();
            return ok;
        }
        w.finishOutput();
        return !w.hasFailed();
    }

    boolean closePfd() {
        synchronized (lock) {
            return closePfdLocked();
        }
    }

    private boolean closePfdLocked() {
        ParcelFileDescriptor p = outputPfd;
        outputPfd = null;
        if (p != null) {
            try {
                p.close();
            } catch (IOException e) {
                return false;
            }
        }
        return true;
    }

    void setPendingSnapshot(JNIHandler.ExportMixerSnapshot snapshot) {
        pendingSnapshot = snapshot;
    }

    JNIHandler.ExportMixerSnapshot getPendingSnapshot() {
        return pendingSnapshot;
    }

    void clearPendingSnapshot() {
        pendingSnapshot = null;
    }
}
