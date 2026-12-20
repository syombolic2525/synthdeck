package com.xperia64.timidityae.gui.fragments;

import static org.junit.Assert.assertEquals;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

public class PlaylistFragmentParseTest {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void parsePlistTrimsWhitespaceLikeImport() throws Exception {
		File tpl = tmp.newFile("sample.tpl");
		try (OutputStreamWriter out = new OutputStreamWriter(new FileOutputStream(tpl), StandardCharsets.UTF_8)) {
			out.write("  /storage/emulated/0/Music/song1.mid  \n");
			out.write("\t/storage/emulated/0/Music/song2.kar\r\n");
			out.write("   \n");
		}
		PlaylistFragment frag = new PlaylistFragment();
		ArrayList<String> parsed = frag.parsePlist(tpl.getAbsolutePath());
		assertEquals(2, parsed.size());
		assertEquals("/storage/emulated/0/Music/song1.mid", parsed.get(0));
		assertEquals("/storage/emulated/0/Music/song2.kar", parsed.get(1));
	}
}
