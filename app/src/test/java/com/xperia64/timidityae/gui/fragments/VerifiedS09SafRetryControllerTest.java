package com.xperia64.timidityae.gui.fragments;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.xperia64.timidityae.util.MidiFolderVault;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Behavioral regression tests for SafRetryController (S09):
 * stale generation preemption, exponential backoff cap, retry cap,
 * resume/refresh recovery, and navigate-up prompt clearing.
 */
public class VerifiedS09SafRetryControllerTest {

    @Test
    public void staleGenerationResultIsIgnoredAndPreservesPendingState() {
        SafRetryController ctrl = new SafRetryController();
        List<String> stack = Arrays.asList("root", "folderA");
        List<String> names = Arrays.asList("Root", "Folder A");

        int g1 = ctrl.beginLoad(stack, names);
        SafRetryController.Outcome r1 = ctrl.onLoadResult(
                g1, false, true, MidiFolderVault.TREE_HIDDEN, stack, names);
        assertEquals(SafRetryController.Action.SCHEDULE_RETRY, r1.action);
        assertEquals(SafRetryController.BASE_DELAY_MS, r1.delayMs);
        assertEquals(1, r1.attempt);
        assertTrue(ctrl.isWaitingForProvider());

        int g2 = ctrl.beginLoad(stack, names);
        assertEquals(2, g2);
        // Same target keeps waiting/retry state
        assertTrue(ctrl.isWaitingForProvider());
        assertEquals(1, ctrl.getRetryAttempt());

        // Late result from g1 must be treated as STALE
        SafRetryController.Outcome stale = ctrl.onLoadResult(
                g1, false, false, MidiFolderVault.TREE_HEALTHY, stack, names);
        assertEquals(SafRetryController.Action.STALE, stale.action);
        assertTrue(ctrl.isWaitingForProvider());
        assertEquals(1, ctrl.getRetryAttempt());
    }

    @Test
    public void exponentialBackoffCapsAndStopsAtMaxAttempts() {
        SafRetryController ctrl = new SafRetryController();
        List<String> stack = Collections.singletonList("root");
        List<String> names = Collections.singletonList("Root");

        int gen = ctrl.beginLoad(stack, names);
        long[] expectedFirstFive = {600L, 1200L, 2400L, 4000L, 4000L};
        for (int i = 0; i < SafRetryController.MAX_ATTEMPTS; i++) {
            SafRetryController.Outcome out = ctrl.onLoadResult(
                    gen, true, true, MidiFolderVault.TREE_HIDDEN, stack, names);
            assertEquals(SafRetryController.Action.SCHEDULE_RETRY, out.action);
            assertEquals(i + 1, out.attempt);
            if (i < expectedFirstFive.length) {
                assertEquals(expectedFirstFive[i], out.delayMs);
            } else {
                assertEquals(SafRetryController.MAX_DELAY_MS, out.delayMs);
            }
        }

        // Attempt 91 must cap and record failed target for manual refresh
        SafRetryController.Outcome capped = ctrl.onLoadResult(
                gen, true, true, MidiFolderVault.TREE_HIDDEN, stack, names);
        assertEquals(SafRetryController.Action.RETRY_CAPPED, capped.action);
        assertEquals(SafRetryController.MAX_ATTEMPTS, capped.attempt);
        assertFalse(ctrl.isWaitingForProvider());
        assertNull(ctrl.getPendingDocIdStack());

        SafRetryController.TargetStack refresh = ctrl.resolveRefreshTarget(
                Collections.singletonList("other"), Collections.singletonList("Other"));
        assertNotNull(refresh);
        assertEquals(stack, refresh.docIds);
        assertEquals(names, refresh.names);
        assertEquals(0, ctrl.getRetryAttempt());
    }

    @Test
    public void resumeAndNavigateUpAndTargetSwitchResetCorrectly() {
        SafRetryController ctrl = new SafRetryController();
        List<String> stackA = Arrays.asList("root", "A");
        List<String> namesA = Arrays.asList("Root", "A");
        List<String> stackB = Arrays.asList("root", "B");
        List<String> namesB = Arrays.asList("Root", "B");

        int g1 = ctrl.beginLoad(stackA, namesA);
        ctrl.onLoadResult(g1, false, true, MidiFolderVault.TREE_HIDDEN, stackA, namesA);
        assertEquals(1, ctrl.getRetryAttempt());

        SafRetryController.TargetStack resume = ctrl.resolveResumeTarget();
        assertNotNull(resume);
        assertEquals(stackA, resume.docIds);
        assertEquals(0, ctrl.getRetryAttempt());
        assertTrue(ctrl.isWaitingForProvider());

        // Navigating up from prompt clears waiting state
        assertTrue(ctrl.consumeNavigateUpFromPrompt());
        assertFalse(ctrl.isWaitingForProvider());
        assertFalse(ctrl.consumeNavigateUpFromPrompt());

        // Switching to a different folder resets pending retry state
        int g2 = ctrl.beginLoad(stackA, namesA);
        ctrl.onLoadResult(g2, false, true, MidiFolderVault.TREE_HIDDEN, stackA, namesA);
        assertTrue(ctrl.isWaitingForProvider());
        ctrl.beginLoad(stackB, namesB);
        assertFalse(ctrl.isWaitingForProvider());
        assertEquals(0, ctrl.getRetryAttempt());
    }
}
