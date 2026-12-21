package com.xperia64.timidityae.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

public class MidiTitleReaderTest {

	private static byte[] concat(byte[]... parts) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		for (byte[] part : parts) out.write(part, 0, part.length);
		return out.toByteArray();
	}

	private static byte[] u16(int value) {
		return new byte[]{(byte) (value >> 8), (byte) value};
	}

	private static byte[] u32(int value) {
		return new byte[]{(byte) (value >> 24), (byte) (value >> 16), (byte) (value >> 8), (byte) value};
	}

	private static byte[] vlq(int value) {
		int[] bytes = new int[4];
		int count = 0;
		bytes[count++] = value & 0x7F;
		while ((value >>= 7) > 0) bytes[count++] = (value & 0x7F) | 0x80;
		byte[] out = new byte[count];
		for (int i = 0; i < count; i++) out[i] = (byte) bytes[count - 1 - i];
		return out;
	}

	private static byte[] meta(int type, byte[] payload) {
		return concat(new byte[]{0, (byte) 0xFF, (byte) type}, vlq(payload.length), payload);
	}

	private static byte[] ascii(String s) {
		return s.getBytes(StandardCharsets.US_ASCII);
	}

	private static byte[] track(byte[]... events) {
		return concat(events);
	}

	private static byte[] smf(int format, byte[]... tracks) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		out.write(ascii("MThd"), 0, 4);
		byte[] header = concat(u32(6), u16(format), u16(tracks.length), u16(96));
		out.write(header, 0, header.length);
		for (byte[] data : tracks) {
			out.write(ascii("MTrk"), 0, 4);
			byte[] length = u32(data.length);
			out.write(length, 0, 4);
			out.write(data, 0, data.length);
		}
		return out.toByteArray();
	}

	private static byte[] titledTrack(String title) {
		return track(meta(0x03, ascii(title)), meta(0x2F, new byte[0]));
	}

	@Test
	public void readsSequenceNameFromFormat0AndFormat1FirstTrackOnly() {
		assertEquals("Intro", MidiTitleReader.parse(smf(0, titledTrack("Intro"))));
		assertEquals("Opening Theme", MidiTitleReader.parse(smf(1,
				titledTrack("Opening Theme"),
				titledTrack("Piano"))));
		byte[] textOnly = track(meta(0x01, ascii("(C) Composer")), meta(0x2F, new byte[0]));
		assertNull("comment/copyright text is not a sequence title",
				MidiTitleReader.parse(smf(1, textOnly, titledTrack("Piano"))));
		assertNull("instrument tracks are not song titles", MidiTitleReader.parse(smf(1,
				track(meta(0x2F, new byte[0])), titledTrack("Piano"))));
		assertNull("format 2 sequences are not treated as one title", MidiTitleReader.parse(smf(2, titledTrack("Seq"))));
	}

	@Test
	public void decodesShiftJisAndUtf8BomTitles() {
		String japanese = "\u5922\u306e\u65c5"; // yume no tabi
		byte[] sjis = japanese.getBytes(Charset.forName("Windows-31J"));
		assertEquals(japanese, MidiTitleReader.parse(smf(0,
				track(meta(0x03, sjis), meta(0x2F, new byte[0])))));
		byte[] bomTitle = concat(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF},
				"\u661f\u306e\u30ab\u30fc\u30d3\u30a3".getBytes(StandardCharsets.UTF_8));
		assertEquals("\u661f\u306e\u30ab\u30fc\u30d3\u30a3", MidiTitleReader.parse(smf(0,
				track(meta(0x03, bomTitle), meta(0x2F, new byte[0])))));
	}

	@Test
	public void cleansWhitespaceRejectsBlankAndLimitsLength() {
		assertNull(MidiTitleReader.cleanTitle(null));
		assertNull(MidiTitleReader.cleanTitle("  \r\n\t  "));
		assertNull(MidiTitleReader.parse(smf(0, titledTrack("   "))));
		assertEquals("A B C", MidiTitleReader.cleanTitle("  A\r\n  B\tC\u0000 "));
		assertNull(MidiTitleReader.cleanTitle("Track 0"));
		assertNull(MidiTitleReader.cleanTitle("track #12"));
		assertNull(MidiTitleReader.cleanTitle("Untitled"));
		assertEquals("Track 0 Theme", MidiTitleReader.cleanTitle("Track 0 Theme"));
		StringBuilder huge = new StringBuilder();
		for (int i = 0; i < 300; i++) huge.append('x');
		assertEquals(200, MidiTitleReader.cleanTitle(huge.toString()).length());
	}

	@Test
	public void skipsRunningStatusChannelEventsAndSysexBeforeTitle() {
		byte[] data = track(
				new byte[]{0, (byte) 0x90, 0x3C, 0x64},
				new byte[]{10, 0x3C, 0x00},
				new byte[]{0, (byte) 0xF0, 0x03, 0x01, 0x02, (byte) 0xF7},
				meta(0x03, ascii("Running Status Song")),
				meta(0x2F, new byte[0]));
		assertEquals("Running Status Song", MidiTitleReader.parse(smf(0, data)));
	}

	@Test
	public void readsRiffRmidWrapper() {
		byte[] midi = smf(0, titledTrack("RMI Song"));
		byte[] rmid = concat(ascii("RIFF"), u32(4 + 8 + midi.length), ascii("RMID"), ascii("data"),
				u32(midi.length), midi);
		assertEquals("RMI Song", MidiTitleReader.parse(rmid));
	}

	@Test
	public void rejectsCorruptTruncatedAndNonMidiInputsSafely() {
		assertNull(MidiTitleReader.parse(null));
		assertNull(MidiTitleReader.parse(new byte[0]));
		assertNull(MidiTitleReader.parse(ascii("not a midi file")));
		assertNull(MidiTitleReader.parse(new byte[]{'M', 'T', 'h', 'd', 0, 0, 0, 6}));
		byte[] badLength = concat(ascii("MThd"), u32(6), u16(0), u16(1), u16(96),
				ascii("MTrk"), u32(100),
				new byte[]{0, (byte) 0xFF, 0x03, 0x7F, 'A'});
		assertNull(MidiTitleReader.parse(badLength));
		assertNull(MidiTitleReader.parse(new byte[]{0, (byte) 0xFF, 0x03, 0x01, 'A'}));
	}

	@Test
	public void streamReadStopsAtPrefixLimitAndFindsEarlyTitle() throws IOException {
		byte[] full = smf(0, track(meta(0x03, ascii("Early Title")), meta(0x01, new byte[150000]),
				meta(0x2F, new byte[0])));
		final int[] consumed = {0};
		ByteArrayInputStream raw = new ByteArrayInputStream(full) {
			@Override public synchronized int read(byte[] b, int off, int len) {
				int n = super.read(b, off, len);
				if (n > 0) consumed[0] += n;
				return n;
			}
		};
		assertEquals("Early Title", MidiTitleReader.read(raw));
		assertEquals(64 * 1024, consumed[0]);
	}

	@Test
	public void recognizesOnlyMidiLikeExtensions() {
		assertTrue(MidiTitleReader.isMidiPath("/music/song.mid"));
		assertTrue(MidiTitleReader.isMidiPath("content://provider/document/primary%3Asong.MIDI?x=1"));
		assertTrue(MidiTitleReader.isMidiPath("/music/song.kar"));
		assertTrue(MidiTitleReader.isMidiPath("/music/song.rmi"));
		assertTrue(MidiTitleReader.isMidiPath("/music/song.smf"));
		assertFalse(MidiTitleReader.isMidiPath("/music/song.mp3"));
		assertFalse(MidiTitleReader.isMidiPath("/music/song.wav"));
		assertFalse(MidiTitleReader.isMidiPath(null));
		assertFalse(MidiTitleReader.isMidiPath(""));
	}
}
