package com.xperia64.timidityae;

/** Some AVRCP receivers send a timestamp-less PAUSE every time A2DP starts. */
final class BluetoothStartPauseGuard {
    private long startMs = -1;

    synchronized void outputStarted(long nowMs) {
        startMs = nowMs;
    }

    synchronized boolean consume(long nowMs, boolean bluetoothOutput, int deviceId,
                                int source, long downTime, long eventTime) {
        if (!bluetoothOutput || deviceId != -1 || source != 0 || downTime != 0 || eventTime != 0
                || startMs < 0 || nowMs < startMs || nowMs - startMs > 750) {
            return false;
        }
        startMs = -1;
        return true;
    }
}
