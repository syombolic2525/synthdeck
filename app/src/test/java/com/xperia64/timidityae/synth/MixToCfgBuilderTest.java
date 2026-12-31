package com.xperia64.timidityae.synth;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class MixToCfgBuilderTest {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void diffSourceBuildsPortableCfgWithAmpScalingAndBindings() {
		MixToCfgBuilder.BaseSource base = new MixToCfgBuilder.BaseSource(
				"content://saf/Monalisa_SC88Pro.cfg", "Monalisa GM v2_109_5_SC88Pro.cfg", true);

		// Ch 1: Piano (bank 0, prog 0) swapped to Orpheus SF2 + volume lowered 100 -> 80 (64%)
		MixToCfgBuilder.ChannelItem ch1 = new MixToCfgBuilder.ChannelItem(
				0, false, 0, 0, "Acoustic Grand Piano", "Orpheus_1.047e.sf2 (0:0)",
				true, true, 100, 80,
				false, "Orpheus_1.047e.sf2", "content://saf/Orpheus_1.047e.sf2",
				0, 0, 100, -1, -1, null);

		MixToCfgBuilder.BuildResult res = MixToCfgBuilder.build(
				Collections.singletonList(base), null, Collections.singletonList(ch1),
				MixToCfgBuilder.ExportMode.DIFF_SOURCE, true);

		assertEquals(1, res.exportedCount);
		assertEquals("Monalisa GM v2_109_5_SC88Pro_mix.cfg", res.suggestedFileName);
		assertTrue(res.cfgText.contains("source \"Monalisa GM v2_109_5_SC88Pro.cfg\""));
		assertTrue(res.cfgText.contains("bank 0\n"));
		assertTrue(res.cfgText.contains("0 %font Orpheus_1.047e.sf2 0 0 amp=64"));
		assertTrue(res.boundNames.contains("Monalisa GM v2_109_5_SC88Pro.cfg"));
		assertTrue(res.boundNames.contains("Orpheus_1.047e.sf2"));
		assertEquals(res.boundNames.size(), res.boundRefs.size());
		assertTrue(res.warnings.isEmpty());
	}

	@Test
	public void everyMixerPanRoundTripsThroughCfgAndBothReaders() throws Exception {
		File cfg = tmp.newFile("pan-roundtrip.cfg");
		for (int pan = 0; pan < 128; pan++) {
			MixToCfgBuilder.ChannelItem item = new MixToCfgBuilder.ChannelItem(
					0, false, 0, 0, "Original", "Replacement", true, false, 100, -1,
					false, "A.sf2", "A.sf2", 0, 0, 100, pan, -1, null);
			String text = MixToCfgBuilder.build(Collections.emptyList(), "bank 0\n",
					Collections.singletonList(item), MixToCfgBuilder.ExportMode.STANDALONE_COPY, true).cfgText;
			int value = Integer.parseInt(text.substring(text.lastIndexOf(" pan=") + 5).trim());
			assertTrue(value >= -100 && value <= 100);
			// Native TiMidity++ set_patchconf pan conversion, including the center special case.
			assertEquals(pan, value == 0 ? 64 : (value + 100) * 100 / 157);
			assertEquals(pan, com.xperia64.timidityae.util.SoundfontCatalog.parseCfgText(text).melodic.get(0).pan);
			Files.write(cfg.toPath(), text.getBytes(StandardCharsets.UTF_8));
			assertEquals(pan, GusToneMap.parse(cfg).melodicEntry(0, 0).pan);
		}
	}

	@Test
	public void overridesStayZeroBasedAndKeepSilentPatches() {
		MixToCfgBuilder.ChannelItem item = new MixToCfgBuilder.ChannelItem(
				0, false, 2, 0, "Original", "Replacement", true, false, 100, -1,
				false, "A.sf2", "A.sf2", 0, 0, 0, -1, -1, null);
		String text = MixToCfgBuilder.build(Collections.emptyList(), "progbase 1\nbank 0\n",
				Collections.singletonList(item), MixToCfgBuilder.ExportMode.STANDALONE_COPY, true).cfgText;
		assertTrue(text.contains("0 %font A.sf2 0 0 amp=0"));
		assertEquals(0, com.xperia64.timidityae.util.SoundfontCatalog.parseCfgText(text).melodic.get(0).program);
	}

	@Test
	public void standaloneCopyPreservesOriginalBaseTextAndAppendsOverrides() {
		MixToCfgBuilder.BaseSource base = new MixToCfgBuilder.BaseSource(
				"content://saf/base.cfg", "base.cfg", true);
		String origCfg = "bank 0\n0 %font Base.sf2 0 0 amp=50\n1 %font Base.sf2 0 1 amp=50\n";

		MixToCfgBuilder.ChannelItem ch2 = new MixToCfgBuilder.ChannelItem(
				1, false, 0, 1, "Bright Piano", "Other.sf2 (0:1)",
				true, false, 100, -1,
				false, "Other.sf2", "content://saf/Other.sf2",
				0, 1, 70, 64, -1, null);

		MixToCfgBuilder.BuildResult res = MixToCfgBuilder.build(
				Collections.singletonList(base), origCfg, Collections.singletonList(ch2),
				MixToCfgBuilder.ExportMode.STANDALONE_COPY, true);

		assertTrue(res.cfgText.startsWith(origCfg));
		assertFalse(res.cfgText.contains("source base.cfg"));
		assertTrue(res.cfgText.contains("1 %font Other.sf2 0 1 amp=70 pan=0"));
	}

	@Test
	public void drumsetExportWritesScaledDrumKeysAndWarnsOnConflict() {
		MixToCfgBuilder.BaseSource base = new MixToCfgBuilder.BaseSource(
				"content://saf/base.cfg", "base.cfg", true);
		List<MixToCfgBuilder.DrumKeyEntry> keys = Arrays.asList(
				new MixToCfgBuilder.DrumKeyEntry(36, false, "Drums.sf2", "content://saf/Drums.sf2", 128, 0, 36, 80, -1, -1),
				new MixToCfgBuilder.DrumKeyEntry(38, false, "Drums.sf2", "content://saf/Drums.sf2", 128, 0, 38, 100, 64, -1)
		);
		MixToCfgBuilder.ChannelItem drumCh = new MixToCfgBuilder.ChannelItem(
				9, true, 0, 0, "Standard Kit", "Drums.sf2 Kit 0",
				true, true, 100, 110,
				false, "", "", 128, 0, -1, -1, -1, keys);

		MixToCfgBuilder.BuildResult res = MixToCfgBuilder.build(
				Collections.singletonList(base), null, Collections.singletonList(drumCh),
				MixToCfgBuilder.ExportMode.DIFF_SOURCE, true);

		assertEquals(1, res.exportedCount);
		assertTrue(res.cfgText.contains("drumset 0\n"));
		// (110/100)^2 = 121%; 80 * 1.21 = 97, 100 * 1.21 = 121
		assertTrue(res.cfgText.contains("36 %font Drums.sf2 128 0 36 amp=97"));
		assertTrue(res.cfgText.contains("38 %font Drums.sf2 128 0 38 amp=121 pan=0"));
	}

	@Test
	public void volumeOnlyItemSkippedWhenApplyVolumeOffUnlessManuallyEdited() {
		MixToCfgBuilder.BaseSource base = new MixToCfgBuilder.BaseSource(
				"content://saf/base.cfg", "base.cfg", true);
		MixToCfgBuilder.ChannelItem volOnly = new MixToCfgBuilder.ChannelItem(
				0, false, 0, 0, "Piano", "Piano (Vol 100->80)",
				false, true, 100, 80,
				false, "Base.sf2", "content://saf/Base.sf2",
				0, 0, 100, -1, -1, null);

		// Volume-only item with applyVolumeToAmp=false produces no-op and is skipped
		MixToCfgBuilder.BuildResult skipped = MixToCfgBuilder.build(
				Collections.singletonList(base), null, Collections.singletonList(volOnly),
				MixToCfgBuilder.ExportMode.DIFF_SOURCE, false);
		assertEquals(0, skipped.exportedCount);

		// Manually stepping amp to the exact same value as volumeScalePercent (64%) still applies when customAmpEdited=true
		volOnly.ampScalePercent = 64;
		volOnly.customAmpEdited = true;
		MixToCfgBuilder.BuildResult manual = MixToCfgBuilder.build(
				Collections.singletonList(base), null, Collections.singletonList(volOnly),
				MixToCfgBuilder.ExportMode.DIFF_SOURCE, false);
		assertEquals(1, manual.exportedCount);
		assertTrue(manual.cfgText.contains("amp=64"));
	}

	@Test
	public void suggestedFileNameNeverMatchesBase() {
		MixToCfgBuilder.BaseSource b1 = new MixToCfgBuilder.BaseSource("r1", "Monalisa.cfg", true);
		MixToCfgBuilder.BaseSource b2 = new MixToCfgBuilder.BaseSource("r2", "Monalisa_mix.cfg", true);
		assertEquals("Monalisa_mix.cfg", MixToCfgBuilder.suggestedFileName(Collections.singletonList(b1)));
		assertEquals("Monalisa_mix2.cfg", MixToCfgBuilder.suggestedFileName(Collections.singletonList(b2)));
	}

	@Test
	public void gusToneMapAndFluidSynthLoadOrderHandleDiffCfgCorrectly() throws Exception {
		File dir = tmp.newFolder("cfgtest");
		File baseSf = new File(dir, "Base.sf2");
		File otherSf = new File(dir, "Other.sf2");
		Files.write(baseSf.toPath(), new byte[]{1, 2, 3, 4});
		Files.write(otherSf.toPath(), new byte[]{5, 6, 7, 8});

		File baseCfg = new File(dir, "Base.cfg");
		Files.write(baseCfg.toPath(),
				("bank 0\n0 %font Base.sf2 0 0 amp=50\n1 %font Base.sf2 0 1 amp=60\n").getBytes(StandardCharsets.UTF_8));

		// Build diff CFG overriding only program 0 -> Other.sf2
		MixToCfgBuilder.BaseSource base = new MixToCfgBuilder.BaseSource(baseCfg.getAbsolutePath(), "Base.cfg", true);
		MixToCfgBuilder.ChannelItem ch1 = new MixToCfgBuilder.ChannelItem(
				0, false, 0, 0, "Piano", "Other.sf2 (0:0)",
				true, false, 100, -1,
				false, "Other.sf2", otherSf.getAbsolutePath(),
				0, 0, 90, -1, -1, null);
		MixToCfgBuilder.BuildResult built = MixToCfgBuilder.build(
				Collections.singletonList(base), null, Collections.singletonList(ch1),
				MixToCfgBuilder.ExportMode.DIFF_SOURCE, true);

		File diffCfg = new File(dir, "Base_mix.cfg");
		Files.write(diffCfg.toPath(), built.cfgBytes);

		GusToneMap map = GusToneMap.parse(diffCfg);
		GusToneMap.Mapping m0 = map.melodicEntry(0, 0);
		GusToneMap.Mapping m1 = map.melodicEntry(0, 1);
		assertNotNull(m0);
		assertNotNull(m1);
		assertEquals("Other.sf2", m0.sfFile.getName());
		assertEquals(90, m0.amp);
		assertEquals("Base.sf2", m1.sfFile.getName());
		assertEquals(60, m1.amp);

		// Verify FluidSynth load order when base is a raw soundfont directive + %font override
		File sfDiffCfg = new File(dir, "RawSf_mix.cfg");
		Files.write(sfDiffCfg.toPath(),
				("soundfont Base.sf2\nbank 0\n0 %font Other.sf2 0 0 amp=90\n").getBytes(StandardCharsets.UTF_8));
		List<String> loadOrder = FluidSynthSynthesisEngine.collectFontLoadOrder(sfDiffCfg);
		assertEquals(2, loadOrder.size());
		// Patch-only font loads first; explicit base soundfont loads LAST (highest fallback priority in FluidSynth)
		assertTrue(loadOrder.get(0).endsWith("Other.sf2"));
		assertTrue(loadOrder.get(1).endsWith("Base.sf2"));
	}
}
