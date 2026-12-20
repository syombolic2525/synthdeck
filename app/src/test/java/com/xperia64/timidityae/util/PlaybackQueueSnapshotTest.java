package com.xperia64.timidityae.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

import java.io.File;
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
}
