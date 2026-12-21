package com.xperia64.timidityae.gui;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class PlaylistAdapterDisplayNameTest {
	@Test
	public void savedListMatchesWholePathAndIgnoresDragSuffixAndQueueOrder() {
		java.util.List<String> rows = java.util.Arrays.asList(
				"/a/theme.mid*00000000", "/b/theme.mid*00000001", "/b/two.mid*00000002");
		assertEquals(1, PlaylistAdapter.playbackIndex(rows, false, "/b/theme.mid", 0));
		assertEquals(-1, PlaylistAdapter.playbackIndex(rows, false, "/missing/theme.mid", 1));
		assertEquals(-1, PlaylistAdapter.playbackIndex(rows, true, null, 1));
	}

	@Test
	public void duplicateTracksUseQueuePositionAndSafStagingKeepsTheQueueSlot() {
		java.util.List<String> rows = java.util.Arrays.asList("/a/song.mid", "/a/song.mid");
		assertEquals(1, PlaylistAdapter.playbackIndex(rows, true, "/a/song.mid", 1));
		assertEquals(1, PlaylistAdapter.playbackIndex(rows, false, "/a/song.mid", 1));
		assertEquals(1, PlaylistAdapter.playbackIndex(rows, true, "/cache/saftmp/song.mid", 1));
		assertEquals(0, PlaylistAdapter.playbackIndex(rows, true, "/a/song.mid", -1));
	}

	@Test
	public void stripsLegacyHexSuffixOnlyAndSurvivesAsteriskInParentDir() {
		assertEquals("song.mid", PlaylistAdapter.displayName("/music/game*ost/song.mid"));
		assertEquals("song.mid", PlaylistAdapter.displayName("/music/song.mid*0000001a"));
		assertEquals("star*theme.mid", PlaylistAdapter.displayName("/music/star*theme.mid"));
		assertEquals("star*theme.mid", PlaylistAdapter.displayName("/music/star*theme.mid*deadbeef"));
		assertEquals("", PlaylistAdapter.displayName(null));
	}

	@Test
	public void savedListMatchesSdcardAndStorageAliases() {
		java.util.List<String> rows = java.util.Arrays.asList(
				"/storage/emulated/0/TimidityAE/MIDI/Heart.mid*00000000",
				"/storage/emulated/0/TimidityAE/MIDI/other.mid");
		assertEquals(0, PlaylistAdapter.playbackIndex(rows, false,
				"/sdcard/TimidityAE/MIDI/Heart.mid", -1));
		assertEquals(0, PlaylistAdapter.playbackIndex(rows, false,
				"/mnt/sdcard/TimidityAE/MIDI/Heart.mid", 1));
		assertEquals(-1, PlaylistAdapter.playbackIndex(rows, false,
				"/sdcard/OtherFolder/Heart.mid", -1));
	}

	@Test
	public void safDocumentUrisMatchRawPathsByDocumentIdentity() {
		String raw = "/sdcard/TimidityAE/MIDI/Heart.mid";
		String treeUri = "content://com.android.externalstorage.documents/tree/primary%3ATimidityAE%2FMIDI/document/primary%3ATimidityAE%2FMIDI%2FHeart.mid";
		String plainUri = "content://com.android.externalstorage.documents/document/primary%3ATimidityAE%2FMIDI%2FHeart.mid";
		assertEquals(PlaylistAdapter.externalPathKey(raw), PlaylistAdapter.contentUriKey(treeUri));
		assertEquals(PlaylistAdapter.externalPathKey(raw), PlaylistAdapter.contentUriKey(plainUri));
		String japanese = "content://com.android.externalstorage.documents/document/primary%3ATimidityAE%2FMIDI%2F%E6%9B%B2.mid";
		assertEquals(PlaylistAdapter.externalPathKey("/storage/emulated/0/TimidityAE/MIDI/曲.mid"),
				PlaylistAdapter.contentUriKey(japanese));
	}

	@Test
	public void savedListMatchesSafUriAndPrefersMatchingDuplicateSlot() {
		String treeUri = "content://com.android.externalstorage.documents/tree/primary%3ATimidityAE%2FMIDI/document/primary%3ATimidityAE%2FMIDI%2FHeart.mid";
		String plainUri = "content://com.android.externalstorage.documents/document/primary%3ATimidityAE%2FMIDI%2FHeart.mid";
		java.util.List<String> rows = java.util.Arrays.asList(
				"/sdcard/Other/Heart.mid", plainUri);
		assertEquals(1, PlaylistAdapter.playbackIndex(rows, false, treeUri, -1));
		java.util.List<String> duplicates = java.util.Arrays.asList(
				"/sdcard/TimidityAE/MIDI/Heart.mid",
				"/storage/emulated/0/TimidityAE/MIDI/Heart.mid");
		assertEquals(1, PlaylistAdapter.playbackIndex(duplicates, false, treeUri, 1));
	}

	@Test
	public void externalStoragePathsMatchCaseInsensitively() {
		String rawUpper = "/sdcard/TimidityAE/MIDI/Heart.mid";
		String rawLower = "/storage/emulated/0/timidityae/midi/heart.mid";
		String safLower = "content://com.android.externalstorage.documents/document/primary%3Atimidityae%2Fmidi%2Fheart.mid";
		assertEquals(PlaylistAdapter.externalPathKey(rawUpper), PlaylistAdapter.externalPathKey(rawLower));
		assertEquals(PlaylistAdapter.externalPathKey(rawUpper), PlaylistAdapter.contentUriKey(safLower));
		java.util.List<String> rows = java.util.Arrays.asList(rawUpper, "/sdcard/TimidityAE/MIDI/Other.mid");
		assertEquals(0, PlaylistAdapter.playbackIndex(rows, false, safLower, -1));
		assertEquals(0, PlaylistAdapter.playbackIndex(rows, false, rawLower, -1));
	}
}
