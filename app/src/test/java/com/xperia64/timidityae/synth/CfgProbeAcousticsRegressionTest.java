package com.xperia64.timidityae.synth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.xperia64.timidityae.synth.CfgStudio.Preset;
import com.xperia64.timidityae.synth.CfgStudio.Row;
import com.xperia64.timidityae.synth.CfgStudio.Zone;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Regression tests for CFG Studio probe timing and final mix acceptance.
 */
public class CfgProbeAcousticsRegressionTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void probeMidiStartsWithTenMillisecondLeadInWithoutChangingHitSpacing() throws Exception {
        File midi = tmp.newFile("probe.mid");
        CfgAcoustics.writeMidi(midi, true, Arrays.asList(
                new CfgAcoustics.Hit(36, 64),
                new CfgAcoustics.Hit(36, 96),
                new CfgAcoustics.Hit(36, 127)));
        byte[] bytes = java.nio.file.Files.readAllBytes(midi.toPath());
        List<int[]> notes = noteOns(bytes);
        assertEquals(3, notes.size());
        // 1000 PPQ at 120 BPM: 20 ticks = 10 ms lead-in, 1600 ticks between hits (800 ms slot).
        assertEquals(20, notes.get(0)[0]);
        assertEquals(1620, notes.get(1)[0]);
        assertEquals(3220, notes.get(2)[0]);
        assertEquals(9, notes.get(0)[1]);
        assertEquals(36, notes.get(0)[2]);
        assertEquals(64, notes.get(0)[3]);
        assertEquals(127, notes.get(2)[3]);
    }

    @Test
    public void probeWavMeasurementSkipsTheLeadInFrames() throws Exception {
        int frames = CfgAcoustics.SLOT + CfgAcoustics.RATE / 2 + 480 + 1000;
        byte[] pcm = new byte[frames * 4];
        short amp = 4000;
        for (int f = 0; f < 480; f++) {
            pcm[f * 4] = (byte) (amp & 0xff);
            pcm[f * 4 + 1] = (byte) ((amp >>> 8) & 0xff);
            pcm[f * 4 + 2] = pcm[f * 4];
            pcm[f * 4 + 3] = pcm[f * 4 + 1];
        }
        List<CfgAcoustics.Hit> hits = Collections.singletonList(new CfgAcoustics.Hit(36, 64));
        File wav = tmp.newFile("probe.wav");
        try (FileOutputStream out = new FileOutputStream(wav)) {
            out.write(stereoWav(pcm));
        }
        // Audio only inside the skipped lead-in window must not be measured as the hit.
        assertThrows(IOException.class, () -> CfgAcoustics.measure(wav, hits, true, false));
        // Direct PCM measurements without the probe lead-in keep the original frame-zero behavior.
        CfgStudio.Reading raw = CfgAcoustics.measurePcm(pcm, hits, true, false);
        assertTrue(raw.peakDb > -20.0);
    }

    @Test
    public void referenceUsesOnlyTheInstrumentsPlayedByTheReferenceMix() {
        Preset melodic = new Preset(0, 24, "Acoustic Guitar (nylon)", Collections.singletonList(Zone.ALL));
        for (int program : new int[]{24, 32, 50, 80, 10, 59, 4}) {
            Row row = new Row(false, 0, program, melodic, program, "");
            assertTrue(CfgAcoustics.referenceUses(row));
        }
        assertFalse(CfgAcoustics.referenceUses(new Row(false, 0, 0, melodic, 0, "")));
        Preset extended = new Preset(1, 24, "Extended", Collections.singletonList(Zone.ALL));
        assertFalse(CfgAcoustics.referenceUses(new Row(false, 1, 24, extended, 24, "")));
        Preset kit = new Preset(128, 0, "Standard Kit 1", Collections.singletonList(Zone.ALL));
        for (int key : new int[]{36, 38, 42, 49}) {
            assertTrue(CfgAcoustics.referenceUses(new Row(true, 0, key, kit, key, "")));
        }
        assertFalse(CfgAcoustics.referenceUses(new Row(true, 0, 35, kit, 35, "")));
        Preset room = new Preset(128, 8, "Room", Collections.singletonList(Zone.ALL));
        assertFalse(CfgAcoustics.referenceUses(new Row(true, 8, 36, room, 36, "")));
    }

    @Test
    public void finalMixAcceptanceRejectsWorseLoudnessOrHigherPeak() {
        double goal = -23.68;
        double baseline = -23.67;
        double peak = -6.0;
        assertTrue(CfgPrecisionFit.acceptTrialMix(-23.675, -6.0, goal, baseline, peak));
        assertTrue(CfgPrecisionFit.acceptTrialMix(-23.68, -6.5, goal, baseline, peak));
        assertFalse(CfgPrecisionFit.acceptTrialMix(-23.73, -6.0, goal, baseline, peak));
        assertFalse(CfgPrecisionFit.acceptTrialMix(-23.675, -2.9, goal, baseline, peak));
        assertTrue(CfgPrecisionFit.acceptTrialMix(-23.675, -5.5, goal, baseline, peak));
        assertFalse(CfgPrecisionFit.acceptTrialMix(-23.675, -2.5, goal, baseline, peak));
        assertFalse(CfgPrecisionFit.acceptTrialMix(Double.NaN, -6.0, goal, baseline, peak));
        assertFalse(CfgPrecisionFit.acceptTrialMix(-23.675, Double.POSITIVE_INFINITY, goal, baseline, peak));
    }

    @Test
    public void measurementCommandDisablesResampleCache() {
        List<String> cmd = CfgRenderSession.buildCommand("timidity", "probe.cfg", "probe.mid", "probe.wav");
        int index = cmd.indexOf("-S");
        assertTrue(index >= 0);
        assertEquals("0", cmd.get(index + 1));
        assertTrue(cmd.contains("--resample=g"));
    }

    private static List<int[]> noteOns(byte[] midi) {
        List<int[]> notes = new ArrayList<>();
        int pos = 14 + 8;
        int tick = 0;
        while (pos < midi.length) {
            int delta = 0;
            int b;
            do {
                b = midi[pos++] & 0xff;
                delta = (delta << 7) | (b & 0x7f);
            } while ((b & 0x80) != 0);
            tick += delta;
            int status = midi[pos++] & 0xff;
            if (status == 0xff) {
                pos++; // meta type
                int len = midi[pos++] & 0xff;
                pos += len;
            } else if ((status & 0xf0) == 0xc0 || (status & 0xf0) == 0xd0) {
                pos++;
            } else if ((status & 0xf0) == 0x90) {
                int note = midi[pos++] & 0xff;
                int velocity = midi[pos++] & 0xff;
                if (velocity > 0) notes.add(new int[]{tick, status & 0x0f, note, velocity});
            } else {
                pos += 2;
            }
        }
        return notes;
    }

    private static byte[] stereoWav(byte[] pcm) {
        ByteBuffer b = ByteBuffer.allocate(44 + pcm.length).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII));
        b.putInt(36 + pcm.length);
        b.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII));
        b.putInt(16);
        b.putShort((short) 1);
        b.putShort((short) 2);
        b.putInt(CfgAcoustics.RATE);
        b.putInt(CfgAcoustics.RATE * 4);
        b.putShort((short) 4);
        b.putShort((short) 16);
        b.put("data".getBytes(StandardCharsets.US_ASCII));
        b.putInt(pcm.length);
        b.put(pcm);
        return b.array();
    }
}
