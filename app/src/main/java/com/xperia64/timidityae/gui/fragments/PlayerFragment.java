/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.fragments;

import com.xperia64.timidityae.util.AppBroadcast;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;
import androidx.media3.common.util.UnstableApi;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.View.OnClickListener;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.AdapterView.OnItemSelectedListener;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.SeekBar.OnSeekBarChangeListener;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.MusicService;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.TimidityActivity;
import com.xperia64.timidityae.gui.StudioSeekBar;
import com.xperia64.timidityae.gui.dialogs.SoxEffectsDialog;
import com.xperia64.timidityae.gui.dialogs.FreeverbDialog;
import com.xperia64.timidityae.synth.EngineManager;
import com.xperia64.timidityae.synth.SynthesisEngine;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.DocumentFileUtils;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.MidiTitleLoader;
import com.xperia64.timidityae.util.MidiTitleReader;
import com.xperia64.timidityae.util.PlayerViewPolicy;
import com.xperia64.timidityae.util.SettingsStorage;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

@UnstableApi
@SuppressLint("Recycle")
public class PlayerFragment extends Fragment {

	//private boolean shouldAdvance = true;
	public int loopMode = 1;
	public int shuffleMode = 0;
	private boolean firstSelection;
	private boolean changingTime = false;
	//
	private TimidityActivity mActivity;
	//
	//private Random random = new Random(System.currentTimeMillis());
	// UI Elements
	private ImageButton previousButton;
	private ImageButton rewindButton;
	private ImageButton playButton;
	private ImageButton fastForwardButton;
	private ImageButton nextButton;
	private ImageButton shuffleButton;
	private ImageButton loopButton;
	private ImageButton stopButton;
	private ImageButton controlsButton;
	private SeekBar trackBar;
	private TextView songTitle;
	private TextView songFileName;
	private TextView songSubtitle;
	private TextView songStats;
	private LinearLayout songInfoRow;
	private TextView timeElapsed;
	private TextView timeCounter;
	private boolean stageExpanded;
	private int expandedStageMask;
	private TextView stageTitle, stageTime;
	private ImageButton stagePlayPause;
	private SeekBar stageProgress;

	// Stage controls & direct switcher
	private ImageButton soundfontQuickSwitchButton;
	private ImageButton playerOverflowButton;
	private TextView stageLatencyChip;
	private AlertDialog latencyDialog;
	private int lastRenderedLatencyMs = Integer.MIN_VALUE;
	private boolean lastRenderedLatencyBt = false;
	private boolean lastRenderedLatencyTrimmed = false;
	private TextView[] modePills;
	private TextView keyboardColumnsToggle;
	private android.widget.HorizontalScrollView stageSwitcherScroll;
	private com.xperia64.timidityae.gui.SwipeStageLayout midiContainer;
	private LyricFragment lyrical;
	private MeterFragment metery;
	private PianoRollFragment rollFrag;
	private SpectrumFragment specFrag;
	private int totalMinutes;
	private int totalSeconds;
	private int currMinutes;
	private int currSeconds;
	private int fragMode = PlayerViewPolicy.DEFAULT_MODE; // 1=Mixer, 2=Lyrics, 3=Meters, 4=PianoRoll, 5=Spectrum
	private int desiredFragMode = PlayerViewPolicy.DEFAULT_MODE;
	private int lastAppliedDefaultPref = PlayerViewPolicy.DEFAULT_MODE;


	private Runnable activeScrubCleanup;
	private boolean enabledControls = false;
	public boolean canEnablePlay = true;
	private boolean shouldUpdateSeekBar = false;
	private String lastKnownTitle;
	private int lastKnownDuration = 0;
	private static final String INFO_SEP = " \u00b7 ";

	public AlertDialog midiInfoDialog;
	private AlertDialog cfgConfirmDialog; private AlertDialog soxDialog;
	private TextView tempo;
	private TextView pitch;
	private SeekBar tempoSeek;
	private SeekBar pitchSeek;

	/** Real BPM for the MIDI options dialog. The engine reports
	 *  playbackTempo == 0 until the song's first tempo event, and the old
	 *  inline expression divided by it (audit G11). */
	private static int displayBpm() {
		return displayBpm(JNIHandler.playbackPercentage);
	}

	/** BPM for an arbitrary playback percentage (slider preview). */
	private static int displayBpm(int percentage) {
		final double usPerQuarter = JNIHandler.playbackTempo > 0 ? JNIHandler.playbackTempo : 500000.0; // 120 BPM default
		return (int) (500000.0 / usPerQuarter * 120.0 * percentage / 100.0 + 0.5);
	}

	//
	public static PlayerFragment create() {
		return new PlayerFragment();
	}

	@Override
	public void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		mActivity = (TimidityActivity) getActivity();
		if (savedInstanceState != null) {
			int savedExpandedMask = savedInstanceState.getInt("state_stage_expanded_mask", -1);
			boolean legacyExpanded = savedInstanceState.getBoolean("stage_expanded");
			fragMode = savedInstanceState.getInt("state_frag_mode", PlayerViewPolicy.DEFAULT_MODE);
			desiredFragMode = savedInstanceState.getInt("state_desired_frag_mode", fragMode);
			lastAppliedDefaultPref = savedInstanceState.getInt("state_last_default_pref",
					SettingsStorage.getDefaultPlayerViewPref(getContext()));
			loopMode = savedInstanceState.getInt("state_loop_mode", loopMode);
			shuffleMode = savedInstanceState.getInt("state_shuffle_mode", shuffleMode);
			lastKnownTitle = savedInstanceState.getString("state_song_title");
			lastKnownDuration = savedInstanceState.getInt("state_song_duration", 0);
			expandedStageMask = savedExpandedMask >= 0 ? savedExpandedMask : 0;
			if (savedExpandedMask < 0 && legacyExpanded) {
				expandedStageMask = withStageExpanded(expandedStageMask, fragMode, true);
			}
		} else {
			desiredFragMode = SettingsStorage.resolveDefaultPlayerView(getContext());
			lastAppliedDefaultPref = SettingsStorage.defaultPlayerView;
			fragMode = desiredFragMode;
			expandedStageMask = SettingsStorage.getExpandedStageMask(getContext());
		}
		if (desiredFragMode == PlayerViewPolicy.MODE_METERS && getContext() != null
				&& SettingsStorage.getMeterKeyboardMode(getContext())) {
			desiredFragMode = PlayerViewPolicy.MODE_KEYBOARD;
			if (fragMode == PlayerViewPolicy.MODE_METERS) fragMode = PlayerViewPolicy.MODE_KEYBOARD;
		}
		stageExpanded = isStageExpandedForMode(fragMode);
	}

	@Override
	public void onSaveInstanceState(Bundle outState) {
		super.onSaveInstanceState(outState);
		outState.putBoolean("stage_expanded", stageExpanded);
		outState.putInt("state_stage_expanded_mask", expandedStageMask);
		outState.putInt("state_frag_mode", fragMode);
		outState.putInt("state_desired_frag_mode", desiredFragMode);
		outState.putInt("state_last_default_pref", lastAppliedDefaultPref);
		outState.putInt("state_loop_mode", loopMode);
		outState.putInt("state_shuffle_mode", shuffleMode);
		if (lastKnownTitle != null) outState.putString("state_song_title", lastKnownTitle);
		outState.putInt("state_song_duration", lastKnownDuration);
	}

	@Override
	public void onResume() {
		super.onResume();
		if (getView() != null) applyModeStageExpansion();
		if (songTitle != null) songTitle.setSelected(true);
		if (songFileName != null) songFileName.setSelected(true);
		refreshSongTitle();
		updateLatencyChip(true);
		int currentDefaultPref = SettingsStorage.getDefaultPlayerViewPref(getContext());
		if (currentDefaultPref != lastAppliedDefaultPref) {
			lastAppliedDefaultPref = currentDefaultPref;
			desiredFragMode = SettingsStorage.resolveDefaultPlayerView(getContext());
			boolean isMidi = !JNIHandler.isActive()
					|| JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY;
			applyEffectiveInterface(isMidi);
		}
		if (JNIHandler.isActive()) {
			boolean paused = JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED;
			if (playButton != null) {
				setPlaybackIcon(paused ? R.drawable.ic_studio_play : R.drawable.ic_studio_pause);
				setPlaybackEnabled(true);
			}
			seekUpdation();
		} else if (playButton != null && ((lastKnownTitle != null && !lastKnownTitle.isEmpty())
				|| com.xperia64.timidityae.MusicService.hasRestorableQueue(getContext()))) {
			canEnablePlay = true;
			setPlaybackIcon(R.drawable.ic_studio_play);
			setPlaybackEnabled(true);
		}
		syncRepeatMarkers();
		updateControlsButtonIndicator();
	}

	@Override
	public void onPause() {
		cancelActiveScrub();
		seekHandler.removeCallbacks(seekbarUpdater);
		if (songTitle != null) songTitle.setSelected(false);
		if (songFileName != null) songFileName.setSelected(false);
		if (stageTitle != null) stageTitle.setSelected(false);
		super.onPause();
	}

	/** Shows the embedded MIDI title when available, otherwise the file/tag title. */
	private void refreshSongTitle() {
		final TextView titleView = songTitle;
		if (titleView == null) return;
		final TextView fileNameView = songFileName;
		String path = JNIHandler.currentSongPath;
		if ((path == null || path.isEmpty()) && mActivity != null) {
			path = mActivity.currSongName;
		}
		final String fallback = lastKnownTitle;
		final String key = path == null ? "" : path.trim();
		final String fileName = baseNameOf(key);
		titleView.setTag(key);
		titleView.setText(fallback != null && !fallback.isEmpty() ? fallback : " ");
		updateStageTitle();
		titleView.setSelected(true);
		if (fileNameView != null) {
			fileNameView.setText(fileName.isEmpty() ? " " : fileName);
			fileNameView.setVisibility(View.INVISIBLE);
			fileNameView.setSelected(false);
		}
		Context context = getContext();
		if (context == null || key.isEmpty() || !MidiTitleReader.isMidiPath(key)) return;
		MidiTitleLoader.request(context, key, title -> {
			if (songTitle != titleView || !key.equals(titleView.getTag())) return;
			String clean = MidiTitleReader.cleanTitle(title);
			if (clean != null) {
				titleView.setText(clean);
				String shownFile = fileName.isEmpty() ? fallback : fileName;
				if (fileNameView != null && shownFile != null && !shownFile.isEmpty()) {
					fileNameView.setText(shownFile);
					fileNameView.setVisibility(View.VISIBLE);
					fileNameView.setSelected(true);
				}
			} else {
				titleView.setText(fallback == null || fallback.isEmpty() ? " " : fallback);
				if (fileNameView != null) {
					fileNameView.setText(fileName.isEmpty() ? " " : fileName);
					fileNameView.setVisibility(View.INVISIBLE);
					fileNameView.setSelected(false);
				}
			}
			titleView.setSelected(true);
			updateStageTitle();
		});
	}

	private static String baseNameOf(String path) {
		if (path == null) return "";
		String clean = path.trim();
		int query = clean.indexOf('?');
		if (query >= 0) clean = clean.substring(0, query);
		int slash = Math.max(clean.lastIndexOf('/'), clean.lastIndexOf('\\'));
		return slash >= 0 ? clean.substring(slash + 1) : clean;
	}

	public void wakeActiveVisualizer() {
		if ((fragMode == PlayerViewPolicy.MODE_METERS || fragMode == PlayerViewPolicy.MODE_KEYBOARD)
				&& metery != null && metery.isAdded()) {
			metery.refreshMixerSummary();
			metery.wakeAnalyzer();
		} else if (fragMode == PlayerViewPolicy.MODE_SPECTRUM && specFrag != null && specFrag.isAdded()) {
			specFrag.wakeAnalyzer();
		} else if (fragMode == PlayerViewPolicy.MODE_PIANO_ROLL && rollFrag != null && rollFrag.isAdded()) {
			rollFrag.wakeFrameLoop();
		}
	}

	public void onTransportRewind() {
		canEnablePlay = true;
		if (playButton != null) playButton.setEnabled(true);
		if (trackBar != null) trackBar.setProgress(0);
		if (timeElapsed != null) timeElapsed.setText(R.string.player_zero_time);
		updateStageTime();
		wakeActiveVisualizer();
	}

	Handler seekHandler = new Handler(android.os.Looper.getMainLooper());
	Runnable seekbarUpdater = new Runnable() {

		@Override
		public void run() {
			seekUpdation();
		}
	};
	public void lyricUpdation() {
		/* The lyric view listens for engine events now; this only forces a
		 * redraw when the player becomes visible or playback restarts. */
		if (JNIHandler.isActive()
				&& JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY
				&& fragMode == 2 && lyrical != null) {
		lyrical.updateLyrics();
		}
	}

	public void seekUpdation() {
		if (JNIHandler.isActive() && isAdded() && getActivity() != null) {
			if ((JNIHandler.mediaBackendFormat != JNIHandler.MediaFormat.FMT_MEDIAPLAYER)) {
				android.media.AudioTrack track = JNIHandler.mAudioTrack;
				if (track != null) {
					if ((JNIHandler.exceptional & 1) != 0) {
						JNIHandler.exceptional &= ~1;
						Toast.makeText(getActivity(), "Error initializing AudioTrack. Try decreasing the buffer size.", Toast.LENGTH_LONG).show();
						canEnablePlay = true;
						if (mActivity != null) mActivity.stop();
					}
					try {
						if (!enabledControls && (track.getPlaybackHeadPosition() >= 500 || JNIHandler.currTime > 0)) {
							enabledControls = true;
							canEnablePlay = true;
							if (fastForwardButton != null) fastForwardButton.setEnabled(true);
							if (rewindButton != null) rewindButton.setEnabled(true);
							setSeekBarsEnabled(true);
							if (playButton != null) playButton.setEnabled(true);

						}
					} catch (Exception ignored) {}
				}
			} else {
				enabledControls = true;
				canEnablePlay = true;
				if (fastForwardButton != null) fastForwardButton.setEnabled(true);
				if (rewindButton != null) rewindButton.setEnabled(true);
				setSeekBarsEnabled(true);
				if (playButton != null) playButton.setEnabled(true);

			}
			// MeterFragment refreshes its summary on resume, song change, and user interaction.
			if (midiInfoDialog != null && midiInfoDialog.isShowing()) {
				if (tempo != null && (tempoSeek == null || !tempoSeek.isPressed()))
					tempo.setText(String.format(getResources().getString(R.string.mop_tempo), JNIHandler.playbackPercentage, displayBpm()));
				if (pitch != null && (pitchSeek == null || !pitchSeek.isPressed()))
					pitch.setText(String.format(getResources().getString(R.string.mop_pitch), ((JNIHandler.keyOffset > 0) ? "+" : "") + Integer.toString(JNIHandler.keyOffset)));
				if (tempoSeek != null && !tempoSeek.isPressed())
					tempoSeek.setProgress(Math.max(0, Math.min(150, JNIHandler.playbackPercentage - 50)));
				if (pitchSeek != null && !pitchSeek.isPressed())
					pitchSeek.setProgress(Math.max(0, Math.min(24, JNIHandler.keyOffset + 12)));
			}
			try {
				if (JNIHandler.mMediaPlayer != null && (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER) && JNIHandler.mMediaPlayer.isPlaying()) {
					JNIHandler.currTime = JNIHandler.mMediaPlayer.getCurrentPosition();
				}
			} catch (Exception ignored) {}
			final android.app.Activity act = getActivity();
			if (act != null && !changingTime) {
				shouldUpdateSeekBar = false;
				final int maxSnap = Math.max(0, JNIHandler.maxTime);
				final int currSnap = Math.max(0, JNIHandler.currTime);
				int totSec = maxSnap;
				int curSec = currSnap;
				if ((JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER)) {
					totSec /= 1000;
					curSec /= 1000;
				}
				if (totSec > 0 && curSec > totSec) {
					curSec = totSec;
				}
				final int tm = totSec / 60;
				final int ts = totSec % 60;
				final int cm = curSec / 60;
				final int cs = curSec % 60;
				totalMinutes = tm;
				totalSeconds = ts;
				currMinutes = cm;
				currSeconds = cs;
				act.runOnUiThread(new Runnable() {
					@Override
					public void run() {
						if (!isAdded() || trackBar == null || changingTime) return;
						trackBar.setMax(maxSnap);
						trackBar.setProgress(currSnap);
						syncRepeatMarkers();
						updateStageProgress(currSnap, maxSnap);
						if (mActivity != null) mActivity.updateMiniPlayerProgress(currSnap, maxSnap);
						if (timeElapsed != null) {
							setTextIfChanged(timeElapsed, String.format(Locale.US, "%d:%02d", cm, cs));
						}
						if (timeCounter != null) {
							setTextIfChanged(timeCounter, String.format(Locale.US, "%d:%02d", tm, ts));
						}
						updateStageTime();
						updateTelemetryChips();
						updateControlsButtonIndicator();
					}
				});
				seekHandler.removeCallbacks(seekbarUpdater);
				if (isResumed() && JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING) {
					seekHandler.postDelayed(seekbarUpdater, 500);
				}
			} else {
				shouldUpdateSeekBar = true;
			}
		}
	}

	private static void setTextIfChanged(TextView tv, CharSequence text) {
		if (tv == null) return;
		CharSequence next = text != null ? text : "";
		if (!android.text.TextUtils.equals(tv.getText(), next)) {
			tv.setText(next);
		}
	}

	public void updateTelemetryChips() {
		if (!isAdded() || getContext() == null) return;
		String sf = com.xperia64.timidityae.util.SoundfontVault.activeSummary(getContext());
		String sourceText = null;
		String statsText = null;
		boolean isMidiEngine = JNIHandler.isActive()
				&& JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY;
		if (isMidiEngine) {
			int pct = JNIHandler.playbackPercentage > 0 ? JNIHandler.playbackPercentage : 100;
			String bpm = displayBpm() + " BPM" + (pct != 100 ? " (" + pct + "%)" : "");
			int k = JNIHandler.keyOffset;
			String keyStr = getString(R.string.chip_key, (k > 0 ? "+" : "") + k);
			boolean hasSource = sf != null && !sf.isEmpty();
			sourceText = hasSource ? sf : "";
			String stats = bpm + INFO_SEP + keyStr;
			statsText = hasSource ? INFO_SEP + stats : stats;
		} else if (JNIHandler.isActive() && JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER) {
			boolean isMidiFile = Globals.isTimidityRenderable(JNIHandler.currentSongPath);
			sourceText = getString(isMidiFile ? R.string.sett_nm : R.string.sett_sox_use);
		} else if (JNIHandler.isActive() && JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_SOX) {
			sourceText = getString(R.string.sett_sox);
		} else {
			sourceText = SettingsStorage.nativeMidi ? getString(R.string.sett_nm) : sf;
		}
		if (songSubtitle != null) {
			boolean showSource = sourceText != null && !sourceText.isEmpty();
			songSubtitle.setVisibility(showSource ? View.VISIBLE : View.GONE);
			setTextIfChanged(songSubtitle, showSource ? sourceText : "");
		}
		if (songStats != null) {
			boolean showStats = statsText != null && !statsText.isEmpty();
			songStats.setVisibility(showStats ? View.VISIBLE : View.GONE);
			setTextIfChanged(songStats, showStats ? statsText : "");
		}
		fitSongInfoRow();
		updateLatencyChip(false);
	}

	private void updateLatencyChip(boolean force) {
		if (stageLatencyChip == null || !isAdded() || getContext() == null) return;
		com.xperia64.timidityae.synth.AudioLatencyMonitor.Snapshot snap =
				com.xperia64.timidityae.gui.dialogs.AudioLatencyCalibrationDialog.sampleSafe(getContext());
		int offset = com.xperia64.timidityae.gui.dialogs.AudioLatencyCalibrationDialog.readUserOffsetMs(
				getContext(), snap.isBluetooth);
		int effectiveMs = com.xperia64.timidityae.synth.AudioLatencyMonitor.calibratedLatency(snap, offset);
		boolean trimmed = offset != 0;
		if (!force && effectiveMs == lastRenderedLatencyMs
				&& snap.isBluetooth == lastRenderedLatencyBt
				&& trimmed == lastRenderedLatencyTrimmed) {
			return;
		}
		lastRenderedLatencyMs = effectiveMs;
		lastRenderedLatencyBt = snap.isBluetooth;
		lastRenderedLatencyTrimmed = trimmed;
		stageLatencyChip.setSelected(snap.isBluetooth || trimmed);
		stageLatencyChip.setText(getString(
				snap.isBluetooth ? R.string.piano_latency_chip_bt : R.string.piano_latency_chip_local,
				effectiveMs));
	}

	/**
	 * Reserve the BPM/Key width first, then middle-ellipsize only the CFG/source
	 * name when it does not fit on the same centered line.
	 */
	private void fitSongInfoRow() {
		fitSongInfoRow(songInfoRow, songSubtitle, songStats);
	}

	static void fitSongInfoRow(LinearLayout infoRow, TextView source, TextView stats) {
		if (infoRow == null || source == null || stats == null) return;
		int rowWidth = infoRow.getWidth() - infoRow.getPaddingLeft() - infoRow.getPaddingRight();
		if (rowWidth <= 0) return;
		int statsWidth = 0;
		if (stats.getVisibility() == View.VISIBLE) {
			CharSequence text = stats.getText();
			if (text != null && text.length() > 0) {
				statsWidth = (int) Math.ceil(stats.getPaint().measureText(text.toString())) + 1;
			}
		}
		int sourceMax = Math.max(1, rowWidth - statsWidth);
		if (source.getMaxWidth() != sourceMax) source.setMaxWidth(sourceMax);
	}

	public void refreshMixerSummary() {
		if (metery != null && isAdded()) {
			metery.refreshMixerSummary();
		}
	}



	private void syncModePills() {
		if (modePills == null) return;
		// modePills order: [0:Roll(4), 1:Meters(3), 2:Keyboard(6), 3:FFT(5), 4:Lyrics(2)]
		final int[] modeForPill = {4, 3, 6, 5, 2};
		boolean isMidi = !JNIHandler.isActive()
				|| JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY;
		TextView selectedPill = null;
		for (int i = 0; i < modePills.length; i++) {
			if (modePills[i] != null) {
				boolean sel = (fragMode == modeForPill[i]);
				boolean available = isMidi || modeForPill[i] == PlayerViewPolicy.NON_MIDI_FALLBACK;
				modePills[i].setSelected(sel);
				modePills[i].setEnabled(available);
				modePills[i].setAlpha(available ? 1.0f : 0.38f);
				if (sel) selectedPill = modePills[i];
			}
		}
		if (selectedPill != null && stageSwitcherScroll != null) {
			final TextView target = selectedPill;
			stageSwitcherScroll.post(() -> {
				if (stageSwitcherScroll == null) return;
				int scrollX = Math.max(0, target.getLeft() - (stageSwitcherScroll.getWidth() - target.getWidth()) / 2);
				stageSwitcherScroll.smoothScrollTo(scrollX, 0);
			});
		}
		syncTopBarControls();
	}

	private void syncTopBarControls() {
		if (keyboardColumnsToggle == null) return;
		boolean keyboardStage = fragMode == PlayerViewPolicy.MODE_KEYBOARD;
		keyboardColumnsToggle.setVisibility(keyboardStage ? View.VISIBLE : View.GONE);
		if (!keyboardStage) return;
		Context context = getContext();
		int columns = metery != null && metery.getView() != null
				? metery.getGridColumns()
				: context != null ? SettingsStorage.getChannelGridColumns(context, true) : 1;
		String label = getString(columns == 1 ? R.string.mixer_columns_one : R.string.mixer_columns_two);
		keyboardColumnsToggle.setText(label);
		keyboardColumnsToggle.setContentDescription(
				getString(R.string.keyboard_columns_toggle_desc, label));
	}

	private void updateLoopButtonIcon() {
		if (loopButton == null || getContext() == null) return;
		int primary = com.google.android.material.color.MaterialColors.getColor(
				loopButton, com.google.android.material.R.attr.colorPrimary, Color.WHITE);
		int muted = com.google.android.material.color.MaterialColors.getColor(
				loopButton, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY);
		int labelRes;
		switch (loopMode) {
			case 0:
				loopButton.setImageResource(R.drawable.ic_studio_repeat);
				loopButton.setImageTintList(android.content.res.ColorStateList.valueOf(muted));
				loopButton.setAlpha(0.45f);
				labelRes = R.string.repeat_mode_off;
				break;
			case 2:
				loopButton.setImageResource(R.drawable.ic_studio_repeat_one);
				loopButton.setImageTintList(android.content.res.ColorStateList.valueOf(primary));
				loopButton.setAlpha(1.0f);
				labelRes = R.string.repeat_mode_one;
				break;
			case 1:
			default:
				loopButton.setImageResource(R.drawable.ic_studio_repeat);
				loopButton.setImageTintList(android.content.res.ColorStateList.valueOf(primary));
				loopButton.setAlpha(1.0f);
				labelRes = R.string.repeat_mode_all;
				break;
		}
		String label = getString(labelRes);
		loopButton.setContentDescription(label);
	}

	private void updateShuffleButtonIcon() {
		if (shuffleButton == null || getContext() == null) return;
		int primary = com.google.android.material.color.MaterialColors.getColor(
				shuffleButton, com.google.android.material.R.attr.colorPrimary, Color.WHITE);
		int muted = com.google.android.material.color.MaterialColors.getColor(
				shuffleButton, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY);
		int labelRes;
		if (shuffleMode == 0) {
			shuffleButton.setImageResource(R.drawable.ic_studio_shuffle);
			shuffleButton.setImageTintList(android.content.res.ColorStateList.valueOf(muted));
			shuffleButton.setAlpha(0.45f);
			labelRes = R.string.shuffle_mode_off;
		} else if (shuffleMode == 1) {
			shuffleButton.setImageResource(R.drawable.ic_studio_shuffle);
			shuffleButton.setImageTintList(android.content.res.ColorStateList.valueOf(primary));
			shuffleButton.setAlpha(1.0f);
			labelRes = R.string.shuffle_mode_list;
		} else {
			shuffleButton.setImageResource(R.drawable.ic_studio_shuffle_random);
			shuffleButton.setImageTintList(android.content.res.ColorStateList.valueOf(primary));
			shuffleButton.setAlpha(1.0f);
			labelRes = R.string.shuffle_mode_random;
		}
		String label = getString(labelRes);
		shuffleButton.setContentDescription(label);
		androidx.appcompat.widget.TooltipCompat.setTooltipText(shuffleButton, label);
	}


	@Override
	public void onAttach(Context activity) {
		super.onAttach(activity);
		if (activity instanceof TimidityActivity) {
			mActivity = (TimidityActivity) activity;
		}
	}

	@Override
	public void onDetach() {
		mActivity = null;
		super.onDetach();
	}

	@Override
	public void onStart() {
		super.onStart();
		if ((Globals.shouldRestore || JNIHandler.isActive()
				|| (com.xperia64.timidityae.MusicService.isRunning()
						&& com.xperia64.timidityae.MusicService.hasRestorableQueue(getContext()))) && getActivity() != null) {
			Intent new_intent = new Intent();
			new_intent.setAction(Constants.msrv_rec);
			new_intent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_get_info);
			AppBroadcast.send(getActivity(), new_intent);
		}
	}

	@Override
	public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
		View v = inflater.inflate(R.layout.player, container, false);
		previousButton = v.findViewById(R.id.previousButton);
		rewindButton = v.findViewById(R.id.rewindButton);
		playButton = v.findViewById(R.id.playButton);
		fastForwardButton = v.findViewById(R.id.fastForwardButton);
		nextButton = v.findViewById(R.id.nextButton);
		shuffleButton = v.findViewById(R.id.shuffleButton);
		loopButton = v.findViewById(R.id.loopButton);
		stopButton = v.findViewById(R.id.stopButton);
		controlsButton = v.findViewById(R.id.controlsButton);
		trackBar = v.findViewById(R.id.seekBar);
		songTitle = v.findViewById(R.id.songTitle);
		songFileName = v.findViewById(R.id.songFileName);
		songSubtitle = v.findViewById(R.id.songSubtitle);
		songStats = v.findViewById(R.id.songStats);
		songInfoRow = v.findViewById(R.id.songInfoRow);
		if (songInfoRow != null) {
			songInfoRow.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> fitSongInfoRow());
		}
		timeElapsed = v.findViewById(R.id.timeElapsed);
		timeCounter = v.findViewById(R.id.timeCount);
		soundfontQuickSwitchButton = v.findViewById(R.id.soundfontQuickSwitchButton);
		playerOverflowButton = v.findViewById(R.id.playerOverflowButton);
		stageLatencyChip = v.findViewById(R.id.stageLatencyChip);
		stageTitle = v.findViewById(R.id.stageTitle);
		stageTime = v.findViewById(R.id.stageTime);
		stagePlayPause = v.findViewById(R.id.stagePlayPause);
		stageProgress = v.findViewById(R.id.stageProgress);
		stageSwitcherScroll = v.findViewById(R.id.stageSwitcherScroll);
		midiContainer = v.findViewById(R.id.midiContainer);
		if (midiContainer != null) {
			midiContainer.setOnStageSwipeListener(this::stepInterface);
		}
		modePills = new TextView[]{
				v.findViewById(R.id.modeRoll),
				v.findViewById(R.id.modeMeters),
				v.findViewById(R.id.modeKeyboard),
				v.findViewById(R.id.modeSpectrum),
				v.findViewById(R.id.modeLyrics)
		};
		keyboardColumnsToggle = v.findViewById(R.id.keyboardColumnsToggle);
		return v;
	}

	@Override
	public void onDestroyView() {
		cancelActiveScrub();
		seekHandler.removeCallbacksAndMessages(null);
		if (midiInfoDialog != null && midiInfoDialog.isShowing()) {
			try { midiInfoDialog.dismiss(); } catch (Exception ignored) {}
		}
		midiInfoDialog = null;
		if (cfgConfirmDialog != null && cfgConfirmDialog.isShowing()) {
			try { cfgConfirmDialog.dismiss(); } catch (Exception ignored) {}
		}
		cfgConfirmDialog = null; if (soxDialog != null && soxDialog.isShowing()) { try { soxDialog.dismiss(); } catch (Exception ignored) {} } soxDialog = null;
		if (latencyDialog != null && latencyDialog.isShowing()) {
			try { latencyDialog.dismiss(); } catch (Exception ignored) {}
		}
		latencyDialog = null;
		lastRenderedLatencyMs = Integer.MIN_VALUE;
		if (midiContainer != null) {
			midiContainer.setOnStageSwipeListener(null);
		}
		previousButton = null;
		rewindButton = null;
		playButton = null;
		fastForwardButton = null;
		nextButton = null;
		shuffleButton = null;
		loopButton = null;
		stopButton = null;
		controlsButton = null;
		trackBar = null;
		songTitle = null;
		songFileName = null;
		songSubtitle = null;
		songStats = null;
		songInfoRow = null;
		timeElapsed = null;
		timeCounter = null;
		stageTitle = null;
		stageTime = null;
		stagePlayPause = null;
		stageProgress = null;
		soundfontQuickSwitchButton = null;
		playerOverflowButton = null;
		stageLatencyChip = null;
		stageSwitcherScroll = null;
		midiContainer = null;
		modePills = null;
		keyboardColumnsToggle = null;
		lyrical = null;
		metery = null;
		rollFrag = null;
		specFrag = null;
		tempo = null;
		pitch = null;
		tempoSeek = null;
		pitchSeek = null;
		super.onDestroyView();
	}

	public void pauseStop(boolean cmd, final boolean arg) { if (!cmd) cancelActiveScrub();
		final android.app.Activity act = getActivity();
		if (act == null) return;
		if (cmd) {
			if (arg) seekHandler.removeCallbacks(seekbarUpdater);
			act.runOnUiThread(new Runnable() {
				@Override
				public void run() {
					if (!isAdded()) return;
					if (playButton != null) {
						setPlaybackIcon(arg ? R.drawable.ic_studio_play : R.drawable.ic_studio_pause);
						setPlaybackEnabled(true);
					}
					if (!arg && isResumed()) {
						seekUpdation();
					}
					wakeActiveVisualizer();
					if (mActivity != null) mActivity.updateMiniPlayerState(!arg);
				}
			});
		} else {
			seekHandler.removeCallbacks(seekbarUpdater);
			act.runOnUiThread(new Runnable() {
				@Override
				public void run() {
					if (!isAdded()) return;
					if (trackBar != null) {
						trackBar.setProgress(0);
						trackBar.setMax(0);
					}
					setSeekBarsEnabled(false);
					syncRepeatMarkers();
					updateStageProgress(0, 0);
					if (mActivity != null) mActivity.updateMiniPlayerProgress(0, 0);
					if (timeElapsed != null) timeElapsed.setText(R.string.player_zero_time);
					if (timeCounter != null) timeCounter.setText(R.string.player_zero_time);
					updateStageTime();
					if (rewindButton != null) rewindButton.setEnabled(false);
					if (fastForwardButton != null) fastForwardButton.setEnabled(false);
					if (playButton != null) {
						if (canEnablePlay) setPlaybackEnabled(true);
						setPlaybackIcon(R.drawable.ic_studio_play);
					}
					updateTelemetryChips();
					updateControlsButtonIndicator();
					refreshMixerSummary();
					wakeActiveVisualizer();
					if (mActivity != null) mActivity.updateMiniPlayerState(false);
				}
			});
		}
	}

	@SuppressLint("Recycle")
	private void setPlaybackIcon(int icon) {
		playButton.setImageResource(icon);
		if (stagePlayPause != null) stagePlayPause.setImageResource(icon);
	}

	private void setPlaybackEnabled(boolean enabled) {
		if (playButton != null) playButton.setEnabled(enabled);
		if (stagePlayPause != null) {
			stagePlayPause.setEnabled(enabled);
			stagePlayPause.setAlpha(enabled ? 1.0f : 0.4f);
		}
	}

	private void setSeekBarsEnabled(boolean enabled) {
		if (trackBar != null) trackBar.setEnabled(enabled);
		if (stageProgress != null) stageProgress.setEnabled(enabled);
	}

	private void updateStageProgress(int current, int max) {
		if (stageProgress == null) return;
		if (max > 0) {
			if (stageProgress.getMax() != max) stageProgress.setMax(max);
			int clamped = Math.max(0, Math.min(max, current));
			if (stageProgress.getProgress() != clamped) stageProgress.setProgress(clamped);
		} else {
			if (stageProgress.getMax() != 1000) stageProgress.setMax(1000);
			if (stageProgress.getProgress() != 0) stageProgress.setProgress(0);
		}
	}

	public void syncRepeatMarkers() {
		int rs = MusicService.repeatStart();
		int re = MusicService.repeatEnd();
		if (trackBar instanceof StudioSeekBar) {
			((StudioSeekBar) trackBar).setRepeatRange(rs, re);
		}
		if (stageProgress instanceof StudioSeekBar) {
			((StudioSeekBar) stageProgress).setRepeatRange(rs, re);
		}
	}

	private void updateControlsButtonIndicator() {
		if (controlsButton == null || getContext() == null) return;
		boolean modified = false;
		if (JNIHandler.isActive() && JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY) {
			modified = (JNIHandler.playbackPercentage > 0 && JNIHandler.playbackPercentage != 100)
					|| JNIHandler.keyOffset != 0
					|| JNIHandler.freeverbReturn(getContext()) != 100;
		} else if (JNIHandler.isActive() && JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_SOX) {
			modified = SettingsStorage.soxEffStr != null && !SettingsStorage.soxEffStr.trim().isEmpty();
		}
		int tint = com.google.android.material.color.MaterialColors.getColor(
				controlsButton,
				modified ? com.google.android.material.R.attr.colorPrimary
						: com.google.android.material.R.attr.colorOnSurfaceVariant,
				Color.GRAY);
		controlsButton.setImageTintList(android.content.res.ColorStateList.valueOf(tint));
	}

	private void updateStageTitle() {
		if (!stageExpanded || stageTitle == null) return;
		CharSequence title = songTitle.getText();
		boolean blank = title == null || title.toString().trim().isEmpty();
		setTextIfChanged(stageTitle, blank ? getString(R.string.app_name) : title);
	}

	private void updateStageTime() {
		if (stageExpanded && stageTime != null) {
			setTextIfChanged(stageTime, timeElapsed.getText() + " / " + timeCounter.getText());
		}
	}

	public boolean collapseStage() {
		if (!stageExpanded) return false;
		setStageExpanded(false);
		return true;
	}

	private void setStageExpanded(boolean expanded) {
		expandedStageMask = withStageExpanded(expandedStageMask, fragMode, expanded);
		SettingsStorage.setExpandedStageMask(getContext(), expandedStageMask);
		applyModeStageExpansion();
	}

	private void applyModeStageExpansion() {
		stageExpanded = isStageExpandedForMode(fragMode);
		View root = getView();
		if (root != null) {
			cancelActiveScrub();
			applyStageLayout(root, stageExpanded);
			if (stageTitle != null) stageTitle.setSelected(stageExpanded);
			if (!stageExpanded) syncModePills();
			updateStageTitle();
			updateStageTime();
			if (trackBar != null && stageProgress != null) {
				stageProgress.setEnabled(trackBar.isEnabled());
				updateStageProgress(trackBar.getProgress(), trackBar.getMax());
			}
			syncRepeatMarkers();
		}
		if (mActivity != null) mActivity.setStageExpanded(stageExpanded);
	}

	private boolean isStageExpandedForMode(int mode) {
		return isStageExpanded(expandedStageMask, mode);
	}

	static boolean isStageExpanded(int mask, int mode) {
		return mode >= 0 && mode < 31 && (mask & (1 << mode)) != 0;
	}

	static int withStageExpanded(int mask, int mode, boolean expanded) {
		if (mode < 0 || mode >= 31) return mask;
		int bit = 1 << mode;
		return expanded ? (mask | bit) : (mask & ~bit);
	}

	static void applyStageLayout(View root, boolean expanded) {
		int normal = expanded ? View.GONE : View.VISIBLE;
		ImageButton toggle = root.findViewById(R.id.expandStage);
		if (toggle != null) {
			toggle.setImageResource(expanded ? R.drawable.ic_stage_restore : R.drawable.ic_stage_expand);
			String label = root.getResources().getString(expanded ? R.string.stage_restore : R.string.stage_expand);
			toggle.setContentDescription(label);
			androidx.appcompat.widget.TooltipCompat.setTooltipText(toggle, label);
		}
		ImageButton restore = root.findViewById(R.id.stageRestore);
		if (restore != null) {
			String restoreLabel = root.getResources().getString(R.string.stage_restore);
			restore.setContentDescription(restoreLabel);
			androidx.appcompat.widget.TooltipCompat.setTooltipText(restore, restoreLabel);
		}
		root.findViewById(R.id.stageSwitcherScroll).setVisibility(View.VISIBLE);
		root.findViewById(R.id.stagePlaybackStrip).setVisibility(expanded ? View.VISIBLE : View.GONE);
		View side = root.findViewById(R.id.playerSidePanel);
		if (side != null) {
			side.setVisibility(normal);
		} else {
			root.findViewById(R.id.textWorkaround).setVisibility(normal);
			root.findViewById(R.id.timeRow).setVisibility(normal);
			View console = root.findViewById(R.id.transportConsole);
			if (console != null) {
				console.setVisibility(normal);
			} else {
				root.findViewById(R.id.transportControlsRow).setVisibility(normal);
				View util = root.findViewById(R.id.utilityControlsRow);
				if (util != null) util.setVisibility(normal);
			}
		}
	}

	@Override
	public void onViewCreated(View view, Bundle savedInstanceState) {
		super.onViewCreated(view, savedInstanceState);
		View expandBtn = view.findViewById(R.id.expandStage);
		if (expandBtn != null) {
			expandBtn.setOnClickListener(v -> {
				v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				setStageExpanded(!stageExpanded);
			});
		}
		View restoreBtn = view.findViewById(R.id.stageRestore);
		if (restoreBtn != null) {
			restoreBtn.setOnClickListener(v -> {
				v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				setStageExpanded(false);
			});
		}
		view.findViewById(R.id.stagePrevious).setOnClickListener(v -> previousButton.performClick());
		view.findViewById(R.id.stageNext).setOnClickListener(v -> nextButton.performClick());
		stagePlayPause.setOnClickListener(v -> {
			if (playButton.isEnabled()) playButton.performClick();
		});
		applyStageLayout(view, stageExpanded);
		if (songTitle != null) {
			if (lastKnownTitle != null && !lastKnownTitle.isEmpty()) {
				songTitle.setText(lastKnownTitle);
			}
			songTitle.setSelected(true);
		}
		refreshSongTitle();
		if (playButton != null && !JNIHandler.isActive()
				&& ((lastKnownTitle != null && !lastKnownTitle.isEmpty())
						|| com.xperia64.timidityae.MusicService.hasRestorableQueue(getContext()))) {
			canEnablePlay = true;
			setPlaybackIcon(R.drawable.ic_studio_play);
			playButton.setEnabled(true);
		}
		if (trackBar != null && lastKnownDuration > 0) {
			int pos = Math.max(0, JNIHandler.currTime);
			trackBar.setMax(lastKnownDuration);
			trackBar.setProgress(pos);
			updateTimeLabels(pos, lastKnownDuration);
		}
		boolean isMidi = !JNIHandler.isActive()
				|| JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY;
		applyEffectiveInterface(isMidi);
		updateTelemetryChips();
		updateLoopButtonIcon();
		updateShuffleButtonIcon();

		final int[] modeForPill = {4, 3, 6, 5, 2};
		if (modePills != null) {
			for (int i = 0; i < modePills.length; i++) {
				final int targetMode = modeForPill[i];
				if (modePills[i] != null) {
					modePills[i].setOnClickListener(new OnClickListener() {
						@Override
						public void onClick(View v) {
							v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
							setInterface(targetMode);
						}
					});
				}
			}
		}
		if (stageLatencyChip != null) {
			stageLatencyChip.setOnClickListener(v -> {
				v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				if (!isAdded() || getActivity() == null) return;
				if (latencyDialog != null && latencyDialog.isShowing()) {
					try { latencyDialog.dismiss(); } catch (Exception ignored) {}
				}
				latencyDialog = com.xperia64.timidityae.gui.dialogs.AudioLatencyCalibrationDialog.show(
						getActivity(), () -> {
							updateLatencyChip(true);
							if (rollFrag != null) rollFrag.onLatencyOffsetChanged();
							wakeActiveVisualizer();
						});
			});
			updateLatencyChip(true);
		}
		if (keyboardColumnsToggle != null) {
			keyboardColumnsToggle.setOnClickListener(new OnClickListener() {
				@Override
				public void onClick(View v) {
					if (fragMode != PlayerViewPolicy.MODE_KEYBOARD || metery == null) return;
					if (!metery.isAdded() || metery.getView() == null) return;
					metery.toggleGridColumns();
					syncTopBarControls();
				}
			});
		}
		OnClickListener openControls = new OnClickListener() {
			@Override
			public void onClick(View v) {
				v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				if (JNIHandler.isActive()) {
					if (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY) {
						showMidiDialog();
					} else if (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_SOX) {
						showSoxDialog();
					} else if (getContext() != null) {
						Toast.makeText(getContext(), R.string.controls_idle_hint, Toast.LENGTH_SHORT).show();
					}
				} else if (getContext() != null) {
					Toast.makeText(getContext(), R.string.controls_idle_hint, Toast.LENGTH_SHORT).show();
				}
			}
		};
		if (controlsButton != null) controlsButton.setOnClickListener(openControls);
		if (playerOverflowButton != null) {
			playerOverflowButton.setOnClickListener(new OnClickListener() {
				@Override
				public void onClick(View v) {
					if (mActivity != null) mActivity.showPlayerOverflowMenu(v);
				}
			});
		}
		if (soundfontQuickSwitchButton != null) {
			androidx.appcompat.widget.TooltipCompat.setTooltipText(
					soundfontQuickSwitchButton, getString(R.string.player_switch_soundfont));
			soundfontQuickSwitchButton.setOnClickListener(new OnClickListener() {
				@Override
				public void onClick(View v) {
					if (mActivity != null) mActivity.showQuickSoundfontPicker();
				}
			});
		}
		if (songSubtitle != null) {
			androidx.appcompat.widget.TooltipCompat.setTooltipText(
					songSubtitle, getString(R.string.player_switch_soundfont));
			songSubtitle.setOnClickListener(new OnClickListener() {
				@Override
				public void onClick(View v) {
					if (mActivity != null) mActivity.showQuickSoundfontPicker();
				}
			});
		}

		previousButton.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View arg0) {
				if (mActivity != null) mActivity.prev();
			}
		});
		rewindButton.setEnabled(false);
		bindScrubButton(rewindButton, -1);
		boolean canResumeIdle = !JNIHandler.isActive()
				&& ((lastKnownTitle != null && !lastKnownTitle.isEmpty())
						|| com.xperia64.timidityae.MusicService.hasRestorableQueue(getContext()));
		playButton.setEnabled(canResumeIdle); // >
		playButton.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View arg0) {
				arg0.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
				if (JNIHandler.isActive()) {
					if (mActivity != null) mActivity.pause();
				} else {
					setPlaybackEnabled(false);
					if (mActivity != null) mActivity.play();
				}
			}
		});
		fastForwardButton.setEnabled(false);
		bindScrubButton(fastForwardButton, 1);
		nextButton.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View arg0) {
				if (mActivity != null) mActivity.next();
			}
		});
		shuffleButton.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View arg0) {
				if (mActivity == null) return;
				arg0.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				if (++shuffleMode > 2) shuffleMode = 0;
				updateShuffleButtonIcon();
				mActivity.shuffle(shuffleMode);
			}
		});
		loopButton.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(final View arg0) {
				if (mActivity == null) return;
				arg0.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				if (++loopMode > 2) loopMode = 0;
				updateLoopButtonIcon();
				mActivity.loop(loopMode);
			}
		});
		stopButton.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View arg0) {
				canEnablePlay = true;
				if (mActivity != null) mActivity.stop();
			}
		});
		setSeekBarsEnabled(false);
		OnSeekBarChangeListener seekListener = new OnSeekBarChangeListener() {
			@Override
			public void onProgressChanged(SeekBar arg0, int arg1, boolean arg2) {
				if (arg2) {
					if (arg0.isEnabled() && JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER) {
						if (mActivity != null) mActivity.seek(arg1);
						wakeActiveVisualizer();
					}
					if (arg0 == stageProgress && trackBar != null && trackBar.getMax() > 0) {
						trackBar.setProgress(Math.max(0, Math.min(trackBar.getMax(), arg1)));
					}
					updateTimeLabels(arg1, arg0.getMax());
				}
			}

			@Override
			public void onStartTrackingTouch(SeekBar arg0) {
				changingTime = true;
			}

			@Override
			public void onStopTrackingTouch(SeekBar arg0) {
				changingTime = false;
				if (JNIHandler.mediaBackendFormat != JNIHandler.MediaFormat.FMT_MEDIAPLAYER) {
					commitSeek(arg0.getProgress());
				} else if (shouldUpdateSeekBar) {
					seekUpdation();
				}
			}

		};
		trackBar.setOnSeekBarChangeListener(seekListener);
		trackBar.setIndeterminate(false);
		if (stageProgress != null) {
			stageProgress.setOnSeekBarChangeListener(seekListener);
			stageProgress.setIndeterminate(false);
		}
	}

	public static int computeStepSeekTarget(int current, int max, int direction, int stepSeconds, boolean isMediaPlayer) {
		int unit = isMediaPlayer ? 1000 : 1;
		long next = (long) current + (long) direction * stepSeconds * unit;
		if (next < 0L) return 0;
		if (max > 0 && next > max) return max;
		return (int) next;
	}

	private void cancelActiveScrub() {
		if (activeScrubCleanup != null) {
			activeScrubCleanup.run();
			activeScrubCleanup = null;
		}
		changingTime = false;
	}

	private void updateTimeLabels(int progress, int max) {
		totalSeconds = Math.max(0, max);
		currSeconds = Math.max(0, progress);
		if (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER) {
			totalSeconds /= 1000;
			currSeconds /= 1000;
		}
		if (totalSeconds > 0 && currSeconds > totalSeconds) {
			currSeconds = totalSeconds;
		}
		totalMinutes = totalSeconds / 60;
		totalSeconds %= 60;
		currMinutes = currSeconds / 60;
		currSeconds %= 60;
		if (timeElapsed != null) {
			setTextIfChanged(timeElapsed, String.format(Locale.US, "%d:%02d", currMinutes, currSeconds));
		}
		if (timeCounter != null) {
			setTextIfChanged(timeCounter, String.format(Locale.US, "%d:%02d", totalMinutes, totalSeconds));
		}
		updateStageTime();
		updateStageProgress(progress, max);
	}

	private void commitSeek(int target) {
		if (trackBar == null || mActivity == null) return;
		int max = Math.max(0, trackBar.getMax());
		int clamped = max > 0 ? Math.max(0, Math.min(max, target)) : Math.max(0, target);
		trackBar.setProgress(clamped);
		updateTimeLabels(clamped, max);
		JNIHandler.currTime = clamped;
		mActivity.seek(clamped);
		wakeActiveVisualizer();
		seekHandler.removeCallbacks(seekbarUpdater);
		if (isResumed() && JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING) {
			seekHandler.postDelayed(seekbarUpdater, 300L);
		}
	}

	@SuppressLint("ClickableViewAccessibility")
	private void bindScrubButton(final ImageButton button, final int direction) {
		if (button == null) return;
		final boolean[] touchActive = { false };
		final boolean[] holding = { false };
		final boolean[] handledByTouch = { false };
		final int[] count = { 0 };
		final int[] mult = { 1 };
		final int[] target = { 0 };

		final Runnable[] repeatRef = new Runnable[1];
		final Runnable repeatAction = new Runnable() {
			@Override
			public void run() {
				if (!isAdded() || trackBar == null || !holding[0]) return;
				boolean isMp = JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER;
				target[0] = computeStepSeekTarget(target[0], trackBar.getMax(), direction, 3 * mult[0], isMp);
				trackBar.setProgress(target[0]);
				updateTimeLabels(target[0], trackBar.getMax());
				button.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				if (++count[0] >= 5) {
					count[0] = 0;
					if (mult[0] < 8) mult[0]++;
				}
				seekHandler.postDelayed(repeatRef[0], 250L);
			}
		};
		repeatRef[0] = repeatAction;

		final Runnable holdStart = new Runnable() {
			@Override
			public void run() {
				if (!isAdded() || trackBar == null || !touchActive[0]) return;
				holding[0] = true;
				changingTime = true;
				seekHandler.removeCallbacks(seekbarUpdater);
				repeatAction.run();
			}
		};

		final Runnable cleanup = new Runnable() {
			@Override
			public void run() {
				seekHandler.removeCallbacks(holdStart);
				seekHandler.removeCallbacks(repeatAction);
				touchActive[0] = false;
				holding[0] = false;
				button.setPressed(false);
			}
		};

		button.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View v) {
				if (handledByTouch[0]) {
					handledByTouch[0] = false;
					return;
				}
				if (trackBar == null || !trackBar.isEnabled()) return;
				boolean isMp = JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER;
				int next = computeStepSeekTarget(trackBar.getProgress(), trackBar.getMax(), direction, 3, isMp);
				commitSeek(next);
			}
		});

		button.setOnTouchListener(new View.OnTouchListener() {
			@Override
			public boolean onTouch(View v, android.view.MotionEvent event) {
				if (!v.isEnabled() || trackBar == null || !trackBar.isEnabled()) {
					return false;
				}
				switch (event.getActionMasked()) {
					case android.view.MotionEvent.ACTION_DOWN:
						cancelActiveScrub();
						activeScrubCleanup = cleanup;
						touchActive[0] = true;
						holding[0] = false;
						count[0] = 0;
						mult[0] = 1;
						target[0] = trackBar.getProgress();
						v.setPressed(true);
						seekHandler.postDelayed(holdStart, 350L);
						return true;
					case android.view.MotionEvent.ACTION_UP:
					case android.view.MotionEvent.ACTION_CANCEL:
						boolean isCancel = event.getActionMasked() == android.view.MotionEvent.ACTION_CANCEL;
						boolean wasActive = touchActive[0];
						boolean wasHolding = holding[0];
						int finalTarget = target[0];
						cleanup.run();
						if (activeScrubCleanup == cleanup) {
							activeScrubCleanup = null;
						}
						if (!wasActive) return true;
						if (isCancel) {
							if (wasHolding) {
								changingTime = false;
								int max = Math.max(0, trackBar.getMax());
								int restored = max > 0 ? Math.max(0, Math.min(max, JNIHandler.currTime)) : Math.max(0, JNIHandler.currTime);
								trackBar.setProgress(restored);
								updateTimeLabels(restored, max);
								if (isResumed() && JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING) {
									seekUpdation();
								}
							}
						} else if (wasHolding) {
							changingTime = false;
							commitSeek(finalTarget);
						} else {
							boolean isMp = JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER;
							int next = computeStepSeekTarget(trackBar.getProgress(), trackBar.getMax(), direction, 3, isMp);
							handledByTouch[0] = true;
							v.performClick();
							commitSeek(next);
						}
						return true;
					default:
						return false;
				}
			}
		});
	}

	public void play(final int seekBarTime, final String title, final int shuffleMode, final int loopMode) {
		this.shuffleMode = shuffleMode;
		this.loopMode = loopMode;
		play(seekBarTime, title);
		final android.app.Activity act = getActivity();
		if (act != null) {
			act.runOnUiThread(new Runnable() {
				@Override
				public void run() {
					if (!isAdded()) return;
					updateLoopButtonIcon();
					updateShuffleButtonIcon();
				}
			});
		}
	}

	public void play(final int seekBarTime, final String title) { cancelActiveScrub();
		seekHandler.removeCallbacks(seekbarUpdater);
		if (title != null) lastKnownTitle = title;
		lastKnownDuration = seekBarTime;
		final boolean active = JNIHandler.isActive();
		enabledControls = false;
		canEnablePlay = !active;
		if (playButton != null) setPlaybackEnabled(!active);
		if (midiInfoDialog != null && midiInfoDialog.isShowing()) {
			try { midiInfoDialog.dismiss(); } catch (Exception ignored) {}
			midiInfoDialog = null;
		}
		if (getActivity() != null) {
			getActivity().runOnUiThread(new Runnable() {
				@Override
				public void run() {
					boolean isActiveNow = JNIHandler.isActive();
					boolean paused = !isActiveNow || JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED;
					if (playButton != null) {
						setPlaybackIcon(paused ? R.drawable.ic_studio_play : R.drawable.ic_studio_pause);
						if (paused) playButton.setEnabled(true);
					}
					if (trackBar != null) {
						trackBar.setMax(seekBarTime);
						trackBar.setProgress(Math.max(0, JNIHandler.currTime));
					}
					if (songTitle != null && title != null) {
						songTitle.setText(title);
						songTitle.setSelected(true);
					}
					refreshSongTitle();
					updateTelemetryChips();
					seekUpdation();
					if (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY) {
						lyricUpdation();
					}
					boolean isMidi = !isActiveNow
							|| JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY;
					applyEffectiveInterface(isMidi);
					refreshMixerSummary();
					wakeActiveVisualizer();
					if (mActivity != null) mActivity.updateMiniPlayer(title, isActiveNow && !paused);
				}
			});
		} else {
			boolean isMidi = !JNIHandler.isActive()
					|| JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY;
			applyEffectiveInterface(isMidi);
		}
	}

	public void onPlaybackStopped() {
		desiredFragMode = PlayerViewPolicy.resolveModeOnStop(
				desiredFragMode,
				SettingsStorage.getDefaultPlayerViewPref(getContext()),
				SettingsStorage.getLastPlayerView(getContext()));
		if (getActivity() != null) {
			getActivity().runOnUiThread(new Runnable() {
				@Override
				public void run() {
					applyEffectiveInterface(true);
					refreshMixerSummary();
				}
			});
		} else {
			applyEffectiveInterface(true);
		}
	}

	public void incrementInterface() {
		stepInterface(1);
	}

	public void stepInterface(int delta) {
		boolean isMidi = !JNIHandler.isActive()
				|| JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY;
		if (!isMidi) return;
		final int[] cycle = {4, 3, 6, 5, 2};
		int currentIdx = 0;
		for (int i = 0; i < cycle.length; i++) {
			if (cycle[i] == fragMode) {
				currentIdx = i;
				break;
			}
		}
		int step = delta >= 0 ? 1 : -1;
		for (int attempt = 1; attempt < cycle.length; attempt++) {
			int candidate = cycle[(currentIdx + step * attempt + cycle.length * attempt) % cycle.length];
			if (PlayerViewPolicy.resolveEffectiveMode(candidate, true) == candidate) {
				setInterface(candidate);
				return;
			}
		}
	}

	public void setInterface(int which) {
		int target = PlayerViewPolicy.normalizeMode(which);
		desiredFragMode = target;
		Context context = getContext();
		if (context != null) {
			if (target == PlayerViewPolicy.MODE_KEYBOARD) {
				SettingsStorage.setMeterKeyboardMode(context, true);
			} else if (target == PlayerViewPolicy.MODE_METERS) {
				SettingsStorage.setMeterKeyboardMode(context, false);
			}
		}
		SettingsStorage.saveLastPlayerView(getContext(), target);
		boolean isMidi = !JNIHandler.isActive()
				|| JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY;
		applyEffectiveInterface(isMidi);
	}

	private void applyEffectiveInterface(boolean isMidi) {
		int target = PlayerViewPolicy.resolveEffectiveMode(desiredFragMode, isMidi);
		if (!isAdded() || getView() == null) {
			fragMode = target;
			stageExpanded = isStageExpandedForMode(fragMode);
			return;
		}
		Context context = getContext();
		if (context != null) {
			if (target == PlayerViewPolicy.MODE_KEYBOARD) {
				SettingsStorage.setMeterKeyboardMode(context, true);
			} else if (target == PlayerViewPolicy.MODE_METERS) {
				SettingsStorage.setMeterKeyboardMode(context, false);
			}
		}
		Fragment existingChild = getChildFragmentManager().findFragmentById(R.id.midiContainer);
		boolean sameMeterStage = existingChild instanceof MeterFragment
				&& isMeterStageMode(target) && isMeterStageMode(fragMode);
		if (sameMeterStage) {
			fragMode = target;
			metery = (MeterFragment) existingChild;
			metery.setStageKeyboardMode(target == PlayerViewPolicy.MODE_KEYBOARD);
			syncModePills();
			syncTopBarControls();
			applyModeStageExpansion();
			return;
		}
		if (fragMode == target && matchesInterface(existingChild, target)) {
			if (existingChild instanceof LyricFragment) lyrical = (LyricFragment) existingChild;
			else if (existingChild instanceof MeterFragment) metery = (MeterFragment) existingChild;
			else if (existingChild instanceof SpectrumFragment) specFrag = (SpectrumFragment) existingChild;
			else if (existingChild instanceof PianoRollFragment) rollFrag = (PianoRollFragment) existingChild;
			syncModePills();
			syncTopBarControls();
			applyModeStageExpansion();
			return;
		}
		fragMode = target;
		syncModePills();
		FragmentManager fm = getChildFragmentManager();
		FragmentTransaction ft = fm.beginTransaction();
		switch (fragMode) {
			case PlayerViewPolicy.MODE_LYRICS:
				lyrical = new LyricFragment();
				ft.replace(R.id.midiContainer, lyrical);
				break;
			case PlayerViewPolicy.MODE_MIXER:
			case PlayerViewPolicy.MODE_METERS:
			case PlayerViewPolicy.MODE_KEYBOARD:
				metery = new MeterFragment();
				ft.replace(R.id.midiContainer, metery);
				break;
			case PlayerViewPolicy.MODE_SPECTRUM:
				specFrag = new SpectrumFragment();
				ft.replace(R.id.midiContainer, specFrag);
				break;
			case PlayerViewPolicy.MODE_ART:
			case PlayerViewPolicy.MODE_PIANO_ROLL:
			default:
				rollFrag = new PianoRollFragment();
				ft.replace(R.id.midiContainer, rollFrag);
				break;
		}
		ft.commitAllowingStateLoss();
		syncTopBarControls();
		applyModeStageExpansion();
	}

	private static boolean isMeterStageMode(int mode) {
		return mode == PlayerViewPolicy.MODE_METERS || mode == PlayerViewPolicy.MODE_KEYBOARD;
	}

	private static boolean matchesInterface(Fragment child, int mode) {
		if (child == null) return false;
		switch (mode) {
			case PlayerViewPolicy.MODE_LYRICS:
				return child instanceof LyricFragment;
			case PlayerViewPolicy.MODE_MIXER:
			case PlayerViewPolicy.MODE_METERS:
			case PlayerViewPolicy.MODE_KEYBOARD:
				return child instanceof MeterFragment;
			case PlayerViewPolicy.MODE_SPECTRUM:
				return child instanceof SpectrumFragment;
			case PlayerViewPolicy.MODE_ART:
			case PlayerViewPolicy.MODE_PIANO_ROLL:
				return child instanceof PianoRollFragment;
			default:
				return false;
		}
	}

	/*
	 * public void updateMidiDialog(boolean which[], int t, int tr, int voices) {
	 * 
	 * }
	 */
	@SuppressLint("InflateParams")
	public void showMidiDialog() {
		if (getActivity() == null || getActivity().isFinishing() || getActivity().isDestroyed() || !isAdded()) return;
		if (midiInfoDialog != null) {
			try { if (midiInfoDialog.isShowing()) midiInfoDialog.dismiss(); } catch (Exception ignored) {}
			midiInfoDialog = null;
		}
		MaterialAlertDialogBuilder midiInfoDialogBuilder = new MaterialAlertDialogBuilder(getActivity());
		View midiDialogView = getActivity().getLayoutInflater().inflate(R.layout.midi_options, null);
		Button speedUp = (Button) midiDialogView.findViewById(R.id.speedUp);
		Button slowDown = (Button) midiDialogView.findViewById(R.id.slowDown);
		Button keyUp = (Button) midiDialogView.findViewById(R.id.keyUp);
		Button keyDown = (Button) midiDialogView.findViewById(R.id.keyDown);
		Button freeverbBtn = (Button) midiDialogView.findViewById(R.id.freeverbButton);
		if (freeverbBtn != null) {
			boolean showFreeverb = Globals.libLoaded
					&& (EngineManager.ID_TIMIDITY.equals(EngineManager.active(getContext()).id())
							|| EngineManager.ID_FLUIDSYNTH.equals(EngineManager.active(getContext()).id()));
			freeverbBtn.setVisibility(showFreeverb ? View.VISIBLE : View.GONE);
			freeverbBtn.setOnClickListener(v -> {
				if (midiInfoDialog != null && midiInfoDialog.isShowing()) midiInfoDialog.dismiss();
				if (isAdded() && !isStateSaved() && getChildFragmentManager().findFragmentByTag("freeverb") == null) new FreeverbDialog().show(getChildFragmentManager(), "freeverb");
			});
		}
		Button eqBtn = (Button) midiDialogView.findViewById(R.id.equalizerButton);
		if (eqBtn != null) {
			eqBtn.setOnClickListener(v -> {
				if (midiInfoDialog != null && midiInfoDialog.isShowing()) midiInfoDialog.dismiss();
				if (isAdded() && !isStateSaved() && getChildFragmentManager().findFragmentByTag("equalizer") == null) {
					new com.xperia64.timidityae.gui.dialogs.EqualizerDialog().show(getChildFragmentManager(), "equalizer");
				}
			});
		}
		Button export = (Button) midiDialogView.findViewById(R.id.exportButton);
		if (freeverbBtn != null && freeverbBtn.getVisibility() == View.GONE
				&& eqBtn != null && eqBtn.getLayoutParams() instanceof android.view.ViewGroup.MarginLayoutParams) {
			((android.view.ViewGroup.MarginLayoutParams) eqBtn.getLayoutParams()).setMarginStart(0);
		}
		Button saveCfg = (Button) midiDialogView.findViewById(R.id.saveCfg);
		Button loadCfg = (Button) midiDialogView.findViewById(R.id.loadCfg);
		Button savedefCfg = (Button) midiDialogView.findViewById(R.id.savedefCfg);
		final Button deldefCfg = (Button) midiDialogView.findViewById(R.id.deldefCfg);
		deldefCfg.setEnabled(mActivity != null && mActivity.currSongName != null
				&& (new File(mActivity.currSongName + ".def.tcf").exists() || new File(mActivity.currSongName + ".def.tzf").exists()));
		tempo = (TextView) midiDialogView.findViewById(R.id.tempoText);
		pitch = (TextView) midiDialogView.findViewById(R.id.pitchText);

		tempo.setText(String.format(getResources().getString(R.string.mop_tempo), JNIHandler.playbackPercentage, displayBpm()));
		pitch.setText(String.format(getResources().getString(R.string.mop_pitch), ((JNIHandler.keyOffset > 0) ? "+" : "") + Integer.toString(JNIHandler.keyOffset)));
		tempoSeek = (SeekBar) midiDialogView.findViewById(R.id.tempoSeek);
		pitchSeek = (SeekBar) midiDialogView.findViewById(R.id.pitchSeek);
		tempoSeek.setProgress(Math.max(0, Math.min(150, JNIHandler.playbackPercentage - 50)));
		pitchSeek.setProgress(Math.max(0, Math.min(24, JNIHandler.keyOffset + 12)));
		tempoSeek.setOnSeekBarChangeListener(new OnSeekBarChangeListener() {
			@Override
			public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
				if (!fromUser || !isAdded()) return;
				int target = progress + 50;
				tempo.setText(String.format(getResources().getString(R.string.mop_tempo), target, displayBpm(target)));
			}

			@Override
			public void onStartTrackingTouch(SeekBar seekBar) {
			}

			@Override
			public void onStopTrackingTouch(SeekBar seekBar) {
				applyTempoTarget(seekBar.getProgress() + 50);
			}
		});
		pitchSeek.setOnSeekBarChangeListener(new OnSeekBarChangeListener() {
			@Override
			public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
				if (!fromUser || !isAdded()) return;
				int semitones = progress - 12;
				pitch.setText(String.format(getResources().getString(R.string.mop_pitch), (semitones > 0 ? "+" : "") + semitones));
			}

			@Override
			public void onStartTrackingTouch(SeekBar seekBar) {
			}

			@Override
			public void onStopTrackingTouch(SeekBar seekBar) {
				applyPitchTarget(seekBar.getProgress() - 12);
			}
		});
		final Runnable refreshMidiLabels = () -> {
			if (!isAdded()) return;
			int pct = JNIHandler.playbackPercentage > 0 ? JNIHandler.playbackPercentage : 100;
			if (tempo != null) {
				tempo.setText(String.format(getResources().getString(R.string.mop_tempo), pct, displayBpm(pct)));
			}
			if (pitch != null) {
				pitch.setText(String.format(getResources().getString(R.string.mop_pitch),
						((JNIHandler.keyOffset > 0) ? "+" : "") + Integer.toString(JNIHandler.keyOffset)));
			}
			if (tempoSeek != null && !tempoSeek.isPressed()) {
				tempoSeek.setProgress(Math.max(0, Math.min(150, pct - 50)));
			}
			if (pitchSeek != null && !pitchSeek.isPressed()) {
				pitchSeek.setProgress(Math.max(0, Math.min(24, JNIHandler.keyOffset + 12)));
			}
			updateTelemetryChips();
			updateControlsButtonIndicator();
		};
		View tempoReset = midiDialogView.findViewById(R.id.tempoReset);
		if (tempoReset != null) {
			tempoReset.setOnClickListener(v -> {
				v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				applyTempoTarget(100);
				seekHandler.postDelayed(refreshMidiLabels, 80L);
				refreshMidiLabels.run();
			});
		}
		View pitchReset = midiDialogView.findViewById(R.id.pitchReset);
		if (pitchReset != null) {
			pitchReset.setOnClickListener(v -> {
				v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				applyPitchTarget(0);
				seekHandler.postDelayed(refreshMidiLabels, 80L);
				refreshMidiLabels.run();
			});
		}
		speedUp.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {
				arg0.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				JNIHandler.controlTimidity(Constants.jni_tim_speedup, 1);
				JNIHandler.tempoCount++;
				seekUpdation();
				seekHandler.postDelayed(refreshMidiLabels, 80L);
			}

		});
		slowDown.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {
				arg0.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				JNIHandler.controlTimidity(Constants.jni_tim_speeddown, 1);
				JNIHandler.tempoCount--;
				seekUpdation();
				seekHandler.postDelayed(refreshMidiLabels, 80L);
			}

		});
		keyUp.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {
				arg0.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				JNIHandler.controlTimidity(Constants.jni_tim_keyup, 1);
				seekHandler.postDelayed(refreshMidiLabels, 80L);
			}

		});
		keyDown.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {
				arg0.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				JNIHandler.controlTimidity(Constants.jni_tim_keydown, -1);
				seekHandler.postDelayed(refreshMidiLabels, 80L);
			}

		});
		export.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {
				if (mActivity != null) mActivity.dynExport(true);
			}

		});
		saveCfg.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {
				if (mActivity != null) mActivity.saveCfg();
			}

		});
		loadCfg.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {
				if (mActivity != null) mActivity.loadCfg();
			}

		});
		savedefCfg.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {

				String value1;
				String value2;
				if (mActivity == null || mActivity.currSongName == null) return;
				boolean alreadyExists = (new File(mActivity.currSongName + ".def.tcf").exists() || new File(mActivity.currSongName + ".def.tzf").exists());
				boolean aWrite = true;
				String needRename1 = null;
				String needRename2 = null;
				String probablyTheRoot = "";
				String probablyTheDirectory;
				try {
					if (SettingsStorage.compressCfg)
						new FileOutputStream(mActivity.currSongName + ".def.tzf", true).close();
					else
						new FileOutputStream(mActivity.currSongName + ".def.tcf", true).close();
				} catch (FileNotFoundException e) {
					aWrite = false;
				} catch (IOException e) {
					e.printStackTrace();
				}
				final boolean canWrite = aWrite;
				if (!alreadyExists && canWrite) {
					new File(mActivity.currSongName + ".def.tcf").delete();
					new File(mActivity.currSongName + ".def.tzf").delete();
				}

				if (canWrite && new File(mActivity.currSongName).canWrite()) {
					value1 = mActivity.currSongName + (SettingsStorage.compressCfg ? ".def.tzf" : ".def.tcf");
					value2 = mActivity.currSongName + (SettingsStorage.compressCfg ? ".def.tcf" : ".def.tzf");
				} else if (DocumentFileUtils.docFileDevice != null) {
					// TODO
					// Write the file to getExternalFilesDir, then move it with the Uri
					// We need to tell JNIHandler that movement is needed.
					// This is pretty much done now?
					String[] tmp = DocumentFileUtils.getExternalFilePaths(getActivity(), mActivity.currSongName); if (tmp == null || tmp.length < 2) { Toast.makeText(getActivity(), "Could not write config file.", Toast.LENGTH_SHORT).show(); return; }
					probablyTheDirectory = tmp[0];
					probablyTheRoot = tmp[1];
					int rootIdx = (probablyTheRoot != null) ? mActivity.currSongName.indexOf(probablyTheRoot) : -1;
					int slashIdx = mActivity.currSongName.lastIndexOf('/');
					if (probablyTheDirectory.length() > 1 && rootIdx >= 0 && slashIdx >= 0) {
						String relSong = mActivity.currSongName.substring(rootIdx + probablyTheRoot.length());
						String leafSong = mActivity.currSongName.substring(slashIdx);
						needRename1 = relSong + (SettingsStorage.compressCfg ? ".def.tzf" : ".def.tcf");
						needRename2 = relSong + (SettingsStorage.compressCfg ? ".def.tcf" : ".def.tzf");
						value1 = probablyTheDirectory + leafSong + (SettingsStorage.compressCfg ? ".def.tzf" : ".def.tcf");
						value2 = probablyTheDirectory + leafSong + (SettingsStorage.compressCfg ? ".def.tcf" : ".def.tzf");
					} else {
						Toast.makeText(getActivity(), "Could not write config file. Did you give Timidity write access to the root of your external sd card?", Toast.LENGTH_SHORT).show();
						return;
					}
				} else {
					Toast.makeText(getActivity(), "Could not write config file. Did you give Timidity write access to the root of your external sd card?", Toast.LENGTH_SHORT).show();
					return;
				}
				final String finalval1 = value1;
				final String finalval2 = value2;
				final String needToRename1 = needRename1;
				final String needToRename2 = needRename2;
				final String probRoot = probablyTheRoot;
				if (alreadyExists) {
					if (cfgConfirmDialog != null && cfgConfirmDialog.isShowing()) {
						try { cfgConfirmDialog.dismiss(); } catch (Exception ignored) {}
					}
					AlertDialog dialog = new MaterialAlertDialogBuilder(mActivity)
							.setTitle(R.string.mop_warning_title)
							.setMessage(R.string.mop_overwrite_default_msg)
							.setPositiveButton(android.R.string.ok, (d, buttonId) -> {
								if (!isAdded() || mActivity == null) return;
								if (!canWrite) {
									DocumentFileUtils.tryToDeleteFile(getActivity(), probRoot + needToRename1);
									DocumentFileUtils.tryToDeleteFile(getActivity(), finalval1);
									DocumentFileUtils.tryToDeleteFile(getActivity(), probRoot + needToRename2);
									DocumentFileUtils.tryToDeleteFile(getActivity(), finalval2);
								} else {
									new File(mActivity.currSongName + ".def.tcf").delete();
									new File(mActivity.currSongName + ".def.tzf").delete();
								}
								mActivity.setLocalFinished(false);
								mActivity.saveCfgPart2(finalval1, needToRename1);
								deldefCfg.setEnabled(true);
							})
							.setNegativeButton(android.R.string.cancel, null)
							.create();
					cfgConfirmDialog = dialog;
					dialog.show();

				} else {
					mActivity.setLocalFinished(false);
					mActivity.saveCfgPart2(finalval1, needToRename1);
					deldefCfg.setEnabled(true);
				}
			}

		});

		deldefCfg.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {

				if (mActivity != null && mActivity.currSongName != null && (new File(mActivity.currSongName + ".def.tcf").exists() || new File(mActivity.currSongName + ".def.tzf").exists())) {
					File tcf = new File(mActivity.currSongName + ".def.tcf");
					File tzf = new File(mActivity.currSongName + ".def.tzf");
					File existing = tzf.exists() ? tzf : tcf;
					File parent = existing.getParentFile();
					final boolean canWrite = existing.canWrite() && (parent == null || parent.canWrite());
					if (cfgConfirmDialog != null && cfgConfirmDialog.isShowing()) {
						try { cfgConfirmDialog.dismiss(); } catch (Exception ignored) {}
					}
					AlertDialog dialog = new MaterialAlertDialogBuilder(mActivity)
							.setTitle(R.string.mop_warning_title)
							.setMessage(R.string.mop_delete_default_msg)
							.setPositiveButton(android.R.string.ok, (d, buttonId) -> {
								if (!isAdded() || mActivity == null) return;
								if (!canWrite) {
									DocumentFileUtils.tryToDeleteFile(getActivity(), mActivity.currSongName + ".def.tzf");
									DocumentFileUtils.tryToDeleteFile(getActivity(), mActivity.currSongName + ".def.tcf");
								} else {
									new File(mActivity.currSongName + ".def.tcf").delete();
									new File(mActivity.currSongName + ".def.tzf").delete();
								}
								deldefCfg.setEnabled(false);
							})
							.setNegativeButton(android.R.string.cancel, null)
							.create();
					cfgConfirmDialog = dialog;
					dialog.show();

				}
			}

		});

		final Spinner x = (Spinner) midiDialogView.findViewById(R.id.resampSpinner);
		List<String> arrayAdapter = new ArrayList<>();
		Collections.addAll(arrayAdapter, Globals.sampls);
		ArrayAdapter<String> dataAdapter = new ArrayAdapter<>(getActivity(), android.R.layout.simple_spinner_item, arrayAdapter);
		dataAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
		x.setAdapter(dataAdapter);
		firstSelection = true;
		x.setOnItemSelectedListener(new OnItemSelectedListener() {

			@Override
			public void onItemSelected(AdapterView<?> arg0, View arg1, int pos, long id) {
				if (firstSelection)
					firstSelection = false;
				else {
					JNIHandler.setResampleTimidity(JNIHandler.currsamp = pos);
					JNIHandler.seekTo(JNIHandler.currTime);
				}
			}

			@Override
			public void onNothingSelected(AdapterView<?> arg0) {

			}

		});
		x.setSelection(Math.max(0, Math.min(Globals.sampls.length - 1, JNIHandler.currsamp)));
		midiInfoDialogBuilder.setView(midiDialogView);
		midiInfoDialogBuilder.setPositiveButton(android.R.string.ok, null);
		midiInfoDialogBuilder.setTitle(getActivity().getResources().getString(R.string.mop));
		midiInfoDialog = midiInfoDialogBuilder.create();
		midiInfoDialog.show();
		midiInfoDialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
			@Override
			public void onDismiss(DialogInterface dialog) {
				tempo = null;
				pitch = null;
				tempoSeek = null;
				pitchSeek = null;
			}
		});

	}

	/**
	 * The engine applies one 2^(1/24) step per RC_SPEEDUP/DOWN unit, so a
	 * percentage target becomes the number of steps that reaches it.
	 */
	private static void applyTempoTarget(int targetPercent) {
		if (targetPercent == 100 && JNIHandler.tempoCount != 0) {
			int steps = -JNIHandler.tempoCount;
			if (steps > 0) JNIHandler.controlTimidity(Constants.jni_tim_speedup, steps);
			else if (steps < 0) JNIHandler.controlTimidity(Constants.jni_tim_speeddown, -steps);
			JNIHandler.tempoCount = 0;
			return;
		}
		int current = Math.max(1, JNIHandler.playbackPercentage);
		int steps = (int) Math.round(Math.log((double) targetPercent / current) / Math.log(2.0) * 24.0);
		if (steps > 0) {
			JNIHandler.controlTimidity(Constants.jni_tim_speedup, steps);
			JNIHandler.tempoCount += steps;
		} else if (steps < 0) {
			JNIHandler.controlTimidity(Constants.jni_tim_speeddown, -steps);
			JNIHandler.tempoCount += steps;
		}
	}

	/** RC_KEYUP/DOWN add their argument, so one call moves the whole delta. */
	private static void applyPitchTarget(int targetSemitones) {
		int delta = targetSemitones - JNIHandler.keyOffset;
		if (delta > 0) JNIHandler.controlTimidity(Constants.jni_tim_keyup, delta);
		else if (delta < 0) JNIHandler.controlTimidity(Constants.jni_tim_keydown, delta);
	}

	public void setArt() {
	}

	/**
	 * A-B repeat, driven from the overflow menu: the first press marks A, the
	 * second marks B and starts looping, the third clears both. The seek itself
	 * is done through the service so it works on both back ends.
	 */
	public void toggleABRepeat() {
		if (getActivity() == null) return;
		Intent cmd = new Intent(Constants.msrv_rec);
		cmd.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_ab_marker);
		AppBroadcast.send(getActivity(), cmd);
		seekHandler.postDelayed(this::syncRepeatMarkers, 120L);
	}

	public void showSoxDialog() {
		if (getActivity() == null || !isAdded()) return;
		/*AlertDialog.Builder soxInfoDialogBuilder = new AlertDialog.Builder(getActivity());
		View soxDialogView = getActivity().getLayoutInflater().inflate(R.layout.sox_options_basic, null);
		final EditText soxEff = (EditText) soxDialogView.findViewById(R.id.soxDlgText);
		soxEff.setText(SettingsStorage.soxEffStr);
		soxInfoDialogBuilder.setView(soxDialogView);
		soxInfoDialogBuilder.setPositiveButton("OK", new DialogInterface.OnClickListener() {

			@Override
			public void onClick(DialogInterface dialog, int which) {
				SettingsStorage.soxEffStr = soxEff.getText().toString();
			}
		});
		soxInfoDialogBuilder.setTitle("SoX Effects");
		midiInfoDialog = soxInfoDialogBuilder.create();
		midiInfoDialog.show();*/
		if (soxDialog != null && soxDialog.isShowing()) { try { soxDialog.dismiss(); } catch (Exception ignored) {} } soxDialog = new SoxEffectsDialog().create(getActivity(), getActivity().getLayoutInflater());
	}
}
