package com.xperia64.timidityae.util;

import com.xperia64.timidityae.synth.CfgStudio;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Behavioral regression tests for S15/S17 (SoundfontCatalog CFG parsing & circular source safety),
 * S08 (FileComparator), and S18 (CfgStudio outputName/Table validation).
 */
public class VerifiedS15S17S27StoreAndCatalogBehavioralTest {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void fileComparatorSortsDirectoriesBeforeFilesAndHandlesUnicode() throws Exception {
		File dirB = tmp.newFolder("beta_dir");
		File dirA = tmp.newFolder("alpha_dir");
		File fileZ = tmp.newFile("zeta.mid");
		File fileA = tmp.newFile("alpha.mid");
		File fileJp = tmp.newFile("あいう.mid");

		File[] items = new File[]{fileZ, dirB, fileJp, fileA, dirA};
		Arrays.sort(items, new FileComparator());

		assertTrue(items[0].isDirectory());
		assertTrue(items[1].isDirectory());
		assertEquals("alpha_dir", items[0].getName());
		assertEquals("beta_dir", items[1].getName());
		assertFalse(items[2].isDirectory());
		assertFalse(items[3].isDirectory());
		assertFalse(items[4].isDirectory());
	}

	@Test
	public void soundfontCatalogParsesProgbaseQuotedHashAndCircularSourceSafely() throws Exception {
		File root = tmp.newFolder("cfg_cycle");
		File cfgA = new File(root, "a.cfg");
		File cfgB = new File(root, "b.cfg");

		writeUtf8(cfgA,
				"dir .\n"
				+ "progbase 1\n"
				+ "bank 0\n"
				+ "1 %font \"My Piano #1.sf2\" 0 0 amp=120 pan=left # inline comment\n"
				+ "drumset 1\n"
				+ "36 %font \"My Drums #2.sf2\" 128 0 36 amp=95 pan=center\n"
				+ "source b.cfg\n");
		writeUtf8(cfgB,
				"source a.cfg\n"
				+ "bank 8\n"
				+ "2 %font \"Synth Lead.sf2\" 8 2 amp=110 pan=right\n");

		SoundfontCatalog.CfgSummary summary = SoundfontCatalog.parseCfgFile(cfgA);
		assertNotNull(summary);
		assertEquals(2, summary.melodic.size());
		// progbase 1 shifted program 1 -> 0
		SoundfontCatalog.CfgSummary.PatchDef piano = summary.melodic.get(0);
		assertEquals(0, piano.bank);
		assertEquals(0, piano.program);
		assertEquals("My Piano #1.sf2", piano.targetFile);
		assertEquals(120, piano.amp);
		assertEquals(0, piano.pan);

		// TiMidity shares progbase with b.cfg. Only the destination program is shifted.
		SoundfontCatalog.CfgSummary.PatchDef lead = summary.melodic.get(1);
		assertEquals(8, lead.bank);
		assertEquals(1, lead.program);
		assertEquals(2, lead.sfPreset);
		assertEquals("Synth Lead.sf2", lead.targetFile);
		assertEquals(110, lead.amp);
		assertEquals(127, lead.pan);

		// Drumset 1 with progbase 1 -> kit 0, key 36
		List<SoundfontCatalog.CfgSummary.PatchDef> kit0 = summary.drumsets.get(0);
		assertNotNull(kit0);
		assertEquals(1, kit0.size());
		assertEquals(36, kit0.get(0).program);
		assertEquals("My Drums #2.sf2", kit0.get(0).targetFile);
		assertEquals(64, kit0.get(0).pan);
	}

	@Test
	public void cfgStudioOutputNameRejectsUnsafeCharactersAndHandlesMultiFont() throws Exception {
		assertEquals("MyFont_SC88Pro.cfg", CfgStudio.outputName("MyFont.sf2"));
		assertEquals("MyFont_SC88Pro_3fonts.cfg", CfgStudio.outputName("MyFont.sf2", 3));
		assertEquals("日本語音源_SC88Pro.cfg", CfgStudio.outputName("日本語音源.sf2"));

		String[] invalid = {"#comment.sf2", "bad/name.sf2", "bad\"quote.sf2", "not_sf2.sf3", ".sf2"};
		for (String bad : invalid) {
			try {
				CfgStudio.outputName(bad);
				fail("Expected IOException for invalid name: " + bad);
			} catch (IOException expected) {
				// expected
			}
		}
	}

	private static void writeUtf8(File file, String text) throws IOException {
		try (FileOutputStream fos = new FileOutputStream(file)) {
			fos.write(text.getBytes(StandardCharsets.UTF_8));
		}
	}
}
