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
        assertEquals(20, p.velocityAt(p.step(10)));
        assertEquals(0, p.countAt(p.step(9)));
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
