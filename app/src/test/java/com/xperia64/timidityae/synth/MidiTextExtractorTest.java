package com.xperia64.timidityae.synth;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class MidiTextExtractorTest {

	private static byte[] buildSmf(int ppq, byte[]... tracks) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		writeAscii(out, "MThd");
		writeU32(out, 6);
		writeU16(out, tracks.length > 1 ? 1 : 0);
		writeU16(out, tracks.length);
		writeU16(out, ppq);
		for (byte[] trk : tracks) {
			writeAscii(out, "MTrk");
			writeU32(out, trk.length);
			out.write(trk, 0, trk.length);
		}
		return out.toByteArray();
	}

	private static void writeMeta(ByteArrayOutputStream trk, int delta, int type, byte[] payload) {
		writeVarLen(trk, delta);
		trk.write(0xFF);
		trk.write(type & 0xFF);
		writeVarLen(trk, payload.length);
		trk.write(payload, 0, payload.length);
	}

	private static void writeSysEx(ByteArrayOutputStream trk, int delta, byte[] bodyIncludingF7) {
		writeVarLen(trk, delta);
		trk.write(0xF0);
		writeVarLen(trk, bodyIncludingF7.length);
		trk.write(bodyIncludingF7, 0, bodyIncludingF7.length);
	}

	private static void writeEndOfTrack(ByteArrayOutputStream trk) {
		writeMeta(trk, 0, 0x2F, new byte[0]);
	}

	private static void writeAscii(ByteArrayOutputStream out, String s) {
		byte[] b = s.getBytes(StandardCharsets.US_ASCII);
		out.write(b, 0, b.length);
	}

	private static void writeU16(ByteArrayOutputStream out, int v) {
		out.write((v >>> 8) & 0xFF);
		out.write(v & 0xFF);
	}

	private static void writeU32(ByteArrayOutputStream out, int v) {
		out.write((v >>> 24) & 0xFF);
		out.write((v >>> 16) & 0xFF);
		out.write((v >>> 8) & 0xFF);
		out.write(v & 0xFF);
	}

	private static void writeVarLen(ByteArrayOutputStream out, int v) {
		int buf = v & 0x7F;
		while ((v >>>= 7) > 0) {
			buf <<= 8;
			buf |= ((v & 0x7F) | 0x80);
		}
		while (true) {
			out.write(buf & 0xFF);
			if ((buf & 0x80) != 0) buf >>>= 8;
			else break;
		}
	}

	@Test
	public void extractsTitleCopyrightCommentsLyricsAndMarkersWithTempoMap() {
		ByteArrayOutputStream t0 = new ByteArrayOutputStream();
		// 120 BPM = 500,000 us/quarter; at ppq=480, 480 ticks = 500 ms
		writeMeta(t0, 0, 0x51, new byte[]{0x07, (byte) 0xA1, 0x20});
		writeMeta(t0, 0, 0x03, "星降る夜".getBytes(Charset.forName("Windows-31J")));
		writeMeta(t0, 0, 0x02, "(C) 1998 Composer".getBytes(StandardCharsets.US_ASCII));
		writeMeta(t0, 0, 0x01, "SC-88Pro 向けコメント".getBytes(StandardCharsets.UTF_8));
		writeMeta(t0, 480, 0x06, "Intro".getBytes(StandardCharsets.US_ASCII));
		writeMeta(t0, 480, 0x05, "/Hello ".getBytes(StandardCharsets.US_ASCII));
		writeMeta(t0, 480, 0x05, "world\nNext line".getBytes(StandardCharsets.US_ASCII));
		writeEndOfTrack(t0);

		MidiTextExtractor.SongTextData data = MidiTextExtractor.parse(buildSmf(480, t0.toByteArray()));
		assertFalse(data.isEmpty());
		assertEquals(3, data.headers.size());
		assertEquals(MidiTextExtractor.HeaderKind.TITLE, data.headers.get(0).kind);
		assertEquals("星降る夜", data.headers.get(0).decode());
		assertEquals(MidiTextExtractor.HeaderKind.COPYRIGHT, data.headers.get(1).kind);
		assertEquals("(C) 1998 Composer", data.headers.get(1).decode());
		assertEquals(MidiTextExtractor.HeaderKind.COMMENT, data.headers.get(2).kind);
		assertEquals("SC-88Pro 向けコメント", data.headers.get(2).decode());

		List<MidiTextExtractor.LyricLine> lines = data.buildLyricLines();
		assertEquals(3, lines.size());
		assertEquals(500, lines.get(0).startMs);
		assertTrue(lines.get(0).isMarkerOrCue);
		assertEquals("▸ Intro", lines.get(0).text);
		assertEquals(1000, lines.get(1).startMs);
		assertEquals("Hello world", lines.get(1).text);
		assertEquals(1500, lines.get(2).startMs);
		assertEquals("Next line", lines.get(2).text);
	}

	@Test
	public void decodesRolandGsTextAndBitmap16x16() {
		ByteArrayOutputStream t0 = new ByteArrayOutputStream();
		// GS Display Letter: 41 10 45 12 10 00 00 "SynthDeck GS!" <chk> F7
		byte[] msg = "SynthDeck GS!".getBytes(StandardCharsets.US_ASCII);
		ByteArrayOutputStream gsText = new ByteArrayOutputStream();
		gsText.write(new byte[]{0x41, 0x10, 0x45, 0x12, 0x10, 0x00, 0x00}, 0, 7);
		gsText.write(msg, 0, msg.length);
		gsText.write(0x00); // checksum placeholder
		gsText.write(0xF7);
		writeSysEx(t0, 0, gsText.toByteArray());

		// GS 16x16 Bitmap: set top-left (col=0, row=0) -> block 0, y=0, bit 0x10
		// and bottom-right (col=15, row=15) -> block 3, y=15, bit 0x10
		byte[] bmpPayload = new byte[64];
		bmpPayload[0] = 0x10;
		bmpPayload[3 * 16 + 15] = 0x10;
		ByteArrayOutputStream gsBmp = new ByteArrayOutputStream();
		gsBmp.write(new byte[]{0x41, 0x10, 0x45, 0x12, 0x10, 0x01, 0x00}, 0, 7);
		gsBmp.write(bmpPayload, 0, 64);
		gsBmp.write(0x00);
		gsBmp.write(0xF7);
		writeSysEx(t0, 480, gsBmp.toByteArray());
		writeEndOfTrack(t0);

		MidiTextExtractor.SongTextData data = MidiTextExtractor.parse(buildSmf(480, t0.toByteArray()));
		assertTrue(data.hasLcd);
		MidiTextExtractor.LcdState st0 = data.lcdStateAt(0);
		assertEquals(MidiTextExtractor.LcdSystem.GS, st0.system);
		assertEquals("SynthDeck GS!", st0.decodeText());

		MidiTextExtractor.LcdState st1 = data.lcdStateAt(600);
		assertEquals(MidiTextExtractor.LcdSystem.GS, st1.system);
		assertNotNull(st1.bitmapRows);
		assertEquals(1 << 15, st1.bitmapRows[0]);
		assertEquals(1, st1.bitmapRows[15]);
	}

	@Test
	public void decodesYamahaXgTextWithOffsetAndBitmap16x16() {
		ByteArrayOutputStream t0 = new ByteArrayOutputStream();
		// XG Display Letter: 43 10 4C 06 00 00 "Hello XG" F7
		ByteArrayOutputStream xgText1 = new ByteArrayOutputStream();
		xgText1.write(new byte[]{0x43, 0x10, 0x4C, 0x06, 0x00, 0x00}, 0, 6);
		writeAscii(xgText1, "Hello XG");
		xgText1.write(0xF7);
		writeSysEx(t0, 0, xgText1.toByteArray());

		// XG 16x16 Bitmap: 43 10 4C 07 00 00 <48 bytes> F7
		// Set (col=0, row=0) -> block 0, y=0, bit 0x40; (col=15, row=15) -> block 2, y=15, bit 0x20
		byte[] xgBmpPayload = new byte[48];
		xgBmpPayload[0] = 0x40;
		xgBmpPayload[2 * 16 + 15] = 0x20;
		ByteArrayOutputStream xgBmp = new ByteArrayOutputStream();
		xgBmp.write(new byte[]{0x43, 0x10, 0x4C, 0x07, 0x00, 0x00}, 0, 6);
		xgBmp.write(xgBmpPayload, 0, 48);
		xgBmp.write(0xF7);
		writeSysEx(t0, 240, xgBmp.toByteArray());
		writeEndOfTrack(t0);

		MidiTextExtractor.SongTextData data = MidiTextExtractor.parse(buildSmf(480, t0.toByteArray()));
		assertTrue(data.hasLcd);
		MidiTextExtractor.LcdState st = data.lcdStateAt(300);
		assertEquals(MidiTextExtractor.LcdSystem.XG, st.system);
		assertEquals("Hello XG", st.decodeText());
		assertNotNull(st.bitmapRows);
		assertEquals(1 << 15, st.bitmapRows[0]);
		assertEquals(1, st.bitmapRows[15]);
	}

	@Test
	public void parsesKarFormatHeaderAndLines() {
		ByteArrayOutputStream t0 = new ByteArrayOutputStream();
		writeMeta(t0, 0, 0x01, "@KMIDI KARAOKE FILE".getBytes(StandardCharsets.US_ASCII));
		writeMeta(t0, 0, 0x01, "@TSample Karaoke".getBytes(StandardCharsets.US_ASCII));
		writeMeta(t0, 0, 0x01, "@LENG".getBytes(StandardCharsets.US_ASCII));
		writeMeta(t0, 480, 0x01, "/La ".getBytes(StandardCharsets.US_ASCII));
		writeMeta(t0, 240, 0x01, "la ".getBytes(StandardCharsets.US_ASCII));
		writeMeta(t0, 240, 0x01, "\\Second line".getBytes(StandardCharsets.US_ASCII));
		writeEndOfTrack(t0);

		MidiTextExtractor.SongTextData data = MidiTextExtractor.parse(buildSmf(480, t0.toByteArray()));
		assertTrue(data.hasTimedLyrics());
		assertEquals(2, data.headers.size());
		assertEquals("Sample Karaoke", data.headers.get(0).decode());
		List<MidiTextExtractor.LyricLine> lines = data.buildLyricLines();
		assertEquals(2, lines.size());
		assertEquals("La la", lines.get(0).text);
		assertEquals("Second line", lines.get(1).text);
	}

	@Test
	public void classifiesSystemMemosSeparatelyFromHumanNotes() {
		assertTrue(MidiTextExtractor.isSystemMemo("GS Reset"));
		assertTrue(MidiTextExtractor.isSystemMemo("control track"));
		assertTrue(MidiTextExtractor.isSystemMemo("Created with Cakewalk Pro Audio"));
		assertTrue(MidiTextExtractor.isSystemMemo("Domino v1.43"));
		assertTrue(MidiTextExtractor.isSystemMemo("LoopStart"));
		assertTrue(MidiTextExtractor.isSystemMemo("----"));
		assertTrue(MidiTextExtractor.isSystemMemo("120 BPM"));
		assertTrue(MidiTextExtractor.isSystemMemo("<REVERB MACRO>"));
		assertTrue(MidiTextExtractor.isSystemMemo("****** REVERB *******"));
		assertFalse(MidiTextExtractor.isSystemMemo("SC-88Pro 向けコメント"));
		assertFalse(MidiTextExtractor.isSystemMemo("Intro"));
		assertFalse(MidiTextExtractor.isSystemMemo("Arranged by Taro Yamada"));

		// Instrumental MIDI (no 0x05 lyrics): timed 0x01 setup texts and markers stay in collapsed notes, not karaoke lines
		ByteArrayOutputStream t0 = new ByteArrayOutputStream();
		writeMeta(t0, 0, 0x01, "GS Reset".getBytes(StandardCharsets.US_ASCII));
		writeMeta(t0, 0, 0x01, "Created with Domino".getBytes(StandardCharsets.US_ASCII));
		writeMeta(t0, 120, 0x01, "<REVERB MACRO>".getBytes(StandardCharsets.US_ASCII));
		writeMeta(t0, 480, 0x06, "LoopStart".getBytes(StandardCharsets.US_ASCII));
		writeMeta(t0, 960, 0x06, "サビ".getBytes(StandardCharsets.UTF_8));
		writeEndOfTrack(t0);

		MidiTextExtractor.SongTextData data = MidiTextExtractor.parse(buildSmf(480, t0.toByteArray()));
		assertTrue(data.buildLyricLines().isEmpty());
		List<String> notes = data.collectEmbeddedNotes();
		assertEquals(5, notes.size());
		assertTrue(notes.contains("<REVERB MACRO>"));
		assertTrue(notes.contains("サビ"));
	}

	@Test
	public void standaloneSlashLyricEventBreaksLine() {
		ByteArrayOutputStream t0 = new ByteArrayOutputStream();
		writeMeta(t0, 0, 0x05, "First ".getBytes(StandardCharsets.US_ASCII));
		writeMeta(t0, 240, 0x05, "line".getBytes(StandardCharsets.US_ASCII));
		writeMeta(t0, 240, 0x05, "/".getBytes(StandardCharsets.US_ASCII));
		writeMeta(t0, 240, 0x05, "Second line".getBytes(StandardCharsets.US_ASCII));
		writeEndOfTrack(t0);

		MidiTextExtractor.SongTextData data = MidiTextExtractor.parse(buildSmf(480, t0.toByteArray()));
		List<MidiTextExtractor.LyricLine> lines = data.buildLyricLines();
		assertEquals(2, lines.size());
		assertEquals("First line", lines.get(0).text);
		assertEquals("Second line", lines.get(1).text);
	}

	@Test
	public void handlesInvalidAndEmptyDataSafely() {
		assertTrue(MidiTextExtractor.parse(null).isEmpty());
		assertTrue(MidiTextExtractor.parse(new byte[0]).isEmpty());
		assertTrue(MidiTextExtractor.parse("not a midi file".getBytes(StandardCharsets.UTF_8)).isEmpty());
	}

	@Test
	public void capsHeaderItemsAtMaxHeaders() {
		ByteArrayOutputStream t0 = new ByteArrayOutputStream();
		for (int i = 0; i < 1200; i++) {
			writeMeta(t0, 0, 0x01, ("Header " + i).getBytes(StandardCharsets.US_ASCII));
		}
		writeEndOfTrack(t0);

		MidiTextExtractor.SongTextData data = MidiTextExtractor.parse(buildSmf(480, t0.toByteArray()));
		assertEquals(1024, data.headers.size());
	}

	@Test
	public void scopesKaraokeDetectionStrictlyPerTrack() {
		ByteArrayOutputStream t0 = new ByteArrayOutputStream();
		writeMeta(t0, 0, 0x01, "@KMIDI KARAOKE FILE".getBytes(StandardCharsets.US_ASCII));
		writeMeta(t0, 0, 0x01, "@TSample".getBytes(StandardCharsets.US_ASCII));
		writeMeta(t0, 480, 0x01, "/Kar line".getBytes(StandardCharsets.US_ASCII));
		writeEndOfTrack(t0);

		ByteArrayOutputStream t1 = new ByteArrayOutputStream();
		writeMeta(t1, 0, 0x03, "Strings".getBytes(StandardCharsets.US_ASCII));
		writeMeta(t1, 240, 0x01, "Unrelated track memo".getBytes(StandardCharsets.US_ASCII));
		writeEndOfTrack(t1);

		MidiTextExtractor.SongTextData data = MidiTextExtractor.parse(buildSmf(480, t0.toByteArray(), t1.toByteArray()));
		int karCount = 0;
		int textCount = 0;
		for (MidiTextExtractor.TimedEvent ev : data.events) {
			if (ev.kind == MidiTextExtractor.EventKind.KARAOKE) karCount++;
			if (ev.kind == MidiTextExtractor.EventKind.TEXT) textCount++;
		}
		assertEquals(1, karCount);
		assertEquals(1, textCount);
		List<MidiTextExtractor.LyricLine> lines = data.buildLyricLines();
		assertEquals(1, lines.size());
		assertEquals("Kar line", lines.get(0).text);
	}
}
