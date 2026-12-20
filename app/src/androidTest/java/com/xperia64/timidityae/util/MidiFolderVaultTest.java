package com.xperia64.timidityae.util;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.List;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = 29)
public class MidiFolderVaultTest {
    private static final String ROOT = "primary:Music/MIDI";

    private static final class Library extends ContentProvider {
        @Override public Cursor query(Uri uri, String[] columns, String where, String[] args, String order) {
            String doc = DocumentsContract.getDocumentId(uri);
            if (doc.endsWith("/gone")) return null;
            if (doc.endsWith("/denied")) throw new SecurityException("Permission revoked");
            MatrixCursor rows = new MatrixCursor(columns);
            boolean children = uri.getPathSegments().contains("children");
            if (doc.endsWith("/hidden")) return rows;
            if (ROOT.equals(doc)) {
                if (!children) {
                    rows.addRow(new Object[]{ROOT});
                } else {
                    rows.addRow(new Object[]{ROOT + "/.nomedia", ".nomedia", "application/octet-stream"});
                    rows.addRow(new Object[]{ROOT + "/曲", "曲", DocumentsContract.Document.MIME_TYPE_DIR});
                }
            } else if (doc.endsWith("/曲")) {
                rows.addRow(new Object[]{doc + "/Intro.MID", "Intro.MID", "audio/midi"});
            }
            return rows;
        }
        @Override public boolean onCreate() { return true; }
        @Override public int delete(Uri u, String w, String[] a) { throw new UnsupportedOperationException(); }
        @Override public int update(Uri u, ContentValues v, String w, String[] a) { throw new UnsupportedOperationException(); }
        @Override public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
        @Override public String getType(Uri u) { return null; }
    }

    private static Context libraryContext() {
        return new ContextWrapper(InstrumentationRegistry.getInstrumentation().getTargetContext()) {
            private final ContentResolver resolver = ContentResolver.wrap(new Library());
            @Override public ContentResolver getContentResolver() { return resolver; }
        };
    }

    @Test public void childUrisKeepTheSelectedGrantWhenParentAndChildAreBothBookmarked() {
        Context c = libraryContext();
        for (String grant : new String[]{"primary:Music", ROOT}) {
            Uri tree = DocumentsContract.buildTreeDocumentUri("test.documents", grant);
            List<MidiFolderVault.SafItem> dirs = MidiFolderVault.tryListChildren(c, tree, ROOT, false, "*.mid*");
            assertNotNull(dirs);
            assertEquals(1, dirs.size());
            assertTrue(dirs.get(0).isDir);
            List<MidiFolderVault.SafItem> files = MidiFolderVault.listChildren(
                    c, tree, dirs.get(0).documentId, false, "*.mid*");
            assertEquals(1, files.size());
            assertEquals(grant, DocumentsContract.getTreeDocumentId(files.get(0).uri));
            assertEquals(ROOT + "/曲/Intro.MID", DocumentsContract.getDocumentId(files.get(0).uri));
        }
    }

    @Test public void unavailableDirectoryAndEmptyDirectoryHaveDifferentResults() {
        Context c = libraryContext();
        Uri tree = DocumentsContract.buildTreeDocumentUri("test.documents", ROOT);
        assertTrue(MidiFolderVault.tryListChildren(c, tree, ROOT + "/empty", false, "*.mid*").isEmpty());
        assertNull(MidiFolderVault.tryListChildren(c, tree, ROOT + "/gone", false, "*.mid*"));
        assertNull(MidiFolderVault.tryListChildren(c, tree, ROOT + "/denied", false, "*.mid*"));
    }

    @Test public void treeHealthDistinguishesHiddenFromUnavailable() {
        Context c = libraryContext();
        Uri healthy = DocumentsContract.buildTreeDocumentUri("test.documents", ROOT);
        assertEquals(MidiFolderVault.TREE_HEALTHY, MidiFolderVault.checkTreeHealth(c, healthy));
        Uri hidden = DocumentsContract.buildTreeDocumentUri("test.documents", ROOT + "/hidden");
        assertEquals(MidiFolderVault.TREE_HIDDEN, MidiFolderVault.checkTreeHealth(c, hidden));
        Uri gone = DocumentsContract.buildTreeDocumentUri("test.documents", ROOT + "/gone");
        assertEquals(MidiFolderVault.TREE_UNAVAILABLE, MidiFolderVault.checkTreeHealth(c, gone));
        Uri denied = DocumentsContract.buildTreeDocumentUri("test.documents", ROOT + "/denied");
        assertEquals(MidiFolderVault.TREE_UNAVAILABLE, MidiFolderVault.checkTreeHealth(c, denied));
    }
}
