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
	private final java.util.concurrent.atomic.AtomicLong playGeneration = new java.util.concurrent.atomic.AtomicLong(0);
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

		// Android versions less than M kill the Service if the app is removed for some reason.
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
			Intent intent = new Intent(this, DummyActivity.class);
			intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
			startActivity(intent);
			super.onTaskRemoved(rootIntent);
		}
	}

	@Override
	public int onStartCommand(Intent intent, int flags, int startId) {
		super.onStartCommand(intent, flags, startId);
		return START_NOT_STICKY;
	}

	/**
	 * Audio focus replaced the old READ_PHONE_STATE / TelephonyManager dance
	 * (audit C6): it needs no permission, it also covers other media apps and
	 * assistant voice prompts, and it never crashes on API 31+.
	 */
	private AudioFocusRequest focusRequest;
	private boolean pausedByFocusLoss = false;

	private final AudioManager.OnAudioFocusChangeListener focusChangeListener =
			new AudioManager.OnAudioFocusChangeListener() {
				@Override
				public void onAudioFocusChange(int change) {
					switch (change) {
						case AudioManager.AUDIOFOCUS_LOSS:
							pausedByFocusLoss = false;
							if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING
									&& !(JNIHandler.currentWavWriter != null && !JNIHandler.currentWavWriter.finishedWriting)) {
								pauseIfPlaying();
							}
							break;
						case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
							if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING
									&& !(JNIHandler.currentWavWriter != null && !JNIHandler.currentWavWriter.finishedWriting)) {
								pausedByFocusLoss = true;
								pauseIfPlaying();
							}
							break;
						case AudioManager.AUDIOFOCUS_GAIN:
							if (pausedByFocusLoss && paused && JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED) {
								pausedByFocusLoss = false;
								resumeOrPlay();
							}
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
						.setWillPauseWhenDucked(true)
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

	private BroadcastReceiver serviceReceiver = new BroadcastReceiver() {

		@SuppressWarnings("unchecked")
		@Override
		public void onReceive(Context context, Intent intent) {
			if (intent.getAction().equals(Intent.ACTION_MEDIA_BUTTON)) {

				KeyEvent event = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
				if (event != null && event.getAction() == KeyEvent.ACTION_DOWN) {
					switch (event.getKeyCode()) {
						case KeyEvent.KEYCODE_MEDIA_PLAY:
						case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
						case KeyEvent.KEYCODE_MEDIA_PAUSE:
							if (JNIHandler.isActive()) {
								pause();
							} else {
								play();
							}
							break;
						case KeyEvent.KEYCODE_MEDIA_NEXT:
							shouldAdvance = false;
							next();
							break;
						case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
							shouldAdvance = false;
							previous();
							break;
						case KeyEvent.KEYCODE_MEDIA_STOP:
							fullStop = true;
							shouldAdvance = false;
							stop();
							break;
					}
				}
			} else if (Intent.ACTION_HEADSET_PLUG.equals(intent.getAction())) {
				if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING && intent.getIntExtra("state", -1) == 0) {
					pause();
				}
			} else if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
				// Headphones unplugged, or a Bluetooth/USB route disappeared.
				if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING) {
					pause();
				}
			} else {
				int cmd = intent.getIntExtra(Constants.msrv_cmd, Constants.msrv_cmd_error); // V
				// System.out.println("Cmd received: "+cmd);

				// Sigh. Here we go:
				Intent outgoingIntent = new Intent();
				switch (cmd) {
					case Constants.msrv_cmd_load_plist_play: // We have a new playlist. Load it and the immediate song to load.
						breakLoops = true;
						ArrayList<String> tmpList = Globals.plist;
						if (tmpList == null) {
							break;
						}
						int tmpNum = intent.getIntExtra(Constants.msrv_songnum, -1);
						if (tmpNum <= -1) {
							break;
						}
						boolean shouldCopyPlist = intent.getBooleanExtra(Constants.msrv_cpplist, true);
						if (shouldCopyPlist) {
							currSongNumber = realSongNumber = tmpNum;
							playList = tmpList;
							genShuffledPlist();

						} else {
							currSongNumber = tmpNum;
							if (shuffleMode == 1) {
								realSongNumber = shuffledIndices.get(tmpNum);
							}
						}
						Globals.plist = null;
						//tmpList = null;
						currFold = intent.getStringExtra(Constants.msrv_currfold);

						if (shuffleMode == 1 && shouldCopyPlist) {
							currSongNumber = reverseShuffledIndices.get(realSongNumber);
						}
						outgoingIntent.setAction(Constants.ta_rec);
						outgoingIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_copy_plist);
						if (shuffleMode == 1) {
							Globals.tmpplist = new ArrayList<>();
							for (int i = 0; i < playList.size(); i++) {
								Globals.tmpplist.add(playList.get(shuffledIndices.get(i)));
							}
						} else {
							Globals.tmpplist = playList;
						}
						AppBroadcast.send(getApplicationContext(), outgoingIntent);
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
						shouldAdvance = false;
						previous();
						break;
					case Constants.msrv_cmd_stop: // Stop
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
						break;
					case Constants.msrv_cmd_shuf_mode: // Shuffle mode
						shuffleMode = intent.getIntExtra(Constants.msrv_shufmode, 0);
						if (playList == null) {
							break;
						}
						if (shuffleMode == 1) {
							fixedShuffle = false;
							if (SettingsStorage.reShuffle || reverseShuffledIndices == null || shuffledIndices == null) {
								genShuffledPlist();
							}
							if (reverseShuffledIndices == null) {
								break;
							}
							currSongNumber = reverseShuffledIndices.get(currSongNumber);
						} else {
							if (!fixedShuffle) {
								currSongNumber = realSongNumber;
								fixedShuffle = true;
							}
						}
						outgoingIntent.setAction(Constants.ta_rec);
						outgoingIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_copy_plist);
						outgoingIntent.putExtra(Constants.ta_highlight, currSongNumber);
						if (shuffleMode == 1) {
							Globals.tmpplist = new ArrayList<>();
							for (int i = 0; i < playList.size(); i++) {
								Globals.tmpplist.add(playList.get(shuffledIndices.get(i)));
							}
						} else {
							Globals.tmpplist = playList;
						}
						AppBroadcast.send(getApplicationContext(), outgoingIntent);
						break;
				/*
				 * case ServiceStrings.msrv_cmd_req_time: // Request seekBar times break;
				 */
					case Constants.msrv_cmd_seek: // Actually seek
						JNIHandler.seekTo(intent.getIntExtra(Constants.msrv_seektime, 1));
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
						if (shuffleMode == 1 && shuffledIndices != null) {
							Globals.tmpplist = new ArrayList<>();
							for (int i = 0; i < playList.size(); i++) {
								int si = shuffledIndices.get(i, i);
								if (si >= 0 && si < playList.size()) Globals.tmpplist.add(playList.get(si));
							}
						} else {
							Globals.tmpplist = playList;
						}
						AppBroadcast.send(getApplicationContext(), outgoingIntent);
						break;
					case Constants.msrv_cmd_play_or_pause:
						if (JNIHandler.isActive()) {
							pause();
						} else {
							play();
						}
						break;
					case Constants.msrv_cmd_write_new: // We want to write an output file
						fullStop = true;
						shouldAdvance = false;
						Globals.hardStop = true;
						stop();
						JNIHandler.waitForStop();
						final String input = intent.getStringExtra(Constants.msrv_infile);
						String output = intent.getStringExtra(Constants.msrv_outfile);
						String outputUri = intent.getStringExtra(Constants.msrv_outuri);
						boolean outputReady = false;
						if (input != null && outputUri != null) {
							// SAF destination (batch export): hand the descriptor
							// to the writer; nothing is buffered in app storage.
							try {
								ParcelFileDescriptor pfd = getContentResolver()
										.openFileDescriptor(Uri.parse(outputUri), "rw");
								if (pfd != null) {
									JNIHandler.setupOutputFile(pfd);
									outputReady = true;
								}
							} catch (Exception e) {
								Log.w("MusicService", "Cannot open the export destination " + outputUri, e);
							}
						} else if (input != null && output != null) {
							JNIHandler.setupOutputFile(output);
							outputReady = true;
						}
						if (outputReady) {
							breakLoops = false;
							if (JNIHandler.play(input) != 0) {
								JNIHandler.abortOutputFile();
							}
						}
						new Thread(new Runnable() {

							@Override
							public void run() {
								// Wait for TiMidity to start or until canceled or aborted.
								while (!breakLoops && ((JNIHandler.state != JNIHandler.PlaybackState.STATE_PLAYING))) {
									if (JNIHandler.state == JNIHandler.PlaybackState.STATE_IDLE) {
										// LOADING -> IDLE = Error
										breakLoops = true;
									}
									try {
										Thread.sleep(10);
									} catch (InterruptedException ignored) {}
								}
								if (new File(input + ".def.tcf").exists() || new File(input + ".def.tzf").exists()) {
									String suffix;
									if (new File(input + ".def.tcf").exists() && new File(input + ".def.tzf").exists()) {
										suffix = (SettingsStorage.compressCfg ? ".def.tzf" : ".def.tcf");
									} else if (new File(input + ".def.tcf").exists()) {
										suffix = ".def.tcf";
									} else {
										suffix = ".def.tzf";
									}
									JNIHandler.shouldPlayNow = false;
									JNIHandler.currTime = 0;

									// Wait for data to be written
									// TODO: When STATE_LOADING is more robust, wait for it to transition instead of this:
									while (JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING && !breakLoops && !JNIHandler.dataWritten) {
										try {
											Thread.sleep(25);
										} catch (InterruptedException e) {
											e.printStackTrace();
										}
									}
									Intent loadCfgIntent = new Intent(); // silly, but should be done async. I think.
									loadCfgIntent.setAction(Constants.msrv_rec);
									loadCfgIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_load_cfg);
									loadCfgIntent.putExtra(Constants.msrv_infile, input + suffix);
									loadCfgIntent.putExtra(Constants.msrv_reset, true);
									AppBroadcast.send(getApplicationContext(), loadCfgIntent);
								}
								JNIHandler.waitForPlaybackEnd();
								Intent outgoingIntent = new Intent();
								outgoingIntent.setAction(Constants.ta_rec);
								outgoingIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_special_notification_finished);
								AppBroadcast.send(getApplicationContext(), outgoingIntent);
								breakLoops = false;
							}
						}).start();
						// play();
						break;
					case Constants.msrv_cmd_write_curr: // Write current playing song off the UI thread
						shouldAdvance = false;
						final String output2 = intent.getStringExtra(Constants.msrv_outfile);
						if (output2 == null) break;
						new Thread(new Runnable() {
							@Override
							public void run() {
								if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED) {
									JNIHandler.pause();
									JNIHandler.waitUntilReady(25);
								}
								JNIHandler.seekTo(0);
								JNIHandler.waitUntilReady(25);
								JNIHandler.pause();
								JNIHandler.waitUntilReady(25);
								if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED) {
									JNIHandler.setupOutputFile(output2);
									JNIHandler.pause();
									JNIHandler.waitForPlaybackEnd();
								}
								Intent doneIntent = new Intent();
								doneIntent.setAction(Constants.ta_rec);
								doneIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_special_notification_finished);
								AppBroadcast.send(getApplicationContext(), doneIntent);
								Intent stopUi = new Intent();
								stopUi.setAction(Constants.ta_rec);
								stopUi.putExtra(Constants.ta_cmd, Constants.ta_cmd_pause_stop);
								stopUi.putExtra(Constants.ta_pause, false);
								AppBroadcast.send(getApplicationContext(), stopUi);
							}
						}, "timidity-write-curr").start();
						break;
					case Constants.msrv_cmd_save_cfg: // store midi settings
						boolean wasPaused = JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED;
						if (JNIHandler.state != JNIHandler.PlaybackState.STATE_PAUSED) {
							JNIHandler.pause(); // Pause
							JNIHandler.waitUntilReady(50);
						}
						String output3 = intent.getStringExtra(Constants.msrv_outfile);
						int[] numbers = new int[3];
						numbers[0] = JNIHandler.tempoCount;
						numbers[1] = JNIHandler.keyOffset;
						numbers[2] = JNIHandler.maxvoice;
						String[] serializedSettings = new String[5]; // I'm sorry. I'm sorry.
						try {
							serializedSettings[0] = ObjectSerializer.serialize(JNIHandler.custInst);
							serializedSettings[1] = ObjectSerializer.serialize(JNIHandler.custVol);
							serializedSettings[2] = ObjectSerializer.serialize(JNIHandler.programs);
							serializedSettings[3] = ObjectSerializer.serialize(JNIHandler.volumes);
							serializedSettings[4] = ObjectSerializer.serialize(numbers);
						} catch (IOException e) {
							e.printStackTrace();
						}

						if (SettingsStorage.compressCfg) {
							BufferedWriter writer = null;
							try {
								GZIPOutputStream zip = new GZIPOutputStream(new FileOutputStream(new File(output3)));

								writer = new BufferedWriter(new OutputStreamWriter(zip, "US-ASCII"));

								for (String s : serializedSettings) {
									writer.append(s);
									writer.newLine();
								}
							} catch (IOException e) {
								e.printStackTrace();
							} finally {
								if (writer != null)
									try {
										writer.close();
									} catch (IOException e) {
										e.printStackTrace();
									}
							}
						} else {
							FileWriter fw;
							try {
								fw = new FileWriter(output3, false);
								for (String s : serializedSettings) {
									fw.write(s + "\n");
								}
								fw.close();
							} catch (IOException e) {
								e.printStackTrace();
							}
						}
						if (!wasPaused) {
							JNIHandler.pause();
							JNIHandler.waitUntilReady(50);
						}
						Intent outgoingIntent15 = new Intent();
						outgoingIntent15.setAction(Constants.ta_rec);
						outgoingIntent15.putExtra(Constants.ta_cmd, Constants.ta_cmd_special_notification_finished);
						AppBroadcast.send(getApplicationContext(), outgoingIntent15);
						break;
					case Constants.msrv_cmd_load_cfg: // load midi settings
						if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED) {
							JNIHandler.pause(); // Unpause
							JNIHandler.waitUntilReady(50);
						}
						String input2 = intent.getStringExtra(Constants.msrv_infile);
						ArrayList<Integer> msprograms = new ArrayList<>();
						ArrayList<Boolean> mscustInst = new ArrayList<>();
						ArrayList<Integer> msvolumes = new ArrayList<>();
						ArrayList<Boolean> mscustVol = new ArrayList<>();
						int[] newnumbers = new int[3];
						FileInputStream fstream;
						try {
							BufferedReader br;
							if (input2.endsWith(".tzf")) {
								InputStream fileStream = new FileInputStream(input2);
								InputStream gzipStream = new GZIPInputStream(fileStream);
								InputStreamReader decoder = new InputStreamReader(gzipStream, "US-ASCII");
								br = new BufferedReader(decoder);
							} else {

								fstream = new FileInputStream(input2);
								DataInputStream in = new DataInputStream(fstream);
								br = new BufferedReader(new InputStreamReader(in));
							}
							// I could check if all of these are actually ArrayLists, but eclipse still won't be happy
							mscustInst = (ArrayList<Boolean>) ObjectSerializer.deserialize(br.readLine());
							mscustVol = (ArrayList<Boolean>) ObjectSerializer.deserialize(br.readLine());
							msprograms = (ArrayList<Integer>) ObjectSerializer.deserialize(br.readLine());
							msvolumes = (ArrayList<Integer>) ObjectSerializer.deserialize(br.readLine());
							newnumbers = (int[]) ObjectSerializer.deserialize(br.readLine());
							br.close();
						} catch (IOException e) {
							e.printStackTrace();
						}
						if (mscustInst.size() != mscustVol.size() || mscustVol.size() != msprograms.size() || msprograms.size() != msvolumes.size()) {
							// wat
							break;
						}
						for (int i = 0; i < mscustInst.size(); i++) {
							if (mscustInst.get(i)) {
								JNIHandler.setChannelTimidity(i | Constants.jni_tim_holdmask, msprograms.get(i));
								JNIHandler.programs.set(i, msprograms.get(i));
							} else {

								JNIHandler.setChannelTimidity(i | Constants.jni_tim_unholdmask, msprograms.get(i));
							}
							JNIHandler.custInst.set(i, mscustInst.get(i));
							if (mscustVol.get(i)) {
								JNIHandler.setChannelVolumeTimidity(i | Constants.jni_tim_holdmask, msvolumes.get(i));
								JNIHandler.volumes.set(i, msvolumes.get(i));
							} else {
								JNIHandler.setChannelVolumeTimidity(i | Constants.jni_tim_unholdmask, msvolumes.get(i));
							}
							JNIHandler.custVol.set(i, mscustVol.get(i));
						}
						int newtb = newnumbers[0] - JNIHandler.tempoCount;
						if (newtb > 0) {
							JNIHandler.controlTimidity(Constants.jni_tim_speedup, newtb);
							JNIHandler.waitUntilReady();
						} else if (newtb < 0) {
							JNIHandler.controlTimidity(Constants.jni_tim_speeddown, -1 * newtb);
							JNIHandler.waitUntilReady();
						}
						JNIHandler.tempoCount = newnumbers[0];

						int newko = newnumbers[1] - JNIHandler.keyOffset;
						if (newko > 0) {
							JNIHandler.controlTimidity(Constants.jni_tim_keyup, newko);
							JNIHandler.waitUntilReady();
						} else if (newko < 0) {
							JNIHandler.controlTimidity(Constants.jni_tim_keydown, newko);
							JNIHandler.waitUntilReady();
						}
						JNIHandler.keyOffset = newnumbers[1];
						int newvoice = newnumbers[2] - JNIHandler.maxvoice;
						if (newvoice != 0) {
							if (newvoice > 0) {
								JNIHandler.controlTimidity(Constants.jni_tim_voiceincr, newvoice);
							} else {
								JNIHandler.controlTimidity(Constants.jni_tim_voicedecr, -1 * newvoice);
							}
							JNIHandler.waitUntilReady();
						}
						if (intent.getBooleanExtra(Constants.msrv_reset, false)) {
							JNIHandler.seekTo(0);
							JNIHandler.shouldPlayNow = true;
							JNIHandler.waitUntilReady();
						}
						break;
					case Constants.msrv_cmd_reload_libs: // Reload native libs
						if (JNIHandler.isActive()) {
							fullStop = true;
							Globals.hardStop = true;
							shouldAdvance = false;
							stop();
							JNIHandler.waitForStop();
						}
						JNIHandler.unloadLib();
						JNIHandler.state = JNIHandler.PlaybackState.STATE_UNINIT;
						JNIHandler.loadLib(Globals.getLibDir(MusicService.this) + "libtimidityplusplus.so");
						SettingsStorage.refreshCfg(MusicService.this);
						String cfgDir = SettingsStorage.normalizeDir(SettingsStorage.dataFolder) + "timidity/";
						int x = JNIHandler.init(cfgDir, "timidity.cfg", SettingsStorage.channelMode, SettingsStorage.defaultResamp,
								SettingsStorage.bufferSize, SettingsStorage.audioRate, SettingsStorage.preserveSilence, true, SettingsStorage.freeInsts, SettingsStorage.verbosity, SettingsStorage.volume);
						if (x != 0 && x != -99) {
							SettingsStorage.onlyNative = SettingsStorage.nativeMidi = true;
							Toast.makeText(MusicService.this, String.format(getResources().getString(R.string.tcfg_error), x), Toast.LENGTH_LONG).show();
							Intent outgoingIntent16 = new Intent();
							outgoingIntent16.setAction(Constants.ta_rec);
							outgoingIntent16.putExtra(Constants.ta_cmd, Constants.ta_cmd_refresh_filebrowser);
							AppBroadcast.send(getApplicationContext(), outgoingIntent16);
						}
						JNIHandler.state = JNIHandler.PlaybackState.STATE_IDLE;
						break;
				}
			}
		}
	};

	public void handleKeycode(int keycode) {
		switch (keycode) {
			case KeyEvent.KEYCODE_MEDIA_PLAY:
				if (JNIHandler.isActive()) {
					if (paused)
						pause(); // pause() toggles, so this resumes
				} else {
					play();
				}
				break;
			case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
				if (JNIHandler.isActive()) {
					pause();
				} else {
					play();
				}
				break;
			case KeyEvent.KEYCODE_MEDIA_PAUSE:
				if (JNIHandler.isActive() && !paused) {
					pause();
				}
				break;
			case KeyEvent.KEYCODE_MEDIA_NEXT:
				shouldAdvance = false;
				next();
				break;
			case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
				shouldAdvance = false;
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
	@Override
	public void onCreate() {
		super.onCreate();
		if (serviceReceiver != null) {
			IntentFilter intentFilter = new IntentFilter();
			intentFilter.addAction(Constants.msrv_rec);
			intentFilter.addAction(Intent.ACTION_HEADSET_PLUG);
			intentFilter.addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
			// Android 14 requires an explicit export flag, and this receiver
			// only ever talks to our own app (audit P2). It must stay
			// NOT_EXPORTED, so every internal broadcast is package-scoped by
			// AppBroadcast.send() - Android 14 drops unaddressable implicit
			// broadcasts before they ever reach a not-exported receiver.
			ContextCompat.registerReceiver(this, serviceReceiver, intentFilter,
					ContextCompat.RECEIVER_NOT_EXPORTED);
			// Media3 session; created below in buildMediaSession().
			if (audioSession == null) {
				buildMediaSession();
			}

		}
		Intent outgoingIntent = new Intent();
		outgoingIntent.setAction(Constants.ta_rec);
		outgoingIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_service_started);
		Log.i("MusicService", "broadcasting service_started to " + Constants.ta_rec);
		AppBroadcast.send(getApplicationContext(), outgoingIntent);
		pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
		wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TimidityAE:servicewakelock");
		wl.setReferenceCounted(false);
		if (shouldDoWidget)
			widgetIds = AppWidgetManager.getInstance(getApplication()).getAppWidgetIds(new ComponentName(getApplication(), TimidityAEWidgetProvider.class));

		// Acquire audio focus only when playback actually begins, not on app launch.
		if (wl.isHeld())
			wl.release();
		stopForeground(true);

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
						if (Intent.ACTION_MEDIA_BUTTON.equals(mediaButtonIntent.getAction())) {
							KeyEvent event = mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
							if (event != null && event.getAction() == KeyEvent.ACTION_DOWN) {
								if (event.getKeyCode() == KeyEvent.KEYCODE_HEADSETHOOK) {
									d++;
									Handler handler = new Handler();
									Runnable r = new Runnable() {
										@Override
										public void run() {
											// single click
											if (d == 1)
												handleKeycode(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
											// double click
											if (d == 2)
												handleKeycode(KeyEvent.KEYCODE_MEDIA_NEXT);
											// triple click
											if (d == 3)
												handleKeycode(KeyEvent.KEYCODE_MEDIA_PREVIOUS);
											d = 0;
										}
									};
									if (d == 1) {
										handler.postDelayed(r, 500);
									}
								} else {
									handleKeycode(event.getKeyCode());
								}
							}
						}
						return true;
					}
				})
				.build();
		}

		@Override
		public MediaSession onGetSession(MediaSession.ControllerInfo controllerInfo) {
			return audioSession;
		}

	@Override
	public void onDestroy() {
		handler.removeCallbacks(sessionTicker);
		fullStop = true;
		shouldAdvance = false;
		breakLoops = true;
		if (JNIHandler.isActive()) {
			JNIHandler.stop();
		}
		abandonAudioFocus();
		if (wl != null && wl.isHeld()) {
			wl.release();
		}
		metadataExecutor.shutdownNow();
		try {
			unregisterReceiver(serviceReceiver);
		} catch (IllegalArgumentException ignored) {}
		if (audioSession != null) {
			audioSession.release();
			audioSession = null;
		}
		if (media3Player != null) {
			media3Player.release();
			media3Player = null;
		}
		super.onDestroy();
	}

	public void toastErrorCode(final int code) {
		switch (code) {
			case -1:
				handler.post(new Runnable() {
					@Override
					public void run() {
						Toast.makeText(getApplicationContext(), getResources().getString(R.string.srv_fnf), Toast.LENGTH_SHORT).show();
					}
				});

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
	private SongInfo loadSongInfo(final String fileName) {
		java.util.concurrent.Future<SongInfo> future = metadataExecutor.submit(
				new java.util.concurrent.Callable<SongInfo>() {
			@Override
			public SongInfo call() {
				SongInfo info = new SongInfo();
				info.exists = new File(fileName).exists();
				MediaMetadataRetriever mmr = new MediaMetadataRetriever();
				try {
					String title = null;
					try {
						mmr.setDataSource(fileName);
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
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.GINGERBREAD_MR1) {
			try {
				byte[] embedded = mmr.getEmbeddedPicture();
				if (embedded != null) art = decodeScaledArt(embedded);
			} catch (Exception ignored) {
			}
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

	/** Concise subtitle for Media3 lockscreen / quick-settings card. */
	String currentSubtitle() {
		String eng = JNIHandler.isUsingFluidSynth() ? "FluidSynth" : "TiMidity++";
		int sr = JNIHandler.getRate();
		String rateLabel = (sr % 1000 == 0) ? (sr / 1000) + " kHz" : String.format(java.util.Locale.US, "%.1f kHz", sr / 1000.0);
		if (playList != null && playList.size() > 1 && currSongNumber >= 0) {
			return eng + " · " + rateLabel + " · " + (currSongNumber + 1) + "/" + playList.size();
		}
		return eng + " · " + rateLabel;
	}

	void syncSessionPosition() {
		sessionPushWall = SystemClock.elapsedRealtime();
		sessionPushPos = enginePositionMs();
	}

	/** Idempotent resume-from-pause or start-from-idle for Media3 & transport buttons. */
	public void resumeOrPlay() {
		if (JNIHandler.isActive()) {
			if (paused || JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED) {
				requestAudioFocus();
				paused = false;
				if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED) {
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
		if (JNIHandler.isActive() && (!paused || JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING)) {
			paused = true;
			if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING) {
				JNIHandler.pause();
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

	public void play() {
		if (playList != null && currSongNumber >= 0) {
			shouldAdvance = false;
			breakLoops = true;
			fullStop = false;
			JNIHandler.waitForStable();
			stop();
			breakLoops = false;
			Globals.shouldRestore = true;
			JNIHandler.waitForStop();

			if (!breakLoops) {
				final int songIndex;
				if (shuffleMode == 1) {
					songIndex = realSongNumber = shuffledIndices.get(currSongNumber);
				} else {
					songIndex = realSongNumber = currSongNumber;
				}

				final String fileName = playList.get(songIndex);
			// Title, artwork and the existence check are disk I/O. The worker
			// does them and this thread only waits for the result, so neither
			// the retriever nor a stat runs on the UI thread.
			SongInfo info = loadSongInfo(fileName);
			currTitle = info.title;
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
			requestAudioFocus();
			final long myGen = playGeneration.incrementAndGet();
			final int x = JNIHandler.play(fileName, info.exists);
				if (x != 0) {
					toastErrorCode(x);

					JNIHandler.state = JNIHandler.PlaybackState.STATE_IDLE;
					JNIHandler.mediaBackendFormat = JNIHandler.MediaFormat.FMT_MEDIAPLAYER;
					shouldAdvance = false;
					stop();
				} else {
					updateNotification(currTitle, paused);
					new Thread(new Runnable() {
						public void run() {
							// Wait for timidity to actually start playing
							while (!breakLoops && (JNIHandler.state == JNIHandler.PlaybackState.STATE_LOADING && shouldAdvance)) {
								/*if (!JNIHandler.isBlocking)
									breakLoops = true;*/
								try {
									Thread.sleep(10);
								} catch (InterruptedException ignored) {}
							}
							if (!breakLoops) {
								// The engine is now really playing: flip the MediaSession from
								// NONE to PLAYING for the lockscreen / quick settings card.
								updateMediaSession(currTitle, paused);
								final Intent guiIntent = new Intent();
								guiIntent.setAction(Constants.ta_rec);
								guiIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_gui_play);
								guiIntent.putExtra(Constants.ta_startt, JNIHandler.maxTime);
								guiIntent.putExtra(Constants.ta_songttl, currTitle);
								guiIntent.putExtra(Constants.ta_filename, fileName);
								guiIntent.putExtra(Constants.ta_highlight, currSongNumber);
								AppBroadcast.send(getApplicationContext(), guiIntent);
							}
							if (new File(fileName + ".def.tcf").exists() || new File(fileName + ".def.tzf").exists()) {
								String suffix;
								if (new File(fileName + ".def.tcf").exists() && new File(fileName + ".def.tzf").exists()) {
									suffix = (SettingsStorage.compressCfg ? ".def.tzf" : ".def.tcf");
								} else if (new File(fileName + ".def.tcf").exists()) {
									suffix = ".def.tcf";
								} else {
									suffix = ".def.tzf";
								}
								JNIHandler.shouldPlayNow = false;
								JNIHandler.currTime = 0;
								while (JNIHandler.isActive() && !breakLoops && shouldAdvance && !JNIHandler.dataWritten) {
									try {
										Thread.sleep(25);
									} catch (InterruptedException e) {
										e.printStackTrace();
									}
								}
								final Intent cfgLoadIntent = new Intent(); // silly, but should be done async. I think.
								cfgLoadIntent.setAction(Constants.msrv_rec);
								cfgLoadIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_load_cfg);
								cfgLoadIntent.putExtra(Constants.msrv_infile, fileName + suffix);
								cfgLoadIntent.putExtra(Constants.msrv_reset, true);
								AppBroadcast.send(getApplicationContext(), cfgLoadIntent);
							}
							// Wait for the song to *finish*, not for the 20 s stop grace.
							JNIHandler.waitForPlaybackEnd();
							if(JNIHandler.state == JNIHandler.PlaybackState.STATE_ERROR)
							{
								shouldAdvance = false;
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
								final Intent stopIntent = new Intent();
								stopIntent.setAction(Constants.ta_rec);
								stopIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_pause_stop);
								stopIntent.putExtra(Constants.ta_pause, false);
								stopIntent.putExtra(Constants.ta_en_play, true);
								AppBroadcast.send(getApplicationContext(), stopIntent);
							}
							if (myGen == playGeneration.get() && shouldAdvance && !breakLoops) {
								shouldAdvance = false;
								if (playList.size() > 1 && (((currSongNumber + 1 < playList.size() && loopMode == 0)) || loopMode == 1)) {
									final Intent nextIntent = new Intent();
									nextIntent.setAction(Constants.msrv_rec);
									nextIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_next);
									AppBroadcast.send(getApplicationContext(), nextIntent);
								} else if (loopMode == 2) {
									final Intent playIntent = new Intent();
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
									handler.post(new Runnable() {
										@Override
										public void run() {
											updateNotification(currTitle, true);
										}
									});
									final Intent stopIntent = new Intent();
									stopIntent.setAction(Constants.ta_rec);
									stopIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_pause_stop);
									stopIntent.putExtra(Constants.ta_pause, false);
									stopIntent.putExtra(Constants.ta_en_play, true);
									AppBroadcast.send(getApplicationContext(), stopIntent);
								}
							}
						}
					}).start();
				}
			}
		}
	}

	public void pause() {
		if (playList != null && currSongNumber >= 0 && JNIHandler.isActive()) {
			if (paused || JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED) {
				resumeOrPlay();
			} else {
				pauseIfPlaying();
			}
		}
	}

	public void next() {
		breakLoops = true;
		if (playList != null && currSongNumber >= 0) {

			if (playList.size() > 1) {
				if (shuffleMode == 2) {
					int tmpNum = currSongNumber;
					while (tmpNum == currSongNumber) {
						tmpNum = random.nextInt(playList.size());
						try {
							Thread.sleep(10); // Don't hog CPU. Please.
						} catch (InterruptedException e) {
							e.printStackTrace();
						}
					}
					currSongNumber = tmpNum;
				} else {
					if (++currSongNumber >= playList.size()) {
						currSongNumber = 0;
					}
				}
			}
			play();
		}
	}

	public void previous() {
		breakLoops = true;
		if (playList != null && currSongNumber >= 0) {
			currSongNumber -= 1;
			if (currSongNumber < 0) {
				currSongNumber = playList.size() - 1;
			}
			play();
		}
	}

	public void stop() {
		if (JNIHandler.isActive()) {
			breakLoops = true;
			Intent stopIntent = new Intent();
			stopIntent.setAction(Constants.ta_rec);
			stopIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_pause_stop);
			stopIntent.putExtra(Constants.ta_pause, false);
			AppBroadcast.send(getApplicationContext(), stopIntent);

			Globals.shouldRestore = false;
			JNIHandler.stop();
			if (fullStop) {
				abandonAudioFocus();
				Globals.shouldRestore = false;
				if (wl.isHeld())
					wl.release();
				foreground = false;
				fullStop = false;
				// Fix the widget
				if (shouldDoWidget) {
					stopIntent = new Intent(this, TimidityAEWidgetProvider.class);
					stopIntent.setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE);
					// stopIntent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
					stopIntent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, widgetIds);
					stopIntent.putExtra("com.xperia64.timidityae.timidityaewidgetprovider.paused", true);
					stopIntent.putExtra("com.xperia64.timidityae.timidityaewidgetprovider.title", "");
					stopIntent.putExtra("com.xperia64.timidityae.timidityaewidgetprovider.onlyart", false);
					stopIntent.putExtra("com.xperia64.timidityae.timidityaewidgetprovider.death", true);
					AppBroadcast.send(getApplicationContext(), stopIntent);
				} else {
					SettingsStorage.nukedWidgets = true;
				}
				stopForeground(true);
				// stopSelf();
			}
		}
	}

	/**
	 * Pushes the current engine state into the Media3 session. TimidityPlayer
	 * derives title, duration, position and play state from JNIHandler, so the
	 * session only has to be told to re-read it.
	 */
	private void updateMediaSession(String title, boolean paused) {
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

	private long enginePositionMs() {
		long pos = JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER
				? JNIHandler.currTime : JNIHandler.currTime * 1000L;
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
			long extrapolated = sessionPushPos + (SystemClock.elapsedRealtime() - sessionPushWall);
			long actual = enginePositionMs();
			if (Math.abs(extrapolated - actual) > 2000) {
				media3Player.refresh();
				sessionPushWall = SystemClock.elapsedRealtime();
				sessionPushPos = actual;
			}
			handler.postDelayed(this, 1000);
		}
	};

	public void updateNotification(String title, boolean paused) {
		// System.out.println("Updating notification");
		updateMediaSession(title, paused);
		postNotification(title, paused, false);
	}

	/**
	 * Builds and posts the media notification. Media3 calls this through
	 * onUpdateNotification() as well; it never re-invalidates the session,
	 * which would loop.
	 */
	private void postNotification(String title, boolean paused, boolean forceForeground) {
		if (title == null)
			title = currTitle == null ? "" : currTitle;

		remoteViews = new RemoteViews(getPackageName(), R.layout.music_notification);
		remoteViews.setTextViewText(R.id.titley, title);
		remoteViews.setImageViewResource(R.id.notPause, (paused) ? R.drawable.ic_media_play : R.drawable.ic_media_pause);
		// Previous
		final Intent prevIntent = new Intent();
		// newIntent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
		prevIntent.setPackage(getPackageName());
		prevIntent.setAction(Constants.msrv_rec);
		prevIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_prev);
		int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
		PendingIntent pendingNotificationIntent = PendingIntent.getBroadcast(this, 1, prevIntent, piFlags);
		remoteViews.setOnClickPendingIntent(R.id.notPrev, pendingNotificationIntent);
		// Play/Pause
		final Intent playPauseIntent = new Intent();
		// newIntent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
		playPauseIntent.setPackage(getPackageName());
		playPauseIntent.setAction(Constants.msrv_rec);
		playPauseIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_play_or_pause);
		pendingNotificationIntent = PendingIntent.getBroadcast(this, 2, playPauseIntent, piFlags);
		remoteViews.setOnClickPendingIntent(R.id.notPause, pendingNotificationIntent);
		// Next
		final Intent nextIntent = new Intent();
		// newIntent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
		nextIntent.setPackage(getPackageName());
		nextIntent.setAction(Constants.msrv_rec);
		nextIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_next);
		pendingNotificationIntent = PendingIntent.getBroadcast(this, 3, nextIntent, piFlags);
		remoteViews.setOnClickPendingIntent(R.id.notNext, pendingNotificationIntent);
		// Stop
		final Intent stopIntent = new Intent();
		// newIntent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
		stopIntent.setPackage(getPackageName());
		stopIntent.setAction(Constants.msrv_rec);
		stopIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_stop);
		pendingNotificationIntent = PendingIntent.getBroadcast(this, 4, stopIntent, piFlags);
		remoteViews.setOnClickPendingIntent(R.id.notStop, pendingNotificationIntent);
		final Intent emptyIntent = new Intent(this, TimidityActivity.class);
		// emptyIntent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);

		NotificationManager mNotificationManager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
		String NOTIFICATION_CHANNEL_ID = "timidity_playing_channel";
		NotificationCompat.Builder mBuilder;
		PendingIntent pendingIntent = PendingIntent.getActivity(this, 5, emptyIntent, piFlags);
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			NotificationChannel notificationChannel = new NotificationChannel(NOTIFICATION_CHANNEL_ID, "Timidity AE", NotificationManager.IMPORTANCE_LOW);

			// Configure the notification channel.
			notificationChannel.setDescription("Timidity AE Playback Controls");
			notificationChannel.enableVibration(false);
			notificationChannel.enableLights(false);
			mNotificationManager.createNotificationChannel(notificationChannel);
			mBuilder = new NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID).setSmallIcon(R.drawable.ic_lol);

		} else {
			mBuilder = new NotificationCompat.Builder(this);
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
				mBuilder.setSmallIcon(R.drawable.ic_lol);
			} else {
				mBuilder.setSmallIcon(R.drawable.ic_launcher);
			}
		}

		String sub = currentSubtitle();
		mBuilder = mBuilder.setContentTitle(title)
				.setContentText(sub != null ? sub : getString(R.string.app_name))
				.setContentIntent(pendingIntent)
				.setOnlyAlertOnce(true)
				.setOngoing(!paused)
				.setVisibility(NotificationCompat.VISIBILITY_PUBLIC);
		if (Globals.currArt != null && !Globals.currArt.isRecycled()) {
			mBuilder.setLargeIcon(Globals.currArt);
		}

		// Pure MediaStyle on Android O+ renders cleanly in both Light and Dark
		// themes (mixing setContent(remoteViews) caused black text on dark shade).
		if (audioSession != null) {
			mBuilder.addAction(new NotificationCompat.Action(R.drawable.ic_media_previous,
					getString(R.string.notif_prev), PendingIntent.getBroadcast(this, 1, prevIntent, piFlags)));
			mBuilder.addAction(new NotificationCompat.Action(paused ? R.drawable.ic_media_play : R.drawable.ic_media_pause,
					getString(R.string.notif_play_pause), PendingIntent.getBroadcast(this, 2, playPauseIntent, piFlags)));
			mBuilder.addAction(new NotificationCompat.Action(R.drawable.ic_media_next,
					getString(R.string.notif_next), PendingIntent.getBroadcast(this, 3, nextIntent, piFlags)));
			mBuilder.setStyle(new MediaStyleNotificationHelper.MediaStyle(audioSession)
					.setShowActionsInCompactView(0, 1, 2));
		} else {
			mBuilder.setContent(remoteViews);
		}

		mainNotification = mBuilder.build();
		mainNotification.flags |= Notification.FLAG_ONLY_ALERT_ONCE;
		if (!paused) {
			mainNotification.flags |= Notification.FLAG_ONGOING_EVENT;
		}
		if (!foreground || forceForeground) {
			foreground = true;
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
				ServiceCompat.startForeground(this, Globals.NOTIFICATION_ID, mainNotification,
						ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
			} else {
				startForeground(Globals.NOTIFICATION_ID, mainNotification);
			}
		} else {
			try {
				mNotificationManager.notify(Globals.NOTIFICATION_ID, mainNotification);
			} catch (SecurityException e) {
				Log.w("TIMIDITY", "Cannot post the media notification", e);
			}
		}
		if (!paused && JNIHandler.isActive()) {
			if (wl != null && !wl.isHeld()) wl.acquire(PLAYBACK_WAKE_LOCK_MS);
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
	}


	@Override
	public void onUpdateNotification(MediaSession session, boolean startInForegroundRequired) {
		// Media3 asks for the media notification after state changes; our own
		// RemoteViews layout stays the source of truth.

		if (currTitle == null && playList == null)
			return;
		postNotification(currTitle, paused, startInForegroundRequired);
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
