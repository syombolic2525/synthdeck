package com.xperia64.timidityae;

import org.junit.Test;
import static org.junit.Assert.*;

public class BluetoothStartPauseGuardTest {
    @Test public void startupOrResumeConsumesOnlyOneUntimedPause() {
        BluetoothStartPauseGuard guard = new BluetoothStartPauseGuard();
        assertFalse(guard.consume(50, true, -1, 0, 0, 0));
        guard.outputStarted(100);
        assertTrue(guard.consume(612, true, -1, 0, 0, 0));
        assertFalse(guard.consume(613, true, -1, 0, 0, 0));
        guard.outputStarted(900);
        assertTrue(guard.consume(967, true, -1, 0, 0, 0));
    }

    @Test public void forwardsOrdinaryAndLatePause() {
        BluetoothStartPauseGuard guard = new BluetoothStartPauseGuard();
        guard.outputStarted(100);
        assertFalse(guard.consume(130, false, -1, 0, 0, 0));
        assertFalse(guard.consume(131, true, 3, 0, 0, 0));
        assertFalse(guard.consume(132, true, -1, 257, 0, 0));
        assertFalse(guard.consume(133, true, -1, 0, 120, 133));
        assertFalse(guard.consume(851, true, -1, 0, 0, 0));
    }
}
