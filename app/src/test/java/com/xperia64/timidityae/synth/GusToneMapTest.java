package com.xperia64.timidityae.synth;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * The GUS %font element map the FluidSynth backend uses to reproduce
 * TiMidity's bank resolution: tone bank = MIDI CC0, relative %font references,
 * per-element presets, drum notes and the bank-0 fallback.
 */
public class GusToneMapTest {

	private static File cfg(String text, String name) throws Exception {
		File dir = Files.createTempDirectory("gusmap").toFile();
		File f = new File(dir, name);
		FileOutputStream fos = new FileOutputStream(f);
		fos.write(text.getBytes(StandardCharsets.UTF_8));
		fos.close();
		return f;
	}

	@Test
	public void identityElementUsesTheSameProgram() throws Exception {
		GusToneMap map = GusToneMap.parse(cfg(
				"bank 0\n    0 %font ESFM.SF2 0 0\n    29 %font ESFM.SF2 0 29\n", "ESFM.cfg"));
		assertTrue(map.isMapped());
		assertArrayEquals(new int[]{0, 29}, map.melodic(0, 29));
		assertEquals(8, map.melodicTable().length);
	}

	@Test
	public void elementCanSelectADifferentPreset() throws Exception {
		GusToneMap map = GusToneMap.parse(cfg(
				"bank 0\n    5 %font SGM.sf2 0 3\n", "SGM.cfg"));
		assertArrayEquals(new int[]{0, 3}, map.melodic(0, 5));
	}

	@Test
	public void drumSectionMapsNotesToBank128Presets() throws Exception {
		GusToneMap map = GusToneMap.parse(cfg(
				"drumset 0\n    35 %font ESFM.SF2 128 0 35\n    36 %font ESFM.SF2 128 1 36\n",
				"ESFM.cfg"));
		assertArrayEquals(new int[]{128, 0}, map.drum(0, 35));
		assertArrayEquals(new int[]{128, 1}, map.drum(0, 36));
		assertEquals(8, map.drumTable().length);
	}

	@Test
	public void unknownToneBankFallsBackToBankZero() throws Exception {
		GusToneMap map = GusToneMap.parse(cfg(
				"bank 0\n    29 %font ESFM.SF2 0 29\n", "ESFM.cfg"));
		// rock.mid asks for bank 43 (CC0=0, CC32=43 in GS terms); TiMidity
		// still plays element 29 of tone bank 0.
		assertArrayEquals(new int[]{0, 29}, map.melodic(43, 29));
		assertNull(map.melodic(43, 1));
	}

	@Test
	public void unknownDrumsetFallsBackToDrumsetZero() throws Exception {
		GusToneMap map = GusToneMap.parse(cfg(
				"drumset 0\n    35 %font ESFM.SF2 128 0 35\n", "ESFM.cfg"));
		assertArrayEquals(new int[]{128, 0}, map.drum(127, 35));
		assertNull(map.drum(127, 60));
	}

	@Test
	public void explicitBankKeepsItsOwnElements() throws Exception {
		GusToneMap map = GusToneMap.parse(cfg(
				"bank 0\n    5 %font SGM.sf2 0 5\nbank 1\n    5 %font SGM.sf2 1 20\n",
				"SGM.cfg"));
		assertArrayEquals(new int[]{1, 20}, map.melodic(1, 5));
		assertArrayEquals(new int[]{0, 5}, map.melodic(0, 5));
	}

	@Test
	public void plainSoundfontListIsNotAMap() throws Exception {
		GusToneMap map = GusToneMap.parse(cfg("soundfont \"/data/font.sf2\"\n", "timidity.cfg"));
		assertFalse(map.isMapped());
		assertEquals(0, map.melodicTable().length);
		assertEquals(0, map.drumTable().length);
	}

	@Test
	public void sourcedConfigIsFollowed() throws Exception {
		File dir = Files.createTempDirectory("gusmap").toFile();
		File inner = new File(dir, "ESFM.cfg");
		FileOutputStream fos = new FileOutputStream(inner);
		fos.write("bank 0\n    7 %font ESFM.SF2 0 7\n".getBytes(StandardCharsets.UTF_8));
		fos.close();
		File entry = new File(dir, "timidity.cfg");
		fos = new FileOutputStream(entry);
		fos.write("source ESFM.cfg\n".getBytes(StandardCharsets.UTF_8));
		fos.close();
		GusToneMap map = GusToneMap.parse(entry);
		assertTrue(map.isMapped());
		assertArrayEquals(new int[]{0, 7}, map.melodic(0, 7));
	}

	@Test
	public void quotedNamesWithSpacesAndJapaneseParse() throws Exception {
		GusToneMap map = GusToneMap.parse(cfg(
				"bank 0\n    9 %font \"SF テスト 日本/ESFM.SF2\" 0 11\n", "ESFM.cfg"));
		assertArrayEquals(new int[]{0, 11}, map.melodic(0, 9));
	}
}
