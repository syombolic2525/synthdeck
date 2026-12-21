package com.xperia64.timidityae.synth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import org.junit.Test;

public class MidiPartScoreMeterTargetTest {

    @Test
    public void shortPercussionHitRemainsVisibleBetweenFrames() throws IOException {
        // 96 TPQ, default 120 BPM (500ms/quarter => 1 tick ~= 5.208ms).
        // Use the meter parser, not the piano roll's 35ms minimum duration.
        byte[] midi = {
                'M','T','h','d', 0,0,0,6, 0,0, 0,1, 0,96,
                'M','T','r','k', 0,0,0,12,
                0,(byte)0x99,42,120,
                1,(byte)0x89,42,0,
                0,(byte)0xff,47,0
        };
        MidiPartScore score = MidiNoteTimeline.readParts(new ByteArrayInputStream(midi), false);
        assertNotNull(score);
        MidiPartScore.Part drums = score.parts[9];
        assertNotNull(drums);

        assertEquals(5, drums.time(1));
        int afterOffMs = 15;
        assertEquals(0f, drums.activeLevel(drums.step(afterOffMs), afterOffMs), 0.0001f);
        float target = drums.meterTarget(afterOffMs);
        assertTrue("Short drum hit should register on meterTarget: " + target, target > 0.4f);
        assertTrue("Short drum hit should decay cleanly later", drums.meterTarget(800) < 0.05f);
    }

    @Test
    public void restoringVolumeAfterSilentHitDoesNotReviveIt() throws IOException {
        for (int cc : new int[]{7, 11}) {
            byte[] midi = {
                    'M','T','h','d', 0,0,0,6, 0,0, 0,1, 0,96,
                    'M','T','r','k', 0,0,0,20,
                    0,(byte)0xB9,(byte)cc,0,
                    0,(byte)0x99,42,120,
                    1,(byte)0x89,42,0,
                    1,(byte)0xB9,(byte)cc,(byte)(cc == 7 ? 100 : 127),
                    30,(byte)0xff,47,0
            };
            MidiPartScore.Part drums = MidiNoteTimeline.readParts(new ByteArrayInputStream(midi), false).parts[9];
            assertEquals(0f, drums.meterTarget(4), 0.0001f);
            assertEquals("CC" + cc, 0f, drums.meterTarget(15), 0.0001f);
        }
    }

    @Test
    public void meterTargetRespectsZeroChannelVolume() throws IOException {
        byte[] midi = {
                'M','T','h','d', 0,0,0,6, 0,0, 0,1, 0,96,
                'M','T','r','k', 0,0,0,16,
                0,(byte)0xB0,7,0,
                0,(byte)0x90,60,127,
                2,(byte)0x80,60,0,
                0,(byte)0xff,47,0
        };
        MidiPartScore score = MidiNoteTimeline.readParts(new ByteArrayInputStream(midi), false);
        assertNotNull(score);
        assertEquals(0f, score.parts[0].meterTarget(15), 0.0001f);
    }
}
