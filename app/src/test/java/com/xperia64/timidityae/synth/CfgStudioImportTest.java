package com.xperia64.timidityae.synth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.xperia64.timidityae.synth.CfgStudio.CfgDoc;
import com.xperia64.timidityae.synth.CfgStudio.CfgFontResolver;
import com.xperia64.timidityae.synth.CfgStudio.CfgTextSource;
import com.xperia64.timidityae.synth.CfgStudio.Preset;
import com.xperia64.timidityae.synth.CfgStudio.Row;
import com.xperia64.timidityae.synth.CfgStudio.SoundFont;
import com.xperia64.timidityae.synth.CfgStudio.Zone;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public class CfgStudioImportTest {

    private static SoundFont fakeFont(String displayName, String sourceKey, int bank, int prog, String presetName) {
        TreeMap<Integer, Preset> presets = new TreeMap<>();
        presets.put(bank * 128 + prog, new Preset(bank, prog, presetName,
                Collections.singletonList(new Zone(24, 108, 0, 127))));
        return new SoundFont(null, presets, displayName, sourceKey);
    }

    private static SoundFont fakeMultiPresetFont(String displayName, String sourceKey) {
        TreeMap<Integer, Preset> presets = new TreeMap<>();
        presets.put(0, new Preset(0, 0, "Base Piano", Collections.singletonList(new Zone(21, 108, 0, 127))));
        presets.put(1, new Preset(0, 1, "Base Bright", Collections.singletonList(new Zone(21, 108, 0, 127))));
        presets.put(128 * 128, new Preset(128, 0, "Base Kit",
                Arrays.asList(new Zone(36, 36, 0, 127), new Zone(38, 38, 0, 127))));
        return new SoundFont(null, presets, displayName, sourceKey);
    }

    @Test
    public void importCfgResolvesMultiSf2SubfoldersDrumsOptionsAndLastWins() throws Exception {
        final Map<String, SoundFont> fonts = new HashMap<>();
        fonts.put("Newest Created/01. St. Piano 1.sf2",
                fakeFont("Newest Created/01. St. Piano 1.sf2", "uri://piano1", 0, 1, "St.Piano 1"));
        fonts.put("17.02 Soft60'Organ.sf2",
                fakeFont("17.02 Soft60'Organ.sf2", "uri://organ", 0, 0, "Soft60'Organ"));
        fonts.put("02. St. Piano 2.sf2",
                fakeFont("02. St. Piano 2.sf2", "uri://piano2", 0, 0, "St.Piano 2"));
        fonts.put("Newest Created/St.Power.sf2",
                fakeFont("Newest Created/St.Power.sf2", "uri://stpower", 0, 0, "St.Power"));

        String cfg = ""
                + "# comment line\n"
                + "bank 0\n"
                + "  0 %font \"02. St. Piano 2.sf2\" 0 0  # shadowed\n"
                + "  0 %font \"Newest Created/01. St. Piano 1.sf2\" 0 1 pan=64 amp=85  # GM 0 Piano\n"
                + "  1 %font \"02. St. Piano 2.sf2\" 0 0 amp=0  # Muted\n"
                + "bank 2\n"
                + " 16 %font \"17.02 Soft60'Organ.sf2\" 0 0  # Apostrophe font\n"
                + "drumset 0\n"
                + " 36 %font \"Newest Created/St.Power.sf2\" 0 0 36\n"
                + " 38 %font \"Newest Created/St.Power.sf2\" 0 0 38 amp=110\n";

        CfgDoc doc = CfgDoc.importCfg(cfg, "uri://root.cfg", "uri://root.cfg", new CfgFontResolver() {
            @Override
            public SoundFont openFont(String ref, List<String> activeDirs, String currentCfgDir) throws IOException {
                SoundFont sf = fonts.get(ref);
                if (sf == null) throw new IOException("missing " + ref);
                return sf;
            }
            @Override
            public CfgTextSource openSourceCfg(String ref, List<String> activeDirs, String currentCfgDir) {
                return null;
            }
        });

        assertEquals(5, doc.rows.size());
        Row r0 = doc.rows.get(0);
        assertFalse(r0.drum);
        assertEquals(0, r0.bank);
        assertEquals(0, r0.number);
        assertEquals("uri://piano1", r0.font.sourceKey);
        assertEquals(Integer.valueOf(85), r0.original);
        assertEquals("pan=64", r0.options);
        assertEquals("GM 0 Piano", r0.label);

        Row r1 = doc.rows.get(1);
        assertEquals(Integer.valueOf(0), r1.original);
        assertEquals(Integer.valueOf(0), r1.finalAmp());

        Row rOrgan = doc.rows.get(2);
        assertEquals(2, rOrgan.bank);
        assertEquals(16, rOrgan.number);
        assertEquals("17.02 Soft60'Organ.sf2", rOrgan.font.displayName);

        Row d36 = doc.rows.get(3);
        assertTrue(d36.drum);
        assertEquals(0, d36.bank);
        assertEquals(36, d36.number);
        assertEquals(Integer.valueOf(36), d36.sourceKey);
        assertNull(d36.original);

        Row d38 = doc.rows.get(4);
        assertTrue(d38.drum);
        assertEquals(38, d38.number);
        assertEquals(Integer.valueOf(110), d38.original);

        String saved = new String(doc.saveCfg(null), StandardCharsets.UTF_8);
        assertTrue(saved.contains("%font \"Newest Created/01. St. Piano 1.sf2\" 0 1 pan=64 amp=85"));
        assertTrue(saved.contains("%font \"02. St. Piano 2.sf2\" 0 0 amp=0"));
        assertTrue(saved.contains("%font \"17.02 Soft60'Organ.sf2\" 0 0"));
        assertTrue(saved.contains("%font \"Newest Created/St.Power.sf2\" 0 0 36"));
        assertTrue(saved.contains("%font \"Newest Created/St.Power.sf2\" 0 0 38 amp=110"));
    }

    @Test
    public void importCfgFollowsSourceSoundfontAndCombinesWithBaseSf2() throws Exception {
        final SoundFont baseSf = fakeMultiPresetFont("BaseGM.sf2", "uri://base");
        final SoundFont leadSf = fakeFont("Lead.sf2", "uri://lead", 0, 0, "Lead");

        final String subCfg = "bank 0\n0 %font \"Lead.sf2\" 0 0  # Override Piano\n";
        final String mainCfg = "dir extra\nsoundfont \"BaseGM.sf2\"\nsource \"sub.cfg\"\nsource \"main.cfg\"\n";

        CfgDoc imported = CfgDoc.importCfg(mainCfg, "uri://main.cfg", "uri://main.cfg", new CfgFontResolver() {
            @Override
            public SoundFont openFont(String ref, List<String> activeDirs, String currentCfgDir) throws IOException {
                assertTrue(activeDirs.contains("extra"));
                if ("BaseGM.sf2".equals(ref)) return baseSf;
                if ("Lead.sf2".equals(ref)) return leadSf;
                throw new IOException("unexpected " + ref);
            }
            @Override
            public CfgTextSource openSourceCfg(String ref, List<String> activeDirs, String currentCfgDir) {
                if ("sub.cfg".equals(ref)) return new CfgTextSource(subCfg, "uri://sub.cfg", "uri://sub.cfg");
                if ("main.cfg".equals(ref)) return new CfgTextSource(mainCfg, "uri://main.cfg", "uri://main.cfg");
                return null;
            }
        });

        // BaseGM provides bank 0 prog 0, 1 + drumset 0 keys 36, 38; sub.cfg overrides bank 0 prog 0 with Lead.sf2.
        assertEquals(4, imported.rows.size());
        assertEquals("uri://lead", imported.rows.get(0).font.sourceKey);
        assertEquals("uri://base", imported.rows.get(1).font.sourceKey);

        // Combine base SF2 underneath an overlay CFG doc (last-wins).
        CfgDoc overlayOnly = CfgDoc.importCfg(subCfg, "uri://sub.cfg", "uri://sub.cfg", new CfgFontResolver() {
            @Override
            public SoundFont openFont(String ref, List<String> activeDirs, String currentCfgDir) {
                return leadSf;
            }
            @Override
            public CfgTextSource openSourceCfg(String ref, List<String> activeDirs, String currentCfgDir) {
                return null;
            }
        });
        CfgDoc combined = CfgDoc.combine(Arrays.asList(CfgDoc.fromFont(baseSf), overlayOnly));
        assertEquals(4, combined.rows.size());
        boolean sawLeadAt0 = false, sawBaseAt1 = false;
        for (Row r : combined.rows) {
            if (!r.drum && r.bank == 0 && r.number == 0) sawLeadAt0 = "uri://lead".equals(r.font.sourceKey);
            if (!r.drum && r.bank == 0 && r.number == 1) sawBaseAt1 = "uri://base".equals(r.font.sourceKey);
        }
        assertTrue(sawLeadAt0);
        assertTrue(sawBaseAt1);
    }

    @Test
    public void importCfgFailsClearlyWhenReferencedFontsMissing() {
        try {
            CfgDoc.importCfg("bank 0\n0 %font \"missing.sf2\" 0 0\n", "", "", new CfgFontResolver() {
                @Override
                public SoundFont openFont(String ref, List<String> activeDirs, String currentCfgDir) throws IOException {
                    throw new IOException("missing");
                }
                @Override
                public CfgTextSource openSourceCfg(String ref, List<String> activeDirs, String currentCfgDir) {
                    return null;
                }
            });
            fail("Expected IOException when no referenced fonts can be opened");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("missing.sf2"));
        }
    }

    @Test
    public void outputNameForSourceHandlesSf2AndCfgSafely() throws Exception {
        assertTrue(CfgStudio.isSupportedSourceName("Edirol_SD-90_Pack.cfg"));
        assertTrue(CfgStudio.isSupportedSourceName("Monalisa.SF2"));
        assertFalse(CfgStudio.isSupportedSourceName("Monalisa.sf3"));

        assertEquals("Edirol_SD-90_Pack_SC88Pro.cfg",
                CfgStudio.outputNameForSource("Edirol_SD-90_Pack.cfg"));
        assertEquals("Edirol_SD-90_Pack_SC88Pro_tuned.cfg",
                CfgStudio.outputNameForSource("Edirol_SD-90_Pack_SC88Pro.cfg"));
        assertEquals("Edirol_SD-90_Pack_SC88Pro_2sources.cfg",
                CfgStudio.outputNameForSource("Edirol_SD-90_Pack.cfg", 2));
        assertEquals("Monalisa_SC88Pro.cfg",
                CfgStudio.outputNameForSource("Monalisa.sf2"));
        assertEquals("Monalisa_SC88Pro_2fonts.cfg",
                CfgStudio.outputNameForSource("Monalisa.sf2", 2));

        for (String bad : new String[]{"../x.cfg", "a$b.cfg", "#x.cfg", ".cfg", "foo.sf3"}) {
            try {
                CfgStudio.outputNameForSource(bad);
                fail("Should reject unsafe name: " + bad);
            } catch (IOException expected) {
            }
        }
    }

    @Test
    public void decodeCfgBytesHandlesUtf8BomAndShiftJis() {
        byte[] bom = new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF, 'b', 'a', 'n', 'k', ' ', '0'};
        assertEquals("bank 0", CfgStudio.decodeCfgBytes(bom));

        byte[] sjis = "# 日本語コメント\nbank 0\n".getBytes(Charset.forName("MS932"));
        assertEquals("# 日本語コメント\nbank 0\n", CfgStudio.decodeCfgBytes(sjis));
    }

    @Test
    public void openSoundFontViaFileChannelMatchesFileOpen() throws Exception {
        File timGm = new File("src/main/assets/TimGM6mb.sf2");
        if (!timGm.isFile()) timGm = new File("app/src/main/assets/TimGM6mb.sf2");
        assertTrue("TimGM6mb.sf2 asset missing", timGm.isFile());

        SoundFont byFile = SoundFont.open(timGm, "TimGM6mb.sf2");
        SoundFont byChan;
        try (RandomAccessFile raf = new RandomAccessFile(timGm, "r")) {
            byChan = SoundFont.open(raf.getChannel(), null, "TimGM6mb.sf2", "content://test/TimGM6mb.sf2");
            assertEquals(SoundFont.nonzeroEndAddress(timGm), SoundFont.nonzeroEndAddress(raf.getChannel()));
        }
        assertNotNull(byChan);
        assertEquals(byFile.presets.size(), byChan.presets.size());
        assertEquals("content://test/TimGM6mb.sf2", byChan.sourceKey);
        assertNull(byChan.file);
    }
}
