/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.synth;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioTimestamp;
import android.media.AudioTrack;

import java.lang.reflect.Method;

/**
 * Live audio output route classifier and downstream latency estimator.
 *
 * <p>Combines {@link AudioTrack#getRoutedDevice()}, {@link AudioTrack#getTimestamp(AudioTimestamp)},
 * and reflected {@code AudioTrack.getLatency()} (with ring-buffer subtraction so
 * {@code getPlaybackHeadPosition()} is never double-counted) to produce a smoothed
 * downstream latency estimate per route kind.</p>
 */
public final class AudioLatencyMonitor {
	public static final String PREF_OFFSET_BT_MS = "piano_roll_offset_bt_ms";
	public static final String PREF_OFFSET_LOCAL_MS = "piano_roll_offset_local_ms";

	public static int calibratedLatency(Snapshot snap, android.content.SharedPreferences prefs) {
		if (snap == null) return 0;
		int trim = prefs != null ? prefs.getInt(snap.isBluetooth ? PREF_OFFSET_BT_MS : PREF_OFFSET_LOCAL_MS, 0) : 0;
		return calibratedLatency(snap, trim);
	}

	public static int calibratedLatency(Snapshot snap, int offsetMs) {
		if (snap == null) return 0;
		int trim = clamp(offsetMs, -300, 300);
		if (OutputLatency.isForced() || (snap.isBluetooth && OutputLatency.getConfiguredMs() != OutputLatency.DEFAULT_BLUETOOTH_MS)) {
			return clamp(OutputLatency.getConfiguredMs() + trim, -200, 1000);
		}
		return computeEffectiveLatencyMs(snap.routeKind, snap.measuredDownstreamMs, trim);
	}

	public enum RouteKind {
		STANDARD,
		BLUETOOTH_A2DP,
		BLUETOOTH_LE,
		BLUETOOTH_SCO,
		HEARING_AID
	}

	public static final class Snapshot {
		public final RouteKind routeKind;
		public final boolean isBluetooth;
		public final String deviceName;
		public final int autoBaseLatencyMs;
		public final int measuredDownstreamMs;

		public Snapshot(RouteKind routeKind, boolean isBluetooth, String deviceName,
						int autoBaseLatencyMs, int measuredDownstreamMs) {
			this.routeKind = routeKind != null ? routeKind : RouteKind.STANDARD;
			this.isBluetooth = isBluetooth;
			this.deviceName = deviceName != null ? deviceName : "";
			this.autoBaseLatencyMs = autoBaseLatencyMs;
			this.measuredDownstreamMs = measuredDownstreamMs;
		}
	}

	private static final int MAX_VALID_LAG_MS = 1200;
	private static final int MAX_DOWNSTREAM_MS = 800;
	private static final double SMOOTHING_TIME_MS = 400.0;
	private static long lastSampleTimeMs;

	private static final int TYPE_BLE_HEADSET = 26;
	private static final int TYPE_BLE_SPEAKER = 27;
	private static final int TYPE_BLE_BROADCAST = 30;

	private static volatile boolean getLatencyResolved = false;
	private static volatile Method getLatencyMethod = null;

	private static final Object emaLock = new Object();
	private static RouteKind lastRouteKind = null;
	private static int lastDeviceId = -1;
	private static String lastDeviceName = "";
	private static double emaDownstreamMs = 0.0;
	private static boolean hasEmaSample = false;

	private AudioLatencyMonitor() {
	}

	/** Classifies an {@link AudioDeviceInfo} device type into a {@link RouteKind}. */
	public static RouteKind classifyDeviceType(int deviceType) {
		switch (deviceType) {
			case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
				return RouteKind.BLUETOOTH_A2DP;
			case TYPE_BLE_HEADSET:
			case TYPE_BLE_SPEAKER:
			case TYPE_BLE_BROADCAST:
				return RouteKind.BLUETOOTH_LE;
			case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
				return RouteKind.BLUETOOTH_SCO;
			case AudioDeviceInfo.TYPE_HEARING_AID:
				return RouteKind.HEARING_AID;
			default:
				return RouteKind.STANDARD;
		}
	}

	/** True for Bluetooth and hearing-aid routes that carry significant sink buffering. */
	public static boolean isBluetoothRoute(RouteKind kind) {
		return kind != null && kind != RouteKind.STANDARD;
	}

	/** Default baseline downstream latency in milliseconds for a given route. */
	public static int defaultLatencyMsForRoute(RouteKind kind) {
		if (kind == null) return 30;
		switch (kind) {
			case BLUETOOTH_A2DP:
				return 200;
			case BLUETOOTH_LE:
				return 75;
			case BLUETOOTH_SCO:
				return 160;
			case HEARING_AID:
				return 140;
			case STANDARD:
			default:
				return 30;
		}
	}

	/**
	 * Estimates downstream HAL/sink latency excluding the AudioTrack ring buffer.
	 *
	 * <p>Android's {@code AudioTrack.getLatency()} already includes the AudioTrack
	 * ring buffer ({@code trackBufferFrames * 1000 / sampleRate}). Subtracting
	 * {@code trackBufferMs} prevents double-counting frames not yet consumed by
	 * {@code getPlaybackHeadPosition()}.</p>
	 */
	public static int computeDownstreamLatencyMs(int trackGetLatencyMs, int trackBufferFrames,
												 int sampleRate, int timestampLagMs) {
		int trackBufferMs = (trackBufferFrames > 0 && sampleRate > 0)
				? (int) Math.round(trackBufferFrames * 1000.0 / sampleRate)
				: 0;
		int halFromGetLatency = (trackGetLatencyMs > 0) ? (trackGetLatencyMs - trackBufferMs) : 0;
		boolean validHal = halFromGetLatency > 0 && halFromGetLatency <= MAX_DOWNSTREAM_MS;
		boolean validTs = timestampLagMs > 0 && timestampLagMs <= MAX_DOWNSTREAM_MS;

		int combined;
		if (validTs && validHal) {
			// Prefer timestampLagMs, or take max when BT HAL reports larger sink delay via getLatency().
			combined = Math.max(timestampLagMs, halFromGetLatency);
		} else if (validTs) {
			combined = timestampLagMs;
		} else if (validHal) {
			combined = halFromGetLatency;
		} else {
			combined = 0;
		}
		return clamp(combined, 0, MAX_DOWNSTREAM_MS);
	}

	/** Combines route baseline/measured downstream delay with the user trim offset. */
	public static int computeEffectiveLatencyMs(RouteKind kind, int measuredDownstreamMs, int userOffsetMs) {
		RouteKind safeKind = kind != null ? kind : RouteKind.STANDARD;
		int base;
		switch (safeKind) {
			case BLUETOOTH_A2DP:
				base = Math.max(200, measuredDownstreamMs > 0 ? Math.min(measuredDownstreamMs, 800) : 200);
				break;
			case BLUETOOTH_LE:
				base = Math.max(75, measuredDownstreamMs > 0 ? Math.min(measuredDownstreamMs, 500) : 75);
				break;
			case BLUETOOTH_SCO:
				base = Math.max(160, measuredDownstreamMs > 0 ? Math.min(measuredDownstreamMs, 600) : 160);
				break;
			case HEARING_AID:
				base = Math.max(140, measuredDownstreamMs > 0 ? Math.min(measuredDownstreamMs, 600) : 140);
				break;
			case STANDARD:
			default:
				base = (measuredDownstreamMs > 0) ? clamp(measuredDownstreamMs, 10, 140) : 30;
				break;
		}
		return clamp(base + userOffsetMs, -200, 1000);
	}

	/** Samples the active route and smoothed downstream latency from {@code track} and {@code ctx}. */
	public static Snapshot sample(AudioTrack track, Context ctx) {
		RouteKind routeKind = RouteKind.STANDARD;
		String deviceName = "";
		int deviceId = -1;
		boolean routeResolved = false;

		if (track != null) {
			try {
				AudioDeviceInfo routed = track.getRoutedDevice();
				if (routed != null) {
					routeKind = classifyDeviceType(routed.getType());
					deviceId = routed.getId();
					CharSequence prod = routed.getProductName();
					deviceName = prod != null ? prod.toString() : "";
					routeResolved = true;
				}
			} catch (Throwable ignored) {
			}
		}

		if (!routeResolved && ctx != null) {
			try {
				AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
				if (am != null) {
					AudioDeviceInfo[] outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
					AudioDeviceInfo btMatch = null;
					AudioDeviceInfo fallbackMatch = null;
					boolean scoOn = false;
					boolean a2dpOn = false;
					try {
						scoOn = am.isBluetoothScoOn();
						a2dpOn = am.isBluetoothA2dpOn();
					} catch (Throwable ignored) {
					}
					if (outputs != null) {
						for (AudioDeviceInfo dev : outputs) {
							if (dev == null) continue;
							RouteKind k = classifyDeviceType(dev.getType());
							if (scoOn && k == RouteKind.BLUETOOTH_SCO) {
								btMatch = dev;
								break;
							}
							if (a2dpOn && k == RouteKind.BLUETOOTH_A2DP) {
								btMatch = dev;
								break;
							}
							if ((k == RouteKind.BLUETOOTH_LE || k == RouteKind.HEARING_AID) && btMatch == null) {
								btMatch = dev;
							}
							if (fallbackMatch == null && k == RouteKind.STANDARD) {
								fallbackMatch = dev;
							}
						}
					}
					if (btMatch != null) {
						routeKind = classifyDeviceType(btMatch.getType());
						deviceId = btMatch.getId();
						CharSequence prod = btMatch.getProductName();
						deviceName = prod != null ? prod.toString() : "";
					} else if (scoOn) {
						routeKind = RouteKind.BLUETOOTH_SCO;
					} else if (a2dpOn) {
						routeKind = RouteKind.BLUETOOTH_A2DP;
					} else if (fallbackMatch != null) {
						routeKind = classifyDeviceType(fallbackMatch.getType());
						deviceId = fallbackMatch.getId();
						CharSequence prod = fallbackMatch.getProductName();
						deviceName = prod != null ? prod.toString() : "";
					}
				}
			} catch (Throwable ignored) {
			}
		}

		int sampleDownstreamMs = 0;
		boolean trackPlaying = false;
		if (track != null) {
			try {
				if (track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
					trackPlaying = true;
					int sampleRate = track.getSampleRate();
					int bufferFrames = track.getBufferSizeInFrames();
					int timestampLagMs = measureTimestampLagMs(track, sampleRate);
					int trackGetLatencyMs = queryTrackGetLatencyMs(track);
					sampleDownstreamMs = computeDownstreamLatencyMs(
							trackGetLatencyMs, bufferFrames, sampleRate, timestampLagMs);
				}
			} catch (Throwable ignored) {
			}
		}

		int smoothedDownstreamMs = trackPlaying
				? smoothDownstream(routeKind, deviceId, deviceName, sampleDownstreamMs)
				: (track == null ? 0 : smoothDownstream(routeKind, deviceId, deviceName, 0));
		int autoBaseLatencyMs = computeEffectiveLatencyMs(routeKind, smoothedDownstreamMs, 0);
		return new Snapshot(routeKind, isBluetoothRoute(routeKind), deviceName,
				autoBaseLatencyMs, smoothedDownstreamMs);
	}

	private static int measureTimestampLagMs(AudioTrack track, int sampleRate) {
		if (sampleRate <= 0) return 0;
		try {
			AudioTimestamp ts = new AudioTimestamp();
			if (!track.getTimestamp(ts) || ts.framePosition <= 0 || ts.nanoTime <= 0) {
				return 0;
			}
			long nowNs = System.nanoTime();
			long headFrames = track.getPlaybackHeadPosition() & 0xFFFFFFFFL;
			long ageNs = nowNs - ts.nanoTime;
			if (ageNs < -50_000_000L || ageNs > 2_000_000_000L) {
				return 0;
			}
			long deltaFrames = (headFrames - (ts.framePosition & 0xFFFFFFFFL)) & 0xFFFFFFFFL;
			if (deltaFrames > 0x7FFFFFFFL) {
				deltaFrames -= 0x100000000L;
			}
			double lagFrames = deltaFrames - (ageNs * (double) sampleRate) / 1_000_000_000.0;
			long lag = Math.round(lagFrames * 1000.0 / sampleRate);
			if (lag < 0 || lag > MAX_VALID_LAG_MS) {
				return 0;
			}
			return (int) lag;
		} catch (Throwable ignored) {
			return 0;
		}
	}

	private static int queryTrackGetLatencyMs(AudioTrack track) {
		if (!getLatencyResolved) {
			try {
				Method m = AudioTrack.class.getMethod("getLatency");
				m.setAccessible(true);
				getLatencyMethod = m;
			} catch (Throwable ignored) {
				getLatencyMethod = null;
			} finally {
				getLatencyResolved = true;
			}
		}
		Method m = getLatencyMethod;
		if (m == null) return 0;
		try {
			Object res = m.invoke(track);
			if (res instanceof Integer) {
				return (Integer) res;
			}
		} catch (Throwable ignored) {
		}
		return 0;
	}

	// Sampling cadence depends on which visualizer is visible. Use elapsed time
	// so one second on FFT and one second on the piano converge at the same rate.
	static double smoothMeasurement(double previous, int sample, long elapsedMs) {
		return previous + (sample - previous) * -Math.expm1(-Math.max(0L, elapsedMs) / SMOOTHING_TIME_MS);
	}

	private static int smoothDownstream(RouteKind routeKind, int deviceId, String deviceName, int sampleDownstreamMs) {
		String safeName = deviceName != null ? deviceName : "";
		synchronized (emaLock) {
			if (routeKind != lastRouteKind || deviceId != lastDeviceId || !safeName.equals(lastDeviceName)) {
				lastRouteKind = routeKind;
				lastDeviceId = deviceId;
				lastDeviceName = safeName;
				emaDownstreamMs = 0.0;
				hasEmaSample = false;
			}
			if (sampleDownstreamMs > 0) {
				long now = android.os.SystemClock.elapsedRealtime();
				if (!hasEmaSample) {
					emaDownstreamMs = sampleDownstreamMs;
					hasEmaSample = true;
				} else {
					emaDownstreamMs = smoothMeasurement(emaDownstreamMs, sampleDownstreamMs, now - lastSampleTimeMs);
				}
				lastSampleTimeMs = now;
			}
			return hasEmaSample ? (int) Math.round(emaDownstreamMs) : 0;
		}
	}

	public static void resetSmoothing() {
		synchronized (emaLock) {
			lastRouteKind = null;
			lastDeviceId = -1;
			lastDeviceName = "";
			emaDownstreamMs = 0.0;
			hasEmaSample = false;
			lastSampleTimeMs = 0L;
		}
	}

	private static int clamp(int value, int min, int max) {
		return Math.max(min, Math.min(max, value));
	}
}
