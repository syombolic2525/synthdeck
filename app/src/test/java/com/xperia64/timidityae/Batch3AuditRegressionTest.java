package com.xperia64.timidityae;

import com.xperia64.timidityae.util.DefaultSoundfontInstaller;
import com.xperia64.timidityae.util.SettingsStorage;
import com.xperia64.timidityae.util.SoundfontInfo;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class Batch3AuditRegressionTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final int origReverb = SettingsStorage.reverb;
    private final int origReverbLevel = SettingsStorage.reverbLevel;
    private final int origChorus = SettingsStorage.chorus;
    private final int origChorusLevel = SettingsStorage.chorusLevel;
    private final int origDelay = SettingsStorage.delay;
    private final int origDelayLevel = SettingsStorage.delayLevel;
    private final int origPolyphony = SettingsStorage.polyphony;

    @After
    public void restoreSettings() {
        SettingsStorage.reverb = origReverb;
        SettingsStorage.reverbLevel = origReverbLevel;
        SettingsStorage.chorus = origChorus;
        SettingsStorage.chorusLevel = origChorusLevel;
        SettingsStorage.delay = origDelay;
        SettingsStorage.delayLevel = origDelayLevel;
        SettingsStorage.polyphony = origPolyphony;
    }

    @Test
    public void dspCfgLines_clampsReverbAndChorusLevelsTo127() {
        SettingsStorage.reverb = 3;
        SettingsStorage.reverbLevel = 999;
        SettingsStorage.chorus = 2;
        SettingsStorage.chorusLevel = 500;
        String cfg = SettingsStorage.dspCfgLines();
        assertTrue("Expected --reverb=3,127 in:\n" + cfg, cfg.contains("--reverb=3,127\n"));
        assertTrue("Expected --chorus=2,127 in:\n" + cfg, cfg.contains("--chorus=2,127\n"));
    }

    @Test
    public void soundfontInfo_truncatedPhdrReturnsEmptyList() throws IOException {
        // Build minimal RIFF sfbk -> LIST pdta -> phdr declaring 3 records (114 bytes) but only providing 1 full record + partial second
        int phdrDeclared = 3 * 38;
        int pdtaSize = 4 + 8 + phdrDeclared;
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bos.write("RIFF".getBytes(StandardCharsets.US_ASCII));
        writeLe32(bos, 4 + 8 + pdtaSize);
        bos.write("sfbk".getBytes(StandardCharsets.US_ASCII));
        bos.write("LIST".getBytes(StandardCharsets.US_ASCII));
        writeLe32(bos, pdtaSize);
        bos.write("pdta".getBytes(StandardCharsets.US_ASCII));
        bos.write("phdr".getBytes(StandardCharsets.US_ASCII));
        writeLe32(bos, phdrDeclared);
        byte[] rec1 = new byte[38];
        System.arraycopy("Piano".getBytes(StandardCharsets.US_ASCII), 0, rec1, 0, 5);
        bos.write(rec1);
        bos.write(new byte[10]); // truncated mid-record!

        List<SoundfontInfo.PresetEntry> presets = SoundfontInfo.listSf2Presets(new ByteArrayInputStream(bos.toByteArray()));
        assertTrue("Truncated phdr should return empty list, got " + presets.size(), presets.isEmpty());
    }

    @Test
    public void soundfontInfo_countSf2PresetsRejectsHugeRecordCount() throws IOException {
        int hugeRecords = 20000;
        int phdrSize = hugeRecords * 38;
        int pdtaSize = 4 + 8 + phdrSize;
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bos.write("RIFF".getBytes(StandardCharsets.US_ASCII));
        writeLe32(bos, 4 + 8 + pdtaSize);
        bos.write("sfbk".getBytes(StandardCharsets.US_ASCII));
        bos.write("LIST".getBytes(StandardCharsets.US_ASCII));
        writeLe32(bos, pdtaSize);
        bos.write("pdta".getBytes(StandardCharsets.US_ASCII));
        bos.write("phdr".getBytes(StandardCharsets.US_ASCII));
        writeLe32(bos, phdrSize);

        int count = SoundfontInfo.countSf2Presets(new ByteArrayInputStream(bos.toByteArray()));
        assertEquals(SoundfontInfo.UNKNOWN, count);
    }

    @Test
    public void defaultSoundfontInstaller_cleansStaleTempBeforeAttempt() throws IOException {
        File filesDir = tmp.newFolder("files");
        File sfDir = new File(filesDir, "soundfonts");
        assertTrue(sfDir.mkdirs());
        File stale = new File(sfDir, ".TimGM6mb-stale.sf2.tmp");
        try (FileOutputStream fos = new FileOutputStream(stale)) {
            fos.write(new byte[]{1, 2, 3});
        }
        assertTrue(stale.exists());

        DefaultSoundfontInstaller.InstallResult res = DefaultSoundfontInstaller.installWithRetry(
                filesDir,
                name -> { throw new IOException("simulated failure"); },
                1);
        assertFalse(res.isSuccess());
        assertFalse("Stale temp file should be cleaned before install attempt", stale.exists());
    }

    private static void writeLe32(ByteArrayOutputStream bos, int v) {
        bos.write(v & 0xFF);
        bos.write((v >>> 8) & 0xFF);
        bos.write((v >>> 16) & 0xFF);
        bos.write((v >>> 24) & 0xFF);
    }
}
