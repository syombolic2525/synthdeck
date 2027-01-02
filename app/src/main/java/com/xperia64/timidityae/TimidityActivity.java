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
import android.Manifest;
import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.DialogInterface.OnClickListener;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.UriPermission;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.OpenableColumns;
import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentPagerAdapter;
import androidx.core.content.ContextCompat;
import androidx.viewpager.widget.ViewPager;
import com.google.android.material.tabs.TabLayout;
import androidx.viewpager.widget.ViewPager.OnPageChangeListener;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.OnApplyWindowInsetsListener;
import androidx.core.graphics.Insets;
import androidx.appcompat.app.AppCompatActivity;
import androidx.media3.common.util.UnstableApi;
import android.text.SpannableString;
import android.text.method.LinkMovementMethod;
import android.text.util.Linkify;
import android.util.Log;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import com.xperia64.timidityae.gui.dialogs.FileBrowserDialog;
import com.xperia64.timidityae.gui.dialogs.SoxEffectsDialog;
import com.xperia64.timidityae.gui.fragments.FileBrowserFragment;
import com.xperia64.timidityae.gui.fragments.PlayerFragment;
import com.xperia64.timidityae.gui.fragments.PlaylistFragment;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.ConfigSaver;
import com.xperia64.timidityae.util.DocumentFileUtils;
import com.xperia64.timidityae.util.FileComparator;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.SettingsStorage;
import com.xperia64.timidityae.util.ThemeController;
import com.xperia64.timidityae.util.WavSaver;
import com.xperia64.timidityae.gui.dialogs.BatchExportDialog;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@UnstableApi
public class TimidityActivity extends AppCompatActivity implements FileBrowserFragment.ActionFileBackListener, PlaylistFragment.ActionPlaylistBackListener, FileBrowserDialog.FileBrowserDialogListener {
	private MenuItem menuButtonR;
	private MenuItem menuButtonL;
	private FileBrowserFragment fileFrag;
	private PlayerFragment playFrag;
	private PlaylistFragment plistFrag;
	ViewPager viewPager;
	boolean needFileBack = false;
	boolean needPlaylistBack = false;
	boolean fromPlaylist = false;
	boolean needService = true;
	public String currSongName;
	boolean needInit = false;

	boolean serviceStarted = false;

	String fileFragDir = null;
	int oldTheme;
	boolean oldDynColor;
	boolean oldAmoled;
	float oldFontScale = 1.0f;

	@Override
	protected void attachBaseContext(Context newBase) {
		super.attachBaseContext(SettingsStorage.wrapFontScaleContext(newBase));
	}
	boolean oldPlist;
	boolean oldShowHidden;
	boolean oldShowVideos;
	boolean oldNativeMedia;
	boolean oldOnlyNative;
	boolean fromOnCreate = false;
	boolean fixResume = false;
	ArrayList<String> queuedPlist = null;
	int queuedPosition = -1;
	static final int MAX_PENDING_SERVICE_COMMANDS = 32;
	private final ArrayList<Intent> pendingServiceCommands = new ArrayList<>();

	static boolean isCoalescableCommand(int cmd) {
		return cmd == Constants.msrv_cmd_play
				|| cmd == Constants.msrv_cmd_pause
				|| cmd == Constants.msrv_cmd_play_or_pause
				|| cmd == Constants.msrv_cmd_seek
				|| cmd == Constants.msrv_cmd_loop_mode
				|| cmd == Constants.msrv_cmd_shuf_mode;
	}

	static <T> void enqueueCapped(java.util.List<T> queue, int maxEntries, T item,
			java.util.function.Predicate<T> shouldCoalesce) {
		if (queue == null || item == null) return;
		if (shouldCoalesce != null) {
			for (int i = queue.size() - 1; i >= 0; i--) {
				if (shouldCoalesce.test(queue.get(i))) {
					queue.remove(i);
				}
			}
		}
		while (queue.size() >= maxEntries) {
			queue.remove(0);
		}
		queue.add(item);
	}

	static void enqueuePendingCommand(ArrayList<Intent> queue, Intent incoming) {
		if (queue == null || incoming == null) return;
		Intent copy = new Intent(incoming);
		int cmd = copy.getIntExtra(Constants.msrv_cmd, Constants.msrv_cmd_error);
		enqueueCapped(queue, MAX_PENDING_SERVICE_COMMANDS, copy,
				isCoalescableCommand(cmd)
						? existing -> existing != null && existing.getIntExtra(Constants.msrv_cmd, Constants.msrv_cmd_error) == cmd
						: null);
	}
	/** VIEW intents that arrive before the engine has finished init. */
	private Intent pendingIntentData;
	private boolean engineReady = false;
	private boolean pendingOnboardingGuide = false;
	/** True on tablets: the file browser is a pane, not a pager page. */
	private boolean twoPane = false;
	private boolean stageExpanded;
	// Studio App Shell chrome
	private com.google.android.material.appbar.MaterialToolbar mainToolbar;
	private View mainToolbarDivider;
	private int topSystemInset = 0;
	private com.google.android.material.navigation.NavigationBarView bottomNav;
	private View miniPlayer;
	private android.widget.ImageView miniArt;
	private TextView miniTitle;
	private TextView miniSubtitle;
	private android.widget.ImageButton miniPrev;
	private android.widget.ImageButton miniPlayPause;
	private android.widget.ImageButton miniNext;
	private android.widget.ProgressBar miniProgress;
	private String lastKnownTitle;
	private boolean lastKnownPlaying;
	private androidx.appcompat.app.AlertDialog soxDialog;
	private androidx.appcompat.app.AlertDialog unsavedMixDialog;
	private final android.os.Handler unsavedMixCountdownHandler = new android.os.Handler(android.os.Looper.getMainLooper());
	private Runnable unsavedMixCountdownTick;
	private long activeEofPromptGeneration = -1L;
	private static volatile boolean activityForeground = false;
	private boolean syncingBottomNav;

	public static boolean isActivityForeground() {
		return activityForeground;
	}

	public interface SpecialAction {
		AlertDialog getAlertDialog();

		void setLocalFinished(boolean finished);
	}

	SpecialAction special;
	private BroadcastReceiver activityReceiver = new BroadcastReceiver() {

		@Override
		public void onReceive(Context context, Intent intent) {
			int cmd = intent.getIntExtra(Constants.ta_cmd, Constants.ta_cmd_error); // -V
			switch (cmd) {
				case Constants.ta_cmd_gui_play:
					dismissUnsavedMixDialog();
					currSongName = intent.getStringExtra(Constants.ta_filename);
					Globals.highlightMe = intent.getIntExtra(Constants.ta_highlight, -1);
					refreshPlayerMenuButtons();
					if (playFrag != null) {
						playFrag.play(intent.getIntExtra(Constants.ta_startt, 0), intent.getStringExtra(Constants.ta_songttl));
					}
					updateMiniPlayer(intent.getStringExtra(Constants.ta_songttl), JNIHandler.isActive() && JNIHandler.state != JNIHandler.PlaybackState.STATE_PAUSED);
					if (plistFrag != null) plistFrag.refreshPlayback();
					if (fileFrag != null) fileFrag.refreshPlaybackHighlight();
					break;
				case Constants.ta_cmd_refresh_filebrowser:
					if (fileFrag != null) {
						fileFrag.refresh();
					}
					break;
				case Constants.ta_cmd_load_filebrowser:
					try {
						if (fileFrag != null) {
							fileFrag.getDir(intent.getStringExtra(Constants.ta_currpath));
						}
					} catch (IllegalStateException ignored) {}
					break;
				case Constants.ta_cmd_gui_play_full:
					dismissUnsavedMixDialog();
					currSongName = intent.getStringExtra(Constants.ta_filename);
					Globals.highlightMe = intent.getIntExtra(Constants.ta_highlight, -1);
					if (plistFrag != null) plistFrag.refreshPlayback();
					refreshPlayerMenuButtons();
					if (playFrag != null) {
						playFrag.play(intent.getIntExtra(Constants.ta_startt, 0), intent.getStringExtra(Constants.ta_songttl), intent.getIntExtra(Constants.ta_shufmode, 0), intent.getIntExtra(Constants.ta_loopmode, 1));
					}
					updateMiniPlayer(intent.getStringExtra(Constants.ta_songttl), JNIHandler.isActive() && JNIHandler.state != JNIHandler.PlaybackState.STATE_PAUSED);
					break;
				case Constants.ta_cmd_copy_plist:
					if (plistFrag != null) {
						long tok = intent.getLongExtra(Constants.ta_plist_token, 0L);
						ArrayList<String> received = (tok != 0L) ? Globals.takePlaylistTransfer(tok) : Globals.tmpplist;
						if (received == null) received = Globals.tmpplist;
						Globals.tmpplist = null;
						Globals.highlightMe = intent.getIntExtra(Constants.ta_highlight, -1);
						plistFrag.updateQueue(received);
					}
					break;
				case Constants.ta_cmd_pause_stop:
					if (plistFrag != null) plistFrag.showPlayback(intent.getBooleanExtra(Constants.ta_pause, false),
							intent.getBooleanExtra(Constants.ta_pausea, false));
					boolean isHardStop = intent.getBooleanExtra(Constants.ta_hard_stop, false) || Globals.hardStop;
					if (!intent.getBooleanExtra(Constants.ta_pause, false) && isHardStop) {
						Globals.hardStop = false;
						refreshPlayerMenuButtons();
						if (playFrag != null) playFrag.onPlaybackStopped();
						TimidityActivity.this.runOnUiThread(new Runnable() {
							public void run() {
								if (playFrag != null && playFrag.midiInfoDialog != null && playFrag.midiInfoDialog.isShowing()) {
									try { playFrag.midiInfoDialog.dismiss(); } catch (Exception ignored) {}
									playFrag.midiInfoDialog = null;
								}
								if (special != null && !(special instanceof WavSaver) && special.getAlertDialog() != null) {
									AlertDialog alerty = special.getAlertDialog();
									if (alerty.isShowing()) {
										try { alerty.dismiss(); } catch (Exception ignored) {}
									}
								}
							}
						});
					}
					if (playFrag != null) {
						if (intent.getBooleanExtra(Constants.ta_en_play, false)) {
							playFrag.canEnablePlay = true;
						}
						playFrag.pauseStop(intent.getBooleanExtra(Constants.ta_pause, false), intent.getBooleanExtra(Constants.ta_pausea, false));
					}
					break;
				case Constants.ta_cmd_update_art: // notify art
					// currSongName =
					// intent.getStringExtra(ServiceStrings.ta_filename));
					if (playFrag != null)
						playFrag.setArt();
					updateMiniPlayerArt();
					break;
				// case ServiceStrings.ta_cmd_unused_7:
				// fileFrag.localfinished=true;
				// break;
				case Constants.ta_cmd_special_notification_finished:
					if (special instanceof WavSaver) {
						((WavSaver) special).finishDocument(intent.getStringExtra(Constants.msrv_outuri), intent.getBooleanExtra("exportError", false));
					} else if (special instanceof ConfigSaver) {
						((ConfigSaver) special).setSaveError(intent.getBooleanExtra(Constants.ta_save_error, false));
						special.setLocalFinished(true);
					} else if (special != null) {
						special.setLocalFinished(true);
					}
					break;
				case Constants.ta_cmd_service_started:
					serviceStarted = true;
					if (queuedPosition > -1) {
						selectedSong(queuedPlist, queuedPosition, true, false, true);
						queuedPlist = null;
						queuedPosition = -1;
					}
					if (fixResume) {
						fixResume = false;
						if (playFrag != null) {
							loop(playFrag.loopMode);
							shuffle(playFrag.shuffleMode);
						}
					}
					if (!pendingServiceCommands.isEmpty()) {
						ArrayList<Intent> toFlush = new ArrayList<>(pendingServiceCommands);
						pendingServiceCommands.clear();
						for (Intent pending : toFlush) {
							AppBroadcast.send(TimidityActivity.this, pending);
						}
					}
					break;
				case Constants.ta_cmd_soundfont_changed:
					if (playFrag != null) playFrag.updateTelemetryChips();
					updateMiniPlayer(lastKnownTitle, lastKnownPlaying);
					break;
				case Constants.ta_cmd_mixer_state_changed:
					if (playFrag != null) playFrag.refreshMixerSummary();
					break;
				case Constants.ta_cmd_seek_synced:
					if (playFrag != null) playFrag.onTransportRewind();
					break;
				case Constants.ta_cmd_sox_dialog:
					if (!isFinishing() && !isDestroyed()) {
						if (soxDialog != null && soxDialog.isShowing()) {
							try { soxDialog.dismiss(); } catch (Exception ignored) {}
						}
						soxDialog = new SoxEffectsDialog().create(TimidityActivity.this, getLayoutInflater(), () -> soxDialog = null);
					}
					break;
				case Constants.ta_cmd_confirm_unsaved_eof: {
					long gen = intent.getLongExtra("songGeneration", -1L);
					String songPath = intent.getStringExtra(Constants.ta_filename);
					String songTitle = intent.getStringExtra(Constants.ta_songttl);
					com.xperia64.timidityae.util.UnsavedMixPromptPolicy.EofAction eofAction =
							com.xperia64.timidityae.util.UnsavedMixPromptPolicy.EofAction.fromOrdinal(
									intent.getIntExtra(Constants.ta_eof_action, -1));
					int overrideCount = intent.getIntExtra(Constants.ta_override_count,
							com.xperia64.timidityae.util.SongMixPresetStore.countCurrentRuntimeOverrides());
					if (!activityForeground || isFinishing() || isDestroyed()) {
						sendEofConfirmResult(gen, true);
					} else {
						showUnsavedMixEofDialog(gen, songPath, songTitle, eofAction, Math.max(1, overrideCount));
					}
					break;
				}
			}
		}
	};

	@Override
	protected void onPause() {
		activityForeground = false;
		if (activeEofPromptGeneration >= 0L) {
			long pendingGen = activeEofPromptGeneration;
			boolean changingConfig = isChangingConfigurations();
			dismissUnsavedMixDialog();
			sendEofConfirmResult(pendingGen, !changingConfig);
		}
		super.onPause();
	}

	@Override
	protected void onResume() {
		activityForeground = true;
		if(!fromOnCreate) {
			// TODO Does this die too?
			registerActivityReceiver();
			if (!MusicService.isRunning()) {
				ensureMusicServiceRunning();
			}
		}
		fromOnCreate = false;
		super.onResume();
	}

	@Override
	protected void onNewIntent(Intent intent) {
		super.onNewIntent(intent); setIntent(intent);
		if (!engineReady) {
			pendingIntentData = intent;
			return;
		}
		handleIntentData(intent);
	}

	final int PERMISSION_REQUEST = 177;
	final int PERMISSION_REQUEST_NOTIFICATIONS = 178;
	/** Live batch export, if the user opened one; result routing goes through it. */
	private BatchExportDialog batchExport;

	/**
	 * Android 11+ has no usable "read the whole SD card" permission: the app
	 * works from its own folders plus SAF bookmarks, so startup must never
	 * block on a storage grant (audit P1). The only runtime permission left is
	 * the optional notification one, which is asked for once and ignored when
	 * the user says no.
	 */
	public void requestPermissions() {
		Globals.phoneState = false; // call handling is done with audio focus now
		if (Build.VERSION.SDK_INT >= 33
				&& ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
				!= PackageManager.PERMISSION_GRANTED) {
			try {
				ActivityCompat.requestPermissions(this,
						new String[]{Manifest.permission.POST_NOTIFICATIONS},
						PERMISSION_REQUEST_NOTIFICATIONS);
			} catch (Exception e) {
				Log.w("Timidity", "Notification permission request failed", e);
			}
		}
		yetAnotherInit();
	}

	public void yetAnotherInit() {
		// Capture first-run state before initialize() flips sett_first_run to false.
		final boolean wasFirstRun = SettingsStorage.firstRun;
		if (wasFirstRun) {
			pendingOnboardingGuide = true;
		}
		// First-run setup creates the data folders and rewrites a few
		// preferences: disk writes. Run it on a worker, then continue on main.
		new Thread(new Runnable() {
			@Override
			public void run() {
				final boolean need = SettingsStorage.initialize(TimidityActivity.this);
				runOnUiThread(new Runnable() {
					@Override
					public void run() {
						if (isFinishing() || isDestroyed()) return;
						needInit = need;
						readyForInit();
						if (fileFrag != null) {
							fileFrag.refresh();
						}
					}
				});
			}
		}, "settings-init").start();
	}

	@Override
	public void onRequestPermissionsResult(int requestCode, @NonNull String permissions[], @NonNull int[] grantResults) {
		super.onRequestPermissionsResult(requestCode, permissions, grantResults);
		switch (requestCode) {
			case PERMISSION_REQUEST: {
				// Legacy path (nothing requests it any more). Never block startup.
				yetAnotherInit();
			}
			break;
			case PERMISSION_REQUEST_NOTIFICATIONS: {
				// Playback keeps working without notifications; the foreground
				// service simply runs without a visible control card.
			}
			break;
		}
	}

	@SuppressLint({"InlinedApi", "PrivateResource"})
	@Override
	protected void onCreate(Bundle savedInstanceState) {
		if (savedInstanceState != null) {
			exportSong = savedInstanceState.getString("exportSong");
			exportCurrent = savedInstanceState.getBoolean("exportCurrent");
			exportSoloMask = savedInstanceState.getLong("exportSoloMask", 0L);
			exportMuteMask = savedInstanceState.getLong("exportMuteMask", 0L);
		}
		if (savedInstanceState == null) {
			SettingsStorage.reloadSettings(this, getAssets());
		} else {
			// For some reason when I kill the activity and restart it,
			// justtheme is true, but Globals.theme = 0
			if (!savedInstanceState.getBoolean("justtheme", false) || SettingsStorage.theme == 0) {
				SettingsStorage.reloadSettings(this, getAssets());
			}
		}
		Bundle extras = getIntent().getExtras(); if (extras != null) { needService = extras.getBoolean("needservice", needService) || !MusicService.isRunning(); }
		if (extras != null) {
			if (!extras.getBoolean("justtheme", false) || SettingsStorage.theme == 0) {
				SettingsStorage.reloadSettings(this, getAssets());
			}
		}
		// The TiMidity++ engine and the JNI bridge now live in a single
		// library, so the old absolute-path dlopen() (which failed whenever
		// extractNativeLibs=false moved the .so into the APK) is gone.
		try {
			// Prewarm already loaded it off the main thread; loading again still
			// re-resolves the .so path, which is a disk stat.
			if (!TimidityApplication.timidityLoaded) System.loadLibrary("timidityplusplus");
			Globals.libLoaded = true;
		} catch (UnsatisfiedLinkError e) {
			Log.e("Bad:", "Cannot load timidityplusplus", e);
			SettingsStorage.nativeMidi = SettingsStorage.onlyNative = true;
		}

		try {
			if (!TimidityApplication.soxLoaded) System.loadLibrary("soxhelper");
		} catch (UnsatisfiedLinkError e) {
			Log.e("Bad:", "Cannot load soxhelper");
			SettingsStorage.nativeMedia = true;
		}

		oldTheme = SettingsStorage.theme;
		oldDynColor = ThemeController.isDynamicColor(this);
		oldAmoled = ThemeController.isAmoled(this);
		oldFontScale = SettingsStorage.getAppFontScale(this);
		oldPlist = SettingsStorage.enableDragNDrop;
		oldShowHidden = SettingsStorage.showHiddenFiles;
		oldShowVideos = SettingsStorage.showVideos;
		oldNativeMedia = SettingsStorage.nativeMedia;
		oldOnlyNative = SettingsStorage.onlyNative;
		// The manifest theme is the Material 3 DayNight theme; the preference
		// only selects which side of it the whole process uses. AMOLED is an
		// overlay, so it is merged here, before the first view is inflated.
		ThemeController.applyActivityTheme(this);
		fromOnCreate = true;
		super.onCreate(savedInstanceState);
		batchExport = new androidx.lifecycle.ViewModelProvider(this).get(BatchExportDialog.class);
		batchExport.attach(this);
		boolean resetPlayerPage = false;
		if (savedInstanceState == null) {
			Log.i("Timidity", "Initializing");
			requestPermissions();
		} else {
			Log.i("Timidity", "Resuming...");
			currSongName = savedInstanceState.getString("currSongName");
			fromPlaylist = savedInstanceState.getBoolean("fromPlaylist", false);
			needService = !MusicService.isRunning();
			Fragment tmp = getSupportFragmentManager().getFragment(savedInstanceState, "playfrag");
			if (tmp != null)
				playFrag = (PlayerFragment) tmp;

			tmp = getSupportFragmentManager().getFragment(savedInstanceState, "plfrag");
			if (tmp != null)
				plistFrag = (PlaylistFragment) tmp;

			tmp = getSupportFragmentManager().getFragment(savedInstanceState, "fffrag");
			if (tmp != null)
				fileFrag = (FileBrowserFragment) tmp;
			if (needService || JNIHandler.state == JNIHandler.PlaybackState.STATE_UNINIT) {
				SettingsStorage.reloadSettings(this, getAssets());
				initCallback();
				resetPlayerPage = true;
				pendingResetPlayerPage = true;
			} else {
				engineReady = true;
			}
			/*
			 * if(!savedInstanceState.getBoolean("justtheme", false)) {
			 * Globals.reloadSettings(this, getAssets()); }
			 */

		}
		/*
		 * IntentFilter filter = new IntentFilter();
		 * filter.addAction("com.xperia64.timidityae20.ACTION_STOP");
		 * filter.addAction("com.xperia64.timidityae20.ACTION_PAUSE");
		 * filter.addAction("com.xperia64.timidityae20.ACTION_NEXT");
		 * filter.addAction("com.xperia64.timidityae20.ACTION_PREV");
		 */
		// registerReceiver(receiver, filter);

		WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
		setContentView(R.layout.main);
		twoPane = findViewById(R.id.browse_pane) != null;

		mainToolbar = findViewById(R.id.main_toolbar);
		mainToolbarDivider = findViewById(R.id.main_toolbar_divider);
		if (mainToolbar != null) {
			setSupportActionBar(mainToolbar);
			updateEngineToolbarSubtitle();
		}
		bottomNav = findViewById(R.id.bottom_nav);
		miniPlayer = findViewById(R.id.mini_player);
		miniArt = findViewById(R.id.mini_art);
		miniTitle = findViewById(R.id.mini_title);
		miniSubtitle = findViewById(R.id.mini_subtitle);
		miniPrev = findViewById(R.id.mini_prev);
		miniPlayPause = findViewById(R.id.mini_play_pause);
		miniNext = findViewById(R.id.mini_next);
		miniProgress = findViewById(R.id.mini_progress);
		if (savedInstanceState != null) {
			lastKnownTitle = savedInstanceState.getString("state_mini_title", lastKnownTitle);
			lastKnownPlaying = savedInstanceState.getBoolean("state_mini_playing", lastKnownPlaying);
		}

		final View mainRoot = findViewById(R.id.main_root);
		final View mainBody = findViewById(R.id.main_content_body);
		final View tabletBody = findViewById(R.id.tablet_body);
		final boolean isLandscapeShell = bottomNav instanceof com.google.android.material.navigationrail.NavigationRailView;
		ViewCompat.setOnApplyWindowInsetsListener(mainRoot, new OnApplyWindowInsetsListener() {
			@Override
			public WindowInsetsCompat onApplyWindowInsets(View v, WindowInsetsCompat insets) {
				Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
						| WindowInsetsCompat.Type.displayCutout());
				if (isLandscapeShell) {
					topSystemInset = bars.top;
					if (bottomNav != null) {
						bottomNav.setPadding(bars.left, bars.top, 0, bars.bottom);
					}
					if (mainToolbar != null) {
						mainToolbar.setPadding(0, bars.top, bars.right, 0);
						if (viewPager != null) {
							syncToolbarVisibilityForPage(pageId(viewPager.getCurrentItem()));
						}
					}
					if (mainBody != null) {
						mainBody.setPadding(stageExpanded ? bars.left : 0, 0, bars.right, bars.bottom);
					}
					return insets;
				}
				if (mainToolbar != null) {
					topSystemInset = bars.top;
					mainToolbar.setPadding(bars.left, bars.top, bars.right, 0);
					if (viewPager != null) {
						syncToolbarVisibilityForPage(pageId(viewPager.getCurrentItem()));
					}
				}
				if (mainBody != null) {
					mainBody.setPadding(bars.left, 0, bars.right, stageExpanded ? bars.bottom : 0);
				}
				if (bottomNav != null) {
					bottomNav.setPadding(bars.left, 0, bars.right, bars.bottom);
				} else if (tabletBody != null) {
					tabletBody.setPadding(bars.left, stageExpanded ? bars.top : 0, bars.right, bars.bottom);
				} else {
					v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
				}
				return insets;
			}
		});

		setupMiniPlayer();
		registerActivityReceiver();

		if (needService) {
			needService = false;
			Globals.probablyFresh = 0;
			try { startService(new Intent(this, MusicService.class)); } catch (IllegalStateException e) { Log.w("Timidity", "startService(MusicService) deferred: " + e.getMessage()); }
		}

		viewPager = findViewById(R.id.vp_main); { Fragment old = twoPane ? getSupportFragmentManager().findFragmentByTag("android:switcher:" + R.id.vp_main + ":0") : getSupportFragmentManager().findFragmentById(R.id.browse_pane); if (old != null) { if (old instanceof FileBrowserFragment && fileFragDir == null && ((FileBrowserFragment) old).currPath != null) { fileFragDir = ((FileBrowserFragment) old).currPath; } getSupportFragmentManager().beginTransaction().remove(old).commitNowAllowingStateLoss(); if (fileFrag == old) fileFrag = null; } }
		if (twoPane) {
			hostFileBrowserPane();
		}
		viewPager.setOffscreenPageLimit(2);
		viewPager.setAdapter(new TimidityFragmentPagerAdapter());
		TabLayout tabLayout = findViewById(R.id.tab_main);
		if (tabLayout != null) {
			tabLayout.setupWithViewPager(viewPager);
		}
		if (bottomNav != null) {
			bottomNav.setOnItemSelectedListener(new com.google.android.material.navigation.NavigationBarView.OnItemSelectedListener() {
				@Override
				public boolean onNavigationItemSelected(MenuItem item) {
					if (syncingBottomNav) return true;
					int id = item.getItemId();
					if (id == R.id.nav_files) {
						showPage(0, true);
						return true;
					} else if (id == R.id.nav_player) {
						showPage(1, true);
						return true;
					} else if (id == R.id.nav_playlists) {
						showPage(2, true);
						return true;
					}
					return false;
				}
			});
		}
		viewPager.addOnPageChangeListener(new OnPageChangeListener() {
			@Override
			public void onPageSelected(int index) {
				int pid = pageId(index);
				if (pid != 1 && playFrag != null) playFrag.collapseStage();
				syncBottomNavToPage(pid);
				syncToolbarVisibilityForPage(pid);
				updateMiniPlayerVisibility();
				switch (pid) {
					case 0:
						fromPlaylist = false;
						if (getSupportActionBar() != null) {
							if (menuButtonR != null) {
								menuButtonR.setIcon(R.drawable.ic_menu_refresh);
								menuButtonR.setVisible(true);
								menuButtonR.setEnabled(true);
								menuButtonR.setTitle(getResources().getString(R.string.refreshfld));
								menuButtonR.setTitleCondensed(getResources().getString(R.string.refreshcon));
							}
							if (menuButtonL != null) {
								menuButtonL.setIcon(R.drawable.ic_menu_home);
								menuButtonL.setTitle(getResources().getString(R.string.homefld));
								menuButtonL.setTitleCondensed(getResources().getString(R.string.homecon));
								menuButtonL.setVisible(true);
								menuButtonL.setEnabled(true);
							}
							getSupportActionBar().setDisplayHomeAsUpEnabled(needFileBack);
						}
						if (fileFrag != null && fileFrag.getView() != null) {
							fileFrag.getListView().setFastScrollEnabled(true);
							fileFrag.fixLongClick();
						}
						break;
					case 1:
						refreshPlayerMenuButtons();
						if (getSupportActionBar() != null) {
							getSupportActionBar().setDisplayHomeAsUpEnabled(false);
							getSupportActionBar().setHomeButtonEnabled(false);
						}
						break;
					case 2:
						fromPlaylist = true;
						if (getSupportActionBar() != null) {
							if (menuButtonR != null) {
								menuButtonR.setIcon(R.drawable.ic_menu_refresh);
								menuButtonR.setTitle(getResources().getString(R.string.refreshpls));
								menuButtonR.setTitleCondensed(getResources().getString(R.string.refreshcon));
								menuButtonR.setVisible(true);
								menuButtonR.setEnabled(true);
							}
							if (menuButtonL != null) {
								menuButtonL.setIcon(R.drawable.ic_menu_add);
								menuButtonL.setTitle(getResources().getString(R.string.add));
								menuButtonL.setTitleCondensed(getResources().getString(R.string.addcon));
								if (plistFrag != null) {
									boolean showAdd = plistFrag.canUseAddAction();
									menuButtonL.setVisible(showAdd);
									menuButtonL.setEnabled(showAdd);
								}
							}
							getSupportActionBar().setDisplayHomeAsUpEnabled(needPlaylistBack);
						}
						break;
				}
			}

			@Override
			public void onPageScrolled(int arg0, float arg1, int arg2) {}

			@Override
			public void onPageScrollStateChanged(int arg0) {}
		});
		if (savedInstanceState == null && extras != null && extras.getInt("fragmentpage", -1) >= 0) {
			showPage(extras.getInt("fragmentpage", -1));
			getIntent().removeExtra("fragmentpage");
		} else if (savedInstanceState == null && !twoPane) {
			showPage(0, false);
		}
		if (resetPlayerPage && viewPager != null && !twoPane && viewPager.getCurrentItem() == 1) {
			viewPager.setCurrentItem(0);
		}
		syncBottomNavToPage(pageId(viewPager.getCurrentItem()));
		syncToolbarVisibilityForPage(pageId(viewPager.getCurrentItem()));

		getOnBackPressedDispatcher().addCallback(this, new androidx.activity.OnBackPressedCallback(true) {
			@Override
			public void handleOnBackPressed() {
				if (!handleStudioBackNavigation()) {
					setEnabled(false);
					getOnBackPressedDispatcher().onBackPressed();
					setEnabled(true);
				}
			}
		});
	}

	@SuppressLint("NewApi")
	public void initCallback() {
		List<UriPermission> permissions = getContentResolver().getPersistedUriPermissions();
		// getExternalFilesDirs() stats every mounted volume; the startup
		// worker already probed them (TimidityApplication.prewarm()).
		int trueExt = SettingsStorage.getExternalVolumeCount(this);
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && permissions.isEmpty() && SettingsStorage.shouldExtStorageNag && trueExt > 1) {
			if (extStorageDialog != null && extStorageDialog.isShowing()) { try { extStorageDialog.dismiss(); } catch (Exception ignored) {} } extStorageDialog = new AlertDialog.Builder(this).setTitle("SD Card Access").setCancelable(false).setMessage("Would you like to give SynthDeck write access to your external sd card? This is recommended if you're converting files or would like to place SynthDeck's data directory there. Problems may occur if a directory other than the root of your SD card is selected.").setPositiveButton("Yes", new OnClickListener() {

				@Override
				public void onClick(DialogInterface dialog, int which) {
					Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
					intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION); try { startActivityForResult(intent, 42); } catch (android.content.ActivityNotFoundException e) { initCallback2(); }
				}

			}).setNegativeButton("No, do not ask again", new OnClickListener() {

				@Override
				public void onClick(DialogInterface dialog, int which) {
					SettingsStorage.disableLollipopStorageNag();
					initCallback2();
				}

			}).setNeutralButton("No", new OnClickListener() {

				@Override
				public void onClick(DialogInterface dialog, int which) {
					initCallback2();
				}
			}).show();
		} else {
			String savedDocUri = SettingsStorage.prefs(this).getString("doc_file_device_uri", null);
			Uri fallbackUri = null;
			for (UriPermission permission : permissions) {
				if (permission.isReadPermission() && permission.isWritePermission()) {
					if (savedDocUri != null && savedDocUri.equals(permission.getUri().toString())) {
						DocumentFileUtils.docFileDevice = permission.getUri();
						break;
					}
					if (fallbackUri == null) {
						fallbackUri = permission.getUri();
					}
				}
			}
			if (DocumentFileUtils.docFileDevice == null && savedDocUri == null && fallbackUri != null) {
				DocumentFileUtils.docFileDevice = fallbackUri;
			}
			initCallback2();
		}
	}

	public void initCallback2() {
		// SAF-backed SoundFonts are only valid for the lifetime of a process,
		// so the generated config is rebuilt right before every engine start.
		// Resolving SAF descriptors and writing the cfg reads the disk, so it
		// runs on a worker and the engine start resumes on the UI thread.
		final Context appContext = getApplicationContext();
		new Thread(new Runnable() {
			@Override
			public void run() {
				SettingsStorage.refreshCfg(appContext);
				runOnUiThread(new Runnable() {
					@Override
					public void run() {
						if (isFinishing() || isDestroyed()) return;
						finishInitCallback();
					}
				});
			}
		}, "timidity-cfg-refresh").start();
	}

	private void finishInitCallback() {
		// Dropping library entries silently is what made the old build look
		// like it had "forgotten" a SoundFont folder. Say something instead.
		int skippedSf = com.xperia64.timidityae.util.SoundfontVault.getLastSkippedCount();
		if (skippedSf > 0) {
			Toast.makeText(this,
					getString(R.string.sf_not_in_place, skippedSf,
							String.valueOf(com.xperia64.timidityae.util.SoundfontVault.getLastSkippedName())),
					Toast.LENGTH_LONG).show();
		}
		int x = JNIHandler.init(SettingsStorage.normalizeDir(SettingsStorage.dataFolder) + "timidity/", "timidity.cfg", SettingsStorage.channelMode, SettingsStorage.defaultResamp,
				SettingsStorage.bufferSize, SettingsStorage.audioRate, SettingsStorage.preserveSilence, false, SettingsStorage.freeInsts, SettingsStorage.verbosity, SettingsStorage.volume);
		if (x != 0 && x != -99) {
			SettingsStorage.onlyNative = SettingsStorage.nativeMidi = true;
			updateEngineToolbarSubtitle();
			Toast.makeText(this, String.format(getResources().getString(R.string.tcfg_error), x), Toast.LENGTH_LONG).show();
			if (fileFrag != null) {
				fileFrag.refresh();
			}
		}
		engineReady = true;
		Intent ready = new Intent(Constants.msrv_rec);
		ready.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_init_finished);
		AppBroadcast.send(this, ready);
		Intent pending = pendingIntentData;
		pendingIntentData = null;
		Intent launch = pending != null ? pending : getIntent();
		boolean isViewIntent = launch != null && Intent.ACTION_VIEW.equals(launch.getAction());
		handleIntentData(launch);
		boolean shouldShowGuide = pendingOnboardingGuide;
		pendingOnboardingGuide = false;
		if (com.xperia64.timidityae.util.SynthDeckFolderSetup.shouldAutoShowGuide(
				shouldShowGuide,
				com.xperia64.timidityae.util.SynthDeckFolderSetup.isGuideShown(this),
				isViewIntent,
				com.xperia64.timidityae.util.MidiFolderVault.hasFolder(this),
				com.xperia64.timidityae.util.SoundfontVault.hasLibrary(this))) {
			openSetupGuide();
		} else if (!shouldShowGuide && !com.xperia64.timidityae.util.SynthDeckFolderSetup.isGuideShown(this)) {
			// Existing users upgrading from earlier versions are never shown the first-run guide automatically.
			com.xperia64.timidityae.util.SynthDeckFolderSetup.markGuideShown(this);
		}
	}

	/**
	 * An incoming file:// VIEW intent used to list, stat and sort the whole
	 * folder on the UI thread. The scan runs on a worker; only the toast,
	 * stop() and the playback start stay on main.
	 */
	private void scanFileIntent(final String data) {
		new Thread(new Runnable() {
			@Override
			public void run() {
				final Context appCtx = getApplicationContext();
				if (!Globals.hasSupportedExtension(data)) {
					runOnUiThread(() -> {
						if (!isFinishing() && !isDestroyed()) {
							Toast.makeText(appCtx, R.string.intErr1, Toast.LENGTH_SHORT).show();
						}
					});
					return;
				}
				final File song = new File(data);
				try {
					String canonical = song.getCanonicalPath();
					String filesRoot = getFilesDir().getCanonicalPath();
					String cacheRoot = getCacheDir().getCanonicalPath();
					if (canonical.equals(filesRoot) || canonical.startsWith(filesRoot + File.separator)
							|| canonical.equals(cacheRoot) || canonical.startsWith(cacheRoot + File.separator)) {
						runOnUiThread(() -> {
							if (!isFinishing() && !isDestroyed()) {
								Toast.makeText(appCtx, R.string.intErr1, Toast.LENGTH_SHORT).show();
							}
						});
						return;
					}
				} catch (IOException | SecurityException e) {
					runOnUiThread(() -> {
						if (!isFinishing() && !isDestroyed()) {
							Toast.makeText(appCtx, R.string.intErr1, Toast.LENGTH_SHORT).show();
						}
					});
					return;
				}
				if (!song.exists()) {
					// Scoped storage hides other apps' shared-storage files from
					// plain File scans, so exists() is false for a file that is
					// really there. Say that instead of "not found".
					final boolean shared = isSharedStoragePath(data);
					runOnUiThread(new Runnable() {
						@Override
						public void run() {
							if (isFinishing() || isDestroyed()) return;
							if (shared) {
								Toast.makeText(appCtx,
										appCtx.getString(R.string.err_file_scope, data), Toast.LENGTH_LONG).show();
							} else {
								Toast.makeText(appCtx, appCtx.getString(R.string.srv_fnf), Toast.LENGTH_SHORT).show();
							}
						}
					});
					return;
				}
				if (!song.canRead()) {
					// Scoped storage: a plain /sdcard path can exist but be
					// unreadable for the app. Saying so beats doing nothing.
					final String blocked = data;
					runOnUiThread(new Runnable() {
						@Override
						public void run() {
							if (isFinishing() || isDestroyed()) return;
							Toast.makeText(appCtx,
									appCtx.getString(R.string.err_file_scope, blocked), Toast.LENGTH_LONG).show();
						}
					});
					return;
				}
				final String dir = data.substring(0, data.lastIndexOf('/') + 1);
				final ArrayList<String> files = new ArrayList<>();
				final int position = collectSongs(new File(dir), data, files);
				runOnUiThread(new Runnable() {
					@Override
					public void run() {
						finishFileIntent(dir, files, position);
					}
				});
			}
		}, "timidity-intent-scan").start();
	}

	/** True for paths under shared/external storage that scoped storage can hide. */
	@SuppressLint("SdCardPath") // /sdcard is an alias we compare against, not a path we build.
	private static boolean isSharedStoragePath(String path) {
		if (path == null || path.isEmpty()) return false;
		if (path.equals("/sdcard") || path.startsWith("/sdcard/")) return true;
		final String ext = Environment.getExternalStorageDirectory().getAbsolutePath();
		if (!ext.isEmpty() && (path.equals(ext) || path.startsWith(ext + '/'))) return true;
		// Removable volumes: /storage/XXXX-XXXX/...
		return path.startsWith("/storage/") && !path.startsWith("/storage/emulated/")
				&& !path.startsWith("/storage/self/");
	}

	/** @return index of matchPath in files, -1 when absent, -2 when unreadable. */
	private static int collectSongs(File dir, String matchPath, ArrayList<String> files) {
		if (!dir.exists() || !dir.isDirectory()) return -2;
		File[] filesz = dir.listFiles();
		if (filesz == null) return -2;
		Arrays.sort(filesz, new FileComparator());
		int position = -1;
		for (File ff : filesz) {
			if (ff != null && ff.isFile() && Globals.hasSupportedExtension(ff)) {
				if (ff.getPath().equals(matchPath)) position = files.size();
				files.add(ff.getPath());
			}
		}
		return position;
	}

	private void finishFileIntent(String dir, ArrayList<String> files, int position) { if (isFinishing() || isDestroyed()) return;
		if (position == -2) {
			// The folder may exist on the user's device but this app cannot
			// list it; staying silent makes a VIEW intent look like a dead
			// button.
			if (isSharedStoragePath(dir)) {
				Toast.makeText(this, getString(R.string.err_file_scope, dir), Toast.LENGTH_LONG).show();
			} else {
				Toast.makeText(this, getResources().getString(R.string.srv_fnf), Toast.LENGTH_SHORT).show();
			}
			return;
		}
		if (position == -1) {
			Toast.makeText(this, getResources().getString(R.string.intErr1), Toast.LENGTH_SHORT).show();
			return;
		}
		stop();
		if (fileFrag != null) {
			fileFrag.getDir(dir);
		} else {
			fileFragDir = dir;
		}
		if (serviceStarted) {
			System.out.println("Service is started");
			selectedSong(files, position, true, false, true);
		} else {
			System.out.println("Service is dead");
			queuedPlist = files;
			queuedPosition = position;
		}
	}

	/** Copies a content:// share into the cache on a worker, then plays it. */
	private void importContentIntent(final Uri uri, final String mime) {
		String name = null;
		long declaredSize = -1L;
		Cursor cursor = null;
		try {
			cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null);
			if (cursor != null && cursor.moveToFirst()) {
				name = cursor.getString(0);
				if (!cursor.isNull(1)) declaredSize = cursor.getLong(1);
			}
		} catch (RuntimeException e) {
			// Providers may refuse metadata and streaming alike; report below.
		} finally {
			if (cursor != null) cursor.close();
		}
		if (name == null) name = uri.getLastPathSegment();
		if (name != null) name = new File(name).getName();
		final boolean audioMime = mime != null && mime.startsWith("audio/");
		if ((name == null || name.isEmpty() || !Globals.hasSupportedExtension(name)) && !audioMime) {
			// A content:// share with neither a playable name nor an audio
			// type is not something the engine can render; say so instead of
			// importing an arbitrary blob into the cache.
			final Context appCtx = getApplicationContext();
			runOnUiThread(new Runnable() {
				@Override
				public void run() {
					if (isFinishing() || isDestroyed()) return;
					Toast.makeText(appCtx, R.string.intErr1, Toast.LENGTH_SHORT).show();
				}
			});
			return;
		}
		if (name == null || name.isEmpty()) name = "shared.mid"; if (!Globals.hasSupportedExtension(name)) { String ext = ".mid"; if (mime != null) { String lm = mime.toLowerCase(java.util.Locale.ROOT); if (lm.contains("mpeg") || lm.contains("mp3")) ext = ".mp3"; else if (lm.contains("ogg")) ext = ".ogg"; else if (lm.contains("flac")) ext = ".flac"; else if (lm.contains("wav")) ext = ".wav"; else if (lm.contains("mp4") || lm.contains("m4a") || lm.contains("aac")) ext = ".m4a"; } name = name + ext; }
		final String filename = com.xperia64.timidityae.util.MusicDocument.sanitizeStagedFileName(name);
		File cacheDirFile = Globals.getExternalCacheDir(this);
		if (cacheDirFile == null) cacheDirFile = getCacheDir();
		if (!cacheDirFile.exists()) cacheDirFile.mkdirs(); final String cacheDir = cacheDirFile.getAbsolutePath();
		long usableSpace = cacheDirFile.getUsableSpace();
		if (declaredSize > com.xperia64.timidityae.util.MusicDocument.MAX_PREPARED_DOCUMENT_BYTES
				|| (declaredSize > 0L && usableSpace > 0L && declaredSize > usableSpace - (4L * 1024L * 1024L))) {
			showShareError(filename);
			return;
		}
		File temp = null;
		try {
			temp = File.createTempFile(".shared-import-", ".tmp", cacheDirFile);
			try (InputStream input = getContentResolver().openInputStream(uri);
					OutputStream output = new FileOutputStream(temp)) {
				if (input == null) {
					throw new IOException("openInputStream returned null");
				}
				long maxAllowed = com.xperia64.timidityae.util.MusicDocument.MAX_PREPARED_DOCUMENT_BYTES;
				if (usableSpace > 4L * 1024L * 1024L) {
					maxAllowed = Math.min(maxAllowed, usableSpace - (4L * 1024L * 1024L));
				}
				com.xperia64.timidityae.util.MusicDocument.copyBounded(input, output, maxAllowed);
				output.flush();
			}
			File dest = new File(cacheDirFile, filename);
			boolean moved = false;
			try {
				android.system.Os.rename(temp.getAbsolutePath(), dest.getAbsolutePath());
				moved = !temp.exists();
			} catch (Throwable ignored) {}
			if (!moved) {
				if (dest.exists()) dest.delete();
				moved = temp.renameTo(dest);
			}
			if (!moved) {
				throw new IOException("Could not place imported share");
			}
			temp = null;
		} catch (IOException e) {
			e.printStackTrace();
			showShareError(filename);
			return;
		} catch (RuntimeException e) {
			e.printStackTrace();
			showShareError(filename);
			return;
		} finally {
			if (temp != null) temp.delete();
		}
		final ArrayList<String> files = new ArrayList<>();
		final int position = collectSongs(new File(cacheDir + '/'), cacheDir + '/' + filename, files);
		runOnUiThread(new Runnable() {
			@Override
			public void run() {
				finishFileIntent(cacheDir, files, position);
			}
		});
	}

	private void showShareError(final String displayName) {
		final Context appCtx = getApplicationContext();
		runOnUiThread(new Runnable() {
			@Override
			public void run() {
				if (isFinishing() || isDestroyed()) return;
				Toast.makeText(appCtx, appCtx.getString(R.string.err_share_unreadable, displayName), Toast.LENGTH_LONG).show();
			}
		});
	}

	public void handleIntentData(Intent in) {
		if (in != null && in.getData() != null) {
			String data;
			String scheme = in.getData().getScheme();
			data = in.getData().getPath();
			if (scheme != null && (data != null || "content".equals(scheme))) {
				System.out.println("We have data! "+data);
				serviceStarted = MusicService.isRunning();
				if ("file".equals(scheme) && data != null) {
					scanFileIntent(data);
					in.setData(null);
				} else if ("content".equals(scheme)) {
					// Accept any shared document, not just Downloads/audio paths:
					// file managers hand out content:// document URIs on 11+.
					final Uri contentUri = in.getData();
					final String contentMime = in.getType();
					in.setData(null);
					new Thread(new Runnable() {
						@Override
						public void run() {
							importContentIntent(contentUri, contentMime);
						}
					}, "timidity-intent-import").start();
				} else {
					Toast.makeText(this, getResources().getString(R.string.intErr2) + " (" + scheme + " " + data + ")", Toast.LENGTH_SHORT).show();
				}
			}
		}
	}

	private boolean receiverRegistered;

	/**
	 * Registers the app-broadcast receiver exactly once. OnCreate and the
	 * resume path both used to register it, which Android logs as a duplicate
	 * (and can deliver every command twice).
	 */
	private void registerActivityReceiver() {
		if (activityReceiver == null || receiverRegistered) return;
		// Android 14 rejects an untyped runtime receiver (audit P2); this one
		// only ever receives our own package-scoped broadcasts.
		ContextCompat.registerReceiver(this, activityReceiver,
				new IntentFilter(Constants.ta_rec), ContextCompat.RECEIVER_NOT_EXPORTED);
		receiverRegistered = true;
	}

	private void unregisterActivityReceiver() {
		if (!receiverRegistered) return;
		try {
			unregisterReceiver(activityReceiver);
		} catch (IllegalArgumentException ignored) {
		}
		receiverRegistered = false;
	}

	@Override
	public void onDestroy() {
		if (batchExport != null) batchExport.detach();
		if (special != null) {
			AlertDialog specialDialog = special.getAlertDialog();
			if (specialDialog != null && specialDialog.isShowing()) {
				try { specialDialog.dismiss(); } catch (Exception ignored) {}
			}
		}
		if (quickSfDialog != null && quickSfDialog.isShowing()) {
			try { quickSfDialog.dismiss(); } catch (Exception ignored) {}
		}
		quickSfDialog = null;
		if (setupGuideDialog != null && setupGuideDialog.isShowing()) {
			try { setupGuideDialog.dismiss(); } catch (Exception ignored) {}
		}
		setupGuideDialog = null;
		if (soxDialog != null && soxDialog.isShowing()) {
			try { soxDialog.dismiss(); } catch (Exception ignored) {}
		}
		soxDialog = null;
		if (activeEofPromptGeneration >= 0L) {
			long pendingGen = activeEofPromptGeneration;
			dismissUnsavedMixDialog();
			sendEofConfirmResult(pendingGen, false);
		} else {
			dismissUnsavedMixDialog();
		}
		if (extStorageDialog != null && extStorageDialog.isShowing()) { try { extStorageDialog.dismiss(); } catch (Exception ignored) {} } extStorageDialog = null;
		if (isFinishing()) {
			com.xperia64.timidityae.util.SynthDeckFolderSetup.clearPendingCallback();
			com.xperia64.timidityae.util.MidiFolderVault.clearPendingCallback();
		}
		pendingServiceCommands.clear();
		unregisterActivityReceiver();
		super.onDestroy();
	}

	private boolean pendingResetPlayerPage = false;

	@Override
	protected void onRestoreInstanceState(Bundle savedInstanceState) {
		super.onRestoreInstanceState(savedInstanceState);
		if (pendingResetPlayerPage) {
			pendingResetPlayerPage = false;
			if (viewPager != null && !twoPane && viewPager.getCurrentItem() == 1) {
				viewPager.setCurrentItem(0, false);
			}
		}
	}

	@Override
	protected void onSaveInstanceState(Bundle icicle) {
		super.onSaveInstanceState(icicle);
		icicle.putBoolean("justtheme", true);
		icicle.putString("currSongName", currSongName);
		icicle.putBoolean("fromPlaylist", fromPlaylist);
		icicle.putString("exportSong", exportSong);
		icicle.putBoolean("exportCurrent", exportCurrent);
		icicle.putLong("exportSoloMask", exportSoloMask);
		icicle.putLong("exportMuteMask", exportMuteMask);
		if (lastKnownTitle != null) icicle.putString("state_mini_title", lastKnownTitle);
		icicle.putBoolean("state_mini_playing", lastKnownPlaying);
		if (playFrag != null && playFrag.isAdded())
			getSupportFragmentManager().putFragment(icicle, "playfrag", playFrag);
		if (plistFrag != null && plistFrag.isAdded())
			getSupportFragmentManager().putFragment(icicle, "plfrag", plistFrag);
		if (fileFrag != null && fileFrag.isAdded())
			getSupportFragmentManager().putFragment(icicle, "fffrag", fileFrag);
	}

	@Override
	public boolean onCreateOptionsMenu(Menu menu) {
		MenuInflater inflater = getMenuInflater();
		inflater.inflate(R.menu.main_menu, menu);
		menuButtonR = menu.findItem(R.id.menuBtn1);
		menuButtonL = menu.findItem(R.id.menuBtn2);
		switch (pageId(viewPager.getCurrentItem())) {
			case 0:
				fromPlaylist = false;
				if (getSupportActionBar() != null) {
					if (menuButtonR != null) {
						menuButtonR.setIcon(R.drawable.ic_menu_refresh);
						menuButtonR.setVisible(true);
						menuButtonR.setEnabled(true);
						menuButtonR.setTitle(getResources().getString(R.string.refreshfld));
						menuButtonR.setTitleCondensed(getResources().getString(R.string.refreshcon));
					}
					if (menuButtonL != null) {
						menuButtonL.setIcon(R.drawable.ic_menu_home);
						menuButtonL.setTitle(getResources().getString(R.string.homefld));
						menuButtonL.setTitleCondensed(getResources().getString(R.string.homecon));
						menuButtonL.setVisible(true);
						menuButtonL.setEnabled(true);
					}
					getSupportActionBar().setDisplayHomeAsUpEnabled(needFileBack);
				}
				if (fileFrag != null && fileFrag.getView() != null)
					fileFrag.getListView().setFastScrollEnabled(true);
				break;
			case 1:
				refreshPlayerMenuButtons();
				if (getSupportActionBar() != null) {
					getSupportActionBar().setDisplayHomeAsUpEnabled(false);
					getSupportActionBar().setHomeButtonEnabled(false);
				}
				break;
			case 2:
				fromPlaylist = true;
				if (getSupportActionBar() != null) {
					if (menuButtonR != null) {
						menuButtonR.setIcon(R.drawable.ic_menu_refresh);
						menuButtonR.setTitle(getResources().getString(R.string.refreshpls));
						menuButtonR.setTitleCondensed(getResources().getString(R.string.refreshcon));
						menuButtonR.setVisible(true);
						menuButtonR.setEnabled(true);
					}
					if (menuButtonL != null) {
						menuButtonL.setIcon(R.drawable.ic_menu_add);
						menuButtonL.setTitle(getResources().getString(R.string.add));
						menuButtonL.setTitleCondensed(getResources().getString(R.string.addcon));
						if (plistFrag != null) {
							boolean showAdd = plistFrag.canUseAddAction();
							menuButtonL.setVisible(showAdd);
							menuButtonL.setEnabled(showAdd);
						}
					}
					if (getSupportActionBar() != null) {
						getSupportActionBar().setDisplayHomeAsUpEnabled(needPlaylistBack);
					}
				}
				break;
		}
		return true;
	}

	@Override
	public boolean onOptionsItemSelected(MenuItem item) {
		if (item.getItemId() == R.id.menuChangeFolder) {
			if (fileFrag != null) {
				if (!twoPane && viewPager != null && pageId(viewPager.getCurrentItem()) != 0) {
					showPage(0, true);
				}
				fileFrag.pickMidiFolder();
			} else {
				com.xperia64.timidityae.util.MidiFolderVault.launchFolderPicker(this, null);
			}
			return true;
		}
		if (item.getItemId() == R.id.abatch) {
			if (batchExport != null && batchExport.isRunning()) {
				Toast.makeText(this, R.string.batch_export_busy, Toast.LENGTH_SHORT).show();
				return true;
			}
			if (batchExport != null) batchExport.start();
			return true;
		}
		if (item.getItemId() == R.id.abRepeat) {
			if (playFrag != null) {
				if (pageId(viewPager.getCurrentItem()) != 1) showPage(1, true);
				playFrag.toggleABRepeat();
			}
			return true;
		}
		if (item.getItemId() == R.id.menuEqualizer) {
			if (!isFinishing() && !isDestroyed() && !getSupportFragmentManager().isStateSaved()
					&& getSupportFragmentManager().findFragmentByTag("equalizer") == null) {
				new com.xperia64.timidityae.gui.dialogs.EqualizerDialog().show(getSupportFragmentManager(), "equalizer");
			}
			return true;
		}
		if (item.getItemId() == R.id.menuBtn1) { // menuButtonR
			switch (pageId(viewPager.getCurrentItem())) {
				case 0:
					if (fileFrag != null && fileFrag.getView() != null) {
						int x = fileFrag.getListView().getFirstVisiblePosition();
						fileFrag.refresh();
						fileFrag.setSelection(x);
					}
					break;
				case 1:
					if (playFrag != null && (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY)) {
						playFrag.incrementInterface();
					}
					break;
				case 2:
					if (plistFrag != null) {
						int position = plistFrag.getListPosition();
						plistFrag.getPlaylists(plistFrag.isPlaylist ? plistFrag.plistName : null);
						plistFrag.setListPosition(position);
					}
					break;
			}
		} else if (item.getItemId() == R.id.menuBtn2) { // menuButtonL
			switch (pageId(viewPager.getCurrentItem())) {
				case 0:
					if (fileFrag != null)
						fileFrag.goHome();
					break;
				case 1:
					if (playFrag != null) {
						if(JNIHandler.isActive())
						{
							if(JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY)
							{
								playFrag.showMidiDialog();
							}else if(JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_SOX) {
								playFrag.showSoxDialog();
							}
						}
					}
					break;
				case 2:
					if (plistFrag != null) {
						plistFrag.add();
					}
					break;
			}
		} else if (item.getItemId() == android.R.id.home) {
			getOnBackPressedDispatcher().onBackPressed();
		} else if (item.getItemId() == R.id.quit) {
			Intent stopServiceIntent = new Intent();
			stopServiceIntent.setAction(Constants.msrv_rec);
			stopServiceIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_stop);
			stopServiceIntent.putExtra(Constants.msrv_quit_service, true);
			AppBroadcast.send(TimidityActivity.this, stopServiceIntent);
			unregisterActivityReceiver();
			// Quit used to kill the process outright, which could take the
			// foreground service down mid-write (audit C12). Finish the task
			// instead: the service stops itself once playback is stopped.
			finishAffinity();
		} else if (item.getItemId() == R.id.asettings) {
			oldShowHidden = SettingsStorage.showHiddenFiles;
			oldShowVideos = SettingsStorage.showVideos;
			oldNativeMedia = SettingsStorage.nativeMedia;
			oldOnlyNative = SettingsStorage.onlyNative;
			Intent mainact = new Intent(this, SettingsActivity.class);
			mainact.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
			startActivityForResult(mainact, 1);
		} else if (item.getItemId() == R.id.ahelp) {
			new AlertDialog.Builder(this).setTitle(R.string.helpt).setMessage(R.string.help_root).setNegativeButton(android.R.string.cancel, new OnClickListener() {
				@Override
				public void onClick(DialogInterface dialog, int which){}
			}).setPositiveButton(R.string.help_midi_general, new OnClickListener() {
				@Override
				public void onClick(DialogInterface dialog, int which) {
					new AlertDialog.Builder(TimidityActivity.this).setTitle(R.string.helpt).setMessage(R.string.thelper).setNegativeButton(android.R.string.ok, new OnClickListener() {

						@Override
						public void onClick(DialogInterface dialog, int which) {

						}

					}).show();
				}
			}).setNeutralButton(R.string.help_sox, new OnClickListener() {
				@Override
				public void onClick(DialogInterface dialog, int which) {
					final SpannableString s = new SpannableString(getResources().getString(R.string.shelper));
					Linkify.addLinks(s, Linkify.ALL);

					AlertDialog d = new AlertDialog.Builder(TimidityActivity.this).setTitle(R.string.helps).setMessage(s).setNegativeButton("OK", new OnClickListener() {

						@Override
						public void onClick(DialogInterface dialog, int which) {

						}

					}).show();
					TextView msgView = d.findViewById(android.R.id.message); if (msgView != null) msgView.setMovementMethod(LinkMovementMethod.getInstance());
				}
			}).show();

		}
		return super.onOptionsItemSelected(item);
	}

	@android.annotation.SuppressLint("ClickableViewAccessibility")
	private void setupMiniPlayer() {
		if (miniPlayer == null) return;
		if (miniArt != null) {
			final float radius = 8f * getResources().getDisplayMetrics().density;
			miniArt.setOutlineProvider(new android.view.ViewOutlineProvider() {
				@Override
				public void getOutline(View view, android.graphics.Outline outline) {
					outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
				}
			});
			miniArt.setClipToOutline(true);
		}
		miniPlayer.setOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View v) {
				showPage(1, true);
			}
		});
		final android.view.ViewConfiguration vc = android.view.ViewConfiguration.get(this);
		final float dp = getResources().getDisplayMetrics().density;
		final float slop = vc.getScaledTouchSlop();
		final float startSlop = Math.max(slop * 1.5f, 16f * dp);
		final float swipeThreshold = 56f * dp;
		final float minInterceptVel = Math.max(vc.getScaledMinimumFlingVelocity() * 3.5f, 320f * dp);
		final float minSwipeVel = Math.max(vc.getScaledMinimumFlingVelocity() * 4f, 360f * dp);
		final float[] downX = {0f};
		final float[] downY = {0f};
		final long[] downTime = {0L};
		final boolean[] dragging = {false};
		final boolean[] slowLocked = {false};
		final android.view.VelocityTracker[] trackerRef = {null};
		miniPlayer.setOnTouchListener((v, ev) -> {
			android.view.MotionEvent rawCopy = android.view.MotionEvent.obtain(ev);
			rawCopy.offsetLocation(ev.getRawX() - ev.getX(), ev.getRawY() - ev.getY());
			switch (ev.getActionMasked()) {
				case android.view.MotionEvent.ACTION_DOWN:
					if (trackerRef[0] != null) trackerRef[0].recycle();
					trackerRef[0] = android.view.VelocityTracker.obtain();
					trackerRef[0].addMovement(rawCopy);
					rawCopy.recycle();
					downX[0] = ev.getRawX();
					downY[0] = ev.getRawY();
					downTime[0] = ev.getEventTime();
					dragging[0] = false;
					slowLocked[0] = false;
					return false;
				case android.view.MotionEvent.ACTION_MOVE: {
					if (trackerRef[0] == null) trackerRef[0] = android.view.VelocityTracker.obtain();
					trackerRef[0].addMovement(rawCopy);
					rawCopy.recycle();
					if (slowLocked[0]) return false;
					float dx = ev.getRawX() - downX[0];
					float dy = ev.getRawY() - downY[0];
					long elapsed = Math.max(0L, ev.getEventTime() - downTime[0]);
					if (!dragging[0] && elapsed > 280L) {
						slowLocked[0] = true;
						return false;
					}
					if (!dragging[0] && Math.abs(dx) > startSlop && Math.abs(dx) > Math.abs(dy) * 1.8f) {
						trackerRef[0].computeCurrentVelocity(1000);
						float vx = trackerRef[0].getXVelocity();
						float vy = trackerRef[0].getYVelocity();
						boolean sameDir = (dx > 0f && vx > 0f) || (dx < 0f && vx < 0f);
						if (sameDir && Math.abs(vx) >= minInterceptVel && Math.abs(vx) > Math.abs(vy) * 1.5f) {
							dragging[0] = true;
							v.setPressed(false);
						} else {
							slowLocked[0] = true;
							return false;
						}
					}
					return dragging[0];
				}
				case android.view.MotionEvent.ACTION_UP:
				case android.view.MotionEvent.ACTION_CANCEL: {
					float vx = 0f;
					float vy = 0f;
					if (trackerRef[0] != null) {
						trackerRef[0].addMovement(rawCopy);
						trackerRef[0].computeCurrentVelocity(1000);
						vx = trackerRef[0].getXVelocity();
						vy = trackerRef[0].getYVelocity();
						trackerRef[0].recycle();
						trackerRef[0] = null;
					}
					rawCopy.recycle();
					boolean wasDragging = dragging[0];
					dragging[0] = false;
					slowLocked[0] = false;
					if (wasDragging) {
						float dx = ev.getRawX() - downX[0];
						long elapsed = Math.max(0L, ev.getEventTime() - downTime[0]);
						boolean sameDir = (dx > 0f && vx > 0f) || (dx < 0f && vx < 0f);
						if (ev.getActionMasked() == android.view.MotionEvent.ACTION_UP
								&& elapsed <= 420L
								&& Math.abs(dx) >= swipeThreshold
								&& sameDir
								&& Math.abs(vx) >= minSwipeVel
								&& Math.abs(vx) > Math.abs(vy) * 1.4f) {
							v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
							if (dx < 0) next(); else prev();
						}
						return true;
					}
					return false;
				}
				default:
					rawCopy.recycle();
					return false;
			}
		});
		if (miniPrev != null) {
			miniPrev.setOnClickListener(v -> {
				v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
				prev();
			});
		}
		if (miniPlayPause != null) {
			miniPlayPause.setOnClickListener(v -> {
				v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
				if (JNIHandler.isActive()) {
					pause();
				} else {
					play();
				}
			});
		}
		if (miniNext != null) {
			miniNext.setOnClickListener(v -> {
				v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
				next();
			});
		}
		miniPlayer.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
			@Override
			public void onViewAttachedToWindow(View v) {}

			@Override
			public void onViewDetachedFromWindow(View v) {
				if (trackerRef[0] != null) {
					trackerRef[0].recycle();
					trackerRef[0] = null;
				}
			}
		});
		if (lastKnownTitle != null && !lastKnownTitle.isEmpty()) {
			updateMiniPlayer(lastKnownTitle, lastKnownPlaying);
		}
	}

	public void updateMiniPlayerProgress(final int current, final int max) {
		if (miniProgress == null) return;
		if (max > 0) {
			miniProgress.setMax(max);
			miniProgress.setProgress(Math.max(0, Math.min(max, current)));
		} else {
			miniProgress.setMax(1000);
			miniProgress.setProgress(0);
		}
	}

	public void updateMiniPlayer(final String title, final boolean playing) {
		if (title != null && !title.isEmpty()) lastKnownTitle = title;
		lastKnownPlaying = playing;
		runOnUiThread(new Runnable() {
			@Override
			public void run() {
				if (isFinishing() || isDestroyed()) return;
				if (miniTitle != null && lastKnownTitle != null) miniTitle.setText(lastKnownTitle);
				if (miniSubtitle != null) {
					String eng = com.xperia64.timidityae.synth.EngineManager.active(TimidityActivity.this).displayName();
					String sf = com.xperia64.timidityae.util.SoundfontVault.activeSummary(TimidityActivity.this);
					miniSubtitle.setText(sf.isEmpty() ? eng : eng + " · " + sf);
				}
				if (miniPlayPause != null) {
					miniPlayPause.setImageResource(lastKnownPlaying ? R.drawable.ic_studio_pause : R.drawable.ic_studio_play);
				}
				updateMiniPlayerArt();
				updateMiniPlayerVisibility();
			}
		});
	}

	public void updateMiniPlayerState(final boolean playing) {
		lastKnownPlaying = playing;
		runOnUiThread(new Runnable() {
			@Override
			public void run() {
				if (isFinishing() || isDestroyed()) return;
				if (miniPlayPause != null) {
					miniPlayPause.setImageResource(lastKnownPlaying ? R.drawable.ic_studio_pause : R.drawable.ic_studio_play);
				}
				updateMiniPlayerVisibility();
			}
		});
	}

	private void updateMiniPlayerArt() {
		if (miniArt == null) return;
		if (Globals.currArt != null) {
			miniArt.setImageBitmap(Globals.currArt);
		} else {
			miniArt.setImageResource(R.drawable.timidity);
		}
	}

	private void updateMiniPlayerVisibility() {
		if (miniPlayer == null || viewPager == null) return;
		boolean onPlayer = pageId(viewPager.getCurrentItem()) == 1;
		boolean hasTrack = lastKnownTitle != null && !lastKnownTitle.isEmpty();
		miniPlayer.setVisibility((!twoPane && !onPlayer && hasTrack) ? View.VISIBLE : View.GONE);
	}

	private void syncBottomNavToPage(int pid) {
		if (bottomNav == null) return;
		syncingBottomNav = true;
		try {
			int target = pid == 0 ? R.id.nav_files : (pid == 2 ? R.id.nav_playlists : R.id.nav_player);
			if (bottomNav.getSelectedItemId() != target) {
				bottomNav.setSelectedItemId(target);
			}
		} finally {
			syncingBottomNav = false;
		}
	}

	private void syncToolbarVisibilityForPage(int pid) {
		if (twoPane || mainToolbar == null) return;
		boolean onPlayer = (pid == 1);
		mainToolbar.setVisibility(onPlayer ? View.GONE : View.VISIBLE);
		if (mainToolbarDivider != null) {
			mainToolbarDivider.setVisibility(onPlayer ? View.GONE : View.VISIBLE);
		}
		if (viewPager != null) {
			viewPager.setPadding(
					viewPager.getPaddingLeft(),
					onPlayer ? topSystemInset : 0,
					viewPager.getPaddingRight(),
					viewPager.getPaddingBottom());
		}
	}

	private androidx.appcompat.app.AlertDialog quickSfDialog;
	private androidx.appcompat.app.AlertDialog setupGuideDialog;
	private AlertDialog extStorageDialog;

	public void openSetupGuide() {
		if (isFinishing() || isDestroyed()) return;
		if (setupGuideDialog != null && setupGuideDialog.isShowing()) {
			try { setupGuideDialog.dismiss(); } catch (Exception ignored) {}
		}
		setupGuideDialog = com.xperia64.timidityae.gui.dialogs.SetupGuideDialog.show(this,
				new com.xperia64.timidityae.gui.dialogs.SetupGuideDialog.HostCallbacks() {
					@Override
					public void onFolderChanged() {
						if (fileFrag != null) fileFrag.onMidiFolderPicked();
					}

					@Override
					public void onOpenSoundfonts() {
						openSoundfontManager();
					}

					@Override
					public void onCfgStudioSaved(String uri, boolean use) {
						applyStudioSoundfontResult(uri, use);
					}
				});
	}

	private void applyStudioSoundfontResult(String uri, boolean use) {
		if (isFinishing() || isDestroyed() || uri == null || uri.trim().isEmpty()) return;
		final android.content.SharedPreferences prefs = SettingsStorage.prefs(this);
		final String prevRaw = prefs.getString(Constants.sett_soundfonts, null);
		final boolean prevManual = prefs.getBoolean(Constants.sett_man_config, false);
		final ArrayList<String> currentList = new ArrayList<>(SettingsStorage.getSoundfontList(this));
		final ArrayList<String> updated;
		if (use) {
			updated = com.xperia64.timidityae.gui.dialogs.QuickSoundfontPickerDialog.buildSingleActiveList(currentList, uri);
		} else {
			updated = new ArrayList<>(currentList);
			if (!updated.contains(uri) && !updated.contains("#" + uri)) {
				updated.add("#" + uri);
			}
		}
		try {
			String serialized = com.xperia64.timidityae.util.ObjectSerializer.serialize(updated);
			prefs.edit()
					.putString(Constants.sett_soundfonts, serialized)
					.putBoolean(Constants.sett_man_config, false)
					.apply();
			SettingsStorage.manualConfig = false;
			Intent reload = new Intent(Constants.msrv_rec);
			reload.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_reload_libs);
			reload.putExtra(Constants.msrv_prev_soundfonts, prevRaw);
			reload.putExtra(Constants.msrv_prev_manual_cfg, prevManual);
			sendServiceCommand(reload);
		} catch (IOException ignored) {}
	}

	public void showQuickSoundfontPicker() {
		if (quickSfDialog != null && quickSfDialog.isShowing()) {
			try { quickSfDialog.dismiss(); } catch (Exception ignored) {}
		}
		quickSfDialog = com.xperia64.timidityae.gui.dialogs.QuickSoundfontPickerDialog.show(this, this::openSoundfontManager);
	}

	private void openSoundfontManager() {
		if (isFinishing() || isDestroyed()) return;
		final android.content.SharedPreferences prefs = SettingsStorage.prefs(this);
		final String prevRaw = prefs.getString(Constants.sett_soundfonts, null);
		final boolean prevManual = prefs.getBoolean(Constants.sett_man_config, false);
		final ArrayList<String> currentList = new ArrayList<>(SettingsStorage.getSoundfontList(this));
		new com.xperia64.timidityae.gui.dialogs.SoundfontDialog().create(
				currentList,
				new com.xperia64.timidityae.gui.dialogs.SoundfontDialog.SoundfontDialogListener() {
					@Override
					public void writeSoundfonts(ArrayList<String> l) {
						try {
							String serialized = com.xperia64.timidityae.util.ObjectSerializer.serialize(l);
							prefs.edit()
									.putString(Constants.sett_soundfonts, serialized)
									.putBoolean(Constants.sett_man_config, false)
									.apply();
							SettingsStorage.manualConfig = false;
							Intent reload = new Intent(Constants.msrv_rec);
							reload.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_reload_libs);
							reload.putExtra(Constants.msrv_prev_soundfonts, prevRaw);
							reload.putExtra(Constants.msrv_prev_manual_cfg, prevManual);
							sendServiceCommand(reload);
						} catch (IOException ignored) {}
					}
				},
				this,
				getLayoutInflater(),
				SettingsStorage.homeFolder);
	}

	public void showPlayerOverflowMenu(View anchor) {
		if (anchor == null) return;
		androidx.appcompat.widget.PopupMenu popup = new androidx.appcompat.widget.PopupMenu(this, anchor);
		popup.getMenuInflater().inflate(R.menu.main_menu, popup.getMenu());
		Menu m = popup.getMenu();
		MenuItem b1 = m.findItem(R.id.menuBtn1);
		if (b1 != null) b1.setVisible(false);
		MenuItem b2 = m.findItem(R.id.menuBtn2);
		if (b2 != null) b2.setVisible(false);
		MenuItem abItem = m.findItem(R.id.abRepeat);
		if (abItem != null) {
			int abA = MusicService.repeatStart();
			int abB = MusicService.repeatEnd();
			if (abA >= 0 && abB > abA) {
				abItem.setTitle(getString(R.string.ab_menu_clear, formatAbTime(abA), formatAbTime(abB)));
			} else if (abA >= 0) {
				abItem.setTitle(getString(R.string.ab_menu_set_b, formatAbTime(abA)));
			} else {
				abItem.setTitle(R.string.ab_menu_set_a);
			}
		}
		popup.setOnMenuItemClickListener(new androidx.appcompat.widget.PopupMenu.OnMenuItemClickListener() {
			@Override
			public boolean onMenuItemClick(MenuItem item) {
				return onOptionsItemSelected(item);
			}
		});
		popup.show();
	}

	private void refreshPlayerMenuButtons() {
		if (viewPager == null || pageId(viewPager.getCurrentItem()) != 1) return;
		if (menuButtonR != null) {
			menuButtonR.setIcon(R.drawable.ic_menu_agenda);
			menuButtonR.setTitle(getResources().getString(R.string.view));
			menuButtonR.setTitleCondensed(getResources().getString(R.string.viewcon));
			boolean showR = false;
			menuButtonR.setVisible(showR);
			menuButtonR.setEnabled(showR);
		}
		if (menuButtonL != null) {
			menuButtonL.setIcon(R.drawable.ic_menu_info_details);
			menuButtonL.setTitle(getResources().getString(R.string.playback));
			menuButtonL.setTitleCondensed(getResources().getString(R.string.playbackcon));
			boolean showL = false;
			menuButtonL.setVisible(showL);
			menuButtonL.setEnabled(showL);
		}
	}

	/** The player owns its stage. The activity owns navigation and the system-bar insets. */
	public void setStageExpanded(boolean expanded) {
		if (stageExpanded == expanded) return;
		stageExpanded = expanded;
		int visibility = expanded ? View.GONE : View.VISIBLE;
		findViewById(R.id.main_nav_divider).setVisibility(visibility);
		if (twoPane) {
			mainToolbar.setVisibility(visibility);
			mainToolbarDivider.setVisibility(visibility);
			findViewById(R.id.tablet_browser).setVisibility(visibility);
			findViewById(R.id.tab_main).setVisibility(visibility);
		} else {
			bottomNav.setVisibility(visibility);
		}
		ViewCompat.requestApplyInsets(findViewById(R.id.main_root));
	}

	private static String formatAbTime(int position) {
		int sec = JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER ? position / 1000 : position;
		return String.format(java.util.Locale.US, "%d:%02d", Math.max(0, sec) / 60, Math.max(0, sec) % 60);
	}

	private boolean handleStudioBackNavigation() {
		if (stageExpanded && playFrag != null && playFrag.collapseStage()) return true;
		if (twoPane) {
			int page = pageId(viewPager.getCurrentItem());
			if (page == 2 && plistFrag != null && plistFrag.exitEditMode()) {
				return true;
			}
			if (fileFrag != null && fileFrag.exitSelectionMode()) {
				return true;
			}
			if (page == 2 && plistFrag != null && plistFrag.isPlaylist) {
				plistFrag.getPlaylists(null);
				return true;
			}
			if (fileFrag != null && fileFrag.navigateUp()) {
				return true;
			}
			if (page == 1 && fromPlaylist) {
				if (SettingsStorage.useDefaultBack) return false;
				showPage(2);
				return true;
			}
			return false;
		}

		switch (viewPager.getCurrentItem()) {
			case 0:
				if (fileFrag != null && fileFrag.exitSelectionMode()) {
					return true;
				}
				if (fileFrag != null && fileFrag.navigateUp()) {
					return true;
				}
				if (SettingsStorage.useDefaultBack) return false;
				viewPager.setCurrentItem(1);
				return true;
			case 1:
				if (SettingsStorage.useDefaultBack) return false;
				viewPager.setCurrentItem(fromPlaylist ? 2 : 0);
				return true;
			case 2:
				if (plistFrag != null && plistFrag.exitEditMode()) {
					return true;
				}
				if (plistFrag != null && plistFrag.isPlaylist) {
					plistFrag.getPlaylists(null);
					return true;
				}
				if (SettingsStorage.useDefaultBack) return false;
				viewPager.setCurrentItem(1);
				return true;
		}
		return false;
	}

	public void selectedSong(ArrayList<String> files, int songNumber, boolean begin, boolean fromPlaylist, boolean copyPlist) {
		if (copyPlist && files != null) {
			ArrayList<String> clean = new ArrayList<>();
			int cleanNumber = -1;
			for (int i = 0; i < files.size(); i++) {
				String item = files.get(i);
				if (!Globals.isPlayablePlaylistEntry(item)) continue;
				if (i == songNumber) cleanNumber = clean.size();
				clean.add(item);
			}
			files = clean;
			songNumber = cleanNumber;
		}
		if (files == null || songNumber < 0 || songNumber >= files.size() || !Globals.isPlayablePlaylistEntry(files.get(songNumber))) {
			Toast.makeText(this, getString(R.string.err_not_loaded), Toast.LENGTH_LONG).show();
			return;
		}
		final ArrayList<String> finalFiles = files;
		final int finalSongNumber = songNumber;
		if (shouldPromptManualSongSwitch()) {
			showUnsavedMixManualDialog(false, () -> selectedSongInternal(finalFiles, finalSongNumber, begin, fromPlaylist, copyPlist));
			return;
		}
		selectedSongInternal(finalFiles, finalSongNumber, begin, fromPlaylist, copyPlist);
	}

	private void selectedSongInternal(ArrayList<String> files, int songNumber, boolean begin, boolean fromPlaylist, boolean copyPlist) {
		dismissUnsavedMixDialog();
		this.fromPlaylist = fromPlaylist;
		if (viewPager != null) {
			showPage(1);
		}
		Globals.plist = files;
		// MusicService.play() performs an internal stop without tearing down audio focus or foreground notification.
		Intent new_intent = new Intent();
		new_intent.setAction(Constants.msrv_rec);
		new_intent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_load_plist_play);
		new_intent.putExtra(Constants.msrv_plist_token, Globals.putPlaylistTransfer(files));

		if (fileFrag != null) {
			new_intent.putExtra(Constants.msrv_currfold, fileFrag.currPath);
		}
		new_intent.putExtra(Constants.msrv_songnum, songNumber);
		new_intent.putExtra(Constants.msrv_begin, begin);
		new_intent.putExtra(Constants.msrv_cpplist, copyPlist);
		sendServiceCommand(new_intent);
	}


	@Override
	public void needFileBackCallback(boolean yes) {
		needFileBack = yes;
		if (getSupportActionBar() != null) {
			if (viewPager != null) {
				if (!twoPane && viewPager.getCurrentItem() == 0) {
					if (needFileBack) {
						getSupportActionBar().setDisplayHomeAsUpEnabled(true);
					} else {
						getSupportActionBar().setDisplayHomeAsUpEnabled(false);
						getSupportActionBar().setHomeButtonEnabled(false);
					}
				}
			}
		}
	}

	@Override
	public void needPlaylistBackCallback(boolean yes, boolean current) {
		needPlaylistBack = yes;
		if (viewPager != null && pageId(viewPager.getCurrentItem()) == 2) {
			if (getSupportActionBar() != null) {
				getSupportActionBar().setDisplayHomeAsUpEnabled(needPlaylistBack);
				if (!needPlaylistBack) {
					getSupportActionBar().setHomeButtonEnabled(false);
				}
			}
			if (menuButtonL != null) {
				boolean showAdd = !current;
				menuButtonL.setVisible(showAdd);
				menuButtonL.setEnabled(showAdd);
			}
		}
	}

	// Broadcast actions
	private void ensureMusicServiceRunning() {
		if (MusicService.isRunning()) return;
		serviceStarted = false;
		fixResume = true;
		Globals.probablyFresh = 0;
		try {
			try { startService(new Intent(this, MusicService.class)); } catch (IllegalStateException e) { Log.w("Timidity", "startService(MusicService) deferred: " + e.getMessage()); }
		} catch (IllegalStateException e) {
			Log.w("Timidity", "startService(MusicService) deferred: " + e.getMessage());
		}
	}

	public void sendServiceCommand(Intent intent) {
		if (intent == null) return;
		if (MusicService.isRunning()) {
			AppBroadcast.send(TimidityActivity.this, intent);
			return;
		}
		enqueuePendingCommand(pendingServiceCommands, intent);
		ensureMusicServiceRunning();
	}

	private String currentEditableSongPath() {
		if (JNIHandler.currentSongPath != null && !JNIHandler.currentSongPath.isEmpty()) {
			return JNIHandler.currentSongPath;
		}
		return currSongName;
	}

	private boolean shouldPromptManualSongSwitch() {
		if (isFinishing() || isDestroyed()) return false;
		String songPath = currentEditableSongPath();
		return com.xperia64.timidityae.util.UnsavedMixPromptPolicy.shouldPromptOnManualSwitch(
				SettingsStorage.isConfirmUnsavedMixEnabled(this),
				com.xperia64.timidityae.util.SongMixPresetStore.hasUnsavedRuntimeChanges(songPath));
	}

	private void dismissUnsavedMixDialog() {
		if (unsavedMixCountdownTick != null) {
			unsavedMixCountdownHandler.removeCallbacks(unsavedMixCountdownTick);
			unsavedMixCountdownTick = null;
		}
		activeEofPromptGeneration = -1L;
		if (unsavedMixDialog != null) {
			if (unsavedMixDialog.isShowing()) {
				try { unsavedMixDialog.dismiss(); } catch (Exception ignored) {}
			}
			unsavedMixDialog = null;
		}
	}

	private void sendEofConfirmResult(long songGeneration, boolean proceed) {
		if (songGeneration < 0L) return;
		Intent resIntent = new Intent(Constants.msrv_rec);
		resIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_eof_confirm_result);
		resIntent.putExtra("songGeneration", songGeneration);
		resIntent.putExtra(Constants.msrv_eof_proceed, proceed);
		AppBroadcast.send(getApplicationContext(), resIntent);
	}

	private void showUnsavedMixEofDialog(long songGeneration, String songPath, String songTitle,
			com.xperia64.timidityae.util.UnsavedMixPromptPolicy.EofAction eofAction, int overrideCount) {
		if (isFinishing() || isDestroyed()) {
			sendEofConfirmResult(songGeneration, true);
			return;
		}
		dismissUnsavedMixDialog();
		activeEofPromptGeneration = songGeneration;
		final boolean isRepeat = eofAction == com.xperia64.timidityae.util.UnsavedMixPromptPolicy.EofAction.REPEAT_ONE;
		final int msgRes = isRepeat ? R.string.unsaved_mix_eof_repeat_message : R.string.unsaved_mix_eof_next_message;
		final int saveBtnRes = isRepeat ? R.string.unsaved_mix_save_repeat : R.string.unsaved_mix_save_next;
		final int discardBtnRes = isRepeat ? R.string.unsaved_mix_discard_repeat_countdown : R.string.unsaved_mix_discard_next_countdown;
		final int initSec = com.xperia64.timidityae.util.UnsavedMixPromptPolicy.EOF_COUNTDOWN_SECONDS;
		final boolean[] handled = { false };
		final Context appCtx = getApplicationContext();
		final String targetPath = (songPath != null && !songPath.isEmpty()) ? songPath : currentEditableSongPath();
		final String targetTitle = (songTitle != null && !songTitle.isEmpty()) ? songTitle : lastKnownTitle;

		androidx.appcompat.app.AlertDialog dlg = new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
				.setTitle(R.string.unsaved_mix_title)
				.setMessage(getString(msgRes, overrideCount, initSec))
				.setCancelable(true)
				.setPositiveButton(saveBtnRes, (d, which) -> {
					if (handled[0]) return;
					handled[0] = true;
					dismissUnsavedMixDialog();
					Intent pendingIntent = new Intent(Constants.msrv_rec);
					pendingIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_eof_save_pending);
					pendingIntent.putExtra("songGeneration", songGeneration);
					AppBroadcast.send(appCtx, pendingIntent);
					com.xperia64.timidityae.util.SongMixPresetStore.saveCurrentRuntimeAsync(
							appCtx, targetPath, targetTitle, (ok, preset) -> unsavedMixCountdownHandler.post(() -> {
								Toast.makeText(appCtx, ok ? R.string.mixer_save_done : R.string.mixer_save_failed, Toast.LENGTH_SHORT).show();
								if (ok) {
									Intent mixerIntent = new Intent(Constants.ta_rec);
									mixerIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_mixer_state_changed);
									AppBroadcast.send(appCtx, mixerIntent);
								}
								sendEofConfirmResult(songGeneration, ok);
							}));
				})
				.setNegativeButton(getString(discardBtnRes, initSec), (d, which) -> {
					if (handled[0]) return;
					handled[0] = true;
					dismissUnsavedMixDialog();
					sendEofConfirmResult(songGeneration, true);
				})
				.setNeutralButton(android.R.string.cancel, (d, which) -> {
					if (handled[0]) return;
					handled[0] = true;
					dismissUnsavedMixDialog();
					sendEofConfirmResult(songGeneration, false);
				})
				.setOnCancelListener(d -> {
					if (handled[0]) return;
					handled[0] = true;
					dismissUnsavedMixDialog();
					sendEofConfirmResult(songGeneration, false);
				})
				.create();
		unsavedMixDialog = dlg;
		dlg.show();

		final int[] remaining = { initSec };
		unsavedMixCountdownTick = new Runnable() {
			@Override
			public void run() {
				if (handled[0] || unsavedMixDialog != dlg || isFinishing() || isDestroyed()) return;
				remaining[0]--;
				if (remaining[0] <= 0) {
					handled[0] = true;
					dismissUnsavedMixDialog();
					sendEofConfirmResult(songGeneration, true);
					return;
				}
				dlg.setMessage(getString(msgRes, overrideCount, remaining[0]));
				android.widget.Button negBtn = dlg.getButton(DialogInterface.BUTTON_NEGATIVE);
				if (negBtn != null) {
					negBtn.setText(getString(discardBtnRes, remaining[0]));
				}
				unsavedMixCountdownHandler.postDelayed(this, 1000L);
			}
		};
		unsavedMixCountdownHandler.postDelayed(unsavedMixCountdownTick, 1000L);
	}

	private void showUnsavedMixManualDialog(boolean isReplay, Runnable proceedAction) {
		if (isFinishing() || isDestroyed()) {
			proceedAction.run();
			return;
		}
		if (activeEofPromptGeneration >= 0L) {
			long pendingGen = activeEofPromptGeneration;
			dismissUnsavedMixDialog();
			sendEofConfirmResult(pendingGen, false);
		} else {
			dismissUnsavedMixDialog();
		}
		final String targetPath = currentEditableSongPath();
		final String targetTitle = lastKnownTitle;
		final int overrideCount = Math.max(1, com.xperia64.timidityae.util.SongMixPresetStore.countCurrentRuntimeOverrides());
		final int msgRes = isReplay ? R.string.unsaved_mix_replay_message : R.string.unsaved_mix_manual_message;
		final int saveBtnRes = isReplay ? R.string.unsaved_mix_save_play : R.string.unsaved_mix_save_switch;
		final int discardBtnRes = isReplay ? R.string.unsaved_mix_discard_play : R.string.unsaved_mix_discard_switch;
		final Context appCtx = getApplicationContext();
		final boolean[] handled = { false };

		androidx.appcompat.app.AlertDialog dlg = new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
				.setTitle(R.string.unsaved_mix_title)
				.setMessage(getString(msgRes, overrideCount))
				.setCancelable(true)
				.setPositiveButton(saveBtnRes, (d, which) -> {
					if (handled[0]) return;
					handled[0] = true;
					dismissUnsavedMixDialog();
					com.xperia64.timidityae.util.SongMixPresetStore.saveCurrentRuntimeAsync(
							appCtx, targetPath, targetTitle, (ok, preset) -> unsavedMixCountdownHandler.post(() -> {
								Toast.makeText(appCtx, ok ? R.string.mixer_save_done : R.string.mixer_save_failed, Toast.LENGTH_SHORT).show();
								if (ok) {
									Intent mixerIntent = new Intent(Constants.ta_rec);
									mixerIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_mixer_state_changed);
									AppBroadcast.send(appCtx, mixerIntent);
									if (!isFinishing() && !isDestroyed()) {
										proceedAction.run();
									}
								}
							}));
				})
				.setNegativeButton(discardBtnRes, (d, which) -> {
					if (handled[0]) return;
					handled[0] = true;
					dismissUnsavedMixDialog();
					proceedAction.run();
				})
				.setNeutralButton(android.R.string.cancel, (d, which) -> {
					handled[0] = true;
					dismissUnsavedMixDialog();
				})
				.setOnCancelListener(d -> {
					handled[0] = true;
					dismissUnsavedMixDialog();
				})
				.create();
		unsavedMixDialog = dlg;
		dlg.show();
	}

	public void play() {
		if (!JNIHandler.isActive() && shouldPromptManualSongSwitch()) {
			showUnsavedMixManualDialog(true, this::sendPlayCommand);
			return;
		}
		sendPlayCommand();
	}

	private void sendPlayCommand() {
		dismissUnsavedMixDialog();
		Intent playIntent = new Intent();
		playIntent.setAction(Constants.msrv_rec);
		playIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_play);
		sendServiceCommand(playIntent);
	}

	public void pause() {
		Intent pauseIntent = new Intent();
		pauseIntent.setAction(Constants.msrv_rec);
		pauseIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_pause);
		sendServiceCommand(pauseIntent);
	}

	public void next() {
		if (shouldPromptManualSongSwitch()) {
			showUnsavedMixManualDialog(false, this::sendNextCommand);
			return;
		}
		sendNextCommand();
	}

	private void sendNextCommand() {
		dismissUnsavedMixDialog();
		Intent nextIntent = new Intent();
		nextIntent.setAction(Constants.msrv_rec);
		nextIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_next);
		sendServiceCommand(nextIntent);
	}

	public void prev() {
		if (MusicService.willPreviousSwitchTrack() && shouldPromptManualSongSwitch()) {
			showUnsavedMixManualDialog(false, () -> sendPrevCommand(true));
			return;
		}
		sendPrevCommand(false);
	}

	private void sendPrevCommand(boolean forceSwitchTrack) {
		dismissUnsavedMixDialog();
		Intent new_intent = new Intent();
		new_intent.setAction(Constants.msrv_rec);
		new_intent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_prev);
		if (forceSwitchTrack) {
			new_intent.putExtra(Constants.msrv_force_prev_track, true);
		}
		sendServiceCommand(new_intent);
	}

	public void stop() {
		dismissUnsavedMixDialog();
		pendingServiceCommands.clear();
		if (!MusicService.isRunning()) return;
		Intent stopIntent = new Intent();
		stopIntent.setAction(Constants.msrv_rec);
		stopIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_stop);
		stopIntent.putExtra(Constants.msrv_hard_stop, true);
		AppBroadcast.send(TimidityActivity.this, stopIntent);
	}

	public void loop(int mode) {
		Intent loopIntent = new Intent();
		loopIntent.setAction(Constants.msrv_rec);
		loopIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_loop_mode);
		loopIntent.putExtra(Constants.msrv_loopmode, mode);
		sendServiceCommand(loopIntent);
	}

	public void shuffle(int mode) {
		Intent shuffleIntent = new Intent();
		shuffleIntent.setAction(Constants.msrv_rec);
		shuffleIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_shuf_mode);
		shuffleIntent.putExtra(Constants.msrv_shufmode, mode);
		sendServiceCommand(shuffleIntent);
	}

	public void seek(int time) {
		Intent seekIntent = new Intent();
		seekIntent.setAction(Constants.msrv_rec);
		seekIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_seek);
		seekIntent.putExtra(Constants.msrv_seektime, time);
		sendServiceCommand(seekIntent);
	}

	public void writeFile(String input, String output) {
		Intent writeWavIntent = new Intent();
		writeWavIntent.setAction(Constants.msrv_rec);
		writeWavIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_write_new);
		writeWavIntent.putExtra(Constants.msrv_infile, input);
		writeWavIntent.putExtra(Constants.msrv_outfile, output);
		AppBroadcast.send(TimidityActivity.this, writeWavIntent);
	}

	@SuppressLint("NewApi")
	@Override
	protected void onActivityResult(int requestCode, int resultCode, Intent data) {
		super.onActivityResult(requestCode, resultCode, data);
		if (requestCode == CREATE_WAV || requestCode == CREATE_CFG) {
			if (resultCode == RESULT_OK && data != null && data.getData() != null && exportSong != null) {
				if (requestCode == CREATE_WAV) {
					boolean sameActiveSong = exportCurrent && JNIHandler.isActive()
							&& (exportSong.equals(JNIHandler.currentSongPath) || exportSong.equals(currSongName));
					WavSaver writer = new WavSaver(this, exportSong, sameActiveSong,
							exportCurrent,
							exportCurrent ? exportSoloMask : 0L,
							exportCurrent ? exportMuteMask : 0L);
					special = writer;
					writer.writeDocument(data.getData());
				} else if ((exportSong.equals(JNIHandler.currentSongPath) || exportSong.equals(currSongName))
						&& JNIHandler.isActive()) {
					Intent save = new Intent(Constants.msrv_rec);
					save.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_save_cfg);
					save.putExtra(Constants.msrv_outfile, data.getData().toString());
					sendServiceCommand(save);
				}
			}
			exportSong = null;
			exportCurrent = false;
			exportSoloMask = 0L;
			exportMuteMask = 0L;
			return;
		}
		if (com.xperia64.timidityae.util.SoundfontVault.handleActivityResult(this, requestCode, resultCode, data)) {
			return;
		}
		if (com.xperia64.timidityae.util.MidiFolderVault.handleActivityResult(this, requestCode, resultCode, data)) {
			return;
		}
		if (com.xperia64.timidityae.util.SynthDeckFolderSetup.handleActivityResult(this, requestCode, resultCode, data)) {
			return;
		}
		if (batchExport != null && batchExport.onActivityResult(requestCode, resultCode, data)) {
			return;
		}
		// Check which request we're responding to
		if (requestCode == 1) {
			SettingsStorage.reloadSettings(this, getAssets());
			updateEngineToolbarSubtitle();
			if (playFrag != null) {
				playFrag.updateTelemetryChips();
			}
			boolean fileFilterChanged = oldShowHidden != SettingsStorage.showHiddenFiles
					|| oldShowVideos != SettingsStorage.showVideos
					|| oldNativeMedia != SettingsStorage.nativeMedia
					|| oldOnlyNative != SettingsStorage.onlyNative;
			oldShowHidden = SettingsStorage.showHiddenFiles;
			oldShowVideos = SettingsStorage.showVideos;
			oldNativeMedia = SettingsStorage.nativeMedia;
			oldOnlyNative = SettingsStorage.onlyNative;
			if (fileFilterChanged && fileFrag != null) {
				fileFrag.refresh();
			}
			if (oldTheme != SettingsStorage.theme
					|| oldDynColor != ThemeController.isDynamicColor(this)
					|| oldAmoled != ThemeController.isAmoled(this)
					|| Math.abs(oldFontScale - SettingsStorage.getAppFontScale(this)) > 0.005f
					|| oldPlist != SettingsStorage.enableDragNDrop) {
				Intent intent = new Intent(this, TimidityActivity.class);
				intent.putExtra("justtheme", true);
				intent.putExtra("needservice", false);
				intent.putExtra("fragmentpage", pageId(viewPager.getCurrentItem()));
				finish();
				startActivity(intent);
			}
		} else if (requestCode == 42) {
			if (resultCode == RESULT_OK && data != null && data.getData() != null) {
				Uri treeUri = data.getData();
				int takeFlags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
				if (takeFlags == 0) {
					takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
				}
				try {
					getContentResolver().takePersistableUriPermission(treeUri, takeFlags); DocumentFileUtils.docFileDevice = treeUri; SettingsStorage.prefs(this).edit().putString("doc_file_device_uri", treeUri.toString()).apply();
				} catch (SecurityException se) {
					Log.w("Timidity", "Failed to persist tree permission: " + treeUri, se);
				}
				// Persisted inside try block above only when takePersistableUriPermission succeeds.
				// (doc_file_device_uri persisted inside try block above)
			}
			initCallback2();
		}
	}

	private void updateEngineToolbarSubtitle() {
		if (mainToolbar == null) return;
		mainToolbar.setSubtitle(SettingsStorage.nativeMidi
				? getString(R.string.sett_nm)
				: com.xperia64.timidityae.synth.EngineManager.active(this).displayName());
	}

	public void readyForInit() {
		if (needInit)
			initCallback();
	}

	public void loadCfg() {
		String startDir = SettingsStorage.homeFolder;
		if (currSongName != null) {
			int slash = currSongName.lastIndexOf('/');
			if (slash > 0) startDir = currSongName.substring(0, slash);
		}
		new FileBrowserDialog().create(0, Globals.configFiles, this, this, getLayoutInflater(), true, startDir, getString(R.string.cfg_loaded));
	}

	public void loadCfg(String path) {
		Intent new_intent = new Intent();
		new_intent.setAction(Constants.msrv_rec);
		new_intent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_load_cfg);
		new_intent.putExtra(Constants.msrv_infile, path);
		AppBroadcast.send(TimidityActivity.this, new_intent);
	}

	@Override
	public void setItem(String path, int type) {
		loadCfg(path);
	}

	@Override
	public void write() {

	}

	@Override
	public void ignore() {

	}

	public void setLocalFinished(boolean yes) {
		if (special != null) {
			special.setLocalFinished(yes);
		}
	}

	private static final int CREATE_WAV = 2281, CREATE_CFG = 2282;
	private String exportSong;
	private boolean exportCurrent;
	private long exportSoloMask;
	private long exportMuteMask;
	private void createExportDocument(int request, String song, String ext, String type) {
		if (song == null || !Globals.isMidi(song)) return;
		String name = new File(song).getName();
		int dot = name.lastIndexOf('.');
		Intent picker = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type);
		picker.putExtra(Intent.EXTRA_TITLE, (dot > 0 ? name.substring(0, dot) : name) + ext);
		try { startActivityForResult(picker, request); } catch (android.content.ActivityNotFoundException e) { Toast.makeText(this, R.string.fb_no_picker, Toast.LENGTH_LONG).show(); }
	}
	public void dynExport(boolean whilePlaying) {
		String target = (whilePlaying && JNIHandler.isActive()
				&& JNIHandler.currentSongPath != null && !JNIHandler.currentSongPath.isEmpty())
				? JNIHandler.currentSongPath
				: currSongName;
		dynExport(target, whilePlaying);
	}
	public void dynExport(String filename, boolean whilePlaying) {
		exportSong = filename;
		exportCurrent = whilePlaying;
		if (whilePlaying && JNIHandler.isActive()) {
			exportSoloMask = JNIHandler.getChannelSoloMask();
			exportMuteMask = JNIHandler.getChannelUserMuteMask();
		} else {
			exportSoloMask = 0L;
			exportMuteMask = 0L;
		}
		createExportDocument(CREATE_WAV, filename, ".wav", "audio/wav");
	}
	public void saveCfg() {
		exportSong = (JNIHandler.isActive() && JNIHandler.currentSongPath != null && !JNIHandler.currentSongPath.isEmpty())
				? JNIHandler.currentSongPath : currSongName;
		if (JNIHandler.isActive()) createExportDocument(CREATE_CFG, exportSong,
				SettingsStorage.compressCfg ? ".tzf" : ".tcf", "application/octet-stream");
	}

	public void saveCfgPart2(String s1, String s2) {
		ConfigSaver cs = new ConfigSaver(this, currSongName);
		special = cs;
		cs.writeConfig(s1, s2);
	}

	/**
	 * Hosts the file browser in the tablet's left pane.
	 *
	 * The fragment manager restores this fragment itself when the activity is
	 * recreated, so only create and attach it while the container is empty.
	 */
	private void hostFileBrowserPane() {
		Fragment restored = getSupportFragmentManager().findFragmentById(R.id.browse_pane);
		if (restored instanceof FileBrowserFragment) {
			fileFrag = (FileBrowserFragment) restored;
		} else if (restored == null) {
			if (fileFrag == null || fileFrag.isAdded()) {
				fileFrag = FileBrowserFragment.create(fileFragDir == null ? SettingsStorage.homeFolder : fileFragDir);
				fileFragDir = null;
			}
			getSupportFragmentManager().beginTransaction()
					.replace(R.id.browse_pane, fileFrag).commitNowAllowingStateLoss();
		}
		View home = findViewById(R.id.pane_home);
		if (home != null) {
			home.setOnClickListener(new View.OnClickListener() {
				@Override
				public void onClick(View v) {
					if (fileFrag != null) fileFrag.goHome();
				}
			});
		}
		View refresh = findViewById(R.id.pane_refresh);
		if (refresh != null) {
			refresh.setOnClickListener(new View.OnClickListener() {
				@Override
				public void onClick(View v) {
					if (fileFrag != null) fileFrag.refresh();
				}
			});
		}
	}

	/**
	 * Maps a pager position to the historical page id: 0 = files, 1 = player,
	 * 2 = playlists. On tablets the file browser is a pane, so the pager starts
	 * at the player page.
	 */
	private int pageId(int pagerPosition) {
		return twoPane ? pagerPosition + 1 : pagerPosition;
	}

	/** Switches to a page by historical id; the tablet file pane is always shown. */
	public void chooseLibrarySongs(File target) {
        showPage(0,true);
        if (fileFrag!=null) fileFrag.beginSelection(target);
    }

    public void libraryChanged() {
        if (plistFrag!=null && plistFrag.getView()!=null)
            plistFrag.getPlaylists(plistFrag.isPlaylist ? plistFrag.plistName : null);
    }

    private void showPage(int page) {
		showPage(page, false);
	}

	private void showPage(int page, boolean smoothScroll) {
		if (twoPane && page == 0) return;
		int position = twoPane ? page - 1 : page;
		if (position >= 0) viewPager.setCurrentItem(position, smoothScroll);
	}

	public class TimidityFragmentPagerAdapter extends FragmentPagerAdapter {
		final String[] pages = twoPane
				? new String[]{getString(R.string.tab_player), getString(R.string.tab_playlists)}
				: new String[]{getString(R.string.tab_files), getString(R.string.tab_player),
				getString(R.string.tab_playlists)};

		TimidityFragmentPagerAdapter() {
			super(getSupportFragmentManager(), BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT);
		}

		@Override
		public int getCount() {
			return pages.length;
		}

		@Override
		public long getItemId(int position) {
			return pageId(position);
		}

		@Override
		public Fragment getItem(int position) {
			if (twoPane) {
				switch (position) {
					case 0:
						playFrag = PlayerFragment.create();
						return playFrag;
					case 1:
						plistFrag = PlaylistFragment.create(SettingsStorage.normalizeDir(SettingsStorage.dataFolder) + "playlists/");
						return plistFrag;
					default:
						return null;
				}
			}
			switch (position) {
				case 0:
					fileFrag = FileBrowserFragment.create(fileFragDir == null ? SettingsStorage.homeFolder : fileFragDir);
					fileFragDir = null;
					return fileFrag;
				case 1:
					playFrag = PlayerFragment.create();
					return playFrag;
				case 2:
					plistFrag = PlaylistFragment.create(SettingsStorage.normalizeDir(SettingsStorage.dataFolder) + "playlists/");
					return plistFrag;
				default:
					return null;
			}
		}

		@Override
		public CharSequence getPageTitle(int position) {
			return pages[position];
		}
	}
}
