package com.xperia64.timidityae.util;

import com.xperia64.timidityae.JNIHandler;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral regression tests for S08 (MidiTitleReader) and S10/S12 (Globals extension/format routing).
 */
public class VerifiedS08S10PathExtensionBehavioralTest {

	private boolean prevOnlyNative;
	private boolean prevNativeMidi;
	private boolean prevNativeMedia;

	@Before
	public void setUp() {
		prevOnlyNative = SettingsStorage.onlyNative;
		prevNativeMidi = SettingsStorage.nativeMidi;
		prevNativeMedia = SettingsStorage.nativeMedia;
		SettingsStorage.onlyNative = false;
		SettingsStorage.nativeMidi = false;
		SettingsStorage.nativeMedia = false;
	}

	@After
	public void tearDown() {
		SettingsStorage.onlyNative = prevOnlyNative;
		SettingsStorage.nativeMidi = prevNativeMidi;
		SettingsStorage.nativeMedia = prevNativeMedia;
	}

	@Test
	public void midiTitleReaderAcceptsLocalPathsContainingHashAndSpaces() {
		assertTrue(MidiTitleReader.isMidiPath("/storage/emulated/0/Music/Nocturne F#.mid"));
		assertTrue(MidiTitleReader.isMidiPath("/storage/emulated/0/Music/Symphony #5.MID"));
		assertTrue(MidiTitleReader.isMidiPath("/storage/emulated/0/Music/日本語 #1 曲.midi"));
		assertTrue(MidiTitleReader.isMidiPath("content://com.android.externalstorage.documents/document/primary%3AMusic%2Fsong.mid?version=1#frag"));
		assertFalse(MidiTitleReader.isMidiPath("/storage/emulated/0/Music/Nocturne F#.mp3"));
	}

	@Test
	public void globalsExtensionAndFormatRoutingHandlesContentUriQueryAndFragment() {
		String uri = "content://com.example.provider/doc/Track.mid?version=2#section";
		assertTrue(Globals.isStoredPlaylistEntry(uri));
		assertTrue(Globals.isPlayablePlaylistEntry(uri));
		assertEquals(".mid", Globals.getFileExtension(uri));
		assertTrue(Globals.isTimidityRenderable(uri));
		assertTrue(Globals.isMidi(uri));
		assertTrue(Globals.isNativeMidiFile(uri));
		assertTrue(Globals.hasSupportedExtension(uri));
		assertEquals(JNIHandler.MediaFormat.FMT_TIMIDITY, Globals.determineFormat(uri));
	}

	@Test
	public void globalsExtensionPreservesLocalHashInFilename() {
		String local = "/storage/emulated/0/Music/Chopin F# minor.mid";
		assertEquals(".mid", Globals.getFileExtension(local));
		assertTrue(Globals.isTimidityRenderable(local));
		assertTrue(Globals.isMidi(local));
		assertEquals(JNIHandler.MediaFormat.FMT_TIMIDITY, Globals.determineFormat(local));
	}

	@Test
	public void midiTitleReaderParsesUtf8ShiftJisAndSkipsPlaceholders() throws Exception {
		byte[] smfTitle = buildSmfWithTrack0Meta03("月光のソナタ".getBytes("Shift_JIS"));
		assertEquals("月光のソナタ", MidiTitleReader.parse(smfTitle));

		byte[] placeholder = buildSmfWithTrack0Meta03("Track #01".getBytes("US-ASCII"));
		assertNull(MidiTitleReader.parse(placeholder));

		byte[] untitled = buildSmfWithTrack0Meta03("  Untitled \r\n".getBytes("US-ASCII"));
		assertNull(MidiTitleReader.parse(untitled));

		// Truncated / malformed header must not throw
		assertNull(MidiTitleReader.parse(new byte[]{'M', 'T', 'h', 'd', 0, 0, 0, 6}));
	}

	private static byte[] buildSmfWithTrack0Meta03(byte[] titleBytes) {
		ByteArrayOutputStream track = new ByteArrayOutputStream();
		track.write(0x00); // delta 0
		track.write(0xFF); // meta
		track.write(0x03); // sequence/track name
		track.write(titleBytes.length);
		track.write(titleBytes, 0, titleBytes.length);
		// End of track
		track.write(0x00);
		track.write(0xFF);
		track.write(0x2F);
		track.write(0x00);
		byte[] trkBytes = track.toByteArray();

		ByteArrayOutputStream smf = new ByteArrayOutputStream();
		// MThd
		smf.write(new byte[]{'M', 'T', 'h', 'd', 0, 0, 0, 6, 0, 1, 0, 1, 0, (byte) 0x78}, 0, 14);
		// MTrk
		smf.write(new byte[]{'M', 'T', 'r', 'k'}, 0, 4);
		smf.write((trkBytes.length >>> 24) & 0xFF);
		smf.write((trkBytes.length >>> 16) & 0xFF);
		smf.write((trkBytes.length >>> 8) & 0xFF);
		smf.write(trkBytes.length & 0xFF);
		smf.write(trkBytes, 0, trkBytes.length);
		return smf.toByteArray();
	}
}
