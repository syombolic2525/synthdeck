package com.xperia64.timidityae;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class MusicServiceShuffleIndexTest {
	@Test
	public void resolveValidSongIndex_prefersPrimaryThenFallbackThenZero() {
		assertEquals(2, MusicService.resolveValidSongIndex(2, 0, 5));
		assertEquals(3, MusicService.resolveValidSongIndex(-1, 3, 5));
		assertEquals(1, MusicService.resolveValidSongIndex(9, 1, 5));
		assertEquals(0, MusicService.resolveValidSongIndex(-1, -1, 5));
		assertEquals(0, MusicService.resolveValidSongIndex(8, 7, 5));
		assertEquals(-1, MusicService.resolveValidSongIndex(0, 0, 0));
	}
}
