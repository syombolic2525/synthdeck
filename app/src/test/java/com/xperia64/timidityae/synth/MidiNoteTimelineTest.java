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
	public void formatOneKeepsZeroLengthHitsShortLikeFormatZero() {
		byte[] hits = {
				0, (byte) 0x99, 36, 110, 0, 36, 0,  // running-status note-off
				0, (byte) 0x99, 38, 110, 0, (byte) 0x89, 38, 0,
				(byte) 0x87, 64, (byte) 0xff, 47, 0
		};
		MidiNoteTimeline single = MidiNoteTimeline.parse(buildSmf(480, hits));
		MidiNoteTimeline merged = MidiNoteTimeline.parse(buildSmf(480, new byte[0], hits));
		assertEquals(2, merged.count);
		org.junit.Assert.assertArrayEquals(single.endMs, merged.endMs);
		org.junit.Assert.assertArrayEquals(single.releaseMs, merged.releaseMs);
	}

	@Test
	public void formatOneRespectsPedalBeforeReleaseAtSameTick() {
		byte[] track = {
				0, (byte) 0x90, 60, 100,
				(byte) 0x83, 96, (byte) 0xb0, 64, 127,
				0, (byte) 0x80, 60, 0,
				(byte) 0x83, 96, (byte) 0xb0, 64, 0
		};
		MidiNoteTimeline tl = MidiNoteTimeline.parse(buildSmf(480, new byte[0], track));
		assertEquals(500, tl.releaseMs[0]);
		assertEquals(1000, tl.endMs[0]);
	}

	@Test
	public void formatOneResetsEarlierControllersAtSameTick() {
		byte[] track = {
				0, (byte) 0x90, 60, 100,
				0, (byte) 0xb0, 1, 80, 0, 64, 127, 0, 121, 0,
				(byte) 0x83, 96, (byte) 0x80, 60, 0
		};
		MidiNoteTimeline tl = MidiNoteTimeline.parse(buildSmf(480, new byte[0], track));
		assertEquals(0, tl.modulationAt(0, 250));
		org.junit.Assert.assertFalse(tl.isSustainPedalDownAt(250));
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

	@Test
	public void parsesPitchBendWithRpnRangeModulationDynamicsSustainTailAndPortamento() {
		// PPQ = 480, 120 BPM (500ms per 480 ticks).
		// t=0: RPN 0,0 -> bend range = 12 semitones; CC1=64; CC11=64; CC65=127 (portamento on), CC64=127 (sustain on)
		// t=0: C4 (60) on
		// t=480 (500ms): pitch bend full up (0x7F, 0x7F -> ~+12 semis), C4 off (held by pedal!)
		// t=720 (750ms): E4 (64) on (should glide from C4), CC11=127
		// t=960 (1000ms): CC64=0 (pedal up -> C4 ends at 1000ms while releaseMs=500ms), E4 off
		byte[] track = new byte[]{
				0x00, (byte) 0xB0, 101, 0,
				0x00, (byte) 0xB0, 100, 0,
				0x00, (byte) 0xB0, 6, 12,
				0x00, (byte) 0xB0, 1, 64,
				0x00, (byte) 0xB0, 11, 64,
				0x00, (byte) 0xB0, 65, 127,
				0x00, (byte) 0xB0, 64, 127,
				0x00, (byte) 0x90, 60, 100,
				(byte) 0x83, 0x60, (byte) 0xE0, 0x7F, 0x7F, // +480 (500ms): bend full up
				0x00, (byte) 0x80, 60, 0,                   // C4 key-off (sustained!)
				(byte) 0x81, 0x70, (byte) 0xB0, 11, 127,    // +240 (750ms): expr 127
				0x00, (byte) 0x90, 64, 100,                 // E4 on (portamento from C4)
				(byte) 0x81, 0x70, (byte) 0xB0, 64, 0,      // +240 (1000ms): pedal up
				0x00, (byte) 0x80, 64, 0,                   // E4 off
				0x00, (byte) 0xFF, 0x2F, 0x00
		};
		MidiNoteTimeline tl = MidiNoteTimeline.parse(buildSmf(480, track));
		assertNotNull(tl);
		assertEquals(2, tl.count);
		// Sustain releaseMs vs endMs
		assertEquals(0, tl.startMs[0]);
		assertEquals(500, tl.releaseMs[0]);
		assertEquals(1000, tl.endMs[0]);
		org.junit.Assert.assertTrue(tl.isSustainPedalDownAt(500));
		org.junit.Assert.assertFalse(tl.isSustainPedalDownAt(1000));
		// Pitch bend with RPN ±12 semitones
		org.junit.Assert.assertTrue(tl.hasPitchBendInRange(0, 0, 1000));
		assertEquals(0f, tl.pitchBendSemisAt(0, 250), 0.01f);
		assertEquals(12.0f, tl.pitchBendSemisAt(0, 500), 0.05f);
		// Modulation & dynamics
		assertEquals(64, tl.modulationAt(0, 250));
		org.junit.Assert.assertTrue(tl.hasModulationInRange(0, 0, 500));
		assertEquals(64f / 127f, tl.dynamicsAt(0, 250), 0.03f);
		assertEquals(1.0f, tl.dynamicsAt(0, 800), 0.03f);
		// Portamento glide from C4 (60) to E4 (64)
		assertEquals(-1, tl.glideFromNote[0]);
		assertEquals(60, tl.glideFromNote[1]);
		org.junit.Assert.assertTrue(tl.glideFromMs[1] < tl.startMs[1]);
	}

	@Test
	public void trimLeadingSilencePreservesPreNoteControllerState() {
		// t=0: pitch bend +2 semitones (default range), CC1=80
		// t=480 (500ms): C4 on .. t=960 (1000ms): C4 off
		byte[] track = new byte[]{
				0x00, (byte) 0xE0, 0x7F, 0x7F,
				0x00, (byte) 0xB0, 1, 80,
				(byte) 0x83, 0x60, (byte) 0x90, 60, 100,
				(byte) 0x83, 0x60, (byte) 0x80, 60, 0,
				0x00, (byte) 0xFF, 0x2F, 0x00
		};
		MidiNoteTimeline raw = MidiNoteTimeline.parse(buildSmf(480, track));
		assertNotNull(raw);
		MidiNoteTimeline trimmed = raw.trimLeadingSilence();
		assertEquals(0, trimmed.startMs[0]);
		assertEquals(500, trimmed.endMs[0]);
		assertEquals(500, trimmed.releaseMs[0]);
		assertEquals(2.0f, trimmed.pitchBendSemisAt(0, 0), 0.02f);
		assertEquals(80, trimmed.modulationAt(0, 0));
	}

	@Test
	public void capsUnreleasedAndExcessiveSustainPedalTails() {
		// PPQ = 480, 120 BPM (500ms per 480 ticks).
		// Track 1 (ch 0): CC64=67 at tick 0 (NEVER released!), C4 on tick 0, C4 off tick 480 (500ms).
		// Track 2 (ch 1): holds song open until tick 28800 (30,000ms) with a final note.
		byte[] trk1 = new byte[]{
				0x00, (byte) 0xB0, 64, 67,
				0x00, (byte) 0x90, 60, 100,
				(byte) 0x83, 0x60, (byte) 0x80, 60, 0,
				0x00, (byte) 0xFF, 0x2F, 0x00
		};
		// 28800 ticks = 0x7080 -> VLQ: (0x01 << 14) | (0x61 << 7) | 0x00 = 0x81, 0xE1, 0x00
		byte[] trk2 = new byte[]{
				(byte) 0x81, (byte) 0xE1, 0x00, (byte) 0x91, 64, 100,
				(byte) 0x83, 0x60, (byte) 0x81, 64, 0,
				0x00, (byte) 0xFF, 0x2F, 0x00
		};
		MidiNoteTimeline tl = MidiNoteTimeline.parse(buildSmf(480, trk1, trk2));
		assertNotNull(tl);
		assertEquals(2, tl.count);
		assertEquals(0, tl.startMs[0]);
		assertEquals(500, tl.releaseMs[0]);
		assertEquals(500 + MidiNoteTimeline.UNRELEASED_SUSTAIN_TAIL_MS, tl.endMs[0]);

		// Also verify explicit late CC64=0 (30s later) caps sustain tail at MAX_SUSTAIN_TAIL_MS.
		byte[] trkLateOff = new byte[]{
				0x00, (byte) 0xB0, 64, 127,
				0x00, (byte) 0x90, 60, 100,
				(byte) 0x83, 0x60, (byte) 0x80, 60, 0,
				(byte) 0x81, (byte) 0xE1, 0x00, (byte) 0xB0, 64, 0,
				0x00, (byte) 0xFF, 0x2F, 0x00
		};
		MidiNoteTimeline tl2 = MidiNoteTimeline.parse(buildSmf(480, trkLateOff));
		assertNotNull(tl2);
		assertEquals(1, tl2.count);
		assertEquals(500, tl2.releaseMs[0]);
		assertEquals(500 + MidiNoteTimeline.MAX_SUSTAIN_TAIL_MS, tl2.endMs[0]);
	}

	@Test
	public void skipsChannelEventsOnPortTwoOrHigher() {
		byte[] port0Track = {
				0, (byte) 0xFF, 0x21, 1, 0,
				0, (byte) 0x90, 60, 100,
				(byte) 0x83, 96, (byte) 0x80, 60, 0,
				0, (byte) 0xFF, 0x2F, 0
		};
		byte[] port1Track = {
				0, (byte) 0xFF, 0x21, 1, 1,
				0, (byte) 0x90, 64, 100,
				(byte) 0x83, 96, (byte) 0x80, 64, 0,
				0, (byte) 0xFF, 0x2F, 0
		};
		byte[] port2Track = {
				0, (byte) 0xFF, 0x21, 1, 2,
				0, (byte) 0x90, 67, 100,
				(byte) 0x83, 96, (byte) 0x80, 67, 0,
				0, (byte) 0xFF, 0x2F, 0
		};
		byte[] port3Track = {
				0, (byte) 0xFF, 0x21, 1, 3,
				0, (byte) 0x90, 72, 100,
				(byte) 0x83, 96, (byte) 0x80, 72, 0,
				0, (byte) 0xFF, 0x2F, 0
		};
		MidiNoteTimeline tl = MidiNoteTimeline.parse(buildSmf(480, port0Track, port1Track, port2Track, port3Track));
		assertNotNull(tl);
		assertEquals(2, tl.count);
		assertEquals(60, tl.note[0]);
		assertEquals(0, tl.channel[0]);
		assertEquals(64, tl.note[1]);
		assertEquals(16, tl.channel[1]);
	}
}
