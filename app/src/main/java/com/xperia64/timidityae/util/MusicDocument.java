package com.xperia64.timidityae.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.system.ErrnoException;
import android.system.Os;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Stable queue filenames for documents. Only the song being opened needs a local copy. */
public final class MusicDocument {
    private MusicDocument() {}

    /**
     * Returns the original parent folder name for playlist rows. SAF documents
     * are staged below a synthetic UUID directory, so that directory name is
     * never shown; the source document URI still carries the real folder path.
     */
    public static String folderName(Context context, String path) {
        if (path == null) return "";
        String trimmed = path.trim();
        if (trimmed.isEmpty()) return "";
        if (trimmed.startsWith("content://")) return folderNameFromSourceUri(trimmed);
        if (trimmed.contains("/music-documents/")) {
            if (context != null) {
                Uri source = source(context, trimmed);
                if (source != null) {
                    String folder = folderNameFromSourceUri(source.toString());
                    if (!folder.isEmpty()) return folder;
                }
            }
            return "";
        }
        File parent = new File(trimmed).getParentFile();
        return normalizeFolderName(parent == null ? null : parent.getName());
    }

    /** Extracts the original folder name from a SAF document URI. */
    public static String folderNameFromSourceUri(String sourceUri) {
        if (sourceUri == null || sourceUri.isEmpty()) return "";
        try {
            Uri uri = Uri.parse(sourceUri);
            String documentId;
            try {
                documentId = DocumentsContract.getDocumentId(uri);
            } catch (RuntimeException ignored) {
                documentId = uri.getLastPathSegment();
            }
            return folderNameFromDocumentId(documentId);
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    /**
     * Pure-Java parser for decoded SAF document IDs such as
     * {@code primary:TimidityAE/MIDI/Game/song.mid}.
     */
    public static String folderNameFromDocumentId(String documentId) {
        if (documentId == null) return "";
        String value = documentId.trim().replace('\\', '/');
        while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        int firstSlash = value.indexOf('/');
        int colon = value.indexOf(':');
        if (colon >= 0 && (firstSlash < 0 || colon < firstSlash)) value = value.substring(colon + 1);
        int end = value.lastIndexOf('/');
        if (end <= 0) return "";
        int start = value.lastIndexOf('/', end - 1) + 1;
        return normalizeFolderName(value.substring(start, end));
    }

    private static String normalizeFolderName(String folder) {
        if (folder == null) return "";
        String trimmed = folder.trim();
        if (trimmed.isEmpty() || ".".equals(trimmed) || "..".equals(trimmed)) return "";
        return trimmed;
    }

    public static SharedPreferences sources(Context context) {
        return context.getSharedPreferences("musicDocumentSources", Context.MODE_PRIVATE);
    }

    public static String register(Context context, SharedPreferences.Editor editor, Uri doc, String name) {
        String key = UUID.nameUUIDFromBytes(doc.toString().getBytes(StandardCharsets.UTF_8)).toString();
        String safeName = sanitizeStagedFileName(name);
        File dir = new File(new File(context.getCacheDir(), "music-documents"), key);
        File song = new File(dir, safeName);
        editor.putString(song.getAbsolutePath(), doc.toString());
        return song.getAbsolutePath();
    }

    public static String sanitizeStagedFileName(String name) {
        String safeName = (name == null ? "" : name).replace('/', '_').replace('\\', '_').replace('\0', '_').trim();
        if (safeName.isEmpty() || ".".equals(safeName) || "..".equals(safeName)) return "track.mid";
        if (safeName.getBytes(StandardCharsets.UTF_8).length <= 240) return safeName;
        int dot = safeName.lastIndexOf('.');
        String ext = (dot > 0 && safeName.length() - dot <= 16) ? safeName.substring(dot) : "";
        String base = ext.isEmpty() ? safeName : safeName.substring(0, dot);
        int maxBaseBytes = Math.max(16, 240 - ext.getBytes(StandardCharsets.UTF_8).length);
        StringBuilder sb = new StringBuilder();
        int bytes = 0;
        for (int i = 0; i < base.length(); ) {
            int cp = base.codePointAt(i);
            int charCount = Character.charCount(cp);
            int cpBytes = cp <= 0x7F ? 1 : (cp <= 0x7FF ? 2 : (cp <= 0xFFFF ? 3 : 4));
            if (bytes + cpBytes > maxBaseBytes) break;
            sb.appendCodePoint(cp);
            bytes += cpBytes;
            i += charCount;
        }
        String truncated = sb.toString().trim() + ext;
        return (truncated.isEmpty() || ".".equals(truncated) || "..".equals(truncated)) ? "track.mid" : truncated;
    }

    public static Uri source(Context context, String path) {
        if (context == null || path == null || !path.startsWith(new File(context.getCacheDir(), "music-documents").getPath() + "/")) return null;
        String value = sources(context).getString(path, null);
        return value == null ? null : Uri.parse(value);
    }

    /** Upper bound for staging shared or SAF audio/MIDI documents into app cache (256 MiB). */
    public static final long MAX_PREPARED_DOCUMENT_BYTES = 256L * 1024L * 1024L;

    /**
     * Copies up to {@code maxBytes} from {@code in} to {@code out}, failing if the stream
     * is empty or exceeds {@code maxBytes}.
     */
    public static long copyBounded(InputStream in, java.io.OutputStream out, long maxBytes) throws IOException {
        if (in == null || out == null) throw new IOException("Document stream unavailable");
        if (maxBytes <= 0L) throw new IOException("Invalid size limit");
        byte[] buffer = new byte[65536];
        int count;
        long total = 0L;
        while ((count = in.read(buffer)) != -1) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
            total += count;
            if (total > maxBytes) {
                throw new IOException("Document exceeds size limit (" + maxBytes + " bytes)");
            }
            out.write(buffer, 0, count);
        }
        if (total <= 0L) throw new IOException("Empty document");
        return total;
    }

    /** Always reopen the provider, including after cache eviction or an edit to the original. */
    public static void prepare(Context context, Uri source, String path) throws IOException {
        if (context == null || source == null || path == null) throw new IOException("Invalid document arguments");
        File dst = new File(path);
        File dir = dst.getParentFile();
        if (dir == null || (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory())) throw new IOException("Cannot create song cache");
        File part = File.createTempFile("song-", ".part", dir);
        try {
            try (InputStream in = context.getContentResolver().openInputStream(source);
                 FileOutputStream out = new FileOutputStream(part)) {
                if (in == null) throw new IOException("Document unavailable");
                copyBounded(in, out, MAX_PREPARED_DOCUMENT_BYTES);
            }
            Os.rename(part.getPath(), dst.getPath());
        } catch (ErrnoException | SecurityException e) {
            throw new IOException(e);
        } finally {
            part.delete();
        }
    }
}
