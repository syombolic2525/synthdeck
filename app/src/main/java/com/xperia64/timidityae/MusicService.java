/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae;

import com.xperia64.timidityae.util.AppBroadcast;
import com.xperia64.timidityae.util.MusicDocument;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.pm.ServiceInfo;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;
import android.app.Service;
import android.appwidget.AppWidgetManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.BitmapFactory;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;
import androidx.media3.session.MediaStyleNotificationHelper;

import android.os.SystemClock;
import androidx.annotation.RequiresApi;
import androidx.core.app.NotificationCompat;
import android.telephony.PhoneStateListener;
import android.telephony.TelephonyManager;
import android.util.Log;
import android.util.SparseIntArray;
import android.view.KeyEvent;
import android.widget.RemoteViews;
import android.widget.Toast;

import com.xperia64.timidityae.gui.TimidityAEWidgetProvider;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.ObjectSerializer;
import com.xperia64.timidityae.util.SettingsStorage;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Random;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

@UnstableApi
public class MusicService extends MediaSessionService {

	private static volatile boolean serviceAlive = false;

	public static boolean isRunning() {
		return serviceAlive;
	}

	public static boolean hasRestorableQueue(Context ctx) {
		return com.xperia64.timidityae.util.PlaybackQueueSnapshot.hasSaved(ctx);
	}

	public ArrayList<String> playList;
	public SparseIntArray shuffledIndices;
	public SparseIntArray reverseShuffledIndices; // HashMap<Integer, Integer>
	public int currSongNumber = -1;
	public int realSongNumber = -1;
	//public boolean shouldStart; // In case I ever enable loading but not immediately playing a song.
	public volatile boolean shouldAdvance = true;
	public String currFold;
	public int loopMode = 1;
	public int shuffleMode = 0;
	public volatile boolean paused;
	public volatile boolean fullStop = false;
	public boolean foreground = false;
	public boolean fixedShuffle = true;
	volatile boolean breakLoops = false;
	final java.util.concurrent.atomic.AtomicLong playGeneration = new java.util.concurrent.atomic.AtomicLong(0);
	private volatile String singleExportUri;
	private static int abA = -1, abB = -1;
	public static int repeatStart() { return abA; }
	public static int repeatEnd() { return abB; }
	private long lastAbSeek;
	private final Runnable repeatTick = new Runnable() {
		@Override public void run() {
			if (abB <= abA || abA < 0 || serviceDestroyed || !JNIHandler.isActive() || JNIHandler.isExportingWav()) return;
			long now = SystemClock.elapsedRealtime();
			int curPos = currentBackendPos();
			if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING &&
					curPos >= abB && now - lastAbSeek >= 500) {
				lastAbSeek = now;
				JNIHandler.seekTo(abA);
				if (JNIHandler.mediaBackendFormat != JNIHandler.MediaFormat.FMT_MEDIAPLAYER) {
					JNIHandler.currTime = abA;
				}
				updateMediaSession(currTitle, paused);
				curPos = abA;
			}
			if (!paused) {
				long remainMs = (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER)
						? Math.max(0L, (long) abB - curPos)
						: Math.max(0L, ((long) abB - curPos) * 1000L);
				long delay = remainMs > 1500L ? Math.min(500L, remainMs / 3L) : 100L;
				handler.postDelayed(this, delay);
			}
		}
	};
	private static int currentBackendPos() {
		if (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER) {
			long ms = JNIHandler.getPlaybackTimeMs();
			if (ms >= 0) {
				int p = (int) Math.min(Integer.MAX_VALUE, ms);
				JNIHandler.currTime = p;
				return p;
			}
		}
		return JNIHandler.currTime;
	}

	private void chooseRepeatMarker() {
		if (!JNIHandler.isActive()) return;
		int now = currentBackendPos();
		int message;
		String label = null;
		if (abB >= 0) {
			clearRepeat();
			message = R.string.ab_cleared;
		} else if (abA < 0) {
			abA = now;
			message = R.string.ab_a_set;
		} else if (now <= abA + (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER ? 500 : 1)) {
			message = R.string.ab_too_short;
		} else {
			abB = now;
			message = R.string.ab_b_set;
			handler.removeCallbacks(repeatTick);
			handler.post(repeatTick);
		}
		if (message == R.string.ab_a_set) label = getString(R.string.ab_a_set, repeatTime(abA));
		if (message == R.string.ab_b_set) label = getString(R.string.ab_b_set, repeatTime(abA), repeatTime(abB));
		Toast.makeText(this, label == null ? getString(message) : label, Toast.LENGTH_SHORT).show();
	}
	private String repeatTime(int position) {
		int sec = JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER ? position / 1000 : position;
		return String.format(java.util.Locale.US, "%d:%02d", sec / 60, sec % 60);
	}

	private void clearRepeat() {
		abA = abB = -1;
		lastAbSeek = 0;
		handler.removeCallbacks(repeatTick);
	}

	final EngineReloadCoordinator reloadCoord = new EngineReloadCoordinator();
	private volatile boolean serviceDestroyed;
	private JNIHandler.MediaFormat pendingReloadSourceFormat;
	private boolean pendingMidiEngineReload;
	private int pendingReloadKeyOffset;
	private int pendingReloadTempoCount;
	private boolean pendingReloadPreserveKeyTempo;
	private int pendingReloadAbA = -1;
	private int pendingReloadAbB = -1;
	private long pendingReloadUserMuteMask;
	private long pendingReloadSoloMask;
	private com.xperia64.timidityae.util.SongMixPresetStore.SongMixPreset pendingReloadRuntimeMix;
	private volatile boolean startupPresetsApplying;

	/** Thin Android side-effect boundary for reload completion so JVM tests run the exact production finishEngineReload logic. */
	interface ReloadHost {
		android.content.SharedPreferences prefs();
		void startEngineReload();
		void playAfterReloadSucceeded();
		void abandonAudioFocus();
		void sendSoundfontChangedBroadcast();
		void sendRefreshFileBrowserBroadcast();
		void showReloadAppliedToast(String label);
		void showReloadFailedToast(String label, int status);
	}

	ReloadHost reloadHost = new ReloadHost() {
		@Override public android.content.SharedPreferences prefs() { return SettingsStorage.prefs(MusicService.this); }
		@Override public void startEngineReload() { runEngineReload(); }
		@Override public void playAfterReloadSucceeded() { playInternal(true); }
		@Override public void abandonAudioFocus() { MusicService.this.abandonAudioFocus(); }
		@Override public void sendSoundfontChangedBroadcast() {
			Intent sfIntent = new Intent(Constants.ta_rec);
			sfIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_soundfont_changed);
			AppBroadcast.send(MusicService.this, sfIntent);
		}
		@Override public void sendRefreshFileBrowserBroadcast() {
			Intent refresh = new Intent(Constants.ta_rec);
			refresh.putExtra(Constants.ta_cmd, Constants.ta_cmd_refresh_filebrowser);
			AppBroadcast.send(MusicService.this, refresh);
		}
		@Override public void showReloadAppliedToast(String label) {
			if (label != null && !label.isEmpty()) {
				Toast.makeText(MusicService.this, getString(R.string.sf_quick_applied, label), Toast.LENGTH_SHORT).show();
			}
		}
		@Override public void showReloadFailedToast(String label, int status) {
			if (label != null && !label.isEmpty()) {
				Toast.makeText(MusicService.this, getString(R.string.sf_quick_failed, label), Toast.LENGTH_LONG).show();
			} else {
				Toast.makeText(MusicService.this, getString(R.string.tcfg_error, status), Toast.LENGTH_LONG).show();
			}
		}
	};
	boolean phonepause = false;
	PowerManager.WakeLock wl;
	/** Media playback wake lock lifetime; refreshed every notification update. */
	private static final long PLAYBACK_WAKE_LOCK_MS = 30 * 60 * 1000L;
	boolean shouldDoWidget = true;
	int[] widgetIds;
	String currTitle;
	Notification mainNotification;
	PowerManager pm;
	RemoteViews remoteViews;
	Random random = new Random(System.currentTimeMillis());
	private final IBinder musicBind = new MusicBinder();


	@Override
	public IBinder onBind(Intent intent) {
		// Media3 controllers (and the system media-button router) bind with the
		// MediaSessionService action; local activities bind without one and
		// still get the plain binder.
		if (intent != null && MediaSessionService.SERVICE_INTERFACE.equals(intent.getAction())) {
			return super.onBind(intent);
		}
		return musicBind;
	}

	public class MusicBinder extends Binder {
		/** Public so the instrumented tests can reach the service instance. */
		public MusicService getService() {
			return MusicService.this;
		}
	}

	private final Handler handler = new Handler(android.os.Looper.getMainLooper());

	@SuppressLint("NewApi")
	@Override
	public void onTaskRemoved(Intent rootIntent) {
		if (JNIHandler.isExportingWav()) return;

		if (!JNIHandler.isActive() || paused) {
			fullStop = true;
			shouldAdvance = false;
			stop();
			if (wl != null && wl.isHeld()) wl.release();
			ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE); NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE); if (nm != null) { try { nm.cancel(Globals.NOTIFICATION_ID); } catch (Exception ignored) {} }
			foreground = false;
			stopSelf();
		}
	}

	public static PendingIntent createServiceCommandPendingIntent(Context context, int requestCode, int cmd, boolean foregroundStart) {
		int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
		Intent intent = new Intent(context, MusicService.class)
				.setAction(Constants.msrv_rec)
				.putExtra(Constants.msrv_cmd, cmd);
		if (foregroundStart && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			intent.putExtra(Constants.msrv_fg, true);
			return PendingIntent.getForegroundService(context, requestCode, intent, piFlags);
		}
		return PendingIntent.getService(context, requestCode, intent, piFlags);
	}

	@Override
	public int onStartCommand(Intent intent, int flags, int startId) {
		super.onStartCommand(intent, flags, startId);
		if (intent != null) {
			if (intent.getBooleanExtra(Constants.msrv_fg, false) && !foreground) {
				if (!postNotification(currTitle, paused, true)) {
					stopSelf();
					return START_NOT_STICKY;
				}
			}
			if (intent.hasExtra(Constants.msrv_cmd) || Intent.ACTION_MEDIA_BUTTON.equals(intent.getAction())) {
				handleServiceIntent(intent);
			}
		}
		return START_NOT_STICKY;
	}

	/**
	 * Audio focus replaced the old READ_PHONE_STATE / TelephonyManager dance
	 * (audit C6): it needs no permission, it also covers other media apps and
	 * assistant voice prompts, and it never crashes on API 31+.
	 */
	private AudioFocusRequest focusRequest;
	private volatile boolean pausedByFocusLoss = false;
	private volatile boolean duckedByFocusLoss = false;
	private volatile boolean focusLostWhileLoading = false;

	private static final long FOCUS_PAUSE_GRACE_MS = 60000L;
	private final Runnable detachPausedForeground = () -> {
		if (paused && foreground) {
			ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH);
			foreground = false;
		}
	};

	private final AudioManager.OnAudioFocusChangeListener focusChangeListener =
			new AudioManager.OnAudioFocusChangeListener() {
				@Override
				public void onAudioFocusChange(int change) {
					boolean exporting = JNIHandler.isExportingWav();
					switch (change) {
						case AudioManager.AUDIOFOCUS_LOSS:
							handler.removeCallbacks(detachPausedForeground);
							detachPausedForeground.run();
							pausedByFocusLoss = false;
							duckedByFocusLoss = false;
							JNIHandler.setAudioDucked(false);
							if (!exporting) {
								if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING
										|| JNIHandler.state == JNIHandler.PlaybackState.STATE_RESUMING
										|| JNIHandler.state == JNIHandler.PlaybackState.STATE_SEEKING) {
									pauseIfPlaying();
								} else if (JNIHandler.state == JNIHandler.PlaybackState.STATE_LOADING) {
									focusLostWhileLoading = true;
								}
							}
							break;
						case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
							if (!exporting) {
								if (!paused && (JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING
										|| JNIHandler.state == JNIHandler.PlaybackState.STATE_RESUMING
										|| JNIHandler.state == JNIHandler.PlaybackState.STATE_SEEKING)) {
									pauseIfPlaying(true);
								} else if (JNIHandler.state == JNIHandler.PlaybackState.STATE_LOADING) {
									pausedByFocusLoss = true;
									focusLostWhileLoading = true;
								}
							}
							break;
						case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
							if (!exporting) {
								duckedByFocusLoss = true;
								JNIHandler.setAudioDucked(true);
							}
							break;
						case AudioManager.AUDIOFOCUS_GAIN:
							focusLostWhileLoading = false;
							if (duckedByFocusLoss) {
								duckedByFocusLoss = false;
								JNIHandler.setAudioDucked(false);
							}
							if (pausedByFocusLoss && paused
									&& (JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED
										|| JNIHandler.state == JNIHandler.PlaybackState.STATE_SEEKING))
								resumeOrPlay();
							pausedByFocusLoss = false;
							break;
						default:
							break;
					}
				}
			};

	public boolean requestAudioFocus() {
		AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
		if (am == null) return false;
		int result;
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			if (focusRequest == null) {
				focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
						.setAudioAttributes(new AudioAttributes.Builder()
								.setUsage(AudioAttributes.USAGE_MEDIA)
								.setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
								.build())
						.setOnAudioFocusChangeListener(focusChangeListener)
						.setWillPauseWhenDucked(false)
						.build();
			}
			result = am.requestAudioFocus(focusRequest);
		} else {
			result = am.requestAudioFocus(focusChangeListener,
					AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
		}
		return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
	}

	public void abandonAudioFocus() {
		AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
		if (am == null) return;
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			if (focusRequest != null) am.abandonAudioFocusRequest(focusRequest);
		} else {
			am.abandonAudioFocus(focusChangeListener);
		}
	}

	static int resolveValidSongIndex(int primary, int fallback, int size) {
		if (size <= 0) return -1;
		if (primary >= 0 && primary < size) return primary;
		if (fallback >= 0 && fallback < size) return fallback;
		return 0;
	}

	public void genShuffledPlist() {
		if (playList != null) {
			shuffledIndices = new SparseIntArray();
			reverseShuffledIndices = new SparseIntArray();
			ArrayList<Integer> tmp = new ArrayList<>();
			for (int i = 0; i < playList.size(); i++) {
				tmp.add(i);
			}
			Collections.shuffle(tmp);

			for (int i = 0; i < playList.size(); i++) {
				shuffledIndices.put(i, tmp.get(i));
				reverseShuffledIndices.put(tmp.get(i), i);
			}
		}

	}

	private final BroadcastReceiver systemAudioReceiver = new BroadcastReceiver() {
		@Override
		public void onReceive(Context context, Intent intent) {
			if (intent == null || intent.getAction() == null) return;
			String action = intent.getAction();
			if (Intent.ACTION_HEADSET_PLUG.equals(action)) {
				if (isInitialStickyBroadcast()) return;
				com.xperia64.timidityae.synth.OutputLatency.invalidateRouteCache();
				if (JNIHandler.isExportingWav()) return;
				if (intent.getIntExtra("state", -1) == 0) {
					pausedByFocusLoss = false;
					if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING
							|| JNIHandler.state == JNIHandler.PlaybackState.STATE_RESUMING
							|| JNIHandler.state == JNIHandler.PlaybackState.STATE_SEEKING) {
						pauseIfPlaying();
					} else if (JNIHandler.state == JNIHandler.PlaybackState.STATE_LOADING) {
						focusLostWhileLoading = true;
					}
				}
			} else if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(action)) {
				com.xperia64.timidityae.synth.OutputLatency.invalidateRouteCache();
				if (JNIHandler.isExportingWav()) return;
				pausedByFocusLoss = false;
				if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING
						|| JNIHandler.state == JNIHandler.PlaybackState.STATE_RESUMING
						|| JNIHandler.state == JNIHandler.PlaybackState.STATE_SEEKING) {
					pauseIfPlaying();
				} else if (JNIHandler.state == JNIHandler.PlaybackState.STATE_LOADING) {
					focusLostWhileLoading = true;
				}
			}
		}
	};

	private BroadcastReceiver serviceReceiver = new BroadcastReceiver() {
		@Override
		public void onReceive(Context context, Intent intent) {
			handleServiceIntent(intent);
		}
	};

	@SuppressWarnings("unchecked")
	private void handleServiceIntent(Intent intent) {
		if (intent == null || intent.getAction() == null) return;
			if (intent.getAction().equals(Intent.ACTION_MEDIA_BUTTON)) {

				KeyEvent event = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
				if (event != null && event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
					switch (event.getKeyCode()) {
						case KeyEvent.KEYCODE_MEDIA_PLAY:
							resumeOrPlay();
							break;
						case KeyEvent.KEYCODE_MEDIA_PAUSE:
							pauseIfPlaying();
							break;
						case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
							handlePlayOrPauseToggle();
							break;
						case KeyEvent.KEYCODE_MEDIA_NEXT:
							shouldAdvance = false;
							next();
							break;
						case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
							previous();
							break;
						case KeyEvent.KEYCODE_MEDIA_STOP:
							fullStop = true;
							shouldAdvance = false;
							stop();
							break;
					}
				}
			} else {
				int cmd = intent.getIntExtra(Constants.msrv_cmd, Constants.msrv_cmd_error);
				if (intent.hasExtra("songGeneration") && intent.getLongExtra("songGeneration", -1L) != playGeneration.get()) return;
				// System.out.println("Cmd received: "+cmd);

				// Sigh. Here we go:
				Intent outgoingIntent = new Intent();
				switch (cmd) {
					case Constants.msrv_cmd_init_finished:
						if (!reloadCoord.reloadRunning && reloadCoord.playAfterInit && JNIHandler.state != JNIHandler.PlaybackState.STATE_UNINIT) {
							reloadCoord.playAfterInit = false;
							play();
						}
						break;
					case Constants.msrv_cmd_load_plist_play: // We have a new playlist. Load it and the immediate song to load.
						long plistToken = intent.getLongExtra(Constants.msrv_plist_token, 0L);
						ArrayList<String> tmpList = (plistToken != 0L) ? Globals.takePlaylistTransfer(plistToken) : Globals.plist;
						if (tmpList == null) tmpList = Globals.plist;
						int tmpNum = intent.getIntExtra(Constants.msrv_songnum, -1);
						boolean shouldCopyPlist = intent.getBooleanExtra(Constants.msrv_cpplist, true);
						if (shouldCopyPlist) {
							if (tmpList == null || tmpList.isEmpty() || tmpNum < 0 || tmpNum >= tmpList.size()) {
								Globals.plist = null;
								break;
							}
							ArrayList<String> cleanList = new ArrayList<>();
							int cleanNum = -1;
							for (int i = 0; i < tmpList.size(); i++) {
								String item = tmpList.get(i);
								if (!Globals.isPlayablePlaylistEntry(item)) continue;
								if (i == tmpNum) cleanNum = cleanList.size();
								cleanList.add(item);
							}
							if (cleanNum < 0) {
								Globals.plist = null;
								break;
							}
							tmpList = cleanList;
							tmpNum = cleanNum;
							currSongNumber = realSongNumber = tmpNum;
							playList = tmpList;
							genShuffledPlist();
						} else {
							if (playList == null || playList.isEmpty() || tmpNum < 0 || tmpNum >= playList.size()) {
								Globals.plist = null;
								break;
							}
							currSongNumber = tmpNum;
							if (shuffleMode == 1 && shuffledIndices != null) {
								realSongNumber = shuffledIndices.get(tmpNum, tmpNum);
							} else {
								realSongNumber = tmpNum;
							}
						}
						breakLoops = true;
						Globals.plist = null;
						//tmpList = null;
						currFold = intent.getStringExtra(Constants.msrv_currfold);

						if (shuffleMode == 1 && shouldCopyPlist && reverseShuffledIndices != null) { fixedShuffle = false;
							currSongNumber = reverseShuffledIndices.get(realSongNumber, realSongNumber);
						}
						outgoingIntent.setAction(Constants.ta_rec);
						outgoingIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_copy_plist);
						outgoingIntent.putExtra(Constants.ta_highlight, currSongNumber);
						ArrayList<String> loadCopy;
						if (shuffleMode == 1 && shuffledIndices != null) {
							loadCopy = new ArrayList<>();
							for (int i = 0; i < playList.size(); i++) {
								int mapped = shuffledIndices.get(i, i);
								if (mapped >= 0 && mapped < playList.size()) {
									loadCopy.add(playList.get(mapped));
								}
							}
						} else {
							loadCopy = new ArrayList<>(playList);
						}
						Globals.tmpplist = loadCopy;
						outgoingIntent.putExtra(Constants.ta_plist_token, Globals.putPlaylistTransfer(loadCopy));
						AppBroadcast.send(getApplicationContext(), outgoingIntent);
						savePlaybackQueue();
						// if(shouldStart=intent.getBooleanExtra(ServiceStrings.msrv_begin),false)||true)
						// {
						play();
						// }
						break;
					case Constants.msrv_cmd_play: // Initial play cmd
						play();
						break;
					case Constants.msrv_cmd_pause: // Play/pause
						pause();
						break;
					case Constants.msrv_cmd_next: // Next
						shouldAdvance = false;
						next();
						break;
					case Constants.msrv_cmd_prev: // Previous
						previous();
						break;
					case Constants.msrv_cmd_stop: // Stop
						String canceledUri = intent.getStringExtra(Constants.msrv_outuri);
						if (canceledUri != null && !canceledUri.equals(singleExportUri)) break;
						fullStop = true;
						Globals.hardStop = true;
						shouldAdvance = false;
						stop();
						break;
					case Constants.msrv_cmd_loop_mode: // Loop mode
						int tmpMode = intent.getIntExtra(Constants.msrv_loopmode, -1);
						if (tmpMode < 0 || tmpMode > 2)
							break;
						loopMode = tmpMode;
						savePlaybackQueue();
						if (media3Player != null) media3Player.refresh();
						break;
					case Constants.msrv_cmd_shuf_mode: // Shuffle mode
						int tmpShuf = intent.getIntExtra(Constants.msrv_shufmode, 0);
						if (tmpShuf < 0 || tmpShuf > 2) {
							break;
						}
						if (playList == null || playList.isEmpty()) {
							shuffleMode = tmpShuf;
							savePlaybackQueue();
							if (media3Player != null) media3Player.refresh();
							break;
						}
						if (tmpShuf == 1) {
							if (SettingsStorage.reShuffle || reverseShuffledIndices == null || shuffledIndices == null) {
								genShuffledPlist();
							}
							if (reverseShuffledIndices == null || shuffledIndices == null) {
								break;
							}
							shuffleMode = tmpShuf;
							fixedShuffle = false;
							int srcIdx = resolveValidSongIndex(realSongNumber, currSongNumber, playList.size());
							if (srcIdx >= 0) {
								currSongNumber = reverseShuffledIndices.get(srcIdx, srcIdx);
							}
						} else {
							shuffleMode = tmpShuf;
							if (!fixedShuffle) {
								currSongNumber = resolveValidSongIndex(realSongNumber, currSongNumber, playList.size());
								fixedShuffle = true;
							}
						}
						outgoingIntent.setAction(Constants.ta_rec);
						outgoingIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_copy_plist);
						outgoingIntent.putExtra(Constants.ta_highlight, currSongNumber);
						ArrayList<String> shufCopy;
						if (shuffleMode == 1 && shuffledIndices != null) {
							shufCopy = new ArrayList<>();
							for (int i = 0; i < playList.size(); i++) {
								int mapped = shuffledIndices.get(i, i);
								if (mapped >= 0 && mapped < playList.size()) {
									shufCopy.add(playList.get(mapped));
								}
							}
						} else {
							shufCopy = new ArrayList<>(playList);
						}
						Globals.tmpplist = shufCopy;
						outgoingIntent.putExtra(Constants.ta_plist_token, Globals.putPlaylistTransfer(shufCopy));
						AppBroadcast.send(getApplicationContext(), outgoingIntent);
						savePlaybackQueue();
						if (media3Player != null) media3Player.refresh();
						break;
				/*
				 * case ServiceStrings.msrv_cmd_req_time: // Request seekBar times break;
				 */
					case Constants.msrv_cmd_ab_marker:
						chooseRepeatMarker();
						break;
					case Constants.msrv_cmd_seek: // Actually seek
						if (JNIHandler.isExportingWav() || reloadCoord.reloadRunning || !JNIHandler.isActive()) break;
						int seekTarget = intent.getIntExtra(Constants.msrv_seektime, 0);
						int clamped = JNIHandler.maxTime > 0
								? Math.max(0, Math.min(JNIHandler.maxTime, seekTarget))
								: 0;
						JNIHandler.seekTo(clamped);
						JNIHandler.currTime = clamped;
						updateMediaSession(currTitle, paused);
						break;
					case Constants.msrv_cmd_get_fold: // Request current folder
						outgoingIntent.setAction(Constants.ta_rec);
						outgoingIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_load_filebrowser);
						outgoingIntent.putExtra(Constants.ta_currpath, currFold);
						AppBroadcast.send(getApplicationContext(), outgoingIntent);
						break;
					case Constants.msrv_cmd_get_info: // Request player info
						if (playList == null || currSongNumber < 0 || currSongNumber >= playList.size()) break;
						outgoingIntent.setAction(Constants.ta_rec);
						outgoingIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_gui_play_full);
						outgoingIntent.putExtra(Constants.ta_highlight, currSongNumber);
						outgoingIntent.putExtra(Constants.ta_startt, JNIHandler.maxTime);
						outgoingIntent.putExtra(Constants.ta_shufmode, shuffleMode);
						outgoingIntent.putExtra(Constants.ta_loopmode, loopMode);
						outgoingIntent.putExtra(Constants.ta_songttl, currTitle);
						outgoingIntent.putExtra(Constants.ta_pausea, paused);
						int infoIdx = (shuffleMode == 1 && shuffledIndices != null) ? shuffledIndices.get(currSongNumber, currSongNumber) : currSongNumber;
						if (infoIdx >= 0 && infoIdx < playList.size()) {
							outgoingIntent.putExtra(Constants.ta_filename, playList.get(infoIdx));
						}
						AppBroadcast.send(getApplicationContext(), outgoingIntent);
						break;
					case Constants.msrv_cmd_get_plist: // Request playlist
						if (playList == null) break;
						outgoingIntent.setAction(Constants.ta_rec);
						outgoingIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_copy_plist);
						outgoingIntent.putExtra(Constants.ta_highlight, currSongNumber);
						ArrayList<String> getCopy;
						if (shuffleMode == 1 && shuffledIndices != null) {
							getCopy = new ArrayList<>();
							for (int i = 0; i < playList.size(); i++) {
								int si = shuffledIndices.get(i, i);
								if (si >= 0 && si < playList.size()) getCopy.add(playList.get(si));
							}
						} else {
							getCopy = new ArrayList<>(playList);
						}
						Globals.tmpplist = getCopy;
						outgoingIntent.putExtra(Constants.ta_plist_token, Globals.putPlaylistTransfer(getCopy));
						AppBroadcast.send(getApplicationContext(), outgoingIntent);
						break;
					case Constants.msrv_cmd_play_or_pause:
						handlePlayOrPauseToggle();
						break;
					case Constants.msrv_cmd_write_new: // We want to write an output file
						fullStop = true;
						shouldAdvance = false;
						Globals.hardStop = true;
						stop();
						final String input = intent.getStringExtra(Constants.msrv_infile);
						final String output = intent.getStringExtra(Constants.msrv_outfile);
						final String outputUri = intent.getStringExtra(Constants.msrv_outuri);
						final Boolean newTargetHadContent = intent.hasExtra("exportTargetHadContent")
								? intent.getBooleanExtra("exportTargetHadContent", false) : null;
						final boolean hasNewExportSnapshot = intent.getBooleanExtra("exportHasMixerSnapshot",
								intent.hasExtra("exportSoloMask") || intent.hasExtra("exportMuteMask"));
						final long newExportSoloMask = intent.getLongExtra("exportSoloMask", 0L);
						final long newExportMuteMask = intent.getLongExtra("exportMuteMask", 0L);
						Log.i("MusicService", "WAV export write_new: snapshot=" + hasNewExportSnapshot
								+ " soloMask=" + Long.toHexString(newExportSoloMask)
								+ " muteMask=" + Long.toHexString(newExportMuteMask));
						singleExportUri = outputUri;
						final long exportGen = playGeneration.incrementAndGet();
						submitSafe(presetWorker, () -> {
							JNIHandler.waitForStop();
							if (exportGen != playGeneration.get()) return;
							String resolvedInput = input;
							if (resolvedInput != null) {
								android.net.Uri docSrc = com.xperia64.timidityae.util.MusicDocument.source(getApplicationContext(), resolvedInput);
								if (docSrc == null) {
									android.net.Uri safUri = resolveSafFallback(resolvedInput);
									if (safUri != null) {
										android.content.SharedPreferences.Editor ed = com.xperia64.timidityae.util.MusicDocument.sources(getApplicationContext()).edit();
										resolvedInput = com.xperia64.timidityae.util.MusicDocument.register(getApplicationContext(), ed, safUri, baseName(resolvedInput));
										ed.apply();
										docSrc = safUri;
									}
								}
								if (docSrc != null) {
									try {
										com.xperia64.timidityae.util.MusicDocument.prepare(getApplicationContext(), docSrc, resolvedInput);
									} catch (java.io.IOException | RuntimeException e) {
										Log.w("MusicService", "Cannot prepare export MIDI document; aborting instead of using stale cache", e);
										resolvedInput = null;
									}
								}
							}
							if (exportGen != playGeneration.get()) return;
							boolean outputReady = resolvedInput != null && prepareWaveOutput(output, outputUri, newTargetHadContent);
							boolean startedExport = false;
							if (outputReady) {
								if (exportGen != playGeneration.get()) {
									JNIHandler.abortOutputFile();
									return;
								}
								breakLoops = false;
								JNIHandler.setPendingExportMixerSnapshot(hasNewExportSnapshot
										? new JNIHandler.ExportMixerSnapshot(true, newExportSoloMask, newExportMuteMask)
										: null);
								if (JNIHandler.play(resolvedInput, new File(resolvedInput).exists(), true) != 0) {
									JNIHandler.abortOutputFile();
								} else {
									startedExport = true;
								}
							}
							if (!startedExport) {
								singleExportUri = null;
								if (exportGen == playGeneration.get()) {
									Intent failed = new Intent(Constants.ta_rec);
									failed.putExtra(Constants.ta_cmd, Constants.ta_cmd_special_notification_finished);
									failed.putExtra(Constants.msrv_outuri, outputUri);
									failed.putExtra("exportError", true);
									AppBroadcast.send(getApplicationContext(), failed);
								}
								return;
							}
							final String exportInput = resolvedInput;
							new Thread(() -> {
								while (!breakLoops && exportGen == playGeneration.get()
										&& JNIHandler.state != JNIHandler.PlaybackState.STATE_PLAYING) {
									JNIHandler.PlaybackState st = JNIHandler.state;
									if (st == JNIHandler.PlaybackState.STATE_IDLE
											|| st == JNIHandler.PlaybackState.STATE_ERROR
											|| st == JNIHandler.PlaybackState.STATE_UNINIT
											|| st == JNIHandler.PlaybackState.STATE_STOPPING) {
										break;
									}
									try {
										Thread.sleep(10);
									} catch (InterruptedException ignored) {
										Thread.currentThread().interrupt();
										break;
									}
								}
								if (!breakLoops && exportGen == playGeneration.get()
										&& JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING
										&& exportInput != null
										&& (new File(exportInput + ".def.tcf").exists() || new File(exportInput + ".def.tzf").exists() || JNIHandler.startupMixPreset != null)) {
									final com.xperia64.timidityae.util.SongMixPresetStore.SongMixPreset exportMixPreset = JNIHandler.startupMixPreset;
									String suffix = null;
									if (new File(exportInput + ".def.tcf").exists() && new File(exportInput + ".def.tzf").exists()) {
										suffix = (SettingsStorage.compressCfg ? ".def.tzf" : ".def.tcf");
									} else if (new File(exportInput + ".def.tcf").exists()) {
										suffix = ".def.tcf";
									} else if (new File(exportInput + ".def.tzf").exists()) {
										suffix = ".def.tzf";
									}
									JNIHandler.shouldPlayNow = false;
									JNIHandler.currTime = 0;

									while (JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING
											&& !breakLoops && exportGen == playGeneration.get() && !JNIHandler.startupPresetReady && !JNIHandler.dataWritten) {
										try {
											Thread.sleep(25);
										} catch (InterruptedException e) {
											Thread.currentThread().interrupt();
											break;
										}
									}
									if (!breakLoops && exportGen == playGeneration.get() && JNIHandler.isActive()) {
										final String exportDefPreset = (suffix != null) ? (exportInput + suffix) : null;
										startupPresetsApplying = true;
										submitSafe(presetWorker, () -> applyStartupPresets(exportDefPreset, exportMixPreset, exportGen, false));
									} else if (exportGen == playGeneration.get()) {
										JNIHandler.applyPendingExportMixerSnapshotIfPresent();
										JNIHandler.shouldPlayNow = true;
									}
								}
								if (exportGen != playGeneration.get()) return;
								JNIHandler.waitForPlaybackEnd();
								JNIHandler.waitForStop();
								if (exportGen != playGeneration.get()) return;
								singleExportUri = null;
								Intent exportDone = new Intent();
								exportDone.setAction(Constants.ta_rec);
								exportDone.putExtra(Constants.msrv_outuri, outputUri);
								exportDone.putExtra("exportError", JNIHandler.state == JNIHandler.PlaybackState.STATE_ERROR);
								exportDone.putExtra(Constants.ta_cmd, Constants.ta_cmd_special_notification_finished);
								AppBroadcast.send(getApplicationContext(), exportDone);
							}, "timidity-write-new").start();
						});
						// play();
						break;
					case Constants.msrv_cmd_write_curr: // Write current playing song off the UI thread
						final String output2 = intent.getStringExtra(Constants.msrv_outfile);
						final String outputUri2 = intent.getStringExtra(Constants.msrv_outuri);
						final Boolean currTargetHadContent = intent.hasExtra("exportTargetHadContent")
								? intent.getBooleanExtra("exportTargetHadContent", false) : null;
						final boolean hasCurrExportSnapshot = intent.getBooleanExtra("exportHasMixerSnapshot",
								intent.hasExtra("exportSoloMask") || intent.hasExtra("exportMuteMask"));
						final long currExportSoloMask = intent.getLongExtra("exportSoloMask", JNIHandler.getChannelSoloMask());
						final long currExportMuteMask = intent.getLongExtra("exportMuteMask", JNIHandler.getChannelUserMuteMask());
						if (output2 == null && outputUri2 == null) break;
						Log.i("MusicService", "WAV export write_curr: fluid=" + JNIHandler.isUsingFluidSynth()
								+ " state=" + JNIHandler.state
								+ " snapshot=" + hasCurrExportSnapshot
								+ " soloMask=" + Long.toHexString(currExportSoloMask)
								+ " muteMask=" + Long.toHexString(currExportMuteMask));
						if (JNIHandler.isExportingWav() || reloadCoord.reloadRunning || !JNIHandler.isActive()
								|| JNIHandler.mediaBackendFormat != JNIHandler.MediaFormat.FMT_TIMIDITY) {
							Intent failed = new Intent(Constants.ta_rec);
							failed.putExtra(Constants.ta_cmd, Constants.ta_cmd_special_notification_finished);
							failed.putExtra(Constants.msrv_outuri, outputUri2);
							failed.putExtra("exportError", true);
							AppBroadcast.send(getApplicationContext(), failed);
							break;
						}
						clearRepeat();
						shouldAdvance = false;
						singleExportUri = outputUri2;
						final long currentGen = playGeneration.incrementAndGet();
						new Thread(new Runnable() {
							@Override
							public void run() {
								boolean recorded = false;
								try {
									if (currentGen != playGeneration.get()) return;
									boolean startedPaused = JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED;
									JNIHandler.seekTo(0);
									JNIHandler.waitUntilReady(25);
									if (currentGen != playGeneration.get()) return;
									if (!startedPaused || JNIHandler.state != JNIHandler.PlaybackState.STATE_PAUSED) {
										JNIHandler.pause();
										JNIHandler.waitUntilReady(25);
										if (currentGen != playGeneration.get()) return;
									}
									if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED) {
										JNIHandler.flushTrack();
										if (prepareWaveOutput(output2, outputUri2, currTargetHadContent)) {
											try {
												if (currentGen != playGeneration.get() || serviceDestroyed || JNIHandler.state != JNIHandler.PlaybackState.STATE_PAUSED) {
													JNIHandler.abortOutputFile();
													return;
												}
												if (hasCurrExportSnapshot) {
													JNIHandler.restoreChannelMuteSoloMasks(currExportSoloMask, currExportMuteMask);
												} else {
													JNIHandler.reapplyEffectiveMutesToEngine();
												}
												JNIHandler.pause();
												JNIHandler.waitForPlaybackEnd();
												recorded = !JNIHandler.isExportingWav() && JNIHandler.state != JNIHandler.PlaybackState.STATE_ERROR;
												if (JNIHandler.state == JNIHandler.PlaybackState.STATE_ERROR) JNIHandler.state = JNIHandler.PlaybackState.STATE_IDLE;
											} finally {
												if (JNIHandler.isExportingWav()) {
													JNIHandler.abortOutputFile();
												}
											}
										}
									}
									if (currentGen != playGeneration.get()) return;
									if (!recorded && JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED) {
										JNIHandler.stop();
										JNIHandler.waitForStop();
									}
									singleExportUri = null;
									paused = true;
									abandonAudioFocus();
									if (wl != null && wl.isHeld()) {
										wl.release();
									}
									handler.post(new Runnable() {
										@Override
										public void run() {
											if (currentGen != playGeneration.get() || serviceDestroyed) return;
											if (serviceDestroyed || !paused) return; updateNotification(currTitle, true);
											if (media3Player != null) media3Player.refresh();
										}
									});
									Intent doneIntent = new Intent();
									doneIntent.setAction(Constants.ta_rec);
									doneIntent.putExtra(Constants.msrv_outuri, outputUri2);
									doneIntent.putExtra("exportError", !recorded);
									doneIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_special_notification_finished);
									AppBroadcast.send(getApplicationContext(), doneIntent);
									Intent stopUi = new Intent();
									stopUi.setAction(Constants.ta_rec);
									stopUi.putExtra(Constants.ta_cmd, Constants.ta_cmd_pause_stop);
									stopUi.putExtra(Constants.ta_pause, false);
									AppBroadcast.send(getApplicationContext(), stopUi);
								} finally {
									if (currentGen == playGeneration.get()) {
										singleExportUri = null;
									}
								}
							}
						}, "timidity-write-curr").start();
						break;
					case Constants.msrv_cmd_save_cfg:
						savePreset(intent.getStringExtra(Constants.msrv_outfile));
						break;
					case Constants.msrv_cmd_load_cfg:
						final long gen = intent.getLongExtra("songGeneration", playGeneration.get());
						final String preset = intent.getStringExtra(Constants.msrv_infile);
						final boolean reset = intent.getBooleanExtra(Constants.msrv_reset, false);
						if (gen == playGeneration.get()) submitSafe(presetWorker, () -> loadPreset(preset, gen, reset));
						break;
					case Constants.msrv_cmd_reload_libs:
						reloadEngine(intent);
						break;
					case Constants.msrv_cmd_switch_backend:
						switchBackendIfNeeded();
						break;
					case Constants.msrv_cmd_remove_plist_item:
						removeCurrentPlaylistItem(intent.getIntExtra(Constants.msrv_songnum, -1));
						break;
				}
			}
	}

	private void removeCurrentPlaylistItem(int dispPos) {
		if (playList == null || dispPos < 0 || dispPos >= playList.size()) return;
		boolean wasActive = JNIHandler.isActive() || JNIHandler.state == JNIHandler.PlaybackState.STATE_LOADING || pendingDocument != null;
		boolean removedPlaying = (dispPos == currSongNumber);
		if (shuffleMode == 1 && shuffledIndices != null && shuffledIndices.size() == playList.size()) {
			int realIdx = shuffledIndices.get(dispPos, -1);
			if (realIdx < 0 || realIdx >= playList.size()) return;
			ArrayList<Integer> remaining = new ArrayList<>(playList.size() - 1);
			for (int i = 0; i < playList.size(); i++) {
				if (i == dispPos) continue;
				int idx = shuffledIndices.get(i, i);
				if (idx > realIdx) idx--;
				remaining.add(idx);
			}
			playList.remove(realIdx);
			shuffledIndices = new SparseIntArray();
			reverseShuffledIndices = new SparseIntArray();
			for (int i = 0; i < remaining.size(); i++) {
				int r = remaining.get(i);
				shuffledIndices.put(i, r);
				reverseShuffledIndices.put(r, i);
			}
			if (playList.isEmpty()) {
				currSongNumber = -1;
				realSongNumber = -1;
			} else {
				if (dispPos < currSongNumber) {
					currSongNumber--;
				} else if (currSongNumber >= playList.size()) {
					currSongNumber = 0;
				}
				realSongNumber = shuffledIndices.get(currSongNumber, 0);
			}
		} else {
			playList.remove(dispPos);
			if (playList.isEmpty()) {
				currSongNumber = -1;
				realSongNumber = -1;
			} else {
				if (dispPos < currSongNumber) {
					currSongNumber--;
				} else if (currSongNumber >= playList.size()) {
					currSongNumber = 0;
				}
				realSongNumber = currSongNumber;
			}
			if (shuffledIndices != null) {
				genShuffledPlist();
			}
		}

		Intent outgoing = new Intent();
		outgoing.setAction(Constants.ta_rec);
		outgoing.putExtra(Constants.ta_cmd, Constants.ta_cmd_copy_plist);
		outgoing.putExtra(Constants.ta_highlight, playList.isEmpty() ? -1 : currSongNumber);
		ArrayList<String> remCopy;
		if (shuffleMode == 1 && shuffledIndices != null) {
			remCopy = new ArrayList<>();
			for (int i = 0; i < playList.size(); i++) {
				int si = shuffledIndices.get(i, i);
				if (si >= 0 && si < playList.size()) remCopy.add(playList.get(si));
			}
		} else {
			remCopy = new ArrayList<>(playList);
		}
		Globals.tmpplist = remCopy;
		outgoing.putExtra(Constants.ta_plist_token, Globals.putPlaylistTransfer(remCopy));
		AppBroadcast.send(getApplicationContext(), outgoing);

		if (playList.isEmpty()) {
			com.xperia64.timidityae.util.PlaybackQueueSnapshot.clear(this);
			fullStop = true;
			Globals.hardStop = true;
			shouldAdvance = false;
			stop();
		} else {
			savePlaybackQueue();
			if (removedPlaying && wasActive) {
				shouldAdvance = false;
				play();
			}
		}
	}

	public void handleKeycode(int keycode) {
		switch (keycode) {
			case KeyEvent.KEYCODE_MEDIA_PLAY:
				resumeOrPlay();
				break;
			case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
				handlePlayOrPauseToggle();
				break;
			case KeyEvent.KEYCODE_MEDIA_PAUSE:
				pauseIfPlaying();
				break;
			case KeyEvent.KEYCODE_MEDIA_NEXT:
				shouldAdvance = false;
				next();
				break;
			case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
				previous();
				break;
			case KeyEvent.KEYCODE_MEDIA_STOP:
				fullStop = true;
				shouldAdvance = false;
				stop();
				break;
		}
	}
	MediaSession audioSession;
	private TimidityPlayer media3Player;
	private int d = 0;
	private final Runnable headsetHookRunnable = new Runnable() {
		@Override
		public void run() {
			if (serviceDestroyed) {
				d = 0;
				return;
			}
			if (d == 1)
				handleKeycode(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
			else if (d == 2)
				handleKeycode(KeyEvent.KEYCODE_MEDIA_NEXT);
			else if (d >= 3)
				handleKeycode(KeyEvent.KEYCODE_MEDIA_PREVIOUS);
			d = 0;
		}
	};
	@Override
	public void onCreate() {
		super.onCreate();
		SettingsStorage.ensureLoaded(this);
		if (serviceReceiver != null) {
			IntentFilter intentFilter = new IntentFilter();
			intentFilter.addAction(Constants.msrv_rec);
			// Android 14 requires an explicit export flag, and this receiver
			// only ever talks to our own app (audit P2). It must stay
			// NOT_EXPORTED, so every internal broadcast is package-scoped by
			// AppBroadcast.send() - Android 14 drops unaddressable implicit
			// broadcasts before they ever reach a not-exported receiver.
			ContextCompat.registerReceiver(this, serviceReceiver, intentFilter,
					ContextCompat.RECEIVER_NOT_EXPORTED);
			IntentFilter sysFilter = new IntentFilter();
			sysFilter.addAction(Intent.ACTION_HEADSET_PLUG);
			sysFilter.addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
			ContextCompat.registerReceiver(this, systemAudioReceiver, sysFilter,
					ContextCompat.RECEIVER_NOT_EXPORTED);
			// Media3 session; created below in buildMediaSession().
			if (audioSession == null) {
				buildMediaSession();
			}

		}
		restorePlaybackQueueIfNeeded();
		serviceAlive = true;
		Intent outgoingIntent = new Intent();
		outgoingIntent.setAction(Constants.ta_rec);
		outgoingIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_service_started);
		Log.i("MusicService", "broadcasting service_started to " + Constants.ta_rec);
		AppBroadcast.send(getApplicationContext(), outgoingIntent);
		pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
		wl = (pm != null) ? pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TimidityAE:servicewakelock") : null;
		if (wl != null) wl.setReferenceCounted(false);
		if (shouldDoWidget)
			widgetIds = AppWidgetManager.getInstance(getApplication()).getAppWidgetIds(new ComponentName(getApplication(), TimidityAEWidgetProvider.class));

		// Acquire audio focus only when playback actually begins, not on app launch.
		if (wl != null && wl.isHeld())
			wl.release();

	}

		/**
		 * Builds the Media3 session. The session is what makes the lockscreen,
		 * the quick-settings media card and Bluetooth AVRCP see a real player
		 * (audit C7); the audio path itself stays in this service.
		 */
		private void buildMediaSession() {
			PendingIntent activityIntent = PendingIntent.getActivity(this, 5,
				new Intent(this, TimidityActivity.class),
				PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
			media3Player = new TimidityPlayer(this);
			audioSession = new MediaSession.Builder(this, media3Player)
				.setSessionActivity(activityIntent)
				.setCallback(new MediaSession.Callback() {
					@Override
					public boolean onMediaButtonEvent(MediaSession session,
						MediaSession.ControllerInfo controllerInfo, Intent mediaButtonIntent) {
						if (mediaButtonIntent != null && Intent.ACTION_MEDIA_BUTTON.equals(mediaButtonIntent.getAction())) {
							KeyEvent event = mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
							if (event != null && event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
								if (event.getKeyCode() == KeyEvent.KEYCODE_MEDIA_PAUSE && event.getRepeatCount() == 0
										&& ignoreBluetoothStartPause(event)) {
									Log.i("MusicService", "Ignored one AVRCP pause during MIDI output startup");
									return true;
								}
								if (event.getKeyCode() == KeyEvent.KEYCODE_HEADSETHOOK) {
									d++;
									if (d == 1) {
										handler.removeCallbacks(headsetHookRunnable);
										handler.postDelayed(headsetHookRunnable, 500);
									}
								} else {
									handleKeycode(event.getKeyCode());
								}
							}
							return true;
						}
						return MediaSession.Callback.super.onMediaButtonEvent(session, controllerInfo, mediaButtonIntent);
					}
				})
				.build();
			JNIHandler.onDurationChanged = media3Player::refresh;
			// Local activity binds use MusicBinder and never run MediaSessionService.onBind().
			addSession(audioSession);
		}

	private boolean ignoreBluetoothStartPause(KeyEvent event) {
		if (JNIHandler.mediaBackendFormat != JNIHandler.MediaFormat.FMT_TIMIDITY
				|| !SettingsStorage.prefs(this).getBoolean("btStartPauseGuard", true)) return false;
		// The first AVRCP event may precede the next cached latency/route sample.
		com.xperia64.timidityae.synth.OutputLatency.invalidateRouteCache();
		return JNIHandler.bluetoothStartPause.consume(SystemClock.elapsedRealtime(),
				com.xperia64.timidityae.synth.OutputLatency.isBluetoothRouted(),
				event.getDeviceId(), event.getSource(), event.getDownTime(), event.getEventTime());
	}

		@Override
		public MediaSession onGetSession(MediaSession.ControllerInfo controllerInfo) {
			return audioSession;
		}

	@Override
	public void onDestroy() {
		serviceAlive = false;
		serviceDestroyed = true;
		if (playList != null && !playList.isEmpty()) {
			savePlaybackQueue();
		}
		clearPendingReloadState();
		clearRepeat();
		playGeneration.incrementAndGet();
		handler.removeCallbacks(sessionTicker);
		handler.removeCallbacks(detachPausedForeground);
		handler.removeCallbacks(headsetHookRunnable);
		fullStop = true;
		shouldAdvance = false;
		breakLoops = true;
		if (JNIHandler.isActive() || JNIHandler.state == JNIHandler.PlaybackState.STATE_LOADING) {
			JNIHandler.stop();
		}
		abandonAudioFocus();
		if (wl != null && wl.isHeld()) {
			wl.release();
		}
		presetWorker.shutdownNow();
		metadataExecutor.shutdownNow();
		playbackWaiter.shutdownNow();
		try {
			unregisterReceiver(serviceReceiver);
		} catch (IllegalArgumentException ignored) {}
		try {
			unregisterReceiver(systemAudioReceiver);
		} catch (IllegalArgumentException ignored) {}
		if (audioSession != null) {
			JNIHandler.onDurationChanged = null;
			removeSession(audioSession);
			audioSession.release();
			audioSession = null;
		}
		if (media3Player != null) {
			media3Player.release();
			media3Player = null;
		}
		NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
		if (nm != null) {
			try { nm.cancel(Globals.NOTIFICATION_ID); } catch (Exception ignored) {}
		}
		super.onDestroy();
	}

	public void toastErrorCode(final int code) {
		switch (code) {
			case -10:
				handler.post(() -> Toast.makeText(getApplicationContext(), R.string.synth_not_ready, Toast.LENGTH_LONG).show());
				break;
			case -1:
				handler.post(new Runnable() {
					@Override
					public void run() {
						Toast.makeText(getApplicationContext(), getResources().getString(R.string.srv_fnf), Toast.LENGTH_SHORT).show();
					}
				});

				break;
			case -2:
				handler.post(() -> Toast.makeText(getApplicationContext(), getString(R.string.err_load_file, JNIHandler.errorReason), Toast.LENGTH_SHORT).show());
				break;
			case -3:
				handler.post(new Runnable() {
					@Override
					public void run() {
						Toast.makeText(getApplicationContext(), getString(R.string.err_audiotrack), Toast.LENGTH_LONG).show();
					}
				});

				break;
			case -9:
				handler.post(new Runnable() {
					@Override
					public void run() {
						Toast.makeText(getApplicationContext(), getResources().getString(R.string.srv_loading), Toast.LENGTH_SHORT).show();
					}
				});
				break;
			default:
				handler.post(new Runnable() {
					@Override
					public void run() {
						Toast.makeText(getApplicationContext(), String.format(getResources().getString(R.string.srv_unk), code), Toast.LENGTH_SHORT).show();
					}
				});
				break;
		}
	}

	/** Metadata + artwork for one song, resolved on a worker thread. */
	private static final class SongInfo {
		String title;
		Bitmap art;
		boolean exists;
	}
	
	private final java.util.concurrent.ExecutorService playbackWaiter =
			java.util.concurrent.Executors.newSingleThreadExecutor();
	private final java.util.concurrent.ExecutorService metadataExecutor =
			java.util.concurrent.Executors.newSingleThreadExecutor();
	
	private static String baseName(String path) {
		int slash = path.lastIndexOf('/');
		return slash < 0 ? path : path.substring(slash + 1);
	}
	
	/**
	 * Opens the song on the metadata worker: MediaMetadataRetriever, the
	 * artwork decode and the File.exists() check are all disk I/O. The
	 * caller waits for the answer because the notification and the Media3
	 * session need the title synchronously; the wait is capped so a wedged
	 * decoder cannot hang playback forever.
	 */
	private Uri resolveSafFallback(final String fileName) {
		if (fileName == null || fileName.isEmpty()) return null;
		if (fileName.startsWith("content://")) {
			return Uri.parse(fileName);
		}
		Uri registered = MusicDocument.source(this, fileName);
		if (registered != null) return registered;
		if (new File(fileName).canRead()) return null;
		return com.xperia64.timidityae.util.SafPathResolver.toDocumentUri(this, fileName);
	}

	private boolean songExists(final String fileName) {
		if (fileName == null || fileName.isEmpty()) return false;
		if (fileName.startsWith("content://")) {
			try (android.content.res.AssetFileDescriptor afd = getContentResolver().openAssetFileDescriptor(Uri.parse(fileName), "r")) {
				return afd != null;
			} catch (IOException | SecurityException | IllegalArgumentException e) {
				return false;
			}
		}
		if (MusicDocument.source(this, fileName) != null) return true;
		if (new File(fileName).canRead()) return true;
		return com.xperia64.timidityae.util.SafPathResolver.toDocumentUri(this, fileName) != null;
	}

	private SongInfo loadSongInfo(final String fileName) {
		if (serviceDestroyed || metadataExecutor.isShutdown()) { SongInfo fb = new SongInfo(); fb.title = baseName(fileName); fb.exists = true; return fb; } java.util.concurrent.Future<SongInfo> future = metadataExecutor.submit(
				new java.util.concurrent.Callable<SongInfo>() {
			@Override
			public SongInfo call() {
				SongInfo info = new SongInfo();
				info.exists = songExists(fileName);
				MediaMetadataRetriever mmr = new MediaMetadataRetriever();
				try {
					String title = null;
					try {
						if (fileName.startsWith("content://")) {
							mmr.setDataSource(getApplicationContext(), Uri.parse(fileName));
						} else {
							mmr.setDataSource(fileName);
						}
						title = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
					} catch (RuntimeException ignored) {
					}
					info.title = (title == null || title.isEmpty()) ? baseName(fileName) : title;
					info.art = decodeArt(mmr, fileName);
				} catch (Throwable ignored) {
					info.title = baseName(fileName);
				} finally {
					// Audit C11: the retriever was never released; one fd leaked per song.
					try {
						mmr.release();
					} catch (Exception ignored) {
					}
				}
				return info;
			}
			});
		try {
			return future.get(2500, java.util.concurrent.TimeUnit.MILLISECONDS);
		} catch (Exception e) {
			future.cancel(true);
			SongInfo fallback = new SongInfo();
			fallback.title = baseName(fileName);
			// Unknown; let the engine report a missing file instead of
			// statting it on the calling thread.
			fallback.exists = true;
			Log.w("MusicService", "metadata load failed for " + fileName, e);
			return fallback;
		}
	}
	
	/** Embedded picture first, then the usual sidecar names. */
	private Bitmap decodeArt(MediaMetadataRetriever mmr, String fileName) {
		Bitmap art = null;
		try {
			byte[] embedded = mmr.getEmbeddedPicture();
			if (embedded != null) art = decodeScaledArt(embedded);
		} catch (Exception ignored) {
		}
		if (art != null) return art;
		int slash = fileName.lastIndexOf('/');
		String dir = slash < 0 ? "" : fileName.substring(0, slash + 1);
		String[] candidates = { fileName + ".jpg", dir + "folder.jpg", dir + "AlbumArt.jpg" };
		for (String path : candidates) {
			if (new File(path).exists()) {
				try {
					art = decodeScaledArt(path);
				} catch (RuntimeException ignored) {
				}
				if (art != null) return art;
			}
		}
		return null;
	}
	
	/** Widget artwork for the song that is now current. */
	private void updateWidgetArt() {
		if (!shouldDoWidget) return;
		widgetIds = AppWidgetManager.getInstance(getApplication()).getAppWidgetIds(
				new ComponentName(getApplication(), TimidityAEWidgetProvider.class));
		if (widgetIds == null || widgetIds.length == 0) return;
		Intent intent = new Intent(this, TimidityAEWidgetProvider.class);
		intent.setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE);
		intent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, widgetIds);
		intent.putExtra("com.xperia64.timidityae.timidityaewidgetprovider.onlyart", true);
		AppBroadcast.send(getApplicationContext(), intent);
	}

	/** Unique identifier for Media3 timeline diffing (avoids duplicate-title collisions). */
	String currentMediaUid() {
		if (playList != null && realSongNumber >= 0 && realSongNumber < playList.size()) {
			return playList.get(realSongNumber) + "#" + currSongNumber;
		}
		return currTitle;
	}

	/** Subtitle for Media3 lockscreen / quick-settings card (intentionally blank). */
	String currentSubtitle() {
		return "";
	}

	void syncSessionPosition() {
		sessionPushWall = SystemClock.elapsedRealtime();
		sessionPushPos = enginePositionMs();
	}

	/** Idempotent resume-from-pause or start-from-idle for Media3 & transport buttons. */
	void handlePlayOrPauseToggle() {
		if (reloadCoord.reloadRunning) {
			if (reloadCoord.shouldPauseOnToggleDuringReload()) {
				pause();
			} else {
				resumeOrPlay();
			}
		} else if (JNIHandler.isActive()) {
			pause();
		} else {
			play();
		}
	}

	public void resumeOrPlay() {
		if (JNIHandler.isExportingWav()) return;
		if (reloadCoord.onResumeOrPlay()) {
			paused = false;
			return;
		}
		if (JNIHandler.isActive()) {
			if (paused || JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED) {
				if (!requestAudioFocus()) return;
				if (!foreground && !postNotification(currTitle, false, false)) return;
				handler.removeCallbacks(detachPausedForeground);
				pausedByFocusLoss = false;
				focusLostWhileLoading = false;
				duckedByFocusLoss = false;
				JNIHandler.setAudioDucked(false);
				paused = false;
				if (JNIHandler.state == JNIHandler.PlaybackState.STATE_SEEKING) {
					JNIHandler.cancelPauseAfterSeek();
				} else if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED) {
					JNIHandler.pause();
				}
				Intent newIntent = new Intent();
				newIntent.setAction(Constants.ta_rec);
				newIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_pause_stop);
				newIntent.putExtra(Constants.ta_pause, true);
				newIntent.putExtra(Constants.ta_pausea, false);
				AppBroadcast.send(getApplicationContext(), newIntent);
				updateNotification(currTitle, false);
			}
		} else {
			play();
		}
	}

	/** Idempotent pause for Media3 & AudioFocus (never accidentally resumes). */
	public void pauseIfPlaying() {
		pauseIfPlaying(false);
	}

	private void pauseIfPlaying(boolean temporaryFocusLoss) {
		if (JNIHandler.isExportingWav()) return;
		if (!temporaryFocusLoss) {
			pausedByFocusLoss = false;
		}
		handler.removeCallbacks(detachPausedForeground);
		if (temporaryFocusLoss)
			handler.postDelayed(detachPausedForeground, FOCUS_PAUSE_GRACE_MS);
		else
			detachPausedForeground.run();
		if (reloadCoord.onPauseIfPlaying()) {
			paused = true;
			return;
		}
		cancelDocumentLoad();
		if (JNIHandler.isActive() && (!paused || JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING)) {
			pausedByFocusLoss = temporaryFocusLoss;
			paused = true;
			if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING) {
				JNIHandler.pause();
			} else if (JNIHandler.state == JNIHandler.PlaybackState.STATE_SEEKING) {
				JNIHandler.requestPauseAfterSeek();
			}
			Intent newIntent = new Intent();
			newIntent.setAction(Constants.ta_rec);
			newIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_pause_stop);
			newIntent.putExtra(Constants.ta_pause, true);
			newIntent.putExtra(Constants.ta_pausea, true);
			AppBroadcast.send(getApplicationContext(), newIntent);
			updateNotification(currTitle, true);
		}
	}

	private final java.util.concurrent.ExecutorService presetWorker = java.util.concurrent.Executors.newSingleThreadExecutor();
	private void submitSafe(java.util.concurrent.ExecutorService exec, Runnable task) { if (serviceDestroyed || exec.isShutdown()) return; try { exec.execute(task); } catch (java.util.concurrent.RejectedExecutionException ignored) {} }
	private java.util.concurrent.Future<?> submitFutureSafe(java.util.concurrent.ExecutorService exec, Runnable task) { if (serviceDestroyed || exec.isShutdown()) return null; try { return exec.submit(task); } catch (java.util.concurrent.RejectedExecutionException ignored) { return null; } }

	private boolean prepareWaveOutput(String path, String document, Boolean knownTargetHadContent) {
		if (document == null) return path != null && JNIHandler.setupOutputFile(path);
		try {
			final Uri targetUri = Uri.parse(document);
			final boolean hadContent = knownTargetHadContent != null
					? knownTargetHadContent
					: com.xperia64.timidityae.util.WavSaver.hasDocumentContent(getApplicationContext(), targetUri);
			File stagingDir = new File(getCacheDir(), "wav-export");
			return JNIHandler.setupOutputFile(stagingDir, hadContent, finalizedWav -> {
				copyFileToSafUri(targetUri, finalizedWav);
			});
		} catch (RuntimeException e) {
			Log.w("MusicService", "Cannot stage export destination", e);
			return false;
		}
	}

	private void copyFileToSafUri(Uri targetUri, File finalizedWav) throws IOException {
		java.io.OutputStream out = null;
		try {
			out = getContentResolver().openOutputStream(targetUri, "wt");
		} catch (IOException | RuntimeException e) {
			out = null;
		}
		if (out == null) {
			out = getContentResolver().openOutputStream(targetUri, "w");
		}
		if (out == null) {
			throw new IOException("Cannot open export destination for commit");
		}
		try (java.io.OutputStream dst = out; java.io.InputStream in = new java.io.FileInputStream(finalizedWav)) {
			byte[] buf = new byte[65536];
			int read;
			while ((read = in.read(buf)) != -1) {
				dst.write(buf, 0, read);
			}
			dst.flush();
		}
	}

	private void savePreset(String path) {
		if (path == null) return;
		final Object[] state;
		synchronized (JNIHandler.channelStateLock) {
			state = new Object[]{new ArrayList<>(JNIHandler.custInst), new ArrayList<>(JNIHandler.custVol),
					new ArrayList<>(JNIHandler.programs), new ArrayList<>(JNIHandler.volumes),
					new int[]{JNIHandler.tempoCount, JNIHandler.keyOffset, JNIHandler.maxvoice}};
		}
		boolean compress = SettingsStorage.compressCfg;
		submitSafe(presetWorker, () -> {
			try (java.io.OutputStream raw = path.startsWith("content://") ?
						getContentResolver().openOutputStream(android.net.Uri.parse(path), "wt") : new FileOutputStream(path);
					BufferedWriter out = new BufferedWriter(new java.io.OutputStreamWriter(
						compress ? new GZIPOutputStream(raw) : raw, java.nio.charset.StandardCharsets.US_ASCII))) {
				for (Object value : state) {
					out.write(ObjectSerializer.serialize((java.io.Serializable) value));
					out.newLine();
				}
			} catch (IOException | RuntimeException error) {
				android.util.Log.e("MusicService", "Cannot write song preset", error);
				handler.post(() -> Toast.makeText(this, R.string.wav_error, Toast.LENGTH_SHORT).show());
			} finally {
				Intent done = new Intent(Constants.ta_rec);
				done.putExtra(Constants.ta_cmd, Constants.ta_cmd_special_notification_finished);
				AppBroadcast.send(this, done);
			}
		});
	}

	@SuppressWarnings("unchecked")
	private void applyStartupPresets(String defPresetPath, com.xperia64.timidityae.util.SongMixPresetStore.SongMixPreset mixPreset, long gen, boolean skipSeekToZero) {
		startupPresetsApplying = true;
		boolean wasPaused = JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED;
		try {
			if (gen != playGeneration.get() || serviceDestroyed) return;
			if (defPresetPath != null) {
				loadPresetBody(defPresetPath, gen, wasPaused);
			}
			if (mixPreset != null && gen == playGeneration.get() && !serviceDestroyed) {
				com.xperia64.timidityae.util.SongMixPresetStore.ApplyReport report =
						com.xperia64.timidityae.util.SongMixPresetStore.applyToRuntime(
								getApplicationContext(), mixPreset,
								() -> gen != playGeneration.get() || serviceDestroyed);
				if (gen == playGeneration.get() && !serviceDestroyed) {
					if (report.appliedChannelCount > 0) {
						Intent mixerIntent = new Intent(Constants.ta_rec);
						mixerIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_mixer_state_changed);
						AppBroadcast.send(getApplicationContext(), mixerIntent);
					}
					if (report.hasWarnings()) {
						final int skipped = report.skippedExternalCount;
						handler.post(() -> Toast.makeText(getApplicationContext(),
								getString(R.string.mixer_preset_partial_missing, skipped),
								Toast.LENGTH_SHORT).show());
					}
				}
			}
		} finally {
			startupPresetsApplying = false;
			JNIHandler.startupPresetsPending = false;
			if (gen == playGeneration.get()) {
				if (JNIHandler.isActive()) JNIHandler.finishPresetStartup(skipSeekToZero);
				if (wasPaused && paused && JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING)
					handler.post(() -> { if (gen == playGeneration.get() && paused) pauseIfPlaying(); });
			}
		}
	}

	private void loadPresetBody(String path, long gen, boolean wasPaused) {
		if (gen != playGeneration.get() || path == null) return;
		try (java.io.InputStream raw = path.startsWith("content://") ?
						getContentResolver().openInputStream(android.net.Uri.parse(path)) : new FileInputStream(path)) {
			int maxCh = JNIHandler.isUsingFluidSynth() ? 16 : JNIHandler.programs.size();
			SongPresetCodec.PresetData preset = SongPresetCodec.parseAndValidate(raw, Math.min(JNIHandler.programs.size(), maxCh));
			if (preset == null || gen != playGeneration.get()) return;
			if (wasPaused) {
				JNIHandler.pause();
				JNIHandler.waitUntilReady(50);
			}
			for (int i = 0; i < preset.programs.length; i++) {
				if (gen != playGeneration.get()) return;
				int prog = preset.programs[i];
				int vol = preset.volumes[i];
				if (preset.custInst[i]) {
					JNIHandler.setChannelTimidity(i | Constants.jni_tim_holdmask, prog);
					synchronized (JNIHandler.channelStateLock) { JNIHandler.programs.set(i, prog); }
				} else {
					JNIHandler.setChannelTimidity(i | Constants.jni_tim_unholdmask, prog);
				}
				synchronized (JNIHandler.channelStateLock) { JNIHandler.custInst.set(i, preset.custInst[i]); }
				if (preset.custVol[i]) {
					JNIHandler.setChannelVolumeTimidity(i | Constants.jni_tim_holdmask, vol);
					synchronized (JNIHandler.channelStateLock) { JNIHandler.volumes.set(i, vol); }
				} else {
					JNIHandler.setChannelVolumeTimidity(i | Constants.jni_tim_unholdmask, vol);
				}
				synchronized (JNIHandler.channelStateLock) { JNIHandler.custVol.set(i, preset.custVol[i]); }
			}
			if (gen != playGeneration.get()) return;
			int newtb = preset.tempoCount - JNIHandler.tempoCount;
			if (newtb > 0) {
				JNIHandler.controlTimidity(Constants.jni_tim_speedup, newtb);
				JNIHandler.waitUntilReady();
			} else if (newtb < 0) {
				JNIHandler.controlTimidity(Constants.jni_tim_speeddown, -1 * newtb);
				JNIHandler.waitUntilReady();
			}
			JNIHandler.tempoCount = preset.tempoCount;
			if (gen != playGeneration.get()) return;
			int newko = preset.keyOffset - JNIHandler.keyOffset;
			if (newko > 0) {
				JNIHandler.controlTimidity(Constants.jni_tim_keyup, newko);
				JNIHandler.waitUntilReady();
			} else if (newko < 0) {
				JNIHandler.controlTimidity(Constants.jni_tim_keydown, newko);
				JNIHandler.waitUntilReady();
			}
			JNIHandler.keyOffset = preset.keyOffset;
			if (gen != playGeneration.get()) return;
			int newvoice = preset.maxVoice - JNIHandler.maxvoice;
			if (newvoice != 0) {
				if (newvoice > 0) {
					JNIHandler.controlTimidity(Constants.jni_tim_voiceincr, newvoice);
				} else {
					JNIHandler.controlTimidity(Constants.jni_tim_voicedecr, -1 * newvoice);
				}
				JNIHandler.waitUntilReady();
			}
			// The engine reports the applied limit, which can be lower than the preset.
		} catch (IOException | RuntimeException error) {
			android.util.Log.e("MusicService", "Cannot load song preset", error);
		}
	}

	private void loadPreset(String path, long gen, boolean reset) {
		if (gen != playGeneration.get() || path == null) return;
		boolean wasPaused = JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED;
		try {
			loadPresetBody(path, gen, wasPaused);
		} finally {
			if (gen == playGeneration.get()) {
				if (reset && JNIHandler.isActive()) JNIHandler.finishPresetStartup();
				if (wasPaused && paused && JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING)
					handler.post(() -> { if (gen == playGeneration.get() && paused) pauseIfPlaying(); });
			}
		}
	}

	void clearPendingReloadState() {
		reloadCoord.clearPendingPlaybackRestore();
		pendingReloadSourceFormat = null;
		pendingReloadKeyOffset = 0;
		pendingReloadTempoCount = 0;
		pendingReloadPreserveKeyTempo = false;
		pendingReloadAbA = -1;
		pendingReloadAbB = -1;
		pendingReloadUserMuteMask = 0L;
		pendingReloadSoloMask = 0L;
		pendingReloadRuntimeMix = null;
		JNIHandler.reloadSeekingInProgress = false;
		JNIHandler.preserveLatencySmoothingOnRelease = false;
	}

	private String currentPlaylistFile() {
		if (playList == null || currSongNumber < 0 || currSongNumber >= playList.size()) return null;
		int idx = (shuffleMode == 1 && shuffledIndices != null) ? shuffledIndices.get(currSongNumber, currSongNumber) : currSongNumber;
		if (idx < 0 || idx >= playList.size()) return null;
		return playList.get(idx);
	}

	private long captureCurrentPositionMs() {
		if (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER) {
			return Math.max(0L, currentBackendPos());
		}
		long audibleMs = JNIHandler.getAudiblePlaybackTimeMs();
		return (audibleMs >= 0L) ? audibleMs : Math.max(0L, JNIHandler.currTime * 1000L);
	}

	/** Re-routes the active song immediately when Native MIDI / Native MediaPlayer / SoX toggles change. */
	private void switchBackendIfNeeded() {
		if (serviceDestroyed || JNIHandler.isExportingWav() || reloadCoord.reloadRunning) return;
		boolean active = JNIHandler.isActive() || JNIHandler.state == JNIHandler.PlaybackState.STATE_LOADING;
		if (!active) return;
		String song = currentPlaylistFile();
		if (song == null) return;
		JNIHandler.MediaFormat currentFmt = JNIHandler.mediaBackendFormat;
		JNIHandler.MediaFormat desiredFmt = Globals.determineFormat(song);
		if (desiredFmt == currentFmt && desiredFmt != JNIHandler.MediaFormat.FMT_SOX) return;
		long posMs = captureCurrentPositionMs();
		boolean keepPaused = paused || JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED;
		Log.i("MusicService", "switchBackendIfNeeded: " + currentFmt + " -> " + desiredFmt + " posMs=" + posMs + " keepPaused=" + keepPaused);
		fullStop = false;
		shouldAdvance = false;
		stop();
		JNIHandler.reloadSeekingInProgress = true;
		pendingReloadSourceFormat = currentFmt;
		reloadCoord.pendingReloadPositionMs = posMs;
		reloadCoord.pendingReloadPause = keepPaused;
		playInternal(true);
	}

	/** Serialize expensive native reloads. UI commands can still select another song or cancel restoration. */
	private void reloadEngine(Intent intent) {
		if (JNIHandler.isExportingWav()) {
			handler.post(() -> Toast.makeText(getApplicationContext(), R.string.sf_quick_export_busy, Toast.LENGTH_SHORT).show());
			return;
		}
		boolean hasPrevSf = intent != null && intent.hasExtra(Constants.msrv_prev_soundfonts);
		String prevSf = intent != null ? intent.getStringExtra(Constants.msrv_prev_soundfonts) : null;
		boolean prevMan = intent != null && intent.getBooleanExtra(Constants.msrv_prev_manual_cfg, false);
		String targetLbl = intent != null ? intent.getStringExtra(Constants.msrv_soundfont_label) : null;
		if (reloadCoord.onReloadRequest(hasPrevSf, prevSf, prevMan, targetLbl)) {
			return;
		}
		boolean active = JNIHandler.isActive() || JNIHandler.state == JNIHandler.PlaybackState.STATE_LOADING;
		String activeSong = currentPlaylistFile();
		JNIHandler.MediaFormat currentFmt = JNIHandler.mediaBackendFormat;
		JNIHandler.MediaFormat desiredFmt = (activeSong != null) ? Globals.determineFormat(activeSong) : currentFmt;
		if (active && currentFmt != JNIHandler.MediaFormat.FMT_TIMIDITY && desiredFmt != JNIHandler.MediaFormat.FMT_TIMIDITY) {
			pendingMidiEngineReload = true;
			final String label = reloadCoord.consumeDeferredTargetLabel();
			new Thread(() -> {
				try {
					com.xperia64.timidityae.util.SoundfontVault.clearStagedCaches();
					SettingsStorage.refreshCfg(this);
				} catch (Exception e) {
					Log.w("MusicService", "Deferred cfg refresh failed", e);
				}
				handler.post(() -> {
					Intent sfIntent = new Intent(Constants.ta_rec);
					sfIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_soundfont_changed);
					AppBroadcast.send(getApplicationContext(), sfIntent);
					if (label != null && !label.isEmpty()) {
						Toast.makeText(getApplicationContext(), getString(R.string.sf_quick_applied, label), Toast.LENGTH_SHORT).show();
					}
				});
			}, "timidity-defer-cfg").start();
			return;
		}
		pendingMidiEngineReload = false;
		long posMs = captureCurrentPositionMs();
		boolean keepPaused = paused || JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED;
		Log.i("MusicService", "reloadEngine: active=" + active + " fmt=" + currentFmt + "->" + desiredFmt + " posMs=" + posMs + " keepPaused=" + keepPaused);
		int savedKey = (currentFmt == JNIHandler.MediaFormat.FMT_TIMIDITY) ? JNIHandler.keyOffset : 0;
		int savedTempo = (currentFmt == JNIHandler.MediaFormat.FMT_TIMIDITY) ? JNIHandler.tempoCount : 0;
		int savedA = abA;
		int savedB = abB;
		long savedMutes = 0L;
		long savedSolos = 0L;
		if (active) {
			com.xperia64.timidityae.util.SongMixPresetStore.SongMixPreset savedRuntimeMix = null;
			if (currentFmt == JNIHandler.MediaFormat.FMT_TIMIDITY) {
				int chLimit = JNIHandler.isUsingFluidSynth() ? 16 : Math.min(64, JNIHandler.MAX_CHANNELS);
				for (int i = 0; i < chLimit; i++) {
					if (JNIHandler.isChannelUserMuted(i)) savedMutes |= (1L << i);
					if (JNIHandler.isChannelSoloed(i)) savedSolos |= (1L << i);
				}
				savedRuntimeMix = JNIHandler.hasAnyChannelOverride()
						? com.xperia64.timidityae.util.SongMixPresetStore.captureFromRuntime(
								getApplicationContext(), JNIHandler.currentSongPath, currTitle)
						: null;
			}
			fullStop = false;
			shouldAdvance = false;
			stop();
			JNIHandler.reloadSeekingInProgress = true;
			JNIHandler.preserveLatencySmoothingOnRelease = (currentFmt == desiredFmt);
			pendingReloadSourceFormat = currentFmt;
			pendingReloadRuntimeMix = savedRuntimeMix;
			pendingReloadKeyOffset = savedKey;
			pendingReloadTempoCount = savedTempo;
			pendingReloadPreserveKeyTempo = (currentFmt == JNIHandler.MediaFormat.FMT_TIMIDITY);
			pendingReloadAbA = savedA;
			pendingReloadAbB = savedB;
			pendingReloadUserMuteMask = savedMutes;
			pendingReloadSoloMask = savedSolos;
		}
		reloadCoord.beginReload(active, posMs, keepPaused);
		reloadHost.startEngineReload();
	}

	private void runEngineReload() {
		new Thread(() -> {
			int result = -99;
			try {
				JNIHandler.waitForStop();
				synchronized (JNIHandler.getInitLock()) {
					if (!JNIHandler.playbackWorkerAlive() && !serviceDestroyed) {
						result = -1;
						JNIHandler.unloadLib();
						JNIHandler.state = JNIHandler.PlaybackState.STATE_UNINIT;
						JNIHandler.loadLib(Globals.getLibDir(this) + "libtimidityplusplus.so");
						com.xperia64.timidityae.util.SoundfontVault.releaseRetiredFds();
						com.xperia64.timidityae.util.SoundfontVault.clearStagedCaches();
						SettingsStorage.refreshCfg(this);
						String dir = SettingsStorage.normalizeDir(SettingsStorage.dataFolder) + "timidity/";
						result = JNIHandler.init(dir, "timidity.cfg", SettingsStorage.channelMode,
								SettingsStorage.defaultResamp, SettingsStorage.bufferSize, SettingsStorage.audioRate,
								SettingsStorage.preserveSilence, true, SettingsStorage.freeInsts,
								SettingsStorage.verbosity, SettingsStorage.volume);
					}
				}
			} catch (RuntimeException e) {
				android.util.Log.e("MusicService", "Sound engine reload failed", e);
			}
			final int status = result;
			handler.post(() -> finishEngineReload(status));
		}, "timidity-reload-libs").start();
	}

	void finishEngineReload(int status) {
		if (serviceDestroyed) return;
		EngineReloadCoordinator.FinishResult res = reloadCoord.onReloadFinished(status);
		if (res.action == EngineReloadCoordinator.FinishAction.RUN_AGAIN) {
			reloadHost.startEngineReload();
			return;
		}
		boolean previousOnlyNative = SettingsStorage.onlyNative;
		switch (res.action) {
			case ROLLBACK_AND_RELOAD:
				reloadHost.prefs().edit()
						.putString(Constants.sett_soundfonts, res.rollbackSoundfonts)
						.putBoolean(Constants.sett_man_config, res.rollbackManualCfg)
						.apply();
				SettingsStorage.manualConfig = res.rollbackManualCfg;
				reloadHost.showReloadFailedToast(res.targetLabel, status);
				reloadHost.startEngineReload();
				return;
			case FALLBACK_NATIVE_ONLY:
				clearPendingReloadState();
				SettingsStorage.onlyNative = SettingsStorage.nativeMidi = true;
				reloadHost.abandonAudioFocus();
				reloadHost.showReloadFailedToast(null, status);
				break;
			case SUCCEEDED:
				SettingsStorage.onlyNative = false;
				SettingsStorage.nativeMidi = reloadHost.prefs().getBoolean(Constants.sett_native_midi, false);
				reloadHost.sendSoundfontChangedBroadcast();
				reloadHost.showReloadAppliedToast(res.targetLabel);
				break;
			case ROLLBACK_PREFS_ONLY:
				android.util.Log.w("MusicService", "Engine reload skipped (status=" + status + "); rolling back soundfont prefs");
				reloadHost.prefs().edit()
						.putString(Constants.sett_soundfonts, res.rollbackSoundfonts)
						.putBoolean(Constants.sett_man_config, res.rollbackManualCfg)
						.apply();
				SettingsStorage.manualConfig = res.rollbackManualCfg;
				reloadHost.sendSoundfontChangedBroadcast();
				reloadHost.showReloadFailedToast(res.targetLabel, status);
				clearPendingReloadState();
				break;
			case SKIPPED:
			default:
				android.util.Log.w("MusicService", "Engine reload skipped (status=" + status + ")");
				clearPendingReloadState();
				break;
		}
		if (res.shouldClearPendingReloadState) {
			clearPendingReloadState();
		}
		if (previousOnlyNative != SettingsStorage.onlyNative) {
			reloadHost.sendRefreshFileBrowserBroadcast();
		}
		if (res.shouldPlayAfterInit) {
			reloadHost.playAfterReloadSucceeded();
		}
	}

	void restoreAfterLoad(long generation, long positionMs, boolean restorePaused, JNIHandler.MediaFormat sourceFormat) {
		if (generation != playGeneration.get() || serviceDestroyed) {
			JNIHandler.reloadSeekingInProgress = false;
			JNIHandler.preserveLatencySmoothingOnRelease = false;
			JNIHandler.shouldPlayNow = true;
			return;
		}
		boolean isMediaPlayer = JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER;
		if (JNIHandler.state == JNIHandler.PlaybackState.STATE_LOADING ||
				startupPresetsApplying ||
				JNIHandler.startupPresetsPending ||
				(JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING
						&& !isMediaPlayer && (JNIHandler.maxTime <= 0 || !JNIHandler.readyForSeek))) {
			handler.postDelayed(() -> restoreAfterLoad(generation, positionMs, restorePaused, sourceFormat), 25);
		} else if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING) {
			Log.i("MusicService", "restoreAfterLoad: fmt=" + JNIHandler.mediaBackendFormat + " seeking to " + positionMs + "ms (maxTime=" + JNIHandler.maxTime + ", restorePaused=" + restorePaused + ")");
			if (positionMs > 0L) {
				if (isMediaPlayer) {
					int targetMs = (int) Math.min(Integer.MAX_VALUE, positionMs);
					if (JNIHandler.maxTime > 0) targetMs = Math.min(JNIHandler.maxTime, targetMs);
					if (targetMs > 0) JNIHandler.seekTo(targetMs);
				} else {
					int targetSec = (int) Math.max(0L, positionMs / 1000L);
					if (JNIHandler.maxTime > 0) targetSec = Math.min(JNIHandler.maxTime, targetSec);
					if (targetSec > 0) JNIHandler.seekTo(targetSec);
				}
			}
			if (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY) {
				if (pendingReloadPreserveKeyTempo) {
					int targetKey = pendingReloadKeyOffset;
					int dk = targetKey - JNIHandler.keyOffset;
					if (dk != 0) {
						JNIHandler.controlTimidity(dk > 0 ? Constants.jni_tim_keyup : Constants.jni_tim_keydown, dk);
						JNIHandler.keyOffset = targetKey;
					}
					int targetTempo = pendingReloadTempoCount;
					int dt = targetTempo - JNIHandler.tempoCount;
					if (dt != 0) {
						JNIHandler.controlTimidity(dt > 0 ? Constants.jni_tim_speedup : Constants.jni_tim_speeddown, Math.abs(dt));
						JNIHandler.tempoCount = targetTempo;
					}
				}
				pendingReloadPreserveKeyTempo = false;
				pendingReloadKeyOffset = 0;
				pendingReloadTempoCount = 0;
				if (pendingReloadUserMuteMask != 0L || pendingReloadSoloMask != 0L) {
					long mMask = pendingReloadUserMuteMask;
					long sMask = pendingReloadSoloMask;
					pendingReloadUserMuteMask = 0L;
					pendingReloadSoloMask = 0L;
					int chLimit = JNIHandler.isUsingFluidSynth() ? 16 : Math.min(64, JNIHandler.MAX_CHANNELS);
					for (int i = 0; i < chLimit; i++) {
						if ((mMask & (1L << i)) != 0L) JNIHandler.setChannelMuted(i, true);
						if ((sMask & (1L << i)) != 0L) JNIHandler.toggleChannelSolo(i);
					}
					Intent mixIntent = new Intent(Constants.ta_rec);
					mixIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_mixer_state_changed);
					AppBroadcast.send(getApplicationContext(), mixIntent);
				}
			} else {
				pendingReloadPreserveKeyTempo = false;
				pendingReloadKeyOffset = 0;
				pendingReloadTempoCount = 0;
				pendingReloadUserMuteMask = 0L;
				pendingReloadSoloMask = 0L;
			}
			if (pendingReloadAbA >= 0 && (sourceFormat == null || sourceFormat == JNIHandler.mediaBackendFormat)) {
				abA = pendingReloadAbA;
				abB = pendingReloadAbB;
				pendingReloadAbA = pendingReloadAbB = -1;
				if (abB > abA && !restorePaused) {
					handler.removeCallbacks(repeatTick);
					handler.post(repeatTick);
				}
			} else {
				pendingReloadAbA = pendingReloadAbB = -1;
			}
			JNIHandler.reloadSeekingInProgress = false;
			JNIHandler.preserveLatencySmoothingOnRelease = false;
			syncSessionPosition();
			updateMediaSession(currTitle, restorePaused || paused);
			if (restorePaused) {
				pauseWhenReady(generation);
			} else {
				JNIHandler.shouldPlayNow = true;
			}
		} else {
			JNIHandler.reloadSeekingInProgress = false;
			JNIHandler.preserveLatencySmoothingOnRelease = false;
			JNIHandler.shouldPlayNow = true;
		}
	}

	void pauseWhenReady(long generation) {
		if (generation != playGeneration.get() || serviceDestroyed) {
			JNIHandler.shouldPlayNow = true;
			return;
		}
		if (JNIHandler.state == JNIHandler.PlaybackState.STATE_SEEKING) {
			handler.postDelayed(() -> pauseWhenReady(generation), 80);
		} else {
			pauseIfPlaying();
			JNIHandler.shouldPlayNow = true;
		}
	}

	public void play() {
		playInternal(false, 0);
	}

	private void playInternal(boolean preserveReloadState) {
		playInternal(preserveReloadState, 0);
	}

	private int resolvePlaylistIndex(int displayIdx) {
		if (shuffleMode == 1 && shuffledIndices != null) {
			return shuffledIndices.get(displayIdx, displayIdx);
		}
		return displayIdx;
	}

	private void playInternal(boolean preserveReloadState, int advanceDirection) {
		if (pendingMidiEngineReload && !reloadCoord.reloadRunning && playList != null && currSongNumber >= 0 && currSongNumber < playList.size()) {
			int idx = (shuffleMode == 1 && shuffledIndices != null) ? shuffledIndices.get(currSongNumber, currSongNumber) : currSongNumber;
			if (idx >= 0 && idx < playList.size() && Globals.determineFormat(playList.get(idx)) == JNIHandler.MediaFormat.FMT_TIMIDITY) {
				pendingMidiEngineReload = false;
				boolean keepPos = preserveReloadState && (reloadCoord.pendingReloadPositionMs >= 0L || reloadCoord.pendingReloadPause);
				long savedPos = keepPos ? reloadCoord.pendingReloadPositionMs : -1L;
				boolean savedPause = keepPos && reloadCoord.pendingReloadPause;
				fullStop = false;
				shouldAdvance = false;
				stopInternal(!preserveReloadState);
				if (!keepPos) JNIHandler.reloadSeekingInProgress = false;
				reloadCoord.beginReload(keepPos, savedPos, savedPause);
				reloadCoord.playAfterInit = true;
				reloadHost.startEngineReload();
				return;
			}
		}
		if (!preserveReloadState) {
			clearPendingReloadState();
			if (reloadCoord.onPlayNewSongDuringReload()) {
				return;
			}
		} else if (reloadCoord.reloadRunning) {
			reloadCoord.playAfterInit = true;
			return;
		}
		if (playList == null || playList.isEmpty()) {
			restorePlaybackQueueIfNeeded();
		}
		if (playList != null && currSongNumber >= 0 && currSongNumber < playList.size()) {
			// The library can still be resolving a large external SoundFont.
			// Keep the latest selection and start it when initialization completes.
			if (JNIHandler.state == JNIHandler.PlaybackState.STATE_UNINIT) {
				reloadCoord.playAfterInit = true;
				if (!reloadCoord.reloadRunning) {
					reloadCoord.reloadRunning = true;
					reloadHost.startEngineReload();
				}
				return;
			}
			reloadCoord.playAfterInit = false;
			shouldAdvance = false;
			breakLoops = true;
			fullStop = false;
			stopInternal(!preserveReloadState);
			final long request = playGeneration.get();
			submitSafe(playbackWaiter, () -> {
				if (serviceDestroyed || request != playGeneration.get()) return;
				JNIHandler.waitForStop();
				handler.post(() -> {
					if (serviceDestroyed || request != playGeneration.get() || reloadCoord.reloadRunning) return;
					if (JNIHandler.state != JNIHandler.PlaybackState.STATE_IDLE
							&& JNIHandler.state != JNIHandler.PlaybackState.STATE_ERROR) {
						Log.w("MusicService", "Previous player did not stop in time");
						return;
					}
					breakLoops = false;
					Globals.shouldRestore = true;
					continuePlayback(advanceDirection);
				});
			});
		} else {
			Intent resetPlay = new Intent(Constants.ta_rec);
			resetPlay.putExtra(Constants.ta_cmd, Constants.ta_cmd_pause_stop);
			resetPlay.putExtra(Constants.ta_pause, false);
			resetPlay.putExtra(Constants.ta_en_play, true);
			AppBroadcast.send(getApplicationContext(), resetPlay);
		}
	}

	private void continuePlayback(int advanceDirection) {
		if (playList == null || playList.isEmpty()) return;
		final int size = playList.size();
		int resolvedCurr = currSongNumber;
		int songIndex = resolvePlaylistIndex(resolvedCurr);
		if (songIndex < 0 || songIndex >= size) return;

		String candidate = playList.get(songIndex);
		if (advanceDirection != 0 && size > 1
				&& MusicDocument.source(this, candidate) == null
				&& !songExists(candidate)) {
			int step = advanceDirection < 0 ? -1 : 1;
			for (int attempt = 1; attempt < size; attempt++) {
				int nextCurr = ((resolvedCurr + step * attempt) % size + size) % size;
				int nextIdx = resolvePlaylistIndex(nextCurr);
				if (nextIdx < 0 || nextIdx >= size) continue;
				String nextFile = playList.get(nextIdx);
				if (MusicDocument.source(this, nextFile) != null || songExists(nextFile)) {
					resolvedCurr = nextCurr;
					songIndex = nextIdx;
					candidate = nextFile;
					break;
				}
			}
		}
		currSongNumber = resolvedCurr;
		realSongNumber = songIndex;

		final String fileName = candidate;
		Uri source = MusicDocument.source(this, fileName);
		String preparedPath = fileName;
		if (source == null) {
			Uri safFallback = resolveSafFallback(fileName);
			if (safFallback != null) {
				android.content.SharedPreferences.Editor ed = MusicDocument.sources(this).edit();
				preparedPath = MusicDocument.register(this, ed, safFallback, baseName(fileName));
				ed.apply();
				source = safFallback;
			}
		}
		final String targetPath = preparedPath;
		final Uri targetSource = source;
		if (targetSource == null) {
			startPreparedSong(targetPath);
		} else {
			final long generation = playGeneration.get();
			pendingDocument = submitFutureSafe(metadataExecutor, () -> {
				try {
					MusicDocument.prepare(this, targetSource, targetPath);
					handler.post(() -> {
						if (generation != playGeneration.get() || serviceDestroyed) return;
						pendingDocument = null;
						startPreparedSong(targetPath);
					});
				} catch (java.io.IOException | RuntimeException e) {
					Log.w("MusicService", "Cannot open song document", e);
					handler.post(() -> {
						if (generation != playGeneration.get() || serviceDestroyed) return;
						pendingDocument = null;
						clearPendingReloadState();
						paused = true;
						abandonAudioFocus();
						updateNotification(baseName(targetPath), true);
						Intent stopIntent = new Intent(Constants.ta_rec);
						stopIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_pause_stop);
						stopIntent.putExtra(Constants.ta_pause, false);
						stopIntent.putExtra(Constants.ta_en_play, true);
						AppBroadcast.send(getApplicationContext(), stopIntent);
						Toast.makeText(this, R.string.fb_song_unavailable, Toast.LENGTH_LONG).show();
					});
				}
			});
		}
	}

	private void savePlaybackQueue() {
		if (playList == null || playList.isEmpty()) return;
		com.xperia64.timidityae.util.PlaybackQueueSnapshot.save(
				this, playList, currSongNumber, realSongNumber, shuffleMode, loopMode, currFold, currTitle);
	}

	private void restorePlaybackQueueIfNeeded() {
		if (playList != null && !playList.isEmpty()) return;
		com.xperia64.timidityae.util.PlaybackQueueSnapshot.State snap =
				com.xperia64.timidityae.util.PlaybackQueueSnapshot.load(this);
		if (snap == null || !snap.isValid()) return;
		playList = new ArrayList<>(snap.playList);
		loopMode = snap.loopMode;
		shuffleMode = snap.shuffleMode;
		currFold = snap.currFold;
		currTitle = snap.currTitle;
		realSongNumber = snap.realSongNumber;
		if (shuffleMode == 1) {
			fixedShuffle = false;
			genShuffledPlist();
			if (reverseShuffledIndices != null && realSongNumber >= 0 && realSongNumber < playList.size()) {
				currSongNumber = reverseShuffledIndices.get(realSongNumber, snap.currSongNumber);
			} else {
				currSongNumber = snap.currSongNumber;
			}
		} else {
			fixedShuffle = true;
			currSongNumber = snap.currSongNumber;
			if (realSongNumber < 0 || realSongNumber >= playList.size()) {
				realSongNumber = currSongNumber;
			}
		}
		Log.i("MusicService", "Restored playback queue: size=" + playList.size() + " idx=" + currSongNumber);
	}

	private java.util.concurrent.Future<?> pendingDocument;

	private void cancelDocumentLoad() {
		if (pendingDocument != null) {
			playGeneration.incrementAndGet();
			pendingDocument.cancel(true);
			pendingDocument = null;
		}
	}

	private void startPreparedSong(final String fileName) {
			// Title, artwork and the existence check are disk I/O. The worker
			// does them and this thread only waits for the result, so neither
			// the retriever nor a stat runs on the UI thread.
			SongInfo info = loadSongInfo(fileName);
			currTitle = info.title;
			savePlaybackQueue();
			Globals.currArt = info.art;
			updateWidgetArt();
			// Only now is the artwork for this song in Globals.currArt, so the
			// "refresh the art" broadcast belongs here, not before the load.
			Intent outgoingIntent = new Intent();
			outgoingIntent.setAction(Constants.ta_rec);
			outgoingIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_update_art);
			AppBroadcast.send(getApplicationContext(), outgoingIntent);
				shouldAdvance = true;
				paused = false;
				pausedByFocusLoss = false;
				duckedByFocusLoss = false;
				focusLostWhileLoading = false;
				JNIHandler.setAudioDucked(false);
			if (!requestAudioFocus()) {
				clearPendingReloadState();
				shouldAdvance = false;
				paused = true;
				if (wl != null && wl.isHeld()) wl.release();
				updateNotification(currTitle, true);
				final Intent stopIntent = new Intent();
				stopIntent.setAction(Constants.ta_rec);
				stopIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_pause_stop);
				stopIntent.putExtra(Constants.ta_pause, false);
				stopIntent.putExtra(Constants.ta_en_play, true);
				AppBroadcast.send(getApplicationContext(), stopIntent);
				return;
			}
			final long myGen = playGeneration.incrementAndGet();
			final long reloadPosMs = reloadCoord.pendingReloadPositionMs;
			final JNIHandler.MediaFormat reloadSourceFmt = pendingReloadSourceFormat;
			final boolean reloadPause = reloadCoord.pendingReloadPause;
			final com.xperia64.timidityae.util.SongMixPresetStore.SongMixPreset reloadRuntimeMix = pendingReloadRuntimeMix;
			reloadCoord.clearPendingPlaybackRestore();
			pendingReloadSourceFormat = null;
			pendingReloadRuntimeMix = null;
			final int x = JNIHandler.play(fileName, info.exists, true);
				if (x != 0) {
					clearPendingReloadState();
					JNIHandler.shouldPlayNow = true;
					toastErrorCode(x);
					shouldAdvance = false;
					paused = true;
					abandonAudioFocus();
					if (wl != null && wl.isHeld()) wl.release();
					updateNotification(currTitle, true);
					final Intent stopIntent = new Intent();
					stopIntent.setAction(Constants.ta_rec);
					stopIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_pause_stop);
					stopIntent.putExtra(Constants.ta_pause, false);
					stopIntent.putExtra(Constants.ta_en_play, true);
					AppBroadcast.send(getApplicationContext(), stopIntent);
				} else {
					if (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY
							&& ((reloadRuntimeMix != null && !reloadRuntimeMix.isEmpty())
									|| JNIHandler.startupPreset != null
									|| JNIHandler.startupMixPreset != null)) {
						JNIHandler.startupPresetsPending = true;
					}
				if (EngineReloadCoordinator.shouldRestoreReloadState(reloadPosMs, reloadPause)) {
						if (reloadPause) JNIHandler.shouldPlayNow = false;
						restoreAfterLoad(myGen, reloadPosMs, reloadPause, reloadSourceFmt);
					}
					com.xperia64.timidityae.util.PlayHistoryStore.record(getApplicationContext(), fileName);
					updateNotification(currTitle, paused);
					new Thread(new Runnable() {
						public void run() {
							// Wait for timidity to actually start playing
							while (!breakLoops && myGen == playGeneration.get()
									&& JNIHandler.state == JNIHandler.PlaybackState.STATE_LOADING && shouldAdvance) {
								try {
									Thread.sleep(10);
								} catch (InterruptedException ignored) {
									Thread.currentThread().interrupt();
									break;
								}
							}
							if (!breakLoops && myGen == playGeneration.get()) {
								if (focusLostWhileLoading) {
									handler.post(() -> {
										if (myGen == playGeneration.get() && focusLostWhileLoading) {
											focusLostWhileLoading = false;
											pauseIfPlaying(pausedByFocusLoss);
										}
									});
								}
								// The engine is now really playing: flip the MediaSession from
								// NONE to PLAYING for the lockscreen / quick settings card.
								handler.post(() -> {
									if (myGen == playGeneration.get() && !serviceDestroyed) {
										updateMediaSession(currTitle, paused);
									}
								});
								final Intent guiIntent = new Intent();
								guiIntent.setAction(Constants.ta_rec);
								guiIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_gui_play);
								guiIntent.putExtra(Constants.ta_startt, JNIHandler.maxTime);
								guiIntent.putExtra(Constants.ta_songttl, currTitle);
								guiIntent.putExtra(Constants.ta_filename, fileName);
								guiIntent.putExtra(Constants.ta_highlight, currSongNumber);
								AppBroadcast.send(getApplicationContext(), guiIntent);
							}
							String preset = (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY) ? JNIHandler.startupPreset : null;
							com.xperia64.timidityae.util.SongMixPresetStore.SongMixPreset mixPreset =
									(JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY)
											? ((reloadRuntimeMix != null && !reloadRuntimeMix.isEmpty()) ? reloadRuntimeMix : JNIHandler.startupMixPreset)
											: null;
							if ((preset != null || mixPreset != null) && !breakLoops && myGen == playGeneration.get() && shouldAdvance) {
								if (JNIHandler.isUsingFluidSynth()) JNIHandler.shouldPlayNow = false;
								JNIHandler.currTime = 0;
								while (JNIHandler.isActive() && !breakLoops && myGen == playGeneration.get()
										&& shouldAdvance && !JNIHandler.startupPresetReady && !JNIHandler.dataWritten) {
									try {
										Thread.sleep(25);
									} catch (InterruptedException e) {
										Thread.currentThread().interrupt();
										break;
									}
								}
								if (!breakLoops && myGen == playGeneration.get() && shouldAdvance && JNIHandler.isActive()) {
									final boolean skipSeekToZero = (reloadPosMs >= 0L) || JNIHandler.reloadSeekingInProgress;
									startupPresetsApplying = true;
									submitSafe(presetWorker, () -> applyStartupPresets(preset, mixPreset, myGen, skipSeekToZero));
								} else if (myGen == playGeneration.get()) {
									JNIHandler.startupPresetsPending = false;
									if (!JNIHandler.reloadSeekingInProgress) JNIHandler.shouldPlayNow = true;
								}
							} else if (myGen == playGeneration.get() && JNIHandler.startupPresetsPending && !startupPresetsApplying) {
								JNIHandler.startupPresetsPending = false;
								if (!JNIHandler.reloadSeekingInProgress) JNIHandler.shouldPlayNow = true;
							}
							if (myGen != playGeneration.get()) return;
							// Wait for this song to finish.
							JNIHandler.waitForPlaybackEnd();
							if (myGen == playGeneration.get() && JNIHandler.state == JNIHandler.PlaybackState.STATE_ERROR)
							{
								shouldAdvance = false;
								abandonAudioFocus();
								if (wl != null && wl.isHeld()) wl.release();
								handler.post(new Runnable() {
									@Override
									public void run() {
										Toast.makeText(MusicService.this, getString(R.string.err_load_file, JNIHandler.errorReason), Toast.LENGTH_SHORT).show();
									}
								});
								if(JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_SOX)
								{
									final Intent openSoxDialog = new Intent();
									openSoxDialog.setAction(Constants.ta_rec);
									openSoxDialog.putExtra(Constants.ta_cmd, Constants.ta_cmd_sox_dialog);
									AppBroadcast.send(getApplicationContext(), openSoxDialog);
									Globals.hardStop = true;
								}
								JNIHandler.state = JNIHandler.PlaybackState.STATE_IDLE;
								paused = true;
								handler.post(() -> { if (myGen != playGeneration.get() || serviceDestroyed) return; updateNotification(currTitle, true); });
								final Intent stopIntent = new Intent();
								stopIntent.setAction(Constants.ta_rec);
								stopIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_pause_stop);
								stopIntent.putExtra(Constants.ta_pause, false);
								stopIntent.putExtra(Constants.ta_en_play, true);
								AppBroadcast.send(getApplicationContext(), stopIntent);
							}
							if (myGen == playGeneration.get() && shouldAdvance && !breakLoops) {
								handler.post(() -> {
									if (myGen != playGeneration.get() || serviceDestroyed || !shouldAdvance || breakLoops) return;
									shouldAdvance = false;
									if (playList != null && playList.size() > 1 && (((currSongNumber + 1 < playList.size() && loopMode == 0)) || loopMode == 1)) {
										final Intent nextIntent = new Intent();
										nextIntent.putExtra("songGeneration", myGen);
										nextIntent.setAction(Constants.msrv_rec);
										nextIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_next);
										AppBroadcast.send(getApplicationContext(), nextIntent);
									} else if (loopMode == 2) {
										final Intent playIntent = new Intent();
										playIntent.putExtra("songGeneration", myGen);
										playIntent.setAction(Constants.msrv_rec);
										playIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_play);
										AppBroadcast.send(getApplicationContext(), playIntent);
									} else {
										// End of the queue. A single file opened on its own is
										// not a one-item playlist that repeats forever: the
										// transport stops at the end unless repeat-one is on.
										// Park the position at the duration so the session and
										// the seek bar read 3:00 instead of drifting past it.
										Globals.hardStop = true;
										JNIHandler.currTime = JNIHandler.maxTime;
										paused = true;
										pausedByFocusLoss = false;
										focusLostWhileLoading = false;
										duckedByFocusLoss = false;
										JNIHandler.setAudioDucked(false);
										abandonAudioFocus();
										updateNotification(currTitle, true);
										final Intent stopIntent = new Intent();
										stopIntent.setAction(Constants.ta_rec);
										stopIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_pause_stop);
										stopIntent.putExtra(Constants.ta_pause, false);
										stopIntent.putExtra(Constants.ta_en_play, true);
										AppBroadcast.send(getApplicationContext(), stopIntent);
									}
								});
							}
						}
					}).start();
				}
	}

	public void pause() {
		if (JNIHandler.isExportingWav()) return;
		boolean handledDuringReload = reloadCoord.onPauseToggle();
		cancelDocumentLoad();
		if (handledDuringReload) {
			paused = true;
			return;
		}
		if (playList != null && currSongNumber >= 0 && JNIHandler.isActive()) {
			if (paused || JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED) {
				resumeOrPlay();
			} else {
				pauseIfPlaying();
			}
		}
	}

	public void next() {
		if (JNIHandler.isExportingWav()) return;
		if (playList == null || playList.isEmpty()) {
			restorePlaybackQueueIfNeeded();
		}
		if (playList != null && currSongNumber >= 0 && !playList.isEmpty()) {
			breakLoops = true;

			if (playList.size() > 1) {
				if (shuffleMode == 2) {
					int step = 1 + random.nextInt(playList.size() - 1);
					currSongNumber = (currSongNumber + step) % playList.size();
				} else {
					if (++currSongNumber >= playList.size()) {
						currSongNumber = 0;
					}
				}
			}
			realSongNumber = resolvePlaylistIndex(currSongNumber);
			playInternal(false, 1);
		}
	}

	private static final long PREVIOUS_RESTART_THRESHOLD_MS = 3000L;
	private long lastPrevRestartElapsedMs = 0L;

	public void previous() {
		if (JNIHandler.isExportingWav()) return;
		if (playList == null || playList.isEmpty()) {
			restorePlaybackQueueIfNeeded();
		}
		if (playList == null || currSongNumber < 0 || playList.isEmpty()) return;
		long now = SystemClock.elapsedRealtime();
		boolean recentlyRestarted = (now - lastPrevRestartElapsedMs) < 1500L;
		if (!recentlyRestarted && JNIHandler.isActive() && enginePositionMs() >= PREVIOUS_RESTART_THRESHOLD_MS) {
			lastPrevRestartElapsedMs = now;
			shouldAdvance = true;
			JNIHandler.seekTo(0);
			JNIHandler.currTime = 0;
			updateMediaSession(currTitle, paused);
			Intent rewindIntent = new Intent(Constants.ta_rec);
			rewindIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_seek_synced);
			AppBroadcast.send(getApplicationContext(), rewindIntent);
			return;
		}
		lastPrevRestartElapsedMs = 0L;
		shouldAdvance = false;
		breakLoops = true;
		currSongNumber -= 1;
		if (currSongNumber < 0) {
			currSongNumber = playList.size() - 1;
		}
		realSongNumber = resolvePlaylistIndex(currSongNumber);
		playInternal(false, -1);
	}

	public void stop() {
		stopInternal(true);
	}

	private void stopInternal(boolean clearReload) {
		if (singleExportUri != null) {
			Intent interrupted = new Intent(Constants.ta_rec);
			interrupted.putExtra(Constants.ta_cmd, Constants.ta_cmd_special_notification_finished);
			interrupted.putExtra(Constants.msrv_outuri, singleExportUri);
			interrupted.putExtra("exportError", true);
			AppBroadcast.send(this, interrupted);
			singleExportUri = null;
		}
		clearRepeat();
		handler.removeCallbacks(sessionTicker);
		handler.removeCallbacks(detachPausedForeground);
		handler.removeCallbacks(headsetHookRunnable);
		cancelDocumentLoad();
		playGeneration.incrementAndGet();
		if (clearReload) {
			clearPendingReloadState();
		}
		reloadCoord.playAfterInit = false;
		pausedByFocusLoss = false;
		focusLostWhileLoading = false;
		duckedByFocusLoss = false;
		JNIHandler.setAudioDucked(false);
		if (fullStop) abandonAudioFocus();
		if (JNIHandler.isActive() || JNIHandler.state == JNIHandler.PlaybackState.STATE_LOADING) {
			breakLoops = true;
			Intent stopIntent = new Intent();
			stopIntent.setAction(Constants.ta_rec);
			stopIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_pause_stop);
			stopIntent.putExtra(Constants.ta_pause, false);
			AppBroadcast.send(getApplicationContext(), stopIntent);

			Globals.shouldRestore = false;
			JNIHandler.stop();
		}
		if (fullStop) {
			paused = true;
			Globals.shouldRestore = false;
			if (wl != null && wl.isHeld())
				wl.release();
			foreground = false;
			fullStop = false;
			if (media3Player != null) media3Player.refresh();
			// Fix the widget
			if (shouldDoWidget) {
				Intent widgetStopIntent = new Intent(this, TimidityAEWidgetProvider.class);
				widgetStopIntent.setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE);
				widgetStopIntent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, widgetIds);
				widgetStopIntent.putExtra("com.xperia64.timidityae.timidityaewidgetprovider.paused", true);
				widgetStopIntent.putExtra("com.xperia64.timidityae.timidityaewidgetprovider.title", "");
				widgetStopIntent.putExtra("com.xperia64.timidityae.timidityaewidgetprovider.onlyart", false);
				widgetStopIntent.putExtra("com.xperia64.timidityae.timidityaewidgetprovider.death", true);
				AppBroadcast.send(getApplicationContext(), widgetStopIntent);
			} else {
				SettingsStorage.nukedWidgets = true;
			}
			ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE); NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE); if (nm != null) { try { nm.cancel(Globals.NOTIFICATION_ID); } catch (Exception ignored) {} }
		}
	}

	/**
	 * Pushes the current engine state into the Media3 session. TimidityPlayer
	 * derives title, duration, position and play state from JNIHandler, so the
	 * session only has to be told to re-read it.
	 */
	private void updateMediaSession(String title, boolean paused) {
		if (abB > abA && abA >= 0) {
			handler.removeCallbacks(repeatTick);
			if (!paused) handler.post(repeatTick);
		}
		if (media3Player != null) {
			media3Player.refresh();
			sessionPushWall = SystemClock.elapsedRealtime();
			sessionPushPos = enginePositionMs();
			handler.removeCallbacks(sessionTicker);
			if (title != null && !paused)
				handler.postDelayed(sessionTicker, 1000);
		}
	}

	/* Media3 extrapolates the session position from the last pushed state at
	 * the playback speed, so a session that is only refreshed on state changes
	 * drifts away from the engine (visible on this emulator, whose audio
	 * pipeline runs slower than wall time, and on a real device after a
	 * pause/seek). Compare the extrapolated position with JNIHandler.currTime
	 * once a second and only re-push when the drift is worth it, so the
	 * notification is not rebuilt every tick. */
	private long sessionPushWall;
	private long sessionPushPos;

	public long enginePositionMs() {
		long pos = JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER
				? currentBackendPos() : JNIHandler.currTime * 1000L;
		JNIHandler.PlaybackState s = JNIHandler.state;
		if (s == JNIHandler.PlaybackState.STATE_PLAYING
				|| s == JNIHandler.PlaybackState.STATE_RESUMING
				|| s == JNIHandler.PlaybackState.STATE_SEEKING) {
			// Bluetooth sinks buffer audio; the session should report what is heard.
			pos = com.xperia64.timidityae.synth.OutputLatency.audiblePositionMs(pos);
		}
		return pos;
	}

	private final Runnable sessionTicker = new Runnable() {
		@Override
		public void run() {
			JNIHandler.PlaybackState s = JNIHandler.state;
			if (media3Player == null || paused
					|| (s != JNIHandler.PlaybackState.STATE_PLAYING
						&& s != JNIHandler.PlaybackState.STATE_LOADING
						&& s != JNIHandler.PlaybackState.STATE_RESUMING
						&& s != JNIHandler.PlaybackState.STATE_SEEKING)) {
				return;
			}
			if (wl != null) wl.acquire(PLAYBACK_WAKE_LOCK_MS);
			boolean screenOn = (pm == null) || pm.isInteractive();
			if (screenOn) {
				double speedScale = (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY && JNIHandler.playbackPercentage > 0)
						? (JNIHandler.playbackPercentage / 100.0) : 1.0;
				long extrapolated = sessionPushPos + Math.round((SystemClock.elapsedRealtime() - sessionPushWall) * speedScale);
				long actual = enginePositionMs();
				if (Math.abs(extrapolated - actual) > 2000) {
					media3Player.refresh();
					sessionPushWall = SystemClock.elapsedRealtime();
					sessionPushPos = actual;
				}
			}
			handler.postDelayed(this, screenOn ? 1000L : 5000L);
		}
	};

	public void updateNotification(String title, boolean paused) { if (serviceDestroyed) return;
		// System.out.println("Updating notification");
		updateMediaSession(title, paused);
		if (!postNotification(title, paused, false)) {
			fullStop = true;
			shouldAdvance = false;
			stopInternal(true);
		}
	}

	/**
	 * Builds and posts the media notification. Media3 calls this through
	 * onUpdateNotification() as well; it never re-invalidates the session,
	 * which would loop.
	 */
	private boolean postNotification(String title, boolean paused, boolean forceForeground) {
		if (title == null)
			title = currTitle == null ? "" : currTitle;

		int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
		PendingIntent prevPi = createServiceCommandPendingIntent(this, 1, Constants.msrv_cmd_prev, true);
		PendingIntent playPausePi = createServiceCommandPendingIntent(this, 2, Constants.msrv_cmd_play_or_pause, true);
		PendingIntent nextPi = createServiceCommandPendingIntent(this, 3, Constants.msrv_cmd_next, true);
		final Intent emptyIntent = new Intent(this, TimidityActivity.class);

		NotificationManager mNotificationManager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
		String NOTIFICATION_CHANNEL_ID = "timidity_playing_channel";
		NotificationCompat.Builder mBuilder;
		PendingIntent pendingIntent = PendingIntent.getActivity(this, 5, emptyIntent, piFlags);
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			mBuilder = new NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID).setSmallIcon(R.drawable.ic_lol);
		} else {
			mBuilder = new NotificationCompat.Builder(this).setSmallIcon(R.drawable.ic_lol);
		}

		String sub = currentSubtitle();
		mBuilder = mBuilder.setContentTitle(title)
				.setContentText(sub != null ? sub : getString(R.string.app_name))
				.setContentIntent(pendingIntent)
				.setOnlyAlertOnce(true)
				.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
				.setOngoing(!paused)
				.setVisibility(NotificationCompat.VISIBILITY_PUBLIC);
		if (Globals.currArt != null && !Globals.currArt.isRecycled()) {
			mBuilder.setLargeIcon(Globals.currArt);
		}

		// Pure MediaStyle on Android O+ renders cleanly in both Light and Dark
		// themes (mixing setContent(remoteViews) caused black text on dark shade).
		if (audioSession != null) {
			mBuilder.addAction(new NotificationCompat.Action(R.drawable.ic_media_previous,
					getString(R.string.notif_prev), prevPi));
			mBuilder.addAction(new NotificationCompat.Action(paused ? R.drawable.ic_media_play : R.drawable.ic_media_pause,
					getString(R.string.notif_play_pause), playPausePi));
			mBuilder.addAction(new NotificationCompat.Action(R.drawable.ic_media_next,
					getString(R.string.notif_next), nextPi));
			mBuilder.setStyle(new MediaStyleNotificationHelper.MediaStyle(audioSession)
					.setShowActionsInCompactView(0, 1, 2));
		} else {
			remoteViews = new RemoteViews(getPackageName(), R.layout.music_notification);
			remoteViews.setTextViewText(R.id.titley, title);
			remoteViews.setImageViewResource(R.id.notPause, (paused) ? R.drawable.ic_media_play : R.drawable.ic_media_pause);
			remoteViews.setOnClickPendingIntent(R.id.notPrev, prevPi);
			remoteViews.setOnClickPendingIntent(R.id.notPause, playPausePi);
			remoteViews.setOnClickPendingIntent(R.id.notNext, nextPi);
			remoteViews.setOnClickPendingIntent(R.id.notStop, createServiceCommandPendingIntent(this, 4, Constants.msrv_cmd_stop, false));
			mBuilder.setContent(remoteViews);
		}

		mainNotification = mBuilder.build();
		mainNotification.flags |= Notification.FLAG_ONLY_ALERT_ONCE;
		if (!paused) {
			mainNotification.flags |= Notification.FLAG_ONGOING_EVENT;
		}
		if ((!paused && !foreground) || forceForeground) {
			try {
				if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
					ServiceCompat.startForeground(this, Globals.NOTIFICATION_ID, mainNotification,
							ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
				} else {
					startForeground(Globals.NOTIFICATION_ID, mainNotification);
				}
				foreground = true;
			} catch (IllegalStateException e) {
				Log.w("TIMIDITY", "Background playback start declined by Android", e);
				return false;
			} catch (SecurityException e) {
				Log.w("TIMIDITY", "Foreground media service denied by Android", e);
				return false;
			}
		} else {
			try {
				if (mNotificationManager != null) mNotificationManager.notify(Globals.NOTIFICATION_ID, mainNotification);
			} catch (SecurityException e) {
				Log.w("TIMIDITY", "Cannot post the media notification", e);
			}
			if (paused && foreground && !pausedByFocusLoss) {
				ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH);
				foreground = false;
			}
		}
		if (!paused && (JNIHandler.isActive() || JNIHandler.state == JNIHandler.PlaybackState.STATE_LOADING)) {
			if (wl != null) wl.acquire(PLAYBACK_WAKE_LOCK_MS);
		} else {
			if (wl != null && wl.isHeld()) wl.release();
		}
		if (shouldDoWidget) {
			widgetIds = AppWidgetManager.getInstance(getApplication()).getAppWidgetIds(
					new ComponentName(getApplication(), TimidityAEWidgetProvider.class));
			if (widgetIds != null && widgetIds.length > 0) {
				Intent intent = new Intent(this, TimidityAEWidgetProvider.class);
				intent.setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE);
				intent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, widgetIds);
				intent.putExtra("com.xperia64.timidityae.timidityaewidgetprovider.paused", paused);
				intent.putExtra("com.xperia64.timidityae.timidityaewidgetprovider.title", currTitle);
				intent.putExtra("com.xperia64.timidityae.timidityaewidgetprovider.onlyart", false);
				AppBroadcast.send(getApplicationContext(), intent);
			}
		}
		return true;
	}


	@Override
	public void onUpdateNotification(MediaSession session, boolean startInForegroundRequired) {
		// startPreparedSong posts the first card. A queued callback must not
		// create an empty card at bind time or resurrect one after a full stop.
		boolean allowForeground = startInForegroundRequired && !paused;
		if (session != audioSession || currTitle == null || (!foreground && !allowForeground))
			return;
		postNotification(currTitle, paused, allowForeground);
	}

	/**
	 * Album art is displayed a screen wide at most, but a scanned cover can be
	 * 4000x4000. Decoding it at full size was a classic transient OOM (audit
	 * G15), so every art path goes through a sampled decode capped here. The
	 * notification, the widget and the MediaSession all reuse the same bitmap.
	 */
	private static final int MAX_ART_EDGE = 1024;

	private static Bitmap decodeScaledArt(byte[] data) {
		if (data == null || data.length == 0) return null;
		try {
			BitmapFactory.Options bounds = new BitmapFactory.Options();
			bounds.inJustDecodeBounds = true;
			BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
			if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
			BitmapFactory.Options opts = new BitmapFactory.Options();
			opts.inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight);
			opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
			return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
		} catch (Throwable ignored) {
			return null;
		}
	}

	private static Bitmap decodeScaledArt(String path) {
		try {
			BitmapFactory.Options bounds = new BitmapFactory.Options();
			bounds.inJustDecodeBounds = true;
			BitmapFactory.decodeFile(path, bounds);
			if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
			BitmapFactory.Options opts = new BitmapFactory.Options();
			opts.inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight);
			opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
			return BitmapFactory.decodeFile(path, opts);
		} catch (Throwable ignored) {
			return null;
		}
	}

	private static int sampleSize(int w, int h) {
		int s = 1;
		while (w / s > MAX_ART_EDGE || h / s > MAX_ART_EDGE) s *= 2;
		return s;
	}

}
