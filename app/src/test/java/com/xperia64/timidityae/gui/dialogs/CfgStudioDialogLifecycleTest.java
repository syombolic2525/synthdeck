package com.xperia64.timidityae.gui.dialogs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Scenario 4a: CfgStudioDialog lifecycle isolation across dismiss and dismiss+reopen.
 */
public class CfgStudioDialogLifecycleTest {

	@Test
	public void latePickerAndWorkerCallbacksAfterDismiss_areDroppedWithoutThrowing() throws Exception {
		AtomicBoolean showing = new AtomicBoolean(true);
		List<Runnable> uiQueue = new ArrayList<>();
		CfgStudioSessionGate gate = new CfgStudioSessionGate(showing::get, uiQueue::add);

		CountDownLatch workerStarted = new CountDownLatch(1);
		CountDownLatch allowWorkerFinish = new CountDownLatch(1);
		AtomicInteger uiUpdates = new AtomicInteger(0);
		AtomicInteger pickerAccepted = new AtomicInteger(0);

		assertTrue(gate.runWorker(() -> {
			workerStarted.countDown();
			try {
				allowWorkerFinish.await(2, TimeUnit.SECONDS);
			} catch (InterruptedException ignored) {
				// Expected on dispose() -> shutdownNow()
			}
			gate.postUi(uiUpdates::incrementAndGet);
		}));
		assertTrue(workerStarted.await(2, TimeUnit.SECONDS));

		// Dismiss dialog while worker is running
		showing.set(false);
		assertTrue(gate.dispose());
		allowWorkerFinish.countDown();

		// Late picker callback after dismiss must be rejected
		assertFalse(gate.acceptPickerCallback(pickerAccepted::incrementAndGet));
		assertEquals(0, pickerAccepted.get());

		// Submitting new worker after dismiss must be rejected cleanly (no RejectedExecutionException)
		assertFalse(gate.runWorker(() -> uiUpdates.addAndGet(100)));

		// Even if a UI Runnable was already queued before dismiss, running it must be a no-op
		for (Runnable r : uiQueue) {
			r.run();
		}
		assertEquals(0, uiUpdates.get());
	}

	@Test
	public void dismissAndReopen_staleCallbacksFromOldDialogNeverAffectNewDialog() {
		List<Runnable> uiQueue = new ArrayList<>();
		AtomicBoolean dialog1Showing = new AtomicBoolean(true);
		AtomicBoolean dialog2Showing = new AtomicBoolean(true);

		CfgStudioSessionGate gate1 = new CfgStudioSessionGate(dialog1Showing::get, uiQueue::add);
		StringBuilder sharedSaveTarget = new StringBuilder();

		// Queue a pending UI update from dialog 1 before dismiss
		gate1.postUi(() -> sharedSaveTarget.append("STALE_DIALOG_1"));

		// Dismiss dialog 1 and immediately open dialog 2
		dialog1Showing.set(false);
		gate1.dispose();

		CfgStudioSessionGate gate2 = new CfgStudioSessionGate(dialog2Showing::get, uiQueue::add);
		assertTrue(gate2.isAlive());

		// Late picker callback targeting dialog 1 is dropped
		assertFalse(gate1.acceptPickerCallback(() -> sharedSaveTarget.append("STALE_PICKER_1")));

		// New picker callback targeting dialog 2 succeeds
		assertTrue(gate2.acceptPickerCallback(() -> sharedSaveTarget.append("DIALOG_2_SAVE")));
		gate2.postUi(() -> sharedSaveTarget.append(":DONE"));

		// Drain UI queue
		for (Runnable r : uiQueue) {
			r.run();
		}
		assertEquals("DIALOG_2_SAVE:DONE", sharedSaveTarget.toString());
		gate2.dispose();
	}

	@Test
	public void volumeDataSourcePageUrlIsValidHttpsUrl() {
		assertEquals("https://timidity.s11.xrea.com/storeroom.htm",
				ReleaseInfoDialogs.safeHttpsUrl(CfgStudioDialog.VOLUME_DATA_PAGE_URL));
	}
}
