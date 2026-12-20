package com.xperia64.timidityae.gui.fragments;

import com.xperia64.timidityae.util.MusicDocument;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class Batch1AuditRegressionTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void sanitizePlaylistName_rejectsInvalidCharsAndCapsUtf8Bytes() {
        assertNull(PlaylistFragment.sanitizePlaylistName("mix*12345678"));
        assertNull(PlaylistFragment.sanitizePlaylistName("a|b"));
        assertNull(PlaylistFragment.sanitizePlaylistName("a?b"));
        assertNull(PlaylistFragment.sanitizePlaylistName("a:b"));
        assertNull(PlaylistFragment.sanitizePlaylistName("line1\nline2"));
        assertNull(PlaylistFragment.sanitizePlaylistName("tab\tname"));

        // 100 Japanese chars = 300 UTF-8 bytes (+ ".tpl" = 304 > 255 NAME_MAX)
        StringBuilder jp = new StringBuilder();
        for (int i = 0; i < 100; i++) jp.append('\u3042');
        String sanitized = PlaylistFragment.sanitizePlaylistName(jp.toString());
        assertNotNull(sanitized);
        assertTrue("UTF-8 bytes + .tpl must stay <= 255",
                (sanitized + ".tpl").getBytes(StandardCharsets.UTF_8).length <= 255);
    }

    @Test
    public void playlistReadAndParse_stripsUtf8BomOnFirstLine() throws Exception {
        File song = tmp.newFile("first.mid");
        try (FileOutputStream out = new FileOutputStream(song)) {
            out.write(new byte[]{'M', 'T', 'h', 'd', 0, 0, 0, 6});
        }
        File tpl = tmp.newFile("bom.tpl");
        try (FileOutputStream out = new FileOutputStream(tpl)) {
            out.write(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF});
            out.write((song.getAbsolutePath() + "\ncontent://com.android.externalstorage.documents/document/primary%3Asong.mid\n")
                    .getBytes(StandardCharsets.UTF_8));
        }

        ArrayList<String> fromLib = LibraryActions.read(tpl);
        assertEquals(2, fromLib.size());
        assertEquals(song.getAbsolutePath(), fromLib.get(0));

        ArrayList<String> fromFrag = new PlaylistFragment().parsePlist(tpl.getAbsolutePath());
        assertEquals(2, fromFrag.size());
        assertEquals(song.getAbsolutePath(), fromFrag.get(0));
    }

    @Test
    public void musicDocument_folderNameFromDocumentId_preservesColonInsideFolderName() {
        assertEquals("Part:1", MusicDocument.folderNameFromDocumentId("Music/Part:1/song.mid"));
        assertEquals("Part:1", MusicDocument.folderNameFromDocumentId("primary:Music/Part:1/song.mid"));
    }

    @Test
    public void musicDocument_sanitizeStagedFileName_capsUtf8BytesPreservingExtension() {
        StringBuilder jp = new StringBuilder();
        for (int i = 0; i < 100; i++) jp.append('\u66f2');
        jp.append(".mid");
        String safe = MusicDocument.sanitizeStagedFileName(jp.toString());
        assertTrue(safe.endsWith(".mid"));
        assertTrue(safe.getBytes(StandardCharsets.UTF_8).length <= 240);
    }
}
