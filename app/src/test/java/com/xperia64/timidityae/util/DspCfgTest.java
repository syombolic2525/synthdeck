package com.xperia64.timidityae.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Guards the DSP lines written into the generated timidity.cfg.
 *
 * TiMidity++ only accepts command line options from a config file through
 * "#extension opt ...", so a malformed value here fails silently at load time
 * (the engine just logs a config error and keeps its defaults).
 */
public class DspCfgTest {

	private int reverb;
	private int reverbLevel;
	private int chorus;
	private int chorusLevel;
	private int delay;
	private int delayLevel;
	private int polyphony;

	@Before
	public void rememberDefaults() {
		reverb = SettingsStorage.reverb;
		reverbLevel = SettingsStorage.reverbLevel;
		chorus = SettingsStorage.chorus;
		chorusLevel = SettingsStorage.chorusLevel;
		delay = SettingsStorage.delay;
		delayLevel = SettingsStorage.delayLevel;
		polyphony = SettingsStorage.polyphony;
	}

	@After
	public void restoreDefaults() {
		SettingsStorage.reverb = reverb;
		SettingsStorage.reverbLevel = reverbLevel;
		SettingsStorage.chorus = chorus;
		SettingsStorage.chorusLevel = chorusLevel;
		SettingsStorage.delay = delay;
		SettingsStorage.delayLevel = delayLevel;
		SettingsStorage.polyphony = polyphony;
	}

	@Test
	public void engineDefaultsAreNamedExplicitly() {
		SettingsStorage.reverb = 3;
		SettingsStorage.reverbLevel = 0;
		SettingsStorage.chorus = 1;
		SettingsStorage.chorusLevel = 0;
		SettingsStorage.delay = 0;
		SettingsStorage.polyphony = 0;
		String cfg = SettingsStorage.dspCfgLines();
		assertTrue(cfg.contains("#extension opt --reverb=3\n"));
		assertTrue(cfg.contains("#extension opt --chorus=1\n"));
		assertTrue(cfg.contains("#extension opt --delay=0\n"));
		assertTrue(cfg.contains("#extension opt --anti-alias\n"));
		assertFalse(cfg.contains("--polyphony"));
	}

	@Test
	public void reverbLevelUsesTheCommaForm() {
		SettingsStorage.reverb = 3;
		SettingsStorage.reverbLevel = 100;
		assertTrue(SettingsStorage.dspCfgLines().contains("#extension opt --reverb=3,100\n"));
	}

	@Test
	public void reverbAndChorusCanBeDisabled() {
		SettingsStorage.reverb = 0;
		SettingsStorage.chorus = 0;
		String cfg = SettingsStorage.dspCfgLines();
		assertTrue(cfg.contains("#extension opt --reverb=0\n"));
		assertTrue(cfg.contains("#extension opt --chorus=0\n"));
	}

	@Test
	public void surroundChorusKeepsItsValue() {
		SettingsStorage.chorus = 2;
		SettingsStorage.chorusLevel = 60;
		assertTrue(SettingsStorage.dspCfgLines().contains("#extension opt --chorus=2,60\n"));
	}

	@Test
	public void delayModesAndClamp() {
		SettingsStorage.delay = 3;
		SettingsStorage.delayLevel = 20;
		assertTrue(SettingsStorage.dspCfgLines().contains("#extension opt --delay=b,20\n"));
		SettingsStorage.delay = 1;
		SettingsStorage.delayLevel = 0;
		assertTrue(SettingsStorage.dspCfgLines().contains("#extension opt --delay=l,1\n"));
	}

	@Test
	public void polyphonyIsOnlyWrittenWhenLimited() {
		SettingsStorage.polyphony = 128;
		assertTrue(SettingsStorage.dspCfgLines().contains("#extension opt --polyphony=128\n"));
		SettingsStorage.polyphony = 0;
		assertFalse(SettingsStorage.dspCfgLines().contains("--polyphony"));
	}

	@Test
	public void everyLineIsAnExtensionDirective() {
		SettingsStorage.reverb = 4;
		SettingsStorage.reverbLevel = 80;
		SettingsStorage.chorus = 2;
		SettingsStorage.chorusLevel = 45;
		SettingsStorage.delay = 2;
		SettingsStorage.delayLevel = 12;
		SettingsStorage.polyphony = 256;
		for (String line : SettingsStorage.dspCfgLines().split("\n")) {
			assertTrue(line, line.startsWith("#extension opt --"));
		}
	}
}
