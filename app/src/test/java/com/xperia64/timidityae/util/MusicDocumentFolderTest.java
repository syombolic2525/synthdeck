package com.xperia64.timidityae.util;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class MusicDocumentFolderTest {

	@Test
	public void derivesParentFolderFromSafDocumentIds() {
		assertEquals("MIDI",
				MusicDocument.folderNameFromDocumentId("primary:TimidityAE/MIDI/song.mid"));
		assertEquals("Subfolder",
				MusicDocument.folderNameFromDocumentId("primary:Music/Subfolder/theme.mid"));
		assertEquals("\u30b2\u30fc\u30e0\u66f2",
				MusicDocument.folderNameFromDocumentId("primary:Music/\u30b2\u30fc\u30e0\u66f2/theme.mid"));
		assertEquals("TimidityAE",
				MusicDocument.folderNameFromDocumentId("primary:TimidityAE/song.mid"));
	}

	@Test
	public void returnsEmptyWhenNoFolderCanBeDerived() {
		assertEquals("", MusicDocument.folderNameFromDocumentId("primary:song.mid"));
		assertEquals("", MusicDocument.folderNameFromDocumentId("primary:/song.mid"));
		assertEquals("", MusicDocument.folderNameFromDocumentId("audio:123"));
		assertEquals("", MusicDocument.folderNameFromDocumentId(""));
		assertEquals("", MusicDocument.folderNameFromDocumentId(null));
	}
}
