package com.xperia64.timidityae.util;

import com.xperia64.timidityae.gui.dialogs.QuickSoundfontPickerDialog;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class SongMixPresetStoreTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void contentKeySeparatesSameFilenameAndMatchesMovedCopy() throws Exception {
        File dirA = temp.newFolder("folderA");
        File dirB = temp.newFolder("folderB");
        File dirC = temp.newFolder("folderC");

        File songA = new File(dirA, "song.mid");
        File songB = new File(dirB, "song.mid");
        File songACopy = new File(dirC, "renamed.mid");

        writeBytes(songA, "MThd\u0000\u0000\u0000\u0006track-alpha-001");
        writeBytes(songB, "MThd\u0000\u0000\u0000\u0006track-beta-9999");
        writeBytes(songACopy, "MThd\u0000\u0000\u0000\u0006track-alpha-001");

        String keyA = SongMixPresetStore.computeContentSongKey(songA);
        String keyB = SongMixPresetStore.computeContentSongKey(songB);
        String keyCopy = SongMixPresetStore.computeContentSongKey(songACopy);

        assertNotNull(keyA);
        assertNotNull(keyB);
        assertNotEquals("Different songs with identical filename must not collide", keyA, keyB);
        assertEquals("Same MIDI bytes opened from another path must match", keyA, keyCopy);
    }

    @Test
    public void roundTripSaveLoadExternalSf2CfgAndGmAndVolume() throws Exception {
        File storeDir = temp.newFolder("presets");
        String songKey = "mid:abcdef0123456789:4096";

        SongMixPresetStore.ExternalInstrumentSpec extSf2 = new SongMixPresetStore.ExternalInstrumentSpec(
                "sf2|content://com.example/FluidR3.sf2|0|4",
                "content://com.example/FluidR3.sf2",
                "FluidR3_GM.sf2",
                "FluidR3_GM",
                "Electric Piano 1",
                "Electric Piano 1 [FluidR3_GM]",
                false, false, 0, 4, -1, -1, -1, -1, 0, null, 0, 4);

        SongMixPresetStore.ExternalInstrumentSpec extCfg = new SongMixPresetStore.ExternalInstrumentSpec(
                "cfg|content://com.example/S23.cfg|d|0",
                "content://com.example/S23.cfg",
                "S23_SC88Pro.cfg",
                "S23_SC88Pro",
                "Drumset #000 (47 keys)",
                "Drumset #000 (47 keys) [S23_SC88Pro]",
                true, true, 128, 0, -1, 110, 64, -1, 3, null, 0, 0);

        Map<Integer, SongMixPresetStore.ChannelOverride> map = new LinkedHashMap<>();
        map.put(0, new SongMixPresetStore.ChannelOverride(0, SongMixPresetStore.InstrumentMode.EXTERNAL_SF2, 4, extSf2, 108));
        map.put(2, new SongMixPresetStore.ChannelOverride(2, SongMixPresetStore.InstrumentMode.GM_PROGRAM, 33, null, -1));
        map.put(9, new SongMixPresetStore.ChannelOverride(9, SongMixPresetStore.InstrumentMode.EXTERNAL_CFG_DRUMSET, 0, extCfg, 120));
        map.put(15, new SongMixPresetStore.ChannelOverride(15, SongMixPresetStore.InstrumentMode.NONE, -1, null, 64));

        SongMixPresetStore.SongMixPreset preset = new SongMixPresetStore.SongMixPreset(
                1, songKey, "Test 曲.mid", 1796627339000L, map);

        assertTrue(SongMixPresetStore.saveToDir(storeDir, preset));
        SongMixPresetStore.SongMixPreset loaded = SongMixPresetStore.loadFromDir(storeDir, songKey);
        assertNotNull(loaded);
        assertEquals(songKey, loaded.songKey);
        assertEquals("Test 曲.mid", loaded.displayName);
        assertEquals(4, loaded.channels.size());

        SongMixPresetStore.ChannelOverride ch0 = loaded.getChannel(0);
        assertEquals(SongMixPresetStore.InstrumentMode.EXTERNAL_SF2, ch0.instMode);
        assertEquals(108, ch0.volume);
        assertNotNull(ch0.external);
        assertEquals("content://com.example/FluidR3.sf2", ch0.external.sourceRef);
        assertEquals("Electric Piano 1 [FluidR3_GM]", ch0.external.displayLabel);

        SongMixPresetStore.ChannelOverride ch2 = loaded.getChannel(2);
        assertEquals(SongMixPresetStore.InstrumentMode.GM_PROGRAM, ch2.instMode);
        assertEquals(33, ch2.program);
        assertEquals(-1, ch2.volume);

        SongMixPresetStore.ChannelOverride ch9 = loaded.getChannel(9);
        assertEquals(SongMixPresetStore.InstrumentMode.EXTERNAL_CFG_DRUMSET, ch9.instMode);
        assertNotNull(ch9.external);
        assertTrue(ch9.external.isCfg);
        assertTrue(ch9.external.isDrum);
        assertEquals(3, ch9.external.cfgEntryKind);
        assertEquals(110, ch9.external.amp);

        SongMixPresetStore.ChannelOverride ch15 = loaded.getChannel(15);
        assertEquals(SongMixPresetStore.InstrumentMode.NONE, ch15.instMode);
        assertEquals(64, ch15.volume);
    }

    @Test
    public void emptyPresetDeletesFileAndDeleteAllClearsDirectory() throws Exception {
        File storeDir = temp.newFolder("presets2");
        String key1 = "mid:1111:100";
        String key2 = "mid:2222:200";

        Map<Integer, SongMixPresetStore.ChannelOverride> chs = new LinkedHashMap<>();
        chs.put(1, new SongMixPresetStore.ChannelOverride(1, SongMixPresetStore.InstrumentMode.GM_PROGRAM, 24, null, -1));

        assertTrue(SongMixPresetStore.saveToDir(storeDir, new SongMixPresetStore.SongMixPreset(1, key1, "a.mid", 10L, chs)));
        assertTrue(SongMixPresetStore.saveToDir(storeDir, new SongMixPresetStore.SongMixPreset(1, key2, "b.mid", 20L, chs)));
        assertEquals(2, SongMixPresetStore.listAllInDir(storeDir).size());

        // Saving an empty preset for key1 removes its stored file
        assertTrue(SongMixPresetStore.saveToDir(storeDir, new SongMixPresetStore.SongMixPreset(1, key1, "a.mid", 30L, new LinkedHashMap<>())));
        assertNull(SongMixPresetStore.loadFromDir(storeDir, key1));
        assertEquals(1, SongMixPresetStore.listAllInDir(storeDir).size());

        // deleteAll removes remaining presets
        assertEquals(1, SongMixPresetStore.deleteAllInDir(storeDir));
        assertTrue(SongMixPresetStore.listAllInDir(storeDir).isEmpty());
    }

    @Test
    public void corruptFileReturnsNullSafely() throws Exception {
        File storeDir = temp.newFolder("presets3");
        String key = "mid:corrupt:50";
        Map<Integer, SongMixPresetStore.ChannelOverride> chs = new LinkedHashMap<>();
        chs.put(0, new SongMixPresetStore.ChannelOverride(0, SongMixPresetStore.InstrumentMode.GM_PROGRAM, 5, null, -1));
        assertTrue(SongMixPresetStore.saveToDir(storeDir, new SongMixPresetStore.SongMixPreset(1, key, "x.mid", 1L, chs)));

        File[] files = storeDir.listFiles();
        assertNotNull(files);
        assertEquals(1, files.length);
        writeBytes(files[0], "schemaVersion=999\ngarbage=true\n");

        assertNull(SongMixPresetStore.loadFromDir(storeDir, key));
    }

    @Test
    public void quickSoundfontPickerPreservesDisabledEntriesAndActivatesChoice() {
        List<String> existing = Arrays.asList(
                "content://sf/A.sf2",
                "#content://sf/B.cfg",
                "content://sf/C.sf2"
        );
        ArrayList<String> next = QuickSoundfontPickerDialog.buildSingleActiveList(existing, "content://sf/B.cfg");
        assertEquals(3, next.size());
        assertEquals("#content://sf/A.sf2", next.get(0));
        assertEquals("content://sf/B.cfg", next.get(1));
        assertEquals("#content://sf/C.sf2", next.get(2));

        // Selecting a brand-new discovered source appends it at the end so existing order stays intact
        ArrayList<String> added = QuickSoundfontPickerDialog.buildSingleActiveList(next, "content://sf/New.cfg");
        assertEquals(4, added.size());
        assertEquals("#content://sf/A.sf2", added.get(0));
        assertEquals("#content://sf/B.cfg", added.get(1));
        assertEquals("#content://sf/C.sf2", added.get(2));
        assertEquals("content://sf/New.cfg", added.get(3));
        assertFalse(added.get(3).startsWith("#"));
    }

    @Test
    public void cfgSinglePatchAndFallbackCandidateKeyRewriteWork() throws Exception {
        File storeDir = temp.newFolder("presets4");
        String key = "mid:cfgpatch:777";
        SongMixPresetStore.ExternalInstrumentSpec extSingle = new SongMixPresetStore.ExternalInstrumentSpec(
                "cfg|content://old/SC88.cfg|m|0|0|banks/grand.sf2|0|0",
                "content://old/SC88.cfg",
                "SC88.cfg",
                "SC88",
                "grand (B0:0)",
                "grand (B0:0) [SC88]",
                true, false, 0, 0, -1, 105, 64, 60, 1, "banks/grand.sf2", 0, 0);

        Map<Integer, SongMixPresetStore.ChannelOverride> map = new LinkedHashMap<>();
        map.put(0, new SongMixPresetStore.ChannelOverride(
                0, SongMixPresetStore.InstrumentMode.EXTERNAL_CFG_SINGLE, 0, extSingle, 99));

        assertTrue(SongMixPresetStore.saveToDir(storeDir,
                new SongMixPresetStore.SongMixPreset(1, key, "cfg-test.mid", 500L, map)));
        SongMixPresetStore.SongMixPreset loaded = SongMixPresetStore.loadFromDir(storeDir, key);
        assertNotNull(loaded);
        SongMixPresetStore.ChannelOverride ch0 = loaded.getChannel(0);
        assertNotNull(ch0);
        assertEquals(SongMixPresetStore.InstrumentMode.EXTERNAL_CFG_SINGLE, ch0.instMode);
        assertNotNull(ch0.external);
        assertEquals("banks/grand.sf2", ch0.external.cfgTargetFile);
        assertEquals(105, ch0.external.amp);
        assertEquals(64, ch0.external.pan);
        assertEquals(60, ch0.external.note);

        SoundfontCatalog.SwapCandidate relocated = ch0.external.toCandidate("content://new/SC88.cfg");
        assertEquals("content://new/SC88.cfg", relocated.sourceRef);
        assertTrue("Relocated candidate key should reference the new URI",
                relocated.key.contains("content://new/SC88.cfg"));
    }

    @Test
    public void partialChannelCorruptionPreservesValidChannels() throws Exception {
        File storeDir = temp.newFolder("presets5");
        String key = "mid:partial:123";
        Map<Integer, SongMixPresetStore.ChannelOverride> chs = new LinkedHashMap<>();
        chs.put(0, new SongMixPresetStore.ChannelOverride(0, SongMixPresetStore.InstrumentMode.GM_PROGRAM, 12, null, 90));
        assertTrue(SongMixPresetStore.saveToDir(storeDir, new SongMixPresetStore.SongMixPreset(1, key, "p.mid", 1L, chs)));

        File[] files = storeDir.listFiles();
        assertNotNull(files);
        assertEquals(1, files.length);
        // Write one valid channel (ch 0) and one corrupted external channel missing sourceRef (ch 1) with valid volume
        String mixed = "schemaVersion=1\n"
                + "songKey=" + key + "\n"
                + "displayName=p.mid\n"
                + "updatedAtMs=1\n"
                + "channels=0,1\n"
                + "ch.0.instMode=GM_PROGRAM\n"
                + "ch.0.program=12\n"
                + "ch.0.volume=90\n"
                + "ch.1.instMode=EXTERNAL_SF2\n"
                + "ch.1.volume=80\n";
        writeBytes(files[0], mixed);

        SongMixPresetStore.SongMixPreset loaded = SongMixPresetStore.loadFromDir(storeDir, key);
        assertNotNull(loaded);
        assertEquals(2, loaded.channels.size());
        assertEquals(SongMixPresetStore.InstrumentMode.GM_PROGRAM, loaded.getChannel(0).instMode);
        assertEquals(12, loaded.getChannel(0).program);
        // Channel 1 falls back to NONE for missing external ref while keeping valid volume override
        assertEquals(SongMixPresetStore.InstrumentMode.NONE, loaded.getChannel(1).instMode);
        assertEquals(80, loaded.getChannel(1).volume);
    }

    @Test
    public void matchesRuntimeHandlesNullAndClearedStateSafely() {
        SongMixPresetStore.markChannelInstUserCleared(0);
        SongMixPresetStore.markChannelUserCleared(1);
        SongMixPresetStore.markAllChannelsUserCleared();
        assertFalse(SongMixPresetStore.matchesRuntime(null));
    }

    @Test
    public void findFallbackSourceResolvesRenamedCfgAndRejectsAmbiguity() throws Exception {
        File dir = temp.newFolder("fallback_cfg");
        File other = new File(dir, "other.cfg");
        File renamed = new File(dir, "renamed.cfg");
        File twin = new File(dir, "twin.cfg");
        writeBytes(other, "bank 0\n1 %font \"piano.sf2\" 0 0\n");
        writeBytes(renamed, "bank 0\n0 %font \"piano.sf2\" 0 0\n");
        writeBytes(twin, "bank 0\n0 %font \"piano.sf2\" 0 0\n");

        SongMixPresetStore.ExternalInstrumentSpec ext = new SongMixPresetStore.ExternalInstrumentSpec(
                "cfg|content://old/old.cfg|m|0|0|piano.sf2|0|0",
                "content://old/old.cfg", "old.cfg", "old",
                "Piano", "Piano [old]", true, false,
                0, 0, -1, 100, 64, -1,
                SoundfontCatalog.KIND_SF2, "piano.sf2", 0, 0);

        List<SoundfontCatalog.SourceItem> sources = new ArrayList<>();
        sources.add(new SoundfontCatalog.SourceItem(
                other.getAbsolutePath(), "other.cfg", true, false, true, other.length()));
        sources.add(new SoundfontCatalog.SourceItem(
                renamed.getAbsolutePath(), "renamed.cfg", true, false, true, renamed.length()));

        SoundfontCatalog.SourceItem found = SongMixPresetStore.findFallbackSource(null, sources, ext);
        assertNotNull(found);
        assertEquals("renamed.cfg", found.displayName);

        sources.add(new SoundfontCatalog.SourceItem(
                twin.getAbsolutePath(), "twin.cfg", true, false, true, twin.length()));
        assertNull(SongMixPresetStore.findFallbackSource(null, sources, ext));
    }

    @Test
    public void findFallbackSourceRejectsAmbiguousSameNameSf2() {
        SongMixPresetStore.ExternalInstrumentSpec ext = new SongMixPresetStore.ExternalInstrumentSpec(
                "sf2|content://old/a.sf2|0|0", "content://old/a.sf2", "piano.sf2", "piano",
                "Piano", "Piano [piano]", false, false,
                0, 0, -1, -1, -1, -1, 0, null, 0, 0);
        List<SoundfontCatalog.SourceItem> sources = new ArrayList<>();
        sources.add(new SoundfontCatalog.SourceItem(
                "/storage/a/piano.sf2", "piano.sf2", false, false, true, 100));
        sources.add(new SoundfontCatalog.SourceItem(
                "/storage/b/piano.sf2", "piano.sf2", false, false, true, 100));
        assertNull(SongMixPresetStore.findFallbackSource(null, sources, ext));
    }

    @Test
    public void findFallbackSourcePicksClosestNameWhenCombinedCfgSharesPatch() throws Exception {
        File dir = temp.newFolder("fallback_sgm");
        File sgm = new File(dir, "SGM-V2.01_SC88Pro.cfg");
        File fourFonts = new File(dir, "SC88Pro_4fonts_StdDrums.cfg");
        writeBytes(sgm, "bank 0\n101 %font \"SGM-V2.01.sf2\" 0 101 amp=40\n");
        writeBytes(fourFonts, "bank 0\n101 %font \"SGM-V2.01.sf2\" 0 101 amp=30\n");

        SongMixPresetStore.ExternalInstrumentSpec ext = new SongMixPresetStore.ExternalInstrumentSpec(
                "cfg|/sdcard/TimidityAE/soundfont/SGM-V2.01_S23_SC88Pro.cfg|m|0|101|SGM-V2.01.sf2|0|101",
                "/sdcard/TimidityAE/soundfont/SGM-V2.01_S23_SC88Pro.cfg",
                "SGM-V2.01_S23_SC88Pro.cfg", "SGM-V2.01_S23_SC88Pro",
                "Goblin", "Goblin [SGM-V2.01_S23_SC88Pro]", true, false,
                0, 101, -1, 40, 64, -1,
                SoundfontCatalog.KIND_SF2, "SGM-V2.01.sf2", 0, 101);

        List<SoundfontCatalog.SourceItem> sources = new ArrayList<>();
        sources.add(new SoundfontCatalog.SourceItem(
                sgm.getAbsolutePath(), "SGM-V2.01_SC88Pro.cfg", true, false, true, sgm.length()));
        sources.add(new SoundfontCatalog.SourceItem(
                fourFonts.getAbsolutePath(), "SC88Pro_4fonts_StdDrums.cfg", true, false, true, fourFonts.length()));

        SoundfontCatalog.SourceItem found = SongMixPresetStore.findFallbackSource(null, sources, ext);
        assertNotNull(found);
        assertEquals("SGM-V2.01_SC88Pro.cfg", found.displayName);
    }

    @Test
    public void relocatedCandidateUpdatesDisplayNameForRenamedCfg() {
        SongMixPresetStore.ExternalInstrumentSpec ext = new SongMixPresetStore.ExternalInstrumentSpec(
                "cfg|content://old/old.cfg|m|0|0|piano.sf2|0|0",
                "content://old/old.cfg", "old.cfg", "old",
                "Piano", "Piano [old]", true, false,
                0, 0, -1, 100, 64, -1,
                SoundfontCatalog.KIND_SF2, "piano.sf2", 0, 0);
        SoundfontCatalog.SwapCandidate relocated =
                ext.toCandidate("content://new/renamed.cfg", "renamed.cfg");
        assertEquals("content://new/renamed.cfg", relocated.sourceRef);
        assertEquals("renamed.cfg", relocated.sourceName);
        assertEquals("renamed", relocated.shortSource);
        assertTrue(relocated.key.contains("content://new/renamed.cfg"));
        assertEquals("Piano [renamed]",
                SongMixPresetStore.ExternalInstrumentSpec.fromCandidate(relocated).displayLabel);
    }

    @Test
    public void toCandidateReplacesOnlyFirstSourceRefOccurrenceAndRebuildsDisplayLabel() {
        SongMixPresetStore.ExternalInstrumentSpec ext = new SongMixPresetStore.ExternalInstrumentSpec(
                "cfg|shared.sf2|m|0|0|shared.sf2|0|0",
                "shared.sf2", "shared.sf2", "shared",
                "Piano", "Piano [shared]", true, false,
                0, 0, -1, 100, 64, -1,
                SoundfontCatalog.KIND_SF2, "shared.sf2", 0, 0);
        SoundfontCatalog.SwapCandidate relocated =
                ext.toCandidate("moved/new_pack.sf2", "new_pack.sf2");
        assertEquals("cfg|moved/new_pack.sf2|m|0|0|shared.sf2|0|0", relocated.key);
        assertEquals("new_pack", relocated.shortSource);
        assertEquals("Piano [new_pack]", relocated.meterDisplayLabel());
        assertEquals("Piano [new_pack]",
                SongMixPresetStore.ExternalInstrumentSpec.fromCandidate(relocated).displayLabel);
    }

    @Test
    public void relocatedFallbackMatchesSavedPresetAndMigratesCleanly() {
        SongMixPresetStore.ExternalInstrumentSpec oldExt = new SongMixPresetStore.ExternalInstrumentSpec(
                "cfg|/sdcard/TimidityAE/soundfont/SGM-V2.01_S23_SC88Pro.cfg|m|0|101|SGM-V2.01.sf2|0|101",
                "/sdcard/TimidityAE/soundfont/SGM-V2.01_S23_SC88Pro.cfg",
                "SGM-V2.01_S23_SC88Pro.cfg", "SGM-V2.01_S23_SC88Pro",
                "Goblin", "Goblin [SGM-V2.01_S23_SC88Pro]", true, false,
                0, 101, -1, 40, 64, -1,
                SoundfontCatalog.KIND_SF2, "SGM-V2.01.sf2", 0, 101);
        SoundfontCatalog.SwapCandidate relocatedCand = oldExt.toCandidate(
                "/sdcard/TimidityAE/soundfont/SGM-V2.01_SC88Pro.cfg", "SGM-V2.01_SC88Pro.cfg");
        SongMixPresetStore.ExternalInstrumentSpec newExt =
                SongMixPresetStore.ExternalInstrumentSpec.fromCandidate(relocatedCand);

        SongMixPresetStore.ChannelOverride savedOv = new SongMixPresetStore.ChannelOverride(
                2, SongMixPresetStore.InstrumentMode.EXTERNAL_CFG_SINGLE, 101, oldExt, 96);
        SongMixPresetStore.ChannelOverride runtimeOv = new SongMixPresetStore.ChannelOverride(
                2, SongMixPresetStore.InstrumentMode.EXTERNAL_CFG_SINGLE, 101, newExt, 96);
        SongMixPresetStore.ChannelOverride editedVolOv = new SongMixPresetStore.ChannelOverride(
                2, SongMixPresetStore.InstrumentMode.EXTERNAL_CFG_SINGLE, 101, newExt, 110);

        // Without relocation awareness they differ; with relocation metadata they match
        assertFalse(runtimeOv.sameOverride(savedOv));
        assertTrue(SongMixPresetStore.matchesOverrideWithRelocation(runtimeOv, savedOv, newExt));
        // Actual user edit (volume change) still detects unsaved diff
        assertFalse(SongMixPresetStore.matchesOverrideWithRelocation(editedVolOv, savedOv, newExt));

        Map<Integer, SongMixPresetStore.ChannelOverride> chs = new LinkedHashMap<>();
        chs.put(2, savedOv);
        SongMixPresetStore.SongMixPreset oldPreset = new SongMixPresetStore.SongMixPreset(
                1, "mid:testreloc:100", "kj_v1-11.mid", 12345L, chs);
        Map<Integer, SongMixPresetStore.ExternalInstrumentSpec> relMap = new LinkedHashMap<>();
        relMap.put(2, newExt);

        SongMixPresetStore.SongMixPreset migrated =
                SongMixPresetStore.migrateRelocatedChannels(oldPreset, relMap);
        assertNotEquals(oldPreset, migrated);
        assertEquals(12345L, migrated.updatedAtMs);
        assertTrue(runtimeOv.sameOverride(migrated.getChannel(2)));
    }

    private static void writeBytes(File f, String content) throws Exception {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }
}
