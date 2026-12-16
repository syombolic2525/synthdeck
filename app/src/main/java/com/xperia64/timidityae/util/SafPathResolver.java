/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

import android.content.Context;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Resolves raw external-storage filesystem paths (such as {@code /sdcard/TimidityAE/MIDI/foo.mid}
 * or {@code /storage/emulated/0/...}) to persisted SAF {@code content://} document URIs when the
 * process does not hold {@code MANAGE_EXTERNAL_STORAGE} on Android 11+.
 *
 * <p>Pure-Java path normalization and longest-prefix tree matching live in static methods so they
 * can be verified directly by JVM unit tests without Robolectric.</p>
 */
public final class SafPathResolver {
    private static final String TAG = "SafPathResolver";
    private static final String EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents";

    private SafPathResolver() {}

    public static final class VolumePath {
        public final String volumeId;
        public final String relativePath;

        public VolumePath(String volumeId, String relativePath) {
            this.volumeId = volumeId;
            this.relativePath = relativePath;
        }
    }

    public static final class TreeScope {
        public final String treeUriString;
        public final String volumeId;
        public final String relativePath;

        public TreeScope(String treeUriString, String volumeId, String relativePath) {
            this.treeUriString = treeUriString;
            this.volumeId = volumeId;
            this.relativePath = relativePath;
        }
    }

    public static final class Match {
        public final String treeUriString;
        public final String documentId;

        public Match(String treeUriString, String documentId) {
            this.treeUriString = treeUriString;
            this.documentId = documentId;
        }
    }

    /**
     * Pure-Java policy check: returns true on Android 11 (API 30)+ when All-Files Access
     * ({@code MANAGE_EXTERNAL_STORAGE}) is not granted.
     */
    public static boolean requiresSafForExternalStorage(int sdkInt, boolean isExternalStorageManager) {
        return sdkInt >= 30 && !isExternalStorageManager;
    }

    /** Runtime policy check using Android API level and {@link Environment#isExternalStorageManager()}. */
    public static boolean shouldUseSafMode() {
        boolean isManager = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                && Environment.isExternalStorageManager();
        return requiresSafForExternalStorage(Build.VERSION.SDK_INT, isManager);
    }

    /**
     * Normalizes a raw external-storage POSIX path into {@code (volumeId, relativePath)}.
     * Returns {@code null} for app-private paths, {@code content://} URIs, or invalid paths.
     */
    public static VolumePath parseExternalPath(String rawPath) {
        if (rawPath == null) return null;
        String s = rawPath.trim().replace('\\', '/');
        if (s.isEmpty() || s.startsWith("content://") || !s.startsWith("/")) return null;
        while (s.contains("//")) {
            s = s.replace("//", "/");
        }
        while (s.length() > 1 && s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        s = normalizeDotSegments(s);
        if (s == null) return null;

        String[] primaryPrefixes = {
                "/storage/emulated/0",
                "/storage/self/primary",
                "/storage/emulated/legacy",
                "/sdcard",
                "/mnt/sdcard"
        };
        for (String prefix : primaryPrefixes) {
            if (s.equals(prefix)) {
                return new VolumePath("primary", "");
            }
            if (s.startsWith(prefix + "/")) {
                return new VolumePath("primary", trimSlashes(s.substring(prefix.length() + 1)));
            }
        }

        if (s.startsWith("/storage/")) {
            String rest = s.substring("/storage/".length());
            int slash = rest.indexOf('/');
            String vol = slash >= 0 ? rest.substring(0, slash) : rest;
            if (vol.isEmpty() || "emulated".equalsIgnoreCase(vol) || "self".equalsIgnoreCase(vol)) {
                return null;
            }
            String rel = slash >= 0 ? trimSlashes(rest.substring(slash + 1)) : "";
            return new VolumePath(vol, rel);
        }
        return null;
    }

    /**
     * Parses a SAF tree document ID (such as {@code "primary:TimidityAE/MIDI"} or {@code "primary:"})
     * into a {@link TreeScope}.
     */
    public static TreeScope parseTreeDocId(String treeUriString, String treeDocId) {
        if (treeUriString == null || treeDocId == null) return null;
        int colon = treeDocId.indexOf(':');
        if (colon <= 0) return null;
        String vol = treeDocId.substring(0, colon);
        String rel = trimSlashes(treeDocId.substring(colon + 1).replace('\\', '/'));
        return new TreeScope(treeUriString, vol, rel);
    }

    /**
     * Finds the deepest (longest-prefix) persisted tree scope covering {@code target}.
     */
    public static Match findBestTreeMatch(VolumePath target, List<TreeScope> scopes) {
        if (target == null || scopes == null || scopes.isEmpty()) return null;
        TreeScope best = null;
        String targetRelLower = target.relativePath.toLowerCase(Locale.ROOT);
        for (TreeScope scope : scopes) {
            if (scope == null || scope.volumeId == null) continue;
            if (!scope.volumeId.equalsIgnoreCase(target.volumeId)) continue;
            String scopeRel = scope.relativePath == null ? "" : scope.relativePath;
            String scopeRelLower = scopeRel.toLowerCase(Locale.ROOT);
            boolean covered = scopeRelLower.isEmpty()
                    || targetRelLower.equals(scopeRelLower)
                    || targetRelLower.startsWith(scopeRelLower + "/");
            if (!covered) continue;
            int bestLen = (best == null || best.relativePath == null) ? -1 : best.relativePath.length();
            if (best == null || scopeRel.length() > bestLen) {
                best = scope;
            }
        }
        if (best == null) return null;
        String docId = best.volumeId + ":" + target.relativePath;
        return new Match(best.treeUriString, docId);
    }

    /**
     * Resolves a raw external-storage path to a readable SAF document {@link Uri} using any
     * persisted read-granted external-storage tree URI, or returns {@code null} if not covered
     * or not present.
     */
    public static Uri toDocumentUri(Context ctx, String rawPath) {
        if (ctx == null || rawPath == null || rawPath.isEmpty()) return null;
        VolumePath target = parseExternalPath(rawPath);
        if (target == null) return null;

        List<TreeScope> scopes = new ArrayList<>();
        try {
            List<UriPermission> perms = ctx.getContentResolver().getPersistedUriPermissions();
            for (UriPermission p : perms) {
                if (!p.isReadPermission()) continue;
                Uri uri = p.getUri();
                if (uri == null || !EXTERNAL_STORAGE_AUTHORITY.equals(uri.getAuthority())) continue;
                if (!DocumentsContract.isTreeUri(uri)) continue;
                String treeDocId = DocumentsContract.getTreeDocumentId(uri);
                TreeScope scope = parseTreeDocId(uri.toString(), treeDocId);
                if (scope != null) scopes.add(scope);
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to inspect persisted URI permissions", e);
            return null;
        }

        Match match = findBestTreeMatch(target, scopes);
        if (match == null) return null;
        try {
            Uri treeUri = Uri.parse(match.treeUriString);
            Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, match.documentId);
            if (isDocumentPresent(ctx, docUri)) {
                return docUri;
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to build/verify SAF document URI for " + rawPath, e);
        }
        return null;
    }

    private static boolean isDocumentPresent(Context ctx, Uri docUri) {
        try (Cursor c = ctx.getContentResolver().query(
                docUri,
                new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID},
                null, null, null)) {
            return c != null && c.moveToFirst();
        } catch (Exception e) {
            return false;
        }
    }

    private static String normalizeDotSegments(String absPath) {
        String[] parts = absPath.split("/");
        List<String> stack = new ArrayList<>(parts.length);
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part)) continue;
            if ("..".equals(part)) {
                if (stack.isEmpty()) return null;
                stack.remove(stack.size() - 1);
            } else {
                stack.add(part);
            }
        }
        if (stack.isEmpty()) return "/";
        StringBuilder sb = new StringBuilder();
        for (String seg : stack) {
            sb.append('/').append(seg);
        }
        return sb.toString();
    }

    private static String trimSlashes(String s) {
        if (s == null) return "";
        int start = 0;
        int end = s.length();
        while (start < end && s.charAt(start) == '/') start++;
        while (end > start && s.charAt(end - 1) == '/') end--;
        return s.substring(start, end);
    }
}
