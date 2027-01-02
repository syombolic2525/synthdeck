package com.xperia64.timidityae.synth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.media.AudioDeviceInfo;

import com.xperia64.timidityae.synth.AudioLatencyMonitor.RouteKind;
import com.xperia64.timidityae.synth.AudioLatencyMonitor.Snapshot;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** JVM unit tests for {@link AudioLatencyMonitor}. */
public class AudioLatencyMonitorTest {

	@Before
	public void setUp() {
		AudioLatencyMonitor.resetSmoothing();
		OutputLatency.configure(OutputLatency.DEFAULT_BLUETOOTH_MS, false, false);
	}

	@After
	public void tearDown() {
		OutputLatency.configure(OutputLatency.DEFAULT_BLUETOOTH_MS, false, false);
	}

	@Test
	public void classifiesAllDeviceTypes() {
		assertEquals(RouteKind.BLUETOOTH_A2DP,
				AudioLatencyMonitor.classifyDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP));
		assertEquals(RouteKind.BLUETOOTH_LE,
				AudioLatencyMonitor.classifyDeviceType(26)); // TYPE_BLE_HEADSET
		assertEquals(RouteKind.BLUETOOTH_LE,
				AudioLatencyMonitor.classifyDeviceType(27)); // TYPE_BLE_SPEAKER
		assertEquals(RouteKind.BLUETOOTH_LE,
				AudioLatencyMonitor.classifyDeviceType(30)); // TYPE_BLE_BROADCAST
		assertEquals(RouteKind.BLUETOOTH_SCO,
				AudioLatencyMonitor.classifyDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO));
		assertEquals(RouteKind.HEARING_AID,
				AudioLatencyMonitor.classifyDeviceType(AudioDeviceInfo.TYPE_HEARING_AID));

		assertEquals(RouteKind.STANDARD,
				AudioLatencyMonitor.classifyDeviceType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER));
		assertEquals(RouteKind.STANDARD,
				AudioLatencyMonitor.classifyDeviceType(AudioDeviceInfo.TYPE_WIRED_HEADPHONES));
		assertEquals(RouteKind.STANDARD,
				AudioLatencyMonitor.classifyDeviceType(AudioDeviceInfo.TYPE_USB_DEVICE));
		assertEquals(RouteKind.STANDARD,
				AudioLatencyMonitor.classifyDeviceType(0));
	}

	@Test
	public void identifiesBluetoothRoutes() {
		assertFalse(AudioLatencyMonitor.isBluetoothRoute(null));
		assertFalse(AudioLatencyMonitor.isBluetoothRoute(RouteKind.STANDARD));
		assertTrue(AudioLatencyMonitor.isBluetoothRoute(RouteKind.BLUETOOTH_A2DP));
		assertTrue(AudioLatencyMonitor.isBluetoothRoute(RouteKind.BLUETOOTH_LE));
		assertTrue(AudioLatencyMonitor.isBluetoothRoute(RouteKind.BLUETOOTH_SCO));
		assertTrue(AudioLatencyMonitor.isBluetoothRoute(RouteKind.HEARING_AID));
	}

	@Test
	public void returnsExpectedDefaultLatencyForEachRoute() {
		assertEquals(30, AudioLatencyMonitor.defaultLatencyMsForRoute(null));
		assertEquals(30, AudioLatencyMonitor.defaultLatencyMsForRoute(RouteKind.STANDARD));
		assertEquals(200, AudioLatencyMonitor.defaultLatencyMsForRoute(RouteKind.BLUETOOTH_A2DP));
		assertEquals(75, AudioLatencyMonitor.defaultLatencyMsForRoute(RouteKind.BLUETOOTH_LE));
		assertEquals(160, AudioLatencyMonitor.defaultLatencyMsForRoute(RouteKind.BLUETOOTH_SCO));
		assertEquals(140, AudioLatencyMonitor.defaultLatencyMsForRoute(RouteKind.HEARING_AID));
	}

	@Test
	public void subtractsAudioTrackRingBufferFromGetLatency() {
		// 4800 frames at 48000 Hz = 100 ms ring buffer.
		// AudioTrack.getLatency() = 135 ms -> downstream HAL latency = 35 ms.
		assertEquals(35, AudioLatencyMonitor.computeDownstreamLatencyMs(135, 4800, 48000, 0));

		// When getLatency() <= ring buffer (e.g. 90 ms <= 100 ms), HAL estimate <= 0 is ignored.
		assertEquals(0, AudioLatencyMonitor.computeDownstreamLatencyMs(90, 4800, 48000, 0));
		assertEquals(25, AudioLatencyMonitor.computeDownstreamLatencyMs(90, 4800, 48000, 25));

		// Zero buffer frames or invalid sample rate does not crash or subtract garbage.
		assertEquals(42, AudioLatencyMonitor.computeDownstreamLatencyMs(42, 0, 48000, 0));
		assertEquals(42, AudioLatencyMonitor.computeDownstreamLatencyMs(42, 4800, 0, 0));
	}

	@Test
	public void bluetoothWarmupIsIndependentOfVisualizerPollRate() {
		double fft = 200, piano = 200;
		for (int i = 0; i < 2; i++) fft = AudioLatencyMonitor.smoothMeasurement(fft, 265, 500);
		for (int i = 0; i < 4; i++) piano = AudioLatencyMonitor.smoothMeasurement(piano, 265, 250);
		assertEquals(fft, piano, 0.0001);
		assertTrue(265 - fft < 6);
	}

	@Test
	public void combinesTimestampLagAndHalLatencyCleanly() {
		// Both valid: timestampLagMs (38) > halFromGetLatency (130 - 100 = 30) -> 38.
		assertEquals(38, AudioLatencyMonitor.computeDownstreamLatencyMs(130, 4800, 48000, 38));

		// BT HAL reports larger sink delay via getLatency() (320 - 100 = 220) than timestampLagMs (45) -> 220.
		assertEquals(220, AudioLatencyMonitor.computeDownstreamLatencyMs(320, 4800, 48000, 45));

		// Timestamp valid alone when getLatency is 0 or out of bounds (>800 after buffer subtraction).
		assertEquals(60, AudioLatencyMonitor.computeDownstreamLatencyMs(0, 4800, 48000, 60));
		assertEquals(60, AudioLatencyMonitor.computeDownstreamLatencyMs(1200, 4800, 48000, 60));

		// Out-of-bounds (>800) or non-positive values are discarded.
		assertEquals(0, AudioLatencyMonitor.computeDownstreamLatencyMs(1200, 4800, 48000, 950));
		assertEquals(0, AudioLatencyMonitor.computeDownstreamLatencyMs(-10, 4800, 48000, -5));
		assertEquals(180, AudioLatencyMonitor.computeDownstreamLatencyMs(280, 4800, 48000, 950));
	}

	@Test
	public void enforcesRouteFloorsAndCapsForEffectiveLatency() {
		// STANDARD: default 30, clamped [10, 140] when measured > 0.
		assertEquals(30, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.STANDARD, 0, 0));
		assertEquals(10, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.STANDARD, 4, 0));
		assertEquals(55, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.STANDARD, 55, 0));
		assertEquals(140, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.STANDARD, 300, 0));

		// BLUETOOTH_A2DP: floor 200, cap 800.
		assertEquals(200, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.BLUETOOTH_A2DP, 0, 0));
		assertEquals(200, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.BLUETOOTH_A2DP, 120, 0));
		assertEquals(340, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.BLUETOOTH_A2DP, 340, 0));
		assertEquals(800, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.BLUETOOTH_A2DP, 950, 0));

		// BLUETOOTH_LE: floor 75, cap 500.
		assertEquals(75, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.BLUETOOTH_LE, 0, 0));
		assertEquals(75, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.BLUETOOTH_LE, 40, 0));
		assertEquals(125, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.BLUETOOTH_LE, 125, 0));
		assertEquals(500, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.BLUETOOTH_LE, 700, 0));

		// BLUETOOTH_SCO: floor 160, cap 600.
		assertEquals(160, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.BLUETOOTH_SCO, 0, 0));
		assertEquals(160, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.BLUETOOTH_SCO, 90, 0));
		assertEquals(260, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.BLUETOOTH_SCO, 260, 0));
		assertEquals(600, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.BLUETOOTH_SCO, 800, 0));

		// HEARING_AID: floor 140, cap 600.
		assertEquals(140, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.HEARING_AID, 0, 0));
		assertEquals(140, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.HEARING_AID, 80, 0));
		assertEquals(220, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.HEARING_AID, 220, 0));
		assertEquals(600, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.HEARING_AID, 750, 0));
	}

	@Test
	public void appliesUserOffsetsAndClampsFinalBounds() {
		assertEquals(250, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.BLUETOOTH_A2DP, 0, 50));
		assertEquals(120, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.BLUETOOTH_A2DP, 0, -80));

		// Lower bound -200 ms.
		assertEquals(-200, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.STANDARD, 10, -300));
		assertEquals(-170, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.STANDARD, 0, -200));

		// Upper bound 1000 ms.
		assertEquals(1000, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.BLUETOOTH_A2DP, 800, 400));
		assertEquals(1000, AudioLatencyMonitor.computeEffectiveLatencyMs(RouteKind.BLUETOOTH_SCO, 600, 500));
	}

	@Test
	public void sampleHandlesNullTrackAndContextSafely() {
		Snapshot snap = AudioLatencyMonitor.sample(null, null);
		assertNotNull(snap);
		assertEquals(RouteKind.STANDARD, snap.routeKind);
		assertFalse(snap.isBluetooth);
		assertEquals("", snap.deviceName);
		assertEquals(30, snap.autoBaseLatencyMs);
		assertEquals(0, snap.measuredDownstreamMs);
	}

	@Test
	public void calibratedLatencyHandlesNullSnapshotAndNullPrefs() {
		assertEquals(0, AudioLatencyMonitor.calibratedLatency(null, (android.content.SharedPreferences) null));
		assertEquals(0, AudioLatencyMonitor.calibratedLatency(null, 50));
		Snapshot snap = new Snapshot(RouteKind.STANDARD, false, "", 30, 0);
		assertEquals(30, AudioLatencyMonitor.calibratedLatency(snap, (android.content.SharedPreferences) null));
	}

	@Test
	public void calibratedLatencyRespectsExplicitManualBluetoothOverride() {
		Snapshot btSnap = new Snapshot(RouteKind.BLUETOOTH_A2DP, true, "BT", 240, 240);
		Snapshot stdSnap = new Snapshot(RouteKind.STANDARD, false, "Speaker", 30, 30);

		// Explicit manual override at exact default 150 ms overrides auto-detection on Bluetooth.
		OutputLatency.configure(OutputLatency.DEFAULT_BLUETOOTH_MS, false, true);
		assertEquals(150, AudioLatencyMonitor.calibratedLatency(btSnap, 0));
		assertEquals(170, AudioLatencyMonitor.calibratedLatency(btSnap, 20));
		assertEquals(30, AudioLatencyMonitor.calibratedLatency(stdSnap, 0));

		// With manualOverride disabled, auto-detection runs even when configuredMs differs from default.
		OutputLatency.configure(OutputLatency.DEFAULT_BLUETOOTH_MS, false, false);
		assertEquals(240, AudioLatencyMonitor.calibratedLatency(btSnap, 0));
		OutputLatency.configure(220, false, false);
		assertEquals(240, AudioLatencyMonitor.calibratedLatency(btSnap, 0));

		// Force still applies to all outputs even when manualOverride is false.
		OutputLatency.configure(OutputLatency.DEFAULT_BLUETOOTH_MS, true, false);
		assertEquals(150, AudioLatencyMonitor.calibratedLatency(stdSnap, 0));
	}
}
