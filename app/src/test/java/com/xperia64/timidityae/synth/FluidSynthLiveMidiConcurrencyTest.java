package com.xperia64.timidityae.synth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

/**
 * Scenario 4c: Concurrency & lifecycle verification between live MIDI pump and song play/stop.
 */
public class FluidSynthLiveMidiConcurrencyTest {

	@Test
	public void interleavedLiveMidiStartAndSongPlayStop_neverDoubleOutputsOrLeaksAndResumesLive() throws Exception {
		AtomicBoolean handleReady = new AtomicBoolean(true);
		AtomicBoolean globalPlayback = new AtomicBoolean(false);
		AtomicInteger activePumps = new AtomicInteger(0);
		AtomicInteger maxConcurrentPumps = new AtomicInteger(0);
		AtomicBoolean overlapWithSong = new AtomicBoolean(false);
		AtomicBoolean songOutputActive = new AtomicBoolean(false);
		AtomicInteger pumpStartCount = new AtomicInteger(0);
		CountDownLatch firstPumpRunning = new CountDownLatch(1);
		AtomicReference<CountDownLatch> resumePumpLatch = new AtomicReference<>(null);
		AtomicBoolean unblockSignal = new AtomicBoolean(false);

		final LiveMidiPumpCoordinator[] holder = new LiveMidiPumpCoordinator[1];
		LiveMidiPumpCoordinator coord = new LiveMidiPumpCoordinator(
				handleReady::get,
				globalPlayback::get,
				new LiveMidiPumpCoordinator.PumpFactory() {
					@Override
					public Thread startPump(Runnable stopSignalCheck, Runnable onExit) {
						unblockSignal.set(false);
						Thread t = new Thread(() -> {
							int cur = activePumps.incrementAndGet();
							maxConcurrentPumps.accumulateAndGet(cur, Math::max);
							pumpStartCount.incrementAndGet();
							firstPumpRunning.countDown();
							CountDownLatch resume = resumePumpLatch.get();
							if (resume != null) resume.countDown();
							try {
								while (holder[0].shouldContinuePumping() && !unblockSignal.get()) {
									if (songOutputActive.get()) {
										overlapWithSong.set(true);
									}
									try {
										Thread.sleep(2);
									} catch (InterruptedException e) {
										break;
									}
								}
							} finally {
								activePumps.decrementAndGet();
								onExit.run();
							}
						}, "test-live-pump");
						t.start();
						return t;
					}

					@Override
					public void unblockPump() {
						unblockSignal.set(true);
					}
				});
		holder[0] = coord;

		// 1. Start live MIDI pump
		coord.setLiveMidiActive(true, null);
		assertTrue("Initial live MIDI pump should start", firstPumpRunning.await(2, TimeUnit.SECONDS));
		assertEquals(1, activePumps.get());

		// 2. Race: live MIDI feeder + song play/stop across threads with barrier synchronization
		CyclicBarrier raceStart = new CyclicBarrier(2);
		CountDownLatch raceDone = new CountDownLatch(2);
		AtomicBoolean songFailed = new AtomicBoolean(false);

		Thread liveThread = new Thread(() -> {
			try {
				raceStart.await(2, TimeUnit.SECONDS);
				for (int i = 0; i < 25; i++) {
					coord.ensurePumpForLiveMidi();
					coord.setLiveMidiActive(true, null);
					Thread.sleep(2);
				}
			} catch (Throwable t) {
				songFailed.set(true);
			} finally {
				raceDone.countDown();
			}
		}, "test-live-caller");

		Thread songThread = new Thread(() -> {
			try {
				raceStart.await(2, TimeUnit.SECONDS);
				for (int i = 0; i < 10; i++) {
					assertTrue(coord.beginSongPlay());
					songOutputActive.set(true);
					// While song playback output is active, pump must have stopped
					if (activePumps.get() != 0) {
						overlapWithSong.set(true);
					}
					Thread.sleep(5);
					songOutputActive.set(false);
					coord.endSongPlay();
					Thread.sleep(3);
				}
			} catch (Throwable t) {
				songFailed.set(true);
			} finally {
				raceDone.countDown();
			}
		}, "test-song-caller");

		liveThread.start();
		songThread.start();

		assertTrue("Interleaved threads must complete without deadlock/stuck stop wait",
				raceDone.await(10, TimeUnit.SECONDS));
		assertFalse("Unexpected exception in concurrency test", songFailed.get());
		assertEquals("Never more than 1 live pump thread concurrently", 1, maxConcurrentPumps.get());
		assertFalse("Live pump must never run concurrently with song playback", overlapWithSong.get());

		// 3. After song ends with liveMidiActive=true, live pump must resume cleanly
		CountDownLatch resumed = new CountDownLatch(1);
		resumePumpLatch.set(resumed);
		if (activePumps.get() == 0) {
			assertTrue("Live MIDI pump must resume automatically after song stop",
					resumed.await(2, TimeUnit.SECONDS));
		}
		assertTrue("Live MIDI pump must resume automatically after song stop", coord.isPumpThreadAlive());
		assertEquals(1, activePumps.get());

		// 4. Release stops everything with zero leaked threads
		handleReady.set(false);
		coord.stopForRelease();
		assertFalse("No pump thread may remain alive after release", coord.isPumpThreadAlive());
		assertEquals(0, activePumps.get());
	}

	@Test
	public void beginSongPlay_whenPumpStopTimesOut_refusesConcurrentOutputAndRecoversAfterDelayedExit() throws Exception {
		AtomicBoolean handleReady = new AtomicBoolean(true);
		AtomicBoolean globalPlayback = new AtomicBoolean(false);
		CountDownLatch pumpStarted = new CountDownLatch(1);
		CountDownLatch releasePump = new CountDownLatch(1);
		CountDownLatch pumpExited = new CountDownLatch(1);

		LiveMidiPumpCoordinator coord = new LiveMidiPumpCoordinator(
				handleReady::get,
				globalPlayback::get,
				new LiveMidiPumpCoordinator.PumpFactory() {
					@Override
					public Thread startPump(Runnable stopSignalCheck, Runnable onExit) {
						Thread t = new Thread(() -> {
							pumpStarted.countDown();
							try {
								// Ignore interrupt() and unblockPump() to simulate blocked AudioTrack.write
								while (true) {
									try {
										if (releasePump.await(5, TimeUnit.SECONDS)) break;
									} catch (InterruptedException ignored) {
										// Simulates native/blocking call not immediately unwinding on interrupt
									}
								}
							} finally {
								onExit.run();
								pumpExited.countDown();
							}
						}, "test-stuck-live-pump");
						t.start();
						return t;
					}

					@Override
					public void unblockPump() {
						// Intentionally no-op to simulate delayed AudioTrack unblock
					}
				}, 150L);

		coord.setLiveMidiActive(true, null);
		assertTrue("Pump thread should start", pumpStarted.await(2, TimeUnit.SECONDS));
		assertTrue(coord.isPumpThreadAlive());

		try {
			boolean allowed = coord.beginSongPlay();
			assertFalse("beginSongPlay must NOT allow song output while old live pump thread is still alive", allowed);
			assertFalse("songPlaying must be rolled back to false on stop timeout", coord.isSongPlaying());
			assertTrue("Old live pump thread is still alive until unblocked", coord.isPumpThreadAlive());
			// Ensure no duplicate live pump can be spawned while old pump thread is still alive
			coord.ensurePumpForLiveMidi();
			assertTrue(coord.isPumpThreadAlive());
		} finally {
			releasePump.countDown();
		}

		assertTrue("Delayed pump thread should exit once unblocked", pumpExited.await(2, TimeUnit.SECONDS));
		long deadline = System.currentTimeMillis() + 1000;
		while (coord.isPumpThreadAlive() && System.currentTimeMillis() < deadline) {
			Thread.yield();
		}
		assertFalse("Pump thread must be dead after delayed exit", coord.isPumpThreadAlive());

		assertTrue("Next beginSongPlay must succeed once delayed pump thread has exited", coord.beginSongPlay());
		assertTrue(coord.isSongPlaying());
		coord.endSongPlay();
	}

	@Test
	public void beginSongPlay_whenCallerInterruptedDuringStopWait_refusesConcurrentOutputAndPreservesInterruptFlag() throws Exception {
		AtomicBoolean handleReady = new AtomicBoolean(true);
		AtomicBoolean globalPlayback = new AtomicBoolean(false);
		CountDownLatch pumpStarted = new CountDownLatch(1);
		CountDownLatch releasePump = new CountDownLatch(1);
		CountDownLatch callerEnteredJoin = new CountDownLatch(1);
		AtomicBoolean callerAllowed = new AtomicBoolean(true);
		AtomicBoolean callerInterruptPreserved = new AtomicBoolean(false);

		LiveMidiPumpCoordinator coord = new LiveMidiPumpCoordinator(
				handleReady::get,
				globalPlayback::get,
				new LiveMidiPumpCoordinator.PumpFactory() {
					@Override
					public Thread startPump(Runnable stopSignalCheck, Runnable onExit) {
						Thread t = new Thread(() -> {
							pumpStarted.countDown();
							try {
								while (true) {
									try {
										if (releasePump.await(5, TimeUnit.SECONDS)) break;
									} catch (InterruptedException ignored) {}
								}
							} finally {
								onExit.run();
							}
						}, "test-interrupt-pump");
						t.start();
						return t;
					}

					@Override
					public void unblockPump() {
						callerEnteredJoin.countDown();
					}
				}, 5000L);

		coord.setLiveMidiActive(true, null);
		assertTrue(pumpStarted.await(2, TimeUnit.SECONDS));

		Thread caller = new Thread(() -> {
			boolean allowed = coord.beginSongPlay();
			callerAllowed.set(allowed);
			callerInterruptPreserved.set(Thread.currentThread().isInterrupted());
		}, "test-interrupted-song-caller");

		try {
			caller.start();
			assertTrue(callerEnteredJoin.await(2, TimeUnit.SECONDS));
			long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
			while (caller.getState() != Thread.State.TIMED_WAITING
					&& caller.getState() != Thread.State.WAITING
					&& System.nanoTime() < waitDeadline) {
				LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
			}
			caller.interrupt();
			caller.join(2000);
			assertFalse("Caller must exit quickly when interrupted rather than hanging", caller.isAlive());
			assertFalse("beginSongPlay must refuse concurrent start when caller is interrupted while pump is alive",
					callerAllowed.get());
			assertTrue("Caller interrupt flag must be preserved", callerInterruptPreserved.get());
			assertFalse("songPlaying must be false after refused start", coord.isSongPlaying());
			assertTrue("Pump thread is still alive until released", coord.isPumpThreadAlive());
		} finally {
			releasePump.countDown();
		}
	}

	@Test
	public void productionSequence_globalPlaybackActiveTrueDuringSong_thenIdleThenReEnableLiveMidi() throws Exception {
		// Mirrors JNIHandler production order:
		// 1. Live MIDI active while idle (globalPlayback=false) -> pump running
		// 2. Song starts: JNIHandler sets STATE_PLAYING (globalPlayback=true), calls eng.play -> beginSongPlay()
		// 3. eng.play finishes -> endSongPlay() while globalPlayback is STILL true -> pump must NOT restart yet
		// 4. JNIHandler releases song AudioTrack, sets STATE_IDLE (globalPlayback=false), calls setLiveMidiActive(true) -> pump restarts
		AtomicBoolean handleReady = new AtomicBoolean(true);
		AtomicBoolean globalPlayback = new AtomicBoolean(false);
		AtomicInteger starts = new AtomicInteger(0);
		AtomicBoolean unblock = new AtomicBoolean(false);
		CountDownLatch firstStarted = new CountDownLatch(1);
		CountDownLatch secondStarted = new CountDownLatch(1);

		final LiveMidiPumpCoordinator[] holder = new LiveMidiPumpCoordinator[1];
		LiveMidiPumpCoordinator coord = new LiveMidiPumpCoordinator(
				handleReady::get,
				globalPlayback::get,
				new LiveMidiPumpCoordinator.PumpFactory() {
					@Override
					public Thread startPump(Runnable stopSignalCheck, Runnable onExit) {
						unblock.set(false);
						int n = starts.incrementAndGet();
						Thread t = new Thread(() -> {
							if (n == 1) firstStarted.countDown();
							if (n == 2) secondStarted.countDown();
							try {
								while (holder[0].shouldContinuePumping() && !unblock.get()) {
									try { Thread.sleep(5); } catch (InterruptedException e) { break; }
								}
							} finally {
								onExit.run();
							}
						}, "test-prod-seq-pump-" + n);
						t.start();
						return t;
					}

					@Override
					public void unblockPump() {
						unblock.set(true);
					}
				}, 1000L);
		holder[0] = coord;

		coord.setLiveMidiActive(true, null);
		assertTrue(firstStarted.await(2, TimeUnit.SECONDS));
		assertEquals(1, starts.get());

		// Song starts: JNIHandler sets STATE_PLAYING before eng.play()
		globalPlayback.set(true);
		assertTrue(coord.beginSongPlay());
		assertFalse(coord.isPumpThreadAlive());

		// Song renderLoop exits: eng.play() calls endSongPlay() while JNIHandler is still releasing song track (isActive == true)
		coord.endSongPlay();
		assertEquals("endSongPlay must NOT restart live pump while JNIHandler.isActive() is still true",
				1, starts.get());
		assertFalse(coord.isPumpThreadAlive());

		// JNIHandler sets STATE_IDLE and calls eng.setLiveMidiActive(true)
		globalPlayback.set(false);
		coord.setLiveMidiActive(true, null);
		assertTrue("Live pump must resume after STATE_IDLE + setLiveMidiActive(true)",
				secondStarted.await(2, TimeUnit.SECONDS));
		assertEquals(2, starts.get());
		assertTrue(coord.isPumpThreadAlive());

		coord.stopForRelease();
		assertFalse(coord.isPumpThreadAlive());
	}

	@Test
	public void disconnectOrRelease_withDelayedPumpExit_neverRevivesPumpOrDeadlocks() throws Exception {
		AtomicBoolean handleReady = new AtomicBoolean(true);
		AtomicBoolean globalPlayback = new AtomicBoolean(false);
		AtomicInteger starts = new AtomicInteger(0);
		CountDownLatch pumpStarted = new CountDownLatch(1);
		CountDownLatch releasePump = new CountDownLatch(1);
		CountDownLatch pumpExited = new CountDownLatch(1);

		LiveMidiPumpCoordinator coord = new LiveMidiPumpCoordinator(
				handleReady::get,
				globalPlayback::get,
				new LiveMidiPumpCoordinator.PumpFactory() {
					@Override
					public Thread startPump(Runnable stopSignalCheck, Runnable onExit) {
						starts.incrementAndGet();
						Thread t = new Thread(() -> {
							pumpStarted.countDown();
							try {
								while (true) {
									try {
										if (releasePump.await(5, TimeUnit.SECONDS)) break;
									} catch (InterruptedException ignored) {}
								}
							} finally {
								onExit.run();
								pumpExited.countDown();
							}
						}, "test-delayed-release-pump");
						t.start();
						return t;
					}

					@Override
					public void unblockPump() {}
				}, 100L);

		coord.setLiveMidiActive(true, null);
		assertTrue(pumpStarted.await(2, TimeUnit.SECONDS));
		assertEquals(1, starts.get());

		// Simulate device disconnect / engine release while pump thread is blocked
		handleReady.set(false);
		boolean stoppedImmediately = coord.stopForRelease();
		assertFalse("stopForRelease reports false while blocked pump is still alive", stoppedImmediately);
		assertFalse(coord.isLiveMidiActive());
		assertFalse(coord.isLivePumpRunning());

		// Unblock delayed pump thread -> onExit must run without deadlock and never revive pump
		releasePump.countDown();
		assertTrue("Delayed pump must exit cleanly without deadlocking lifecycleLock",
				pumpExited.await(2, TimeUnit.SECONDS));
		long deadline = System.currentTimeMillis() + 1000;
		while (coord.isPumpThreadAlive() && System.currentTimeMillis() < deadline) {
			Thread.yield();
		}
		assertFalse(coord.isPumpThreadAlive());
		assertEquals("Late pump exit after release must never start a new pump", 1, starts.get());
		assertFalse(coord.beginSongPlay());
	}
}
