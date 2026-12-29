package com.xperia64.timidityae.synth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SdxLabStateTest {

	@Test
	public void defaultNaturalPolishUsesTwoBalancedSlidersAndLeadLock() {
		SdxLabState.Config off = SdxLabState.defaultConfig(false);
		assertFalse(off.enabled);
		assertFalse(SdxLabState.isActive(off));
		assertEquals(60, off.nuancePct);
		assertEquals(60, off.stagePct);
		assertEquals("#sdx preset off", SdxLabState.formatCfgSnippet(off));

		SdxLabState.Config on = SdxLabState.defaultConfig(true);
		assertTrue(on.enabled);
		assertTrue(SdxLabState.isActive(on));
		assertEquals(SdxLabState.SCOPE_SMART, on.scope);
		assertTrue(on.leadProtect);
		assertEquals(60, on.fatiguePct);
		assertEquals(69, on.handAltPct);
		assertEquals(60, on.groovePct);
		assertEquals(65, on.dynamicsPct);
		assertEquals(60, on.densityPct);
		assertEquals(60, on.stagePct);
		String cfg = SdxLabState.formatCfgSnippet(on);
		assertTrue(cfg.contains("scope=smart"));
		assertTrue(cfg.contains("stage=60"));
		assertTrue(cfg.contains("fatigue=60"));
		assertTrue(cfg.contains("hand=69"));
		assertTrue(cfg.contains("groove=60"));
		assertTrue(cfg.contains("dynamics=65"));
		assertTrue(cfg.contains("density=60"));
		assertFalse(cfg.contains("lead_protect=0"));
	}

	@Test
	public void independentNuanceAndStageSlidersClampAndBypassCleanly() {
		SdxLabState.Config stageOnly = SdxLabState.fromNaturalPolish(true, 0, 80);
		assertTrue(SdxLabState.isActive(stageOnly));
		assertEquals(0, stageOnly.fatiguePct);
		assertEquals(0, stageOnly.handAltPct);
		assertEquals(80, stageOnly.stagePct);
		String stageCfg = SdxLabState.formatCfgSnippet(stageOnly);
		assertTrue(stageCfg.contains("stage=80"));
		assertFalse(stageCfg.contains("fatigue="));

		SdxLabState.Config nuanceOnly = SdxLabState.fromNaturalPolish(true, 130, -10);
		assertTrue(SdxLabState.isActive(nuanceOnly));
		assertEquals(100, nuanceOnly.nuancePct);
		assertEquals(100, nuanceOnly.handAltPct);
		assertEquals(100, nuanceOnly.dynamicsPct);
		assertEquals(0, nuanceOnly.stagePct);
		String nuanceCfg = SdxLabState.formatCfgSnippet(nuanceOnly);
		assertFalse(nuanceCfg.contains("stage="));
		assertTrue(nuanceCfg.contains("fatigue=100"));

		SdxLabState.Config bothZero = SdxLabState.fromNaturalPolish(true, 0, 0);
		assertFalse(SdxLabState.isActive(bothZero));
		assertEquals("#sdx preset off", SdxLabState.formatCfgSnippet(bothZero));
	}
}
