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
import android.os.SystemClock;
import android.util.Log;

import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.gui.AudioTap;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.SettingsStorage;
import com.xperia64.timidityae.util.WavWriter;
import com.xperia64.timidityae.synth.EngineManager;
import com.xperia64.timidityae.synth.SynthesisEngine;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Locale;

import static com.xperia64.timidityae.JNIHandler.PlaybackState.*;

// The native methods exist. Really.
@SuppressWarnings("JniMissingFunction")
public class JNIHandler {



	// config folder, config file, mono, resampling algorithm, preserve
	// silence
	public static native int loadLib(String libPath);
	public static native int unloadLib();
	private static native int prepareTimidity(String config, String config2, int jmono, int jcustResamp, int jPresSil, int jreloading, int jfreeInsts, int jverbosity, int jvolume);
	private static native int loadSongTimidity(String filename);

	// See globals for commands
	public static native void controlTimidityNative(int jcmd, int jcmdArg);

	/**
	 * Engine-neutral command entry point. The TiMidity++ command word stays the
	 * wire format because every caller already speaks it; when FluidSynth owns
	 * playback the retiming and transposition subset is translated instead of
	 * poking TiMidity++ globals that no longer drive anything (5B-2).
	 */
	public static void controlTimidity(int jcmd, int jcmdArg) {
		SynthesisEngine engine = fluidEngine;
		if (engine != null) {
			switch (jcmd) {
				case Constants.jni_tim_speedup:
				case Constants.jni_tim_speeddown:
					engine.changeTempo(jcmdArg);
					return;
				case Constants.jni_tim_keyup:
				case Constants.jni_tim_keydown:
					engine.shiftKey(jcmdArg);
					return;
				default:
					break;
			}
		}
		controlTimidityNative(jcmd, jcmdArg);
	}

	// -------------------------
	public static native void setChannelTimidityNative(int jchan, int jprog);

	/** Program change; the high bits carry the hold/unhold mask. */
	public static void setChannelTimidity(int jchan, int jprog) {
		SynthesisEngine engine = fluidEngine;
		if (engine != null) {
			engine.setChannelProgram(jchan & 0xF, jprog);
			return;
		}
		setChannelTimidityNative(jchan, jprog);
	}

	public static native void setChannelVolumeTimidityNative(int jchan, int jvol);

	/** Channel volume; the high bits carry the hold/unhold mask. */
	public static void setChannelVolumeTimidity(int jchan, int jvol) {
		SynthesisEngine engine = fluidEngine;
		if (engine != null) {
			engine.setChannelVolume(jchan & 0xF, jvol);
			return;
		}
		setChannelVolumeTimidityNative(jchan, jvol);
	}

	/** Mutes or unmutes one engine channel; the mixer UI drives this. */
	public static native void setChannelMuteTimidityNative(int jchan, int jmute);

	public static void setChannelMuteTimidity(int jchan, int jmute) {
		SynthesisEngine engine = fluidEngine;
		if (engine != null) {
			engine.setChannelMute(jchan & 0xF, jmute != 0);
			return;
		}
		setChannelMuteTimidityNative(jchan, jmute);
	}

	/** Clears every channel mute in the engine. */
	public static native void clearChannelMutesTimidityNative();

	public static void clearChannelMutesTimidity() {
		SynthesisEngine engine = fluidEngine;
		if (engine != null) {
			engine.clearChannelMutes();
			return;
		}
		clearChannelMutesTimidityNative();
	}

	/** Fills out with the number of voices sounding on each channel. */
	public static native void getChannelActivity(int[] out);
	/** 128-bit active-note mask per channel: out[ch*4 + (note>>5)] bit (note&31). */
	public static native void getActiveNotes(int[] out);

	private static native boolean timidityReady();

	public static native int setResampleTimidityNative(int jcustResamp);

	/** Resampler selector; FluidSynth renders at one fixed rate by design. */
	public static int setResampleTimidity(int jcustResamp) {
		SynthesisEngine engine = fluidEngine;
		if (engine != null) {
			engine.setResample(jcustResamp);
			return 0;
		}
		return setResampleTimidityNative(jcustResamp);
	}

	public static native int decompressSFArk(String from, String to);

	public static native int soxInit(int jreloading, int jrate);

	public static native int soxPlay(String jfileName, String[][] jeffects, int jignoreSafety);

	public static native void soxSeek(int jtime);

	public static native void soxStop();

	public static native int soxChannels(String jfileName);

	// public static DataOutputStream outFile;
	public static volatile AudioTrack mAudioTrack;
	public static MediaPlayer mMediaPlayer;
	public static int maxTime = 0;
	public static int currTime = 0;

	public enum MediaFormat {
		FMT_MEDIAPLAYER, FMT_TIMIDITY, FMT_SOX
	};

	public static MediaFormat mediaBackendFormat = MediaFormat.FMT_MEDIAPLAYER;

	private static int channelMode; // 0 = mono (downmixed), 1 = mono (synthesized), 2 = stereo
	public static int rate;
	public static int buffer;

	// Timidity Stuff
	public static int MAX_CHANNELS = 32;
	public static int currsamp = 0;
	public static ArrayList<Integer> programs = new ArrayList<>();
	public static ArrayList<Boolean> custInst = new ArrayList<>();
	public static ArrayList<Integer> volumes = new ArrayList<>();
	public static ArrayList<Boolean> custVol = new ArrayList<>();
	public static ArrayList<Boolean> drums = new ArrayList<>();
	public static ArrayList<Integer> banks = new ArrayList<>();
	public static ArrayList<Boolean> muted = new ArrayList<>();
	public static int[] channelVoices = new int[MAX_CHANNELS];
	public static String currentLyric = "";
	/** Engine trace text (cmsg). Kept apart from the lyrics so the lyric view
	 * can show it only when the song has none, instead of mixing the two. */
	public static String engineLog = "";
	private static int overwriteLyricAt = 0;
	public static int exceptional = 0;
	public static int playbackPercentage;
	public static int playbackTempo; // This number is not the tempo in BPM, but some number that can be used to calculate the real tempo
	public static int tempoCount = 0; // How many times the tempo up/down buttons have been pressed
	public static int voice;
	public static int maxvoice = 256;
	public static int keyOffset = 0;

	static volatile boolean dataWritten = false;

	/**
	 * Resolved once by {@link #init}, because the engine choice only changes
	 * across a restart (the settings screen flags needRestart). Null means the
	 * TiMidity++ path, which is every existing call site.
	 */
	private static volatile SynthesisEngine fluidEngine;

	static volatile boolean shouldPlayNow = true;

	public static String errorReason;

	private static int soxChan;

	public enum PlaybackState {
		STATE_UNINIT, STATE_IDLE, STATE_LOADING, STATE_PLAYING, STATE_PAUSING,
		STATE_PAUSED, STATE_RESUMING, STATE_SEEKING, STATE_REQSTOP, STATE_STOPPING,
		STATE_ERROR
	};

	public static volatile PlaybackState state = STATE_UNINIT;

	public static boolean isActive()
	{
		// Playing, Pausing, Paused, Resuming, or Seeking.
		return state == STATE_PLAYING || state == STATE_PAUSING || state == STATE_PAUSED || state == STATE_RESUMING || state == STATE_SEEKING;
	}


	static WavWriter currentWavWriter = null;

	public static void pause() // or unpause.
	{
		if (state == STATE_PLAYING || state == STATE_PAUSED) {
			if (state == PlaybackState.STATE_PAUSED) {
				switch(mediaBackendFormat)
				{
					case FMT_MEDIAPLAYER:
						mMediaPlayer.start();
						state = STATE_PLAYING;
						break;
					case FMT_SOX:
						try {
							mAudioTrack.play();
						} catch (Exception e) {
							e.printStackTrace();
						}
						state = STATE_PLAYING;
						break;
					case FMT_TIMIDITY:
						// FluidSynth has nothing to toggle: its render loop parks
						// itself while the state is PAUSED, and the AudioTrack
						// pause below is what actually silences the output.
						if (fluidEngine == null) controlTimidity(Constants.jni_tim_toggle_pause, 0);
						if (!(currentWavWriter != null && !currentWavWriter.finishedWriting) && mAudioTrack != null) {
							try {
								mAudioTrack.play();
							} catch (Exception e) {
								e.printStackTrace();
							}
						}
						state = STATE_PLAYING; // FIXME: Should be STATE_RESUMINGMIDITY:
						break;
				}


			} else {
				state = STATE_PAUSED; // FIXME: Should be STATE_PAUSING
				switch(mediaBackendFormat) {
					case FMT_MEDIAPLAYER:
						mMediaPlayer.pause();
						break;
					case FMT_SOX:
						try {
							mAudioTrack.pause();
						} catch (Exception e) {
							e.printStackTrace();
						}
						break;
					case FMT_TIMIDITY:
						if (fluidEngine == null) controlTimidity(Constants.jni_tim_toggle_pause, 0);
						if (!(currentWavWriter != null && !currentWavWriter.finishedWriting) && mAudioTrack != null) {
							try {
								mAudioTrack.pause();
							} catch (Exception e) {
								e.printStackTrace();
							}
						}
						break;
				}
			}
		}
	}

	/*
		Template:
		switch(mediaBackendFormat)
		{
			case FMT_MEDIAPLAYER:

				break;
			case FMT_SOX:

				break;
			case FMT_TIMIDITY:
				Log.i(TAG, "starting TiMidity play thread");

				break;
		}
	 */

	public static void stop() {
		state = STATE_REQSTOP;
		switch(mediaBackendFormat)
		{
			case FMT_MEDIAPLAYER:
				mMediaPlayer.setOnCompletionListener(null);
				try {
					mMediaPlayer.stop();
				} catch (IllegalStateException ignored) {}
				state = STATE_IDLE;
				break;
			case FMT_SOX:
				soxStop();
				break;
			case FMT_TIMIDITY:
				if (fluidEngine != null) {
					fluidEngine.stop();
					// A streaming write can be parked in the driver; pausing and
					// flushing releases the render loop so waitForStop() returns
					// instead of burning its whole timeout.
					AudioTrack t = mAudioTrack;
					if (t != null) {
						try {
							t.pause();
							t.flush();
						} catch (IllegalStateException ignored) {
						}
					}
				} else {
					controlTimidity(Constants.jni_tim_stop, 0);
				}
				break;
		}
	}

	public static void seekTo(int time) {
		PlaybackState oldstate = state;
		switch(mediaBackendFormat)
		{
			case FMT_MEDIAPLAYER:
				mMediaPlayer.seekTo(time);
				break;
			case FMT_SOX:
				state = STATE_SEEKING;
				soxSeek(time);
				state = oldstate;
				break;
			case FMT_TIMIDITY:
				state = STATE_SEEKING;
				if (fluidEngine != null) {
					fluidEngine.seekTo(time);
				} else {
					controlTimidity(Constants.jni_tim_jump, time);
					// The jump is asynchronous in the engine; waiting on the UI
					// thread only risks an ANR (audit C1/G4).
					if (!onMainThread()) {
						waitUntilReady();
					}
				}
				state = oldstate;
				break;
		}
	}

	private static final String TAG = "JNIHandler";
	private static final long WAIT_READY_TIMEOUT_MS = 30000L;
	private static final long WAIT_STABLE_TIMEOUT_MS = 15000L;
	private static final long WAIT_STOP_TIMEOUT_MS = 20000L;
	/** Cap for waiting on a whole song; only guards a wedged engine. */
	private static final long WAIT_PLAYBACK_END_MAX_MS = 30L * 60L * 1000L;

	private static boolean onMainThread() {
		return Looper.myLooper() == Looper.getMainLooper();
	}

	public static void waitUntilReady() {
		waitUntilReady(10);
	}

	public static void waitUntilReady(int interval) {
		if(mediaBackendFormat != MediaFormat.FMT_TIMIDITY || fluidEngine != null)
		{
			return;
		}
		// Audit C1/G4: every wait below used to spin with no deadline, so a
		// wedged native side hung the caller forever (an ANR when that caller
		// was the UI thread). Bound each wait and report instead of hanging.
		final long deadline = SystemClock.uptimeMillis() + WAIT_READY_TIMEOUT_MS;
		while (!timidityReady()) {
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
	 * Waits for the current song to finish. This is the normal playback wait
	 * used by the queue watcher, so it must not be capped at the short
	 * stop timeout: a three minute song would otherwise be treated as
	 * finished every 20 seconds and restarted.
	 */
	public static void waitForPlaybackEnd() {
		try {
			Thread t = playThread;
			if (t != null) {
				t.join(WAIT_PLAYBACK_END_MAX_MS);
				if (t.isAlive()) {
					Log.w(TAG, "playback still running after "
							+ WAIT_PLAYBACK_END_MAX_MS + " ms; continuing");
				}
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	public static void waitForStop(int interval) {
		if (mediaBackendFormat == MediaFormat.FMT_MEDIAPLAYER) {
			final long deadline = SystemClock.uptimeMillis() + WAIT_STOP_TIMEOUT_MS;
			while (state != STATE_IDLE) {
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
			} catch (InterruptedException e1) {
				Thread.currentThread().interrupt();
			}
		}
	}

	public static void waitForStable() { waitForStable(10); }

	private static void waitForStable(int interval) {
		final long deadline = SystemClock.uptimeMillis() + WAIT_STABLE_TIMEOUT_MS;
		while(state != STATE_IDLE && state != STATE_PAUSED && state != STATE_PLAYING)
		{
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

	public static void setupOutputFile(String filename) {
		closeOutputPfd();
		currentWavWriter = new WavWriter();
		currentWavWriter.setupOutputFile(filename, (channelMode < 2), rate);
	}

	/**
	 * SAF destination: the WAV is written through the descriptor and the
	 * header is patched with pwrite, so an export never has to land in app
	 * storage first. The writer patches the sizes before this closes.
	 */
	public static void setupOutputFile(android.os.ParcelFileDescriptor pfd) {
		closeOutputPfd();
		outputPfd = pfd;
		currentWavWriter = new WavWriter();
		currentWavWriter.setupOutputFile(pfd.getFileDescriptor(), (channelMode < 2), rate);
	}

	/** Descriptor backing a SAF export, closed when the render finishes. */
	private static android.os.ParcelFileDescriptor outputPfd = null;

	static void closeOutputPfd() {
		android.os.ParcelFileDescriptor p = outputPfd;
		outputPfd = null;
		if (p != null) {
			try {
				p.close();
			} catch (java.io.IOException ignored) {
			}
		}
	}

	// Output parameters of the currently open AudioTrack, kept so a route
	// change (Bluetooth/USB DAC unplug, headphone removal) can be survived by
	// rebuilding the track instead of going silent (audit C5).
	private static volatile int lastOutRate = 0;
	private static volatile int lastOutChannels = 0;
	private static volatile int lastOutBuffer = 0;

	private static void rememberOutput(int outRate, int outChannels, int outBuffer) {
		lastOutRate = outRate;
		lastOutChannels = outChannels;
		lastOutBuffer = outBuffer;
	}

	/** Rebuilds the stream after ERROR_DEAD_OBJECT. @return true on success. */
	private static synchronized boolean recreateOutput() {
		if (lastOutRate <= 0 || lastOutChannels <= 0) return false;
		AudioTrack old = mAudioTrack;
		try {
			AudioTrack fresh;
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
				fresh = new AudioTrack(mAudioAttributes,
						new AudioFormat.Builder()
								.setChannelMask(lastOutChannels == 2 ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO)
								.setEncoding(AudioFormat.ENCODING_PCM_16BIT)
								.setSampleRate(lastOutRate)
								.build(),
						lastOutBuffer, AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE);
			} else {
				fresh = new AudioTrack(AudioManager.STREAM_MUSIC, lastOutRate,
						lastOutChannels == 2 ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO,
						AudioFormat.ENCODING_PCM_16BIT, lastOutBuffer, AudioTrack.MODE_STREAM);
			}
			if (fresh.getState() != AudioTrack.STATE_INITIALIZED) {
				fresh.release();
				return false;
			}
			fresh.play();
			mAudioTrack = fresh;
		} catch (Exception e) {
			return false;
		}
		if (old != null) {
			try {
				old.pause();
				old.flush();
				old.release();
			} catch (Exception ignored) {
			}
		}
		return true;
	}

	/** Write with dead-object recovery; the old code silently dropped audio. */
	private static void writeOutput(byte[] data, int off, int len) {
		AudioTrack t = mAudioTrack;
		if (t == null) return;
		try {
			int written = t.write(data, off, len);
			if (written == AudioTrack.ERROR_DEAD_OBJECT || written == AudioTrack.ERROR_INVALID_OPERATION) {
				if (recreateOutput() && mAudioTrack != null) {
					mAudioTrack.write(data, off, len);
				}
			}
		} catch (IllegalStateException ignored) {
		}
	}

	private static void writeOutput(short[] data, int off, int len) {
		AudioTrack t = mAudioTrack;
		if (t == null) return;
		try {
			int written = t.write(data, off, len);
			if (written == AudioTrack.ERROR_DEAD_OBJECT || written == AudioTrack.ERROR_INVALID_OPERATION) {
				if (recreateOutput() && mAudioTrack != null) {
					mAudioTrack.write(data, off, len);
				}
			}
		} catch (IllegalStateException ignored) {
		}
	}
	// Used by native (TiMidity++)
	@SuppressWarnings("unused")
	public static void buffit(byte[] data, int length) {
		dataWritten = true;
		// Visualisers only; feed() returns immediately when none is attached.
		AudioTap.feed(data, length);
		if (shouldPlayNow) {

			if (channelMode == 0) {
				byte[] mono = new byte[length / 2];
				for (int i = 0; i < mono.length / 2; ++i) {
					int HI = 1;
					int LO = 0;
					int left = (data[i * 4 + HI] << 8) | (data[i * 4 + LO] & 0xff);
					int right = (data[i * 4 + 2 + HI] << 8) | (data[i * 4 + 2 + LO] & 0xff);
					int avg = (left + right) / 2;
					mono[i * 2 + HI] = (byte) ((avg >> 8) & 0xff);
					mono[i * 2 + LO] = (byte) (avg & 0xff);
				}
				if (currentWavWriter != null && !currentWavWriter.finishedWriting) {
					try {
						// Write the down-mixed buffer, not the original stereo one:
						// the header says 1 channel, so writing 2 interleaved
						// channels produced a file that played at half speed with
						// double length (audit C2).
						currentWavWriter.write(mono, 0, mono.length);
					} catch (IOException e) {
						// TODO Auto-generated catch block
						e.printStackTrace();
					}
				} else {
					try {
						writeOutput(mono, 0, mono.length);
					} catch (IllegalStateException ignored) {}
				}
			} else {
				if (currentWavWriter != null && !currentWavWriter.finishedWriting) {
					try {
						currentWavWriter.write(data, 0, length);
					} catch (IOException e) {
						// TODO Auto-generated catch block
						e.printStackTrace();
					}
				} else {
					try {
						writeOutput(data, 0, length);
					} catch (IllegalStateException ignored) {}
				}
			}
		}

	}

	/** Scratch buffer for {@link #outputS16}; the render thread is the only user. */
	private static byte[] s16Scratch;

	/**
	 * Output path for the FluidSynth engine: interleaved 16-bit stereo frames
	 * from the native renderer. They are packed into the same little-endian
	 * byte layout TiMidity++ hands over, then go through {@link #buffit}, so
	 * mono downmix, the export WAV writer, the visualiser tap and the dead
	 * AudioTrack recovery stay a single implementation.
	 */
	public static void outputS16(short[] data, int frames) {
		if (data == null || frames <= 0) return;
		int bytes = frames * 4;
		if (s16Scratch == null || s16Scratch.length < bytes) s16Scratch = new byte[bytes];
		int o = 0;
		for (int i = 0, s = 0; i < frames; i++, s += 2) {
			int l = data[s];
			int r = data[s + 1];
			s16Scratch[o++] = (byte) (l & 0xff);
			s16Scratch[o++] = (byte) ((l >> 8) & 0xff);
			s16Scratch[o++] = (byte) (r & 0xff);
			s16Scratch[o++] = (byte) ((r >> 8) & 0xff);
		}
		buffit(s16Scratch, bytes);
	}

	// Used by native (SoX)
	@SuppressWarnings("unused")
	private static void buffsox(short[] data, int length)
	{
		try {
			writeOutput(data, 0, length);
		} catch (IllegalStateException ignored) {}

		// Hack for pauses
		while(state == STATE_PAUSED) {
			try {
				Thread.sleep(100);
			} catch (InterruptedException e) {
				e.printStackTrace();
			}
		}
	}

	private static AudioAttributes mAudioAttributes;
	public static int init(String path, String file, int mono, int resamp, int b, int r, boolean preserveSilence, boolean reloading, boolean freeInsts, int verbosity, int v) {
		if (state == STATE_UNINIT) {
			if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
				mAudioAttributes = new AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).setUsage(AudioAttributes.USAGE_MEDIA).build();
			}
			System.out.println(String.format(Locale.US, "Opening Timidity: Path: %s cfgFile: %s resample: %s mono: %s buffer: %d rate: %d", path, file, Globals.sampls[resamp], ((mono == 1) ? "true" : "false"), b, r));
			System.out.println("Max channels: " + MAX_CHANNELS);
			for (int i = 0; i < MAX_CHANNELS; i++) {
				volumes.add(75); // Assuming not XG
				programs.add(0);
				drums.add(i == 9);
				custInst.add(false);
				custVol.add(false);
			banks.add(0);
			muted.add(false);
			}
			channelMode = mono;
			rate = r;
			buffer = b;
			if (mMediaPlayer == null)
				mMediaPlayer = new MediaPlayer();

			// The engine choice only changes across a restart, so it is resolved
			// once here. A stale or unavailable selection degrades to TiMidity++.
			Context appContext = TimidityApplication.appContext();
			SynthesisEngine chosen = (appContext == null) ? null : EngineManager.active(appContext);
			fluidEngine = (chosen != null && EngineManager.ID_FLUIDSYNTH.equals(chosen.id())
					&& chosen.isAvailable()) ? chosen : null;
			if (fluidEngine != null && channelMode == 1) {
				// FluidSynth always synthesizes stereo. "Mono (synthesized)" is a
				// TiMidity++ mode; for this engine it collapses to the downmix
				// mode so the AudioTrack format and the buffer agree.
				channelMode = 0;
			}
			int code;
			if (fluidEngine != null) {
				code = fluidEngine.init(path, file, channelMode, resamp, buffer, rate, preserveSilence,
						reloading, freeInsts, verbosity, v);
				soxInit(reloading ? 1 : 0, rate);
				Log.i(TAG, "FluidSynth init returned " + code + " for " + path + file);
			} else {
				code = prepareTimidity(path, path + file, (channelMode == 1) ? 1 : 0, resamp, preserveSilence ? 1 : 0, reloading ? 1 : 0, freeInsts ? 1 : 0, verbosity, v)
						+ soxInit(reloading ? 1 : 0, rate);
				Log.i(TAG, "prepareTimidity returned " + code + " for " + path + file);
			}
			state = STATE_IDLE; // TODO: Maybe keep as UNINIT if code != 0?
			return code;
		} else {
			// Log.w("Warning", "Attempt to prepare again cancelled.");
			return -99;
		}
	}

	/**
	 * A VIEW intent can start playback before init() has populated the
	 * per-channel lists; resetVars then used to throw IndexOutOfBounds.
	 */
	private static void ensureChannelState() {
		while (volumes.size() < MAX_CHANNELS) {
			int i = volumes.size();
			volumes.add(75);
			programs.add(0);
			drums.add(i == 9);
			custInst.add(false);
			custVol.add(false);
			banks.add(0);
			muted.add(false);
		}
	}

	private static void resetVars()
	{
		errorReason = "";

		if(mediaBackendFormat == MediaFormat.FMT_TIMIDITY) {
			keyOffset = 0;
			tempoCount = 0;
			currentLyric = "";
			engineLog = "";
			notifyLyricChanged();
			overwriteLyricAt = 0;
			dataWritten = false;
			shouldPlayNow = true;
			ensureChannelState();
			for (int i = 0; i < MAX_CHANNELS; i++) {
				volumes.set(i, 75); // Assuming not XG
				programs.set(i, 0);
				drums.set(i, i == 9);
				custInst.set(i, false);
				custVol.set(i, false);
				banks.set(i, 0);
				muted.set(i, false);
			}
			// reset_midi() clears channel_mute in the engine as well; doing it here
			// keeps the Java and native mixer state in lockstep across songs.
			clearChannelMutesTimidity();
		}
	}

	private static Thread playThread;

	public static int play(final String songTitle) {
		return play(songTitle, new File(songTitle).exists());
	}

	/**
	 * @param exists the result of a File.exists() the caller already computed
	 *        on a worker thread. MusicService resolves it on its metadata
	 *        worker so the UI thread never stats the song itself.
	 */
	public static int play(final String songTitle, boolean exists) {
		// Log the format the play path will actually use. The field still holds
		// the previous song's value here, which made every MIDI line read
		// "fmt=FMT_MEDIAPLAYER" even when TiMidity++ was about to play it.
		Log.i(TAG, "play(" + songTitle + ") state=" + state
				+ " exists=" + exists
				+ " fmt=" + Globals.determineFormat(songTitle));
		if (exists) {
			if (state == STATE_IDLE) {

				state = STATE_LOADING;
				mediaBackendFormat = Globals.determineFormat(songTitle);

				resetVars();

				switch(mediaBackendFormat)
				{
					case FMT_MEDIAPLAYER:
						try {
							mMediaPlayer.setOnCompletionListener(null);
							mMediaPlayer.reset();
							if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
								mMediaPlayer.setAudioAttributes(mAudioAttributes);
							} else {
								mMediaPlayer.setAudioStreamType(AudioManager.STREAM_MUSIC);
							}
							mMediaPlayer.setVolume(100, 100);
							mMediaPlayer.setDataSource(songTitle);
							mMediaPlayer.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
								public void onPrepared(MediaPlayer arg0) {
									initSeekBar(arg0.getDuration());
								}
							});
							mMediaPlayer.prepare();
							mMediaPlayer.start();

							state = STATE_PLAYING;

							mMediaPlayer.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
								@Override
								public void onCompletion(MediaPlayer arg0) {
									arg0.setOnCompletionListener(null);
									state = STATE_IDLE;
								}
							});

						} catch (Exception ignored) {} // TODO: Don't really care. Should I?
						break;
					case FMT_SOX:
						playThread = new Thread(new Runnable() {
							public void run() {
								soxChan = soxChannels(songTitle);
								if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
									mAudioTrack = new AudioTrack(mAudioAttributes, new AudioFormat.Builder().setChannelMask(soxChan==2?AudioFormat.CHANNEL_OUT_STEREO:AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).build(),
											buffer, AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE);
								} else {
									mAudioTrack = new AudioTrack(AudioManager.STREAM_MUSIC, rate,
											soxChan==2?AudioFormat.CHANNEL_OUT_STEREO:AudioFormat.CHANNEL_OUT_MONO,
											AudioFormat.ENCODING_PCM_16BIT,
											buffer, AudioTrack.MODE_STREAM);
								}

								rememberOutput(rate, soxChan == 2 ? 2 : 1, buffer);
								mAudioTrack.play();
								state = STATE_PLAYING;
								String[][] soxEffects = {};
								if(!SettingsStorage.soxEffStr.isEmpty())
								{
									String[] firstLayer = SettingsStorage.soxEffStr.trim().replaceAll("[;]+",";").replaceAll("^;+","").replaceAll(";+$","").split(";");
									soxEffects = new String[firstLayer.length][];
									for(int i = 0; i<firstLayer.length; i++)
									{
										soxEffects[i] = firstLayer[i].trim().split(" ");
									}
								}
								int soxRes = soxPlay(songTitle, soxEffects, SettingsStorage.unsafeSoxSwitch?1:0);
								if(soxRes<1)
								{
									// We have an error.
									errorReason = String.format(Locale.US, "Bad sox effect %1$s (%2$d)", soxEffects[-soxRes][0], -soxRes);
									state = STATE_ERROR;
									mAudioTrack.release();
								}
							}
						});
						playThread.setPriority(Thread.MAX_PRIORITY);
						playThread.start();
						break;
					case FMT_TIMIDITY:
						// Reset the audio track every time.
						// The audiotrack should be in the same thread as the
						// timidity stuff for black midi.
						playThread = new Thread(new Runnable() {
							public void run() {
								if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
									mAudioTrack = new AudioTrack(mAudioAttributes, new AudioFormat.Builder().setChannelMask((channelMode == 2)?AudioFormat.CHANNEL_OUT_STEREO:AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).build(),
											buffer, AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE);
								} else {
									mAudioTrack = new AudioTrack(AudioManager.STREAM_MUSIC, rate,
											(channelMode == 2) ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO,
											AudioFormat.ENCODING_PCM_16BIT,
											buffer, AudioTrack.MODE_STREAM);
								}

								rememberOutput(rate, (channelMode == 2) ? 2 : 1, buffer);
								if (!(currentWavWriter != null && !currentWavWriter.finishedWriting)) {
									try {
										mAudioTrack.play();
									} catch (Exception e) {
										Log.e(TAG, "AudioTrack.play() failed", e);
										exceptional |= 1;
									}
								}
								state = STATE_PLAYING; // FIXME: should use the Timidity callback; Or maybe see if data is written
								// Both engines block here until the song ends: the
								// service's queue watcher joins this thread to know
								// when to advance the playlist.
								int loadResult = (fluidEngine != null)
										? fluidEngine.play(songTitle)
										: loadSongTimidity(songTitle);
								if(state != STATE_IDLE)
									state = STATE_STOPPING;

								if (currentWavWriter != null && !currentWavWriter.finishedWriting)
									currentWavWriter.finishOutput();
								closeOutputPfd();
							}
						});
						playThread.setPriority(Thread.MAX_PRIORITY);
						playThread.start();
						break;
				}
				return 0;
			} else {
				return -9;
			}
		}
		return -1;
	}

	// Used by native (TiMidity++)
	@SuppressWarnings("unused")
	public static void controlCallback(int y) {
		final String[] control = { "PM_REQ_MIDI", //0

				"PM_REQ_INST_NAME", //1

				"PM_REQ_DISCARD", //2

				"PM_REQ_FLUSH", //3

				"PM_REQ_GETQSIZ", //4

				"PM_REQ_SETQSIZ", //5

				"PM_REQ_GETFRAGSIZ", //6
				"PM_REQ_RATE", //7

				"PM_REQ_GETSAMPLES", //8

				"PM_REQ_PLAY_START", //9

				"PM_REQ_PLAY_END", //10

				"PM_REQ_GETFILLABLE", //11

				"PM_REQ_GETFILLED", //12

				"PM_REQ_OUTPUT_FINISH", //13

				"PM_REQ_DIVISIONS" /*14*/ };

		System.out.println("TiMidity++ Command: "+y+ " "+ control[y]);

		if (y == 10) {
			if (mAudioTrack != null) {
				try {
					mAudioTrack.stop();
				} catch (IllegalStateException ignored) {}
				mAudioTrack.release();
			}
			state = STATE_IDLE;
		}
	}

	// Used by native (TiMidity++)
	@SuppressWarnings("unused")
	public static int bufferSize() {
		// If a wav file is currently being written,
		// tell timidity it is doing a great job at playing in realtime
		// to avoid cutting off notes and such.
		if (currentWavWriter != null && !currentWavWriter.finishedWriting) {
			return 0;
		}
		try {
			// Samples * Number of Channels * sample size
			return (mAudioTrack.getPlaybackHeadPosition() *
					mAudioTrack.getChannelCount() * 2); // 16 bit is 2
		} catch (IllegalStateException e) {
			return 0;
		}
	}

	// Used by native (TiMidity++)
	@SuppressWarnings("unused")
	public static void finishCallback() {
		// TODO: Which is more correct: The finish callback or TiMidity++ code 10?
		state = STATE_IDLE;
	}

	// Used by native (TiMidity++)
	@SuppressWarnings("unused")
	public static void flushTrack() {
		mAudioTrack.flush();
	}

	// Used by native (TiMidity++)
	@SuppressWarnings({"unused", "WeakerAccess"})
	public static void initSeekBar(int seeker) {
		maxTime = seeker;
	}

	// Used by native (TiMidity++)
	@SuppressWarnings("unused")
	public static void updateSeekBar(int seekIt, int voices) {
		currTime = seekIt;
		voice = voices;
	}

	public static int getRate() {
		return mAudioTrack.getSampleRate();
	}

	// Used by native (TiMidity++)
	@SuppressWarnings("unused")
	public static void updateLyrics(byte[] b) {
		if(b.length<3)
		{
			return;
		}
		final StringBuilder stb = new StringBuilder(currentLyric);
		final StringBuilder tmpBuild = new StringBuilder();
		boolean isNormalLyric = (b[0] == 'L');
		boolean isNewline = (b[0] == 'N');
		boolean isComment = (b[0] == 'Q');

		int len = 0;
		while (2 + len < b.length && b[2 + len] != 0) len++;
		// Decode as text instead of sign-extending bytes through (char):
		// CP932/UTF-8/EUC-JP karaoke lyrics were unreadable before (G1).
		tmpBuild.append(com.xperia64.timidityae.util.TextDecoder.decode(b, 2, len));
		if (isComment) // comments always get newlines
		{
			stb.append(tmpBuild);
			stb.append('\n');
			overwriteLyricAt = stb.length();
		} else if (isNewline || isNormalLyric) {
			if (isNewline) {
				stb.append('\n');
				overwriteLyricAt = stb.length();
			}
			stb.replace(overwriteLyricAt, stb.length(), tmpBuild.toString());
		} else { // A marker or something
			stb.append(tmpBuild);
			stb.append("\n");
			overwriteLyricAt = stb.length();
		}
		currentLyric = stb.toString();
		notifyLyricChanged();
	}

	/**
	 * Listeners are told whenever the engine appends new lyric text. The old
	 * UI polled {@link #currentLyric} 100 times a second (audit G2); this is
	 * event driven and always fires on the main thread.
	 */
	public interface LyricListener {
		void onLyricChanged();
	}

	private static final java.util.List<LyricListener> lyricListeners =
		new java.util.concurrent.CopyOnWriteArrayList<>();
	private static final android.os.Handler lyricHandler =
		new android.os.Handler(android.os.Looper.getMainLooper());
	private static boolean lyricNotifyPending;

	public static void addLyricListener(LyricListener l) {
		if (l != null && !lyricListeners.contains(l)) {
			lyricListeners.add(l);
		}
	}

	public static void removeLyricListener(LyricListener l) {
		lyricListeners.remove(l);
	}

	private static void notifyLyricChanged() {
		if (lyricListeners.isEmpty() || lyricNotifyPending) {
			return;
		}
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

	public static void updateCmsg(byte[] b)
	{
		StringBuilder stb = new StringBuilder(engineLog);
		if (stb.length() > 16000) {
			stb.delete(0, stb.length() - 8000);
		}
		int len = 0;
		while (len < b.length && b[len] != 0) len++;
		String line = com.xperia64.timidityae.util.TextDecoder.decode(b, 0, len);
		// The engine's own messages only live in engineLog otherwise, which is
		// invisible from adb; mirror them in debug builds so a SoundFont that
		// fails to load can be diagnosed without a screen recording.
		if (BuildConfig.DEBUG) Log.d("TiMidityEngine", line);
		stb.append(line);
		stb.append("\n");
		engineLog = stb.toString();
		notifyLyricChanged();
	}

	// Used by native (TiMidity++)
	@SuppressWarnings("unused")
	public static void updateMaxChannels(int val) {
		MAX_CHANNELS = val;
	}

	// Used by native (TiMidity++)
	@SuppressWarnings("unused")
	public static void updateProgramInfo(int ch, int prog) {
		if (ch < MAX_CHANNELS)
			programs.set(ch, prog);
	}

	/** Used by native (TiMidity++): the effective bank of a channel. */
	@SuppressWarnings("unused")
	public static void updateBankInfo(int ch, int bank) {
		if (ch < MAX_CHANNELS)
			banks.set(ch, bank);
	}

	/** Mute state is owned by the mixer UI and mirrored into the engine. */
	public static void setChannelMuted(int ch, boolean mute) {
		if (ch < 0 || ch >= MAX_CHANNELS)
			return;
		while (muted.size() <= ch)
			muted.add(false);
		muted.set(ch, mute);
		setChannelMuteTimidity(ch, mute ? 1 : 0);
	}

	public static boolean isChannelMuted(int ch) {
		return ch >= 0 && ch < muted.size() && muted.get(ch);
	}

	public static void clearChannelMutes() {
		for (int i = 0; i < muted.size(); i++)
			muted.set(i, false);
		clearChannelMutesTimidity();
	}

	// Used by native (TiMidity++)
	@SuppressWarnings("unused")
	public static void updateVolInfo(int ch, int vol) {
		if (ch < MAX_CHANNELS)
			volumes.set(ch, vol);
	}

	// Used by native (TiMidity++)
	@SuppressWarnings("unused")
	public static void updateDrumInfo(int ch, int isDrum) {
		if (ch < MAX_CHANNELS)
			drums.set(ch, (isDrum != 0));
	}

	// Used by native (TiMidity++)
	@SuppressWarnings("unused")
	public static void updateTempo(int t, int tr) {
		playbackTempo = t;
		playbackPercentage = tr;
		//System.out.println("T: "+t+" tr "+tr);
		// TODO something
		// int x = (int) (500000 / (double) t * 120 * (double) tr / 100 + 0.5);
		// System.out.println("T: "+t+ " TR: "+tr+" X: "+x);
	}

	// Used by native (TiMidity++)
	@SuppressWarnings("unused")
	public static void updateMaxVoice(int vvv) {
		maxvoice = vvv;
	}

	// Used by native (TiMidity++)
	@SuppressWarnings("unused")
	public static void updateKey(int k) {
		keyOffset = k;
	}

	// Used by native (SoX)
	@SuppressWarnings("unused")
	public static void soxOverDone()
	{
		if (mAudioTrack != null) {
			try {
				// Write an extra two seconds of silence to ensure we've flushed fully
				if(state != STATE_REQSTOP) {
					state = STATE_STOPPING;
					buffsox(new short[(rate) * soxChan], ((rate) * soxChan));
					mAudioTrack.flush();
				}
				mAudioTrack.stop();
			} catch (IllegalStateException ignored) {}
			mAudioTrack.release();
		}
		state = STATE_IDLE;
	}
}
