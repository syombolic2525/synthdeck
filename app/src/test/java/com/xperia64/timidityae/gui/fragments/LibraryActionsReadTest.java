package com.xperia64.timidityae.gui.fragments;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class LibraryActionsReadTest {

	@Rule
	public TemporaryFolder tempFolder = new TemporaryFolder();

	private File writeTpl(String name, String content) throws IOException {
		File tpl = tempFolder.newFile(name);
		try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(tpl), StandardCharsets.UTF_8)) {
			w.write(content);
		}
		return tpl;
	}

	@Test
	public void read_trimsWhitespaceToMatchParsePlist() throws Exception {
		File tpl = writeTpl("trimmed.tpl",
				"  /storage/emulated/0/Music/a.mid  \n"
						+ "\t/storage/emulated/0/Music/b.mid\t\r\n"
						+ "   \n");

		ArrayList<String> rows = LibraryActions.read(tpl);
		assertEquals(Arrays.asList(
				"/storage/emulated/0/Music/a.mid",
				"/storage/emulated/0/Music/b.mid"
		), rows);
	}

	@Test
	public void read_stripsUtf8BomAndSkipsCommentsAndUnsupportedEntries() throws Exception {
		File tpl = writeTpl("filtered.tpl",
				"\uFEFF/storage/emulated/0/Music/first.mid\n"
						+ "# a comment line\n"
						+ "   # indented comment\n"
						+ "/storage/emulated/0/Music/readme.txt\n"
						+ "\n"
						+ "content://com.android.externalstorage.documents/document/primary%3AMIDI%2Fsong.mid\n"
						+ "/storage/emulated/0/Music/\n");

		ArrayList<String> rows = LibraryActions.read(tpl);
		assertEquals(Arrays.asList(
				"/storage/emulated/0/Music/first.mid",
				"content://com.android.externalstorage.documents/document/primary%3AMIDI%2Fsong.mid"
		), rows);
	}

	@Test
	public void read_preservesOrderDuplicatesAndUnicodePaths() throws Exception {
		File tpl = writeTpl("unicode.tpl",
				"/music/新しいフォルダ/曲1.mid\n"
						+ "/music/café.kar\n"
						+ "/music/新しいフォルダ/曲1.mid\n");

		ArrayList<String> rows = LibraryActions.read(tpl);
		assertEquals(Arrays.asList(
				"/music/新しいフォルダ/曲1.mid",
				"/music/café.kar",
				"/music/新しいフォルダ/曲1.mid"
		), rows);
	}

	@Test
	public void read_returnsEmptyListForEmptyFile() throws Exception {
		File tpl = writeTpl("empty.tpl", "");
		assertEquals(Collections.emptyList(), LibraryActions.read(tpl));
	}

	@Test(expected = IOException.class)
	public void read_throwsWhenFileDoesNotExist() throws Exception {
		LibraryActions.read(new File(tempFolder.getRoot(), "does-not-exist.tpl"));
	}

	@Test
	public void title_stripsTplExtensionCaseInsensitively() {
		assertEquals("Favorites", LibraryActions.title(new File("/playlists/Favorites.tpl")));
		assertEquals("Night Mix", LibraryActions.title(new File("/playlists/Night Mix.TPL")));
		assertEquals("plain", LibraryActions.title(new File("/playlists/plain")));
		assertTrue(LibraryActions.title(new File("a.b.tpl")).equals("a.b"));
	}
}
