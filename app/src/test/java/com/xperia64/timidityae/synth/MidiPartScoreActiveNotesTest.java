package com.xperia64.timidityae.synth;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MidiPartScoreActiveNotesTest {

    private static boolean active(int[] masks, int channel, int note) {
        return (masks[channel * 4 + (note >> 5)] & (1 << (note & 31))) != 0;
    }

    @Test
    public void activeNoteMasksFollowAudibleTimelineForMultipleChannels() {
        byte[] midi = {
                'M','T','h','d', 0,0,0,6, 0,0, 0,1, 0,96,
                'M','T','r','k', 0,0,0,28,
                0,(byte)0x90,60,100,
                0,(byte)0x91,64,80,
                96,(byte)0x80,60,0,
                0,(byte)0x90,67,90,
                96,(byte)0x80,67,0,
                0,(byte)0x81,64,0,
                0,(byte)0xff,47,0
        };
        MidiNoteTimeline timeline = MidiNoteTimeline.parse(midi);
        assertNotNull(timeline);
        MidiPartScore score = new MidiPartScore(timeline, new MidiPartScore.Programs(), false);
        int[] masks = new int[MidiPartScore.CHANNELS * 4];

        score.fillActiveNoteMasks(250, masks);
        assertTrue(active(masks, 0, 60));
        assertTrue(active(masks, 1, 64));
        assertFalse(active(masks, 0, 67));

        score.fillActiveNoteMasks(700, masks);
        assertFalse(active(masks, 0, 60));
        assertTrue(active(masks, 0, 67));
        assertTrue(active(masks, 1, 64));

        score.fillActiveNoteMasks(1200, masks);
        assertFalse(active(masks, 0, 67));
        assertFalse(active(masks, 1, 64));
    }
}
