package com.xperia64.timidityae.synth;

import com.xperia64.timidityae.synth.CfgStudio.Inputs;
import com.xperia64.timidityae.synth.CfgStudio.Preset;
import com.xperia64.timidityae.synth.CfgStudio.SoundFont;
import com.xperia64.timidityae.synth.CfgStudio.Table;
import com.xperia64.timidityae.synth.CfgStudio.Zone;

import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral verification for S19 (Scenario 5):
 * Verifies Android CfgPrecisionFit uses fallback drum/melodic baseline offsets
 * (matching Windows PrecisionFit.cs & CfgLevel.Measure) so drum-only / non-bank-0
 * SoundFonts scale unmeasured rows accurately across 0 / +3 / -3 dB.
 */
public class VerifiedS19CfgPrecisionParityTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void s19_drumOnlySoundFontShiftsUnmeasuredRowsConsistentlyAt0Plus3Minus3Db() throws Exception {
        File repoRoot = new File("app").isDirectory()
                ? new File(".").getCanonicalFile()
                : new File("..").getCanonicalFile();
        File engine = resolveOptionalFile("synthdeck.s19.engine", "SYNTHDECK_S19_ENGINE",
                new File(repoRoot, "build/cfg-remeasure-20261218-remeasure/backup/createcfg-tools/timidity.exe"));
        File volCsv = resolveOptionalFile("synthdeck.s19.vol", "SYNTHDECK_S19_VOL",
                new File(repoRoot, "build/cfg-remeasure-20261218-remeasure/backup/createcfg-tools/vol8p.csv"));
        File sf2 = resolveOptionalFile("synthdeck.s19.sf2", "SYNTHDECK_S19_SF2",
                new File(repoRoot, "app/src/main/assets/TimGM6mb.sf2"));
        File optionalCfg = resolveOptionalFile("synthdeck.s19.cfg", "SYNTHDECK_S19_CFG", null);
        Assume.assumeTrue("Local timidity.exe + vol8p.csv + SF2 required",
                engine != null && engine.isFile() && volCsv != null && volCsv.isFile()
                        && sf2 != null && sf2.isFile()
                        && (optionalCfg == null || optionalCfg.isFile()));

        String rawCsv = new String(readAll(volCsv), StandardCharsets.UTF_8);
        Table fullTable = Table.parse(rawCsv.getBytes(StandardCharsets.UTF_8));
        // Omit (128, 82) from the table for S19 unmeasured-row scaling verification (since GS key 82 is now calibrated by default)
        StringBuilder trimmedCsv = new StringBuilder();
        for (String line : rawCsv.split("\\r?\\n")) {
            if (!line.startsWith("128,82,")) trimmedCsv.append(line).append('\n');
        }
        Table trimmedTable = Table.parse(trimmedCsv.toString().getBytes(StandardCharsets.UTF_8));

        // Drum-only SoundFont (no bank-0 melodic rows): keys 35 & 38 measured, audible key 82 unmeasured under trimmedTable
        TreeMap<Integer, Preset> presets = new TreeMap<>();
        Preset kit = new Preset(128, 0, "Standard", Arrays.asList(
                new Zone(35, 35, 0, 127),
                new Zone(38, 38, 0, 127),
                new Zone(82, 82, 0, 127)));
        presets.put(kit.bank * 128 + kit.program, kit);
        SoundFont font = new SoundFont(sf2, presets, "TimGM6mb.sf2");
        Inputs trimmedInputs = new Inputs(Collections.singletonList(font), trimmedTable, Collections.emptySet());

        Map<Double, Map<Integer, Integer>> ampsByShift = new HashMap<>();
        for (double shift : new double[]{0.0, 3.0, -3.0}) {
            File work = tmp.newFolder("s19_" + (int) shift);
            CfgPrecisionFit.Result res = CfgPrecisionFit.export(
                    trimmedInputs, "TimGM6mb.sf2", engine.getAbsolutePath(),
                    work, null, new AtomicBoolean(false), shift);
            assertEquals("Measured drum probes should be 2 (keys 35 and 38)", 2, res.measured);
            assertNotNull("Median error should be reported", res.medianErrorDb);
            assertNotNull("Max error should be reported", res.maxErrorDb);
            String cfgText = new String(res.cfg, StandardCharsets.UTF_8);
            Map<Integer, Integer> amps = parseDrumAmps(cfgText);
            assertNotNull("Measured drum key 35 must have amp", amps.get(35));
            assertNotNull("Measured drum key 38 must have amp", amps.get(38));
            assertNotNull("Unmeasured audible drum key 82 must be scaled via drum baseline anchor", amps.get(82));
            ampsByShift.put(shift, amps);
        }

        int k82Zero = ampsByShift.get(0.0).get(82);
        int k82Plus3 = ampsByShift.get(3.0).get(82);
        int k82Minus3 = ampsByShift.get(-3.0).get(82);
        assertTrue("Unmeasured key 82 at +3dB (" + k82Plus3 + ") must be louder than at 0dB (" + k82Zero + ")",
                k82Plus3 > k82Zero);
        assertTrue("Unmeasured key 82 at 0dB (" + k82Zero + ") must be louder than at -3dB (" + k82Minus3 + ")",
                k82Zero > k82Minus3);

        // Measured key 35 must also match exact Windows PrecisionFit.cs output (55 / 78 / 39)
        assertEquals(Integer.valueOf(55), ampsByShift.get(0.0).get(35));
        assertEquals(Integer.valueOf(78), ampsByShift.get(3.0).get(35));
        assertEquals(Integer.valueOf(39), ampsByShift.get(-3.0).get(35));

        // With the full vol8p.csv table, GS key 82 (Shaker) is now measured directly!
        Inputs fullInputs = new Inputs(Collections.singletonList(font), fullTable, Collections.emptySet());
        CfgPrecisionFit.Result fullRes = CfgPrecisionFit.export(
                fullInputs, "TimGM6mb.sf2", engine.getAbsolutePath(),
                tmp.newFolder("s19_full_gs"), null, new AtomicBoolean(false), 0.0);
        assertEquals("Full vol8p.csv must measure GS key 82 directly (3 probes)", 3, fullRes.measured);
        assertTrue("Median calibration error should be tight (< 0.25 dB), got " + fullRes.medianErrorDb,
                fullRes.medianErrorDb != null && fullRes.medianErrorDb < 0.25);
    }

    private static File resolveOptionalFile(String sysProp, String envVar, File fallback) {
        String prop = System.getProperty(sysProp);
        if (prop != null && !prop.trim().isEmpty()) {
            return new File(prop.trim());
        }
        String env = System.getenv(envVar);
        if (env != null && !env.trim().isEmpty()) {
            return new File(env.trim());
        }
        return fallback;
    }

    private static Map<Integer, Integer> parseDrumAmps(String cfg) {
        Map<Integer, Integer> out = new HashMap<>();
        Pattern p = Pattern.compile("^\\s*(\\d+)\\s+%font\\s+.*\\bamp=(\\d+)\\b.*$");
        for (String line : cfg.split("\\r?\\n")) {
            Matcher m = p.matcher(line);
            if (m.matches()) {
                out.put(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
            }
        }
        return out;
    }

    private static byte[] readAll(File f) throws Exception {
        byte[] b = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n < 0) break;
                off += n;
            }
        }
        return b;
    }
}
