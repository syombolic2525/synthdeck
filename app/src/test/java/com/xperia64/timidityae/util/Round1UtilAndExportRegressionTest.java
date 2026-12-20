package com.xperia64.timidityae.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Round 1 TDD regression tests for storage, serializer, WAV export, playlist entry,
 * and SoundFont lookup bugs.
 */
public class Round1UtilAndExportRegressionTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void parseAutoCfgLine_preservesCommentedSoundfontAndSource() {
        List<String> out = new ArrayList<>();
        SettingsStorage.parseAutoCfgLine("#soundfont \"/sf/piano.sf2\"", out);
        SettingsStorage.parseAutoCfgLine("#source \"/sf/custom.cfg\"", out);
        SettingsStorage.parseAutoCfgLine("soundfont \"/sf/active.sf2\"", out);
        SettingsStorage.parseAutoCfgLine("# just a comment", out);
        assertEquals(Arrays.asList("#/sf/piano.sf2", "#/sf/custom.cfg", "/sf/active.sf2"), out);
    }

    @Test
    public void objectSerializer_roundTripsNullElementsInV2() throws Exception {
        ArrayList<String> withLeadingNull = new ArrayList<>(Arrays.asList(null, "alpha", ""));
        String encoded = ObjectSerializer.serialize(withLeadingNull);
        assertTrue("Expected v2 encoding even with leading null, got: " + encoded,
                encoded.startsWith("v2:"));
        @SuppressWarnings("unchecked")
        ArrayList<String> decoded = (ArrayList<String>) ObjectSerializer.deserialize(encoded);
        assertEquals(Arrays.asList("", "alpha", ""), decoded);

        ArrayList<Integer> intWithLeadingNull = new ArrayList<>(Arrays.asList(null, 7, null));
        String encodedInt = ObjectSerializer.serialize(intWithLeadingNull);
        assertTrue("Expected v2:N encoding, got: " + encodedInt, encodedInt.startsWith("v2:N|"));
        @SuppressWarnings("unchecked")
        ArrayList<Integer> decodedInt = (ArrayList<Integer>) ObjectSerializer.deserialize(encodedInt);
        assertEquals(intWithLeadingNull, decodedInt);
    }

    @Test
    public void wavWriter_failedZeroByteExportDoesNotTruncateExistingTarget() throws Exception {
        File target = tmp.newFile("existing.wav");
        byte[] sentinel = "EXISTING_GOOD_WAV_DATA".getBytes(StandardCharsets.US_ASCII);
        try (FileOutputStream fos = new FileOutputStream(target)) {
            fos.write(sentinel);
        }

        WavWriter writer = new WavWriter();
        assertTrue(writer.setupOutputFile(target.getAbsolutePath(), false, 44100));
        // Finish without writing any PCM bytes -> failed export must preserve existing file
        writer.finishOutput();
        assertTrue(writer.hasFailed());
        byte[] after = Files.readAllBytes(target.toPath());
        assertEquals("EXISTING_GOOD_WAV_DATA", new String(after, StandardCharsets.US_ASCII));
    }

    @Test
    public void globals_isStoredPlaylistEntryAcceptsLegacyUuidSuffix() {
        assertTrue(Globals.isStoredPlaylistEntry("/music/song.mid*00000001"));
        assertTrue(Globals.isStoredPlaylistEntry("  /music/song.mid*0000abcd  "));
        assertFalse(Globals.isStoredPlaylistEntry("/music/notes.txt*00000001"));
    }

    @Test
    public void soundfontVault_findEntryRejectsAmbiguousBasenameAndSuffix() {
        List<SoundfontVault.Entry> lib = Arrays.asList(
                new SoundfontVault.Entry("content://sf/1", "packA/sub/piano.sf2", "piano.sf2", 100),
                new SoundfontVault.Entry("content://sf/2", "packB/sub/piano.sf2", "piano.sf2", 100)
        );
        assertNull("Ambiguous basename must not silently pick first match",
                SoundfontVault.findEntry(lib, "", Collections.emptyList(), "piano.sf2"));
        assertNull("Ambiguous suffix must not silently pick first match",
                SoundfontVault.findEntry(lib, "", Collections.emptyList(), "C:\\old\\sub\\piano.sf2"));

        // Unambiguous relative match still works
        SoundfontVault.Entry exact = SoundfontVault.findEntry(lib, "packB", Collections.emptyList(), "sub/piano.sf2");
        assertNotNull(exact);
        assertEquals("content://sf/2", exact.uri);
    }
}
