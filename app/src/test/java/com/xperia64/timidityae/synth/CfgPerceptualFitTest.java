package com.xperia64.timidityae.synth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.xperia64.timidityae.synth.CfgStudio.Preset;
import com.xperia64.timidityae.synth.CfgStudio.Row;
import com.xperia64.timidityae.synth.CfgStudio.Zone;

import org.junit.Test;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

public class CfgPerceptualFitTest {

	private static Set<Integer> uniqueNotes(List<CfgAcoustics.Hit> hits) {
		Set<Integer> notes = new TreeSet<>();
		for (CfgAcoustics.Hit h : hits) notes.add(h.note);
		return notes;
	}

	@Test
	public void perceptualModeUsesRealBassRegisterForPrograms32To39Only() {
		Preset fullRange = new Preset(0, 33, "Finger Bass", Collections.singletonList(Zone.ALL));
		Row bassRow = new Row(false, 0, 33, fullRange, null, "");

		Set<Integer> peakBassNotes = uniqueNotes(CfgAcoustics.phrase(bassRow, false));
		Set<Integer> perceptualBassNotes = uniqueNotes(CfgAcoustics.phrase(bassRow, true));
		assertEquals(Set.of(48, 60, 72), peakBassNotes);
		assertEquals(Set.of(36, 48, 60), perceptualBassNotes);

		Row pianoRow = new Row(false, 0, 0, fullRange, null, "");
		assertEquals(Set.of(48, 60, 72), uniqueNotes(CfgAcoustics.phrase(pianoRow, true)));

		Row kickRow = new Row(true, 0, 36, fullRange, 36, "");
		assertEquals(Set.of(36), uniqueNotes(CfgAcoustics.phrase(kickRow, true)));
	}

	@Test
	public void expectedCrestDbMatchesRoleHierarchy() {
		// Kicks & low toms have higher expected crest than standard melodic or snares
		assertEquals(18.0, CfgPrecisionFit.expectedCrestDb(true, 35), 1e-6);
		assertEquals(18.0, CfgPrecisionFit.expectedCrestDb(true, 36), 1e-6);
		assertEquals(18.0, CfgPrecisionFit.expectedCrestDb(true, 41), 1e-6);
		assertEquals(15.0, CfgPrecisionFit.expectedCrestDb(true, 38), 1e-6);
		assertEquals(20.5, CfgPrecisionFit.expectedCrestDb(true, 42), 1e-6);
		assertEquals(15.5, CfgPrecisionFit.expectedCrestDb(true, 49), 1e-6);

		// Distorted guitar & synth leads have lower expected crest than acoustic instruments
		assertEquals(10.0, CfgPrecisionFit.expectedCrestDb(false, 30), 1e-6);
		assertEquals(10.0, CfgPrecisionFit.expectedCrestDb(false, 80), 1e-6);
		assertEquals(14.0, CfgPrecisionFit.expectedCrestDb(false, 16), 1e-6);
		assertEquals(15.0, CfgPrecisionFit.expectedCrestDb(false, 0), 1e-6);
		assertEquals(15.0, CfgPrecisionFit.expectedCrestDb(false, 33), 1e-6);

		assertTrue(CfgPrecisionFit.expectedCrestDb(true, 35) > CfgPrecisionFit.expectedCrestDb(false, 0));
		assertTrue(CfgPrecisionFit.expectedCrestDb(false, 0) > CfgPrecisionFit.expectedCrestDb(false, 80));
	}
}
