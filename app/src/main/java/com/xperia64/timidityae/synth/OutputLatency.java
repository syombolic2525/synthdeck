/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.synth;

import android.media.AudioDeviceInfo;
import android.media.AudioTrack;
import android.os.SystemClock;

import com.xperia64.timidityae.JNIHandler;

/**
 * Bluetooth output latency compensation for the on-screen position.
 *
 * <p>Bluetooth sinks buffer audio before it is heard (SBC/AAC typically add
 * 100-250 ms). The engine clock runs ahead of what the speaker emits, so the
 * piano roll, the seek readout and the media-session position subtract a
 * configurable delay while a Bluetooth route is active. Wired and USB outputs
 * are not compensated unless the user forces it (manual override).</p>
 *
 * <p>The pure arithmetic lives in static methods so it can be unit-tested on
 * the JVM; {@link #currentLatencyMs()} adds the live route check.</p>
 */
public final class OutputLatency {

	public static final int DEFAULT_BLUETOOTH_MS = 150;
	public static final int MAX_MS = 1000;
	private static final long ROUTE_CHECK_INTERVAL_MS = 2000L;

	private static volatile int configuredMs = DEFAULT_BLUETOOTH_MS;
	private static volatile boolean forceAllOutputs = false;
	private static volatile boolean manualBluetoothOverride = false;
	private static volatile boolean bluetoothRouted = false;
	private static volatile boolean routeChecked = false;
	private static volatile long lastRouteCheckMs = 0L;

	private OutputLatency() {
	}

	/** Keeps the configured value in a sane range. */
	public static int clampMs(int ms) {
		return Math.max(0, Math.min(MAX_MS, ms));
	}

	/**
	 * Latency to subtract for the current route. Zero unless a Bluetooth
	 * output is active or the user forced compensation on every output.
	 */
	public static int effectiveLatencyMs(int configured, boolean force, boolean bluetooth) {
		int ms = clampMs(configured);
		return (bluetooth || force) ? ms : 0;
	}

	/** Engine time minus the audible delay, never below zero. */
	public static long audiblePositionMs(long engineMs, int latencyMs) {
		return Math.max(0L, engineMs - Math.max(0, latencyMs));
	}

	/** A2DP/SCO and the LE audio profiles are the routes that buffer audio. */
	public static boolean isBluetoothType(int type) {
		return type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
				|| type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
				|| type == 23 /* TYPE_HEARING_AID (API 28 constant, same value) */
				|| type == 26 /* TYPE_BLE_HEADSET */
				|| type == 27 /* TYPE_BLE_SPEAKER */
				|| type == 30 /* TYPE_BLE_BROADCAST */;
	}

	/** Called from SettingsStorage whenever preferences are (re)loaded. */
	public static void configure(int ms, boolean force) {
		configure(ms, force, clampMs(ms) != DEFAULT_BLUETOOTH_MS);
	}

	/** Configures latency compensation with an explicit manual Bluetooth override flag. */
	public static void configure(int ms, boolean force, boolean manualOverride) {
		configuredMs = clampMs(ms);
		forceAllOutputs = force;
		manualBluetoothOverride = manualOverride;
	}

	public static int getConfiguredMs() {
		return configuredMs;
	}

	public static boolean isForced() {
		return forceAllOutputs;
	}

	public static boolean isManualOverride() {
		return manualBluetoothOverride;
	}

	/** Current effective delay in milliseconds (route check cached ~2 s). */
	public static int currentLatencyMs() {
		android.content.Context context = com.xperia64.timidityae.TimidityApplication.appContext();
		if (context == null) return effectiveLatencyMs(configuredMs, forceAllOutputs, isBluetoothRouted());
		return AudioLatencyMonitor.calibratedLatency(JNIHandler.getAudioLatencySnapshot(context),
				com.xperia64.timidityae.util.SettingsStorage.prefs(context));
	}

	/** Audible position for the current route. */
	public static long audiblePositionMs(long engineMs) {
		return engineMs < 0 ? engineMs : Math.max(0L, engineMs - currentLatencyMs());
	}

	/** True when the app's own AudioTrack is routed to a Bluetooth sink. */
	public static boolean isBluetoothRouted() {
		long now = SystemClock.elapsedRealtime();
		if (routeChecked && now - lastRouteCheckMs >= 0L && now - lastRouteCheckMs < ROUTE_CHECK_INTERVAL_MS) {
			return bluetoothRouted;
		}
		boolean bt = false;
		try {
			AudioTrack track = JNIHandler.mAudioTrack;
			if (track != null) {
				AudioDeviceInfo device = track.getRoutedDevice();
				bt = device != null && isBluetoothType(device.getType());
			}
		} catch (Throwable ignored) {
			// A released or not-yet-initialised track is simply not Bluetooth.
		}
		bluetoothRouted = bt;
		lastRouteCheckMs = now;
		routeChecked = true;
		return bt;
	}

	/** Test/engine hook: forget the cached route so the next query re-reads it. */
	public static void invalidateRouteCache() {
		routeChecked = false;
		lastRouteCheckMs = 0L;
	}
}
