package com.xperia64.timidityae.gui.dialogs;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Per-dialog lifecycle and async callback gate for {@link CfgStudioDialog}.
 * Ensures late picker results and worker completions after dismiss or across
 * dismiss+reopen cannot touch a closed or newly opened dialog instance.
 */
final class CfgStudioSessionGate {
	final AtomicBoolean cancelled = new AtomicBoolean(false);
	private final ExecutorService worker;
	private final BooleanSupplier hostAlive;
	private final Consumer<Runnable> uiPoster;
	private final Object stateLock = new Object();
	private volatile boolean disposed = false;

	CfgStudioSessionGate(BooleanSupplier hostAlive, Consumer<Runnable> uiPoster) {
		this(Executors.newSingleThreadExecutor(), hostAlive, uiPoster);
	}

	CfgStudioSessionGate(ExecutorService worker, BooleanSupplier hostAlive, Consumer<Runnable> uiPoster) {
		this.worker = java.util.Objects.requireNonNull(worker, "worker");
		this.hostAlive = java.util.Objects.requireNonNull(hostAlive, "hostAlive");
		this.uiPoster = java.util.Objects.requireNonNull(uiPoster, "uiPoster");
	}

	boolean isAlive() {
		return !disposed && !worker.isShutdown() && hostAlive.getAsBoolean();
	}

	boolean isDisposed() {
		return disposed || worker.isShutdown();
	}

	boolean runWorker(Runnable task) {
		if (task == null || disposed || worker.isShutdown()) return false;
		try {
			worker.execute(task);
			return true;
		} catch (RejectedExecutionException ignored) {
			return false;
		}
	}

	void postUi(Runnable action) {
		if (action == null || !isAlive()) return;
		uiPoster.accept(() -> {
			if (isAlive()) action.run();
		});
	}

	boolean acceptPickerCallback(Runnable action) {
		if (action == null || !isAlive()) return false;
		action.run();
		return true;
	}

	void resetCancelIfActive() {
		synchronized (stateLock) {
			if (!disposed && !worker.isShutdown()) {
				cancelled.set(false);
			}
		}
	}

	boolean dispose() {
		synchronized (stateLock) {
			if (disposed && worker.isShutdown()) return false;
			disposed = true;
			cancelled.set(true);
			worker.shutdownNow();
			return true;
		}
	}
}
