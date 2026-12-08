package com.xperia64.timidityae.gui;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class PlaylistAdapterDisplayNameTest {

	@Test
	public void stripsLegacyHexSuffixOnlyAndSurvivesAsteriskInParentDir() {
		assertEquals("song.mid", PlaylistAdapter.displayName("/music/game*ost/song.mid"));
		assertEquals("song.mid", PlaylistAdapter.displayName("/music/song.mid*0000001a"));
		assertEquals("star*theme.mid", PlaylistAdapter.displayName("/music/star*theme.mid"));
		assertEquals("star*theme.mid", PlaylistAdapter.displayName("/music/star*theme.mid*deadbeef"));
		assertEquals("", PlaylistAdapter.displayName(null));
	}
}
