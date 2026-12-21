package com.xperia64.timidityae.util;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Scenario 6 regression tests: verifies CFG path quoting/safety for special characters
 * (spaces, Japanese, #, mixed quotes, newlines) and collision disambiguation when
 * sanitized data files or child .cfg files map to the same normalized relative path.
 */
public class SoundfontVaultCfgCollisionTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void cfgSoundfontLineAndIsSafeForCfg_handleSpacesJapaneseHashQuotesAndNewlines() {
        // Spaces, Japanese, and # are safe when quoted with double quotes
        String jpSpaceHash = "/storage/音楽 フォルダ/piano #1.sf2";
        assertTrue(SoundfontVault.isSafeForCfg(jpSpaceHash));
        String line1 = SettingsStorage.cfgSoundfontLine(jpSpaceHash);
        assertEquals("soundfont \"/storage/音楽 フォルダ/piano #1.sf2\"\n", line1);
        assertEquals(jpSpaceHash, SoundfontVault.tokenize(line1.trim())[1]);

        // Single quote without double quote is safe (wrapped in double quotes)
        String apostrophe = "/storage/Bob's Grand.sf2";
        assertTrue(SoundfontVault.isSafeForCfg(apostrophe));
        String line2 = SettingsStorage.cfgSoundfontLine(apostrophe);
        assertEquals("soundfont \"/storage/Bob's Grand.sf2\"\n", line2);
        assertEquals(apostrophe, SoundfontVault.tokenize(line2.trim())[1]);

        // Double quote without single quote is safe (wrapped in single quotes)
        String dblQuoteOnly = "/storage/a\"b.sf2";
        assertTrue(SoundfontVault.isSafeForCfg(dblQuoteOnly));
        String line3 = SettingsStorage.cfgSoundfontLine(dblQuoteOnly);
        assertEquals("soundfont '/storage/a\"b.sf2'\n", line3);
        assertEquals(dblQuoteOnly, SoundfontVault.tokenize(line3.trim())[1]);

        // Mixed quotes, $, newline, CR are unsafe for direct CFG reference (must symlink/stage)
        assertFalse(SoundfontVault.isSafeForCfg("/storage/a\"b'c.sf2"));
        assertFalse(SoundfontVault.isSafeForCfg("/storage/a$b.sf2"));
        assertFalse(SoundfontVault.isSafeForCfg("/storage/a\nb.sf2"));
        assertFalse(SoundfontVault.isSafeForCfg("/storage/a\rb.sf2"));

        // quoteCfgToken never emits raw newlines or unescaped mixed quotes
        String quoted = SoundfontVault.quoteCfgToken("dir/a\"b'c\nd.sf2");
        assertFalse(quoted.contains("\n"));
        assertFalse(quoted.contains("\r"));
        assertTrue(quoted.startsWith("\"") && quoted.endsWith("\""));
    }

    @Test
    public void stageCfgTree_disambiguatesCollidingSanitizedChildCfgsAndDataFiles() throws Exception {
        File stageRoot = tempFolder.newFolder("cfg_stage");

        Map<String, byte[]> cfgs = new HashMap<>();
        Map<String, String> cfgNames = new HashMap<>();
        Map<String, byte[]> dataPayloads = new HashMap<>();

        // Root cfg references two distinct child cfgs whose sanitized names collide (sub/a"b.cfg vs sub/a'b.cfg -> sub/a_b.cfg)
        // and two distinct SF2 files whose sanitized names collide (banks/p"1.sf2 vs banks/p'1.sf2 -> banks/p_1.sf2)
        // plus a Japanese + space + # SF2 filename.
        String rootCfg = ""
                + "source 'sub/a\"b.cfg'\n"
                + "source \"sub/a'b.cfg\"\n"
                + "soundfont \"banks/日本語 #1 テスト.sf2\"\n";
        cfgs.put("key:root", rootCfg.getBytes(StandardCharsets.UTF_8));
        cfgNames.put("key:root", "root.cfg");

        cfgs.put("key:childA", "soundfont 'banks/p\"1.sf2'\n".getBytes(StandardCharsets.UTF_8));
        cfgNames.put("key:childA", "a\"b.cfg");

        cfgs.put("key:childB", "soundfont \"banks/p'1.sf2\"\n".getBytes(StandardCharsets.UTF_8));
        cfgNames.put("key:childB", "a'b.cfg");

        dataPayloads.put("data:pA", "SF2-PAYLOAD-A".getBytes(StandardCharsets.UTF_8));
        dataPayloads.put("data:pB", "SF2-PAYLOAD-B".getBytes(StandardCharsets.UTF_8));
        dataPayloads.put("data:jp", "SF2-PAYLOAD-JP".getBytes(StandardCharsets.UTF_8));

        SoundfontVault.CfgStagingBackend backend = new SoundfontVault.CfgStagingBackend() {
            @Override
            public byte[] readConfigBytes(String sourceKey) {
                return cfgs.get(sourceKey);
            }

            @Override
            public String configRelDir(String sourceKey) {
                return "key:root".equals(sourceKey) ? "" : "sub";
            }

            @Override
            public String configFileName(String sourceKey) {
                return cfgNames.get(sourceKey);
            }

            @Override
            public SoundfontVault.StagedTarget resolveRef(String sourceKey, String cfgRelDir,
                    List<String> activeDirs, String ref, boolean isConfigRef) {
                if (isConfigRef) {
                    if (ref.contains("a\\\"b") || ref.contains("a\"b")) {
                        return new SoundfontVault.StagedTarget("key:childA", "sub/a_b.cfg", "key:childA", true);
                    }
                    if (ref.contains("a\\'b") || ref.contains("a'b")) {
                        return new SoundfontVault.StagedTarget("key:childB", "sub/a_b.cfg", "key:childB", true);
                    }
                } else {
                    if (ref.contains("p\\\"1") || ref.contains("p\"1")) {
                        return new SoundfontVault.StagedTarget("data:pA", "banks/p_1.sf2", "data:pA", false);
                    }
                    if (ref.contains("p\\'1") || ref.contains("p'1")) {
                        return new SoundfontVault.StagedTarget("data:pB", "banks/p_1.sf2", "data:pB", false);
                    }
                    if (ref.contains("日本語")) {
                        return new SoundfontVault.StagedTarget("data:jp", "banks/日本語 #1 テスト.sf2", "data:jp", false);
                    }
                }
                return null;
            }

            @Override
            public boolean placeTarget(File rootDir, String stagedRelPath, SoundfontVault.StagedTarget target) {
                byte[] bytes = dataPayloads.get(target.payload);
                if (bytes == null) return false;
                File dst = new File(rootDir, stagedRelPath);
                File parent = dst.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) return false;
                try (FileOutputStream fos = new FileOutputStream(dst)) {
                    fos.write(bytes);
                    return true;
                } catch (IOException e) {
                    return false;
                }
            }
        };

        String stagedRootPath = SoundfontVault.stageCfgTree(stageRoot, "key:root", backend);
        assertNotNull(stagedRootPath);

        File stagedRootFile = new File(stagedRootPath);
        assertTrue(stagedRootFile.isFile());
        String rewrittenRoot = new String(Files.readAllBytes(stagedRootFile.toPath()), StandardCharsets.UTF_8);

        // Extract the two rewritten `source` paths and the Japanese `soundfont` path
        List<String> rootRefs = SoundfontVault.referencedFiles(rewrittenRoot);
        assertEquals(3, rootRefs.size());

        String childARel = rootRefs.get(0);
        String childBRel = rootRefs.get(1);
        String jpRel = rootRefs.get(2);

        // The two colliding child CFGs MUST NOT overwrite each other!
        assertNotEquals("Colliding child CFGs must be staged to distinct paths", childARel, childBRel);

        File childAFile = new File(stagedRootFile.getParentFile(), childARel);
        File childBFile = new File(stagedRootFile.getParentFile(), childBRel);
        File jpFile = new File(stagedRootFile.getParentFile(), jpRel);
        assertTrue("childA staged file must exist: " + childAFile, childAFile.isFile());
        assertTrue("childB staged file must exist: " + childBFile, childBFile.isFile());
        assertTrue("Japanese/space/# staged file must exist: " + jpFile, jpFile.isFile());
        assertEquals("SF2-PAYLOAD-JP", new String(Files.readAllBytes(jpFile.toPath()), StandardCharsets.UTF_8));

        // Follow each child CFG to its staged SF2 and verify distinct contents
        List<String> childARefs = SoundfontVault.referencedFiles(
                new String(Files.readAllBytes(childAFile.toPath()), StandardCharsets.UTF_8));
        List<String> childBRefs = SoundfontVault.referencedFiles(
                new String(Files.readAllBytes(childBFile.toPath()), StandardCharsets.UTF_8));
        assertEquals(1, childARefs.size());
        assertEquals(1, childBRefs.size());

        File sfA = new File(childAFile.getParentFile(), childARefs.get(0)).getCanonicalFile();
        File sfB = new File(childBFile.getParentFile(), childBRefs.get(0)).getCanonicalFile();
        assertNotEquals("Colliding SF2 files must be staged to distinct paths", sfA, sfB);
        assertTrue(sfA.isFile());
        assertTrue(sfB.isFile());
        assertEquals("SF2-PAYLOAD-A", new String(Files.readAllBytes(sfA.toPath()), StandardCharsets.UTF_8));
        assertEquals("SF2-PAYLOAD-B", new String(Files.readAllBytes(sfB.toPath()), StandardCharsets.UTF_8));
    }

    @Test
    public void stageCfgTree_normalizesBackslashesWhenPlaceTargetFails() throws Exception {
        File stageRoot = tempFolder.newFolder("cfg_stage_fail_place");
        String rootCfg = "soundfont \"banks\\missing.sf2\"\n";
        SoundfontVault.CfgStagingBackend backend = new SoundfontVault.CfgStagingBackend() {
            @Override
            public byte[] readConfigBytes(String sourceKey) {
                return "key:root".equals(sourceKey) ? rootCfg.getBytes(StandardCharsets.UTF_8) : null;
            }

            @Override
            public String configRelDir(String sourceKey) {
                return "";
            }

            @Override
            public String configFileName(String sourceKey) {
                return "root.cfg";
            }

            @Override
            public SoundfontVault.StagedTarget resolveRef(String sourceKey, String cfgRelDir,
                    List<String> activeDirs, String ref, boolean isConfigRef) {
                return new SoundfontVault.StagedTarget("data:missing", "banks/missing.sf2", "data:missing", false);
            }

            @Override
            public boolean placeTarget(File rootDir, String stagedRelPath, SoundfontVault.StagedTarget target) {
                return false;
            }
        };

        String stagedRootPath = SoundfontVault.stageCfgTree(stageRoot, "key:root", backend);
        assertNotNull(stagedRootPath);
        String rewritten = new String(Files.readAllBytes(new File(stagedRootPath).toPath()), StandardCharsets.UTF_8);
        List<String> refs = SoundfontVault.referencedFiles(rewritten);
        assertEquals(1, refs.size());
        assertEquals("banks/missing.sf2", refs.get(0));
    }
}
