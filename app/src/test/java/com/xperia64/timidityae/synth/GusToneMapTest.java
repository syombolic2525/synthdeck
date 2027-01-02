package com.xperia64.timidityae.synth;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

import com.xperia64.timidityae.util.TextDecoder;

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
	public void sourcedDrumsetDoesNotTakeOverParentMelodicSection() throws Exception {
		File root = cfg("bank 8\nsource kit.cfg\n5 %font Lead.sf2 8 5\n", "root.cfg");
		Files.write(new File(root.getParentFile(), "kit.cfg").toPath(),
				"drumset 2\n36 %font Kit.sf2 128 0 36\n".getBytes(StandardCharsets.UTF_8));
		GusToneMap map = GusToneMap.parse(root);
		assertArrayEquals(new int[]{128, 0}, map.drum(2, 36));
		assertArrayEquals(new int[]{8, 5}, map.melodic(8, 5));
		assertNull(map.drum(2, 5));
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

	@Test
	public void esfm4AmpPanTabCommentsAndSfontIdTableParse() throws Exception {
		File dir = Files.createTempDirectory("gusmap_esfm4").toFile();
		File esfmSf2 = new File(dir, "ESFM.SF2");
		esfmSf2.createNewFile();
		File otherSf2 = new File(dir, "8Rock11e.sf2");
		otherSf2.createNewFile();
		File cfgFile = new File(dir, "ESFM_4.cfg");
		try (FileOutputStream fos = new FileOutputStream(cfgFile)) {
			fos.write(("bank 0\n"
					+ "    0 %font \"ESFM.SF2\" 0 0 amp=131\t# Grand Piano\n"
					+ "    40 %font \"ESFM.SF2\" 0 40 amp=448 pan=-50\t# Violin\n"
					+ "    41 %font \"ESFM.SF2\" 0 41 amp=1500 pan=right\n"
					+ "    42 %font \"ESFM.SF2\" 0 42 pan=left\n"
					+ "    43 %font \"ESFM.SF2\" 0 43 pan=center\n"
					+ "    44 %font \"ESFM.SF2\" 0 44 pan=100\n"
					+ "drumset 0\n"
					+ "    35 %font \"ESFM.SF2\" 128 0 35 amp=185\t# Kick\n"
					+ "    38 %font \"ESFM.SF2\" 128 0 38 amp=220 pan=-100\n").getBytes(StandardCharsets.UTF_8));
		}

		GusToneMap map = GusToneMap.parse(cfgFile);
		assertTrue(map.isMapped());
		assertEquals(1000, map.maxAmp());

		GusToneMap.Mapping p0 = map.melodicEntry(0, 0);
		assertEquals(131, p0.amp);
		assertEquals(-1, p0.pan);
		assertEquals(esfmSf2.getCanonicalPath(), p0.sfFile.getCanonicalPath());

		GusToneMap.Mapping p40 = map.melodicEntry(0, 40);
		assertEquals(448, p40.amp);
		assertEquals(31, p40.pan); // native pan=-50 maps to 5000 / 157

		GusToneMap.Mapping p41 = map.melodicEntry(0, 41);
		assertEquals(1000, p41.amp);
		assertEquals(127, p41.pan);

		assertEquals(0, map.melodicEntry(0, 42).pan);
		assertEquals(64, map.melodicEntry(0, 43).pan);
		assertEquals(127, map.melodicEntry(0, 44).pan);

		GusToneMap.Mapping d35 = map.drumEntry(0, 35);
		assertEquals(128, d35.sfBank);
		assertEquals(0, d35.sfPreset);
		assertEquals(185, d35.amp);
		assertEquals(-1, d35.pan);
		assertEquals(esfmSf2.getCanonicalPath(), d35.sfFile.getCanonicalPath());

		GusToneMap.Mapping d38 = map.drumEntry(0, 38);
		assertEquals(220, d38.amp);
		assertEquals(0, d38.pan);

		Map<String, Integer> sfontIds = new HashMap<>();
		sfontIds.put(esfmSf2.getAbsolutePath(), 1);
		sfontIds.put(otherSf2.getAbsolutePath(), 2);

		int[] mel = map.melodicTable(sfontIds);
		assertEquals(6 * GusToneMap.ENTRY_STRIDE, mel.length);
		// Entry 0: {toneBank=0, prog=0, sfBank=0, sfPreset=0, sfontId=1, amp=131, pan=-1, sfKey=-1}
		assertEquals(0, mel[0]);
		assertEquals(0, mel[1]);
		assertEquals(0, mel[2]);
		assertEquals(0, mel[3]);
		assertEquals(1, mel[4]);
		assertEquals(131, mel[5]);
		assertEquals(-1, mel[6]);
		assertEquals(-1, mel[7]);

		int[] drm = map.drumTable(sfontIds);
		assertEquals(2 * GusToneMap.ENTRY_STRIDE, drm.length);
		// Drum 35: {drumset=0, note=35, sfBank=128, sfPreset=0, sfontId=1, amp=185, pan=-1, sfKey=35}
		assertEquals(0, drm[0]);
		assertEquals(35, drm[1]);
		assertEquals(128, drm[2]);
		assertEquals(0, drm[3]);
		assertEquals(1, drm[4]);
		assertEquals(185, drm[5]);
		assertEquals(-1, drm[6]);
		assertEquals(35, drm[7]);

		// Unknown SoundFont maps to sfontId = -1
		int[] unresolved = map.drumTable(new HashMap<String, Integer>());
		assertEquals(-1, unresolved[4]);
	}

	@Test
	public void hashInsideQuotedFilenameIsPreservedWhileTabCommentIsStripped() throws Exception {
		GusToneMap map = GusToneMap.parse(cfg(
				"bank 0\n    5 %font \"my #1.sf2\" 0 5 amp=210\t# inline tab comment\n",
				"quoted.cfg"));
		GusToneMap.Mapping m = map.melodicEntry(0, 5);
		assertEquals("my #1.sf2", m.sfFile.getName());
		assertEquals(210, m.amp);
	}

	@Test
	public void utf8BomIsStrippedOnLineOne() throws Exception {
		GusToneMap map = GusToneMap.parse(cfg(
				"\uFEFFbank 0\n    3 %font ESFM.SF2 0 12\n",
				"bom.cfg"));
		assertTrue(map.isMapped());
		assertArrayEquals(new int[]{0, 12}, map.melodic(0, 3));
	}

	@Test
	public void decodeAutoIgnoresLyricOverrideForUtf8AndShiftJis() throws Exception {
		File dir = Files.createTempDirectory("gusmap_enc").toFile();
		File sf = new File(dir, "日本語テスト.sf2");
		sf.createNewFile();

		File utf8Cfg = new File(dir, "utf8.cfg");
		try (FileOutputStream fos = new FileOutputStream(utf8Cfg)) {
			fos.write("bank 0\n    1 %font \"日本語テスト.sf2\" 0 1\n".getBytes(StandardCharsets.UTF_8));
		}
		File sjisCfg = new File(dir, "sjis.cfg");
		try (FileOutputStream fos = new FileOutputStream(sjisCfg)) {
			fos.write("bank 0\n    2 %font \"日本語テスト.sf2\" 0 2\n".getBytes(Charset.forName("Shift_JIS")));
		}

		String initialMode = TextDecoder.getOverrideMode();
		try {
			while (!"Shift_JIS".equals(TextDecoder.getOverrideMode())) {
				TextDecoder.cycleOverrideMode();
			}
			GusToneMap u = GusToneMap.parse(utf8Cfg);
			assertEquals(sf.getCanonicalPath(), u.melodicEntry(0, 1).sfFile.getCanonicalPath());

			while (!"UTF-8".equals(TextDecoder.getOverrideMode())) {
				TextDecoder.cycleOverrideMode();
			}
			GusToneMap s = GusToneMap.parse(sjisCfg);
			assertEquals(sf.getCanonicalPath(), s.melodicEntry(0, 2).sfFile.getCanonicalPath());
		} finally {
			while (!initialMode.equals(TextDecoder.getOverrideMode())) {
				TextDecoder.cycleOverrideMode();
			}
		}
	}

	@Test
	public void windowsBackslashesAndDrivePrefixesResolveToExistingFiles() throws Exception {
		File dir = Files.createTempDirectory("gusmap_win").toFile();
		File sub = new File(dir, "patches");
		sub.mkdirs();
		File esfm = new File(dir, "ESFM.SF2");
		esfm.createNewFile();
		File subFont = new File(sub, "SubFont.sf2");
		subFont.createNewFile();

		File cfgFile = new File(dir, "win.cfg");
		try (FileOutputStream fos = new FileOutputStream(cfgFile)) {
			fos.write(("bank 0\n"
					+ "    0 %font \"C:\\Users\\user\\Desktop\\ESFM.SF2\" 0 0\n"
					+ "    1 %font \"patches\\SubFont.sf2\" 0 1\n").getBytes(StandardCharsets.UTF_8));
		}

		GusToneMap map = GusToneMap.parse(cfgFile);
		assertEquals(esfm.getCanonicalPath(), map.melodicEntry(0, 0).sfFile.getCanonicalPath());
		assertEquals(subFont.getCanonicalPath(), map.melodicEntry(0, 1).sfFile.getCanonicalPath());
	}

	@Test
	public void midTokenApostropheDoesNotSwallowComments() throws Exception {
		GusToneMap map = GusToneMap.parse(cfg(
				"bank 0\n"
						+ "    4 %font Bob's.sf2 0 4 amp=150 # trailing comment\n"
						+ "    5 %font \"Bob's #2.sf2\" 0 5 amp=175 # second comment\n",
				"apostrophe.cfg"));
		GusToneMap.Mapping m4 = map.melodicEntry(0, 4);
		assertEquals("Bob's.sf2", m4.sfFile.getName());
		assertEquals(150, m4.amp);
		GusToneMap.Mapping m5 = map.melodicEntry(0, 5);
		assertEquals("Bob's #2.sf2", m5.sfFile.getName());
		assertEquals(175, m5.amp);
	}

	@Test
	public void mapIdBankInlineBankAndProgbaseAreParsed() throws Exception {
		GusToneMap map = GusToneMap.parse(cfg(
				"drumset 0\n"
						+ "    35 %font ESFM.SF2 128 0 35\n"
						+ "bank sc88pro 2\n"
						+ "    10 %font ESFM.SF2 2 10\n"
						+ "bank 3 11 %font ESFM.SF2 3 11\n"
						+ "progbase 1\n"
						+ "bank 4\n"
						+ "    1 %font ESFM.SF2 4 0\n",
				"extension.cfg"));
		assertArrayEquals(new int[]{2, 10}, map.melodic(2, 10));
		assertNull(map.drum(0, 10));
		assertArrayEquals(new int[]{3, 11}, map.melodic(3, 11));
		assertArrayEquals(new int[]{4, 0}, map.melodic(4, 0));
	}

	@Test
	public void extensionCopyDrumsetAndCopyBankDuplicateAndAllowOverrides() throws Exception {
		GusToneMap map = GusToneMap.parse(cfg(
				"bank 0\n"
						+ "    0 %font ESFM.SF2 0 0\n"
						+ "    1 %font ESFM.SF2 0 1\n"
						+ "bank 8\n"
						+ "#@extension copybank 0 # inherit bank 0\n"
						+ "    1 %font ESFM.SF2 8 1\n"
						+ "drumset 0\n"
						+ "    35 %font ESFM.SF2 128 0 35\n"
						+ "    38 %font ESFM.SF2 128 0 38\n"
						+ "drumset 16\n"
						+ "#extension copydrumset 0\n"
						+ "    38 %font ESFM.SF2 128 16 40\n",
				"copy.cfg"));
		assertArrayEquals(new int[]{0, 0}, map.melodic(8, 0));
		assertArrayEquals(new int[]{8, 1}, map.melodic(8, 1));
		assertArrayEquals(new int[]{128, 0}, map.drum(16, 35));
		assertEquals(35, map.drumEntry(16, 35).sfKey);
		assertArrayEquals(new int[]{128, 16}, map.drum(16, 38));
		assertEquals(40, map.drumEntry(16, 38).sfKey);
	}

	@Test
	public void melodicBank128StaysMelodicAndDrumKeynoteIsStored() throws Exception {
		GusToneMap map = GusToneMap.parse(cfg(
				"bank 0\n"
						+ "    120 %font SGM.sf2 128 0\n"
						+ "drumset 0\n"
						+ "    54 %font ESFM.SF2 128 0 64\n"
						+ "    55 %font ESFM.SF2 128 0\n",
				"bank128.cfg"));
		assertArrayEquals(new int[]{128, 0}, map.melodic(0, 120));
		assertNull(map.drum(0, 120));
		assertEquals(-1, map.melodicEntry(0, 120).sfKey);

		GusToneMap.Mapping d54 = map.drumEntry(0, 54);
		assertEquals(64, d54.sfKey);
		assertEquals(-1, map.drumEntry(0, 55).sfKey);
		int[] drm = map.drumTable(new HashMap<String, Integer>());
		assertEquals(2 * GusToneMap.ENTRY_STRIDE, drm.length);
		assertEquals(64, drm[7]);
		assertEquals(-1, drm[GusToneMap.ENTRY_STRIDE + 7]);
	}

	@Test
	public void dirInheritanceAndMultiArgSourceWorkAcrossSourcedConfigs() throws Exception {
		File dir = Files.createTempDirectory("gusmap_dir").toFile();
		File instDir = new File(dir, "inst");
		File subCfgDir = new File(dir, "sub");
		instDir.mkdirs();
		subCfgDir.mkdirs();

		File sfA = new File(instDir, "A.sf2");
		File sfB = new File(instDir, "B.sf2");
		sfA.createNewFile();
		sfB.createNewFile();

		File childA = new File(subCfgDir, "a.cfg");
		try (FileOutputStream fos = new FileOutputStream(childA)) {
			fos.write("bank 0\n    0 %font A.sf2 0 0\n".getBytes(StandardCharsets.UTF_8));
		}
		File childB = new File(subCfgDir, "b.cfg");
		try (FileOutputStream fos = new FileOutputStream(childB)) {
			fos.write("bank 0\n    1 %font B.sf2 0 1\n".getBytes(StandardCharsets.UTF_8));
		}
		File root = new File(dir, "timidity.cfg");
		try (FileOutputStream fos = new FileOutputStream(root)) {
			fos.write("dir inst\nsource sub/a.cfg sub/b.cfg\n".getBytes(StandardCharsets.UTF_8));
		}

		GusToneMap map = GusToneMap.parse(root);
		assertEquals(sfA.getCanonicalPath(), map.melodicEntry(0, 0).sfFile.getCanonicalPath());
		assertEquals(sfB.getCanonicalPath(), map.melodicEntry(0, 1).sfFile.getCanonicalPath());
	}

	@Test
	public void copydrumsetUsesRawDrumsetIndexMatchingTimidity() throws Exception {
		GusToneMap map = GusToneMap.parse(cfg(
				"progbase 1\n"
						+ "drumset 2\n"
						+ "    36 %font ESFM.SF2 128 0 36\n"
						+ "drumset 9\n"
						+ "#extension copydrumset 1\n"
						+ "drumset 10\n"
						+ "#extension copydrumset 2\n",
				"progbase_drum.cfg"));
		// With progbase 1, drumset 2 -> internal 1, drumset 9 -> internal 8, drumset 10 -> internal 9.
		// Internal drumset 0 stays empty so fallback cannot mask a wrong copy.
		// Matching timidity.c:1569, #extension copydrumset uses the raw internal drumset index without subtracting progbase.
		assertArrayEquals(new int[]{128, 0}, map.drum(8, 36));
		assertNull(map.drum(9, 36));
	}

	@Test
	public void flattenWithNonEmptySfontIdsSkipsUnresolvedSoundfonts() throws Exception {
		File dir = Files.createTempDirectory("gusmap_filter").toFile();
		File present = new File(dir, "present.sf2");
		present.createNewFile();
		File cfgFile = new File(dir, "filter.cfg");
		try (FileOutputStream fos = new FileOutputStream(cfgFile)) {
			fos.write(("bank 0\n"
					+ "    0 %font present.sf2 0 0\n"
					+ "    1 %font missing.sf2 0 1\n").getBytes(StandardCharsets.UTF_8));
		}
		GusToneMap map = GusToneMap.parse(cfgFile);
		Map<String, Integer> loaded = new HashMap<>();
		loaded.put(present.getCanonicalPath(), 7);
		int[] mel = map.melodicTable(loaded);
		assertEquals(GusToneMap.ENTRY_STRIDE, mel.length);
		assertEquals(0, mel[1]);
		assertEquals(7, mel[4]);
	}

	@Test
	public void readCfgTextRejectsOversizedFile() throws Exception {
		File dir = Files.createTempDirectory("gusmap_big").toFile();
		File big = new File(dir, "oversized.cfg");
		try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(big, "rw")) {
			raf.setLength((long) GusToneMap.MAX_CFG_BYTES + 16L);
		}
		assertNull(GusToneMap.readCfgText(big));
	}

	@Test
	public void alternateMapIdsDoNotClobberStandardMappingsAndFallbackWhenMissing() throws Exception {
		GusToneMap map = GusToneMap.parse(cfg(
				"bank 0\n"
						+ "    0 %font ESFM.SF2 0 0\n"
						+ "    1 %font ESFM.SF2 0 1\n"
						+ "bank sc88pro 0\n"
						+ "    4 %font ESFM.SF2 3 4\n"
						+ "bank 8\n"
						+ "    0 %font ESFM.SF2 8 0\n"
						+ "bank gm2 0\n"
						+ "    0 %font GM2.SF2 1 50\n"
						+ "    2 %font GM2.SF2 1 52\n"
						+ "bank gm2 8\n"
						+ "#extension copybank 0\n"
						+ "    0 %font GM2.SF2 8 50\n"
						+ "bank xg 0\n"
						+ "    1 %font XG.SF2 2 60\n"
						+ "    3 %font XG.SF2 2 63\n",
				"multimap.cfg"));

		// Standard/GS/sc88pro mappings must not be overwritten by later gm2/xg sections.
		assertArrayEquals(new int[]{0, 0}, map.melodic(0, 0));
		assertArrayEquals(new int[]{0, 1}, map.melodic(0, 1));
		assertArrayEquals(new int[]{3, 4}, map.melodic(0, 4));
		assertArrayEquals(new int[]{8, 0}, map.melodic(8, 0));
		assertEquals("", map.melodicEntry(0, 0).mapId);
		assertEquals("sc88pro", map.melodicEntry(0, 4).mapId);

		// Alternate mapid entries remain usable as fallbacks when no standard entry exists.
		assertArrayEquals(new int[]{1, 52}, map.melodic(0, 2));
		assertArrayEquals(new int[]{2, 63}, map.melodic(0, 3));
		assertEquals("gm2", map.melodicEntry(0, 2).mapId);
		assertEquals("xg", map.melodicEntry(0, 3).mapId);

		// Native last-wins table must emit alternate mapid entries before standard entries.
		int[] tbl = map.melodicTable();
		int lastBank0Prog0SfBank = -1;
		int lastBank0Prog0SfPreset = -1;
		for (int i = 0; i < tbl.length; i += 4) {
			if (tbl[i] == 0 && tbl[i + 1] == 0) {
				lastBank0Prog0SfBank = tbl[i + 2];
				lastBank0Prog0SfPreset = tbl[i + 3];
			}
		}
		assertEquals(0, lastBank0Prog0SfBank);
		assertEquals(0, lastBank0Prog0SfPreset);
	}
}
