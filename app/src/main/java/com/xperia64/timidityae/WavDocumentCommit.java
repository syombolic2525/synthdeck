package com.xperia64.timidityae;

import android.util.Log;

import com.xperia64.timidityae.util.WavWriter;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Publishes a finalized WAV to a document provider, which cannot atomically rename over a URI. */
final class WavDocumentCommit {
    private WavDocumentCommit() {}

    interface Destination {
        OutputStream open(String mode) throws IOException;
    }

    interface PreviousContent {
        InputStream open() throws IOException;
    }

    static void write(File file, Destination destination, PreviousContent previous, File recoveryDir)
            throws IOException {
        // Opening a SAF output can truncate an existing recording immediately.
        // Validate the stage and keep the same handle open through the copy.
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] header = new byte[44];
            new DataInputStream(in).readFully(header);
            long length = in.getChannel().size();
            if (!WavWriter.isValidWavHeader(header, header.length)
                    || length != header.length + WavWriter.dataSize(header)) {
                throw new IOException("Incomplete staged WAV");
            }
            in.getChannel().position(0);
            File backup = previous == null ? null : savePrevious(previous, recoveryDir);
            boolean opened = false;
            try (OutputStream dst = openDestination(destination, backup == null)) {
                opened = true;
                if (copy(in, dst) != length) throw new IOException("Staged WAV size changed");
            } catch (IOException | RuntimeException failure) {
                if (backup == null) throw failure;
                try {
                    if (opened) {
                        try (FileInputStream saved = new FileInputStream(backup);
                             OutputStream restore = openDestination(destination, false)) {
                            if (copy(saved, restore) != backup.length()) throw new IOException("Short recovery read");
                        }
                    }
                    // Opening itself may truncate before throwing. Do not retry a refused open.
                    verifyOriginal(previous, backup);
                } catch (IOException | RuntimeException recoveryFailure) {
                    Log.e("WavDocumentCommit", "Original retained in " + backup, recoveryFailure);
                    backup = null; // Keep the recovery copy when restoration cannot be verified.
                    if (failure != recoveryFailure) failure.addSuppressed(recoveryFailure);
                }
                throw failure;
            } finally {
                if (backup != null && !backup.delete()) Log.w("WavDocumentCommit", "Cannot remove " + backup);
            }
        }
    }

    private static void verifyOriginal(PreviousContent previous, File backup) throws IOException {
        try (InputStream current = previous.open(); FileInputStream saved = new FileInputStream(backup)) {
            if (current == null) throw new IOException("Destination unavailable during recovery");
            DataInputStream original = new DataInputStream(saved);
            byte[] expected = new byte[65536];
            byte[] readBack = new byte[expected.length];
            int n;
            while ((n = current.read(readBack)) != -1) {
                if (n == 0) throw new IOException("Recovery read made no progress");
                original.readFully(expected, 0, n);
                for (int i = 0; i < n; ++i) {
                    if (expected[i] != readBack[i]) throw new IOException("Recovery content mismatch");
                }
            }
            if (original.read() != -1) throw new IOException("Incomplete recovery");
        }
    }

    private static File savePrevious(PreviousContent previous, File dir) throws IOException {
        File backup = File.createTempFile("wav-recovery-", ".bak", dir);
        try (InputStream src = previous.open(); FileOutputStream dst = new FileOutputStream(backup)) {
            if (src == null || copy(src, dst) == 0) throw new IOException("Cannot back up existing document");
            dst.getFD().sync();
            return backup;
        } catch (IOException | RuntimeException e) {
            if (!backup.delete()) Log.w("WavDocumentCommit", "Cannot remove incomplete backup " + backup);
            throw e;
        }
    }

    private static OutputStream openDestination(Destination destination, boolean empty) throws IOException {
        // Plain "w" may leave old trailing bytes, so it is safe only on a new document.
        try {
            OutputStream out = destination.open("wt");
            if (out != null) return out;
        } catch (IOException | IllegalArgumentException | UnsupportedOperationException unsupported) {
            if (!empty) throw unsupported;
        }
        OutputStream out = empty ? destination.open("w") : null;
        if (out == null) throw new IOException("Cannot open export destination for commit");
        return out;
    }

    private static long copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        long total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            if (n == 0) throw new IOException("Document read made no progress");
            out.write(buf, 0, n);
            total += n;
        }
        out.flush();
        return total;
    }
}
