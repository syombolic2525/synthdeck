/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.synth;

import android.content.Context;
import android.content.SharedPreferences;

import com.xperia64.timidityae.util.SettingsStorage;

import java.util.Arrays;

/**
 * Real-time 7-band floating-point graphic equalizer with presets for live playback.
 *
 * <p>Runs directly on the unified 32-bit float PCM stream before {@code AudioTrack.write},
 * so TiMidity++, FluidSynth, SoX, and the live FFT visualizer all share identical,
 * zero-latency EQ behavior independent of device/vendor AudioEffect quirks.</p>
 *
 * <p>All DSP and preset math is pure Java so it is directly verified by JVM unit tests.</p>
 */
public final class PlaybackEqualizer {
	public static final int BAND_COUNT = 7;
	public static final int MIN_GAIN_TENTHS = -120; // -12.0 dB
	public static final int MAX_GAIN_TENTHS = 120;  // +12.0 dB
	public static final int STEP_TENTHS = 5;        // 0.5 dB

	public static final double[] BAND_FREQS_HZ = {
			63.0, 160.0, 400.0, 1000.0, 2500.0, 6300.0, 16000.0
	};
	public static final String[] BAND_LABELS = {
			"63 Hz", "160 Hz", "400 Hz", "1 kHz", "2.5 kHz", "6.3 kHz", "16 kHz"
	};

	public static final String PRESET_FLAT = "flat";
	public static final String PRESET_TIGHT_BASS = "tight_bass";
	public static final String PRESET_SC88_WARM = "sc88_warm";
	public static final String PRESET_CLEAR = "clear";
	public static final String PRESET_BASS_BOOST = "bass_boost";
	public static final String PRESET_ROCK = "rock";
	public static final String PRESET_CLASSICAL = "classical";
	public static final String PRESET_LATE_NIGHT = "late_night";
	public static final String PRESET_CUSTOM = "custom";

	public static final class Preset {
		public final String id;
		public final int[] gainsTenths;

		Preset(String id, int... gainsTenths) {
			this.id = id;
			this.gainsTenths = gainsTenths;
		}
	}

	public static final Preset[] BUILTIN_PRESETS = {
			new Preset(PRESET_FLAT,        0,   0,   0,   0,   0,   0,   0),
			new Preset(PRESET_TIGHT_BASS,-35, -25,  -5,   0,   5,  10,   5),
			new Preset(PRESET_SC88_WARM, -20, -10,   5,  10,   5,  -5, -15),
			new Preset(PRESET_CLEAR,     -10,  -5, -10,   5,  20,  25,  20),
			new Preset(PRESET_BASS_BOOST, 40,  25,   0,   0,   5,  10,  10),
			new Preset(PRESET_ROCK,       30,  15, -10,   5,  20,  25,  15),
			new Preset(PRESET_CLASSICAL,   0,   0,   0,   0,   5,  15,  25),
			new Preset(PRESET_LATE_NIGHT,-30, -15,   5,  10, -10, -25, -35),
	};

	private static final String KEY_ENABLED = "playbackEqEnabled";
	private static final String KEY_PRESET = "playbackEqPreset";
	private static final String KEY_BANDS = "playbackEqBands";

	private static final double SHELF_SLOPE = 0.85;
	private static final double PEAKING_Q = 1.1;

	/** Immutable biquad filter coefficients for one band. */
	static final class BiquadCoeff {
		final boolean active;
		final double b0, b1, b2, a1, a2;

		static final BiquadCoeff BYPASS = new BiquadCoeff(false, 1.0, 0.0, 0.0, 0.0, 0.0);

		BiquadCoeff(boolean active, double b0, double b1, double b2, double a1, double a2) {
			this.active = active;
			this.b0 = b0;
			this.b1 = b1;
			this.b2 = b2;
			this.a1 = a1;
			this.a2 = a2;
		}
	}

	/** Immutable DSP configuration snapshot read lock-free by the audio thread. */
	static final class Config {
		final boolean enabled;
		final String presetId;
		final int[] gainsTenths;
		final boolean anyActive;
		final boolean hasPositiveGain;

		Config(boolean enabled, String presetId, int[] gainsTenths) {
			this.enabled = enabled;
			this.presetId = presetId;
			this.gainsTenths = gainsTenths;
			boolean active = false;
			boolean boost = false;
			if (enabled) {
				for (int g : gainsTenths) {
					if (g != 0) active = true;
					if (g > 0) boost = true;
				}
			}
			this.anyActive = active;
			this.hasPositiveGain = boost;
		}
	}

	/** Stateful audio-thread processor (one instance per global playback pipeline or unit test). */
	public static final class Processor {
		private volatile Config config = new Config(false, PRESET_FLAT, new int[BAND_COUNT]);
		private volatile boolean resetPending = false;

		// Owned exclusively by the audio processing thread.
		private Config cachedConfig = null;
		private int cachedRate = 0;
		private int cachedChannels = 0;
		private final BiquadCoeff[] coeffs = new BiquadCoeff[BAND_COUNT];
		private final double[] z1L = new double[BAND_COUNT];
		private final double[] z2L = new double[BAND_COUNT];
		private final double[] z1R = new double[BAND_COUNT];
		private final double[] z2R = new double[BAND_COUNT];

		public Processor() {
			Arrays.fill(coeffs, BiquadCoeff.BYPASS);
		}

		public void configure(boolean enabled, String presetId, int[] gainsTenths) {
			int[] copy = sanitizeBands(gainsTenths);
			String resolvedPreset = presetId == null ? matchPresetId(copy) : presetId;
			Config next = new Config(enabled, resolvedPreset, copy);
			if (!next.anyActive) {
				resetPending = true;
			}
			config = next;
			if (!next.anyActive) {
				resetPending = true;
			}
		}

		public boolean isEnabled() {
			return config.enabled;
		}

		public boolean isAudiblyActive() {
			return config.anyActive;
		}

		public String getPresetId() {
			return config.presetId;
		}

		public int[] getGainsTenths() {
			return config.gainsTenths.clone();
		}

		public void resetState() {
			resetPending = true;
		}

		/**
		 * Applies the 7-band EQ to {@code src[srcOff .. srcOff + len)} and writes into
		 * {@code dst[dstOff .. dstOff + len)}. Returns {@code false} when bypassed (zero-copy).
		 */
		public boolean process(float[] src, int srcOff, float[] dst, int dstOff, int len,
				int channels, int sampleRate) {
			Config cfg = config;
			if (!cfg.anyActive || len <= 0 || src == null || dst == null) {
				if (resetPending) clearStates();
				return false;
			}
			int sr = sampleRate > 8000 ? sampleRate : 48000;
			int ch = channels == 1 ? 1 : 2;
			if (resetPending || ch != cachedChannels) {
				clearStates();
				cachedChannels = ch;
			}
			if (cfg != cachedConfig || sr != cachedRate) {
				rebuildCoeffs(cfg.gainsTenths, sr);
				cachedConfig = cfg;
				cachedRate = sr;
			}
			int frames = len / ch;
			if (ch == 2) {
				for (int f = 0; f < frames; f++) {
					double inL = src[srcOff + f * 2];
					double inR = src[srcOff + f * 2 + 1];
					double l = Double.isFinite(inL) ? inL : 0.0;
					double r = Double.isFinite(inR) ? inR : 0.0;
					for (int b = 0; b < BAND_COUNT; b++) {
						BiquadCoeff c = coeffs[b];
						if (!c.active) continue;
						double yl = c.b0 * l + z1L[b];
						z1L[b] = c.b1 * l - c.a1 * yl + z2L[b];
						z2L[b] = c.b2 * l - c.a2 * yl;
						l = yl;

						double yr = c.b0 * r + z1R[b];
						z1R[b] = c.b1 * r - c.a1 * yr + z2R[b];
						z2R[b] = c.b2 * r - c.a2 * yr;
						r = yr;
					}
					dst[dstOff + f * 2] = softLimit(l);
					dst[dstOff + f * 2 + 1] = softLimit(r);
				}
			} else {
				for (int f = 0; f < frames; f++) {
					double inX = src[srcOff + f];
					double x = Double.isFinite(inX) ? inX : 0.0;
					for (int b = 0; b < BAND_COUNT; b++) {
						BiquadCoeff c = coeffs[b];
						if (!c.active) continue;
						double y = c.b0 * x + z1L[b];
						z1L[b] = c.b1 * x - c.a1 * y + z2L[b];
						z2L[b] = c.b2 * x - c.a2 * y;
						x = y;
					}
					dst[dstOff + f] = softLimit(x);
				}
			}
			flushDenormals();
			return true;
		}

		private void clearStates() {
			resetPending = false;
			Arrays.fill(z1L, 0.0);
			Arrays.fill(z2L, 0.0);
			Arrays.fill(z1R, 0.0);
			Arrays.fill(z2R, 0.0);
		}

		private void flushDenormals() {
			for (int b = 0; b < BAND_COUNT; b++) {
				if (!Double.isFinite(z1L[b]) || Math.abs(z1L[b]) < 1e-18) z1L[b] = 0.0;
				if (!Double.isFinite(z2L[b]) || Math.abs(z2L[b]) < 1e-18) z2L[b] = 0.0;
				if (!Double.isFinite(z1R[b]) || Math.abs(z1R[b]) < 1e-18) z1R[b] = 0.0;
				if (!Double.isFinite(z2R[b]) || Math.abs(z2R[b]) < 1e-18) z2R[b] = 0.0;
			}
		}

		private void rebuildCoeffs(int[] gainsTenths, int sampleRate) {
			for (int b = 0; b < BAND_COUNT; b++) {
				boolean wasActive = coeffs[b] != null && coeffs[b].active;
				double gainDb = gainsTenths[b] / 10.0;
				if (Math.abs(gainDb) < 0.05) {
					coeffs[b] = BiquadCoeff.BYPASS;
				} else if (b == 0) {
					// Place shelf transition slightly above 63 Hz so 63 Hz receives near-full gain
					// and blends seamlessly into the 160 Hz peaking band.
					coeffs[b] = designLowShelf(85.0, gainDb, sampleRate);
				} else if (b == BAND_COUNT - 1) {
					// Place high-shelf transition slightly below 16 kHz so 16 kHz receives near-full gain.
					coeffs[b] = designHighShelf(12000.0, gainDb, sampleRate);
				} else {
					coeffs[b] = designPeaking(BAND_FREQS_HZ[b], gainDb, PEAKING_Q, sampleRate);
				}
				if (wasActive != coeffs[b].active) {
					z1L[b] = 0.0;
					z2L[b] = 0.0;
					z1R[b] = 0.0;
					z2R[b] = 0.0;
				}
			}
		}
	}

	private static final Processor GLOBAL = new Processor();

	private PlaybackEqualizer() {
	}

	public static Processor global() {
		return GLOBAL;
	}

	public static boolean isEnabled() {
		return GLOBAL.isEnabled();
	}

	public static String getPresetId() {
		return GLOBAL.getPresetId();
	}

	public static int[] getGainsTenths() {
		return GLOBAL.getGainsTenths();
	}

	public static void resetState() {
		GLOBAL.resetState();
	}

	/** Loads persisted EQ state from SharedPreferences into the global live processor. */
	public static void restore(Context context) {
		if (context == null) return;
		SharedPreferences p = SettingsStorage.prefs(context);
		boolean enabled = p.getBoolean(KEY_ENABLED, false);
		int[] bands = decodeBands(p.getString(KEY_BANDS, null));
		String preset = p.getString(KEY_PRESET, null);
		if (preset == null || (!PRESET_CUSTOM.equals(preset) && presetById(preset) == null)) {
			preset = matchPresetId(bands);
		}
		GLOBAL.configure(enabled, preset, bands);
	}

	/** Applies and persists EQ state immediately (lock-free audio thread update). */
	public static void applyAndSave(Context context, boolean enabled, String presetId, int[] gainsTenths) {
		int[] sanitized = sanitizeBands(gainsTenths);
		String resolved = presetId == null ? matchPresetId(sanitized) : presetId;
		GLOBAL.configure(enabled, resolved, sanitized);
		if (context != null) {
			SettingsStorage.prefs(context).edit()
					.putBoolean(KEY_ENABLED, enabled)
					.putString(KEY_PRESET, resolved)
					.putString(KEY_BANDS, encodeBands(sanitized))
					.apply();
		}
	}

	public static Preset presetById(String id) {
		if (id == null) return null;
		for (Preset p : BUILTIN_PRESETS) {
			if (p.id.equals(id)) return p;
		}
		return null;
	}

	public static String matchPresetId(int[] gainsTenths) {
		int[] sanitized = sanitizeBands(gainsTenths);
		for (Preset p : BUILTIN_PRESETS) {
			if (Arrays.equals(p.gainsTenths, sanitized)) return p.id;
		}
		return PRESET_CUSTOM;
	}

	public static int clampGainTenths(int tenths) {
		return Math.max(MIN_GAIN_TENTHS, Math.min(MAX_GAIN_TENTHS, tenths));
	}

	public static int[] sanitizeBands(int[] gainsTenths) {
		int[] out = new int[BAND_COUNT];
		if (gainsTenths == null) return out;
		int n = Math.min(BAND_COUNT, gainsTenths.length);
		for (int i = 0; i < n; i++) {
			out[i] = clampGainTenths(gainsTenths[i]);
		}
		return out;
	}

	public static String encodeBands(int[] gainsTenths) {
		int[] s = sanitizeBands(gainsTenths);
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < BAND_COUNT; i++) {
			if (i > 0) sb.append(',');
			sb.append(s[i]);
		}
		return sb.toString();
	}

	public static int[] decodeBands(String raw) {
		int[] out = new int[BAND_COUNT];
		if (raw == null || raw.trim().isEmpty()) return out;
		String[] parts = raw.split(",");
		int n = Math.min(BAND_COUNT, parts.length);
		for (int i = 0; i < n; i++) {
			try {
				out[i] = clampGainTenths(Integer.parseInt(parts[i].trim()));
			} catch (NumberFormatException ignored) {
				out[i] = 0;
			}
		}
		return out;
	}

	static float softLimit(double x) {
		if (!Double.isFinite(x)) return 0f;
		double ax = Math.abs(x);
		if (ax <= 0.95) return (float) x;
		double limited = 0.95 + 0.05 * Math.tanh((ax - 0.95) / 0.05);
		return (float) (x < 0.0 ? -limited : limited);
	}

	static BiquadCoeff designPeaking(double freqHz, double gainDb, double q, int sampleRate) {
		double f0 = Math.min(freqHz, sampleRate * 0.45);
		double a = Math.pow(10.0, gainDb / 40.0);
		double w0 = 2.0 * Math.PI * f0 / sampleRate;
		double cosw = Math.cos(w0);
		double sinw = Math.sin(w0);
		double alpha = sinw / (2.0 * q);

		double b0 = 1.0 + alpha * a;
		double b1 = -2.0 * cosw;
		double b2 = 1.0 - alpha * a;
		double a0 = 1.0 + alpha / a;
		double a1 = -2.0 * cosw;
		double a2 = 1.0 - alpha / a;
		return new BiquadCoeff(true, b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0);
	}

	static BiquadCoeff designLowShelf(double freqHz, double gainDb, int sampleRate) {
		double f0 = Math.min(freqHz, sampleRate * 0.45);
		double a = Math.pow(10.0, gainDb / 40.0);
		double w0 = 2.0 * Math.PI * f0 / sampleRate;
		double cosw = Math.cos(w0);
		double sinw = Math.sin(w0);
		double alpha = (sinw / 2.0) * Math.sqrt((a + 1.0 / a) * (1.0 / SHELF_SLOPE - 1.0) + 2.0);
		double twoSqrtAAlpha = 2.0 * Math.sqrt(a) * alpha;

		double b0 = a * ((a + 1.0) - (a - 1.0) * cosw + twoSqrtAAlpha);
		double b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosw);
		double b2 = a * ((a + 1.0) - (a - 1.0) * cosw - twoSqrtAAlpha);
		double a0 = (a + 1.0) + (a - 1.0) * cosw + twoSqrtAAlpha;
		double a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosw);
		double a2 = (a + 1.0) + (a - 1.0) * cosw - twoSqrtAAlpha;
		return new BiquadCoeff(true, b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0);
	}

	static BiquadCoeff designHighShelf(double freqHz, double gainDb, int sampleRate) {
		double f0 = Math.min(freqHz, sampleRate * 0.45);
		double a = Math.pow(10.0, gainDb / 40.0);
		double w0 = 2.0 * Math.PI * f0 / sampleRate;
		double cosw = Math.cos(w0);
		double sinw = Math.sin(w0);
		double alpha = (sinw / 2.0) * Math.sqrt((a + 1.0 / a) * (1.0 / SHELF_SLOPE - 1.0) + 2.0);
		double twoSqrtAAlpha = 2.0 * Math.sqrt(a) * alpha;

		double b0 = a * ((a + 1.0) + (a - 1.0) * cosw + twoSqrtAAlpha);
		double b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosw);
		double b2 = a * ((a + 1.0) + (a - 1.0) * cosw - twoSqrtAAlpha);
		double a0 = (a + 1.0) - (a - 1.0) * cosw + twoSqrtAAlpha;
		double a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosw);
		double a2 = (a + 1.0) - (a - 1.0) * cosw - twoSqrtAAlpha;
		return new BiquadCoeff(true, b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0);
	}
}
