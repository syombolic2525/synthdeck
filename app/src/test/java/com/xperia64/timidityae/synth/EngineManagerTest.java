package com.xperia64.timidityae.synth;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class EngineManagerTest {

	private static final class FakeEngine implements SynthesisEngine {
		private final String id;
		private final boolean available;

		FakeEngine(String id, boolean available) {
			this.id = id;
			this.available = available;
		}

		public String id() { return id; }
		public String displayName() { return id; }
		public boolean isAvailable() { return available; }
		public boolean supportsLiveMidi() { return false; }
		public boolean supportsSoundFonts() { return true; }
		public int init(String p, String f, int m, int r, int b, int rt, boolean s,
						boolean rl, boolean fi, int v, int mv) { return 0; }
		public int play(String s) { return 0; }
		public void stop() { }
		public void pause() { }
		public void seekTo(int t) { }
		public boolean isActive() { return false; }
	}

	private static List<SynthesisEngine> engines(SynthesisEngine... list) {
		return new ArrayList<>(Arrays.asList(list));
	}

	@Test
	public void keepsAnAvailableSelection() {
		assertEquals("timidity", EngineManager.resolveSelection("timidity",
				engines(new FakeEngine("timidity", true), new FakeEngine("fluidsynth", false))));
	}

	@Test
	public void fallsBackWhenSelectionIsUnavailable() {
		assertEquals("timidity", EngineManager.resolveSelection("fluidsynth",
				engines(new FakeEngine("timidity", true), new FakeEngine("fluidsynth", false))));
	}

	@Test
	public void fallsBackWhenSelectionIsUnknown() {
		assertEquals("timidity", EngineManager.resolveSelection("bogus",
				engines(new FakeEngine("timidity", true))));
	}

	@Test
	public void fallsBackWhenSelectionIsNull() {
		assertEquals("timidity", EngineManager.resolveSelection(null,
				engines(new FakeEngine("timidity", true))));
	}

	@Test
	public void selectsAnAvailableNonDefaultEngine() {
		assertEquals("fluidsynth", EngineManager.resolveSelection("fluidsynth",
				engines(new FakeEngine("timidity", true), new FakeEngine("fluidsynth", true))));
	}

	@Test
	public void registryExposesTheTimidityEngineAsAvailable() {
		SynthesisEngine e = EngineManager.byId(EngineManager.ID_TIMIDITY);
		assertEquals(true, e != null && e.isAvailable());
		assertEquals(false, EngineManager.byId(EngineManager.ID_FLUIDSYNTH).isAvailable());
	}
}
