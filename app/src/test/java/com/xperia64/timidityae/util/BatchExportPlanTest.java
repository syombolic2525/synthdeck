package com.xperia64.timidityae.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/**
 * The batch exporter picks files and names destinations with these helpers;
 * both rules are visible to the user, so they are pinned here.
 */
public class BatchExportPlanTest {
	@Test
	public void longUnicodeNamesRemainValidAfterDeduplication() {
		String name = new String(new char[119]).replace('\0', 'a') + "🎵.mid";
		String wide = new String(new char[119]).replace('\0', '夜') + ".mid";
		for (String wav : BatchExportPlan.wavNamesFor(java.util.Arrays.asList(name, wide, wide))) {
			assertTrue(java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(wav));
			assertTrue(wav.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 255);
		}
	}

	@Test
	public void acceptsEverythingTimidityCanRender() {
		assertTrue(BatchExportPlan.isExportable("song.mid"));
		assertTrue(BatchExportPlan.isExportable("song.MIDI"));
		assertTrue(BatchExportPlan.isExportable("song.kar"));
		assertTrue(BatchExportPlan.isExportable("module.xm"));
		assertTrue(BatchExportPlan.isExportable("track.mod"));
		assertTrue(BatchExportPlan.isExportable("track.smf"));
	}

	@Test
	public void rejectsNonMidiAndMissingNames() {
		assertFalse(BatchExportPlan.isExportable("cover.mp3"));
		assertFalse(BatchExportPlan.isExportable("voice.wav"));
		assertFalse(BatchExportPlan.isExportable("readme.txt"));
		assertFalse(BatchExportPlan.isExportable("noextension"));
		assertFalse(BatchExportPlan.isExportable(null));
	}

	@Test
	public void wavNameKeepsTheBaseName() {
		assertEquals("song.wav", BatchExportPlan.wavNameFor("song.mid"));
		assertEquals("My Song.wav", BatchExportPlan.wavNameFor("My Song.midi"));
	}

	@Test
	public void wavNameStripsDirectoriesAndIllegalCharacters() {
		assertEquals("song.wav", BatchExportPlan.wavNameFor("folder/song.mid"));
		assertEquals("a_b_c.wav", BatchExportPlan.wavNameFor("a:b?c.mid"));
		assertEquals("track.wav", BatchExportPlan.wavNameFor("   .mid"));
	}

	@Test
	public void duplicateInputsGetUniqueOutputNames() {
		List<String> names = BatchExportPlan.wavNamesFor(
				Arrays.asList("a.mid", "a.mid", "A.mid", "b.mid"));
		// Comparison is case-insensitive, the returned name keeps the case.
		assertEquals(Arrays.asList("a.wav", "a-2.wav", "A-3.wav", "b.wav"), names);
	}
}
