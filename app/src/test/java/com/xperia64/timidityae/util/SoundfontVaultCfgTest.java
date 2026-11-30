package com.xperia64.timidityae.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

/**
 * The config side of the SoundFont pipeline: a user's .cfg names its fonts
 * relative to itself ("%font ESFM.SF2 0 0"), so the parser that finds those
 * names is what decides whether the library staging works at all.
 */
public class SoundfontVaultCfgTest {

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
}
