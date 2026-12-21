package com.xperia64.timidityae.synth;
import static org.junit.Assert.*;

import java.io.*;
import org.junit.Test;

public class MidiPartScoreTest {
    private MidiPartScore score(boolean trim, int... track) throws IOException {
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(file);
        out.writeBytes("MThd");
        out.writeInt(6);
        out.writeShort(0);
        out.writeShort(1);
        out.writeShort(500); // 1ms per tick at the default tempo.
        out.writeBytes("MTrk");
        out.writeInt(track.length + 4);
        for (int b : track) out.writeByte(b);
        out.write(new byte[] {0, -1, 47, 0});
        return MidiNoteTimeline.readParts(new ByteArrayInputStream(file.toByteArray()), trim);
    }

    @Test
    public void keepsShortHitsStrengthAndOverlappingNotesAcrossSeeks() throws Exception {
        MidiPartScore.Part p = score(false, 0, 0xc0, 40, 10, 0x90, 60, 20, 4, 0x80, 60, 0, 10, 0x90, 64,
            120, 2, 0x90, 67, 90, 20, 0x80, 64, 0, 5, 0x80, 67, 0)
                                   .parts[0];
        assertEquals(20, p.velocityAt(p.step(13)));
        assertEquals(0, p.velocityAt(p.step(14)));
        int hit = p.lastAttack(p.step(16));
        assertEquals(10, p.time(hit));
        assertEquals(20, p.strike(hit));
        assertEquals(60, p.strikeKey(hit));
        assertEquals(120, p.velocityAt(p.step(25)));
        assertEquals(1, p.countAt(p.step(25)));
        assertEquals(2, p.countAt(p.step(27)));
        assertEquals(64, p.noteAt(p.step(27)));
        assertEquals(67, p.noteAt(p.step(46)));
        assertEquals(40, p.program(46));
        assertTrue(p.level(p.step(40), 40) > p.level(p.step(30), 30));
        assertTrue(p.level(p.step(150), 150) < p.level(p.step(52), 52));
        assertEquals(120, p.velocityAt(p.step(40)));
        assertEquals(0, p.velocityAt(p.step(51)));
        assertEquals(20, p.velocityAt(p.step(10)));
        assertEquals(0, p.countAt(p.step(9)));
    }

    @Test
    public void barCatchesHitsBetweenFramesWithoutExtendingTheNotes() throws Exception {
        MidiPartScore.Part p = score(false, 1, 0x90, 60, 127, 4, 0x80, 60, 0,
            16, 0x90, 60, 127, 4, 0x80, 60, 0).parts[0];
        assertEquals(0f, p.level(p.step(0), 0), 0f);
        assertEquals(0, p.velocityAt(p.step(16)));
        assertEquals(0, p.velocityAt(p.step(5)));
        float afterHit = p.level(p.step(16), 16);
        assertEquals((1 - Math.exp(-4.0 / 18)) * Math.exp(-11.0 / 145), afterHit, 0.00001);
        assertTrue(p.level(p.step(32), 32) > afterHit);
        assertEquals(0f, p.level(p.step(1500), 1500), 0.0001f);
        assertEquals(afterHit, p.level(p.step(16), 16), 0f);
    }

    @Test
    public void activeLevelFollowsChordPowerAndChannelExpression() throws Exception {
        MidiPartScore.Part p = score(false,
            0, 0x90, 60, 64,
            5, 0x90, 64, 64,
            10, 0xb0, 11, 64,
            10, 0x80, 60, 0,
            10, 0x80, 64, 0).parts[0];
        float single = p.activeLevel(p.step(2), 2);
        float chord = p.activeLevel(p.step(7), 7);
        float quietChord = p.activeLevel(p.step(17), 17);
        float quietSingle = p.activeLevel(p.step(27), 27);

        assertEquals(64f / 127f, single, 0.0001f);
        assertTrue(chord > single * 1.35f);
        assertEquals(chord * 64f / 127f, quietChord, 0.002f);
        assertEquals(single * 64f / 127f, quietSingle, 0.002f);
        assertEquals(0f, p.activeLevel(p.step(37), 37), 0.0001f);
    }

    @Test
    public void alignsProgramsWithTrimAndSeparatesSecondPort() throws Exception {
        MidiPartScore score = score(
            true, 0, 0xff, 0x21, 1, 1, 0, 0xc9, 16, 30, 0x99, 38, 110, 5, 0xc9, 24, 3, 0x89, 38, 0);
        assertEquals(1 << 25, score.usedMask);
        assertNull(score.parts[9]);
        MidiPartScore.Part p = score.parts[25];
        assertEquals(0, p.time(0));
        assertEquals(38, p.noteAt(p.step(0)));
        assertEquals(16, p.program(4));
        assertEquals(24, p.program(5));
        assertEquals(0, p.countAt(p.step(8)));
    }
}
