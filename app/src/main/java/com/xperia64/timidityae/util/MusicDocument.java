package com.xperia64.timidityae.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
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

    public static SharedPreferences sources(Context context) {
        return context.getSharedPreferences("musicDocumentSources", Context.MODE_PRIVATE);
    }

    public static String register(Context context, SharedPreferences.Editor editor, Uri doc, String name) {
        String key = UUID.nameUUIDFromBytes(doc.toString().getBytes(StandardCharsets.UTF_8)).toString();
        String safeName = (name == null ? "" : name).replace('/', '_').replace('\\', '_').replace('\0', '_').trim();
        if (safeName.isEmpty() || ".".equals(safeName) || "..".equals(safeName)) safeName = "track.mid";
        File dir = new File(new File(context.getCacheDir(), "music-documents"), key);
        File song = new File(dir, safeName);
        editor.putString(song.getAbsolutePath(), doc.toString());
        return song.getAbsolutePath();
    }

    public static Uri source(Context context, String path) {
        if (context == null || path == null || !path.startsWith(new File(context.getCacheDir(), "music-documents").getPath() + "/")) return null;
        String value = sources(context).getString(path, null);
        return value == null ? null : Uri.parse(value);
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
                byte[] buffer = new byte[65536];
                int count;
                while ((count = in.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
                    out.write(buffer, 0, count);
                }
            }
            Os.rename(part.getPath(), dst.getPath());
        } catch (ErrnoException | SecurityException e) {
            throw new IOException(e);
        } finally {
            part.delete();
        }
    }
}
