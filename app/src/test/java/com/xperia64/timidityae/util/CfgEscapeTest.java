package com.xperia64.timidityae.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Guards the retyped timidity.cfg writer.
 *
 * The TiMidity++ config reader copies a quoted token verbatim up to the next
 * matching quote and then expands $variables; it has no backslash escapes at
 * all. These tests pin that behaviour so a "helpful" escaping change cannot
 * silently break every SoundFont path that contains a space or a quote.
 */
public class CfgEscapeTest {

	@Test
	public void plainAsciiPathIsQuotedVerbatim() {
		assertEquals("soundfont \"/sdcard/sf/font.sf2\"\n",
				SettingsStorage.cfgSoundfontLine("/sdcard/sf/font.sf2"));
	}

	@Test
	public void spacesArePreservedInsideQuotes() {
		String line = SettingsStorage.cfgSoundfontLine("/storage/emulated/0/My Fonts/Big Bank.sf2");
		assertEquals("soundfont \"/storage/emulated/0/My Fonts/Big Bank.sf2\"\n", line);
	}

	@Test
	public void backslashesAreNotDoubled() {
		String line = SettingsStorage.cfgSoundfontLine("/data/a\\b.sf2");
		assertTrue(line.contains("a\\b.sf2"));
		assertFalse(line.contains("a\\\\b.sf2"));
	}

	@Test
	public void nonAsciiPathsPassThroughUnchanged() {
		String jp = "/storage/emulated/0/\u30b5\u30a6\u30f3\u30c9\u30d5\u30a9\u30f3\u30c8/\u97f3\u8272.sf2";
		String line = SettingsStorage.cfgSoundfontLine(jp);
		assertTrue(line.contains(jp));
		assertTrue(line.startsWith("soundfont \""));
	}

	@Test
	public void doubleQuoteFallsBackToSingleQuote() {
		String line = SettingsStorage.cfgSoundfontLine("/x/he said \"hi\".sf2");
		assertTrue(line.contains("'"));
		assertFalse(line.contains("\\\""));
	}

	@Test
	public void dollarSignIsRefusedBecauseTimidityExpandsIt() {
		assertEquals("", SettingsStorage.cfgSoundfontLine("/x/a$b.sf2"));
	}

	@Test
	public void disabledEntriesKeepTheirHash() {
		String line = SettingsStorage.cfgSoundfontLine("#/x/a.sf2");
		assertTrue(line.startsWith("#soundfont "));
	}
}

