/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.Log;
import android.widget.Toast;

import androidx.documentfile.provider.DocumentFile;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import com.xperia64.timidityae.R;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Persists and browses the user's SAF-selected MIDI / music folder on Android 11+
 * (Scoped Storage / public release without {@code MANAGE_EXTERNAL_STORAGE}).
 *
 * <p>Takes a READ-only persistable URI grant so it never collides with
 * {@link DocumentFileUtils#docFileDevice} (which looks for read+write grants).</p>
 */
public final class MidiFolderVault {
    private static final String TAG = "MidiFolderVault";
    private static final String PREFS = "midi_folder_vault";
    private static final String KEY_TREE = "midi_tree";
    private static final String KEY_LABEL = "midi_tree_label";

    public static final int REQ_PICK_MIDI_TREE = 51235;
    private static Runnable pendingCallback;

    private MidiFolderVault() {}

    public static final class SafItem {
        public final String documentId;
        public final Uri uri;
        public final String name;
        public final boolean isDir;

        public SafItem(String documentId, Uri uri, String name, boolean isDir) {
            this.documentId = documentId;
            this.uri = uri;
            this.name = name;
            this.isDir = isDir;
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static Uri getTreeUri(Context c) {
        if (c == null) return null;
        String s = prefs(c).getString(KEY_TREE, null);
        if (s == null || s.isEmpty()) return null;
        Uri uri = Uri.parse(s);
        if (!DocumentsContract.isTreeUri(uri) || !hasReadPermission(c, uri)) {
            Log.w(TAG, "Persisted MIDI folder grant is no longer valid: " + uri);
            return null;
        }
        return uri;
    }

    public static boolean hasFolder(Context c) {
        return getTreeUri(c) != null;
    }

    public static String getLabel(Context c) {
        if (c == null) return "";
        Uri tree = getTreeUri(c);
        if (tree == null) return "";
        String saved = prefs(c).getString(KEY_LABEL, null);
        if (saved != null && !saved.isEmpty()) return saved;
        return deriveLabel(c, tree);
    }

    public static boolean saveFolder(Context c, Uri treeUri) {
        if (c == null || treeUri == null || !DocumentsContract.isTreeUri(treeUri)) return false;
        if (!hasReadPermission(c, treeUri)) {
            try {
                c.getContentResolver().takePersistableUriPermission(
                        treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (SecurityException e) {
                Log.w(TAG, "takePersistableUriPermission failed for MIDI folder", e);
            }
            // Never replace a working bookmark with a transient or refused grant.
            if (!hasReadPermission(c, treeUri)) return false;
        }
        String label = deriveLabel(c, treeUri);
        prefs(c).edit()
                .putString(KEY_TREE, treeUri.toString())
                .putString(KEY_LABEL, label)
                .apply();
        return true;
    }

    static void restoreState(Context c, Uri prevTree, String prevLabel) {
        if (c == null) return;
        SharedPreferences.Editor ed = prefs(c).edit();
        if (prevTree != null) {
            ed.putString(KEY_TREE, prevTree.toString());
            if (prevLabel != null && !prevLabel.isEmpty()) ed.putString(KEY_LABEL, prevLabel);
            else ed.remove(KEY_LABEL);
        } else {
            ed.remove(KEY_TREE).remove(KEY_LABEL);
        }
        ed.apply();
    }

    public static void clearFolder(Context c) {
        if (c == null) return;
        String oldStr = prefs(c).getString(KEY_TREE, null);
        prefs(c).edit().remove(KEY_TREE).remove(KEY_LABEL).apply();
        if (oldStr == null || oldStr.isEmpty()) return;
        Uri old = Uri.parse(oldStr);
        Uri sfTree = SoundfontVault.getLibraryTree(c);
        if (old.equals(sfTree) || old.equals(DocumentFileUtils.docFileDevice)) {
            return;
        }
        try {
            c.getContentResolver().releasePersistableUriPermission(
                    old, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
        }
    }

    public static void launchFolderPicker(Activity a, Runnable onPicked) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return;
        // A system picker may hide an entire volume even though our existing
        // read grants still work. Reopen these through the original tree URIs.
        List<Uri> trees = readableTrees(a);
        if (trees.isEmpty()) {
            launchSystemPicker(a, onPicked);
            return;
        }
        Uri current = getTreeUri(a);
        ArrayList<String> labels = new ArrayList<>();
        for (Uri tree : trees) {
            String label = pickerLabel(tree);
            labels.add(tree.equals(current) ? a.getString(R.string.fb_open_current, label) : label);
        }
        labels.add(a.getString(R.string.fb_pick_other));
        new MaterialAlertDialogBuilder(a)
                .setTitle(R.string.fb_choose_folder)
                .setItems(labels.toArray(new String[0]), (dialog, index) -> {
                    if (index == trees.size()) {
                        launchSystemPicker(a, onPicked);
                    } else {
                        finishSelection(a, trees.get(index), onPicked);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    static List<Uri> readableTrees(Context c) {
        List<Uri> trees = new ArrayList<>();
        Uri current = getTreeUri(c);
        if (current != null) trees.add(current);
        try {
            for (UriPermission grant : c.getContentResolver().getPersistedUriPermissions()) {
                Uri uri = grant.getUri();
                if (grant.isReadPermission() && uri != null && DocumentsContract.isTreeUri(uri)
                        && !trees.contains(uri)) trees.add(uri);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not list saved folders", e);
        }
        return trees;
    }

    // Avoid document-provider round trips on the UI thread.
    private static String pickerLabel(Uri tree) {
        String id;
        try {
            id = DocumentsContract.getTreeDocumentId(tree);
        } catch (Exception e) {
            return tree.toString();
        }
        if (id == null) return tree.toString();
        if ("com.android.externalstorage.documents".equals(tree.getAuthority())) {
            return id.startsWith("primary:") && id.length() > 8 ? id.substring(8) : id;
        }
        return tree.getAuthority() + " · " + id;
    }

    private static void launchSystemPicker(Activity a, Runnable onPicked) {
        if (a.isFinishing() || a.isDestroyed()) return;
        pendingCallback = onPicked;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        // Let DocumentsUI choose its starting location. Passing the saved
        // tree here can send "another folder" straight back to a blocked one.
        try {
            a.startActivityForResult(intent, REQ_PICK_MIDI_TREE);
        } catch (Exception e) {
            Log.w(TAG, "No document provider available for MIDI folder picker", e);
            Toast.makeText(a, R.string.fb_no_picker, Toast.LENGTH_LONG).show();
            pendingCallback = null;
        }
    }

    public static void clearPendingCallback() {
        pendingCallback = null;
    }

    public static boolean handleActivityResult(Activity a, int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_PICK_MIDI_TREE) return false;
        Runnable cb = pendingCallback;
        pendingCallback = null;
        if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
            finishSelection(a, data.getData(), cb);
        }
        return true;
    }

    private static void finishSelection(Activity a, Uri tree, Runnable callback) {
        boolean same = tree.equals(getTreeUri(a));
        if (!same && !saveFolder(a, tree)) {
            Toast.makeText(a, R.string.fb_folder_save_failed, Toast.LENGTH_LONG).show();
            return;
        }
        if (!same) Toast.makeText(a, R.string.fb_folder_saved, Toast.LENGTH_SHORT).show();
        if (callback != null) callback.run();
    }

    public static boolean hasReadPermission(Context c, Uri uri) {
        if (c == null || uri == null) return false;
        try {
            for (UriPermission p : c.getContentResolver().getPersistedUriPermissions()) {
                if (p.isReadPermission() && uri.equals(p.getUri())) return true;
            }
        } catch (Exception e) {
            Log.w(TAG, "getPersistedUriPermissions failed", e);
        }
        return false;
    }

    private static String deriveLabel(Context c, Uri treeUri) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            if (docId != null) {
                int colon = docId.indexOf(':');
                if (colon >= 0) {
                    String rel = docId.substring(colon + 1);
                    if (!rel.isEmpty()) return rel;
                    String vol = docId.substring(0, colon);
                    return "primary".equalsIgnoreCase(vol) ? "Internal storage" : vol;
                }
            }
        } catch (Exception ignored) {
        }
        try {
            DocumentFile df = DocumentFile.fromTreeUri(c, treeUri);
            if (df != null && df.getName() != null) return df.getName();
        } catch (Exception ignored) {
        }
        return treeUri.toString();
    }

    private static final String[] PROJECTION = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
    };

    private static final Comparator<SafItem> ITEM_COMPARATOR = (a, b) -> {
        if (a.isDir != b.isDir) return a.isDir ? -1 : 1;
        return a.name.compareToIgnoreCase(b.name);
    };

    /**
     * Fast child listing using {@link DocumentsContract#buildChildDocumentsUriUsingTree}.
     * If {@code allowedExtensions} is null, uses {@link Globals#getSupportedExtensions()}.
     */
    public static List<SafItem> listChildren(Context c, Uri treeUri, String parentDocumentId,
            boolean showHidden, String allowedExtensions) {
        List<SafItem> rows = tryListChildren(c, treeUri, parentDocumentId, showHidden, allowedExtensions);
        return rows == null ? Collections.emptyList() : rows;
    }

    public static final int TREE_HEALTHY = 0;
    public static final int TREE_HIDDEN = 1;
    public static final int TREE_UNAVAILABLE = 2;

    /**
     * Probes the tree root document without listing its children. Some system
     * ExternalStorageProvider builds transiently hide every document in a
     * primary tree after a failed parent-path equality check; that state is
     * exposed as an empty root-document cursor instead of an exception.
     */
    public static int checkTreeHealth(Context c, Uri treeUri) {
        if (c == null || treeUri == null || !DocumentsContract.isTreeUri(treeUri)) {
            return TREE_UNAVAILABLE;
        }
        try {
            String rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId);
            String[] projection = { DocumentsContract.Document.COLUMN_DOCUMENT_ID };
            try (Cursor cursor = c.getContentResolver().query(docUri, projection, null, null, null)) {
                if (cursor == null) return TREE_UNAVAILABLE;
                android.os.Bundle extras = cursor.getExtras();
                if (extras != null && extras.getString(DocumentsContract.EXTRA_ERROR) != null) {
                    return TREE_UNAVAILABLE;
                }
                if (!cursor.moveToFirst()) return TREE_HIDDEN;
                String id = cursor.getString(0);
                return id == null || id.isEmpty() ? TREE_HIDDEN : TREE_HEALTHY;
            }
        } catch (Exception e) {
            Log.w(TAG, "Tree health probe failed", e);
            return TREE_UNAVAILABLE;
        }
    }

    /** Null denotes a provider failure. An empty list is a successful query. */
    public static List<SafItem> tryListChildren(Context c, Uri treeUri, String parentDocumentId,
            boolean showHidden, String allowedExtensions) {
        if (c == null || treeUri == null) return null;
        ArrayList<SafItem> out = new ArrayList<>();
        String docId = parentDocumentId;
        String extFilter = allowedExtensions != null ? allowedExtensions : Globals.getSupportedExtensions();
        try {
            if (docId == null || docId.isEmpty()) {
                docId = DocumentsContract.getTreeDocumentId(treeUri);
            }
            Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId);
            try (Cursor cursor = c.getContentResolver().query(childrenUri, PROJECTION, null, null, null)) {
                android.os.Bundle extras = cursor != null ? cursor.getExtras() : null;
                if (cursor == null || (extras != null && extras.getString(DocumentsContract.EXTRA_ERROR) != null))
                    return null;
                while (cursor.moveToNext()) {
                    String childId = cursor.getString(0);
                    String name = cursor.getString(1);
                    String mime = cursor.getString(2);
                    if (childId == null || name == null || name.isEmpty()) continue;
                    if (!showHidden && name.startsWith(".")) continue;
                    boolean isDir = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                    if (!isDir) {
                        String ext = Globals.getFileExtension(name);
                        if (ext == null || !extFilter.contains("*" + ext + "*")) continue;
                    }
                    Uri childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId);
                    out.add(new SafItem(childId, childUri, name, isDir));
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "listChildren failed for " + docId, e);
            return null;
        }
        Collections.sort(out, ITEM_COMPARATOR);
        return out;
    }

    /**
     * Recursive subtree search under a SAF tree directory, bounded by depth and result count.
     */
    public static List<SafItem> searchTree(Context c, Uri treeUri, String startDocumentId,
            String needleLower, boolean showHidden, String allowedExtensions,
            int maxDepth, int maxResults) {
        ArrayList<SafItem> out = new ArrayList<>();
        if (c == null || treeUri == null || needleLower == null || needleLower.isEmpty()) return out;
        String docId;
        try {
            docId = (startDocumentId == null || startDocumentId.isEmpty())
                    ? DocumentsContract.getTreeDocumentId(treeUri)
                    : startDocumentId;
        } catch (IllegalArgumentException e) {
            return out;
        }
        String extFilter = allowedExtensions != null ? allowedExtensions : Globals.getSupportedExtensions();
        searchRecursive(c, treeUri, docId, "", needleLower, showHidden, extFilter, 0, maxDepth, maxResults, out);
        return out;
    }

    private static void searchRecursive(Context c, Uri treeUri, String parentId, String relPrefix,
            String needleLower, boolean showHidden, String extFilter,
            int depth, int maxDepth, int maxResults, List<SafItem> out) {
        if (depth > maxDepth || out.size() >= maxResults) return;
        List<SafItem> children = listChildren(c, treeUri, parentId, showHidden, extFilter);
        for (SafItem item : children) {
            if (out.size() >= maxResults) return;
            String displayRel = relPrefix.isEmpty() ? item.name : (relPrefix + "/" + item.name);
            if (item.isDir) {
                searchRecursive(c, treeUri, item.documentId, displayRel, needleLower,
                        showHidden, extFilter, depth + 1, maxDepth, maxResults, out);
            } else if (item.name.toLowerCase(Locale.ROOT).contains(needleLower)) {
                out.add(new SafItem(item.documentId, item.uri, displayRel, false));
            }
        }
    }
}
