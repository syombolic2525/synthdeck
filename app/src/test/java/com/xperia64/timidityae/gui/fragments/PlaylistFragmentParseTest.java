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
import java.util.Arrays;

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

	@Test
	public void playbackSongUsesOriginalQueueEntryInsteadOfStagedJniPath() {
		ArrayList<String> queue = new ArrayList<>(Arrays.asList(
				"/sdcard/TimidityAE/MIDI/one.mid", "/sdcard/TimidityAE/MIDI/two.mid"));
		assertEquals("/sdcard/TimidityAE/MIDI/two.mid",
				PlaylistFragment.playbackSongForQueue("/cache/staged/two.mid", queue, 1, false));
		assertEquals("/cache/staged/two.mid",
				PlaylistFragment.playbackSongForQueue("/cache/staged/two.mid", queue, 5, false));
		assertEquals("/cache/staged/two.mid",
				PlaylistFragment.playbackSongForQueue("/cache/staged/two.mid", queue, 1, true));
		assertEquals("/fallback.mid",
				PlaylistFragment.playbackSongForQueue("/fallback.mid", null, 0, false));
	}
}
