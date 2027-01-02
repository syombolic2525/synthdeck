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
		for (int i = 0; i < segments.size(); i++) {
			FluidSynthSynthesisEngine.TempoSegment seg = segments.get(i);
			assertTrue("Factor must be finite and positive at index " + i,
					Double.isFinite(seg.factor) && seg.factor > 0.0);
			if (i > 0) {
				assertTrue("switchFrame must be strictly increasing at index " + i,
						seg.switchFrame > segments.get(i - 1).switchFrame);
			}
		}
	}

	@Test
	public void compactTempoSegmentsNoOpWhenWithinBudget() {
		List<FluidSynthSynthesisEngine.TempoSegment> segments = new ArrayList<>();
		segments.add(new FluidSynthSynthesisEngine.TempoSegment(0L, 1.0, 0L));
		segments.add(new FluidSynthSynthesisEngine.TempoSegment(4800L, 1.25, 100L));
		FluidSynthSynthesisEngine.compactTempoSegments(segments, 4, 48000);
		assertEquals(2, segments.size());
		assertEquals(0L, segments.get(0).switchFrame);
		assertEquals(1.0, segments.get(0).factor, 0.0);
		assertEquals(4800L, segments.get(1).switchFrame);
		assertEquals(1.25, segments.get(1).factor, 0.0);
	}

	@Test
	public void compactTempoSegmentsHandlesInvalidSampleRateAndZeroSpanWithoutNaN() {
		List<FluidSynthSynthesisEngine.TempoSegment> zeroSpan = new ArrayList<>();
		zeroSpan.add(new FluidSynthSynthesisEngine.TempoSegment(100L, 1.5, 10L));
		zeroSpan.add(new FluidSynthSynthesisEngine.TempoSegment(100L, 2.0, 10L));
		zeroSpan.add(new FluidSynthSynthesisEngine.TempoSegment(100L, 0.75, 10L));
		FluidSynthSynthesisEngine.compactTempoSegments(zeroSpan, 2, 48000);
		assertEquals(2, zeroSpan.size());
		assertTrue(Double.isFinite(zeroSpan.get(0).factor));
		assertEquals(1.5, zeroSpan.get(0).factor, 0.0);

		List<FluidSynthSynthesisEngine.TempoSegment> badSr = new ArrayList<>();
		badSr.add(new FluidSynthSynthesisEngine.TempoSegment(0L, 1.2, 0L));
		badSr.add(new FluidSynthSynthesisEngine.TempoSegment(4800L, 0.8, 120L));
		badSr.add(new FluidSynthSynthesisEngine.TempoSegment(9600L, 1.0, 200L));
		FluidSynthSynthesisEngine.compactTempoSegments(badSr, 2, 0);
		assertEquals(2, badSr.size());
		assertTrue(Double.isFinite(badSr.get(0).factor));
		assertEquals(1.2, badSr.get(0).factor, 0.0);
		assertEquals(9600L, badSr.get(1).switchFrame);
		assertEquals(200L, badSr.get(1).songMs);
	}
}
