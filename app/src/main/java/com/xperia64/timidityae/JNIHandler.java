/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import com.xperia64.timidityae.gui.AudioTap;
import com.xperia64.timidityae.synth.AudioLatencyMonitor;
import com.xperia64.timidityae.synth.EngineManager;
import com.xperia64.timidityae.synth.PlaybackEqualizer;
import com.xperia64.timidityae.synth.SynthesisEngine;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.SettingsStorage;
import com.xperia64.timidityae.util.WavWriter;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;

import static com.xperia64.timidityae.JNIHandler.PlaybackState.*;

@SuppressWarnings("JniMissingFunction")
public class JNIHandler {

	public static native int loadLib(String libPath);
	public static native int unloadLib();
	private static native int prepareTimidity(String config, String config2, int jmono, int jcustResamp, int jPresSil, int jreloading, int jfreeInsts, int jverbosity, int jvolume, int polyphony);
	private static native int loadSongTimidity(String filename);
	private static native void setFreeverbReturnNative(int percent);
	private static native void setExtendedDspMaskNative(int mask);
	private static native void setSdxLiveNative(int enabled, int presetId, int scope,
			int stagePct, int fatiguePct, int handAltPct, int groovePct, int dynamicsPct,
			int densityPct, int leadProtect);
	private static native void getSdxTelemetryNative(int[] out);

	public static void setSdxLive(boolean enabled, int presetId, int scope,
			int stagePct, int fatiguePct, int handAltPct, int groovePct, int dynamicsPct,
			int densityPct, boolean leadProtect) {
		try {
			setSdxLiveNative(enabled ? 1 : 0, presetId, scope,
					stagePct, fatiguePct, handAltPct, groovePct, dynamicsPct,
					densityPct, leadProtect ? 1 : 0);
		} catch (UnsatisfiedLinkError ignored) {}
	}

	public static int[] getSdxTelemetry() {
		int[] out = new int[9];
		try {
			getSdxTelemetryNative(out);
		} catch (UnsatisfiedLinkError ignored) {}
		return out;
	}

	public static final int EXTENDED_DSP_DELAY = 1 << 0;
	public static final int EXTENDED_DSP_EQ = 1 << 1;
	public static final int EXTENDED_DSP_INSERTION = 1 << 2;
	public static final int EXTENDED_DSP_TVA = 1 << 3;
	public static final int EXTENDED_DSP_ALL = EXTENDED_DSP_DELAY | EXTENDED_DSP_EQ
			| EXTENDED_DSP_INSERTION | EXTENDED_DSP_TVA;

	public static int resolveExtendedDspMask(boolean legacyAll,
			Boolean delay, Boolean eq, Boolean insertion, Boolean tva) {
		int mask = 0;
		if (delay != null ? delay : legacyAll) mask |= EXTENDED_DSP_DELAY;
		if (eq != null ? eq : legacyAll) mask |= EXTENDED_DSP_EQ;
		if (insertion != null ? insertion : legacyAll) mask |= EXTENDED_DSP_INSERTION;
		if (tva != null ? tva : legacyAll) mask |= EXTENDED_DSP_TVA;
		return mask;
	}

	public static int extendedDspMask(Context context) {
		if (context == null) return 0;
		android.content.SharedPreferences prefs = SettingsStorage.prefs(context);
		boolean legacy = prefs.getBoolean(Constants.sett_dsp_extended, false);
		Boolean delay = prefs.contains(Constants.sett_dsp_ext_delay)
				? prefs.getBoolean(Constants.sett_dsp_ext_delay, false) : null;
		Boolean eq = prefs.contains(Constants.sett_dsp_ext_eq)
				? prefs.getBoolean(Constants.sett_dsp_ext_eq, false) : null;
		Boolean insertion = prefs.contains(Constants.sett_dsp_ext_insertion)
				? prefs.getBoolean(Constants.sett_dsp_ext_insertion, false) : null;
		Boolean tva = prefs.contains(Constants.sett_dsp_ext_tva)
				? prefs.getBoolean(Constants.sett_dsp_ext_tva, false) : null;
		return resolveExtendedDspMask(legacy, delay, eq, insertion, tva);
	}

	public static boolean extendedDspOptionEnabled(Context context, int flag) {
		return (extendedDspMask(context) & flag) != 0;
	}

	public static boolean extendedDspEnabled(Context context) {
		return extendedDspMask(context) != 0;
	}

	public static synchronized void setExtendedDspMask(Context context, int mask) {
		int clamped = mask & EXTENDED_DSP_ALL;
		try {
			setExtendedDspMaskNative(clamped);
		} catch (UnsatisfiedLinkError ignored) {}
		if (context != null) {
			SettingsStorage.prefs(context).edit()
					.putBoolean(Constants.sett_dsp_ext_delay, (clamped & EXTENDED_DSP_DELAY) != 0)
					.putBoolean(Constants.sett_dsp_ext_eq, (clamped & EXTENDED_DSP_EQ) != 0)
					.putBoolean(Constants.sett_dsp_ext_insertion, (clamped & EXTENDED_DSP_INSERTION) != 0)
					.putBoolean(Constants.sett_dsp_ext_tva, (clamped & EXTENDED_DSP_TVA) != 0)
					.putBoolean(Constants.sett_dsp_extended, clamped != 0)
					.apply();
		}
	}

	public static synchronized void setExtendedDspOption(Context context, int flag, boolean enabled) {
		int current = extendedDspMask(context);
		int next = enabled ? (current | flag) : (current & ~flag);
		setExtendedDspMask(context, next);
	}

	public static synchronized void setExtendedDsp(Context context, boolean enabled) {
		setExtendedDspMask(context, enabled ? EXTENDED_DSP_ALL : 0);
	}

	private static synchronized void restoreExtendedDsp(Context context) {
		try {
			setExtendedDspMaskNative(extendedDspMask(context));
		} catch (UnsatisfiedLinkError ignored) {}
	}

	public static int freeverbReturn(Context context) {
		int value = 100;
		if (context != null) {
			try { value = SettingsStorage.prefs(context).getInt(Constants.sett_freeverb_return, 100); }
			catch (ClassCastException ignored) {}
		}
		return Math.min(100, Math.max(0, value));
	}

	public static synchronized void setFreeverbReturn(Context context, int percent) {
		int value = Math.min(100, Math.max(0, percent));
		try {
			setFreeverbReturnNative(value);
		} catch (UnsatisfiedLinkError ignored) {}
		SynthesisEngine engine = fluidEngine;
		if (engine != null) {
			engine.setReverbReturn(value);
		}
		if (context != null) SettingsStorage.prefs(context).edit().putInt(Constants.sett_freeverb_return, value).apply();
	}

	private static synchronized void restoreFreeverbReturn(Context context) {
		try {
			setFreeverbReturnNative(context == null ? 100 : freeverbReturn(context));
		} catch (UnsatisfiedLinkError ignored) {}
	}

	public static native void controlTimidityNative(int jcmd, int jcmdArg);
	private static native void timidityClearQueue();

	/**
	 * Engine-neutral command entry point.
	 * Fixes speeddown sign inversion on FluidSynth (positive jcmdArg means slow down).
	 */
	public static void controlTimidity(int jcmd, int jcmdArg) {
		SynthesisEngine engine = fluidEngine;
		if (engine != null) {
			switch (jcmd) {
				case Constants.jni_tim_speedup:
					engine.changeTempo(Math.abs(jcmdArg));
					return;
				case Constants.jni_tim_speeddown:
					engine.changeTempo(-Math.abs(jcmdArg));
					return;
				case Constants.jni_tim_keyup:
					engine.shiftKey(Math.abs(jcmdArg));
					return;
				case Constants.jni_tim_keydown:
					engine.shiftKey(-Math.abs(jcmdArg));
					return;
				default:
					break;
			}
		}
		if (engine != null) return;
		controlTimidityNative(jcmd, jcmdArg);
	}

	public static native void setChannelTimidityNative(int jchan, int jprog);
	public static native void setChannelExternalTimidityNative(int jchan, int jkind, String jpath, int jisDrum, int jsfBank, int jsfPreset, int jsfKey, int jamp, int jpan, int jnote);
	public static native void setChannelExternalDrumTimidityNative(int jchan, int[] jkeys, int[] jkinds, String[] jpaths, int[] jsfBanks, int[] jsfPresets, int[] jsfKeys, int[] jamps, int[] jpans, int[] jnotes);

	public static void setChannelTimidity(int jchan, int jprog) {
		SynthesisEngine engine = fluidEngine;
		if (engine != null) {
			engine.setChannelProgram(jchan, jprog);
			return;
		}
		setChannelTimidityNative(jchan, jprog);
	}

	public static native void setChannelVolumeTimidityNative(int jchan, int jvol);

	public static void setChannelVolumeTimidity(int jchan, int jvol) {
		SynthesisEngine engine = fluidEngine;
		if (engine != null) {
			engine.setChannelVolume(jchan, jvol);
			return;
		}
		setChannelVolumeTimidityNative(jchan, jvol);
	}

	public static native void setChannelMuteTimidityNative(int jchan, int jmute);

	public static void setChannelMuteTimidity(int jchan, int jmute) {
		SynthesisEngine engine = fluidEngine;
		if (engine != null) {
			if (jchan < 0 || jchan >= 16) return;
			engine.setChannelMute(jchan, jmute != 0);
			return;
		}
		setChannelMuteTimidityNative(jchan, jmute);
	}

	public static native void clearChannelMutesTimidityNative();

	public static void clearChannelMutesTimidity() {
		SynthesisEngine engine = fluidEngine;
		if (engine != null) {
			engine.clearChannelMutes();
			return;
		}
		clearChannelMutesTimidityNative();
	}

	public static native void getChannelActivity(int[] out);
	public static native void getActiveNotes(int[] out);
	public static native long getPlaybackTimeMsTimidityWithPlayedNative(long playedFrames);
	public static native int getPlaybackEpochTimidityNative();

	/** Engine-aware voice activity lookup (works for both TiMidity++ and FluidSynth). */
	public static void fetchChannelActivity(int[] out) {
		if (out == null) return;
		SynthesisEngine engine = fluidEngine;
		if (engine != null) {
			engine.getChannelActivity(out);
			return;
		}
		try {
			getChannelActivity(out);
		} catch (Throwable ignored) {
			Arrays.fill(out, 0);
		}
	}

	/** Engine-aware 128-bit active note mask lookup (works for TiMidity++ and FluidSynth). */
	public static void fetchActiveNotes(int[] out) {
		if (out == null) return;
		SynthesisEngine engine = fluidEngine;
		if (engine != null) {
			engine.getActiveNotes(out);
			return;
		}
		try {
			getActiveNotes(out);
		} catch (Throwable ignored) {
			Arrays.fill(out, 0);
		}
	}

	private static volatile long trackFramesPrior = 0L;
	private static volatile long flushResidualHeadFrames = 0L;
	private static final java.util.concurrent.atomic.AtomicInteger trackClockEpoch = new java.util.concurrent.atomic.AtomicInteger(0);
	private static volatile long pausedSeekTargetMs = -1L;
	private static volatile int fadeInFramesTotal = 0;
	private static volatile int fadeInFramesRemaining = 0;

	private static void armFadeIn() {
		int r = rate > 0 ? rate : 44100;
		int n = Math.max(128, r / 80); // ~12.5 ms raised-cosine anti-click fade-in
		fadeInFramesTotal = n;
		fadeInFramesRemaining = n;
	}

	private static AudioTrack headTrack;
	private static final PlaybackHeadCounter headCounter = new PlaybackHeadCounter();
	private static long safePlaybackHeadFrames(AudioTrack t) {
		if (t == null) return 0L;
		if (headTrack != t) {
			headTrack = t;
			headCounter.reset();
		}
		try { return headCounter.update(t.getPlaybackHeadPosition()); }
		catch (IllegalStateException ignored) { return headCounter.last(); }
	}

	private static int safeTimidityEpoch() {
		try {
			return getPlaybackEpochTimidityNative();
		} catch (Throwable ignored) {
			return 0;
		}
	}

	private static void resetTrackClock() {
		AudioTap.reset(0);
		PlaybackEqualizer.resetState();
		trackFramesPrior = 0L;
		flushResidualHeadFrames = 0L;
		pausedSeekTargetMs = -1L;
		trackClockEpoch.incrementAndGet();
		armFadeIn();
	}

	/** Monotonic count of audio frames consumed out of AudioTrack since the last anchor/flush. */
	public static long getAudioTrackPlayedFrames() {
		synchronized (audioTrackLock) {
			AudioTrack t = mAudioTrack;
			long head = safePlaybackHeadFrames(t);
			if (head < flushResidualHeadFrames) {
				flushResidualHeadFrames = 0L;
			}
			return trackFramesPrior + Math.max(0L, head - flushResidualHeadFrames);
		}
	}

	/** Monotonic epoch incremented on song start, seek, flush, or native anchor change. */
	public static int getPlaybackClockEpoch() {
		return trackClockEpoch.get() + ((mediaBackendFormat == MediaFormat.FMT_TIMIDITY && fluidEngine == null) ? safeTimidityEpoch() : 0);
	}

	/** Samples the active output route and smoothed downstream latency. */
	private static final Object latencyLock = new Object();
	private static AudioLatencyMonitor.Snapshot latestLatency;
	private static java.lang.ref.WeakReference<AudioTrack> sampledTrack = new java.lang.ref.WeakReference<>(null);
	private static long lastLatencySampleMs;
	public static AudioLatencyMonitor.Snapshot getAudioLatencySnapshot(Context ctx) {
		// Route and timestamp queries may call the system audio service. Keep them
		// outside JNIHandler.class and audioTrackLock so playback controls never stall.
		synchronized (latencyLock) {
			AudioTrack track = mAudioTrack;
			long now = SystemClock.elapsedRealtime();
			if (latestLatency == null || track != sampledTrack.get() || now - lastLatencySampleMs >= 150) {
				latestLatency = AudioLatencyMonitor.sample(track, ctx);
				sampledTrack = new java.lang.ref.WeakReference<>(track);
				lastLatencySampleMs = now;
			}
			return latestLatency;
		}
	}

	/** True once the active backend has begun writing audio for the current song. */
	public static boolean hasPlaybackAudioStarted() {
		return mediaBackendFormat != MediaFormat.FMT_TIMIDITY || dataWritten;
	}

	/** Exact speaker-synced playback time in milliseconds for lookahead Piano Roll. */
	public static long getPlaybackTimeMs() {
		if (state == STATE_SEEKING || reloadSeekingInProgress) {
			return -1L;
		}
		if (state == STATE_REQSTOP || state == STATE_STOPPING
				|| state == STATE_IDLE || state == STATE_ERROR || state == STATE_UNINIT) {
			return -1L;
		}
		if (state == STATE_LOADING) {
			return 0L;
		}
		if (state == STATE_PAUSED && pausedSeekTargetMs >= 0L) {
			return pausedSeekTargetMs;
		}
		if (mediaBackendFormat == MediaFormat.FMT_MEDIAPLAYER) {
			MediaPlayer mp = mMediaPlayer;
			if (mp != null) {
				try {
					return Math.max(0L, mp.getCurrentPosition());
				} catch (Exception ignored) {}
			}
			return Math.max(0L, currTime);
		}
		if (mediaBackendFormat == MediaFormat.FMT_TIMIDITY) {
			if (!dataWritten) {
				return 0L;
			}
			SynthesisEngine f = fluidEngine;
			if (f != null) {
				return f.getPlaybackTimeMs();
			} else {
				try {
					return getPlaybackTimeMsTimidityWithPlayedNative(getAudioTrackPlayedFrames());
				} catch (UnsatisfiedLinkError ignored) {}
			}
		}
		return Math.max(0L, currTime * 1000L);
	}

	/**
	 * Engine time adjusted for the audible output delay (Bluetooth sinks buffer
	 * ahead of the speaker). Used by visuals and the media-session position.
	 */
	public static long getAudiblePlaybackTimeMs() {
		long raw = getPlaybackTimeMs();
		if (raw < 0L) return raw;
		return com.xperia64.timidityae.synth.OutputLatency.audiblePositionMs(raw);
	}

	private static native boolean timidityReady();

	public static native int setResampleTimidityNative(int jcustResamp);

	public static int setResampleTimidity(int jcustResamp) {
		SynthesisEngine engine = fluidEngine;
		if (engine != null) {
			engine.setResample(jcustResamp);
			return 0;
		}
		return setResampleTimidityNative(jcustResamp);
	}


	public static synchronized native int soxInit(int jreloading, int jrate);
	public static native int soxPlay(String jfileName, String[][] jeffects, int jignoreSafety);
	public static native void soxSeek(int jtime);
	public static native void soxStop();
	private static native void soxClearStop();
	public static native int soxChannels(String jfileName);

	public static volatile AudioTrack mAudioTrack;
	private static final Object audioTrackLock = new Object();
	public static volatile MediaPlayer mMediaPlayer;
	public static volatile int maxTime = 0;
	public static volatile int currTime = 0;
	public static volatile String currentSongPath = null;

	public enum MediaFormat {
		FMT_MEDIAPLAYER, FMT_TIMIDITY, FMT_SOX
	}

	public static volatile MediaFormat mediaBackendFormat = MediaFormat.FMT_MEDIAPLAYER;

	private static volatile int channelMode; // 0 = mono (downmixed), 1 = mono (synthesized), 2 = stereo
	public static volatile int rate;
	public static volatile int buffer;

	public static volatile int MAX_CHANNELS = 32;
	public static final Object channelStateLock = new Object();
	public static final com.xperia64.timidityae.synth.ChannelMixerState mixerState = new com.xperia64.timidityae.synth.ChannelMixerState();
	public static volatile int currsamp = 0;
	public static ArrayList<Integer> programs = new ArrayList<>();
	public static ArrayList<Boolean> custInst = new ArrayList<>();
	private static final String[] extInstLabels = new String[64];
	private static final String[] extInstKeys = new String[64];
	private static final com.xperia64.timidityae.util.SongMixPresetStore.ExternalInstrumentSpec[] extInstSpecs = new com.xperia64.timidityae.util.SongMixPresetStore.ExternalInstrumentSpec[64];
	private static final int[] songOrigPrograms = new int[64];
	private static final int[] songOrigVolumes = new int[64];
	static {
		java.util.Arrays.fill(songOrigPrograms, -1);
		java.util.Arrays.fill(songOrigVolumes, -1);
	}
	public static ArrayList<Integer> volumes = new ArrayList<>();
	public static ArrayList<Boolean> custVol = new ArrayList<>();
	public static ArrayList<Boolean> drums = new ArrayList<>();
	public static ArrayList<Integer> banks = new ArrayList<>();
	public static ArrayList<Boolean> muted = new ArrayList<>();
	public static int[] channelVoices = new int[com.xperia64.timidityae.synth.ChannelMixerState.MAX_SUPPORTED_CHANNELS];
	static {
		ensureChannelState();
	}
	public static volatile String currentLyric = "";
	public static volatile String engineLog = "";
	private static final java.util.ArrayList<byte[]> lyricLines = new java.util.ArrayList<>();
	private static byte[] lyricTail;
	private static final Object lyricLock = new Object();
	private static String lyricPrefix = "";
	public static volatile int exceptional = 0;
	public static volatile int playbackPercentage = 100;
	public static volatile int playbackTempo = 500000;
	public static volatile int tempoCount = 0;
	public static volatile int voice;
	public static volatile int maxvoice = 256;
	public static volatile int keyOffset = 0;

	static volatile boolean dataWritten = false;
	private static volatile SynthesisEngine fluidEngine;
	static final BluetoothStartPauseGuard bluetoothStartPause = new BluetoothStartPauseGuard();
	private static volatile boolean synthPrepared;
	static volatile boolean shouldPlayNow = true;
	static volatile String startupPreset;
	static volatile com.xperia64.timidityae.util.SongMixPresetStore.SongMixPreset startupMixPreset;
	static volatile boolean reloadSeekingInProgress = false;
	static volatile boolean preserveLatencySmoothingOnRelease = false;
	public static volatile boolean readyForSeek = false;
	static volatile boolean startupPresetsCheckPending = false;
	static volatile boolean startupPresetsPending = false;

	public static boolean isStartupPresetsPending() {
		return startupPresetsPending;
	}

	private static String findStartupPreset(String song) { if (song == null || song.isEmpty()) return null;
		boolean compressed = SettingsStorage.compressCfg;
		String preferred = compressed ? ".def.tzf" : ".def.tcf";
		String alternative = compressed ? ".def.tcf" : ".def.tzf";
		if (new File(song + preferred).isFile()) return song + preferred;
		return new File(song + alternative).isFile() ? song + alternative : null;
	}

	/** Immutable mixer solo/mute snapshot bound to a WAV export session (0/0 is a valid snapshot). */
	public static final class ExportMixerSnapshot {
		public final boolean explicit;
		public final long soloMask;
		public final long userMuteMask;

		public ExportMixerSnapshot(boolean explicit, long soloMask, long userMuteMask) {
			this.explicit = explicit;
			this.soloMask = soloMask;
			this.userMuteMask = userMuteMask;
		}
	}

	static final WavOutputController wavOutput = new WavOutputController();

	public static void setPendingExportMixerSnapshot(ExportMixerSnapshot snapshot) {
		wavOutput.setPendingSnapshot(snapshot);
	}

	public static void clearPendingExportMixerSnapshot() {
		wavOutput.clearPendingSnapshot();
	}

	static ExportMixerSnapshot getPendingExportMixerSnapshot() {
		return wavOutput.getPendingSnapshot();
	}

	/** Applies an explicit export mixer snapshot to mixerState and active synth engine. */
	static boolean applyPendingExportMixerSnapshotIfPresent() {
		ExportMixerSnapshot snap = wavOutput.getPendingSnapshot();
		if (snap == null || !snap.explicit) return false;
		restoreChannelMuteSoloMasks(snap.soloMask, snap.userMuteMask);
		return true;
	}

	/**
	 * Called by engines such as FluidSynth after native player open/reset and before
	 * the first audio frame is rendered. Applies any pending WAV export mixer snapshot
	 * and releases the render gate when no startup preset is waiting.
	 */
	public static void onEnginePlayerOpenedBeforeRender() {
		if (!isWritingWav()) return;
		applyPendingExportMixerSnapshotIfPresent();
		if (startupPreset == null && startupMixPreset == null && !reloadSeekingInProgress) {
			shouldPlayNow = true;
		}
	}

	// Called by TiMidity after loading the score and instruments, before rendering its first frame.
	static volatile boolean startupPresetReady;
	@androidx.annotation.Keep
	static boolean readyToRenderSong() {
		readyForSeek = true;
		PlaybackState s = state;
		if (s == STATE_REQSTOP || s == STATE_STOPPING || s == STATE_IDLE || s == STATE_ERROR || s == STATE_UNINIT) {
			return true;
		}
		if (isWritingWav()) {
			applyPendingExportMixerSnapshotIfPresent();
		}
		if ((startupPreset == null && startupMixPreset == null && !reloadSeekingInProgress) || shouldPlayNow) {
			if (isWritingWav()) {
				shouldPlayNow = true;
			}
			return true;
		}
		startupPresetReady = true;
		return false;
	}

	static void finishPresetStartup() { finishPresetStartup(false); }
	static void finishPresetStartup(boolean skipSeekToZero) {
		if (skipSeekToZero && reloadSeekingInProgress) {
			// Reload path: leave shouldPlayNow gated until restoreAfterLoad() finishes seeking.
			return;
		}
		if (isWritingWav()) {
			applyPendingExportMixerSnapshotIfPresent();
		}
		if ((startupPreset != null || startupMixPreset != null) && fluidEngine == null && !isWritingWav()) {
			shouldPlayNow = true;
		} else {
			if (!skipSeekToZero) seekTo(0);
			shouldPlayNow = true;
			waitUntilReady();
		}
	}
	public static volatile String errorReason;
	private static volatile int soxChan = 2;

	public enum PlaybackState {
		STATE_UNINIT, STATE_IDLE, STATE_LOADING, STATE_PLAYING, STATE_PAUSING,
		STATE_PAUSED, STATE_RESUMING, STATE_SEEKING, STATE_REQSTOP, STATE_STOPPING,
		STATE_ERROR
	}

	public static volatile PlaybackState state = STATE_UNINIT;

	public static boolean isActive() {
		PlaybackState s = state;
		return s == STATE_PLAYING || s == STATE_PAUSING || s == STATE_PAUSED
				|| s == STATE_RESUMING || s == STATE_SEEKING;
	}

	public static boolean isUsingFluidSynth() {
		return fluidEngine != null;
	}

	private static volatile boolean timidityPausedSeekPending = false;
	private static volatile boolean pauseAfterSeek = false;

	public static synchronized void requestPauseAfterSeek() {
		if (state == STATE_SEEKING) {
			pauseAfterSeek = true;
		} else if (state == STATE_PLAYING) {
			pause();
		}
	}

	public static synchronized void cancelPauseAfterSeek() {
		pauseAfterSeek = false;
		if (state == STATE_PAUSED) {
			pause();
		}
	}

	public static boolean isReadyToRenderSong() {
		if (!shouldPlayNow) {
			if (isWritingWav() && startupPreset == null && startupMixPreset == null && !reloadSeekingInProgress) {
				applyPendingExportMixerSnapshotIfPresent();
				shouldPlayNow = true;
				return true;
			}
			startupPresetReady = true;
			return false;
		}
		return true;
	}

	public static void pause() {
		final boolean resuming;
		final MediaFormat fmt;
		final boolean waitSeekFlush;
		final int preEpoch;
		final long resumeSerial;
		synchronized (JNIHandler.class) {
			if (state == STATE_PAUSED) {
				resuming = true;
				fmt = mediaBackendFormat;
				resumeSerial = playbackSerial.get();
				pauseAfterSeek = false;
				pausedSeekTargetMs = -1L;
				if (fmt == MediaFormat.FMT_TIMIDITY) {
					waitSeekFlush = (fluidEngine == null && timidityPausedSeekPending);
					timidityPausedSeekPending = false;
					preEpoch = trackClockEpoch.get();
					if (fluidEngine == null) controlTimidity(Constants.jni_tim_continue, 0);
					state = (!waitSeekFlush || isWritingWav()) ? STATE_PLAYING : STATE_RESUMING;
				} else {
					waitSeekFlush = false;
					preEpoch = 0;
				}
			} else if (state == STATE_PLAYING) {
				resuming = false;
				fmt = mediaBackendFormat;
				resumeSerial = playbackSerial.get();
				waitSeekFlush = false;
				preEpoch = 0;
				state = STATE_PAUSED;
			} else {
				return;
			}
		}
		if (resuming) {
			switch (fmt) {
				case FMT_MEDIAPLAYER:
					synchronized (mediaPlayerLock) {
						MediaPlayer mp = mMediaPlayer;
						if (mp != null) {
							try {
								mp.start();
							} catch (IllegalStateException ignored) {}
						}
					}
					synchronized (JNIHandler.class) {
						if (playbackSerial.get() == resumeSerial && state == STATE_PAUSED) {
							state = STATE_PLAYING;
						}
					}
					notifyStateSignal();
					break;
				case FMT_SOX:
					synchronized (JNIHandler.class) {
						if (playbackSerial.get() == resumeSerial && state == STATE_PAUSED) {
							state = STATE_PLAYING;
						}
					}
					notifyStateSignal();
					break;
				case FMT_TIMIDITY:
					if (waitSeekFlush && !isWritingWav()) {
						long deadline = SystemClock.uptimeMillis() + 100L;
						while (trackClockEpoch.get() == preEpoch) {
							PlaybackState cur = state;
							if (playbackSerial.get() != resumeSerial
									|| (cur != STATE_RESUMING && cur != STATE_PAUSED)) {
								break;
							}
							long remaining = deadline - SystemClock.uptimeMillis();
							if (remaining <= 0L) break;
							if (!awaitStateSignal(Math.min(5L, remaining))) {
								break;
							}
						}
					}
					synchronized (JNIHandler.class) {
						if (playbackSerial.get() == resumeSerial
								&& (state == STATE_RESUMING || state == STATE_PAUSED)) {
							state = STATE_PLAYING;
						}
					}
					notifyStateSignal();
					break;
			}
		} else {
			switch (fmt) {
				case FMT_MEDIAPLAYER:
					synchronized (mediaPlayerLock) {
						MediaPlayer mp = mMediaPlayer;
						if (mp != null) {
							try {
								int pos = mp.getCurrentPosition();
								if (pos >= 0) currTime = pos;
								mp.pause();
							} catch (IllegalStateException ignored) {}
						}
					}
					notifyStateSignal();
					break;
				case FMT_SOX:
					synchronized (audioTrackLock) {
						if (mAudioTrack != null) {
							try {
								mAudioTrack.pause();
							} catch (Exception e) {
								Log.w(TAG, "SoX AudioTrack.pause failed", e);
							}
						}
					}
					notifyStateSignal();
					break;
				case FMT_TIMIDITY:
					synchronized (JNIHandler.class) {
						if (playbackSerial.get() == resumeSerial && state == STATE_PAUSED && fluidEngine == null) {
							controlTimidity(Constants.jni_tim_pause, 0);
						}
					}
					if (!isWritingWav()) {
						synchronized (audioTrackLock) {
							if (mAudioTrack != null) {
								try {
									mAudioTrack.pause();
								} catch (Exception e) {
									Log.w(TAG, "AudioTrack.pause failed", e);
								}
							}
						}
					}
					notifyStateSignal();
					break;
			}
		}
	}

	private static boolean isWritingWav() {
		return wavOutput.isWriting();
	}

	public static boolean isExportingWav() {
		return isWritingWav();
	}

	private static volatile boolean audioDucked = false;
	private static final java.util.concurrent.atomic.AtomicLong playbackSerial = new java.util.concurrent.atomic.AtomicLong();
	private static long audioTrackOwnerSerial = 0L;

	public static void setAudioDucked(boolean ducked) {
		float gain = ducked ? 0.2f : 1.0f;
		synchronized (audioTrackLock) {
			audioDucked = ducked;
			AudioTrack t = mAudioTrack;
			if (t != null) {
				try {
					t.setVolume(gain);
				} catch (Exception ignored) {}
			}
		}
		synchronized (mediaPlayerLock) {
			MediaPlayer mp = mMediaPlayer;
			if (mp != null) {
				try {
					mp.setVolume(gain, gain);
				} catch (IllegalStateException ignored) {}
			}
		}
	}

	public static void stop() {
		MediaFormat stopFmt;
		synchronized (JNIHandler.class) {
			PlaybackState cur = state;
			if (cur == STATE_UNINIT || cur == STATE_IDLE) return;
			if (cur == STATE_ERROR && (mediaBackendFormat == MediaFormat.FMT_MEDIAPLAYER || !playbackWorkerAlive())) {
				return;
			}
			timidityPausedSeekPending = false;
			startupPresetsCheckPending = false;
			startupPresetsPending = false;
			readyForSeek = false;
			shouldPlayNow = true;
			state = STATE_REQSTOP;
			stopFmt = mediaBackendFormat;
			if (stopFmt == MediaFormat.FMT_SOX) {
				soxStop();
			} else if (stopFmt == MediaFormat.FMT_TIMIDITY) {
				if (fluidEngine != null) {
					fluidEngine.stop();
				} else {
					controlTimidity(Constants.jni_tim_stop, 0);
				}
			}
		}
		notifyStateSignal();
		switch (stopFmt) {
			case FMT_MEDIAPLAYER:
				synchronized (mediaPlayerLock) {
					MediaPlayer mp = mMediaPlayer;
					if (mp != null) {
						mp.setOnCompletionListener(null);
						try {
							mp.stop();
						} catch (IllegalStateException ignored) {}
					}
				}
				synchronized (JNIHandler.class) {
					if (state == STATE_REQSTOP) state = STATE_IDLE;
				}
				notifyStateSignal();
				break;
			case FMT_SOX:
			case FMT_TIMIDITY:
				pauseAndFlushTrack();
				break;
		}
	}

	private static void pauseAndFlushTrack() {
		synchronized (audioTrackLock) {
			AudioTrack t = mAudioTrack;
			if (t != null) {
				try {
					t.pause();
					t.flush();
				} catch (IllegalStateException ignored) {}
			}
		}
	}

	private static final Object seekLock = new Object();
	private static final Object stateSignal = new Object();
	private static final Object mediaPlayerLock = new Object();
	private static final java.util.concurrent.atomic.AtomicLong seekEpoch = new java.util.concurrent.atomic.AtomicLong();
	private static volatile PlaybackState pendingSeekRestoreState = PlaybackState.STATE_PLAYING;

	public static void releaseMediaPlayer() {
		synchronized (mediaPlayerLock) {
			MediaPlayer mp = mMediaPlayer;
			mMediaPlayer = null;
			if (mp != null) {
				try {
					mp.setOnCompletionListener(null);
					mp.setOnPreparedListener(null);
					mp.setOnErrorListener(null);
					mp.stop();
				} catch (Throwable ignored) {}
				try {
					mp.release();
				} catch (Throwable ignored) {}
			}
		}
	}

	private static void notifyStateSignal() {
		synchronized (stateSignal) {
			stateSignal.notifyAll();
		}
	}

	private static boolean awaitStateSignal(long timeoutMs) {
		synchronized (stateSignal) {
			try {
				stateSignal.wait(timeoutMs);
				return true;
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			}
		}
	}

	public static void seekTo(int time) {
		boolean waitReadyOutsideLock = false;
		boolean shouldPause = false;
		long mySeekSerial = 0L;
		long mySeekEpoch = 0L;
		PlaybackState restoreState = STATE_PLAYING;
		synchronized (seekLock) {
			PlaybackState oldstate;
			MediaFormat fmt;
			synchronized (JNIHandler.class) {
				oldstate = state;
				fmt = mediaBackendFormat;
				if (oldstate == STATE_PLAYING || oldstate == STATE_PAUSED) {
					restoreState = oldstate;
					if (fmt == MediaFormat.FMT_SOX || fmt == MediaFormat.FMT_TIMIDITY) {
						pendingSeekRestoreState = oldstate;
						state = STATE_SEEKING;
					}
				} else if (oldstate == STATE_SEEKING
						&& (fmt == MediaFormat.FMT_SOX || fmt == MediaFormat.FMT_TIMIDITY)) {
					restoreState = pendingSeekRestoreState;
				} else {
					return;
				}
				mySeekSerial = playbackSerial.get();
				mySeekEpoch = seekEpoch.incrementAndGet();
			}
			switch (fmt) {
				case FMT_MEDIAPLAYER:
					synchronized (mediaPlayerLock) {
						MediaPlayer mp = mMediaPlayer;
						if (mp != null) {
							int clamped = Math.max(0, maxTime > 0 ? Math.min(maxTime, time) : time);
							currTime = clamped;
							pausedSeekTargetMs = (restoreState == STATE_PAUSED) ? clamped : -1L;
							try {
								mp.seekTo(clamped);
							} catch (IllegalStateException ignored) {}
						}
					}
					break;
				case FMT_SOX:
					trackClockEpoch.incrementAndGet();
					pausedSeekTargetMs = (restoreState == STATE_PAUSED) ? Math.max(0L, (long) time * 1000L) : -1L;
					soxSeek(time);
					if (restoreState == STATE_PAUSED) {
						flushTrack();
					}
					synchronized (JNIHandler.class) {
						if (playbackSerial.get() == mySeekSerial && seekEpoch.get() == mySeekEpoch) {
							if (state == STATE_SEEKING) state = restoreState;
							if (pauseAfterSeek) {
								pauseAfterSeek = false;
								if (state == STATE_PLAYING) shouldPause = true;
							}
						}
					}
					break;
				case FMT_TIMIDITY:
					trackClockEpoch.incrementAndGet();
					pausedSeekTargetMs = (restoreState == STATE_PAUSED) ? Math.max(0L, (long) time * 1000L) : -1L;
					if (fluidEngine != null) {
						fluidEngine.seekTo(time);
					} else {
						if (restoreState == STATE_PAUSED) {
							timidityPausedSeekPending = true;
							flushTrack();
						}
						controlTimidity(Constants.jni_tim_jump, time);
						waitReadyOutsideLock = !onMainThread();
					}
					if (!waitReadyOutsideLock) {
						synchronized (JNIHandler.class) {
							if (playbackSerial.get() == mySeekSerial && seekEpoch.get() == mySeekEpoch) {
								if (state == STATE_SEEKING) state = restoreState;
								if (pauseAfterSeek) {
									pauseAfterSeek = false;
									if (state == STATE_PLAYING) shouldPause = true;
								}
							}
						}
					}
					break;
			}
		}
		if (waitReadyOutsideLock) {
			waitUntilReady();
			synchronized (seekLock) {
				synchronized (JNIHandler.class) {
					if (playbackSerial.get() == mySeekSerial && seekEpoch.get() == mySeekEpoch) {
						if (state == STATE_SEEKING) state = restoreState;
						if (pauseAfterSeek) {
							pauseAfterSeek = false;
							if (state == STATE_PLAYING) shouldPause = true;
						}
					}
				}
			}
			notifyStateSignal();
		}
		if (shouldPause) {
			pause();
		}
	}

	private static final String TAG = "JNIHandler";
	private static final long WAIT_READY_TIMEOUT_MS = 30000L;
	private static final long WAIT_STABLE_TIMEOUT_MS = 15000L;
	private static final long WAIT_STOP_TIMEOUT_MS = 20000L;
	static boolean playbackWorkerAlive() {
		Thread t = playThread;
		return t != null && t.isAlive();
	}

	private static boolean onMainThread() {
		return Looper.myLooper() == Looper.getMainLooper();
	}

	public static void waitUntilReady() {
		waitUntilReady(10);
	}

	public static void waitUntilReady(int interval) {
		if (mediaBackendFormat != MediaFormat.FMT_TIMIDITY || fluidEngine != null) {
			return;
		}
		final long deadline = SystemClock.uptimeMillis() + WAIT_READY_TIMEOUT_MS;
		while (!timidityReady()) {
			PlaybackState s = state;
			if (s == STATE_REQSTOP || s == STATE_STOPPING || s == STATE_IDLE
					|| s == STATE_ERROR || s == STATE_UNINIT) {
				return;
			}
			if (SystemClock.uptimeMillis() >= deadline) {
				Log.w(TAG, "timidityReady() still false after " + WAIT_READY_TIMEOUT_MS + " ms; continuing");
				return;
			}
			try {
				Thread.sleep(interval);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return;
			}
		}
	}

	public static void waitForStop() {
		waitForStop(10);
	}

	/**
	 * Waits for the current song to finish (supports MediaPlayer, TiMidity++,
	 * FluidSynth, and SoX). Fixes the 0-ms playlist skip bug on FMT_MEDIAPLAYER.
	 */
	public static void waitForPlaybackEnd() {
		long serial = playbackSerial.get();
		if (mediaBackendFormat == MediaFormat.FMT_MEDIAPLAYER) {
			while (serial == playbackSerial.get() && state != STATE_IDLE && state != STATE_ERROR && state != STATE_UNINIT) {
				if (!awaitStateSignal(500L)) return;
			}
			return;
		}
		try {
			Thread t = playThread;
			if (t != null) {
				// Never impose an artificial 30-minute cutoff on long concerts or paused playback.
				t.join();
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	public static void waitForStop(int interval) {
		if (mediaBackendFormat == MediaFormat.FMT_MEDIAPLAYER) {
			final long deadline = SystemClock.uptimeMillis() + WAIT_STOP_TIMEOUT_MS;
			while (state != STATE_IDLE && state != STATE_ERROR && state != STATE_UNINIT) {
				if (SystemClock.uptimeMillis() >= deadline) {
					Log.w(TAG, "state still " + state + " after " + WAIT_STOP_TIMEOUT_MS + " ms; continuing");
					return;
				}
				try {
					Thread.sleep(interval);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					return;
				}
			}
		} else {
			try {
				Thread t = playThread;
				if (t != null) {
					t.join(WAIT_STOP_TIMEOUT_MS);
					if (t.isAlive()) {
						Log.w(TAG, "play thread still alive after " + WAIT_STOP_TIMEOUT_MS + " ms; continuing");
					}
				}
				synchronized (JNIHandler.class) {
					if ((t == null || !t.isAlive()) && state == STATE_REQSTOP) {
						state = STATE_IDLE;
						notifyStateSignal();
					}
				}
			} catch (InterruptedException e1) {
				Thread.currentThread().interrupt();
			}
		}
	}

	public static void waitForStable() {
		waitForStable(10);
	}

	private static void waitForStable(int interval) {
		final long deadline = SystemClock.uptimeMillis() + WAIT_STABLE_TIMEOUT_MS;
		while (state != STATE_IDLE && state != STATE_PAUSED && state != STATE_PLAYING
				&& state != STATE_ERROR && state != STATE_UNINIT) {
			if (SystemClock.uptimeMillis() >= deadline) {
				Log.w(TAG, "state still " + state + " after " + WAIT_STABLE_TIMEOUT_MS + " ms; continuing");
				return;
			}
			try {
				Thread.sleep(interval);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return;
			}
		}
	}

	public static boolean setupOutputFile(String filename) {
		return wavOutput.setupFile(filename, (channelMode < 2), rate);
	}

	public static boolean setupOutputFile(android.os.ParcelFileDescriptor pfd) {
		return wavOutput.setupPfd(pfd, (channelMode < 2), rate);
	}

	public static boolean setupOutputFile(File stagingDir, boolean targetHadExistingContent,
										  WavWriter.StagedCommitter committer) {
		return wavOutput.setupStaged(stagingDir, (channelMode < 2), rate, targetHadExistingContent, committer);
	}

	static boolean closeOutputPfd() {
		return wavOutput.closePfd();
	}

	static void abortOutputFile() {
		wavOutput.abort();
	}

	static boolean finishWavOutput(WavWriter w, PlaybackState endState, boolean keepPartial) {
		return WavOutputController.finishWriter(w, endState, keepPartial);
	}

	private static volatile int lastOutRate = 0;
	private static volatile int lastOutChannels = 0;
	private static volatile int lastOutBuffer = 0;

	private static void rememberOutput(int outRate, int outChannels, int outBuffer) {
		AudioTap.configure(outRate, outChannels, outBuffer);
		lastOutRate = outRate;
		lastOutChannels = outChannels;
		lastOutBuffer = outBuffer;
	}

	private static AudioTrack buildAudioTrack(int outRate, int outChannels, int requestedBuf) {
		int ch = (outChannels == 2) ? 2 : 1;
		if (outRate <= 0) outRate = 48000;
		int chMask = ch == 2 ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO;
		int minBuf = AudioTrack.getMinBufferSize(outRate, chMask, AudioFormat.ENCODING_PCM_FLOAT);
		int frame = ch * 4;
		int floatRequested = requestedBuf > 0 ? Math.min(requestedBuf, 1 << 19) * 2 : 0;
		int buf = Math.max(floatRequested, minBuf > 0 ? minBuf : 16384);
		buf = ((buf + frame - 1) / frame) * frame;
		AudioAttributes attrs = mAudioAttributes;
		if (attrs == null) {
			attrs = new AudioAttributes.Builder()
					.setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
					.setUsage(AudioAttributes.USAGE_MEDIA)
					.build();
			mAudioAttributes = attrs;
		}
		AudioTrack.Builder builder = new AudioTrack.Builder()
				.setAudioAttributes(attrs)
				.setAudioFormat(new AudioFormat.Builder()
						.setChannelMask(chMask)
						.setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
						.setSampleRate(outRate)
						.build())
				.setBufferSizeInBytes(buf)
				.setTransferMode(AudioTrack.MODE_STREAM);
		if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
			builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_POWER_SAVING);
		}
		return builder.build();
	}

	private static void releaseAudioTrack(boolean drain) {
		AudioTrack old;
		synchronized (audioTrackLock) {
			old = mAudioTrack;
			mAudioTrack = null;
			headTrack = null;
			audioTrackOwnerSerial = 0L;
		}
		if (old != null) {
			try {
				if (drain) {
					old.stop();
				} else {
					old.pause();
					old.flush();
					old.stop();
				}
			} catch (IllegalStateException ignored) {}
			try {
				old.release();
			} catch (Exception ignored) {}
			if (!preserveLatencySmoothingOnRelease) AudioLatencyMonitor.resetSmoothing();
		}
	}

	/** Rebuilds the stream ONLY after ERROR_DEAD_OBJECT while actively playing. */
	private static boolean recreateOutput() {
		synchronized (audioTrackLock) {
			if (state != STATE_PLAYING || lastOutRate <= 0 || lastOutChannels <= 0) return false;
			AudioTrack old = mAudioTrack;
			AudioTrack fresh = null;
			try {
				fresh = buildAudioTrack(lastOutRate, lastOutChannels, lastOutBuffer);
				if (fresh.getState() != AudioTrack.STATE_INITIALIZED) {
					fresh.release();
					return false;
				}
				if (audioDucked) {
					try { fresh.setVolume(0.2f); } catch (Exception ignored) {}
				}
				if (old != null) {
					long prevLast = (headTrack == old) ? headCounter.last() : 0L;
					long oldHead = safePlaybackHeadFrames(old);
					if (oldHead == 0L && prevLast > 0L) oldHead = prevLast;
					if (oldHead < flushResidualHeadFrames) {
						flushResidualHeadFrames = 0L;
					}
					trackFramesPrior += Math.max(0L, oldHead - flushResidualHeadFrames);
					flushResidualHeadFrames = 0L;
				}
				mAudioTrack = fresh;
				headTrack = fresh;
				headCounter.reset();
				AudioTap.reset(trackFramesPrior);
				AudioLatencyMonitor.resetSmoothing();
				armFadeIn();
			} catch (Throwable e) {
				if (fresh != null && mAudioTrack != fresh) {
					try { fresh.release(); } catch (Exception ignored) {}
				}
				Log.w(TAG, "recreateOutput failed", e);
				return false;
			}
			if (old != null) {
				try {
					old.pause();
					old.flush();
					old.release();
				} catch (Exception ignored) {}
			}
			return true;
		}
	}

	private static final ThreadLocal<float[]> fadeScratch = new ThreadLocal<>();
	private static final ThreadLocal<float[]> eqScratch = new ThreadLocal<>();
	private static final ThreadLocal<float[]> pcmFloatScratch = new ThreadLocal<>();
	private static volatile int deadObjectRetries = 0;

	/** Complete-write loop for native 32-bit float PCM with 4 ms anti-click fade-in and dead-object recovery. */
	private static void writeOutput(float[] data, int off, int len) {
		int pos = off;
		int rem = len;
		int zeroRetries = 0;
		while (rem > 0 && state != STATE_REQSTOP && state != STATE_STOPPING
				&& state != STATE_IDLE && state != STATE_SEEKING && state != STATE_ERROR) {
			AudioTrack t = mAudioTrack;
			if (t == null) return;
			ensureTrackPlaying(t);
			try {
				int channels = Math.max(1, lastOutChannels);
				int generation = AudioTap.generation();
				int maxChunkFrames = AudioTap.hasConsumers() ? 1024 : 4096;
				int chunk = Math.min(rem, maxChunkFrames * channels);
				int fadeRem = fadeInFramesRemaining;
				float[] writeBuf = data;
				int writeOff = pos;
				if (PlaybackEqualizer.global().isAudiblyActive() && chunk >= channels) {
					float[] eqBuf = eqScratch.get();
					if (eqBuf == null || eqBuf.length < chunk) {
						eqBuf = new float[chunk];
						eqScratch.set(eqBuf);
					}
					int eqRate = lastOutRate > 0 ? lastOutRate : (rate > 0 ? rate : 48000);
					if (PlaybackEqualizer.global().process(writeBuf, writeOff, eqBuf, 0, chunk, channels, eqRate)) {
						writeBuf = eqBuf;
						writeOff = 0;
					}
				}
				if (fadeRem > 0 && chunk >= channels) {
					int chunkFrames = chunk / channels;
					int applyFrames = Math.min(chunkFrames, fadeRem);
					int total = Math.max(1, fadeInFramesTotal);
					int startDone = total - fadeRem;
					float[] scratch = fadeScratch.get();
					if (scratch == null || scratch.length < chunk) {
						scratch = new float[chunk];
						fadeScratch.set(scratch);
					}
					System.arraycopy(writeBuf, writeOff, scratch, 0, chunk);
					for (int f = 0; f < applyFrames; f++) {
						float frac = (float) (startDone + f + 1) / (float) total;
						float g = 0.5f - 0.5f * (float) Math.cos(Math.PI * frac);
						int base = f * channels;
						for (int c = 0; c < channels; c++) {
							scratch[base + c] *= g;
						}
					}
					writeBuf = scratch;
					writeOff = 0;
				}
				int written = t.write(writeBuf, writeOff, chunk, AudioTrack.WRITE_BLOCKING);
				if (written > 0) {
					zeroRetries = 0;
					deadObjectRetries = 0;
					if (fadeRem > 0) {
						fadeInFramesRemaining = Math.max(0, fadeRem - (written / channels));
					}
					synchronized (audioTrackLock) {
						if (mAudioTrack == t && generation == AudioTap.generation())
							AudioTap.appendIfObserved(writeBuf, writeOff, written, channels);
					}
					pos += written;
					rem -= written;
				} else if (written == AudioTrack.ERROR_DEAD_OBJECT) {
					zeroRetries = 0;
					if (state != STATE_PLAYING) return;
					deadObjectRetries++;
					if (deadObjectRetries > 3) {
						Log.e(TAG, "AudioTrack ERROR_DEAD_OBJECT retry limit exceeded");
						errorReason = "Audio output disconnected";
						state = STATE_ERROR;
						notifyStateSignal();
						return;
					}
					if (!recreateOutput()) {
						if (state == STATE_PLAYING && deadObjectRetries >= 3) {
							Log.e(TAG, "AudioTrack recreate failed after retries");
							errorReason = "Audio output disconnected";
							state = STATE_ERROR;
							notifyStateSignal();
						} else if (state == STATE_PLAYING) {
							try {
								Thread.sleep(20);
							} catch (InterruptedException e) {
								Thread.currentThread().interrupt();
							}
						}
						return;
					}
					try {
						Thread.sleep(20);
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						return;
					}
				} else if (state == STATE_PAUSED) {
					zeroRetries = 0;
					if (!awaitStateSignal(250L)) return;
				} else if (written == 0 && zeroRetries < 8) {
					zeroRetries++;
					try {
						Thread.sleep(5);
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						return;
					}
				} else {
					if (written < 0) {
						Log.e(TAG, "AudioTrack write error: " + written);
						errorReason = "Audio output error (" + written + ")";
						state = STATE_ERROR;
						notifyStateSignal();
					}
					return;
				}
			} catch (IllegalStateException ignored) {
				return;
			}
		}
	}

	/** Starts the output only once synthesized audio is ready, avoiding an
	 * immediate empty-buffer underrun while the song/font is still loading. */
	private static void ensureTrackPlaying(AudioTrack t) {
		if (t == null) return;
		try {
			if (state == STATE_PLAYING && t.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
				t.play();
				bluetoothStartPause.outputStarted(SystemClock.elapsedRealtime());
			}
		} catch (IllegalStateException ignored) { }
	}

	private static void writeOutput(byte[] data, int off, int len) {
		int samples = len / 2;
		if (samples <= 0) return;
		float[] f = pcmFloatScratch.get();
		if (f == null || f.length < samples) {
			f = new float[samples];
			pcmFloatScratch.set(f);
		}
		for (int i = 0, p = off; i < samples; i++, p += 2) {
			short s = (short) ((data[p] & 0xff) | (data[p + 1] << 8));
			f[i] = s * (1.0f / 32768.0f);
		}
		writeOutput(f, 0, samples);
	}

	private static void writeOutput(short[] data, int off, int len) {
		if (len <= 0) return;
		float[] f = pcmFloatScratch.get();
		if (f == null || f.length < len) {
			f = new float[len];
			pcmFloatScratch.set(f);
		}
		for (int i = 0; i < len; i++) {
			f[i] = data[off + i] * (1.0f / 32768.0f);
		}
		writeOutput(f, 0, len);
	}

	private static final ThreadLocal<byte[]> monoScratch = new ThreadLocal<>();
	private static final int[] visualVoices = new int[32];

	// Sample MIDI state on the synthesis thread, before this block enters the output queue.
	private static void captureVisualVoices() {
		if (!AudioTap.hasConsumers()) return;
		if (AudioTap.needsVoices(rate)) {
			fetchChannelActivity(visualVoices);
			AudioTap.recordVoices(visualVoices);
		}
	}

	@SuppressWarnings("unused")
	public static void buffit(byte[] data, int length) {
		if (data == null || length <= 0) return; length = Math.min(length, data.length);
		boolean writingWav = isWritingWav();
		if (shouldPlayNow) {
			dataWritten = true;
			if (!writingWav) captureVisualVoices();
			if (channelMode == 0) {
				int frames = length / 4;
				if (frames <= 0) return;
				int monoLen = frames * 2;
				byte[] mono = monoScratch.get();
				if (mono == null || mono.length < monoLen) {
					mono = new byte[monoLen];
					monoScratch.set(mono);
				}
				for (int i = 0; i < frames; ++i) {
					int left = (data[i * 4 + 1] << 8) | (data[i * 4] & 0xff);
					int right = (data[i * 4 + 3] << 8) | (data[i * 4 + 2] & 0xff);
					int avg = (left + right + 1) >> 1;
					mono[i * 2 + 1] = (byte) ((avg >> 8) & 0xff);
					mono[i * 2] = (byte) (avg & 0xff);
				}
				if (writingWav) {
					try {
						wavOutput.writePcm(mono, 0, monoLen);
					} catch (IOException e) {
						Log.e(TAG, "WavWriter mono write failed", e);
						errorReason = "WAV output failed";
						state = PlaybackState.STATE_ERROR;
						notifyStateSignal();
						if (isUsingFluidSynth()) { SynthesisEngine eng = fluidEngine; if (eng != null) eng.stop(); } else { controlTimidity(Constants.jni_tim_stop, 0); }
					}
				} else {
					writeOutput(mono, 0, monoLen);
				}
			} else {
				if (writingWav) {
					try {
						wavOutput.writePcm(data, 0, length);
					} catch (IOException e) {
						Log.e(TAG, "WavWriter write failed", e);
						errorReason = "WAV output failed";
						state = PlaybackState.STATE_ERROR;
						notifyStateSignal();
						if (isUsingFluidSynth()) { SynthesisEngine eng = fluidEngine; if (eng != null) eng.stop(); } else { controlTimidity(Constants.jni_tim_stop, 0); }
					}
				} else {
					if (data == null || length <= 0) return; writeOutput(data, 0, Math.min(length, data.length));
				}
			}
		}
	}

	private static final ThreadLocal<byte[]> s16Scratch = new ThreadLocal<>();
	private static final ThreadLocal<float[]> monoFloatScratch = new ThreadLocal<>();
	private static final ThreadLocal<int[]> ditherRng = new ThreadLocal<int[]>() {
		@Override protected int[] initialValue() { return new int[]{ 0x2468ACE1 }; }
	};

	/**
	 * Native 32-bit float output path shared by TiMidity++ (PE_FLOAT) and FluidSynth.
	 * Writes float32 directly to ENCODING_PCM_FLOAT AudioTrack, or applies TPDF dither
	 * when exporting 16-bit WAV.
	 */
	@androidx.annotation.Keep
	@SuppressWarnings("unused")
	public static void outputFloat(float[] data, int frames, int channels) {
		if (data == null || frames <= 0) return;
		int ch = (channels == 1) ? 1 : 2;
		frames = Math.min(frames, data.length / ch);
		if (frames <= 0) return;
		if (!shouldPlayNow) return;
		dataWritten = true;
		boolean writingWav = isWritingWav();
		if (!writingWav) captureVisualVoices();
		float[] src = data;
		int srcCh = ch;
		if (channelMode == 0 && ch == 2) {
			float[] mono = monoFloatScratch.get();
			if (mono == null || mono.length < frames) {
				mono = new float[frames];
				monoFloatScratch.set(mono);
			}
			for (int i = 0, s = 0; i < frames; i++, s += 2) {
				mono[i] = 0.5f * (data[s] + data[s + 1]);
			}
			src = mono;
			srcCh = 1;
		}
		int totalSamples = frames * srcCh;
		if (writingWav) {
			int bytes = totalSamples * 2;
			byte[] wavBuf = s16Scratch.get();
			if (wavBuf == null || wavBuf.length < bytes) {
				wavBuf = new byte[bytes];
				s16Scratch.set(wavBuf);
			}
			int[] rngBox = ditherRng.get();
			int rng = rngBox[0];
			for (int i = 0, o = 0; i < totalSamples; i++) {
				rng ^= rng << 13; rng ^= rng >>> 17; rng ^= rng << 5;
				float r1 = (rng >>> 8) * (1.0f / 16777216.0f);
				rng ^= rng << 13; rng ^= rng >>> 17; rng ^= rng << 5;
				float r2 = (rng >>> 8) * (1.0f / 16777216.0f);
				float x = src[i];
				if (x > 1.0f) x = 1.0f;
				else if (x < -1.0f) x = -1.0f;
				int v = Math.round(x * 32767.0f + (r1 - r2));
				if (v > 32767) v = 32767;
				else if (v < -32768) v = -32768;
				wavBuf[o++] = (byte) (v & 0xff);
				wavBuf[o++] = (byte) ((v >> 8) & 0xff);
			}
			rngBox[0] = rng;
			try {
				wavOutput.writePcm(wavBuf, 0, bytes);
			} catch (IOException e) {
				Log.e(TAG, "WavWriter float write failed", e);
				errorReason = "WAV output failed";
				state = PlaybackState.STATE_ERROR;
				notifyStateSignal();
				if (isUsingFluidSynth()) { SynthesisEngine eng = fluidEngine; if (eng != null) eng.stop(); } else { controlTimidity(Constants.jni_tim_stop, 0); }
			}
		} else {
			writeOutput(src, 0, totalSamples);
		}
	}

	/**
	 * Direct short[] stereo path for FluidSynth live playback (avoids byte[] repack),
	 * falling back to buffit() for mono downmix or WAV export.
	 */
	public static void outputS16(short[] data, int frames) {
		if (data == null || frames <= 0) return; frames = Math.min(frames, data.length / 2); if (frames <= 0) return;
		if (!shouldPlayNow) return;
		dataWritten = true;
		boolean writingWav = isWritingWav();
		if (channelMode == 2 && !writingWav) {
			int samples = frames * 2;
			if (shouldPlayNow) {
				captureVisualVoices();
				writeOutput(data, 0, samples);
			}
			return;
		}
		int bytes = frames * 4;
		byte[] scratch = s16Scratch.get();
		if (scratch == null || scratch.length < bytes) {
			scratch = new byte[bytes];
			s16Scratch.set(scratch);
		}
		int o = 0;
		for (int i = 0, s = 0; i < frames; i++, s += 2) {
			int l = data[s];
			int r = data[s + 1];
			scratch[o++] = (byte) (l & 0xff);
			scratch[o++] = (byte) ((l >> 8) & 0xff);
			scratch[o++] = (byte) (r & 0xff);
			scratch[o++] = (byte) ((r >> 8) & 0xff);
		}
		buffit(scratch, bytes);
	}

	@SuppressWarnings("unused")
	private static void buffsox(float[] data, int length) {
		if (data == null || length <= 0) return; writeOutput(data, 0, Math.min(length, data.length));
		while (state == STATE_PAUSED) {
			if (!awaitStateSignal(250L)) break;
		}
	}

	private static AudioAttributes mAudioAttributes;
	private static final Object initLock = new Object();
	public static Object getInitLock() { return initLock; }

	public static int init(String path, String file, int mono, int resamp, int b, int r, boolean preserveSilence, boolean reloading, boolean freeInsts, int verbosity, int v) {
		synchronized (initLock) {
		if (state == STATE_UNINIT) { if (path == null) path = ""; if (file == null) file = "";
			mAudioAttributes = new AudioAttributes.Builder()
					.setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
					.setUsage(AudioAttributes.USAGE_MEDIA)
					.build();
			int safeResamp = (resamp >= 0 && resamp < Globals.sampls.length) ? resamp : 0;
			Log.i(TAG, String.format(Locale.US, "Opening Timidity: Path=%s cfg=%s resample=%s mono=%d buffer=%d rate=%d",
					path, file, Globals.sampls[safeResamp], mono, b, r));
			resetChannelArrays();
			channelMode = mono;
			rate = r > 0 ? r : 44100;
			buffer = b > 0 ? b : SettingsStorage.recommendedBufferSize(rate, mono == 2);
			if (mMediaPlayer == null)
				mMediaPlayer = new MediaPlayer();

			Context appContext = TimidityApplication.appContext();
			PlaybackEqualizer.restore(appContext);
			PlaybackEqualizer.resetState();
			SynthesisEngine prevEngine = fluidEngine;
			SynthesisEngine chosen = (appContext == null) ? null : EngineManager.active(appContext);
			SynthesisEngine nextFluid = (chosen != null && EngineManager.ID_FLUIDSYNTH.equals(chosen.id())
					&& chosen.isAvailable()) ? chosen : null;
			if (prevEngine instanceof com.xperia64.timidityae.synth.FluidSynthSynthesisEngine && prevEngine != nextFluid) {
				((com.xperia64.timidityae.synth.FluidSynthSynthesisEngine) prevEngine).release();
			}
			fluidEngine = nextFluid;
			if (fluidEngine != null && channelMode == 1) {
				channelMode = 0;
			}
			int code;
			if (fluidEngine != null) {
				fluidEngine.setReverbReturn(freeverbReturn(appContext));
				code = fluidEngine.init(path, file, channelMode, safeResamp, buffer, rate, preserveSilence,
						reloading, freeInsts, verbosity, v);
				soxInit(reloading ? 1 : 0, rate);
				if (code != 0) fluidEngine = null;
				Log.i(TAG, "FluidSynth init returned " + code + " for " + path + file);
			} else {
				restoreFreeverbReturn(appContext);
				restoreExtendedDsp(appContext);
				com.xperia64.timidityae.synth.SdxLabState.restore(appContext);
				int timCode = prepareTimidity(path, path + file, (channelMode == 1) ? 1 : 0, safeResamp,
						preserveSilence ? 1 : 0, reloading ? 1 : 0, freeInsts ? 1 : 0, verbosity, v,
						SettingsStorage.polyphony);
				soxInit(reloading ? 1 : 0, rate);
				code = timCode;
				Log.i(TAG, "prepareTimidity returned " + code + " for " + path + file);
			}
			synthPrepared = code == 0;
			state = STATE_IDLE; // MediaPlayer can still play if the synthesizer cfg failed.
			return code;
		} else {
			return -99;
		}
		}
	}

	private static void ensureChannelState() {
		synchronized (channelStateLock) {
			int cap = Math.max(MAX_CHANNELS, com.xperia64.timidityae.synth.ChannelMixerState.MAX_SUPPORTED_CHANNELS);
			while (volumes.size() < cap) {
				int i = volumes.size();
				volumes.add(75);
				programs.add(0);
				drums.add(i % 16 == 9);
				custInst.add(false);
				custVol.add(false);
				banks.add(0);
				muted.add(false);
			}
			if (channelVoices.length < cap) {
				channelVoices = new int[cap];
			}
		}
	}

	private static void resetChannelArrays() {
		synchronized (channelStateLock) {
			ensureChannelState();
			mixerState.reset();
			int cap = volumes.size();
			for (int i = 0; i < cap; i++) {
				volumes.set(i, 75);
				programs.set(i, 0);
				drums.set(i, i % 16 == 9);
				custInst.set(i, false);
				custVol.set(i, false);
				banks.set(i, 0);
				muted.set(i, false);
				if (i < extInstLabels.length) {
					extInstLabels[i] = null;
					extInstKeys[i] = null;
					extInstSpecs[i] = null;
					songOrigPrograms[i] = -1;
					songOrigVolumes[i] = -1;
				}
			}
		}
	}

	private static void resetVars() {
		exceptional = 0;
		maxTime = 0;
		currTime = 0;
		pausedSeekTargetMs = -1L;
		timidityPausedSeekPending = false;
		pauseAfterSeek = false;
		pendingSeekRestoreState = STATE_PLAYING;
		deadObjectRetries = 0;
		errorReason = "";
		keyOffset = 0;
		tempoCount = 0;
		playbackPercentage = 100;
		playbackTempo = 500000;
		voice = 0;
		synchronized (lyricLock) { lyricLines.clear(); lyricTail = null; lyricPrefix = ""; currentLyric = ""; }
		engineLog = "";
		notifyLyricChanged();
		dataWritten = false;
		readyForSeek = false;
		startupPresetsCheckPending = false;
		startupPresetsPending = false;
		resetChannelArrays();
		if (mediaBackendFormat == MediaFormat.FMT_TIMIDITY) {
			ExportMixerSnapshot snap = wavOutput.getPendingSnapshot();
			boolean gatedForExportSnapshot = isWritingWav() && snap != null && snap.explicit;
			shouldPlayNow = !reloadSeekingInProgress && !gatedForExportSnapshot;
			clearChannelMutesTimidity();
			if (gatedForExportSnapshot) {
				applyPendingExportMixerSnapshotIfPresent();
			}
		} else {
			shouldPlayNow = true;
		}
	}

	private static volatile Thread playThread;

	public static int play(final String songTitle) {
		return (songTitle == null || songTitle.isEmpty()) ? -1 : play(songTitle, new File(songTitle).exists());
	}

	public static int play(final String songTitle, boolean exists) {
		return play(songTitle, exists, false);
	}

	static int play(final String songTitle, boolean exists, boolean autoLoadPreset) { if (songTitle == null || songTitle.isEmpty()) return -1;
		final boolean exportingWav = isWritingWav();
		final MediaFormat targetFmt = exportingWav ? MediaFormat.FMT_TIMIDITY : Globals.determineFormat(songTitle);
		Log.i(TAG, "play(" + songTitle + ") state=" + state + " exists=" + exists + " fmt=" + targetFmt + " export=" + exportingWav);
		if (exists) {
			final long serial;
			synchronized (JNIHandler.class) {
				if ((state != STATE_IDLE && state != STATE_ERROR) || playbackWorkerAlive()) {
					return -9;
				}
				if (targetFmt == MediaFormat.FMT_TIMIDITY && !synthPrepared) return -10;
				serial = playbackSerial.incrementAndGet();
				state = STATE_LOADING;
				mediaBackendFormat = targetFmt;
			}
				resetVars();
				startupPreset = null;
				startupMixPreset = null;
				startupPresetReady = false;
				currentSongPath = songTitle;

				switch (mediaBackendFormat) {
					case FMT_MEDIAPLAYER:
						synchronized (mediaPlayerLock) {
						try {
							if (mMediaPlayer == null) mMediaPlayer = new MediaPlayer();
							mMediaPlayer.setOnCompletionListener(null);
							mMediaPlayer.setOnPreparedListener(null);
							mMediaPlayer.setOnErrorListener(null);
							mMediaPlayer.reset();
							mMediaPlayer.setAudioAttributes(mAudioAttributes != null
									? mAudioAttributes
									: new AudioAttributes.Builder()
											.setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
											.setUsage(AudioAttributes.USAGE_MEDIA)
											.build());
							float gain = audioDucked ? 0.2f : 1.0f;
							mMediaPlayer.setVolume(gain, gain);
							Context appCtx = TimidityApplication.appContext();
							File localFile = new File(songTitle);
							if (songTitle.startsWith("content://") && appCtx != null) {
								mMediaPlayer.setDataSource(appCtx, android.net.Uri.parse(songTitle));
							} else if (localFile.isFile()) {
								try (java.io.FileInputStream fis = new java.io.FileInputStream(localFile)) {
									mMediaPlayer.setDataSource(fis.getFD());
								}
							} else {
								mMediaPlayer.setDataSource(songTitle);
							}
							mMediaPlayer.setOnErrorListener(new MediaPlayer.OnErrorListener() {
								@Override
								public boolean onError(MediaPlayer mp, int what, int extra) {
									if (serial != playbackSerial.get()) return true;
									Log.e(TAG, "MediaPlayer runtime error what=" + what + " extra=" + extra + " for " + songTitle);
									errorReason = "MediaPlayer error (" + what + ", " + extra + ")";
									state = STATE_ERROR;
									notifyStateSignal();
									return true;
								}
							});
							mMediaPlayer.prepare();
							synchronized (JNIHandler.class) {
								if (serial != playbackSerial.get()) {
									return 0;
								}
								if (state == STATE_REQSTOP || state == STATE_IDLE) {
									try { mMediaPlayer.reset(); } catch (Exception ignored) {}
									return 0;
								}
								initSeekBar(Math.max(0, mMediaPlayer.getDuration()));
								readyForSeek = true;
								mMediaPlayer.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
									@Override
									public void onCompletion(MediaPlayer arg0) {
										if (serial != playbackSerial.get()) return;
										arg0.setOnCompletionListener(null);
										state = STATE_IDLE;
										notifyStateSignal();
									}
								});
								mMediaPlayer.start();
								state = STATE_PLAYING;
							}
							notifyStateSignal();
						} catch (Exception e) {
							Log.e(TAG, "MediaPlayer failed for " + songTitle, e);
							synchronized (JNIHandler.class) {
								if (serial != playbackSerial.get()) return -2;
								try { if (mMediaPlayer != null) mMediaPlayer.reset(); } catch (Exception ignored) {}
								errorReason = e.getMessage() != null ? e.getMessage() : "MediaPlayer error";
								state = STATE_ERROR;
							}
							notifyStateSignal();
							return -2;
						}
						}
						break;

					case FMT_SOX:
						resetTrackClock();
						playThread = new Thread(new Runnable() {
							public void run() {
								Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
								AudioTrack ownedTrack = null;
								try {
									if (serial != playbackSerial.get() || state == STATE_REQSTOP) return;
									int ch = soxChannels(songTitle);
									if (serial != playbackSerial.get() || state == STATE_REQSTOP) return;
									if (ch <= 0) {
										errorReason = "Cannot open audio file with SoX";
										state = STATE_ERROR;
										return;
									}
									soxChan = (ch >= 2) ? 2 : 1;
									AudioTrack track;
									try {
										track = buildAudioTrack(rate, soxChan, buffer);
									} catch (Throwable t) {
										Log.e(TAG, "SoX buildAudioTrack failed", t);
										exceptional |= 1;
										errorReason = "AudioTrack init failed";
										state = STATE_ERROR;
										return;
									}
									if (track.getState() != AudioTrack.STATE_INITIALIZED) {
										track.release();
										exceptional |= 1;
										errorReason = "AudioTrack init failed";
										state = STATE_ERROR;
										return;
									}
									ownedTrack = track;
									synchronized (audioTrackLock) {
										if (audioDucked) track.setVolume(0.2f);
										mAudioTrack = track;
										audioTrackOwnerSerial = serial;
									}
									rememberOutput(rate, soxChan, buffer);
									if (serial != playbackSerial.get() || state == STATE_REQSTOP) return;
									String[][] soxEffects = {};
									if (SettingsStorage.soxEffStr != null && !SettingsStorage.soxEffStr.trim().isEmpty()) {
										String[] firstLayer = SettingsStorage.soxEffStr.trim()
												.replaceAll("[;]+", ";")
												.replaceAll("^;+", "")
												.replaceAll(";+$", "")
												.split(";");
										ArrayList<String[]> parsed = new ArrayList<>();
										for (String layer : firstLayer) {
											String trimmed = layer.trim();
											if (!trimmed.isEmpty()) {
												parsed.add(trimmed.split("\\s+"));
											}
										}
										soxEffects = parsed.toArray(new String[0][]);
									}
									synchronized (JNIHandler.class) {
										if (serial != playbackSerial.get() || state == STATE_REQSTOP) return;
										soxClearStop();
										readyForSeek = true;
										state = STATE_PLAYING;
									}
									int soxRes = soxPlay(songTitle, soxEffects, SettingsStorage.unsafeSoxSwitch ? 1 : 0);
									if (soxRes < 1) {
										if (soxRes <= -100) {
											errorReason = String.format(Locale.US, "SoX open error (%d)", soxRes);
										} else {
											int idx = (-soxRes) - 1;
											String effName = (idx >= 0 && idx < soxEffects.length && soxEffects[idx].length > 0)
													? soxEffects[idx][0] : "?";
											errorReason = String.format(Locale.US, "Bad SoX effect %s (%d)", effName, idx);
										}
										state = STATE_ERROR;
									}
								} finally {
									boolean ownsTrack;
									synchronized (audioTrackLock) {
										ownsTrack = (audioTrackOwnerSerial == serial);
									}
									if (ownsTrack) {
										boolean normalEnd = (serial == playbackSerial.get()) && (state == STATE_PLAYING || state == STATE_STOPPING);
										releaseAudioTrack(normalEnd);
									} else if (ownedTrack != null) {
										boolean isCurrent;
										synchronized (audioTrackLock) {
											isCurrent = (mAudioTrack == ownedTrack);
										}
										if (isCurrent) {
											releaseAudioTrack(false);
										} else {
											try {
												ownedTrack.pause();
												ownedTrack.flush();
												ownedTrack.stop();
											} catch (IllegalStateException ignored) {}
											try {
												ownedTrack.release();
											} catch (Exception ignored) {}
										}
									}
									synchronized (JNIHandler.class) {
										if (playThread == Thread.currentThread() && state != STATE_ERROR) {
											state = STATE_IDLE;
										}
									}
									notifyStateSignal();
								}
							}
						}, "timidity-sox-play");
						playThread.start();
						break;

					case FMT_TIMIDITY:
						resetTrackClock();
						if (autoLoadPreset) {
							// Set synchronously before spawning playThread so MusicService cannot race past preset discovery.
							startupPresetsCheckPending = true;
							startupPresetsPending = true;
							shouldPlayNow = false;
						} else if (reloadSeekingInProgress) {
							shouldPlayNow = false;
						}
						playThread = new Thread(new Runnable() {
							public void run() {
								AudioTrack ownedTrack = null;
								try {
									if (serial != playbackSerial.get() || state == STATE_REQSTOP) return;
									if (autoLoadPreset) {
										String preset = findStartupPreset(songTitle);
										if (serial != playbackSerial.get() || state == STATE_REQSTOP) return;
										Context appCtx = TimidityApplication.appContext();
										com.xperia64.timidityae.util.SongMixPresetStore.SongMixPreset mixPreset = (appCtx != null) ? com.xperia64.timidityae.util.SongMixPresetStore.load(appCtx, songTitle) : null;
										synchronized (JNIHandler.class) {
											if (serial != playbackSerial.get() || state == STATE_REQSTOP) return;
											startupPreset = preset;
											startupMixPreset = mixPreset;
											boolean hasPresets = (preset != null || mixPreset != null);
											startupPresetsPending = hasPresets;
											startupPresetsCheckPending = false;
											ExportMixerSnapshot snap = wavOutput.getPendingSnapshot();
											boolean gatedForExportSnapshot = exportingWav && snap != null && snap.explicit;
											shouldPlayNow = (!hasPresets && !reloadSeekingInProgress && !gatedForExportSnapshot);
										}
									}
									Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
									if (!exportingWav) {
										int outCh = (channelMode == 2) ? 2 : 1;
										AudioTrack track;
										try {
											track = buildAudioTrack(rate, outCh, buffer);
										} catch (Throwable t) {
											Log.e(TAG, "buildAudioTrack failed", t);
											exceptional |= 1;
											errorReason = "AudioTrack init failed";
											state = STATE_ERROR;
											return;
										}
										if (track.getState() != AudioTrack.STATE_INITIALIZED) {
											track.release();
											exceptional |= 1;
											errorReason = "AudioTrack init failed";
											state = STATE_ERROR;
											return;
										}
										ownedTrack = track;
										synchronized (audioTrackLock) {
											if (audioDucked) track.setVolume(0.2f);
											mAudioTrack = track;
											audioTrackOwnerSerial = serial;
										}
										rememberOutput(rate, outCh, buffer);
										if (serial != playbackSerial.get() || state == STATE_REQSTOP) return;
									}
									synchronized (JNIHandler.class) {
										if (serial != playbackSerial.get() || state == STATE_REQSTOP) return;
										if (fluidEngine == null) {
											timidityClearQueue();
										}
										state = STATE_PLAYING;
									}
									SynthesisEngine eng = fluidEngine;
									if (exportingWav && eng == null) {
										applyPendingExportMixerSnapshotIfPresent();
									}
									int loadResult = (eng != null)
											? eng.play(songTitle)
											: loadSongTimidity(songTitle);
									if (loadResult != 0 && state != STATE_REQSTOP) {
										errorReason = "Engine playback error (" + loadResult + ")";
										state = STATE_ERROR;
									}
								} finally {
									// Finish WAV writer & close SAF descriptor BEFORE setting STATE_IDLE
									// so batch export and WavSaver never read an unflushed 0-length header.
									boolean switchedToWav = false;
									if (serial == playbackSerial.get()) {
										WavOutputController.FinishOutcome outcome =
												wavOutput.finishAndClose(state, SettingsStorage.keepPartialWav);
										switchedToWav = outcome.hadWriter;
										if (!outcome.ok) {
											errorReason = "WAV output failed";
											state = STATE_ERROR;
										}
									}

									boolean ownsTrack;
									synchronized (audioTrackLock) {
										ownsTrack = (audioTrackOwnerSerial == serial);
									}
									if (ownsTrack) {
										boolean drain = (serial == playbackSerial.get()) && !exportingWav && !switchedToWav && (state == STATE_PLAYING || state == STATE_STOPPING);
										releaseAudioTrack(drain);
									} else if (ownedTrack != null) {
										boolean isCurrent;
										synchronized (audioTrackLock) {
											isCurrent = (mAudioTrack == ownedTrack);
										}
										if (isCurrent) {
											releaseAudioTrack(false);
										} else {
											try {
												ownedTrack.pause();
												ownedTrack.flush();
												ownedTrack.stop();
											} catch (IllegalStateException ignored) {}
											try {
												ownedTrack.release();
											} catch (Exception ignored) {}
										}
									}
									synchronized (JNIHandler.class) {
										if (serial == playbackSerial.get()) {
											startupPresetsCheckPending = false;
											if (playThread == Thread.currentThread()) {
												startupPresetsPending = false;
												if (state != STATE_ERROR) {
													state = STATE_IDLE;
												}
											}
										}
									}
									notifyStateSignal();
									SynthesisEngine eng = fluidEngine;
									if (eng != null && com.xperia64.timidityae.synth.LiveMidiInput.current() != null) {
										eng.setLiveMidiActive(true);
									}
								}
							}
						}, "timidity-synth-play");
						try {
							playThread.start();
						} catch (Throwable t) {
							synchronized (JNIHandler.class) {
								if (serial == playbackSerial.get()) {
									startupPresetsCheckPending = false;
									startupPresetsPending = false;
									if (!reloadSeekingInProgress) shouldPlayNow = true;
									state = STATE_ERROR;
									errorReason = "Failed to start playback worker";
								}
							}
							notifyStateSignal();
							return -1;
						}
						break;
				}
				return 0;
		}
		return -1;
	}

	private static final String[] CONTROL_NAMES = {
			"PM_REQ_MIDI", "PM_REQ_INST_NAME", "PM_REQ_DISCARD", "PM_REQ_FLUSH",
			"PM_REQ_GETQSIZ", "PM_REQ_SETQSIZ", "PM_REQ_GETFRAGSIZ", "PM_REQ_RATE",
			"PM_REQ_GETSAMPLES", "PM_REQ_PLAY_START", "PM_REQ_PLAY_END", "PM_REQ_GETFILLABLE",
			"PM_REQ_GETFILLED", "PM_REQ_OUTPUT_FINISH", "PM_REQ_DIVISIONS"
	};

	@SuppressWarnings("unused")
	public static void controlCallback(int y) {
		if (BuildConfig.DEBUG) {
			String name = (y >= 0 && y < CONTROL_NAMES.length) ? CONTROL_NAMES[y] : "UNKNOWN";
			Log.d(TAG, "TiMidity++ Command: " + y + " " + name);
		}
		if (y == 10) {
			synchronized (JNIHandler.class) {
				if (state != STATE_ERROR && state != STATE_REQSTOP && state != STATE_IDLE) {
					state = STATE_STOPPING;
				}
			}
		}
	}

	@SuppressWarnings("unused")
	public static int bufferSize() {
		if (isWritingWav()) {
			// Sentinel telling droid_a.c PM_REQ_GETFILLED that no hardware track is draining.
			return -1;
		}
		long frames = getAudioTrackPlayedFrames();
		int timidityCh = (channelMode == 1) ? 1 : 2;
		long bytes = frames * timidityCh * 2L;
		return (int) Math.min(Integer.MAX_VALUE, bytes);
	}

	@SuppressWarnings("unused")
	public static long getPlayedFramesForTimidity() {
		if (isWritingWav()) {
			return -1L;
		}
		return getAudioTrackPlayedFrames();
	}

	@SuppressWarnings("unused")
	public static void finishCallback() {
		// playThread's finally block sets STATE_IDLE after WAV flush + track release.
		synchronized (JNIHandler.class) {
			if (state != STATE_ERROR && state != STATE_REQSTOP && state != STATE_IDLE) {
				state = STATE_STOPPING;
			}
		}
	}

	@SuppressWarnings("unused")
	public static void flushTrack() {
		AudioTrack mutedTrack = null;
		synchronized (audioTrackLock) {
			armFadeIn();
			PlaybackEqualizer.resetState();
			AudioTrack t = mAudioTrack;
			if (t == null) {
				AudioTap.reset(0);
				flushResidualHeadFrames = 0L;
				trackFramesPrior = 0L;
				trackClockEpoch.incrementAndGet();
				return;
			}
			try {
				if (t.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
					t.setVolume(0.0f);
					mutedTrack = t;
				}
			} catch (Exception ignored) {}
		}
		if (mutedTrack != null) {
			try { Thread.sleep(18); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
		}
		synchronized (audioTrackLock) {
			armFadeIn();
			AudioTrack t = mAudioTrack;
			if (t == null) {
				AudioTap.reset(0);
				flushResidualHeadFrames = 0L;
				trackFramesPrior = 0L;
				trackClockEpoch.incrementAndGet();
				return;
			}
			boolean wasPlaying = (mutedTrack == t);
			try {
				if (!wasPlaying) wasPlaying = (t.getPlayState() == AudioTrack.PLAYSTATE_PLAYING);
				if (wasPlaying) t.pause();
				t.flush();
				AudioTap.reset(0);
				headCounter.reset();
				flushResidualHeadFrames = safePlaybackHeadFrames(t);
				trackFramesPrior = 0L;
				trackClockEpoch.incrementAndGet();
			} catch (IllegalStateException ignored) {
				AudioTap.reset(0);
			} finally {
				if (mutedTrack == t || wasPlaying) {
					try { t.setVolume(audioDucked ? 0.2f : 1.0f); } catch (Exception ignored) {}
				}
			}
		}
	}

	static volatile Runnable onDurationChanged;

	@SuppressWarnings({"unused", "WeakerAccess"})
	public static void initSeekBar(int seeker) {
		int safe = Math.max(0, seeker);
		if (maxTime == safe) return;
		maxTime = safe;
		Runnable listener = onDurationChanged;
		if (listener != null) listener.run();
	}

	@SuppressWarnings("unused")
	public static void updateSeekBar(int seekIt, int voices) {
		currTime = Math.max(0, seekIt);
		if (voices >= 0) {
			voice = voices;
		}
	}

	public static int getRate() {
		AudioTrack t = mAudioTrack;
		if (t != null) {
			try {
				int sr = t.getSampleRate();
				if (sr > 0) return sr;
			} catch (IllegalStateException ignored) {}
		}
		return rate > 0 ? rate : 44100;
	}

	private static final java.util.regex.Pattern NON_LYRIC_MARKER =
			java.util.regex.Pattern.compile("(?i)^[\\(\\[\\{]?\\s*(loop\\s*start|loop\\s*end|start|end|loop)\\s*[\\)\\]\\}]?$");

	@SuppressWarnings("unused")
	public static void updateLyrics(byte[] b) {
		if (b == null || b.length == 0) return;
		boolean hasTag = b.length >= 2 && b[1] == ' '
				&& (b[0] == 'N' || b[0] == 'L' || b[0] == 'Q');
		int start = hasTag ? 2 : 0;
		int end = start;
		while (end < b.length && b[end] != 0) end++;
		if (end <= start) return;
		byte[] bytes = java.util.Arrays.copyOfRange(b, start, end);
		if (!hasTag) {
			String plain = decodeLyric(bytes).trim();
			if (plain.isEmpty() || NON_LYRIC_MARKER.matcher(plain).matches()) return;
		}
		synchronized (lyricLock) {
			boolean lineStart = hasTag && b[0] == 'N';
			boolean replace = hasTag && (b[0] == 'L' || lineStart);
			if (lineStart || !replace) {
				if (lyricTail != null || lineStart) {
					byte[] committed = lyricTail != null ? lyricTail : new byte[0];
					// A comment following a partial line continues that line without a newline.
					if (!lineStart) {
						byte[] joined = java.util.Arrays.copyOf(committed, committed.length + bytes.length);
						System.arraycopy(bytes, 0, joined, committed.length, bytes.length);
						bytes = joined;
					} else {
						lyricLines.add(committed);
						lyricPrefix += decodeLyric(committed) + "\n";
					}
				}
				if (!replace) {
					lyricLines.add(bytes);
					lyricPrefix += decodeLyric(bytes) + "\n";
				}
			}
			lyricTail = replace ? bytes : null;
			currentLyric = lyricTail == null ? lyricPrefix : lyricPrefix + decodeLyric(lyricTail);
		}
		notifyLyricChanged();
	}

	private static String decodeLyric(byte[] line) {
		return com.xperia64.timidityae.util.TextDecoder.decode(line, 0, line.length);
	}

	public static void redecodeLyrics() {
		synchronized (lyricLock) {
			StringBuilder text = new StringBuilder();
			for (byte[] line : lyricLines) text.append(decodeLyric(line)).append('\n');
			lyricPrefix = text.toString();
			currentLyric = lyricTail == null ? lyricPrefix : lyricPrefix + decodeLyric(lyricTail);
		}
		notifyLyricChanged();
	}

	public interface LyricListener {
		void onLyricChanged();
	}

	private static final java.util.List<LyricListener> lyricListeners =
			new java.util.concurrent.CopyOnWriteArrayList<>();
	private static final android.os.Handler lyricHandler =
			new android.os.Handler(Looper.getMainLooper());
	private static volatile boolean lyricNotifyPending;

	public static void addLyricListener(LyricListener l) {
		if (l != null && !lyricListeners.contains(l)) {
			lyricListeners.add(l);
		}
	}

	public static void removeLyricListener(LyricListener l) {
		lyricListeners.remove(l);
	}

	private static void notifyLyricChanged() {
		if (lyricListeners.isEmpty() || lyricNotifyPending) return;
		lyricNotifyPending = true;
		lyricHandler.post(new Runnable() {
			@Override
			public void run() {
				lyricNotifyPending = false;
				for (LyricListener l : lyricListeners) {
					l.onLyricChanged();
				}
			}
		});
	}

	public static void updateCmsg(byte[] b) {
		if (b == null) return;
		String curLog = engineLog; StringBuilder stb = new StringBuilder(curLog != null ? curLog : "");
		if (stb.length() > 16000) {
			stb.delete(0, stb.length() - 8000);
		}
		int len = 0;
		while (len < b.length && b[len] != 0) len++;
		String line = com.xperia64.timidityae.util.TextDecoder.decodeAuto(b, 0, len);
		if (BuildConfig.DEBUG) Log.d("TiMidityEngine", line);
		stb.append(line).append('\n');
		engineLog = stb.toString();
	}

	@SuppressWarnings("unused")
	public static void updateMaxChannels(int val) {
		if (val > 0 && val <= 64) {
			MAX_CHANNELS = val;
			ensureChannelState();
		}
	}

	@SuppressWarnings("unused")
	public static void updateProgramInfo(int ch, int prog) {
		synchronized (channelStateLock) {
			if (ch >= 0 && ch < programs.size()) {
				if (ch < songOrigPrograms.length && (ch >= custInst.size() || !Boolean.TRUE.equals(custInst.get(ch)))) {
					songOrigPrograms[ch] = prog;
				}
				programs.set(ch, prog);
			}
		}
	}

	@SuppressWarnings("unused")
	public static void updateBankInfo(int ch, int bank) {
		synchronized (channelStateLock) {
			if (ch >= 0 && ch < banks.size()) banks.set(ch, bank);
		}
	}

	public static int getChannelProgram(int ch) {
		synchronized (channelStateLock) {
			return (ch >= 0 && ch < programs.size()) ? programs.get(ch) : 0;
		}
	}

	public static int getChannelBank(int ch) {
		synchronized (channelStateLock) {
			return (ch >= 0 && ch < banks.size()) ? banks.get(ch) : 0;
		}
	}

	public static int getChannelVolume(int ch) {
		synchronized (channelStateLock) {
			return (ch >= 0 && ch < volumes.size()) ? volumes.get(ch) : 75;
		}
	}

	public static int getChannelSongOriginalProgram(int ch) {
		synchronized (channelStateLock) {
			if (ch >= 0 && ch < songOrigPrograms.length && songOrigPrograms[ch] >= 0) {
				return songOrigPrograms[ch];
			}
			return (ch >= 0 && ch < programs.size()) ? programs.get(ch) : 0;
		}
	}

	public static int getChannelSongOriginalVolume(int ch) {
		synchronized (channelStateLock) {
			if (ch >= 0 && ch < songOrigVolumes.length && songOrigVolumes[ch] >= 0) {
				return songOrigVolumes[ch];
			}
			if (ch >= 0 && ch < volumes.size() && (ch >= custVol.size() || !Boolean.TRUE.equals(custVol.get(ch)))) {
				return volumes.get(ch);
			}
			return 100;
		}
	}

	public static boolean isChannelDrum(int ch) {
		synchronized (channelStateLock) {
			if (ch >= 0 && ch < drums.size()) return Boolean.TRUE.equals(drums.get(ch));
			return ch >= 0 && (ch % 16 == 9);
		}
	}

	public static boolean isChannelInstOverridden(int ch) {
		synchronized (channelStateLock) {
			return ch >= 0 && ch < custInst.size() && Boolean.TRUE.equals(custInst.get(ch));
		}
	}

	public static boolean isChannelVolOverridden(int ch) {
		synchronized (channelStateLock) {
			return ch >= 0 && ch < custVol.size() && Boolean.TRUE.equals(custVol.get(ch));
		}
	}

	public static boolean hasAnyChannelOverride() {
		synchronized (channelStateLock) {
			int limit = Math.min(MAX_CHANNELS, Math.min(custInst.size(), custVol.size()));
			for (int i = 0; i < limit; i++) {
				if (Boolean.TRUE.equals(custInst.get(i)) || Boolean.TRUE.equals(custVol.get(i))) {
					return true;
				}
			}
			return false;
		}
	}

	public static long getChannelSoloMask() {
		return mixerState.getSoloMask();
	}

	public static long getChannelUserMuteMask() {
		return mixerState.getUserMuteMask();
	}

	public static void restoreChannelMuteSoloMasks(long soloMask, long userMuteMask) {
		mixerState.restoreMasks(soloMask, userMuteMask);
		syncEffectiveMutesToEngine();
	}

	public static void reapplyEffectiveMutesToEngine() {
		syncEffectiveMutesToEngine();
	}

	private static void syncEffectiveMutesToEngine() {
		if (isUsingFluidSynth()) {
			for (int i = 16; i < com.xperia64.timidityae.synth.ChannelMixerState.MAX_SUPPORTED_CHANNELS; i++) {
				mixerState.setSoloed(i, false);
			}
		}
		int count = isUsingFluidSynth() ? 16 : Math.min(64, MAX_CHANNELS);
		synchronized (channelStateLock) {
			ensureChannelState();
			for (int i = 0; i < count; i++) {
				boolean eff = mixerState.isEffectivelyMuted(i);
				muted.set(i, eff);
				setChannelMuteTimidity(i, eff ? 1 : 0);
			}
		}
	}

	public static void setChannelMuted(int ch, boolean mute) { int limit = isUsingFluidSynth() ? 16 : MAX_CHANNELS;
		if (ch < 0 || ch >= limit) return;
		mixerState.setUserMuted(ch, mute);
		syncEffectiveMutesToEngine();
	}

	public static boolean toggleChannelMute(int ch) { int limit = isUsingFluidSynth() ? 16 : MAX_CHANNELS;
		if (ch < 0 || ch >= limit) return false;
		boolean nowMuted = mixerState.toggleUserMute(ch);
		syncEffectiveMutesToEngine();
		return nowMuted;
	}

	public static boolean toggleChannelSolo(int ch) { int limit = isUsingFluidSynth() ? 16 : MAX_CHANNELS;
		if (ch < 0 || ch >= limit) return false;
		boolean nowSolo = mixerState.toggleSolo(ch);
		syncEffectiveMutesToEngine();
		return nowSolo;
	}

	public static boolean isChannelUserMuted(int ch) {
		return mixerState.isUserMuted(ch);
	}

	public static boolean isChannelSoloed(int ch) {
		return mixerState.isSoloed(ch);
	}

	public static boolean isChannelMuted(int ch) {
		return mixerState.isEffectivelyMuted(ch);
	}

	public static void clearChannelSolos() {
		mixerState.clearSolos();
		syncEffectiveMutesToEngine();
	}

	public static void clearChannelUserMutes() {
		mixerState.clearMutes();
		syncEffectiveMutesToEngine();
	}

	public static void clearChannelMutes() {
		mixerState.reset();
		synchronized (channelStateLock) {
			for (int i = 0; i < muted.size(); i++) muted.set(i, false);
		}
		clearChannelMutesTimidity();
	}

	public static void setChannelProgramOverride(int ch, int prog) { int limit = isUsingFluidSynth() ? 16 : MAX_CHANNELS;
		if (ch < 0 || ch >= limit) return;
		int p = Math.max(0, Math.min(127, prog));
		synchronized (channelStateLock) {
			ensureChannelState();
			if (ch < songOrigPrograms.length && songOrigPrograms[ch] < 0 && !Boolean.TRUE.equals(custInst.get(ch))) {
				songOrigPrograms[ch] = programs.get(ch);
			}
			custInst.set(ch, true);
			programs.set(ch, p);
			if (ch < extInstLabels.length) {
				extInstLabels[ch] = null;
				extInstKeys[ch] = null;
				extInstSpecs[ch] = null;
			}
		}
		setChannelTimidity(ch | Constants.jni_tim_holdmask, p);
	}

	public static boolean setChannelExternalInstrumentOverride(int ch, int kind, String enginePath,
	                                                           boolean isDrum, int sfBank, int sfPreset, int sfKey,
	                                                           int amp, int pan, int note,
	                                                           String displayLabel, String candidateKey) {
		return setChannelExternalInstrumentOverride(ch, kind, enginePath, isDrum, sfBank, sfPreset, sfKey,
				amp, pan, note, displayLabel, candidateKey, null);
	}

	public static boolean setChannelExternalInstrumentOverride(int ch, int kind, String enginePath,
	                                                           boolean isDrum, int sfBank, int sfPreset, int sfKey,
	                                                           int amp, int pan, int note,
	                                                           String displayLabel, String candidateKey,
	                                                           com.xperia64.timidityae.util.SongMixPresetStore.ExternalInstrumentSpec spec) {
		int limit = isUsingFluidSynth() ? 16 : MAX_CHANNELS; if (ch < 0 || ch >= limit || enginePath == null || enginePath.isEmpty() || kind <= 0) return false;
		SynthesisEngine engine = fluidEngine;
		boolean ok;
		if (engine != null) {
			ok = engine.setChannelExternalInstrument(ch, kind, enginePath, isDrum, sfBank, sfPreset, sfKey, amp, pan, note);
		} else {
			setChannelExternalTimidityNative(ch, kind, enginePath, isDrum ? 1 : 0, sfBank, sfPreset, sfKey, amp, pan, note);
			ok = true;
		}
		if (ok) {
			synchronized (channelStateLock) {
				ensureChannelState();
				if (ch < songOrigPrograms.length && songOrigPrograms[ch] < 0 && !Boolean.TRUE.equals(custInst.get(ch))) {
					songOrigPrograms[ch] = programs.get(ch);
				}
				custInst.set(ch, true);
				if (sfPreset >= 0 && sfPreset <= 127) programs.set(ch, sfPreset);
				if (ch < extInstLabels.length) {
					extInstLabels[ch] = displayLabel;
					extInstKeys[ch] = candidateKey;
					extInstSpecs[ch] = spec;
				}
			}
		}
		return ok;
	}

	public static boolean setChannelExternalDrumKitOverride(int ch, int[] keys, int[] kinds, String[] paths,
	                                                        int[] sfBanks, int[] sfPresets, int[] sfKeys,
	                                                        int[] amps, int[] pans, int[] notes,
	                                                        String displayLabel, String candidateKey) {
		return setChannelExternalDrumKitOverride(ch, keys, kinds, paths, sfBanks, sfPresets, sfKeys,
				amps, pans, notes, displayLabel, candidateKey, null);
	}

	public static boolean setChannelExternalDrumKitOverride(int ch, int[] keys, int[] kinds, String[] paths,
	                                                        int[] sfBanks, int[] sfPresets, int[] sfKeys,
	                                                        int[] amps, int[] pans, int[] notes,
	                                                        String displayLabel, String candidateKey,
	                                                        com.xperia64.timidityae.util.SongMixPresetStore.ExternalInstrumentSpec spec) {
		int limit = isUsingFluidSynth() ? 16 : MAX_CHANNELS; if (ch < 0 || ch >= limit || keys == null || keys.length == 0 || kinds == null || paths == null || sfBanks == null || sfPresets == null || sfKeys == null || amps == null || pans == null || notes == null || kinds.length < keys.length || paths.length < keys.length || sfBanks.length < keys.length || sfPresets.length < keys.length || sfKeys.length < keys.length || amps.length < keys.length || pans.length < keys.length || notes.length < keys.length) return false;
		SynthesisEngine engine = fluidEngine;
		boolean ok;
		if (engine != null) {
			ok = engine.setChannelExternalDrumKit(ch, keys, kinds, paths, sfBanks, sfPresets, sfKeys, amps, pans, notes);
		} else {
			setChannelExternalDrumTimidityNative(ch, keys, kinds, paths, sfBanks, sfPresets, sfKeys, amps, pans, notes);
			ok = true;
		}
		if (ok) {
			synchronized (channelStateLock) {
				ensureChannelState();
				if (ch < songOrigPrograms.length && songOrigPrograms[ch] < 0 && !Boolean.TRUE.equals(custInst.get(ch))) {
					songOrigPrograms[ch] = programs.get(ch);
				}
				custInst.set(ch, true);
				if (ch < extInstLabels.length) {
					extInstLabels[ch] = displayLabel;
					extInstKeys[ch] = candidateKey;
					extInstSpecs[ch] = spec;
				}
			}
		}
		return ok;
	}

	public static String getChannelExternalLabel(int ch) {
		synchronized (channelStateLock) {
			return (ch >= 0 && ch < extInstLabels.length) ? extInstLabels[ch] : null;
		}
	}

	public static String getChannelExternalKey(int ch) {
		synchronized (channelStateLock) {
			return (ch >= 0 && ch < extInstKeys.length) ? extInstKeys[ch] : null;
		}
	}

	public static void setChannelExternalSpec(int ch, com.xperia64.timidityae.util.SongMixPresetStore.ExternalInstrumentSpec spec) {
		synchronized (channelStateLock) {
			if (ch >= 0 && ch < extInstSpecs.length) extInstSpecs[ch] = spec;
		}
	}

	public static com.xperia64.timidityae.util.SongMixPresetStore.ExternalInstrumentSpec getChannelExternalSpec(int ch) {
		synchronized (channelStateLock) {
			return (ch >= 0 && ch < extInstSpecs.length) ? extInstSpecs[ch] : null;
		}
	}

	public static void clearChannelProgramOverride(int ch) { int limit = isUsingFluidSynth() ? 16 : MAX_CHANNELS;
		if (ch < 0 || ch >= limit) return;
		synchronized (channelStateLock) {
			ensureChannelState();
			custInst.set(ch, false);
			if (ch < extInstLabels.length) {
				extInstLabels[ch] = null;
				extInstKeys[ch] = null;
				extInstSpecs[ch] = null;
			}
		}
		setChannelTimidity(ch | Constants.jni_tim_unholdmask, 0);
		com.xperia64.timidityae.util.SongMixPresetStore.markChannelInstUserCleared(ch);
	}

	public static void setChannelVolumeOverride(int ch, int vol) { int limit = isUsingFluidSynth() ? 16 : MAX_CHANNELS;
		if (ch < 0 || ch >= limit) return;
		int v = Math.max(0, Math.min(127, vol));
		synchronized (channelStateLock) {
			ensureChannelState();
			if (ch < songOrigVolumes.length && songOrigVolumes[ch] < 0 && !Boolean.TRUE.equals(custVol.get(ch))) {
				songOrigVolumes[ch] = volumes.get(ch);
			}
			custVol.set(ch, true);
			volumes.set(ch, v);
		}
		setChannelVolumeTimidity(ch | Constants.jni_tim_holdmask, v);
	}

	public static void clearChannelVolumeOverride(int ch) { int limit = isUsingFluidSynth() ? 16 : MAX_CHANNELS;
		if (ch < 0 || ch >= limit) return;
		synchronized (channelStateLock) {
			ensureChannelState();
			custVol.set(ch, false);
		}
		setChannelVolumeTimidity(ch | Constants.jni_tim_unholdmask, 75);
	}

	public static void resetAllChannelOverrides() {
		int count = isUsingFluidSynth() ? 16 : Math.min(64, MAX_CHANNELS);
		for (int i = 0; i < count; i++) {
			if (isChannelInstOverridden(i)) clearChannelProgramOverride(i);
			if (isChannelVolOverridden(i)) clearChannelVolumeOverride(i);
		}
		com.xperia64.timidityae.util.SongMixPresetStore.markAllChannelsUserCleared();
	}

	@SuppressWarnings("unused")
	public static void updateVolInfo(int ch, int vol) {
		synchronized (channelStateLock) {
			if (ch >= 0 && ch < volumes.size()) {
				if (ch < songOrigVolumes.length && (ch >= custVol.size() || !Boolean.TRUE.equals(custVol.get(ch)))) {
					songOrigVolumes[ch] = vol;
				}
				volumes.set(ch, vol);
			}
		}
	}

	@SuppressWarnings("unused")
	public static void updateDrumInfo(int ch, int isDrum) {
		synchronized (channelStateLock) {
			if (ch >= 0 && ch < drums.size()) drums.set(ch, (isDrum != 0));
		}
	}

	@SuppressWarnings("unused")
	public static void updateTempo(int t, int tr) {
		playbackTempo = t;
		playbackPercentage = tr;
	}

	@SuppressWarnings("unused")
	public static void updateMaxVoice(int vvv) {
		maxvoice = vvv;
	}

	@SuppressWarnings("unused")
	public static void updateKey(int k) {
		keyOffset = k;
	}

	@SuppressWarnings("unused")
	public static void soxOverDone() {
		// playThread's finally block drains (via AudioTrack.stop()) and releases cleanly.
		synchronized (JNIHandler.class) {
			if (state != STATE_ERROR && state != STATE_REQSTOP && state != STATE_IDLE) {
				state = STATE_STOPPING;
			}
		}
	}
}
