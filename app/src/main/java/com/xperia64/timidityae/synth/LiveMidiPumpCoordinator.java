package com.xperia64.timidityae.synth;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * Coordinates lifecycle transitions between live MIDI audio pumping and song playback
 * so live audio and song playback never run concurrently, threads never leak, and live
 * monitoring resumes cleanly after song playback ends.
 */
final class LiveMidiPumpCoordinator {
	static final long DEFAULT_STOP_JOIN_TIMEOUT_MS = 2000L;

	interface PumpFactory {
		Thread startPump(Runnable stopSignalCheck, Runnable onExit);
		void unblockPump();
	}

	private final Object lifecycleLock = new Object();
	private final BooleanSupplier handleReady;
	private final BooleanSupplier globalPlaybackActive;
	private final PumpFactory pumpFactory;
	private final long stopJoinTimeoutMs;

	private volatile boolean liveMidiActive = false;
	private volatile boolean songPlaying = false;
	private volatile boolean livePumpRunning = false;
	private final AtomicReference<Thread> liveAudioThread = new AtomicReference<>();

	LiveMidiPumpCoordinator(BooleanSupplier handleReady, BooleanSupplier globalPlaybackActive, PumpFactory pumpFactory) {
		this(handleReady, globalPlaybackActive, pumpFactory, DEFAULT_STOP_JOIN_TIMEOUT_MS);
	}

	LiveMidiPumpCoordinator(BooleanSupplier handleReady, BooleanSupplier globalPlaybackActive,
							PumpFactory pumpFactory, long stopJoinTimeoutMs) {
		this.handleReady = handleReady;
		this.globalPlaybackActive = globalPlaybackActive;
		this.pumpFactory = pumpFactory;
		this.stopJoinTimeoutMs = Math.max(1L, stopJoinTimeoutMs);
	}

	Object lock() {
		return lifecycleLock;
	}

	boolean isLiveMidiActive() {
		return liveMidiActive;
	}

	boolean isSongPlaying() {
		return songPlaying;
	}

	boolean isLivePumpRunning() {
		return livePumpRunning;
	}

	boolean isPumpThreadAlive() {
		Thread t = liveAudioThread.get();
		return t != null && t.isAlive();
	}

	boolean shouldContinuePumping() {
		return livePumpRunning && liveMidiActive && !songPlaying
				&& handleReady.getAsBoolean() && !globalPlaybackActive.getAsBoolean();
	}

	void setLiveMidiActive(boolean active, Runnable onDeactivated) {
		synchronized (lifecycleLock) {
			liveMidiActive = active;
			if (active && handleReady.getAsBoolean() && !songPlaying && !globalPlaybackActive.getAsBoolean()) {
				startPumpLocked();
			} else if (!active) {
				stopPumpLocked();
				if (onDeactivated != null) onDeactivated.run();
			}
		}
	}

	void ensurePumpForLiveMidi() {
		synchronized (lifecycleLock) {
			if (liveMidiActive && handleReady.getAsBoolean() && !songPlaying && !globalPlaybackActive.getAsBoolean()) {
				startPumpLocked();
			}
		}
	}

	boolean beginSongPlay() {
		synchronized (lifecycleLock) {
			if (!handleReady.getAsBoolean()) return false;
			songPlaying = true;
			if (!stopPumpLocked()) {
				// Old live pump thread is still alive/rendering; refuse concurrent song output.
				// Keep livePumpRunning=false so the old pump exits once unblocked, and reset
				// songPlaying=false so a subsequent retry can succeed once it exits.
				songPlaying = false;
				return false;
			}
			return true;
		}
	}

	void endSongPlay() {
		synchronized (lifecycleLock) {
			songPlaying = false;
			if (liveMidiActive && handleReady.getAsBoolean() && !globalPlaybackActive.getAsBoolean()) {
				startPumpLocked();
			}
		}
	}

	boolean stopForRelease() {
		synchronized (lifecycleLock) {
			livePumpRunning = false;
			liveMidiActive = false;
			return stopPumpLocked();
		}
	}

	void startPumpLocked() {
		if (!liveMidiActive || songPlaying || globalPlaybackActive.getAsBoolean() || !handleReady.getAsBoolean()) return;
		Thread existing = liveAudioThread.get();
		if (existing != null && existing.isAlive()) return;
		livePumpRunning = true;
		final AtomicBoolean exited = new AtomicBoolean(false);
		final AtomicReference<Thread> selfRef = new AtomicReference<>();
		// Lock-free exit callback: never acquires lifecycleLock, preventing deadlock if
		// stopPumpLocked() is holding lifecycleLock during Thread.join().
		Runnable onExit = () -> {
			exited.set(true);
			Thread me = selfRef.get();
			if (me != null) {
				liveAudioThread.compareAndSet(me, null);
			}
		};
		Thread started = pumpFactory.startPump(this::shouldContinuePumping, onExit);
		selfRef.set(started);
		if (started != null) {
			liveAudioThread.set(started);
			if (exited.get() || !started.isAlive()) {
				liveAudioThread.compareAndSet(started, null);
			}
		} else {
			livePumpRunning = false;
		}
	}

	boolean stopPumpLocked() {
		livePumpRunning = false;
		pumpFactory.unblockPump();
		Thread t = liveAudioThread.get();
		if (t == null || !t.isAlive()) {
			if (t != null) liveAudioThread.compareAndSet(t, null);
			return true;
		}
		t.interrupt();
		try {
			t.join(stopJoinTimeoutMs);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		if (!t.isAlive()) {
			liveAudioThread.compareAndSet(t, null);
			return true;
		}
		return false;
	}
}
