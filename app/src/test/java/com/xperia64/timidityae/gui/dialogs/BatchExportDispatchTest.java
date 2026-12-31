package com.xperia64.timidityae.gui.dialogs;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BatchExportDispatchTest {
    @Test public void expiredJobNeverRunsWhenMainThreadRecovers() {
        AtomicReference<Runnable> queued = new AtomicReference<>();
        AtomicInteger writes = new AtomicInteger();
        assertFalse(BatchExportDialog.dispatchWrite(queued::set, writes::incrementAndGet, 0));
        queued.get().run();
        assertEquals(0, writes.get());
    }

    @Test public void completedDispatchStillWaitsForItsRender() {
        AtomicInteger writes = new AtomicInteger();
        assertTrue(BatchExportDialog.dispatchWrite(Runnable::run, writes::incrementAndGet, 0));
        assertEquals(1, writes.get());
    }
}
