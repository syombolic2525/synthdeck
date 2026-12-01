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
import com.xperia64.timidityae.synth.EngineManager;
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
	private static native int prepareTimidity(String config, String config2, int jmono, int jcustResamp, int jPresSil, int jreloading, int jfreeInsts, int jverbosity, int jvolume);
	private static native int loadSongTimidity(String filename);

	public static native void controlTimidityNative(int jcmd, int jcmdArg);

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
		controlTimidityNative(jcmd, jcmdArg);
	}

	public static native void setChannelTimidityNative(int jchan, int jprog);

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
			engine.setChannelMute(jchan & 0xF, jmute != 0);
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
	public static native long getPlaybackTimeMsTimidityNative();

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

	/** Exact speaker-synced playback time in milliseconds for lookahead Piano Roll. */
	public static long getPlaybackTimeMs() {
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
			SynthesisEngine f = fluidEngine;
			if (f != null) {
				long ms = f.getPlaybackTimeMs();
				if (ms >= 0L) return ms;
			} else {
				try {
					long ms = getPlaybackTimeMsTimidityNative();
					if (ms >= 0L) return ms;
				} catch (Throwable ignored) {}
			}
		}
		return Math.max(0L, currTime * 1000L);
	}

	/**
	 * Engine time adjusted for the audible output delay (Bluetooth sinks buffer
	 * ahead of the speaker). Used by visuals and the media-session position.
	 */
	public static long getAudiblePlaybackTimeMs() {
		return com.xperia64.timidityae.synth.OutputLatency.audiblePositionMs(getPlaybackTimeMs());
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

	public static native int decompressSFArk(String from, String to);

	public static native int soxInit(int jreloading, int jrate);
	public static native int soxPlay(String jfileName, String[][] jeffects, int jignoreSafety);
	public static native void soxSeek(int jtime);
	public static native void soxStop();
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

	public static int MAX_CHANNELS = 32;
	public static volatile int currsamp = 0;
	public static ArrayList<Integer> programs = new ArrayList<>();
	public static ArrayList<Boolean> custInst = new ArrayList<>();
	public static ArrayList<Integer> volumes = new ArrayList<>();
	public static ArrayList<Boolean> custVol = new ArrayList<>();
	public static ArrayList<Boolean> drums = new ArrayList<>();
	public static ArrayList<Integer> banks = new ArrayList<>();
	public static ArrayList<Boolean> muted = new ArrayList<>();
	public static int[] channelVoices = new int[MAX_CHANNELS];
	public static volatile String currentLyric = "";
	public static volatile String engineLog = "";
	private static int overwriteLyricAt = 0;
	public static volatile int exceptional = 0;
	public static volatile int playbackPercentage = 100;
	public static volatile int playbackTempo = 500000;
	public static volatile int tempoCount = 0;
	public static volatile int voice;
	public static volatile int maxvoice = 256;
	public static volatile int keyOffset = 0;

	static volatile boolean dataWritten = false;
	private static volatile SynthesisEngine fluidEngine;
	static volatile boolean shouldPlayNow = true;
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

	static volatile WavWriter currentWavWriter = null;

	public static synchronized void pause() {
		if (state == STATE_PLAYING || state == STATE_PAUSED) {
			if (state == STATE_PAUSED) {
				switch (mediaBackendFormat) {
					case FMT_MEDIAPLAYER:
						MediaPlayer mp = mMediaPlayer;
						if (mp != null) {
							try {
								mp.start();
							} catch (IllegalStateException ignored) {}
						}
						state = STATE_PLAYING;
						break;
					case FMT_SOX:
						synchronized (audioTrackLock) {
							if (mAudioTrack != null) {
								try {
									mAudioTrack.play();
								} catch (Exception e) {
									Log.w(TAG, "SoX AudioTrack.play failed", e);
								}
							}
						}
						state = STATE_PLAYING;
						break;
					case FMT_TIMIDITY:
						if (fluidEngine == null) controlTimidity(Constants.jni_tim_continue, 0);
						if (!isWritingWav()) {
							synchronized (audioTrackLock) {
								if (mAudioTrack != null) {
									try {
										mAudioTrack.play();
									} catch (Exception e) {
										Log.w(TAG, "AudioTrack.play failed", e);
									}
								}
							}
						}
						state = STATE_PLAYING;
						break;
				}
			} else {
				state = STATE_PAUSED;
				switch (mediaBackendFormat) {
					case FMT_MEDIAPLAYER:
						MediaPlayer mp = mMediaPlayer;
						if (mp != null) {
							try {
								mp.pause();
							} catch (IllegalStateException ignored) {}
						}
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
						break;
					case FMT_TIMIDITY:
						if (fluidEngine == null) controlTimidity(Constants.jni_tim_pause, 0);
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
						break;
				}
			}
		}
	}

	private static boolean isWritingWav() {
		WavWriter w = currentWavWriter;
		return w != null && !w.finishedWriting;
	}

	public static void stop() {
		state = STATE_REQSTOP;
		switch (mediaBackendFormat) {
			case FMT_MEDIAPLAYER:
				MediaPlayer mp = mMediaPlayer;
				if (mp != null) {
					mp.setOnCompletionListener(null);
					try {
						mp.stop();
					} catch (IllegalStateException ignored) {}
				}
				state = STATE_IDLE;
				break;
			case FMT_SOX:
				soxStop();
				pauseAndFlushTrack();
				break;
			case FMT_TIMIDITY:
				if (fluidEngine != null) {
					fluidEngine.stop();
				} else {
					controlTimidity(Constants.jni_tim_stop, 0);
				}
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

	public static void seekTo(int time) {
		PlaybackState oldstate = state;
		if (oldstate != STATE_PLAYING && oldstate != STATE_PAUSED && oldstate != STATE_SEEKING) {
			return;
		}
		switch (mediaBackendFormat) {
			case FMT_MEDIAPLAYER:
				MediaPlayer mp = mMediaPlayer;
				if (mp != null) {
					try {
						mp.seekTo(time);
					} catch (IllegalStateException ignored) {}
				}
				break;
			case FMT_SOX:
				state = STATE_SEEKING;
				soxSeek(time);
				flushTrack();
				if (state == STATE_SEEKING) state = oldstate;
				break;
			case FMT_TIMIDITY:
				state = STATE_SEEKING;
				if (fluidEngine != null) {
					fluidEngine.seekTo(time);
				} else {
					controlTimidity(Constants.jni_tim_jump, time);
					if (!onMainThread()) {
						waitUntilReady();
					}
				}
				if (state == STATE_SEEKING) state = oldstate;
				break;
		}
	}

	private static final String TAG = "JNIHandler";
	private static final long WAIT_READY_TIMEOUT_MS = 30000L;
	private static final long WAIT_STABLE_TIMEOUT_MS = 15000L;
	private static final long WAIT_STOP_TIMEOUT_MS = 20000L;
	private static final long WAIT_PLAYBACK_END_MAX_MS = 30L * 60L * 1000L;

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
		if (mediaBackendFormat == MediaFormat.FMT_MEDIAPLAYER) {
			final long deadline = SystemClock.uptimeMillis() + WAIT_PLAYBACK_END_MAX_MS;
			while (state != STATE_IDLE && state != STATE_ERROR && state != STATE_UNINIT) {
				if (SystemClock.uptimeMillis() >= deadline) {
					Log.w(TAG, "MediaPlayer playback still running after cap; continuing");
					return;
				}
				try {
					Thread.sleep(50);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					return;
				}
			}
			return;
		}
		try {
			Thread t = playThread;
			if (t != null) {
				t.join(WAIT_PLAYBACK_END_MAX_MS);
				if (t.isAlive()) {
					Log.w(TAG, "playback still running after " + WAIT_PLAYBACK_END_MAX_MS + " ms; continuing");
				}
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

	public static void setupOutputFile(String filename) {
		closeOutputPfd();
		WavWriter w = new WavWriter();
		w.setupOutputFile(filename, (channelMode < 2), rate);
		currentWavWriter = w;
	}

	public static void setupOutputFile(android.os.ParcelFileDescriptor pfd) {
		closeOutputPfd();
		outputPfd = pfd;
		WavWriter w = new WavWriter();
		w.setupOutputFile(pfd.getFileDescriptor(), (channelMode < 2), rate);
		currentWavWriter = w;
	}

	private static volatile android.os.ParcelFileDescriptor outputPfd = null;

	static void closeOutputPfd() {
		android.os.ParcelFileDescriptor p = outputPfd;
		outputPfd = null;
		if (p != null) {
			try {
				p.close();
			} catch (IOException ignored) {}
		}
	}

	static void abortOutputFile() {
		WavWriter w = currentWavWriter;
		currentWavWriter = null;
		if (w != null && !w.finishedWriting) {
			try {
				w.finishOutput();
			} catch (Exception ignored) {}
		}
		closeOutputPfd();
	}

	private static volatile int lastOutRate = 0;
	private static volatile int lastOutChannels = 0;
	private static volatile int lastOutBuffer = 0;

	private static void rememberOutput(int outRate, int outChannels, int outBuffer) {
		lastOutRate = outRate;
		lastOutChannels = outChannels;
		lastOutBuffer = outBuffer;
	}

	private static AudioTrack buildAudioTrack(int outRate, int outChannels, int requestedBuf) {
		int chMask = outChannels == 2 ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO;
		int minBuf = AudioTrack.getMinBufferSize(outRate, chMask, AudioFormat.ENCODING_PCM_16BIT);
		int frame = outChannels * 2;
		int buf = Math.max(requestedBuf, minBuf > 0 ? minBuf : 8192);
		buf = ((buf + frame - 1) / frame) * frame;
		AudioAttributes attrs = mAudioAttributes;
		if (attrs == null) {
			attrs = new AudioAttributes.Builder()
					.setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
					.setUsage(AudioAttributes.USAGE_MEDIA)
					.build();
			mAudioAttributes = attrs;
		}
		return new AudioTrack.Builder()
				.setAudioAttributes(attrs)
				.setAudioFormat(new AudioFormat.Builder()
						.setChannelMask(chMask)
						.setEncoding(AudioFormat.ENCODING_PCM_16BIT)
						.setSampleRate(outRate)
						.build())
				.setBufferSizeInBytes(buf)
				.setTransferMode(AudioTrack.MODE_STREAM)
				.build();
	}

	private static void releaseAudioTrack(boolean drain) {
		AudioTrack old;
		synchronized (audioTrackLock) {
			old = mAudioTrack;
			mAudioTrack = null;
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
		}
	}

	/** Rebuilds the stream ONLY after ERROR_DEAD_OBJECT while actively playing. */
	private static boolean recreateOutput() {
		synchronized (audioTrackLock) {
			if (state != STATE_PLAYING || lastOutRate <= 0 || lastOutChannels <= 0) return false;
			AudioTrack old = mAudioTrack;
			try {
				AudioTrack fresh = buildAudioTrack(lastOutRate, lastOutChannels, lastOutBuffer);
				if (fresh.getState() != AudioTrack.STATE_INITIALIZED) {
					fresh.release();
					return false;
				}
				fresh.play();
				mAudioTrack = fresh;
			} catch (Exception e) {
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

	/** Complete-write loop with dead-object recovery (never drops short writes). */
	private static void writeOutput(byte[] data, int off, int len) {
		int pos = off;
		int rem = len;
		while (rem > 0 && state != STATE_REQSTOP && state != STATE_STOPPING && state != STATE_IDLE) {
			AudioTrack t = mAudioTrack;
			if (t == null) return;
			try {
				int written = t.write(data, pos, rem);
				if (written > 0) {
					pos += written;
					rem -= written;
				} else if (written == AudioTrack.ERROR_DEAD_OBJECT) {
					if (!recreateOutput()) return;
				} else {
					// Paused, invalid state, or transient 0-byte return: don't spin or recreate while paused.
					if (state == STATE_PAUSED) {
						try {
							Thread.sleep(20);
						} catch (InterruptedException e) {
							Thread.currentThread().interrupt();
							return;
						}
					} else {
						return;
					}
				}
			} catch (IllegalStateException ignored) {
				return;
			}
		}
	}

	private static void writeOutput(short[] data, int off, int len) {
		int pos = off;
		int rem = len;
		while (rem > 0 && state != STATE_REQSTOP && state != STATE_STOPPING && state != STATE_IDLE) {
			AudioTrack t = mAudioTrack;
			if (t == null) return;
			try {
				int written = t.write(data, pos, rem);
				if (written > 0) {
					pos += written;
					rem -= written;
				} else if (written == AudioTrack.ERROR_DEAD_OBJECT) {
					if (!recreateOutput()) return;
				} else {
					if (state == STATE_PAUSED) {
						try {
							Thread.sleep(20);
						} catch (InterruptedException e) {
							Thread.currentThread().interrupt();
							return;
						}
					} else {
						return;
					}
				}
			} catch (IllegalStateException ignored) {
				return;
			}
		}
	}

	private static byte[] monoScratch;

	@SuppressWarnings("unused")
	public static void buffit(byte[] data, int length) {
		dataWritten = true;
		boolean writingWav = isWritingWav();
		if (!writingWav) {
			AudioTap.feed(data, length, channelMode == 1);
		}
		if (shouldPlayNow) {
			if (channelMode == 0) {
				int monoLen = length / 2;
				if (monoScratch == null || monoScratch.length < monoLen) {
					monoScratch = new byte[monoLen];
				}
				byte[] mono = monoScratch;
				for (int i = 0; i < monoLen / 2; ++i) {
					int left = (data[i * 4 + 1] << 8) | (data[i * 4] & 0xff);
					int right = (data[i * 4 + 3] << 8) | (data[i * 4 + 2] & 0xff);
					int avg = (left + right + 1) >> 1;
					mono[i * 2 + 1] = (byte) ((avg >> 8) & 0xff);
					mono[i * 2] = (byte) (avg & 0xff);
				}
				if (writingWav) {
					try {
						WavWriter w = currentWavWriter;
						if (w != null) w.write(mono, 0, monoLen);
					} catch (IOException e) {
						Log.e(TAG, "WavWriter mono write failed", e);
					}
				} else {
					writeOutput(mono, 0, monoLen);
				}
			} else {
				if (writingWav) {
					try {
						WavWriter w = currentWavWriter;
						if (w != null) w.write(data, 0, length);
					} catch (IOException e) {
						Log.e(TAG, "WavWriter write failed", e);
					}
				} else {
					writeOutput(data, 0, length);
				}
			}
		}
	}

	private static byte[] s16Scratch;

	/**
	 * Direct short[] stereo path for FluidSynth live playback (avoids byte[] repack),
	 * falling back to buffit() for mono downmix or WAV export.
	 */
	public static void outputS16(short[] data, int frames) {
		if (data == null || frames <= 0) return;
		dataWritten = true;
		boolean writingWav = isWritingWav();
		if (channelMode == 2 && !writingWav) {
			int samples = frames * 2;
			AudioTap.feedShorts(data, samples, 2);
			if (shouldPlayNow) {
				writeOutput(data, 0, samples);
			}
			return;
		}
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

	@SuppressWarnings("unused")
	private static void buffsox(short[] data, int length) {
		AudioTap.feedShorts(data, length, soxChan);
		writeOutput(data, 0, length);
		while (state == STATE_PAUSED) {
			try {
				Thread.sleep(40);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				break;
			}
		}
	}

	private static AudioAttributes mAudioAttributes;

	public static int init(String path, String file, int mono, int resamp, int b, int r, boolean preserveSilence, boolean reloading, boolean freeInsts, int verbosity, int v) {
		if (state == STATE_UNINIT) {
			mAudioAttributes = new AudioAttributes.Builder()
					.setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
					.setUsage(AudioAttributes.USAGE_MEDIA)
					.build();
			int safeResamp = (resamp >= 0 && resamp < Globals.sampls.length) ? resamp : 0;
			Log.i(TAG, String.format(Locale.US, "Opening Timidity: Path=%s cfg=%s resample=%s mono=%d buffer=%d rate=%d",
					path, file, Globals.sampls[safeResamp], mono, b, r));
			volumes.clear();
			programs.clear();
			drums.clear();
			custInst.clear();
			custVol.clear();
			banks.clear();
			muted.clear();
			for (int i = 0; i < MAX_CHANNELS; i++) {
				volumes.add(75);
				programs.add(0);
				drums.add(i == 9);
				custInst.add(false);
				custVol.add(false);
				banks.add(0);
				muted.add(false);
			}
			channelMode = mono;
			rate = r > 0 ? r : 44100;
			buffer = b > 0 ? b : SettingsStorage.recommendedBufferSize(rate, mono == 2);
			if (mMediaPlayer == null)
				mMediaPlayer = new MediaPlayer();

			Context appContext = TimidityApplication.appContext();
			SynthesisEngine chosen = (appContext == null) ? null : EngineManager.active(appContext);
			fluidEngine = (chosen != null && EngineManager.ID_FLUIDSYNTH.equals(chosen.id())
					&& chosen.isAvailable()) ? chosen : null;
			if (fluidEngine != null && channelMode == 1) {
				channelMode = 0;
			}
			int code;
			if (fluidEngine != null) {
				code = fluidEngine.init(path, file, channelMode, safeResamp, buffer, rate, preserveSilence,
						reloading, freeInsts, verbosity, v);
				soxInit(reloading ? 1 : 0, rate);
				Log.i(TAG, "FluidSynth init returned " + code + " for " + path + file);
			} else {
				int timCode = prepareTimidity(path, path + file, (channelMode == 1) ? 1 : 0, safeResamp,
						preserveSilence ? 1 : 0, reloading ? 1 : 0, freeInsts ? 1 : 0, verbosity, v);
				soxInit(reloading ? 1 : 0, rate);
				code = timCode;
				Log.i(TAG, "prepareTimidity returned " + code + " for " + path + file);
			}
			state = STATE_IDLE;
			return code;
		} else {
			return -99;
		}
	}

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

	private static void resetVars() {
		errorReason = "";
		if (mediaBackendFormat == MediaFormat.FMT_TIMIDITY) {
			keyOffset = 0;
			tempoCount = 0;
			playbackPercentage = 100;
			playbackTempo = 500000;
			voice = 0;
			currentLyric = "";
			engineLog = "";
			notifyLyricChanged();
			overwriteLyricAt = 0;
			dataWritten = false;
			shouldPlayNow = true;
			ensureChannelState();
			for (int i = 0; i < MAX_CHANNELS; i++) {
				volumes.set(i, 75);
				programs.set(i, 0);
				drums.set(i, i == 9);
				custInst.set(i, false);
				custVol.set(i, false);
				banks.set(i, 0);
				muted.set(i, false);
			}
			clearChannelMutesTimidity();
		}
	}

	private static volatile Thread playThread;

	public static int play(final String songTitle) {
		return play(songTitle, new File(songTitle).exists());
	}

	public static int play(final String songTitle, boolean exists) {
		final boolean exportingWav = isWritingWav();
		final MediaFormat targetFmt = exportingWav ? MediaFormat.FMT_TIMIDITY : Globals.determineFormat(songTitle);
		Log.i(TAG, "play(" + songTitle + ") state=" + state + " exists=" + exists + " fmt=" + targetFmt + " export=" + exportingWav);
		if (exists) {
			if (state == STATE_IDLE || state == STATE_ERROR) {
				currentSongPath = songTitle;
				state = STATE_LOADING;
				mediaBackendFormat = targetFmt;
				resetVars();

				switch (mediaBackendFormat) {
					case FMT_MEDIAPLAYER:
						try {
							if (mMediaPlayer == null) mMediaPlayer = new MediaPlayer();
							mMediaPlayer.setOnCompletionListener(null);
							mMediaPlayer.reset();
							mMediaPlayer.setAudioAttributes(mAudioAttributes != null
									? mAudioAttributes
									: new AudioAttributes.Builder()
											.setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
											.setUsage(AudioAttributes.USAGE_MEDIA)
											.build());
							mMediaPlayer.setVolume(1.0f, 1.0f);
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
						} catch (Exception e) {
							Log.e(TAG, "MediaPlayer failed for " + songTitle, e);
							errorReason = e.getMessage() != null ? e.getMessage() : "MediaPlayer error";
							state = STATE_ERROR;
							return -1;
						}
						break;

					case FMT_SOX:
						playThread = new Thread(new Runnable() {
							public void run() {
								Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
								try {
									int ch = soxChannels(songTitle);
									if (ch <= 0) {
										errorReason = "Cannot open audio file with SoX";
										state = STATE_ERROR;
										return;
									}
									soxChan = (ch >= 2) ? 2 : 1;
									AudioTrack track = buildAudioTrack(rate, soxChan, buffer);
									if (track.getState() != AudioTrack.STATE_INITIALIZED) {
										track.release();
										exceptional |= 1;
										errorReason = "AudioTrack init failed";
										state = STATE_ERROR;
										return;
									}
									synchronized (audioTrackLock) {
										mAudioTrack = track;
									}
									rememberOutput(rate, soxChan, buffer);
									track.play();
									state = STATE_PLAYING;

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
									boolean normalEnd = (state == STATE_PLAYING || state == STATE_STOPPING);
									releaseAudioTrack(normalEnd);
									if (state != STATE_ERROR) {
										state = STATE_IDLE;
									}
								}
							}
						}, "timidity-sox-play");
						playThread.start();
						break;

					case FMT_TIMIDITY:
						playThread = new Thread(new Runnable() {
							public void run() {
								Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
								try {
									if (!exportingWav) {
										int outCh = (channelMode == 2) ? 2 : 1;
										AudioTrack track = buildAudioTrack(rate, outCh, buffer);
										if (track.getState() != AudioTrack.STATE_INITIALIZED) {
											track.release();
											exceptional |= 1;
											errorReason = "AudioTrack init failed";
											state = STATE_ERROR;
											return;
										}
										synchronized (audioTrackLock) {
											mAudioTrack = track;
										}
										rememberOutput(rate, outCh, buffer);
										try {
											track.play();
										} catch (Exception e) {
											Log.e(TAG, "AudioTrack.play() failed", e);
											exceptional |= 1;
										}
									}
									state = STATE_PLAYING;
									SynthesisEngine eng = fluidEngine;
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
									WavWriter w = currentWavWriter;
									if (w != null && !w.finishedWriting) {
										w.finishOutput();
									}
									currentWavWriter = null;
									closeOutputPfd();

									boolean drain = !exportingWav && (state == STATE_PLAYING || state == STATE_STOPPING);
									releaseAudioTrack(drain);
									if (state != STATE_ERROR) {
										state = STATE_IDLE;
									}
								}
							}
						}, "timidity-synth-play");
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

	@SuppressWarnings("unused")
	public static void controlCallback(int y) {
		final String[] control = {
				"PM_REQ_MIDI", "PM_REQ_INST_NAME", "PM_REQ_DISCARD", "PM_REQ_FLUSH",
				"PM_REQ_GETQSIZ", "PM_REQ_SETQSIZ", "PM_REQ_GETFRAGSIZ", "PM_REQ_RATE",
				"PM_REQ_GETSAMPLES", "PM_REQ_PLAY_START", "PM_REQ_PLAY_END", "PM_REQ_GETFILLABLE",
				"PM_REQ_GETFILLED", "PM_REQ_OUTPUT_FINISH", "PM_REQ_DIVISIONS"
		};
		if (BuildConfig.DEBUG) {
			String name = (y >= 0 && y < control.length) ? control[y] : "UNKNOWN";
			Log.d(TAG, "TiMidity++ Command: " + y + " " + name);
		}
		if (y == 10 && state != STATE_ERROR) {
			// Let playThread's finally block finish WavWriter and release AudioTrack
			// before transitioning to STATE_IDLE.
			state = STATE_STOPPING;
		}
	}

	@SuppressWarnings("unused")
	public static int bufferSize() {
		if (isWritingWav()) {
			// Sentinel telling droid_a.c PM_REQ_GETFILLED that no hardware track is draining.
			return -1;
		}
		AudioTrack t = mAudioTrack;
		if (t == null) return 0;
		try {
			long frames = t.getPlaybackHeadPosition() & 0xFFFFFFFFL;
			long bytes = frames * t.getChannelCount() * 2L;
			return (int) Math.min(Integer.MAX_VALUE, bytes);
		} catch (IllegalStateException e) {
			return 0;
		}
	}

	@SuppressWarnings("unused")
	public static void finishCallback() {
		// playThread's finally block sets STATE_IDLE after WAV flush + track release.
		if (state != STATE_ERROR) {
			state = STATE_STOPPING;
		}
	}

	@SuppressWarnings("unused")
	public static void flushTrack() {
		synchronized (audioTrackLock) {
			AudioTrack t = mAudioTrack;
			if (t == null) return;
			try {
				boolean wasPlaying = (t.getPlayState() == AudioTrack.PLAYSTATE_PLAYING);
				if (wasPlaying) {
					t.pause();
				}
				t.flush();
				if (wasPlaying && state != STATE_PAUSED && state != STATE_REQSTOP) {
					t.play();
				}
			} catch (IllegalStateException ignored) {}
		}
	}

	@SuppressWarnings({"unused", "WeakerAccess"})
	public static void initSeekBar(int seeker) {
		maxTime = seeker;
	}

	@SuppressWarnings("unused")
	public static void updateSeekBar(int seekIt, int voices) {
		currTime = seekIt;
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

	@SuppressWarnings("unused")
	public static void updateLyrics(byte[] b) {
		if (b == null || b.length < 3) return;
		final StringBuilder stb = new StringBuilder(currentLyric);
		final StringBuilder tmpBuild = new StringBuilder();
		boolean isNormalLyric = (b[0] == 'L');
		boolean isNewline = (b[0] == 'N');
		boolean isComment = (b[0] == 'Q');

		int len = 0;
		while (2 + len < b.length && b[2 + len] != 0) len++;
		tmpBuild.append(com.xperia64.timidityae.util.TextDecoder.decode(b, 2, len));
		if (isComment) {
			stb.append(tmpBuild);
			stb.append('\n');
			overwriteLyricAt = stb.length();
		} else if (isNewline || isNormalLyric) {
			if (isNewline) {
				stb.append('\n');
				overwriteLyricAt = stb.length();
			}
			int start = Math.max(0, Math.min(overwriteLyricAt, stb.length()));
			stb.replace(start, stb.length(), tmpBuild.toString());
		} else {
			stb.append(tmpBuild);
			stb.append('\n');
			overwriteLyricAt = stb.length();
		}
		currentLyric = stb.toString();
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
		StringBuilder stb = new StringBuilder(engineLog);
		if (stb.length() > 16000) {
			stb.delete(0, stb.length() - 8000);
		}
		int len = 0;
		while (len < b.length && b[len] != 0) len++;
		String line = com.xperia64.timidityae.util.TextDecoder.decode(b, 0, len);
		if (BuildConfig.DEBUG) Log.d("TiMidityEngine", line);
		stb.append(line).append('\n');
		engineLog = stb.toString();
		notifyLyricChanged();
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
		if (ch >= 0 && ch < programs.size()) programs.set(ch, prog);
	}

	@SuppressWarnings("unused")
	public static void updateBankInfo(int ch, int bank) {
		if (ch >= 0 && ch < banks.size()) banks.set(ch, bank);
	}

	public static void setChannelMuted(int ch, boolean mute) {
		if (ch < 0 || ch >= MAX_CHANNELS) return;
		while (muted.size() <= ch) muted.add(false);
		muted.set(ch, mute);
		setChannelMuteTimidity(ch, mute ? 1 : 0);
	}

	public static boolean isChannelMuted(int ch) {
		return ch >= 0 && ch < muted.size() && muted.get(ch);
	}

	public static void clearChannelMutes() {
		for (int i = 0; i < muted.size(); i++) muted.set(i, false);
		clearChannelMutesTimidity();
	}

	@SuppressWarnings("unused")
	public static void updateVolInfo(int ch, int vol) {
		if (ch >= 0 && ch < volumes.size()) volumes.set(ch, vol);
	}

	@SuppressWarnings("unused")
	public static void updateDrumInfo(int ch, int isDrum) {
		if (ch >= 0 && ch < drums.size()) drums.set(ch, (isDrum != 0));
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
		if (state != STATE_ERROR) {
			state = STATE_STOPPING;
		}
	}
}
