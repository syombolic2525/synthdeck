package com.xperia64.timidityae.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SynthDeckFolderSetupTest {

	@Test
	public void shouldAutoShowGuideOnlyForFreshNormalUnconfiguredLaunch() {
		assertTrue(SynthDeckFolderSetup.shouldAutoShowGuide(true, false, false, false, false));

		assertFalse("upgrading user must not see auto guide",
				SynthDeckFolderSetup.shouldAutoShowGuide(false, false, false, false, false));
		assertFalse("already shown guide must not re-open",
				SynthDeckFolderSetup.shouldAutoShowGuide(true, true, false, false, false));
		assertFalse("VIEW intent launch must not be interrupted",
				SynthDeckFolderSetup.shouldAutoShowGuide(true, false, true, false, false));
		assertFalse("existing MIDI folder skips auto guide",
				SynthDeckFolderSetup.shouldAutoShowGuide(true, false, false, true, false));
		assertFalse("existing SF library skips auto guide",
				SynthDeckFolderSetup.shouldAutoShowGuide(true, false, false, false, true));
	}

	@Test
	public void needsWrapperFolderDetectsExistingSynthDeckFolder() {
		assertFalse(SynthDeckFolderSetup.needsWrapperFolder("SynthDeck"));
		assertFalse(SynthDeckFolderSetup.needsWrapperFolder("synthdeck"));
		assertFalse(SynthDeckFolderSetup.needsWrapperFolder("  SYNTHDECK  "));

		assertTrue(SynthDeckFolderSetup.needsWrapperFolder("Documents"));
		assertTrue(SynthDeckFolderSetup.needsWrapperFolder("Music"));
		assertTrue(SynthDeckFolderSetup.needsWrapperFolder(""));
		assertTrue(SynthDeckFolderSetup.needsWrapperFolder(null));
	}

	@Test
	public void formatCreatedPathLabelHandlesWrappedAndTrailingSlash() {
		assertEquals("SynthDeck", SynthDeckFolderSetup.formatCreatedPathLabel("SynthDeck", false));
		assertEquals("Documents/SynthDeck", SynthDeckFolderSetup.formatCreatedPathLabel("Documents", true));
		assertEquals("Documents/SynthDeck", SynthDeckFolderSetup.formatCreatedPathLabel("Documents/", true));
		assertEquals("SynthDeck", SynthDeckFolderSetup.formatCreatedPathLabel("", true));
		assertEquals("SynthDeck", SynthDeckFolderSetup.formatCreatedPathLabel(null, false));
	}

	@Test
	public void subfoldersContainStandardLayout() {
		assertArrayEquals(new String[]{"midi", "soundfonts", "playlists"},
				SynthDeckFolderSetup.SUBFOLDERS);
	}
}
