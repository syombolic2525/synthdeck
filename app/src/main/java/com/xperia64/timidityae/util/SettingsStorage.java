/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.ProgressDialog;
import android.app.UiModeManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.SharedPreferences.Editor;
import android.content.res.AssetManager;
import android.content.res.Configuration;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.AsyncTask;
import android.os.Build;
import android.os.Environment;
import android.os.Looper;
import androidx.preference.PreferenceManager;
import android.util.SparseIntArray;
import android.util.Log;
import android.widget.Toast;

import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.TimidityActivity;

import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Locale;

@SuppressLint("CommitPrefEdits")
public class SettingsStorage {
	// ---------SETTINGS STORAGE----------
	private static SharedPreferences prefs; // The preferences used by this class
	private static final String TAG = "TiMidityAE";
	/**
	 * Parses an integer preference defensively. The old code called
	 * Integer.parseInt() straight on the stored string, so one corrupt or
	 * empty value made every subsequent start crash in reloadSettings()
	 * before the UI could open the settings screen to fix it (audit C4).
	 */
	/**
	 * Reads an int preference whether it was stored as a String (list
	 * preferences) or as an Integer (seek bar preferences).
	 */
	private static int parseAnyIntPref(String key, int fallback) {
		if (prefs == null) return fallback;
		Object raw = prefs.getAll().get(key);
		if (raw instanceof Number) return ((Number) raw).intValue();
		if (raw instanceof String) {
			try {
				return Integer.parseInt(((String) raw).trim());
			} catch (NumberFormatException ignored) {}
		}
		return fallback;
	}

	private static int parseIntPref(String key, int fallback) {
		if (prefs == null) return fallback;
		String raw = null;
		try {
			raw = prefs.getString(key, null);
		} catch (ClassCastException e) {
			Log.w(TAG, "Preference " + key + " is not a string, resetting");
			prefs.edit().remove(key).apply();
			return fallback;
		}
		if (raw == null) return fallback;
		try {
			return Integer.parseInt(raw.trim());
		} catch (NumberFormatException e) {
			Log.w(TAG, "Invalid integer preference " + key + "='" + raw + "', resetting to " + fallback);
			prefs.edit().remove(key).apply();
			return fallback;
		}
	}

	private static boolean getBoolPref(String key, boolean fallback) {
		if (prefs == null) return fallback;
		try {
			return prefs.getBoolean(key, fallback);
		} catch (ClassCastException e) {
			Log.w(TAG, "Preference " + key + " is not a boolean, resetting");
			prefs.edit().remove(key).apply();
			return fallback;
		}
	}

	private static float getFloatPref(String key, float fallback) {
		if (prefs == null) return fallback;
		try {
			return prefs.getFloat(key, fallback);
		} catch (ClassCastException e) {
			Log.w(TAG, "Preference " + key + " is not a float, resetting");
			prefs.edit().remove(key).apply();
			return fallback;
		}
	}

	private static int getIntPref(String key, int fallback) {
		if (prefs == null) return fallback;
		try {
			return prefs.getInt(key, fallback);
		} catch (ClassCastException e) {
			Log.w(TAG, "Preference " + key + " is not an int, resetting");
			prefs.edit().remove(key).apply();
			return fallback;
		}
	}

	private static String getStringPref(String key, String fallback) {
		if (prefs == null) return fallback;
		try {
			String v = prefs.getString(key, fallback);
			return v != null ? v : fallback;
		} catch (ClassCastException e) {
			Log.w(TAG, "Preference " + key + " is not a string, resetting");
			prefs.edit().remove(key).apply();
			return fallback;
		}
	}
	/** Default data folder: app-specific external storage, writable without any permission. */
	private static File cachedDefaultDataRoot;
	public static File getDefaultDataRoot(Context c) {
		// Called from reloadSettings() on the UI thread; getExternalFilesDir()
		// stats the volume every time, so the answer is cached for the process.
		if (cachedDefaultDataRoot != null) return cachedDefaultDataRoot;
		File base = null;
		if (c != null) {
			base = c.getExternalFilesDir(null);
			if (base == null) base = c.getFilesDir();
		}
		if (base == null) base = new File("/data/local/tmp");
		File root = new File(base, "TimidityAE");
		if (c != null) cachedDefaultDataRoot = root;
		return root;
	}
	public static boolean firstRun;

	/**
	 * Number of app-specific external volumes, cached for the process. The
	 * probe behind getExternalFilesDirs() stats every mounted volume, so it
	 * runs on the startup worker (see TimidityApplication.prewarm()) and the
	 * activity only reads the cached value.
	 */
	private static volatile int externalVolumeCount = 0;
	public static int getExternalVolumeCount(Context c) {
		if (externalVolumeCount > 0) return externalVolumeCount;
		return probeExternalVolumeCount(c);
	}
	public static int probeExternalVolumeCount(Context c) {
		int count = 0;
		if (c != null) {
			try {
				for (File f : c.getExternalFilesDirs(null)) {
					if (f != null) count++;
				}
			} catch (Exception ignored) {
			}
		}
		if (count > 0) externalVolumeCount = count;
		return count;
	}
	public static int theme; // 0 = Follow system, 1 = Light, 2 = Dark
	public static int defaultPlayerView = PlayerViewPolicy.DEFAULT_MODE;
	public static boolean showHiddenFiles;
	public static String homeFolder;
	public static String dataFolder;
	public static boolean manualConfig;
	public static int defaultResamp;
	public static boolean shouldExtStorageNag;
	public static int channelMode; // 0 = stereo downsampled to mono, 1 = timidity-synthesized mono, 2 = stereo
	public static int audioRate;
	public static boolean nativeMidi;
	public static int volume;
	public static int bufferSize;
	public static int verbosity;
	public static boolean keepPartialWav;
	public static boolean onlyNative;
	public static boolean showVideos;
	public static boolean useDefaultBack;
	public static boolean compressCfg = true;
	public static boolean nukedWidgets;
	public static boolean reShuffle;
	public static boolean preserveSilence = true;
	public static boolean freeInsts = true;
	public static boolean isTV;
	public static boolean enableDragNDrop = true;

	/**
	 * One process-wide settings instance. The framework re-resolves the
	 * preferences path (a disk stat) on every getDefaultSharedPreferences()
	 * call, so callers share the instance warmed on the prewarm thread.
	 */
	private static volatile SharedPreferences cachedPrefs;

	public static int getDefaultPlayerViewPref(Context c) {
		if (c == null) return defaultPlayerView;
		SharedPreferences p = prefs(c);
		String raw = "4";
		try {
			raw = p.getString(Constants.sett_default_player_view, "4");
		} catch (ClassCastException ignored) {}
		defaultPlayerView = PlayerViewPolicy.parsePreference(raw);
		return defaultPlayerView;
	}

	public static int getLastPlayerView(Context c) {
		if (c == null) return PlayerViewPolicy.DEFAULT_MODE;
		try {
			int saved = prefs(c).getInt(Constants.sett_last_player_view, PlayerViewPolicy.DEFAULT_MODE);
			return PlayerViewPolicy.normalizeMode(saved);
		} catch (ClassCastException ignored) {
			return PlayerViewPolicy.DEFAULT_MODE;
		}
	}

	public static int resolveDefaultPlayerView(Context ctx) {
		int pref = getDefaultPlayerViewPref(ctx);
		int lastSaved = getLastPlayerView(ctx);
		return PlayerViewPolicy.resolveInitialMode(pref, lastSaved);
	}

	public static void saveLastPlayerView(Context ctx, int mode) {
		if (ctx == null || !PlayerViewPolicy.isValidMode(mode)) return;
		prefs(ctx).edit().putInt(Constants.sett_last_player_view, mode).apply();
	}

	public static boolean getMeterKeyboardMode(Context c) {
		if (c == null) return false;
		try {
			return prefs(c).getBoolean(Constants.sett_meter_keyboard_mode, false);
		} catch (ClassCastException ignored) {
			return false;
		}
	}

	public static void setMeterKeyboardMode(Context c, boolean keyboard) {
		if (c == null) return;
		prefs(c).edit().putBoolean(Constants.sett_meter_keyboard_mode, keyboard).apply();
	}

	public static int getChannelGridColumns(Context c, boolean keyboardMode) {
		if (!keyboardMode) return 2;
		boolean portrait = c != null
				&& c.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
		int fallback = portrait ? 1 : 2;
		if (c == null) return fallback;
		String key = portrait ? Constants.sett_keyboard_grid_columns_portrait
				: Constants.sett_keyboard_grid_columns_landscape;
		try {
			int columns = prefs(c).getInt(key, fallback);
			return columns == 1 || columns == 2 ? columns : fallback;
		} catch (ClassCastException ignored) {
			return fallback;
		}
	}

	public static void setChannelGridColumns(Context c, boolean keyboardMode, int columns) {
		if (!keyboardMode || c == null || (columns != 1 && columns != 2)) return;
		boolean portrait = c.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
		String key = portrait ? Constants.sett_keyboard_grid_columns_portrait
				: Constants.sett_keyboard_grid_columns_landscape;
		prefs(c).edit().putInt(key, columns).apply();
	}

	public static final String PREF_EXPANDED_STAGE_MASK = "studioExpandedStageMask";
	public static final String PREF_LYRICS_FONT_SIZE_SP = "studioLyricsFontSizeSp";
	public static final int DEFAULT_LYRICS_FONT_SIZE_SP = 20;

	public static int getExpandedStageMask(Context c) {
		if (c == null) return 0;
		try {
			return prefs(c).getInt(PREF_EXPANDED_STAGE_MASK, 0);
		} catch (ClassCastException ignored) {
			return 0;
		}
	}

	public static void setExpandedStageMask(Context c, int mask) {
		if (c == null) return;
		prefs(c).edit().putInt(PREF_EXPANDED_STAGE_MASK, mask).apply();
	}

	public static int getLyricsFontSizeSp(Context c) {
		if (c == null) return DEFAULT_LYRICS_FONT_SIZE_SP;
		try {
			int sp = prefs(c).getInt(PREF_LYRICS_FONT_SIZE_SP, DEFAULT_LYRICS_FONT_SIZE_SP);
			return Math.max(14, Math.min(32, sp));
		} catch (ClassCastException ignored) {
			return DEFAULT_LYRICS_FONT_SIZE_SP;
		}
	}

	public static void setLyricsFontSizeSp(Context c, int sp) {
		if (c == null) return;
		int clamped = Math.max(14, Math.min(32, sp));
		prefs(c).edit().putInt(PREF_LYRICS_FONT_SIZE_SP, clamped).apply();
	}

	public static final String PREF_LIST_FONT_SIZE_SP = "listFontSizeSp";
	public static final int DEFAULT_LIST_FONT_SIZE_SP = 18;
	public static final String PREF_APP_FONT_SCALE = "appFontScale";
	public static final float DEFAULT_APP_FONT_SCALE = 1.0f;
	public static final String PREF_FFT_COLOR_SCHEME = "fftColorScheme";
	public static final String DEFAULT_FFT_COLOR_SCHEME = "studio";

	public static int getListFontSizeSp(Context c) {
		if (c == null) return DEFAULT_LIST_FONT_SIZE_SP;
		try {
			int sp = prefs(c).getInt(PREF_LIST_FONT_SIZE_SP, DEFAULT_LIST_FONT_SIZE_SP);
			return Math.max(12, Math.min(28, sp));
		} catch (ClassCastException ignored) {
			return DEFAULT_LIST_FONT_SIZE_SP;
		}
	}

	public static final float MAX_APP_FONT_SCALE = 1.15f;

	public static float getAppFontScale(Context c) {
		if (c == null) return DEFAULT_APP_FONT_SCALE;
		try {
			SharedPreferences p = prefs(c);
			String raw = p.getString(PREF_APP_FONT_SCALE, "1.0");
			if (raw == null || raw.isEmpty()) return DEFAULT_APP_FONT_SCALE;
			float v = Float.parseFloat(raw);
			if (!Float.isFinite(v)) return DEFAULT_APP_FONT_SCALE;
			if (v > MAX_APP_FONT_SCALE) {
				p.edit().putString(PREF_APP_FONT_SCALE, "1.15").apply();
				return MAX_APP_FONT_SCALE;
			}
			return Math.max(0.80f, v);
		} catch (Exception ignored) {
			return DEFAULT_APP_FONT_SCALE;
		}
	}

	public static Context wrapFontScaleContext(Context base) {
		if (base == null) return null;
		float scale = getAppFontScale(base);
		if (Math.abs(scale - 1.0f) <= 0.005f) return base;
		android.content.res.Configuration config =
				new android.content.res.Configuration(base.getResources().getConfiguration());
		float sysScale = config.fontScale > 0f ? config.fontScale : 1.0f;
		config.fontScale = sysScale * scale;
		return base.createConfigurationContext(config);
	}

	public static String getFftColorScheme(Context c) {
		if (c == null) return DEFAULT_FFT_COLOR_SCHEME;
		try {
			String v = prefs(c).getString(PREF_FFT_COLOR_SCHEME, DEFAULT_FFT_COLOR_SCHEME);
			return (v == null || v.isEmpty()) ? DEFAULT_FFT_COLOR_SCHEME : v;
		} catch (ClassCastException ignored) {
			return DEFAULT_FFT_COLOR_SCHEME;
		}
	}

	public static SharedPreferences prefs(Context c) {
		SharedPreferences p = cachedPrefs;
		if (p == null) {
			p = PreferenceManager.getDefaultSharedPreferences(c.getApplicationContext());
			cachedPrefs = p;
		}
		return p;
	}

	public static boolean soxEnableSpeed = false;
	public static double soxSpeedVal = -1;

	public static boolean soxEnableTempo = false;
	public static double soxTempoVal = -1;

	public static boolean soxEnablePitch = false;
	public static int soxPitchVal = 0;

	public static boolean soxEnableDelay = false;
	public static double soxDelayL = 0;
	public static double soxDelayR = 0;

	public static String soxManCmd;

	public static String soxEffStr = "";

	public static boolean unsafeSoxSwitch = false;

	// TiMidity++ DSP controls. They are rendered into the generated
	// timidity.cfg as "#extension opt --..." lines, so they take effect when
	// the engine reloads its configuration (Settings > back, or the soundfont
	// list changes).
	// Delay: 0 = off, 1 = left, 2 = right, 3 = both; delayLevel = msec.
	public static int delay = 0;
	public static int delayLevel = 12;
	// Chorus: 0 = off, 1 = normal, 2 = surround; chorusLevel = [0,127].
	public static int chorus = 1;
	public static int chorusLevel = 0;
	// Reverb: 0 = off, 1 = old, 3 = freeverb, 4 = global freeverb; level [0,127].
	public static int reverb = 3;
	public static int reverbLevel = 0;
	// 0 leaves the engine default; otherwise the maximum voice count.
	public static int polyphony = 0;

	public static boolean nativeMedia = true;
	/** Milliseconds subtracted from the visible position while a Bluetooth sink is active. */
	public static int btLatencyMs = com.xperia64.timidityae.synth.OutputLatency.DEFAULT_BLUETOOTH_MS;
	/** Manual override: compensate even when no Bluetooth route is detected. */
	public static boolean btLatencyForce = false;

	public static void ensureLoaded(Context c) {
		if (c == null) return;
		if (prefs == null || dataFolder == null || dataFolder.isEmpty()) {
			reloadSettings(c);
		}
	}

	public static void reloadSettings(Activity c, AssetManager assets) {
		reloadSettings((Context) c);
	}

	public static void reloadSettings(Context c) {
		if (c == null) return;

		prefs = prefs(c);
		firstRun = getBoolPref(Constants.sett_first_run, true);
		// Material 3 DayNight handles both sides, so the only sane default is
		// to follow the device setting.
		theme = parseIntPref(Constants.sett_theme, 0);
		defaultPlayerView = PlayerViewPolicy.parsePreference(getStringPref(Constants.sett_default_player_view, "4"));
		showHiddenFiles = getBoolPref(Constants.sett_show_hidden_files, false);
		homeFolder = getStringPref(Constants.sett_home_folder, Environment.getExternalStorageDirectory().getAbsolutePath());
		// App-private default: /sdcard/Android/data/<pkg>/files/TimidityAE/ needs no
		// permission on any supported Android version, unlike /sdcard/TimidityAE/.
		dataFolder = normalizeDir(getStringPref(Constants.sett_data_folder, getDefaultDataRoot(c).getAbsolutePath() + "/"));
		manualConfig = getBoolPref(Constants.sett_man_config, false);
		JNIHandler.currsamp = defaultResamp = parseIntPref(Constants.sett_default_resamp, 2);
		channelMode = parseIntPref(Constants.sett_channel_mode, 2);
		audioRate = parseIntPref(Constants.sett_audio_rate, AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC));
		volume = parseIntPref(Constants.sett_vol, 70);
		bufferSize = parseIntPref(Constants.sett_buffer_size, recommendedBufferSize(audioRate, channelMode == 2));
		showVideos = getBoolPref(Constants.sett_show_videos, true);
		shouldExtStorageNag = getBoolPref(Constants.sett_should_ext_storage_nag, true);
		verbosity = parseIntPref(Constants.sett_t_verbosity, -1);
		reverb = parseAnyIntPref(Constants.sett_dsp_reverb, 3);
		reverbLevel = parseAnyIntPref(Constants.sett_dsp_reverb_level, 0);
		chorus = parseAnyIntPref(Constants.sett_dsp_chorus, 1);
		chorusLevel = parseAnyIntPref(Constants.sett_dsp_chorus_level, 0);
		delay = parseAnyIntPref(Constants.sett_dsp_delay, 0);
		delayLevel = parseAnyIntPref(Constants.sett_dsp_delay_ms, 12);
		polyphony = parseAnyIntPref(Constants.sett_dsp_polyphony, 0);
		keepPartialWav = getBoolPref(Constants.sett_keep_partal_wave, false);
		useDefaultBack = getBoolPref(Constants.sett_default_back_btn, false);
		compressCfg = getBoolPref(Constants.sett_compress_midi_cfg, true);
		reShuffle = getBoolPref(Constants.sett_reshuffle_plist, false);
		freeInsts = getBoolPref(Constants.sett_free_insts, true);
		preserveSilence = getBoolPref(Constants.sett_preserve_silence, true);
		enableDragNDrop = getBoolPref(Constants.sett_fancy_plist, true);
		nativeMidi = onlyNative || getBoolPref(Constants.sett_native_midi, false);

		nativeMedia = getBoolPref(Constants.sett_native_media, true);
		btLatencyMs = parseAnyIntPref("btLatencyMs", com.xperia64.timidityae.synth.OutputLatency.DEFAULT_BLUETOOTH_MS);
		btLatencyForce = getBoolPref("btLatencyForce", false);
		com.xperia64.timidityae.synth.OutputLatency.configure(btLatencyMs, btLatencyForce);

		soxEnableSpeed = getBoolPref(Constants.sett_sox_speed, false);
		soxSpeedVal = getFloatPref(Constants.sett_sox_speed_val, -1);
		soxEnableTempo = getBoolPref(Constants.sett_sox_tempo, false);
		soxTempoVal = getFloatPref(Constants.sett_sox_tempo_val, -1);
		soxEnablePitch = getBoolPref(Constants.sett_sox_pitch, false);
		soxPitchVal = getIntPref(Constants.sett_sox_pitch_val, 0);
		soxEnableDelay = getBoolPref(Constants.sett_sox_delay, false);
		soxDelayL = getFloatPref(Constants.sett_sox_delay_valL, 0);
		soxDelayR = getFloatPref(Constants.sett_sox_delay_valR, 0);
		soxManCmd = getStringPref(Constants.sett_sox_mancmd, "");

		soxEffStr = getStringPref(Constants.sett_sox_fullcmd, "");

		unsafeSoxSwitch = getBoolPref(Constants.sett_sox_unsafe, false);

		UiModeManager uiModeManager = (UiModeManager) c.getSystemService(Context.UI_MODE_SERVICE);
		isTV = (uiModeManager != null && uiModeManager.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION);

	}
	// -----------------------------------

	public static String normalizeDir(String dir) {
		if (dir == null || dir.isEmpty()) return "/";
		String cleaned = dir.replaceAll(Globals.repeatedSeparatorString, "/");
		return cleaned.endsWith("/") ? cleaned : cleaned + "/";
	}

	public static int recommendedBufferSize(int rate, boolean stereo) {
		int r = rate > 0 ? rate : 44100;
		int chMask = stereo ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO;
		int minBuf = AudioTrack.getMinBufferSize(r, chMask, AudioFormat.ENCODING_PCM_16BIT);
		if (minBuf <= 0) minBuf = 8192;
		int target = Math.max(minBuf * 2, stereo ? 16384 : 8192);
		int frame = stereo ? 4 : 2;
		return ((target + frame - 1) / frame) * frame;
	}

	private static void postToast(final Context c, final String msg) {
		if (c == null || msg == null) return;
		if (Looper.myLooper() == Looper.getMainLooper()) {
			Toast.makeText(c, msg, Toast.LENGTH_LONG).show();
		} else {
			new android.os.Handler(Looper.getMainLooper()).post(new Runnable() {
				@Override
				public void run() {
					Toast.makeText(c.getApplicationContext(), msg, Toast.LENGTH_LONG).show();
				}
			});
		}
	}

	public static int[] updateRates() {
		if (prefs == null) prefs = cachedPrefs;
		if (prefs != null) {
			int[] values = validRates(parseIntPref(Constants.sett_channel_mode, 2) == 2, true);
			CharSequence[] hzItems = new CharSequence[values.length];
			boolean validRate = false;
			int nativeMusicRate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC);
			for (int i = 0; i < values.length; i++) {
				hzItems[i] = Integer.toString(values[i]);
				if (Integer.toString(parseIntPref("tplusRate", nativeMusicRate)).equals(hzItems[i])) {
					validRate = true;
					break;
				}
			}

			if (!validRate)
				prefs.edit().putString("tplusRate", Integer.toString(nativeMusicRate)).apply();

			return values;
		}
		return null;
	}

	public static boolean updateBuffers(int[] rata) {
		if (prefs == null) prefs = cachedPrefs;
		if (rata != null && prefs != null) {
			SparseIntArray buffMap = validBuffers(rata, parseIntPref(Constants.sett_channel_mode, 2) == 2, true);
			int realMin = buffMap.get(parseIntPref(Constants.sett_audio_rate, AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC)));
			if (bufferSize < realMin) {
				prefs.edit().putString(Constants.sett_buffer_size, Integer.toString(bufferSize = realMin)).apply();
				return false;
			}
		}
		return true;
	}

	public static void disableLollipopStorageNag() {
		if (prefs != null) prefs.edit().putBoolean(Constants.sett_should_ext_storage_nag, shouldExtStorageNag = false).apply();
	}

	public static boolean initialize(final Activity a) {
		if (firstRun) {
			final File rootStorage = new File(dataFolder);

			// Create TimidityAE's default data folder
			if (!rootStorage.exists()) {
				rootStorage.mkdirs();
			}
			// Create the playlist folder
			File playlistDir = new File(rootStorage.getAbsolutePath() + "/playlists/");
			if (!playlistDir.exists()) {
				playlistDir.mkdirs();
			}
			File tcfgDir = new File(rootStorage.getAbsolutePath() + "/timidity/");
			if (!tcfgDir.exists()) {
				tcfgDir.mkdirs();
			}
			File sfDir = new File(rootStorage.getAbsolutePath() + "/soundfonts/");
			if (!sfDir.exists()) {
				sfDir.mkdirs();
			}
			updateBuffers(updateRates());
			audioRate = parseIntPref("tplusRate", AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC));
			bufferSize = parseIntPref("tplusBuff", recommendedBufferSize(audioRate, channelMode == 2));
			migrateFrom1X(rootStorage);
			final Editor eee = prefs.edit();
			firstRun = false;
			eee.putBoolean("tplusFirstRun", false);
			eee.putString(Constants.sett_data_folder, dataFolder);
			if (new File(dataFolder + "/timidity/timidity.cfg").exists()) {
				if (manualConfig = !cfgIsAuto(dataFolder + "/timidity/timidity.cfg")) {
					eee.putBoolean(Constants.sett_man_config, true);
				} else {
					eee.putBoolean(Constants.sett_man_config, false);
					ArrayList<String> soundfonts = new ArrayList<String>();
					FileInputStream fstream = null;
					try {
						fstream = new FileInputStream(dataFolder + "/timidity/timidity.cfg");
					} catch (FileNotFoundException e) {
						e.printStackTrace();
					}
					if (fstream != null) {
					DataInputStream in = new DataInputStream(fstream);
					BufferedReader br = new BufferedReader(new InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
					// Read File Line By Line
					try {
						br.readLine(); // skip first line
					} catch (IOException e) {
						e.printStackTrace();
					}
					String line;
					try {
						while ((line = br.readLine()) != null) {
							parseAutoCfgLine(line, soundfonts);
						}
					} catch (IOException e) {
						e.printStackTrace();
					}
					try {
						in.close();
					} catch (IOException e) {
						e.printStackTrace();
					}
					}
					try {
						eee.putString(Constants.sett_soundfonts, ObjectSerializer.serialize(soundfonts));
						eee.putBoolean(Constants.sett_free_insts, SettingsStorage.freeInsts);
					} catch (IOException e) {
						e.printStackTrace();
					}
				}
				eee.apply();
				return true;
			} else {
				// Should probably check if 8rock11e exists no matter what
				eee.putBoolean(Constants.sett_man_config, false);

				AsyncTask<Void, Void, Integer> task = new AsyncTask<Void, Void, Integer>() {

					ProgressDialog pd;

					@Override
					protected void onPreExecute() {
						if (a != null && !a.isFinishing() && !a.isDestroyed()) {
							pd = new ProgressDialog(a);
							pd.setTitle(a.getResources().getString(R.string.extract));
							pd.setMessage(a.getResources().getString(R.string.extract_sum));
							pd.setCancelable(false);
							pd.setIndeterminate(true);
							pd.show();
						}
					}

					@Override
					protected Integer doInBackground(Void... arg0) {
						return Globals.installDefaultSoundfont(a).toLegacyCode();
					}

					@Override
					protected void onPostExecute(Integer result) {
						boolean alive = a != null && !a.isFinishing() && !a.isDestroyed();
						if (pd != null) {
							try {
								pd.dismiss();
							} catch (IllegalArgumentException ignored) {
								// The activity that owned the dialog was recreated (for
								// example after a display size change) mid-extraction.
							}
						}
						if (result == null || result != 777) {
							firstRun = true;
							if (alive) {
								Toast.makeText(a, a.getResources().getString(R.string.sett_resf_err), Toast.LENGTH_SHORT).show();
							}
							return;
						}
						ArrayList<String> tmpConfig = new ArrayList<String>();
						tmpConfig.add(Globals.getDefaultSoundfontFile(a).getAbsolutePath());
						try {
							eee.putString(Constants.sett_soundfonts, ObjectSerializer.serialize(tmpConfig));
						} catch (IOException e) {
							e.printStackTrace();
						}
						eee.apply();
						writeCfg(a, rootStorage.getAbsolutePath() + "/timidity/timidity.cfg", tmpConfig);
						if (alive) {
							((TimidityActivity) a).initCallback();
						}
					}

				};
				if (Looper.myLooper() == Looper.getMainLooper()) {
					task.execute((Void[]) null);
				} else {
					// First-run setup now runs on a worker. AsyncTask.onPreExecute builds
					// a ProgressDialog, so the task itself has to be started on main.
					a.runOnUiThread(new Runnable() {
						@Override
						public void run() {
							task.execute((Void[]) null);
						}
					});
				}
				return false;
			}

		} else {
			return true;
		}
	}

	static void parseAutoCfgLine(String line, java.util.List<String> soundfonts) {
		if (line == null || soundfonts == null) return;
		String clean = TextDecoder.stripBom(line).trim();
		if (clean.startsWith("#extension opt ")) {
			if (clean.contains("--no-unload-instruments")) {
				SettingsStorage.freeInsts = false;
			}
			return;
		}
		if (clean.isEmpty()) return;
		boolean commented = clean.startsWith("#");
		String body = commented ? clean.substring(1).trim() : clean;
		if (body.isEmpty()) return;
		String[] tok = SoundfontVault.tokenize(SoundfontVault.stripInlineComment(body));
		if (tok.length >= 2 && ("soundfont".equalsIgnoreCase(tok[0]) || "source".equalsIgnoreCase(tok[0]))) {
			soundfonts.add(commented ? "#" + tok[1] : tok[1]);
		}
	}

	// This can probably be removed soon.
	private static void migrateFrom1X(File newData) {
		File oldPlists = new File(Environment.getExternalStorageDirectory().getAbsolutePath() + "/Android/data/com.xperia64.timidityae/playlists/");
		if (oldPlists.exists() && oldPlists.isDirectory()) {
			File[] list = oldPlists.listFiles();
			if (list != null) {
				for (File f : list) {
					if (f.getName().toLowerCase(Locale.US).endsWith(".tpl")) {
						copyLegacyFile(f, new File(newData, "playlists/" + f.getName()));
					}
				}
			}
		}
		File oldSoundfonts = new File(Environment.getExternalStorageDirectory().getAbsolutePath() + "/Android/data/com.xperia64.timidityae/soundfonts/");
		if (oldSoundfonts.exists() && oldSoundfonts.isDirectory()) {
			File[] list = oldSoundfonts.listFiles();
			if (list != null) {
				for (File f : list) {
					if (f.getName().toLowerCase(Locale.US).endsWith(".sf2") || f.getName().toLowerCase(Locale.US).endsWith(".sfark")) {
						copyLegacyFile(f, new File(newData, "soundfonts/" + f.getName()));
					}
				}
			}
		}
	}

	static void copyLegacyFile(File source, File destination) {
		if (!source.isFile() || destination.exists()) return;
		File part = null;
		try {
			part = File.createTempFile(".migrate-", ".tmp", destination.getParentFile());
			try (FileInputStream input = new FileInputStream(source); FileOutputStream output = new FileOutputStream(part)) {
				byte[] buf = new byte[65536];
				int n;
				while ((n = input.read(buf)) != -1) output.write(buf, 0, n);
			}
			if (part.length() != source.length() || (!destination.exists() && !part.renameTo(destination))) {
				throw new IOException("Incomplete legacy copy");
			}
		} catch (IOException | SecurityException e) {
			android.util.Log.w("SettingsStorage", "Cannot copy legacy file " + source.getName(), e);
		} finally {
			if (part != null && part.exists()) part.delete();
		}
	}

	public static synchronized void writeCfg(Context c, String path, ArrayList<String> soundfonts) {
		if (c == null) return;
		if (path == null) {
			postToast(c, c.getString(R.string.cfg_path_null));
			return;
		}
		if (soundfonts == null) {
			postToast(c, c.getString(R.string.cfg_sf_null));
			return;
		}
		path = path.replaceAll(Globals.repeatedSeparatorString, "/");
		if (!manualConfig) {
			// Turn SAF documents / moved libraries into paths the engine can open.
			// This is the single place where external SoundFonts are bridged into
			// the native layer, so keep it authoritative.
			soundfonts = SoundfontVault.resolveAll(c, soundfonts);
			File parentDir = new File(path).getParentFile();
			if (parentDir != null && !parentDir.exists()) {
				parentDir.mkdirs();
			}
			String[] needLol = null;
			File targetProbe = new File(path);
			boolean directWritable = false;
			if (parentDir != null && parentDir.isDirectory()) {
				File probe = null;
				try {
					probe = File.createTempFile(".cfgprobe-", ".tmp", parentDir);
					directWritable = !targetProbe.exists() || targetProbe.canWrite();
				} catch (IOException ignored) {
					directWritable = false;
				} finally {
					if (probe != null) probe.delete();
				}
			}
			if (!directWritable) {
				needLol = DocumentFileUtils.getExternalFilePaths(c, path);
			}

			if (needLol != null) {
				if (DocumentFileUtils.docFileDevice != null && needLol.length >= 2) {
					String probablyTheDirectory = needLol[0];
					String probablyTheRoot = needLol[1];
					String rootPrefix;
					String needRename;
					String value;
					if (probablyTheDirectory != null && probablyTheDirectory.length() > 1
							&& probablyTheRoot != null && !probablyTheRoot.isEmpty()) {
						int rootIdx = path.indexOf(probablyTheRoot);
						if (rootIdx < 0) {
							return;
						}
						rootPrefix = path.substring(0, rootIdx + probablyTheRoot.length());
						needRename = path.substring(rootIdx + probablyTheRoot.length());
						int lastSlash = path.lastIndexOf('/');
						value = probablyTheDirectory + (lastSlash >= 0 ? path.substring(lastSlash) : "/" + path);
					} else {
						return;
					}
					try (java.io.Writer fw = new java.io.OutputStreamWriter(new java.io.FileOutputStream(value, false), java.nio.charset.StandardCharsets.UTF_8)) {
						fw.write(Globals.autoSoundfontHeader + "\n");
						for (String s : soundfonts) {
							if (s != null) fw.write(cfgSoundfontLine(s));
						}
						fw.write(dspCfgLines());
					} catch (IOException e) {
						e.printStackTrace();
						return;
					}
					String backupName = null;
					String backupPath = null;
					if (new File(path).exists()) {
						if (cfgIsAuto(path) || new File(path).length() <= 0) {
							backupName = needRename + ".bak." + System.currentTimeMillis();
							backupPath = rootPrefix + backupName;
							if (!DocumentFileUtils.renameDocumentFile(c, path, backupName)) {
								new File(value).delete();
								postToast(c, "Could not back up configuration file.");
								return;
							}
						} else {
							postToast(c, "Renaming manually edited cfg... (7)");
							if (!DocumentFileUtils.renameDocumentFile(c, path, needRename + ".manualTimidityCfg." + Long.toString(System.currentTimeMillis()))) {
								new File(value).delete();
								postToast(c, "Could not back up manually edited configuration file.");
								return;
							}
						}
					}
					if (!DocumentFileUtils.renameDocumentFile(c, value, needRename)) {
						if (backupPath != null) {
							DocumentFileUtils.renameDocumentFile(c, backupPath, needRename);
						}
						new File(value).delete();
						postToast(c, "Could not write configuration file. Does SynthDeck have write access to the data folder? (3)");
					} else if (backupPath != null) {
						DocumentFileUtils.tryToDeleteFile(c, backupPath);
					}
				} else {
					postToast(c, "Could not write configuration file. Does SynthDeck have write access to the data folder? (1)");
				}

			} else {

				File theConfig = new File(path);
				if (theConfig.exists()) // It should exist if we got here.
				{
					if (!theConfig.canWrite()) {
						postToast(c, "Could not write configuration file. Does SynthDeck have write access to the data folder? (2)");
						return;
					}
					if (!cfgIsAuto(path) && theConfig.length() > 0) {
						postToast(c, "Renaming manually edited cfg... (6)");
						File backup = new File(path + ".manualTimidityCfg." + System.currentTimeMillis());
						if (!theConfig.renameTo(backup)) {
							postToast(c, "Could not back up manually edited configuration file.");
							return;
						}
					}
				} else {
					int sep = path.lastIndexOf(File.separator);
					if (sep > 0) {
						File parent = new File(path.substring(0, sep));
						if (!parent.mkdirs() && !parent.isDirectory()) {
							postToast(c, "Error writing config. Make sure data directory is writable (7)");
							return;
						}
					}
				}
				File tmpFile = new File(path + ".tmp");
				try {
					try (java.io.FileOutputStream fos = new java.io.FileOutputStream(tmpFile, false);
							java.io.Writer fw = new java.io.OutputStreamWriter(fos, java.nio.charset.StandardCharsets.UTF_8)) {
						fw.write(Globals.autoSoundfontHeader + "\n");
						for (String s : soundfonts) {
							if (s != null) fw.write(cfgSoundfontLine(s));
						}
						fw.write(dspCfgLines());
						fw.flush();
						fos.getFD().sync();
					}
					replaceConfigAtomically(tmpFile, theConfig);
				} catch (IOException e) {
					tmpFile.delete();
					e.printStackTrace();
					postToast(c, "Error writing config. Make sure data directory is writable (8)");
				}
			}
		}
	}

	/**
	 * Renders the TiMidity++ DSP controls as config directives.
	 *
	 * The engine accepts command line options from a config file through
	 * "#extension opt ...", which is how the desktop version exposes reverb,
	 * chorus, the stereo delay and the polyphony limit. Emitting them here keeps
	 * the settings inside the one generated cfg the engine already reads.
	 */
	@SuppressLint("NewApi")
	private static void replaceConfigAtomically(File tmp, File dst) throws IOException {
		Throwable renameErr = null;
		try {
			android.system.Os.rename(tmp.getAbsolutePath(), dst.getAbsolutePath());
			if (!tmp.exists()) return;
		} catch (Throwable e) {
			renameErr = e;
		}
		if (tmp.renameTo(dst)) return;
		if (Build.VERSION.SDK_INT >= 26 || Build.VERSION.SDK_INT == 0) {
			try {
				java.nio.file.Files.move(tmp.toPath(), dst.toPath(),
						java.nio.file.StandardCopyOption.REPLACE_EXISTING);
				return;
			} catch (Throwable e) {
				renameErr = e;
			}
		}
		throw new IOException("Atomic config replace failed for " + dst, renameErr);
	}

	public static String dspCfgLines() {
		StringBuilder sb = new StringBuilder();
		int clampedReverb = Math.max(0, Math.min(127, reverbLevel));
		switch (reverb) {
			case 0:
				sb.append("#extension opt --reverb=0\n");
				break;
			case 1:
				sb.append("#extension opt --reverb=1").append(clampedReverb > 0 ? "," + clampedReverb : "").append('\n');
				break;
			case 4:
				sb.append("#extension opt --reverb=4").append(clampedReverb > 0 ? "," + clampedReverb : "").append('\n');
				break;
			default:
				sb.append("#extension opt --reverb=3").append(clampedReverb > 0 ? "," + clampedReverb : "").append('\n');
				break;
		}
		int clampedChorus = Math.max(0, Math.min(127, chorusLevel));
		switch (chorus) {
			case 0:
				sb.append("#extension opt --chorus=0\n");
				break;
			case 2:
				sb.append("#extension opt --chorus=2").append(clampedChorus > 0 ? "," + clampedChorus : "").append('\n');
				break;
			default:
				sb.append("#extension opt --chorus=1").append(clampedChorus > 0 ? "," + clampedChorus : "").append('\n');
				break;
		}
		int ms = Math.max(1, Math.min(50, delayLevel));
		switch (delay) {
			case 1:
				sb.append("#extension opt --delay=l,").append(ms).append('\n');
				break;
			case 2:
				sb.append("#extension opt --delay=r,").append(ms).append('\n');
				break;
			case 3:
				sb.append("#extension opt --delay=b,").append(ms).append('\n');
				break;
			default:
				sb.append("#extension opt --delay=0\n");
				break;
		}
		sb.append("#extension opt --anti-alias\n");
		if (polyphony > 0) {
			sb.append("#extension opt --polyphony=").append(Math.max(8, Math.min(1024, polyphony))).append('\n');
		}
		return sb.toString();
	}

	/**
	 * Renders one soundfont directive for timidity.cfg.
	 *
	 * TiMidity++ parses this file itself: a path containing a double quote or a
	 * backslash has to be escaped or the directive is silently dropped, and a
	 * path containing spaces must stay inside the quotes. Non-ASCII (Japanese)
	 * SoundFont folders are written as UTF-8 (audit C9).
	 */
	public static String cfgSoundfontLine(String s) {
		if (s == null) return "";
		boolean commented = s.startsWith("#");
		String path = commented ? s.substring(1) : s;
		// The TiMidity++ config reader has no backslash escapes: it copies a
		// quoted string verbatim up to the next matching quote character, and
		// it expands $variables afterwards. So instead of escaping (which the
		// parser does not understand and which silently breaks every path
		// containing a quote), pick a quote character that does not occur in
		// the path, and refuse the handful of paths that cannot be represented.
		// In practice the vault hands us plain ASCII link paths, so this only
		// guards hand-edited or legacy entries.
		char quote = '"';
		if (path.indexOf('"') >= 0) {
			if (path.indexOf('\'') >= 0) {
				Log.w(TAG, "Path contains both quote characters, cannot write to timidity.cfg: " + path);
				return "";
			}
			quote = '\'';
		}
		if (path.indexOf('$') >= 0 || path.indexOf('\n') >= 0 || path.indexOf('\r') >= 0 || path.isEmpty()) {
			Log.w(TAG, "Path cannot be represented in timidity.cfg: " + path);
			return "";
		}
		StringBuilder sb = new StringBuilder(path.length() + 16);
		if (commented) sb.append('#');
		// A user-supplied TiMidity/GUS config is pulled in with "source"; its own
		// relative "%font" entries then resolve against its directory.
		sb.append(SoundfontVault.isCfgName(path) ? "source " : "soundfont ")
				.append(quote).append(path).append(quote).append('\n');
		return sb.toString();
	}

	/** @return the persisted SoundFont list (never null). */
	public static ArrayList<String> getSoundfontList(Context c) {
		ArrayList<String> out = new ArrayList<>();
		if (c == null) return out;
		try {
			SharedPreferences p = prefs(c);
			String raw = p.getString(Constants.sett_soundfonts, null);
			if (raw == null || raw.isEmpty()) return out;
			Object o = ObjectSerializer.deserialize(raw);
			if (o instanceof ArrayList) {
				for (Object item : (ArrayList<?>) o) {
					if (item instanceof String) out.add((String) item);
				}
			}
		} catch (Exception e) {
			Log.w(TAG, "Cannot read the saved SoundFont list", e);
		}
		return out;
	}

	/**
	 * Regenerates timidity.cfg from the saved list.
	 *
	 * SAF-backed engine paths change every process start, so the generated
	 * config has to be rebuilt whenever the app starts or the list changes.
	 * Manual configs are never touched.
	 */
	public static void refreshCfg(Context c) {
		if (c == null) return;
		ensureLoaded(c);
		if (manualConfig) return;
		ArrayList<String> list = getSoundfontList(c);
		String path = dataFolder + "/timidity/timidity.cfg";
		path = path.replaceAll(Globals.repeatedSeparatorString, "/");
		try {
			writeCfg(c, path, list);
		} catch (Exception e) {
			Log.w(TAG, "Cannot refresh timidity.cfg", e);
		}
	}
	private static boolean cfgIsAuto(String path) {
		String firstLine = "";
		try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(path), java.nio.charset.StandardCharsets.UTF_8))) {
			firstLine = br.readLine();
		} catch (Exception ignored) {}
		if (firstLine != null && firstLine.startsWith("\uFEFF")) firstLine = firstLine.substring(1);
		return firstLine != null && firstLine.contains(Globals.autoSoundfontHeader);
	}

	public static int[] validRates(boolean stereo, boolean sixteen) {
		ArrayList<Integer> valid = new ArrayList<>();
		for (int rate : new int[]{8000, 11025, 16000, 22050, 44100, 48000, 88200, 96000}) {

			int bufferSize = AudioTrack.getMinBufferSize(rate, (stereo) ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO, (sixteen) ? AudioFormat.ENCODING_PCM_16BIT : AudioFormat.ENCODING_PCM_8BIT);
			if (bufferSize > 0) {
				// buffer size is valid, Sample rate supported
				valid.add(rate);
			}
		}
		int[] rates = new int[valid.size()];
		for (int i = 0; i < rates.length; i++)
			rates[i] = valid.get(i);
		return rates;
	}

	public static SparseIntArray validBuffers(int[] rates, boolean stereo, boolean sixteen) {
		SparseIntArray buffers = new SparseIntArray();
		for (int rate : rates) {
			int minBuf = AudioTrack.getMinBufferSize(rate, (stereo) ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO, (sixteen) ? AudioFormat.ENCODING_PCM_16BIT : AudioFormat.ENCODING_PCM_8BIT);
			if (minBuf > 0) buffers.put(rate, minBuf);
		}
		return buffers;
	}
	/*
	 * public static boolean canWrite(String path) { if(!path.endsWith("/")) { return false; } if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.LOLLIPOP) { Random r = new Random(); // Generate a random unique temporary file. File f = new File(path+r.nextInt(1000000)); while(f.exists()) { f = new File(path+r.nextInt(1000000)); try { Thread.sleep(10); } catch (InterruptedException e) { e.printStackTrace(); } } try { f.createNewFile(); } catch (IOException e) { return false; } if(f.exists())
	 * f.delete(); return true; }else{ return new File(path).canWrite(); } }
	 */
	/*
	 * public static boolean canWrite(DocumentFile path) { return false; }
	 */

}
