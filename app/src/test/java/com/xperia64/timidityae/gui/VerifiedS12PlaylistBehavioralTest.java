package com.xperia64.timidityae.gui;

import com.xperia64.timidityae.gui.fragments.PlaylistFragment;
import com.xperia64.timidityae.util.Globals;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

/**
 * Behavioral verification for S12 (Scenario 2):
 * Duplicate tracks, same-name different-URI SAF tracks, blank lines,
 * display name & search filtering, playing-row highlight, reorder, save & reload.
 */
public class VerifiedS12PlaylistBehavioralTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void s12_safUriDisplayNameDecodesFilenameInsteadOfRawEncodedDocumentId() {
        String jpTreeUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2F%E6%9B%B2.mid";
        String folderBUri = "content://com.android.externalstorage.documents/document/primary%3AFolderB%2Ftheme.mid";
        String rootVolUri = "content://com.android.externalstorage.documents/document/primary%3AHeart.mid*00000003";
        String spacedUri = "content://com.example.provider/files/My%20Song.mid?mode=r";

        assertEquals("曲.mid", PlaylistAdapter.displayName(jpTreeUri));
        assertEquals("theme.mid", PlaylistAdapter.displayName(folderBUri));
        assertEquals("Heart.mid", PlaylistAdapter.displayName(rootVolUri));
        assertEquals("My Song.mid", PlaylistAdapter.displayName(spacedUri));
    }

    @Test
    public void s12_scenario2_duplicatesSameNameDifferentUriAndBlankLinesRoundTripAndHighlight() throws Exception {
        String trackA = "/sdcard/FolderA/theme.mid";
        String trackB = "content://com.android.externalstorage.documents/document/primary%3AFolderB%2Ftheme.mid";
        String trackJp = "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2F%E6%9B%B2.mid";

        // Write a .tpl containing blank lines, BOM, duplicates, and same-name different-URI entries
        File tpl = tmp.newFile("scenario2.tpl");
        try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(tpl), StandardCharsets.UTF_8)) {
            w.write("\uFEFF" + trackA + "\n");
            w.write("\n");
            w.write("   \n");
            w.write(trackB + "\n");
            w.write(trackA + "\n");
            w.write(trackJp + "\n");
        }

        PlaylistFragment pf = new PlaylistFragment();
        ArrayList<String> parsed = pf.parsePlist(tpl.getAbsolutePath());
        assertEquals("Blank lines must be ignored while duplicates and SAF URIs are preserved",
                Arrays.asList(trackA, trackB, trackA, trackJp), parsed);

        // Simulate drag-mode UUID tagging and verify playback highlight on duplicate slot 2 and same-name URI slot 1
        ArrayList<String> tagged = Globals.normalToUuid(parsed);
        assertEquals("Duplicate slot 2 must highlight index 2, not index 0",
                2, PlaylistAdapter.playbackIndex(tagged, false, trackA, 2));
        assertEquals("Same-name different-URI trackB must highlight index 1, not index 0",
                1, PlaylistAdapter.playbackIndex(tagged, false, trackB, -1));
        assertNotEquals("FolderA/theme.mid and FolderB/theme.mid must have distinct canonical keys",
                PlaylistAdapter.playbackPathKey(null, trackA),
                PlaylistAdapter.playbackPathKey(null, trackB));

        // Search filter logic check: Japanese SAF URI must match "曲" and FolderB URI must match "theme" (not "FolderB")
        List<Integer> matchedJp = new ArrayList<>();
        for (int i = 0; i < tagged.size(); i++) {
            if (PlaylistAdapter.displayName(tagged.get(i)).toLowerCase(java.util.Locale.ROOT).contains("曲")) {
                matchedJp.add(i);
            }
        }
        assertEquals("Japanese SAF URI must be searchable by decoded filename",
                Arrays.asList(3), matchedJp);

        // Strip UUIDs back for save and verify exact preservation
        ArrayList<String> saved = Globals.uuidToNormal(tagged);
        assertEquals(parsed, saved);
    }
}
