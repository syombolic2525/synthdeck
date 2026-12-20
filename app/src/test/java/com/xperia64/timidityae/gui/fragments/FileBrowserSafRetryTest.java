package com.xperia64.timidityae.gui.fragments;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.xperia64.timidityae.util.MidiFolderVault;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/**
 * Scenario 3: SAF transient empty listing, retry backoff/cap, preemption, and recovery.
 */
public class FileBrowserSafRetryTest {

	private static List<String> stack(String... items) {
		return Arrays.asList(items);
	}

	@Test
	public void transientEmptyTwiceThenRecovers_stopsRetryingAndClearsPendingState() {
		SafRetryController ctrl = new SafRetryController();
		List<String> docA = stack("root", "folderA");
		List<String> nameA = stack("MIDI", "FolderA");

		// Attempt 1: empty + TREE_HIDDEN -> schedule retry #1 (600ms)
		int g1 = ctrl.beginLoad(docA, nameA);
		SafRetryController.Outcome o1 = ctrl.onLoadResult(g1, false, true, MidiFolderVault.TREE_HIDDEN, docA, nameA);
		assertEquals(SafRetryController.Action.SCHEDULE_RETRY, o1.action);
		assertEquals(600L, o1.delayMs);
		assertEquals(1, o1.attempt);
		assertTrue(ctrl.isWaitingForProvider());

		// Attempt 2: empty + TREE_HIDDEN -> schedule retry #2 (1200ms)
		int g2 = ctrl.beginLoad(docA, nameA);
		SafRetryController.Outcome o2 = ctrl.onLoadResult(g2, false, true, MidiFolderVault.TREE_HIDDEN, docA, nameA);
		assertEquals(SafRetryController.Action.SCHEDULE_RETRY, o2.action);
		assertEquals(1200L, o2.delayMs);
		assertEquals(2, o2.attempt);

		// Attempt 3: provider responds with normal items -> SUCCESS, retry state cleared
		int g3 = ctrl.beginLoad(docA, nameA);
		SafRetryController.Outcome o3 = ctrl.onLoadResult(g3, false, false, MidiFolderVault.TREE_HEALTHY, docA, nameA);
		assertEquals(SafRetryController.Action.SUCCESS, o3.action);
		assertFalse(ctrl.isWaitingForProvider());
		assertEquals(0, ctrl.getRetryAttempt());
		assertNull(ctrl.getPendingDocIdStack());
		assertNull(ctrl.resolveResumeTarget());
	}

	@Test
	public void rootHealthyAndChildGenuinelyEmpty_rendersImmediatelyWithoutRetry() {
		SafRetryController ctrl = new SafRetryController();
		List<String> docEmpty = stack("root", "emptyChild");
		List<String> nameEmpty = stack("MIDI", "EmptyChild");

		int g1 = ctrl.beginLoad(docEmpty, nameEmpty);
		SafRetryController.Outcome o1 = ctrl.onLoadResult(g1, false, true, MidiFolderVault.TREE_HEALTHY, docEmpty, nameEmpty);
		assertEquals(SafRetryController.Action.SUCCESS, o1.action);
		assertFalse(ctrl.isWaitingForProvider());
		assertEquals(0, ctrl.getRetryAttempt());
	}

	@Test
	public void revokedPermissionOrUnavailableTree_failsImmediatelyWithoutRetry() {
		SafRetryController ctrl = new SafRetryController();
		List<String> docA = stack("root", "folderA");
		List<String> nameA = stack("MIDI", "FolderA");

		int g1 = ctrl.beginLoad(docA, nameA);
		SafRetryController.Outcome o1 = ctrl.onLoadResult(g1, true, true, MidiFolderVault.TREE_UNAVAILABLE, docA, nameA);
		assertEquals(SafRetryController.Action.FAILED, o1.action);
		assertFalse(ctrl.isWaitingForProvider());
		assertEquals(0, ctrl.getRetryAttempt());
		assertNull(ctrl.resolveResumeTarget());

		// Manual refresh still retries the displayed failed folder rather than jumping to parent
		SafRetryController.TargetStack refresh = ctrl.resolveRefreshTarget(stack("root"), stack("MIDI"));
		assertNotNull(refresh);
		assertEquals(docA, refresh.docIds);
		assertEquals(nameA, refresh.names);
	}

	@Test
	public void moveAToBWhileAWaiting_ignoresLateAResponseAndDoesNotRevertToA() {
		SafRetryController ctrl = new SafRetryController();
		List<String> docA = stack("root", "folderA");
		List<String> nameA = stack("MIDI", "FolderA");
		List<String> docB = stack("root", "folderB");
		List<String> nameB = stack("MIDI", "FolderB");

		// Folder A starts loading and enters waiting/retry state
		int gA1 = ctrl.beginLoad(docA, nameA);
		SafRetryController.Outcome oA1 = ctrl.onLoadResult(gA1, false, true, MidiFolderVault.TREE_HIDDEN, docA, nameA);
		assertEquals(SafRetryController.Action.SCHEDULE_RETRY, oA1.action);
		assertTrue(ctrl.isWaitingForProvider());

		// A retry #2 is in flight, then user navigates to B
		int gA2 = ctrl.beginLoad(docA, nameA);
		int gB1 = ctrl.beginLoad(docB, nameB);

		// Navigating to B must immediately clear A's pending retry state
		assertFalse(ctrl.isWaitingForProvider());
		assertEquals(0, ctrl.getRetryAttempt());
		assertNull(ctrl.resolveResumeTarget());

		// Late response from A arrives -> must be ignored as STALE
		SafRetryController.Outcome lateA = ctrl.onLoadResult(gA2, false, false, MidiFolderVault.TREE_HEALTHY, docA, nameA);
		assertEquals(SafRetryController.Action.STALE, lateA.action);

		// B response arrives (genuinely empty folder B with healthy root) -> SUCCESS
		SafRetryController.Outcome oB1 = ctrl.onLoadResult(gB1, false, true, MidiFolderVault.TREE_HEALTHY, docB, nameB);
		assertEquals(SafRetryController.Action.SUCCESS, oB1.action);
		assertFalse(ctrl.isWaitingForProvider());
	}

	@Test
	public void retryCapReached_stopsAutoRetry_preservesManualRefresh_andSearchClearsState() {
		SafRetryController ctrl = new SafRetryController();
		List<String> docChild = stack("root", "childA");
		List<String> nameChild = stack("MIDI", "ChildA");
		List<String> parentDocs = stack("root");
		List<String> parentNames = stack("MIDI");

		// Exhaust MAX_ATTEMPTS
		for (int i = 1; i <= SafRetryController.MAX_ATTEMPTS; i++) {
			int g = ctrl.beginLoad(docChild, nameChild);
			SafRetryController.Outcome o = ctrl.onLoadResult(g, false, true, MidiFolderVault.TREE_HIDDEN, docChild, nameChild);
			assertEquals(SafRetryController.Action.SCHEDULE_RETRY, o.action);
			assertTrue(o.delayMs <= SafRetryController.MAX_DELAY_MS);
		}
		// Next attempt hits cap
		int gCap = ctrl.beginLoad(docChild, nameChild);
		SafRetryController.Outcome capped = ctrl.onLoadResult(gCap, false, true, MidiFolderVault.TREE_HIDDEN, docChild, nameChild);
		assertEquals(SafRetryController.Action.RETRY_CAPPED, capped.action);
		assertFalse(ctrl.isWaitingForProvider());
		assertEquals(0, ctrl.getRetryAttempt());

		// onResume after retry cap does NOT auto-retry infinitely
		assertNull(ctrl.resolveResumeTarget());

		// Manual refresh after retry cap retries childA (the displayed breadcrumb), NOT parent
		SafRetryController.TargetStack refreshTarget = ctrl.resolveRefreshTarget(parentDocs, parentNames);
		assertNotNull(refreshTarget);
		assertEquals(docChild, refreshTarget.docIds);
		assertEquals(nameChild, refreshTarget.names);

		// NavigateUp from capped prompt clears prompt state and returns to parent
		assertTrue(ctrl.consumeNavigateUpFromPrompt());
		SafRetryController.TargetStack afterUp = ctrl.resolveRefreshTarget(parentDocs, parentNames);
		assertNotNull(afterUp);
		assertEquals(parentDocs, afterUp.docIds);

		// Starting search while waiting for provider clears waiting state so resume/refresh won't jump back
		int gWait = ctrl.beginLoad(docChild, nameChild);
		assertEquals(SafRetryController.Action.SCHEDULE_RETRY,
				ctrl.onLoadResult(gWait, false, true, MidiFolderVault.TREE_HIDDEN, docChild, nameChild).action);
		assertTrue(ctrl.isWaitingForProvider());
		ctrl.beginSearch();
		assertFalse(ctrl.isWaitingForProvider());
		assertNull(ctrl.resolveResumeTarget());
		SafRetryController.TargetStack afterSearch = ctrl.resolveRefreshTarget(parentDocs, parentNames);
		assertEquals(parentDocs, afterSearch.docIds);
	}
}
