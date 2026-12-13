package com.xperia64.timidityae.util;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class SafPathResolverTest {

    @Test
    public void parseExternalPath_normalizesPrimaryAliases() {
        SafPathResolver.VolumePath p1 = SafPathResolver.parseExternalPath("/sdcard/TimidityAE/MIDI/n_mizu.mid");
        assertNotNull(p1);
        assertEquals("primary", p1.volumeId);
        assertEquals("TimidityAE/MIDI/n_mizu.mid", p1.relativePath);

        SafPathResolver.VolumePath p2 = SafPathResolver.parseExternalPath("/storage/emulated/0/Music/曲名.mid");
        assertNotNull(p2);
        assertEquals("primary", p2.volumeId);
        assertEquals("Music/曲名.mid", p2.relativePath);

        SafPathResolver.VolumePath p3 = SafPathResolver.parseExternalPath("/storage/self/primary/MIDI/");
        assertNotNull(p3);
        assertEquals("primary", p3.volumeId);
        assertEquals("MIDI", p3.relativePath);

        SafPathResolver.VolumePath p4 = SafPathResolver.parseExternalPath("/mnt/sdcard");
        assertNotNull(p4);
        assertEquals("primary", p4.volumeId);
        assertEquals("", p4.relativePath);
    }

    @Test
    public void parseExternalPath_handlesExternalSdVolumeAndRejectsPrivatePaths() {
        SafPathResolver.VolumePath sd = SafPathResolver.parseExternalPath("/storage/1234-ABCD/MIDI/test.mid");
        assertNotNull(sd);
        assertEquals("1234-ABCD", sd.volumeId);
        assertEquals("MIDI/test.mid", sd.relativePath);

        assertNull(SafPathResolver.parseExternalPath("/data/user/0/app.synthdeck.player/cache/song.mid"));
        assertNull(SafPathResolver.parseExternalPath("content://com.android.externalstorage.documents/document/primary%3Atest.mid"));
        assertNull(SafPathResolver.parseExternalPath("/storage/emulated"));
        assertNull(SafPathResolver.parseExternalPath(""));
        assertNull(SafPathResolver.parseExternalPath(null));
    }

    @Test
    public void findBestTreeMatch_prefersDeepestCoveringTreeAndRespectsSegmentBoundaries() {
        List<SafPathResolver.TreeScope> scopes = Arrays.asList(
                SafPathResolver.parseTreeDocId("content://tree/root", "primary:"),
                SafPathResolver.parseTreeDocId("content://tree/timidity", "primary:TimidityAE"),
                SafPathResolver.parseTreeDocId("content://tree/midi", "primary:TimidityAE/MIDI"),
                SafPathResolver.parseTreeDocId("content://tree/sd", "1234-ABCD:Songs")
        );

        SafPathResolver.VolumePath target = SafPathResolver.parseExternalPath("/sdcard/TimidityAE/MIDI/sub/n_mizu.mid");
        SafPathResolver.Match match = SafPathResolver.findBestTreeMatch(target, scopes);
        assertNotNull(match);
        assertEquals("content://tree/midi", match.treeUriString);
        assertEquals("primary:TimidityAE/MIDI/sub/n_mizu.mid", match.documentId);

        // Segment boundary: primary:TimidityAE/MIDI must NOT match primary:TimidityAE/MIDI2/foo.mid
        SafPathResolver.VolumePath sibling = SafPathResolver.parseExternalPath("/sdcard/TimidityAE/MIDI2/foo.mid");
        SafPathResolver.Match siblingMatch = SafPathResolver.findBestTreeMatch(sibling, scopes);
        assertNotNull(siblingMatch);
        assertEquals("content://tree/timidity", siblingMatch.treeUriString);
        assertEquals("primary:TimidityAE/MIDI2/foo.mid", siblingMatch.documentId);

        // External SD volume match
        SafPathResolver.VolumePath sdTarget = SafPathResolver.parseExternalPath("/storage/1234-abcd/songs/track.mid");
        SafPathResolver.Match sdMatch = SafPathResolver.findBestTreeMatch(sdTarget, scopes);
        assertNotNull(sdMatch);
        assertEquals("content://tree/sd", sdMatch.treeUriString);
        assertEquals("1234-ABCD:songs/track.mid", sdMatch.documentId);

        // Non-covered path returns null
        List<SafPathResolver.TreeScope> narrowOnly = Collections.singletonList(
                SafPathResolver.parseTreeDocId("content://tree/midi", "primary:TimidityAE/MIDI")
        );
        assertNull(SafPathResolver.findBestTreeMatch(
                SafPathResolver.parseExternalPath("/sdcard/TimidityAE/MIDI2/foo.mid"), narrowOnly));
    }

    @Test
    public void requiresSafForExternalStorage_enforcesApi30ScopedStoragePolicy() {
        assertFalse(SafPathResolver.requiresSafForExternalStorage(29, false));
        assertTrue(SafPathResolver.requiresSafForExternalStorage(30, false));
        assertTrue(SafPathResolver.requiresSafForExternalStorage(36, false));
        assertFalse(SafPathResolver.requiresSafForExternalStorage(30, true));
        assertFalse(SafPathResolver.requiresSafForExternalStorage(36, true));
    }

    @Test
    public void globals_getFileExtension_ignoresDotsInParentDirectories() {
        assertNull(Globals.getFileExtension("/sdcard/dir.v1/noext"));
        assertEquals(".mid", Globals.getFileExtension("/sdcard/dir.v1/song.MID"));
        assertEquals(".sf2", Globals.getFileExtension("TimGM6mb.sf2"));
    }

    @Test
    public void globals_uuidToNormal_stripsOnlyHexUuidSuffix() {
        ArrayList<String> input = new ArrayList<>(Arrays.asList(
                "/sdcard/MIDI/star*song.mid*00000001",
                "/sdcard/MIDI/plain*name.mid",
                "/sdcard/MIDI/normal.mid*deadbeef"
        ));
        ArrayList<String> out = Globals.uuidToNormal(input);
        assertEquals("/sdcard/MIDI/star*song.mid", out.get(0));
        assertEquals("/sdcard/MIDI/plain*name.mid", out.get(1));
        assertEquals("/sdcard/MIDI/normal.mid", out.get(2));
    }
}
