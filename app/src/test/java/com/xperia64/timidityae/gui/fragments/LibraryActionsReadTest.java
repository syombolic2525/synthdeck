package com.xperia64.timidityae.gui.fragments;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;

public class LibraryActionsReadTest {

	@Rule
	public TemporaryFolder tempFolder = new TemporaryFolder();

	@Test
	public void read_trimsWhitespaceToMatchParsePlist() throws Exception {
		File tpl = tempFolder.newFile("trimmed.tpl");
		try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(tpl), StandardCharsets.UTF_8)) {
			w.write("  /storage/emulated/0/Music/a.mid  \n");
			w.write("\t/storage/emulated/0/Music/b.mid\t\r\n");
			w.write("   \n");
		}

		ArrayList<String> rows = LibraryActions.read(tpl);
		assertEquals(Arrays.asList(
				"/storage/emulated/0/Music/a.mid",
				"/storage/emulated/0/Music/b.mid"
		), rows);
	}
}
