package com.xperia64.timidityae.synth;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class FluidSynthTempoCompactionTest {

	@Test
	public void compactTempoSegmentsPreservesSongMsContinuity() {
		int sampleRate = 48000;
		List<FluidSynthSynthesisEngine.TempoSegment> segments = new ArrayList<>();
		long frame = 0L;
		long songMs = 0L;
		double factor = 1.0;
		for (int i = 0; i < 80; i++) {
			long stepFrames = 4800L; // 100ms of audio per step
			songMs += Math.round((stepFrames * 1000.0 / sampleRate) * factor);
			frame += stepFrames;
			factor = (i % 2 == 0) ? 1.5 : 0.75;
			segments.add(new FluidSynthSynthesisEngine.TempoSegment(frame, factor, songMs));
		}

		FluidSynthSynthesisEngine.compactTempoSegments(segments, 64, sampleRate);

		assertEquals(64, segments.size());
		FluidSynthSynthesisEngine.TempoSegment secondLast = segments.get(segments.size() - 2);
		FluidSynthSynthesisEngine.TempoSegment last = segments.get(segments.size() - 1);
		long spanFrames = last.switchFrame - secondLast.switchFrame;
		long extrapolated = secondLast.songMs + Math.round((spanFrames * 1000.0 / sampleRate) * secondLast.factor);
		assertTrue("Extrapolated songMs should match next segment within 1ms, got " + extrapolated + " vs " + last.songMs,
				Math.abs(extrapolated - last.songMs) <= 1L);
	}
}
