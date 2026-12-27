package com.xperia64.timidityae.synth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.xperia64.timidityae.synth.CfgStudio.CfgDoc;
import com.xperia64.timidityae.synth.CfgStudio.Preset;
import com.xperia64.timidityae.synth.CfgStudio.Row;
import com.xperia64.timidityae.synth.CfgStudio.SoundFont;
import com.xperia64.timidityae.synth.CfgStudio.Table;
import com.xperia64.timidityae.synth.CfgStudio.Zone;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class CfgStudioTest {
    @Test public void missingDefaultConfigWarningIsIgnoredButRealErrorsRemain() {
        String output = "/data/local/tmp/timidity.cfg: No such file or directory\n"
                + "Playing mix.mid\nMIDI file: mix.mid\n";
        assertEquals("Playing mix.mid\nMIDI file: mix.mid",
                CfgRenderSession.stripDefaultConfigWarning(output));
        String real = "/data/local/tmp/timidity.cfg: No such file or directory\n"
                + "Can't open /tmp/missing.sf2\n";
        assertTrue(CfgRenderSession.stripDefaultConfigWarning(real)
                .contains("Can't open /tmp/missing.sf2"));
    }

    @Test public void volumeTableZipFindsVol8pCsv() throws Exception {
        StringBuilder csv = new StringBuilder();
        for (int program = 0; program < 128; program++) {
            csv.append("0,").append(program).append(",").append(1.0 + program / 128.0).append('\n');
        }
        csv.append("1,5,0.5\n");
        ByteArrayOutputStream zipBytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(zipBytes)) {
            zip.putNextEntry(new ZipEntry("README.txt"));
            zip.write("ignored".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("vol8p.csv"));
            zip.write(csv.toString().getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        byte[] imported = CfgStudio.importTable(new ByteArrayInputStream(zipBytes.toByteArray()));
        Table table = Table.parse(imported);
        assertTrue(table.has(0, 0));
        assertTrue(table.has(1, 5));
        assertEquals(0.5, table.inverse(1, 5), 0.0);
    }

    @Test public void outputNamesAreSafeAndPredictable() throws Exception {
        assertEquals("YFMX3_SC88Pro.cfg", CfgStudio.outputName("YFMX3.sf2"));
        assertEquals("SGM-V2.01_SC88Pro_4fonts.cfg",
                CfgStudio.outputName("SGM-V2.01.sf2", 4));
        assertFalse(CfgStudio.outputName("Bank.SF2").isEmpty());
        for (String bad : new String[]{"../bad.sf2", "bad$.sf2", ".sf2", "bad.sf2.cfg"}) {
            try {
                CfgStudio.outputName(bad);
                throw new AssertionError("accepted unsafe name: " + bad);
            } catch (java.io.IOException expected) { }
        }
    }

    @Test public void nativeCsvAddressesUseBankTimes128PlusProgram() throws Exception {
        java.util.Set<Integer> out = CfgStudio.readNativeAddresses(
                new ByteArrayInputStream("1,2\n3,4\n".getBytes(StandardCharsets.UTF_8)), "native.csv");
        assertEquals(new java.util.HashSet<>(Arrays.asList(130, 388)), out);
    }

    @Test public void acousticPhraseUsesDeterministicVelocityAndKeySlots() {
        Preset preset = new Preset(0, 0, "Piano",
                java.util.Collections.singletonList(new Zone(48, 72, 0, 127)));
        Row melodic = new Row(false, 0, 0, preset, null, "");
        List<CfgAcoustics.Hit> phrase = CfgAcoustics.phrase(melodic);
        assertEquals(9, phrase.size());
        assertEquals(64, phrase.get(0).velocity);
        assertEquals(48, phrase.get(0).note);
        assertEquals(60, phrase.get(1).note);
        assertEquals(72, phrase.get(2).note);
        Row drum = new Row(true, 0, 35, preset, 35, "");
        assertEquals(3, CfgAcoustics.phrase(drum).size());
    }

    @Test public void cfgDocumentGroupsBanksAndDrumsetsWithAmp() {
        TreeMap<Integer, Preset> presets = new TreeMap<>();
        presetInto(presets, new Preset(0, 0, "Piano",
                java.util.Collections.singletonList(Zone.ALL)));
        presetInto(presets, new Preset(128, 0, "Standard",
                java.util.Collections.singletonList(new Zone(35, 36, 0, 127))));
        SoundFont font = new SoundFont(new File("font.sf2"), presets);
        CfgDoc doc = CfgDoc.fromFont(font);
        assertEquals(3, doc.rows.size());
        doc.rows.get(0).manual = 42;
        String cfg = new String(doc.saveCfg("font.sf2"), StandardCharsets.UTF_8);
        assertTrue(cfg.contains("bank 0\r\n"));
        assertTrue(cfg.contains("  0 %font \"font.sf2\" 0 0 amp=42"));
        assertTrue(cfg.contains("drumset 0\r\n"));
        assertTrue(cfg.contains(" 35 %font \"font.sf2\" 128 0 35"));
    }

    @Test public void combinedDocumentUsesLaterFontForOverlappingAddresses() {
        TreeMap<Integer, Preset> first = new TreeMap<>();
        presetInto(first, new Preset(0, 0, "Piano A",
                java.util.Collections.singletonList(Zone.ALL)));
        presetInto(first, new Preset(0, 1, "Bright A",
                java.util.Collections.singletonList(Zone.ALL)));
        presetInto(first, new Preset(128, 0, "Kit A",
                java.util.Collections.singletonList(new Zone(35, 36, 0, 127))));
        SoundFont fontA = new SoundFont(new File("A.sf2"), first, "A.sf2");

        TreeMap<Integer, Preset> second = new TreeMap<>();
        presetInto(second, new Preset(0, 1, "Bright B",
                java.util.Collections.singletonList(Zone.ALL)));
        presetInto(second, new Preset(128, 0, "Kit B",
                java.util.Collections.singletonList(new Zone(36, 37, 0, 127))));
        SoundFont fontB = new SoundFont(new File("B.sf2"), second, "B.sf2");

        CfgDoc doc = CfgDoc.fromFonts(Arrays.asList(fontA, fontB));
        assertEquals(5, doc.rows.size());
        String cfg = new String(doc.saveCfg(null), StandardCharsets.UTF_8);
        assertTrue(cfg.contains("  0 %font \"A.sf2\" 0 0"));
        assertTrue(cfg.contains("  1 %font \"B.sf2\" 0 1"));
        assertFalse(cfg.contains("\"A.sf2\" 0 1"));
        assertTrue(cfg.contains(" 35 %font \"A.sf2\" 128 0 35"));
        assertTrue(cfg.contains(" 36 %font \"B.sf2\" 128 0 36"));
        assertTrue(cfg.contains(" 37 %font \"B.sf2\" 128 0 37"));
    }

    @Test public void peakModeAcceptsShortHighCrestTransientBelowRmsFloor() throws Exception {
        // 3 drum slots; only 1 sample impulse per hit at amplitude ~4000 (~-18.3 dBFS peak)
        // produces 100ms RMS far below -70 dB while peak is clearly audible.
        List<CfgAcoustics.Hit> hits = Arrays.asList(
                new CfgAcoustics.Hit(44, 64),
                new CfgAcoustics.Hit(44, 96),
                new CfgAcoustics.Hit(44, 127));
        int frames = 2 * CfgAcoustics.SLOT + CfgAcoustics.RATE / 2;
        byte[] pcm = new byte[frames * 4];
        short amp = 4000;
        for (int i = 0; i < hits.size(); i++) {
            int off = (i * CfgAcoustics.SLOT + 200) * 4;
            pcm[off] = (byte) (amp & 0xff);
            pcm[off + 1] = (byte) ((amp >>> 8) & 0xff);
            pcm[off + 2] = pcm[off];
            pcm[off + 3] = pcm[off + 1];
        }
        CfgStudio.Reading peakReading = CfgAcoustics.measurePcm(pcm, hits, true, false);
        assertTrue("peakDb should be clearly audible (~-18.3 dB)", peakReading.peakDb > -20.0);
        assertTrue("level falls back cleanly when all 100ms RMS bands are <-70 dB",
                Double.isFinite(peakReading.level));
    }

    @Test public void importTableAcceptsNestedVol8pCsvInZip() throws Exception {
        java.io.ByteArrayOutputStream zipBuf = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(zipBuf)) {
            zos.putNextEntry(new java.util.zip.ZipEntry("data030403/vol8p.csv"));
            StringBuilder csv = new StringBuilder();
            for (int p = 0; p < 128; p++) {
                csv.append("0,").append(p).append(",1.0\n");
            }
            zos.write(csv.toString().getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        byte[] imported = CfgStudio.importTable(new java.io.ByteArrayInputStream(zipBuf.toByteArray()));
        assertTrue(new String(imported, StandardCharsets.UTF_8).contains("0,0,1.0"));
    }

    @Test public void readNativeAddressesMatchesWindowsCsvAndImdRules() throws Exception {
        String csv = "\uFEFF# comment\n0,1,ignored\n1,2,Grand Var\n8,12\n";
        java.util.Set<Integer> csvSet = CfgStudio.readNativeAddresses(
                new java.io.ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)), "ext.csv");
        assertFalse("bank 0 must be excluded", csvSet.contains(1));
        assertTrue("3-col CSV bank 1 prog 2 accepted", csvSet.contains(1 * 128 + 2));
        assertTrue("2-col CSV bank 8 prog 12 accepted", csvSet.contains(8 * 128 + 12));

        String imd = "[1to8]\n1=N,8,0,4,Tone\nfoo=N,1,0,2,BadKey\n[9To99]\n1=N,16,0,5,Bad\n";
        java.util.Set<Integer> imdSet = CfgStudio.readNativeAddresses(
                new java.io.ByteArrayInputStream(imd.getBytes(StandardCharsets.UTF_8)), "Sc88pro.imd");
        assertTrue("lowercase [1to8] accepted", imdSet.contains(8 * 128 + 4));
        assertFalse("non-integer IMD key rejected", imdSet.contains(1 * 128 + 2));
        assertFalse("malformed [9To99] rejected", imdSet.contains(16 * 128 + 5));
    }

    private static void presetInto(TreeMap<Integer, Preset> presets, Preset preset) {
        presets.put(preset.bank * 128 + preset.program, preset);
    }
}
