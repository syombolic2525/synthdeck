package com.xperia64.timidityae.synth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.io.ByteArrayOutputStream;

public class MidiNoteTimelineTest {
	@Test
	public void mergesPedalAndNoteOffAcrossTracksByPort() {
		byte[] note = {0, (byte) 0x90, 60, 100};
		byte[] off = {(byte) 0x83, 96, (byte) 0x80, 60, 0};
		byte[] pedal = {0, (byte) 0xb0, 64, 127, (byte) 0x87, 64, (byte) 0xb0, 64, 0};
		byte[] otherPort = {0, (byte) 0xff, 33, 1, 1, 0, (byte) 0xb0, 64, 127,
				(byte) 0x87, 64, (byte) 0xb0, 64, 0};
		assertEquals(1000, MidiNoteTimeline.parse(buildSmf(480, pedal, note, off)).endMs[0]);
		assertEquals(500, MidiNoteTimeline.parse(buildSmf(480, otherPort, note, off)).endMs[0]);
	}

	@Test
	public void saturatedStartStillPrecedesEnd() {
		byte[] note = {(byte) 0xff, (byte) 0xff, (byte) 0xff, 127, (byte) 0x90, 60, 100};
		MidiNoteTimeline timeline = MidiNoteTimeline.parse(buildSmf(1, note));
		org.junit.Assert.assertTrue(timeline.startMs[0] < timeline.endMs[0]);
	}

	private static byte[] buildSmf(int ppq, byte[]... tracks) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		// MThd header
		out.write('M'); out.write('T'); out.write('h'); out.write('d');
		out.write(0); out.write(0); out.write(0); out.write(6);
		out.write(0); out.write(tracks.length > 1 ? 1 : 0);
		out.write((tracks.length >> 8) & 0xFF); out.write(tracks.length & 0xFF);
		out.write((ppq >> 8) & 0xFF); out.write(ppq & 0xFF);
		for (byte[] t : tracks) {
			out.write('M'); out.write('T'); out.write('r'); out.write('k');
			out.write((t.length >> 24) & 0xFF);
			out.write((t.length >> 16) & 0xFF);
			out.write((t.length >> 8) & 0xFF);
			out.write(t.length & 0xFF);
			out.write(t, 0, t.length);
		}
		return out.toByteArray();
	}

	@Test
	public void parsesNotesWithTempoChangeAccurately() {
		// PPQ = 480. Default tempo = 500,000 us/beat (120 BPM = 500ms/beat).
		// Note 1: tick 0 -> 480 (0ms -> 500ms), C4 (60) ch 0
		// At tick 480: tempo changes to 250,000 us/beat (240 BPM = 250ms/beat)
		// Note 2: tick 480 -> 960 (500ms -> 750ms), E4 (64) ch 1
		byte[] track = new byte[]{
				0x00, (byte) 0x90, 60, 100,              // tick 0: C4 on
				(byte) 0x83, 0x60, (byte) 0x90, 60, 0,   // +480 (tick 480): C4 off (vel=0)
				0x00, (byte) 0xFF, 0x51, 0x03, 0x03, (byte) 0xD0, (byte) 0x90, // 250,000 us
				0x00, (byte) 0x91, 64, 90,               // tick 480: E4 on ch 1
				(byte) 0x83, 0x60, (byte) 0x81, 64, 0,   // +480 (tick 960): E4 off
				0x00, (byte) 0xFF, 0x2F, 0x00            // EoT
		};
		MidiNoteTimeline tl = MidiNoteTimeline.parse(buildSmf(480, track));
		assertNotNull(tl);
		assertEquals(2, tl.count);
		assertEquals(0, tl.startMs[0]);
		assertEquals(500, tl.endMs[0]);
		assertEquals(60, tl.note[0]);
		assertEquals(0, tl.channel[0]);
		assertEquals(500, tl.startMs[1]);
		assertEquals(750, tl.endMs[1]);
		assertEquals(64, tl.note[1]);
		assertEquals(1, tl.channel[1]);
	}

	@Test
	public void trimsLeadingSilenceWhenRequested() {
		// First note starts at tick 480 (500ms at 120 BPM)
		byte[] track = new byte[]{
				(byte) 0x83, 0x60, (byte) 0x90, 72, 100,
				(byte) 0x83, 0x60, (byte) 0x80, 72, 0,
				0x00, (byte) 0xFF, 0x2F, 0x00
		};
		MidiNoteTimeline raw = MidiNoteTimeline.parse(buildSmf(480, track));
		assertNotNull(raw);
		assertEquals(500, raw.startMs[0]);
		MidiNoteTimeline trimmed = raw.trimLeadingSilence();
		assertEquals(0, trimmed.startMs[0]);
		assertEquals(500, trimmed.endMs[0]);
	}

	@Test
	public void ignoresNonMidiBytes() throws Exception {
		assertNull(MidiNoteTimeline.parse("not a midi file at all".getBytes()));
		assertNull(MidiNoteTimeline.parse((java.io.InputStream) null));
		assertNull(MidiNoteTimeline.readParts((java.io.InputStream) null, false));
	}

	@Test
	public void toleratesOversizedMetaAndSysexLengths() {
		byte[] hugeMeta = new byte[]{
				0x00, (byte) 0xFF, 0x01, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0x7F
		};
		assertNull(MidiNoteTimeline.parse(buildSmf(480, hugeMeta)));
		byte[] hugeSysex = new byte[]{
				0x00, (byte) 0xF0, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0x7F
		};
		assertNull(MidiNoteTimeline.parse(buildSmf(480, hugeSysex)));
	}

	@Test
	public void extendsReleasedNotesWhileSustainPedalIsHeld() {
		// PPQ = 480, 120 BPM (500ms per 480 ticks).
		// tick 0: CC64=127 (pedal down), C4 on
		// tick 480 (500ms): C4 off -> held by pedal!
		// tick 960 (1000ms): CC64=0 (pedal up) -> C4 ends at 1000ms!
		byte[] track = new byte[]{
				0x00, (byte) 0xB0, 64, 127,
				0x00, (byte) 0x90, 60, 100,
				(byte) 0x83, 0x60, (byte) 0x80, 60, 0,
				(byte) 0x83, 0x60, (byte) 0xB0, 64, 0,
				0x00, (byte) 0xFF, 0x2F, 0x00
		};
		MidiNoteTimeline tl = MidiNoteTimeline.parse(buildSmf(480, track));
		assertNotNull(tl);
		assertEquals(1, tl.count);
		assertEquals(0, tl.startMs[0]);
		assertEquals(1000, tl.endMs[0]);
		assertEquals(0, tl.firstActiveAt(999));
		assertEquals(1, tl.firstActiveAt(1000));
	}

	@Test
	public void toleratesTruncatedChannelMessagesWithoutCrash() {
		byte[] truncatedAfterProgram = new byte[]{
				0x00, (byte) 0x90, 60, 100,
				(byte) 0x83, 0x60, (byte) 0x80, 60, 0,
				0x00, (byte) 0xC0 // missing program byte at end of track
		};
		MidiNoteTimeline tl = MidiNoteTimeline.parse(buildSmf(480, truncatedAfterProgram));
		assertNotNull(tl);
		assertEquals(1, tl.count);

		byte[] truncatedPitchBend = new byte[]{
				0x00, (byte) 0x90, 64, 100,
				(byte) 0x83, 0x60, (byte) 0x80, 64, 0,
				0x00, (byte) 0xE0, 0x00 // missing second pitch-bend byte
		};
		MidiNoteTimeline tl2 = MidiNoteTimeline.parse(buildSmf(480, truncatedPitchBend));
		assertNotNull(tl2);
		assertEquals(1, tl2.count);
	}
}
