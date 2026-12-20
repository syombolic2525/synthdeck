package com.xperia64.timidityae.gui.fragments;

import com.xperia64.timidityae.util.MidiFolderVault;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure state machine for SAF directory loading, transient empty-listing retries,
 * generation preemption, and manual refresh recovery in {@link FileBrowserFragment}.
 */
final class SafRetryController {
	static final int MAX_ATTEMPTS = 90;
	static final long BASE_DELAY_MS = 600L;
	static final long MAX_DELAY_MS = 4000L;

	enum Action {
		STALE,
		SUCCESS,
		SCHEDULE_RETRY,
		RETRY_CAPPED,
		FAILED
	}

	static final class Outcome {
		final Action action;
		final long delayMs;
		final int generation;
		final int attempt;

		Outcome(Action action, long delayMs, int generation, int attempt) {
			this.action = action;
			this.delayMs = delayMs;
			this.generation = generation;
			this.attempt = attempt;
		}
	}

	static final class TargetStack {
		final ArrayList<String> docIds;
		final ArrayList<String> names;

		TargetStack(List<String> docIds, List<String> names) {
			this.docIds = new ArrayList<>(docIds);
			this.names = names != null ? new ArrayList<>(names) : new ArrayList<>();
		}
	}

	private int loadGeneration = 0;
	private boolean waitingForProvider = false;
	private int retryAttempt = 0;
	private ArrayList<String> pendingDocIdStack;
	private ArrayList<String> pendingNameStack;
	private ArrayList<String> failedDocIdStack;
	private ArrayList<String> failedNameStack;

	int currentGeneration() {
		return loadGeneration;
	}

	int nextGeneration() {
		return ++loadGeneration;
	}

	boolean isWaitingForProvider() {
		return waitingForProvider;
	}

	int getRetryAttempt() {
		return retryAttempt;
	}

	ArrayList<String> getPendingDocIdStack() {
		return pendingDocIdStack == null ? null : new ArrayList<>(pendingDocIdStack);
	}

	ArrayList<String> getPendingNameStack() {
		return pendingNameStack == null ? null : new ArrayList<>(pendingNameStack);
	}

	void clearAll() {
		waitingForProvider = false;
		retryAttempt = 0;
		pendingDocIdStack = null;
		pendingNameStack = null;
		failedDocIdStack = null;
		failedNameStack = null;
	}

	int beginReset() {
		clearAll();
		return ++loadGeneration;
	}

	int beginSearch() {
		clearAll();
		return ++loadGeneration;
	}

	int beginLoad(List<String> targetDocStack, List<String> targetNameStack) {
		boolean samePendingTarget = waitingForProvider
				&& pendingDocIdStack != null
				&& targetDocStack != null
				&& pendingDocIdStack.equals(targetDocStack);
		failedDocIdStack = null;
		failedNameStack = null;
		if (!samePendingTarget) {
			waitingForProvider = false;
			retryAttempt = 0;
			pendingDocIdStack = null;
			pendingNameStack = null;
		}
		return ++loadGeneration;
	}

	Outcome onLoadResult(int generation, boolean itemsNull, boolean itemsEmpty, int treeHealth,
			List<String> targetDocStack, List<String> targetNameStack) {
		if (generation != loadGeneration) {
			return new Outcome(Action.STALE, 0L, generation, retryAttempt);
		}
		boolean retryHidden = (itemsNull || itemsEmpty) && treeHealth == MidiFolderVault.TREE_HIDDEN;
		if (retryHidden) {
			if (retryAttempt >= MAX_ATTEMPTS || targetDocStack == null || targetDocStack.isEmpty()) {
				waitingForProvider = false;
				retryAttempt = 0;
				pendingDocIdStack = null;
				pendingNameStack = null;
				if (targetDocStack != null && !targetDocStack.isEmpty()) {
					failedDocIdStack = new ArrayList<>(targetDocStack);
					failedNameStack = targetNameStack != null ? new ArrayList<>(targetNameStack) : new ArrayList<>();
				}
				return new Outcome(Action.RETRY_CAPPED, 0L, generation, MAX_ATTEMPTS);
			}
			waitingForProvider = true;
			retryAttempt++;
			pendingDocIdStack = new ArrayList<>(targetDocStack);
			pendingNameStack = targetNameStack != null ? new ArrayList<>(targetNameStack) : new ArrayList<>();
			failedDocIdStack = null;
			failedNameStack = null;
			long delay = BASE_DELAY_MS << Math.min(3, retryAttempt - 1);
			if (delay > MAX_DELAY_MS) delay = MAX_DELAY_MS;
			return new Outcome(Action.SCHEDULE_RETRY, delay, generation, retryAttempt);
		}
		boolean failed = itemsNull || (itemsEmpty && treeHealth != MidiFolderVault.TREE_HEALTHY);
		if (failed) {
			waitingForProvider = false;
			retryAttempt = 0;
			pendingDocIdStack = null;
			pendingNameStack = null;
			if (targetDocStack != null && !targetDocStack.isEmpty()) {
				failedDocIdStack = new ArrayList<>(targetDocStack);
				failedNameStack = targetNameStack != null ? new ArrayList<>(targetNameStack) : new ArrayList<>();
			}
			return new Outcome(Action.FAILED, 0L, generation, 0);
		}
		clearAll();
		return new Outcome(Action.SUCCESS, 0L, generation, 0);
	}

	TargetStack resolveResumeTarget() {
		if (waitingForProvider && pendingDocIdStack != null && pendingNameStack != null) {
			retryAttempt = 0;
			return new TargetStack(pendingDocIdStack, pendingNameStack);
		}
		return null;
	}

	TargetStack resolveRefreshTarget(List<String> currentDocStack, List<String> currentNameStack) {
		retryAttempt = 0;
		if (waitingForProvider && pendingDocIdStack != null && pendingNameStack != null) {
			return new TargetStack(pendingDocIdStack, pendingNameStack);
		}
		if (failedDocIdStack != null && failedNameStack != null) {
			return new TargetStack(failedDocIdStack, failedNameStack);
		}
		if (currentDocStack != null && !currentDocStack.isEmpty()) {
			return new TargetStack(currentDocStack, currentNameStack);
		}
		return null;
	}

	boolean consumeNavigateUpFromPrompt() {
		if (waitingForProvider || failedDocIdStack != null) {
			clearAll();
			return true;
		}
		return false;
	}
}
