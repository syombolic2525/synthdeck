package com.xperia64.timidityae.gui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PianoRollClockSmootherTest {

	@Test
	public void neverMovesBackwardUnderJitteryEngineTimestamps() {
		PianoRollClockSmoother smoother = new PianoRollClockSmoother();
		int epoch = 1;
		double prev = smoother.update(1000L, epoch, true, 1.0, 16L, 30);
		assertEquals(970.0, prev, 0.001);

		long[] jitterOffsets = { 0L, 45L, -85L, 120L, -110L, 60L, -95L, 15L, -40L, 80L };
		long baseMs = 1000L;
		for (int frame = 1; frame <= 120; frame++) {
			baseMs += 16L;
			long jittered = baseMs + jitterOffsets[frame % jitterOffsets.length];
			double cur = smoother.update(jittered, epoch, true, 1.0, 16L, 30);
			assertTrue("Frame " + frame + " moved backward: " + cur + " < " + prev, cur >= prev);
			prev = cur;
		}
		assertTrue("Playhead should track forward over 120 frames", Math.abs(prev - (baseMs - 30.0)) < 100.0);
	}

	@Test
	public void snapsImmediatelyOnClockEpochChange() {
		PianoRollClockSmoother smoother = new PianoRollClockSmoother();
		smoother.update(30000L, 1, true, 1.0, 16L, 30);
		double snappedBackward = smoother.update(5000L, 2, true, 1.0, 16L, 30);
		assertEquals(4970.0, snappedBackward, 0.001);

		double snappedForward = smoother.update(42000L, 3, true, 1.0, 16L, 200);
		assertEquals(41800.0, snappedForward, 0.001);
	}

	@Test
	public void holdsSteadyWhenRawEngineMsIsNegative() {
		PianoRollClockSmoother smoother = new PianoRollClockSmoother();
		double beforeSeek = smoother.update(12000L, 1, true, 1.0, 16L, 30);
		assertEquals(11970.0, beforeSeek, 0.001);

		// During seek, rawEngineMs < 0 and epoch may already bump; must hold steady until valid ms arrives
		double duringSeek1 = smoother.update(-1L, 1, true, 1.0, 16L, 30);
		double duringSeek2 = smoother.update(-1L, 2, true, 1.0, 16L, 30);
		assertEquals(beforeSeek, duringSeek1, 0.001);
		assertEquals(beforeSeek, duringSeek2, 0.001);

		// Once valid timestamp arrives with new epoch, snap cleanly to seek target
		double afterSeek = smoother.update(25000L, 2, true, 1.0, 16L, 30);
		assertEquals(24970.0, afterSeek, 0.001);
	}

	@Test
	public void holdsSmoothlyWithoutBackwardJumpWhenBluetoothConnectsMidSong() {
		PianoRollClockSmoother smoother = new PianoRollClockSmoother();
		int epoch = 1;
		double pos = smoother.update(10000L, epoch, true, 1.0, 16L, 30);
		assertEquals(9970.0, pos, 0.001);

		long engineMs = 10000L;
		// Advance 10 frames on wired/speaker (30ms)
		for (int i = 0; i < 10; i++) {
			engineMs += 16L;
			pos = smoother.update(engineMs, epoch, true, 1.0, 16L, 30);
		}
		double beforeBt = pos;

		// Bluetooth A2DP connects mid-song: latency jumps +170ms (30 -> 200ms)
		for (int i = 0; i < 40; i++) {
			engineMs += 16L;
			double next = smoother.update(engineMs, epoch, true, 1.0, 16L, 200);
			assertTrue("Bluetooth connect jumped backward: " + next + " < " + pos, next >= pos);
			pos = next;
		}
		assertTrue("Playhead should remain >= pre-BT position", pos >= beforeBt);
		// After ~640ms (>170ms catchup), playhead should be closely aligned to new BT ear time
		double expectedEarMs = engineMs - 200.0;
		assertTrue("Should re-lock to BT ear time; got " + pos + " expected ~" + expectedEarMs,
				Math.abs(pos - expectedEarMs) < 25.0);
	}

	@Test
	public void firstFrameAfterMissedVsyncsUsesCurrentBluetoothPosition() {
		PianoRollClockSmoother smoother = new PianoRollClockSmoother();
		smoother.update(5160, 1, true, 1.0, 16, 260);
		// The first guitar attack is at 5250 ms. The UI was busy from 4900 to 5250.
		assertEquals(5250, smoother.update(5510, 1, true, 1.0, 350, 260), 0.01);
	}

	@Test
	public void tracksAccuratelyAtHalfNormalAndFastSpeeds() {
		double[] speeds = { 0.5, 1.0, 1.5 };
		for (double speed : speeds) {
			PianoRollClockSmoother smoother = new PianoRollClockSmoother();
			int latencyMs = 100;
			double raw = 5000.0;
			double pos = smoother.update(Math.round(raw), 1, true, speed, 16L, latencyMs);
			assertEquals(raw - latencyMs * speed, pos, 1.0);

			for (int i = 0; i < 100; i++) {
				raw += 16.0 * speed;
				double next = smoother.update(Math.round(raw), 1, true, speed, 16L, latencyMs);
				assertTrue("Speed " + speed + " stepped backward", next >= pos);
				pos = next;
			}
			double expected = raw - latencyMs * speed;
			assertEquals("Speed " + speed + " drift too large", expected, pos, 5.0);
		}
	}

	@Test
	public void resetAndPausedAndClampingWorkAsExpected() {
		PianoRollClockSmoother smoother = new PianoRollClockSmoother();
		smoother.update(10000L, 1, true, 1.0, 16L, 50);
		assertEquals(9950.0, smoother.currentMs(), 0.001);

		// Paused tracks target directly (including backward scrub without epoch change)
		double pausedPos = smoother.update(8000L, 1, false, 1.0, 16L, 50);
		assertEquals(7950.0, pausedPos, 0.001);

		// Reset clears state
		smoother.reset();
		assertEquals(0.0, smoother.currentMs(), 0.001);
	}

	@Test
	public void capsExtrapolationDuring750msEngineStallAndResumesSmoothly() {
		PianoRollClockSmoother smoother = new PianoRollClockSmoother();
		int epoch = 1;
		double start = smoother.update(10000L, epoch, true, 1.0, 16L, 150);
		assertEquals(9850.0, start, 0.001);

		// Simulate 750ms output/Bluetooth route stall where rawEngineMs does not advance
		double pos = start;
		for (int frame = 0; frame < 47; frame++) {
			double next = smoother.update(10000L, epoch, true, 1.0, 16L, 150);
			assertTrue("Stall moved backward at frame " + frame, next >= pos);
			assertTrue("Stall extrapolated beyond 100ms cap: " + (next - start), next <= start + 100.001);
			pos = next;
		}
		assertTrue("Stall should have bounded progress near <= 100ms", pos <= start + 100.001);

		// Engine resumes advancing normally; playhead must never jump backward and must re-lock
		long engineMs = 10000L;
		for (int frame = 0; frame < 40; frame++) {
			engineMs += 16L;
			double next = smoother.update(engineMs, epoch, true, 1.0, 16L, 150);
			assertTrue("Resume jumped backward at frame " + frame, next >= pos);
			pos = next;
		}
		double expected = engineMs - 150.0;
		assertTrue("Playhead did not re-lock after stall: got " + pos + " expected ~" + expected,
				Math.abs(pos - expected) < 20.0);
	}
}
