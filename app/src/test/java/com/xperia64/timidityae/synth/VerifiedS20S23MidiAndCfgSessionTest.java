package com.xperia64.timidityae.synth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * Behavioral regression tests for MidiEventParser (S23 Live MIDI malformed/edge streams)
 * and CfgRenderSession.stripDefaultConfigWarning (S20/S21 diagnostic filtering).
 */
public class VerifiedS20S23MidiAndCfgSessionTest {

    @Test
    public void midiEventParserHandlesRunningStatusRealtimeBytesAndUnterminatedSysex() {
        List<String> events = new ArrayList<>();
        MidiEventParser parser = new MidiEventParser((st, d1, d2) ->
                events.add(String.format("%02X:%d:%d", st, d1, d2)));

        // Null / empty / out-of-bounds slices must be ignored safely
        parser.feed(null, 0, 10);
        parser.feed(new byte[0], 0, 5);
        parser.feed(new byte[]{(byte) 0x90, 60, 100}, -1, 3);
        parser.feed(new byte[]{(byte) 0x90, 60, 100}, 3, 1);
        assertTrue(events.isEmpty());

        // Data bytes before any status are ignored
        parser.feed(new byte[]{60, 100}, 0, 2);
        assertTrue(events.isEmpty());

        // Note-on with interleaved realtime clock (0xF8) + running status
        byte[] stream = new byte[]{
                (byte) 0x90, (byte) 0xF8, 60, (byte) 0xFE, 100,
                64, 90,
                // Program change (1 data byte) + running status
                (byte) 0xC1, 5, 12,
                // Unterminated SysEx aborted directly by Note-off status (0x80)
                (byte) 0xF0, 0x7E, 0x7F, 0x06, 0x01,
                (byte) 0x80, 60, 0,
                // Truncated count clamped safely
                (byte) 0x90, 67, 80
        };
        parser.feed(stream, 0, stream.length + 100);

        assertEquals(6, events.size());
        assertEquals("90:60:100", events.get(0));
        assertEquals("90:64:90", events.get(1));
        assertEquals("C1:5:0", events.get(2));
        assertEquals("C1:12:0", events.get(3));
        assertEquals("80:60:0", events.get(4));
        assertEquals("90:67:80", events.get(5));
    }

    @Test
    public void midiEventParserSystemCommonClearsRunningStatusAndResetClearsPartialData() {
        List<String> events = new ArrayList<>();
        MidiEventParser parser = new MidiEventParser((st, d1, d2) ->
                events.add(String.format("%02X:%d:%d", st, d1, d2)));

        // Start a Note-on, interrupt with MTC Quarter Frame (0xF1) -> running status cleared
        parser.feed(new byte[]{(byte) 0x90, 60, 100, (byte) 0xF1, 64, 90}, 0, 6);
        assertEquals(1, events.size());
        assertEquals("90:60:100", events.get(0));

        // Partial note-on followed by reset() must not leak data1 into next message
        parser.feed(new byte[]{(byte) 0x90, 60}, 0, 2);
        parser.reset();
        parser.feed(new byte[]{100, (byte) 0x90, 62, 110}, 0, 4);
        assertEquals(2, events.size());
        assertEquals("90:62:110", events.get(1));
    }

    @Test
    public void stripDefaultConfigWarningRemovesOnlyHarmlessDefaultCfgDiagnostics() {
        assertEquals("", CfgRenderSession.stripDefaultConfigWarning(null));
        assertEquals("", CfgRenderSession.stripDefaultConfigWarning(""));

        String raw = "Couldn't open /etc/timidity/timidity.cfg: No such file or directory\r\n"
                + "timidity.cfg: Cannot open\n"
                + "probe.cfg: line 3: syntax error\n"
                + "Playing probe.mid";
        String filtered = CfgRenderSession.stripDefaultConfigWarning(raw);
        assertEquals("probe.cfg: line 3: syntax error\nPlaying probe.mid", filtered);

        // Explicit probe.cfg missing must NOT be stripped
        String explicitMissing = "probe.cfg: No such file or directory";
        assertEquals(explicitMissing, CfgRenderSession.stripDefaultConfigWarning(explicitMissing));
    }
}
