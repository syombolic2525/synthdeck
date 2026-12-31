package com.xperia64.timidityae.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;

/**
 * Pure-Java unit tests for SF2 {@code phdr} preset enumeration and TiMidity {@code .cfg}
 * candidate parsing used by live per-channel external SoundFont/CFG swapping.
 */
public class SoundfontCatalogTest {

	@Rule
	public TemporaryFolder temp = new TemporaryFolder();

	@Test
	public void vaultLinksResolveOnlyInsideTheirOwnStage() throws Exception {
		File root = temp.newFolder("stage").getCanonicalFile();
		File other = temp.newFolder("other").getCanonicalFile();
		File real = temp.newFile("real.sf2");
		File link = new File(root, "8MbGM_Enhanced18.sf2");
		try {
			Files.createSymbolicLink(link.toPath(), real.toPath());
		} catch (java.nio.file.FileSystemException ex) {
			if (File.separatorChar != '\\') throw ex;
			org.junit.Assume.assumeNoException("Windows symlink privilege unavailable", ex);
		}
		List<File> dirs = Collections.singletonList(root);
		assertEquals(link, SoundfontCatalog.resolveInDirs(link.getName(), dirs, root));
		// Windows File.getCanonicalPath does not dereference symlinks.
		if (link.getCanonicalFile().equals(real.getCanonicalFile())) {
			assertNull(SoundfontCatalog.resolveInDirs(link.getName(), dirs, null));
			assertNull(SoundfontCatalog.resolveInDirs(link.getName(), dirs, other));
		}
		Files.createSymbolicLink(new File(root, "snare.pat").toPath(), real.toPath());
		assertEquals("snare.pat", SoundfontCatalog.resolveInDirs("snare", dirs, root).getName());
		Files.createSymbolicLink(new File(root, "escape").toPath(), other.toPath());
		Files.write(new File(other, "outside.sf2").toPath(), new byte[]{1});
		if (new File(root, "escape").getCanonicalFile().equals(other))
			assertNull(SoundfontCatalog.resolveInDirs("escape/outside.sf2", dirs, root));
		assertNull(SoundfontCatalog.resolveInDirs("../other/outside.sf2", dirs, root));
	}

	@Test
	public void listSf2PresetsReadsAllHeadersAndSkipsTerminator() throws Exception {
		byte[] sf2 = buildSyntheticSf2(
				new Object[]{"Grand Piano", 0, 0},
				new Object[]{"Bright Piano", 1, 0},
				new Object[]{"Honky Var", 0, 8},
				new Object[]{"Standard Kit", 0, 128},
				new Object[]{"EOP", 0, 0}
		);
		List<SoundfontInfo.PresetEntry> entries = SoundfontInfo.listSf2Presets(new ByteArrayInputStream(sf2));
		assertEquals(4, entries.size());
		assertEquals("Grand Piano", entries.get(0).name);
		assertEquals(0, entries.get(0).bank);
		assertEquals(0, entries.get(0).preset);

		assertEquals("Honky Var", entries.get(2).name);
		assertEquals(8, entries.get(2).bank);
		assertEquals(0, entries.get(2).preset);

		assertEquals("Standard Kit", entries.get(3).name);
		assertEquals(128, entries.get(3).bank);
		assertEquals(0, entries.get(3).preset);
	}

	@Test
	public void documentIncludesApplyInOrderBeforeMixerOverrides() {
		SoundfontCatalog.CfgSummary summary = SoundfontCatalog.parseCfgText(
				"bank 0\n0 first.pat\nsource sub/base.cfg\n1 final.pat\n",
				ref -> SoundfontCatalog.parseCfgText("bank 0\n0 base.pat\n1 base.pat\n"));
		assertEquals(2, summary.melodic.size());
		assertEquals("sub/base.pat", summary.melodic.get(0).targetFile);
		assertEquals("final.pat", summary.melodic.get(1).targetFile);
	}

	@Test
	public void numericPanZeroIsCenterAndOutOfRangeIsNotAPan() {
		SoundfontCatalog.CfgSummary summary = SoundfontCatalog.parseCfgText(
				"bank 0\n0 a.pat pan=0\n1 b.pat pan=101\n");
		assertEquals(64, summary.melodic.get(0).pan);
		assertEquals(-1, summary.melodic.get(1).pan);
	}

	@Test
	public void inlinePatchesUseTheirOwnBankOnlyForThatLine() {
		SoundfontCatalog.CfgSummary summary = SoundfontCatalog.parseCfgText(
				"progbase 1\nbank 3\n"
				+ "bank gs 8 5 %font \"Lead A.sf2\" 8 4 amp=95\n"
				+ "drumset 2 36 %font Kit.sf2 128 0 37\n"
				+ "6 %font Strings.sf2 0 5\n");
		assertEquals(2, summary.melodic.size());
		SoundfontCatalog.CfgSummary.PatchDef lead = summary.melodic.get(0);
		assertEquals(8, lead.bank);
		assertEquals(4, lead.program);
		assertEquals("Lead A.sf2", lead.targetFile);
		assertEquals(95, lead.amp);
		assertEquals(3, summary.melodic.get(1).bank);
		assertEquals(5, summary.melodic.get(1).program);
		assertEquals(36, summary.drumsets.get(1).get(0).program);
		assertEquals(37, summary.drumsets.get(1).get(0).sfKey);
	}

	@Test
	public void parseCfgTextExtractsSoundfontPercentFontGusPatAndDrumset() {
		String cfg = ""
				+ "dir patches\n"
				+ "soundfont \"FluidR3_GM.sf2\"\n"
				+ "bank 0\n"
				+ "0 %font \"SC-55.sf2\" 0 0 amp=115 pan=left\n"
				+ "24 guitar.pat amp=90 pan=center note=60\n"
				+ "bank 8\n"
				+ "0 %font \"SC-55.sf2\" 8 0\n"
				+ "drumset 0\n"
				+ "36 %font \"Drums.sf2\" 128 0 36 amp=120\n"
				+ "38 snare.pat pan=right\n";

		SoundfontCatalog.CfgSummary sum = SoundfontCatalog.parseCfgText(cfg);
		assertEquals(1, sum.dirs.size());
		assertEquals("patches", sum.dirs.get(0));
		assertEquals(1, sum.soundfontRefs.size());
		assertEquals("FluidR3_GM.sf2", sum.soundfontRefs.get(0));

		assertEquals(3, sum.melodic.size());
		SoundfontCatalog.CfgSummary.PatchDef p0 = sum.melodic.get(0);
		assertEquals(0, p0.bank);
		assertEquals(0, p0.program);
		assertEquals(SoundfontCatalog.KIND_SF2, p0.kind);
		assertEquals("SC-55.sf2", p0.targetFile);
		assertEquals(115, p0.amp);
		assertEquals(0, p0.pan);

		SoundfontCatalog.CfgSummary.PatchDef p1 = sum.melodic.get(1);
		assertEquals(24, p1.program);
		assertEquals(SoundfontCatalog.KIND_GUS_PAT, p1.kind);
		assertEquals("guitar.pat", p1.targetFile);
		assertEquals(90, p1.amp);
		assertEquals(64, p1.pan);
		assertEquals(60, p1.note);

		assertTrue(sum.drumsets.containsKey(0));
		List<SoundfontCatalog.CfgSummary.PatchDef> kit0 = sum.drumsets.get(0);
		assertEquals(2, kit0.size());
		assertEquals(36, kit0.get(0).program);
		assertEquals(SoundfontCatalog.KIND_SF2, kit0.get(0).kind);
		assertEquals(36, kit0.get(0).sfKey);
		assertEquals(38, kit0.get(1).program);
		assertEquals(SoundfontCatalog.KIND_GUS_PAT, kit0.get(1).kind);
		assertEquals(127, kit0.get(1).pan);
	}

	private static byte[] buildSyntheticSf2(Object[]... records) throws Exception {
		ByteArrayOutputStream phdr = new ByteArrayOutputStream();
		for (Object[] r : records) {
			byte[] rec = new byte[38];
			byte[] nameBytes = ((String) r[0]).getBytes(StandardCharsets.ISO_8859_1);
			System.arraycopy(nameBytes, 0, rec, 0, Math.min(20, nameBytes.length));
			int preset = (Integer) r[1];
			int bank = (Integer) r[2];
			rec[20] = (byte) (preset & 0xFF);
			rec[21] = (byte) ((preset >> 8) & 0xFF);
			rec[22] = (byte) (bank & 0xFF);
			rec[23] = (byte) ((bank >> 8) & 0xFF);
			phdr.write(rec);
		}
		byte[] phdrBytes = phdr.toByteArray();

		ByteArrayOutputStream pdta = new ByteArrayOutputStream();
		pdta.write("pdta".getBytes(StandardCharsets.US_ASCII));
		pdta.write("phdr".getBytes(StandardCharsets.US_ASCII));
		writeLe32(pdta, phdrBytes.length);
		pdta.write(phdrBytes);
		byte[] pdtaBytes = pdta.toByteArray();

		ByteArrayOutputStream sdta = new ByteArrayOutputStream();
		sdta.write("sdta".getBytes(StandardCharsets.US_ASCII));
		sdta.write("smpl".getBytes(StandardCharsets.US_ASCII));
		writeLe32(sdta, 4);
		sdta.write(new byte[4]);
		byte[] sdtaBytes = sdta.toByteArray();

		ByteArrayOutputStream body = new ByteArrayOutputStream();
		body.write("sfbk".getBytes(StandardCharsets.US_ASCII));
		body.write("LIST".getBytes(StandardCharsets.US_ASCII));
		writeLe32(body, sdtaBytes.length);
		body.write(sdtaBytes);
		body.write("LIST".getBytes(StandardCharsets.US_ASCII));
		writeLe32(body, pdtaBytes.length);
		body.write(pdtaBytes);
		byte[] bodyBytes = body.toByteArray();

		ByteArrayOutputStream riff = new ByteArrayOutputStream();
		riff.write("RIFF".getBytes(StandardCharsets.US_ASCII));
		writeLe32(riff, bodyBytes.length);
		riff.write(bodyBytes);
		return riff.toByteArray();
	}

	private static void writeLe32(ByteArrayOutputStream out, int v) {
		out.write(v & 0xFF);
		out.write((v >> 8) & 0xFF);
		out.write((v >> 16) & 0xFF);
		out.write((v >> 24) & 0xFF);
	}

	@Test
	public void includesShareProgramBaseButKeepSeparateBankSections() throws Exception {
		File dir = temp.newFolder("cfg-base");
		File root = new File(dir, "root.cfg");
		writeUtf8(root, "progbase 1\nbank 3\nsource child.cfg\n0 after.pat\n");
		writeUtf8(new File(dir, "child.cfg"), "bank 8\n1 inside.pat\nprogbase 0\n");
		SoundfontCatalog.CfgSummary sum = SoundfontCatalog.parseCfgFile(root);
		assertEquals(2, sum.melodic.size());
		assertEquals(8, sum.melodic.get(0).bank);
		assertEquals(0, sum.melodic.get(0).program);
		assertEquals(3, sum.melodic.get(1).bank);
		assertEquals(0, sum.melodic.get(1).program);
	}

	@Test
	public void parseCfgFileSupportsDiamondIncludesAndQuotedSpaces() throws Exception {
		File dir = temp.newFolder("cfg_diamond");
		File shared = new File(dir, "shared.cfg");
		File aCfg = new File(dir, "a.cfg");
		File bCfg = new File(dir, "b.cfg");
		File rootCfg = new File(dir, "root.cfg");
		writeUtf8(shared, "soundfont \"My Synth Font.sf2\"\nbank 0\n0 %font \"My Synth Font.sf2\" 0 0\n");
		writeUtf8(aCfg, "source shared.cfg\n");
		writeUtf8(bCfg, "source shared.cfg\n");
		writeUtf8(rootCfg, "source a.cfg\nsource b.cfg\n");

		SoundfontCatalog.CfgSummary sum = SoundfontCatalog.parseCfgFile(rootCfg);
		assertTrue(sum != null);
		assertEquals(1, sum.soundfontRefs.size());
		assertEquals("My Synth Font.sf2", sum.soundfontRefs.get(0));
		assertEquals(1, sum.melodic.size());
	}

	@Test
	public void findRenamedCfgSourceFindsUniqueStructuralMatchAndRejectsAmbiguity() throws Exception {
		File dir = temp.newFolder("cfg_rename");
		File other = new File(dir, "other.cfg");
		File renamed = new File(dir, "renamed.cfg");
		File twin = new File(dir, "twin.cfg");
		writeUtf8(other, "bank 0\n1 %font \"piano.sf2\" 0 0\n");
		writeUtf8(renamed, "bank 0\n0 %font \"piano.sf2\" 0 0\n");
		writeUtf8(twin, "bank 0\n0 %font \"piano.sf2\" 0 0\n");

		List<SoundfontCatalog.SourceItem> sources = new java.util.ArrayList<>();
		sources.add(new SoundfontCatalog.SourceItem(
				other.getAbsolutePath(), "other.cfg", true, false, true, other.length()));
		sources.add(new SoundfontCatalog.SourceItem(
				renamed.getAbsolutePath(), "renamed.cfg", true, false, true, renamed.length()));

		SoundfontCatalog.SourceItem found = SoundfontCatalog.findRenamedCfgSource(
				null, sources, false, SoundfontCatalog.KIND_SF2,
				"piano.sf2", 0, 0, 0, 0, "old.cfg");
		assertTrue(found != null);
		assertEquals(renamed.getAbsolutePath(), found.ref);

		// Two cfg files containing the same patch make the renamed match ambiguous.
		sources.add(new SoundfontCatalog.SourceItem(
				twin.getAbsolutePath(), "twin.cfg", true, false, true, twin.length()));
		assertNull(SoundfontCatalog.findRenamedCfgSource(
				null, sources, false, SoundfontCatalog.KIND_SF2,
				"piano.sf2", 0, 0, 0, 0, "old.cfg"));
	}

	@Test
	public void findRenamedCfgSourceDisambiguatesByClosestOriginalName() throws Exception {
		File dir = temp.newFolder("cfg_rename_sgm");
		File sgm = new File(dir, "SGM-V2.01_SC88Pro.cfg");
		File fourFonts = new File(dir, "SC88Pro_4fonts_StdDrums.cfg");
		writeUtf8(sgm, "bank 0\n101 %font \"SGM-V2.01.sf2\" 0 101 amp=40\n");
		writeUtf8(fourFonts, "bank 0\n101 %font \"SGM-V2.01.sf2\" 0 101 amp=30\n");

		List<SoundfontCatalog.SourceItem> sources = new java.util.ArrayList<>();
		sources.add(new SoundfontCatalog.SourceItem(
				sgm.getAbsolutePath(), "SGM-V2.01_SC88Pro.cfg", true, false, true, sgm.length()));
		sources.add(new SoundfontCatalog.SourceItem(
				fourFonts.getAbsolutePath(), "SC88Pro_4fonts_StdDrums.cfg", true, false, true, fourFonts.length()));

		SoundfontCatalog.SourceItem found = SoundfontCatalog.findRenamedCfgSource(
				null, sources, false, SoundfontCatalog.KIND_SF2,
				"SGM-V2.01.sf2", 0, 101, 0, 101,
				"SGM-V2.01_S23_SC88Pro.cfg");
		assertTrue(found != null);
		assertEquals(sgm.getAbsolutePath(), found.ref);
	}

	@Test
	public void findRenamedCfgSourceRejectsDifferentTargetSf2EvenAtSameBankPreset() throws Exception {
		File dir = temp.newFolder("cfg_diff_target");
		File unrelated = new File(dir, "OtherSynth.cfg");
		writeUtf8(unrelated, "bank 0\n0 %font \"FontB.sf2\" 0 0\ndrumset 0\n36 %font \"DrumB.sf2\" 128 0 36\n");

		List<SoundfontCatalog.SourceItem> sources = new java.util.ArrayList<>();
		sources.add(new SoundfontCatalog.SourceItem(
				unrelated.getAbsolutePath(), "OtherSynth.cfg", true, false, true, unrelated.length()));

		// Melodic (0,0) with FontA.sf2 must NOT match FontB.sf2
		assertNull(SoundfontCatalog.findRenamedCfgSource(
				null, sources, false, SoundfontCatalog.KIND_SF2,
				"FontA.sf2", 0, 0, 0, 0, "OtherSynth_old.cfg"));

		// Whole drumset (cfgEntryKind == 3) with DrumA.sf2 must NOT match DrumB.sf2
		assertNull(SoundfontCatalog.findRenamedCfgSource(
				null, sources, true, 3,
				"DrumA.sf2", 0, 0, 128, 0, "OtherSynth_old.cfg"));
	}

	@Test
	public void resolveUniqueByRefDecodesPercentEncodedSafUris() {
		SoundfontCatalog.SourceItem a = new SoundfontCatalog.SourceItem(
				"content://com.android.externalstorage.documents/document/primary%3Aa%2Fbank.sf2",
				"bank.sf2", false, false, true, 100);
		SoundfontCatalog.SourceItem b = new SoundfontCatalog.SourceItem(
				"content://com.android.externalstorage.documents/document/primary%3Ab%2Fbank.sf2",
				"bank.sf2", false, false, true, 100);
		java.util.Map<String, List<SoundfontCatalog.SourceItem>> byLower = new java.util.HashMap<>();
		byLower.put("bank.sf2", java.util.Arrays.asList(a, b));

		SoundfontCatalog.SourceItem resolved = SoundfontCatalog.resolveUniqueByRef(byLower, "b/bank.sf2", false);
		assertEquals(b, resolved);
	}

	@Test
	public void decodePercentPreservesSurrogatePairs() {
		assertEquals("🎵 Font.sf2", SoundfontCatalog.decodePercent("🎵%20Font.sf2"));
	}

	@Test
	public void findRenamedCfgSourcePreservesColonInRegularFilenameAndStripsDocumentIdPrefix() throws Exception {
		File dir = temp.newFolder("cfg_colon");
		File cfgClock = new File(dir, "Clock.cfg");
		File cfgZero = new File(dir, "Zero.cfg");
		writeUtf8(cfgClock, "bank 0\n0 %font \"12:00.sf2\" 0 0\n");
		writeUtf8(cfgZero, "bank 0\n0 %font \"00.sf2\" 0 0\n");

		List<SoundfontCatalog.SourceItem> sources = new java.util.ArrayList<>();
		sources.add(new SoundfontCatalog.SourceItem(
				cfgClock.getAbsolutePath(), "Clock.cfg", true, false, true, cfgClock.length()));
		sources.add(new SoundfontCatalog.SourceItem(
				cfgZero.getAbsolutePath(), "Zero.cfg", true, false, true, cfgZero.length()));

		SoundfontCatalog.SourceItem foundClock = SoundfontCatalog.findRenamedCfgSource(
				null, sources, false, SoundfontCatalog.KIND_SF2,
				"12:00.sf2", 0, 0, 0, 0, "Old.cfg");
		assertEquals(cfgClock.getAbsolutePath(), foundClock.ref);

		SoundfontCatalog.SourceItem foundZero = SoundfontCatalog.findRenamedCfgSource(
				null, sources, false, SoundfontCatalog.KIND_SF2,
				"00.sf2", 0, 0, 0, 0, "Old.cfg");
		assertEquals(cfgZero.getAbsolutePath(), foundZero.ref);

		File cfgFoo = new File(dir, "Foo.cfg");
		writeUtf8(cfgFoo, "bank 0\n0 %font \"Foo.sf2\" 0 0\n");
		SoundfontCatalog.SourceItem foundSaf = SoundfontCatalog.findRenamedCfgSource(
				null, java.util.Collections.singletonList(new SoundfontCatalog.SourceItem(
						cfgFoo.getAbsolutePath(), "Foo.cfg", true, false, true, cfgFoo.length())),
				false, SoundfontCatalog.KIND_SF2,
				"content://com.android.externalstorage.documents/document/primary%3AFoo.sf2",
				0, 0, 0, 0, "Old.cfg");
		assertEquals(cfgFoo.getAbsolutePath(), foundSaf.ref);
	}

	private static void writeUtf8(File f, String text) throws Exception {
		try (FileOutputStream fos = new FileOutputStream(f)) {
			fos.write(text.getBytes(StandardCharsets.UTF_8));
		}
	}
}
