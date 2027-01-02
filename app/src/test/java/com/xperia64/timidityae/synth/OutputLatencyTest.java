package com.xperia64.timidityae.synth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.media.AudioDeviceInfo;

import org.junit.After;
import org.junit.Test;

/** JVM tests for the Bluetooth latency arithmetic (no device required). */
public class OutputLatencyTest {

	@After
	public void tearDown() {
		OutputLatency.configure(OutputLatency.DEFAULT_BLUETOOTH_MS, false, false);
	}

	@Test
	public void clampsToSaneRange() {
		assertEquals(0, OutputLatency.clampMs(-1));
		assertEquals(0, OutputLatency.clampMs(0));
		assertEquals(150, OutputLatency.clampMs(150));
		assertEquals(OutputLatency.MAX_MS, OutputLatency.clampMs(5000));
	}

	@Test
	public void appliesOnlyForBluetoothOrForced() {
		assertEquals(0, OutputLatency.effectiveLatencyMs(150, false, false));
		assertEquals(150, OutputLatency.effectiveLatencyMs(150, false, true));
		assertEquals(150, OutputLatency.effectiveLatencyMs(150, true, false));
		assertEquals(150, OutputLatency.effectiveLatencyMs(150, true, true));
		assertEquals(0, OutputLatency.effectiveLatencyMs(0, true, true));
		// Out-of-range configuration is clamped before it is applied.
		assertEquals(OutputLatency.MAX_MS, OutputLatency.effectiveLatencyMs(9999, false, true));
	}

	@Test
	public void audiblePositionNeverGoesNegative() {
		assertEquals(59850L, OutputLatency.audiblePositionMs(60000L, 150));
		assertEquals(0L, OutputLatency.audiblePositionMs(100L, 150));
		assertEquals(100L, OutputLatency.audiblePositionMs(100L, 0));
		assertEquals(100L, OutputLatency.audiblePositionMs(100L, -5));
	}

	@Test
	public void recognisesBluetoothRoutes() {
		assertTrue(OutputLatency.isBluetoothType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP));
		assertTrue(OutputLatency.isBluetoothType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO));
		assertTrue(OutputLatency.isBluetoothType(AudioDeviceInfo.TYPE_HEARING_AID));
		assertTrue(OutputLatency.isBluetoothType(26)); // TYPE_BLE_HEADSET
		assertTrue(OutputLatency.isBluetoothType(27)); // TYPE_BLE_SPEAKER
		assertTrue(OutputLatency.isBluetoothType(30)); // TYPE_BLE_BROADCAST
		assertFalse(OutputLatency.isBluetoothType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER));
		assertFalse(OutputLatency.isBluetoothType(AudioDeviceInfo.TYPE_WIRED_HEADPHONES));
		assertFalse(OutputLatency.isBluetoothType(AudioDeviceInfo.TYPE_USB_DEVICE));
	}

	@Test
	public void manualOverrideFlagTracksExplicitAndLegacyConfigure() {
		OutputLatency.configure(OutputLatency.DEFAULT_BLUETOOTH_MS, false, true);
		assertEquals(OutputLatency.DEFAULT_BLUETOOTH_MS, OutputLatency.getConfiguredMs());
		assertFalse(OutputLatency.isForced());
		assertTrue(OutputLatency.isManualOverride());

		OutputLatency.configure(OutputLatency.DEFAULT_BLUETOOTH_MS, false, false);
		assertFalse(OutputLatency.isManualOverride());

		OutputLatency.configure(OutputLatency.DEFAULT_BLUETOOTH_MS, false);
		assertFalse(OutputLatency.isManualOverride());

		OutputLatency.configure(220, false);
		assertEquals(220, OutputLatency.getConfiguredMs());
		assertTrue(OutputLatency.isManualOverride());
	}
}
