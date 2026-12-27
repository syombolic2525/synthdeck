package com.xperia64.timidityae.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The config side of the SoundFont pipeline: a user's .cfg names its fonts
 * relative to itself ("%font ESFM.SF2 0 0"), so the parser that finds those
 * names is what decides whether the library staging works at all.
 */
public class SoundfontVaultCfgTest {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void gusElementFormIsRecognised() {
		List<String> refs = SoundfontVault.referencedFiles("bank 0\n    0 %font ESFM.SF2 0 0\n");
		assertEquals(1, refs.size());
		assertEquals("ESFM.SF2", refs.get(0));
	}

	@Test
	public void plainDirectiveFormsAreRecognised() {
		List<String> refs = SoundfontVault.referencedFiles(
				"source ESFM.cfg\ntrysource other.cfg\nsoundfont big.sf2\n%sample s.wav\n");
		assertTrue(refs.contains("ESFM.cfg"));
		assertTrue(refs.contains("other.cfg"));
		assertTrue(refs.contains("big.sf2"));
		assertTrue(refs.contains("s.wav"));
	}

	@Test
	public void numericArgumentsAreNotFiles() {
		assertTrue(SoundfontVault.referencedFiles("bank 0\ndrumset 128\n").isEmpty());
	}

	@Test
	public void barePatchFilesInElementLinesAreFound() {
		List<String> refs = SoundfontVault.referencedFiles("bank 0\n  5 my.pat\n");
		assertEquals(1, refs.size());
		assertEquals("my.pat", refs.get(0));
	}

	@Test
	public void commentsAndInlineCommentsAreIgnored() {
		assertTrue(SoundfontVault.referencedFiles("# source hidden.cfg\n").isEmpty());
		List<String> refs = SoundfontVault.referencedFiles("source real.cfg # source fake.cfg\n");
		assertEquals(1, refs.size());
		assertEquals("real.cfg", refs.get(0));
	}

	@Test
	public void tabInlineCommentsAreStrippedAndQuotedHashPreserved() {
		List<String> refs = SoundfontVault.referencedFiles(
				"source real.cfg\t# source fake.cfg\n"
						+ "bank 0\n"
						+ "    0 %font \"ESFM #1.SF2\" 0 0 amp=131\t# comment with fake.sf2\n");
		assertEquals(2, refs.size());
		assertEquals("real.cfg", refs.get(0));
		assertEquals("ESFM #1.SF2", refs.get(1));
	}

	@Test
	public void quotedNamesSurviveSpacesAndJapanese() {
		String[] tok = SoundfontVault.tokenize("source \"SF テスト 日本/test.cfg\"");
		assertEquals(2, tok.length);
		assertEquals("source", tok[0]);
		assertEquals("SF テスト 日本/test.cfg", tok[1]);
	}

	@Test
	public void duplicatesAreCollapsed() {
		List<String> refs = SoundfontVault.referencedFiles("    0 %font ESFM.SF2 0 0\n    1 %font ESFM.SF2 0 1\n");
		assertEquals(1, refs.size());
	}

	@Test
	public void bomBankMapExtensionAndMultiSourceAreHandled() {
		String cfg = "\uFEFFbank sc88pro 2\n"
				+ "#extension copydrumset 0\n"
				+ "#@extension copybank 1\n"
				+ "drumset 128\n"
				+ "source first.cfg second.cfg\n"
				+ "bank 0 0 %font inline.sf2 0 0\n"
				+ "default fallback.pat\n";
		List<String> refs = SoundfontVault.referencedFiles(cfg);
		assertFalse(refs.contains("sc88pro"));
		assertFalse(refs.contains("copydrumset"));
		assertFalse(refs.contains("copybank"));
		assertTrue(refs.contains("first.cfg"));
		assertTrue(refs.contains("second.cfg"));
		assertTrue(refs.contains("inline.sf2"));
		assertTrue(refs.contains("fallback.pat"));
		assertEquals(4, refs.size());
	}

	@Test
	public void midTokenApostropheDoesNotOpenQuoteMode() {
		String line = "0 %font Bob's.sf2 0 0 # trailing comment fake.sf2";
		List<String> refs = SoundfontVault.referencedFiles(line);
		assertEquals(1, refs.size());
		assertEquals("Bob's.sf2", refs.get(0));

		String[] tok = SoundfontVault.tokenize(SoundfontVault.stripInlineComment(line));
		assertEquals(5, tok.length);
		assertEquals("Bob's.sf2", tok[2]);
	}

	@Test
	public void decodeAutoIgnoresLyricOverrideMode() {
		String originalOverride = TextDecoder.getOverrideMode();
		try {
			// Force lyric mode to Shift_JIS, then decode UTF-8 config bytes.
			while (!"Shift_JIS".equals(TextDecoder.getOverrideMode())) {
				TextDecoder.cycleOverrideMode();
			}
			String japanese = "音源テスト.cfg";
			byte[] utf8 = japanese.getBytes(StandardCharsets.UTF_8);
			assertEquals(japanese, TextDecoder.decodeAuto(utf8, 0, utf8.length));

			// Force lyric mode to UTF-8, then decode Shift_JIS config bytes.
			while (!"UTF-8".equals(TextDecoder.getOverrideMode())) {
				TextDecoder.cycleOverrideMode();
			}
			byte[] sjis = japanese.getBytes(Charset.forName("Shift_JIS"));
			assertEquals(japanese, TextDecoder.decodeAuto(sjis, 0, sjis.length));
			assertEquals("UTF-8", TextDecoder.getOverrideMode());
		} finally {
			while (!originalOverride.equals(TextDecoder.getOverrideMode())) {
				TextDecoder.cycleOverrideMode();
			}
		}
	}

	@Test
	public void soundfontInfoStripsBomAndInlineComments() {
		String cfg = "\uFEFF# %font commented_bom.sf2 0 0\n"
				+ "bank 0\n"
				+ "    0 piano.pat # %font fake_in_comment.sf2 0 0\n"
				+ "    1 %font \"my %font.sf2\" 0 1 # comment\n"
				+ "    2 %font real.sf2 0 2\n";
		byte[] bytes = cfg.getBytes(StandardCharsets.UTF_8);
		assertEquals(2, SoundfontInfo.countCfgFonts(bytes, bytes.length));
	}

	@Test
	public void safeForCfgRejectsDollarAndMixedQuotes() {
		assertTrue(SoundfontVault.isSafeForCfg("/storage/emulated/0/Soundfonts/Bob's.sf2"));
		assertFalse(SoundfontVault.isSafeForCfg("/storage/emulated/0/My$Fonts/test.sf2"));
		assertFalse(SoundfontVault.isSafeForCfg("/storage/emulated/0/a\"b'c.sf2"));
	}

	@Test
	public void cfgStagingDestinationRejectsTraversalAndAbsolutePaths() throws Exception {
		File rootDir = tmp.newFolder("staging");
		assertEquals(new File(rootDir, "nested/SGM-V2.01.sf2"),
				SoundfontVault.cfgStagingDestination(rootDir, "nested/SGM-V2.01.sf2"));
		assertNull(SoundfontVault.cfgStagingDestination(rootDir, "../outside.sf2"));
		assertNull(SoundfontVault.cfgStagingDestination(rootDir, "nested/../outside.sf2"));
		assertNull(SoundfontVault.cfgStagingDestination(rootDir, "..\\outside.sf2"));
		assertNull(SoundfontVault.cfgStagingDestination(rootDir, "/outside.sf2"));
		assertNull(SoundfontVault.cfgStagingDestination(rootDir, "C:/outside.sf2"));
	}

	@Test
	public void stageCfgTreeHandlesNestedSourceWindowsPathsDirInheritanceAndStaleCleanup() throws Exception {
		File rootDir = tmp.newFolder("sf-cfg-root");
		// Place a stale file in rootDir that is not in the new manifest.
		File stale = new File(rootDir, "stale_old.sf2");
		assertTrue(stale.createNewFile());

		final List<SoundfontVault.Entry> lib = new ArrayList<>();
		lib.add(new SoundfontVault.Entry("mem://izumo", "configs/izumo.cfg", "izumo.cfg", 100));
		lib.add(new SoundfontVault.Entry("mem://88prod", "configs/sub/88prod.cfg", "88prod.cfg", 100));
		lib.add(new SoundfontVault.Entry("mem://esfm", "ESFM.SF2", "ESFM.SF2", 1000));
		lib.add(new SoundfontVault.Entry("mem://kick", "gsdrum00/kick2.pat", "kick2.pat", 500));
		lib.add(new SoundfontVault.Entry("mem://otherkick", "other/kick2.pat", "kick2.pat", 500));

		final Map<String, byte[]> contents = new HashMap<>();
		contents.put("mem://izumo", ("\uFEFF#extension copydrumset 0\n"
				+ "dir \"C:\\timidity\\gsdrum00\"\n"
				+ "source \"sub\\88prod.cfg\"\n"
				+ "bank 0\n"
				+ "0 %font \"C:\\Users\\user\\SoundFonts\\ESFM.SF2\" 0 0 amp=120\n"
				+ "1 %font \"C:\\Users\\user\\SoundFonts\\ESFM.SF2\" 0 1\n"
				+ "2 %font ..\\ESFM.SF2 0 2\n")
				.getBytes(StandardCharsets.UTF_8));
		contents.put("mem://88prod", ("drumset 0\n"
				+ "36 kick2.pat pan=-100\n"
				+ "0 %font ..\\..\\ESFM.SF2 128 0 35\n"
				+ "dir ../../other\n"
				+ "37 kick2.pat pan=100\n")
				.getBytes(Charset.forName("Shift_JIS")));

		Map<String, Integer> placements = new HashMap<>();
		Map<String, Integer> resolutions = new HashMap<>();
		SoundfontVault.CfgStagingBackend backend = new SoundfontVault.CfgStagingBackend() {
			@Override
			public byte[] readConfigBytes(String sourceKey) {
				return contents.get(sourceKey);
			}

			@Override
			public String configRelDir(String sourceKey) {
				for (SoundfontVault.Entry e : lib) {
					if (e.uri.equals(sourceKey)) {
						int slash = e.relativePath.lastIndexOf('/');
						return slash > 0 ? e.relativePath.substring(0, slash) : "";
					}
				}
				return "";
			}

			@Override
			public String configFileName(String sourceKey) {
				for (SoundfontVault.Entry e : lib) {
					if (e.uri.equals(sourceKey)) return e.name;
				}
				return "config.cfg";
			}

			@Override
			public SoundfontVault.StagedTarget resolveRef(String sourceKey, String cfgRelDir,
					List<String> activeDirs, String ref, boolean isConfigRef) {
				resolutions.merge(ref, 1, Integer::sum);
				SoundfontVault.Entry m = SoundfontVault.findEntry(lib, cfgRelDir, activeDirs, ref);
				if (m == null) return null;
				return new SoundfontVault.StagedTarget(m.uri, m.relativePath, m.uri,
						isConfigRef || SoundfontVault.isCfgName(m.name));
			}

			@Override
			public boolean placeTarget(File dir, String stagedRelPath, SoundfontVault.StagedTarget target) {
				placements.merge(stagedRelPath, 1, Integer::sum);
				try {
					File out = new File(dir, stagedRelPath);
					File parent = out.getParentFile();
					if (parent != null && !parent.isDirectory()) parent.mkdirs();
					Files.write(out.toPath(), ("stub:" + stagedRelPath).getBytes(StandardCharsets.US_ASCII));
					return true;
				} catch (Exception e) {
					return false;
				}
			}
		};

		String stagedPath = SoundfontVault.stageCfgTree(rootDir, "mem://izumo", backend);
		assertNotNull(stagedPath);
		File stagedRootCfg = new File(stagedPath);
		assertTrue(stagedRootCfg.isFile());
		assertFalse("Stale file should be purged", stale.exists());

		String rootText = new String(Files.readAllBytes(stagedRootCfg.toPath()), StandardCharsets.UTF_8);
		assertFalse("BOM must be stripped", rootText.startsWith("\uFEFF"));
		assertTrue("#extension preserved", rootText.contains("#extension copydrumset 0"));
		assertTrue("Windows dir commented out", rootText.contains("# dir \"C:\\timidity\\gsdrum00\""));
		assertTrue("Nested source rewritten cleanly", rootText.contains("source sub/88prod.cfg"));
		assertTrue("Windows ESFM rewritten to relative POSIX path", rootText.contains("0 %font ../ESFM.SF2 0 0 amp=120"));
		assertTrue(rootText.contains("1 %font ../ESFM.SF2 0 1"));
		assertTrue(rootText.contains("2 %font ../ESFM.SF2 0 2"));
		assertEquals(Integer.valueOf(1), resolutions.get("C:\\Users\\user\\SoundFonts\\ESFM.SF2"));
		assertEquals(Integer.valueOf(1), placements.get("ESFM.SF2"));

		File stagedChildCfg = new File(rootDir, "configs/sub/88prod.cfg");
		assertTrue(stagedChildCfg.isFile());
		String childText = new String(Files.readAllBytes(stagedChildCfg.toPath()), StandardCharsets.UTF_8);
		assertTrue("Inherited dir resolved gsdrum00/kick2.pat over other/kick2.pat",
				childText.contains("36 ../../gsdrum00/kick2.pat pan=-100"));
		assertTrue("New dir changes how the same reference is resolved",
				childText.contains("37 ../../other/kick2.pat pan=100"));
		assertTrue("Parent ../.. ESFM resolved cleanly",
				childText.contains("0 %font ../../ESFM.SF2 128 0 35"));
		assertTrue(new File(rootDir, "ESFM.SF2").isFile());
		assertTrue(new File(rootDir, "gsdrum00/kick2.pat").isFile());
		assertTrue(new File(rootDir, "other/kick2.pat").isFile());

		assertEquals(stagedPath, SoundfontVault.stageCfgTree(rootDir, "mem://izumo", backend));
		assertEquals(Integer.valueOf(2), placements.get("ESFM.SF2"));
	}

	@Test
	public void buildsSafSiblingCandidatePathsAndStagedRelPathsCleanly() {
		String cfgDir = SoundfontVault.parentPosixPath("/storage/emulated/0/TimidityAE/soundfont/S23_SC88Pro_4fonts.cfg");
		assertEquals("/storage/emulated/0/TimidityAE/soundfont", cfgDir);

		List<String> dirs = new ArrayList<>();
		dirs.add("drums");
		List<String> sf2Cands = SoundfontVault.buildSafCandidatePaths(cfgDir, dirs, "SGM-V2.01.sf2");
		assertEquals("/storage/emulated/0/TimidityAE/soundfont/SGM-V2.01.sf2", sf2Cands.get(0));
		assertTrue(sf2Cands.contains("/storage/emulated/0/TimidityAE/soundfont/drums/SGM-V2.01.sf2"));

		List<String> patCands = SoundfontVault.buildSafCandidatePaths(cfgDir, dirs, "acpiano");
		assertTrue(patCands.contains("/storage/emulated/0/TimidityAE/soundfont/acpiano.pat"));
		assertTrue(patCands.contains("/storage/emulated/0/TimidityAE/soundfont/drums/acpiano.pat"));

		List<String> winCands = SoundfontVault.buildSafCandidatePaths(cfgDir, dirs, "C:\\Fonts\\Standard_Drums_Plus.sf2");
		assertEquals(1, winCands.size());
		assertEquals("/storage/emulated/0/TimidityAE/soundfont/Standard_Drums_Plus.sf2", winCands.get(0));

		assertEquals("SGM-V2.01.sf2", SoundfontVault.safStagedRelPath(
				cfgDir, "/storage/emulated/0/TimidityAE/soundfont/SGM-V2.01.sf2"));
		assertEquals("drums/kick.pat", SoundfontVault.safStagedRelPath(
				cfgDir, "/storage/emulated/0/TimidityAE/soundfont/drums/kick.pat"));
		String externalRel = SoundfontVault.safStagedRelPath(
				cfgDir, "/storage/emulated/0/Other/Shared.sf2");
		assertTrue(externalRel.startsWith("_ext/") && externalRel.endsWith("_Shared.sf2"));
	}

	@Test
	public void childDirDoesNotLeakIntoParentAndPercentRemoveIsSkipped() throws Exception {
		List<String> refs = SoundfontVault.referencedFiles("bank 0\n0 %remove\n1 %font piano.sf2 0 0\n");
		assertFalse("0 %remove must not be treated as a patch file", refs.contains("%remove"));
		assertTrue(refs.contains("piano.sf2"));

		File rootDir = Files.createTempDirectory("stage_dir_isolation").toFile();
		try {
			java.util.Map<String, String> files = new HashMap<>();
			files.put("mem://root.cfg", "source sub/child.cfg\nbank 0\n1 %font \"shared.sf2\" 0 1\n");
			files.put("mem://sub/child.cfg", "dir local\nbank 0\n0 %font \"child.sf2\" 0 0\n");

			final java.util.List<String> parentLookupDirs = new ArrayList<>();
			SoundfontVault.CfgStagingBackend backend = new SoundfontVault.CfgStagingBackend() {
				@Override
				public byte[] readConfigBytes(String sourceKey) {
					String s = files.get(sourceKey);
					return s != null ? s.getBytes(StandardCharsets.UTF_8) : null;
				}

				@Override
				public String configRelDir(String sourceKey) {
					return sourceKey.contains("/sub/") ? "sub" : "";
				}

				@Override
				public String configFileName(String sourceKey) {
					return sourceKey.contains("/sub/") ? "child.cfg" : "root.cfg";
				}

				@Override
				public SoundfontVault.StagedTarget resolveRef(String ownerKey, String ownerLibDir,
						List<String> activeDirs, String ref, boolean isConfigRef) {
					if ("mem://root.cfg".equals(ownerKey) && "shared.sf2".equals(ref)) {
						parentLookupDirs.addAll(activeDirs);
						return new SoundfontVault.StagedTarget("mem://shared.sf2", "shared.sf2", "mem://shared.sf2", false);
					}
					if ("sub/child.cfg".equals(ref)) {
						return new SoundfontVault.StagedTarget("mem://sub/child.cfg", "sub/child.cfg", "mem://sub/child.cfg", true);
					}
					if ("child.sf2".equals(ref)) {
						return new SoundfontVault.StagedTarget("mem://local/child.sf2", "local/child.sf2", "mem://local/child.sf2", false);
					}
					return null;
				}

				@Override
				public boolean placeTarget(File root, String rel, SoundfontVault.StagedTarget target) {
					try {
						File out = new File(root, rel);
						File parent = out.getParentFile();
						if (parent != null && !parent.isDirectory()) parent.mkdirs();
						Files.write(out.toPath(), "SF".getBytes(StandardCharsets.US_ASCII));
						return true;
					} catch (Exception e) {
						return false;
					}
				}
			};

			SoundfontVault.stageCfgTree(rootDir, "mem://root.cfg", backend);
			assertFalse("Child's dir 'local' must not leak into parent activeDirs: " + parentLookupDirs,
					parentLookupDirs.contains("local"));
		} finally {
			deleteDir(rootDir);
		}
	}

	private static void deleteDir(File f) {
		if (f == null || !f.exists()) return;
		File[] kids = f.listFiles();
		if (kids != null) for (File k : kids) deleteDir(k);
		f.delete();
	}
}
