package com.xperia64.timidityae.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;

public class PlaybackQueueSnapshotTest {

	@After
	public void tearDown() {
		PlaybackQueueSnapshot.clear(null);
	}

	@Test
	public void roundTripsQueueStateIncludingUnicodeAndUriPaths() {
		PlaybackQueueSnapshot.State original = new PlaybackQueueSnapshot.State(
				Arrays.asList(
						"/sdcard/TimidityAE/MIDI/新しいフォルダ (2)/kj_rt22.mid",
						"content://com.android.externalstorage.documents/tree/primary%3AMIDI/document/primary%3AMIDI%2Fsong%202.mid",
						"/sdcard/TimidityAE/MIDI/line\\slash.mid"
				),
				1, 2, 1, 2,
				"/sdcard/TimidityAE/MIDI/新しいフォルダ (2)",
				"Title with\nnewline & \\backslash"
		);

		String raw = PlaybackQueueSnapshot.serialize(original);
		PlaybackQueueSnapshot.State restored = PlaybackQueueSnapshot.parse(raw);

		assertNotNull(restored);
		assertTrue(restored.isValid());
		assertEquals(3, restored.playList.size());
		assertEquals(original.playList, restored.playList);
		assertEquals(1, restored.currSongNumber);
		assertEquals(2, restored.realSongNumber);
		assertEquals(1, restored.shuffleMode);
		assertEquals(2, restored.loopMode);
		assertEquals(original.currFold, restored.currFold);
		assertEquals(original.currTitle, restored.currTitle);
	}

	@Test
	public void clampsOutOfBoundsIndicesAndModes() {
		PlaybackQueueSnapshot.State state = new PlaybackQueueSnapshot.State(
				Arrays.asList("/a.mid", "/b.mid"),
				99, -5, 7, -1, null, null
		);
		assertTrue(state.isValid());
		assertEquals(1, state.currSongNumber);
		assertEquals(0, state.realSongNumber);
		assertEquals(2, state.shuffleMode);
		assertEquals(0, state.loopMode);
	}

	@Test
	public void filtersBlankDirectoryUnsupportedAndZeroByteEntries() throws Exception {
		File empty = File.createTempFile("synthdeck-empty", ".mid");
		try {
			PlaybackQueueSnapshot.State state = new PlaybackQueueSnapshot.State(
					Arrays.asList("", "   ", "/sdcard/", "/missing/song.mid", "#comment", empty.getAbsolutePath()),
					3, 3, 0, 1, null, null
			);
			assertEquals(Arrays.asList("/missing/song.mid"), state.playList);
			assertEquals(0, state.currSongNumber);
		} finally {
			empty.delete();
		}
	}

	@Test
	public void rejectsInvalidOrEmptyPayloads() {
		assertNull(PlaybackQueueSnapshot.parse(null));
		assertNull(PlaybackQueueSnapshot.parse(""));
		assertNull(PlaybackQueueSnapshot.parse("v99\n---\n/a.mid\n"));
		assertNull(PlaybackQueueSnapshot.parse("v1\ncurr=0\n---\n"));

		PlaybackQueueSnapshot.State empty = new PlaybackQueueSnapshot.State(
				Collections.<String>emptyList(), 0, 0, 0, 1, null, null);
		assertFalse(empty.isValid());
		assertEquals("", PlaybackQueueSnapshot.serialize(empty));
	}

	@Test
	public void inMemorySaveLoadAndClearWorkWithoutContext() {
		assertFalse(PlaybackQueueSnapshot.hasSaved(null));
		PlaybackQueueSnapshot.save(null, Arrays.asList("/one.mid", "/two.mid"), 1, 1, 0, 1, "/dir", "Two");
		assertTrue(PlaybackQueueSnapshot.hasSaved(null));

		PlaybackQueueSnapshot.State loaded = PlaybackQueueSnapshot.load(null);
		assertNotNull(loaded);
		assertEquals(2, loaded.playList.size());
		assertEquals(1, loaded.currSongNumber);
		assertEquals("Two", loaded.currTitle);

		PlaybackQueueSnapshot.clear(null);
		assertFalse(PlaybackQueueSnapshot.hasSaved(null));
		assertNull(PlaybackQueueSnapshot.load(null));
	}

	@Test
	public void serializeCapsLargeQueueCenteredAroundCurrAndRebasesIndices() {
		int total = PlaybackQueueSnapshot.MAX_PERSISTED_ENTRIES + 1000;
		ArrayList<String> big = new ArrayList<>(total);
		for (int i = 0; i < total; i++) {
			big.add("/music/track_" + i + ".mid");
		}
		int curr = 1750;
		int real = 1760;
		PlaybackQueueSnapshot.State state = new PlaybackQueueSnapshot.State(
				big, curr, real, 1, 2, "/music", "Track 1750");

		PlaybackQueueSnapshot.State restored = PlaybackQueueSnapshot.parse(PlaybackQueueSnapshot.serialize(state));
		assertNotNull(restored);
		assertEquals(PlaybackQueueSnapshot.MAX_PERSISTED_ENTRIES, restored.playList.size());
		assertEquals(big.get(curr), restored.playList.get(restored.currSongNumber));
		assertEquals(big.get(real), restored.playList.get(restored.realSongNumber));
		assertEquals(1000, restored.currSongNumber);
		assertEquals(1010, restored.realSongNumber);
	}

	@Test
	public void serializeCapsLargeQueueAtStartAndEndBoundaries() {
		int total = PlaybackQueueSnapshot.MAX_PERSISTED_ENTRIES + 500;
		ArrayList<String> big = new ArrayList<>(total);
		for (int i = 0; i < total; i++) {
			big.add("/music/t_" + i + ".mid");
		}

		// Near start: window anchors at 0.
		PlaybackQueueSnapshot.State startState = new PlaybackQueueSnapshot.State(
				big, 12, 15, 0, 1, "/music", "Start");
		PlaybackQueueSnapshot.State startRestored = PlaybackQueueSnapshot.parse(PlaybackQueueSnapshot.serialize(startState));
		assertNotNull(startRestored);
		assertEquals(PlaybackQueueSnapshot.MAX_PERSISTED_ENTRIES, startRestored.playList.size());
		assertEquals(big.get(0), startRestored.playList.get(0));
		assertEquals(12, startRestored.currSongNumber);
		assertEquals(15, startRestored.realSongNumber);

		// Near end: window anchors at total - MAX_PERSISTED_ENTRIES; out-of-window real clamps to 0.
		PlaybackQueueSnapshot.State endState = new PlaybackQueueSnapshot.State(
				big, total - 1, 5, 1, 1, "/music", "End");
		PlaybackQueueSnapshot.State endRestored = PlaybackQueueSnapshot.parse(PlaybackQueueSnapshot.serialize(endState));
		assertNotNull(endRestored);
		assertEquals(PlaybackQueueSnapshot.MAX_PERSISTED_ENTRIES, endRestored.playList.size());
		assertEquals(big.get(total - 1), endRestored.playList.get(endRestored.currSongNumber));
		assertEquals(PlaybackQueueSnapshot.MAX_PERSISTED_ENTRIES - 1, endRestored.currSongNumber);
		assertEquals(0, endRestored.realSongNumber);
	}

	@Test
	public void serializePreservesQueueAtExactCapBoundary() {
		int total = PlaybackQueueSnapshot.MAX_PERSISTED_ENTRIES;
		ArrayList<String> exact = new ArrayList<>(total);
		for (int i = 0; i < total; i++) {
			exact.add("/music/e_" + i + ".mid");
		}
		PlaybackQueueSnapshot.State state = new PlaybackQueueSnapshot.State(
				exact, 500, 1999, 0, 0, "/music", "Exact");
		PlaybackQueueSnapshot.State restored = PlaybackQueueSnapshot.parse(PlaybackQueueSnapshot.serialize(state));
		assertNotNull(restored);
		assertEquals(total, restored.playList.size());
		assertEquals(500, restored.currSongNumber);
		assertEquals(1999, restored.realSongNumber);
		assertEquals(exact.get(0), restored.playList.get(0));
		assertEquals(exact.get(total - 1), restored.playList.get(total - 1));
	}
}
