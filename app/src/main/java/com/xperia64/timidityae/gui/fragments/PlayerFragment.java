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
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import androidx.core.view.ViewCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;
import androidx.media3.common.util.UnstableApi;
import android.view.LayoutInflater;
import android.view.View;
import android.view.View.OnClickListener;
import android.view.View.OnLongClickListener;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.AdapterView.OnItemSelectedListener;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.SeekBar;
import android.widget.SeekBar.OnSeekBarChangeListener;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.TimidityActivity;
import com.xperia64.timidityae.gui.dialogs.SoxEffectsDialog;
import com.xperia64.timidityae.gui.dialogs.FreeverbDialog;
import com.xperia64.timidityae.synth.EngineManager;
import com.xperia64.timidityae.synth.SynthesisEngine;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.DocumentFileUtils;
import com.xperia64.timidityae.util.Globals;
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
	private TextView songSubtitle;
	private TextView timeElapsed;
	private TextView timeCounter;
	// Stage controls & 5-view direct switcher
	private ImageButton soundfontQuickSwitchButton;
	private ImageButton playerOverflowButton;










	private TextView[] modePills;
	private android.widget.HorizontalScrollView stageSwitcherScroll;
	private com.xperia64.timidityae.gui.SwipeStageLayout midiContainer;
	private TrackFragment tracky;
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

	public AlertDialog midiInfoDialog;
	private AlertDialog cfgConfirmDialog; private AlertDialog soxDialog;
	private TextView tempo;
	private TextView pitch;
	private TextView voices;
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
			fragMode = savedInstanceState.getInt("state_frag_mode", PlayerViewPolicy.DEFAULT_MODE);
			desiredFragMode = savedInstanceState.getInt("state_desired_frag_mode", fragMode);
			lastAppliedDefaultPref = savedInstanceState.getInt("state_last_default_pref",
					SettingsStorage.getDefaultPlayerViewPref(getContext()));
			loopMode = savedInstanceState.getInt("state_loop_mode", loopMode);
			shuffleMode = savedInstanceState.getInt("state_shuffle_mode", shuffleMode);
			lastKnownTitle = savedInstanceState.getString("state_song_title");
			lastKnownDuration = savedInstanceState.getInt("state_song_duration", 0);
		} else {
			desiredFragMode = SettingsStorage.resolveDefaultPlayerView(getContext());
			lastAppliedDefaultPref = SettingsStorage.defaultPlayerView;
			fragMode = desiredFragMode;
		}
	}

	@Override
	public void onSaveInstanceState(Bundle outState) {
		super.onSaveInstanceState(outState);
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
		if (songTitle != null) songTitle.setSelected(true);
		int currentDefaultPref = SettingsStorage.getDefaultPlayerViewPref(getContext());
		if (currentDefaultPref != lastAppliedDefaultPref) {
			lastAppliedDefaultPref = currentDefaultPref;
			desiredFragMode = SettingsStorage.resolveDefaultPlayerView(getContext());
			boolean isMidi = !JNIHandler.isActive()
					|| JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY;
			applyEffectiveInterface(isMidi, false);
		}
		if (JNIHandler.isActive()) {
			boolean paused = JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED;
			if (playButton != null) {
				playButton.setImageResource(paused ? R.drawable.ic_studio_play : R.drawable.ic_studio_pause);
				playButton.setEnabled(true);
			}
			seekUpdation();
		} else if (playButton != null && ((lastKnownTitle != null && !lastKnownTitle.isEmpty())
				|| com.xperia64.timidityae.MusicService.hasRestorableQueue(getContext()))) {
			canEnablePlay = true;
			playButton.setImageResource(R.drawable.ic_studio_play);
			playButton.setEnabled(true);
		}
	}

	@Override
	public void onPause() {
		cancelActiveScrub();
		seekHandler.removeCallbacks(seekbarUpdater);
		if (songTitle != null) songTitle.setSelected(false);
		super.onPause();
	}

	public void wakeActiveVisualizer() {
		if (fragMode == PlayerViewPolicy.MODE_METERS && metery != null && metery.isAdded()) {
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
							if (trackBar != null) trackBar.setEnabled(true);
							if (playButton != null) playButton.setEnabled(true);

						}
					} catch (Exception ignored) {}
				}
			} else {
				enabledControls = true;
				canEnablePlay = true;
				if (fastForwardButton != null) fastForwardButton.setEnabled(true);
				if (rewindButton != null) rewindButton.setEnabled(true);
				if (trackBar != null) trackBar.setEnabled(true);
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
				if (voices != null)
					voices.setText(String.format(getResources().getString(R.string.mop_voice), JNIHandler.voice, JNIHandler.maxvoice));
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
						if (timeElapsed != null) {
							setTextIfChanged(timeElapsed, String.format(Locale.US, "%d:%02d", cm, cs));
						}
						if (timeCounter != null) {
							setTextIfChanged(timeCounter, String.format(Locale.US, "%d:%02d", tm, ts));
						}
						updateTelemetryChips();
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
		if (soundfontQuickSwitchButton != null) {
			String activeLabel = (sf != null && !sf.isEmpty()) ? sf : "-";
			ViewCompat.setStateDescription(soundfontQuickSwitchButton,
					getString(R.string.player_switch_soundfont_state, activeLabel));
		}
		if (songSubtitle != null) {
			boolean isMidiEngine = JNIHandler.isActive()
					&& JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY;
			if (isMidiEngine) {
				int pct = JNIHandler.playbackPercentage > 0 ? JNIHandler.playbackPercentage : 100;
				String bpm = displayBpm() + " BPM" + (pct != 100 ? " (" + pct + "%)" : "");
				int k = JNIHandler.keyOffset;
				String keyStr = getString(R.string.chip_key, (k > 0 ? "+" : "") + k);
				StringBuilder sb = new StringBuilder();
				if (sf != null && !sf.isEmpty()) sb.append(sf).append(" · ");
				sb.append(bpm).append(" · ").append(keyStr);
				setTextIfChanged(songSubtitle, sb.toString());
			} else if (JNIHandler.isActive() && JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER) {
				boolean isMidiFile = Globals.isTimidityRenderable(JNIHandler.currentSongPath);
				setTextIfChanged(songSubtitle, getString(isMidiFile ? R.string.sett_nm : R.string.sett_sox_use));
			} else if (JNIHandler.isActive() && JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_SOX) {
				setTextIfChanged(songSubtitle, getString(R.string.sett_sox));
			} else {
				setTextIfChanged(songSubtitle, SettingsStorage.nativeMidi ? getString(R.string.sett_nm) : sf);
			}
		}
	}

	public void refreshMixerSummary() {
		if (metery != null && isAdded()) {
			metery.refreshMixerSummary();
		}
	}



	private void syncModePills() {
		if (modePills == null) return;
		// modePills order: [0:Piano(4), 1:Meters+Mixer(3), 2:FFT(5), 3:Lyrics(2)]
		final int[] modeForPill = {4, 3, 5, 2};
		TextView selectedPill = null;
		for (int i = 0; i < modePills.length; i++) {
			if (modePills[i] != null) {
				boolean sel = (fragMode == modeForPill[i]);
				modePills[i].setSelected(sel);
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
	}

	private void updateLoopButtonIcon() {
		if (loopButton == null || getContext() == null) return;
		int primary = com.google.android.material.color.MaterialColors.getColor(
				loopButton, com.google.android.material.R.attr.colorPrimary, Color.WHITE);
		int muted = com.google.android.material.color.MaterialColors.getColor(
				loopButton, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY);
		switch (loopMode) {
			case 0:
				loopButton.setImageResource(R.drawable.ic_studio_repeat);
				loopButton.setImageTintList(android.content.res.ColorStateList.valueOf(muted));
				loopButton.setAlpha(0.45f);
				break;
			case 1:
				loopButton.setImageResource(R.drawable.ic_studio_repeat);
				loopButton.setImageTintList(android.content.res.ColorStateList.valueOf(primary));
				loopButton.setAlpha(1.0f);
				break;
			case 2:
				loopButton.setImageResource(R.drawable.ic_studio_repeat_one);
				loopButton.setImageTintList(android.content.res.ColorStateList.valueOf(primary));
				loopButton.setAlpha(1.0f);
				break;
		}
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
		songSubtitle = v.findViewById(R.id.songSubtitle);
		timeElapsed = v.findViewById(R.id.timeElapsed);
		timeCounter = v.findViewById(R.id.timeCount);
		soundfontQuickSwitchButton = v.findViewById(R.id.soundfontQuickSwitchButton);
		playerOverflowButton = v.findViewById(R.id.playerOverflowButton);










		stageSwitcherScroll = v.findViewById(R.id.stageSwitcherScroll);
		midiContainer = v.findViewById(R.id.midiContainer);
		if (midiContainer != null) {
			midiContainer.setOnStageSwipeListener(this::stepInterface);
		}
		modePills = new TextView[]{
				v.findViewById(R.id.modeRoll),
				v.findViewById(R.id.modeMeters),
				v.findViewById(R.id.modeSpectrum),
				v.findViewById(R.id.modeLyrics)
		};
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
		songSubtitle = null;
		timeElapsed = null;
		timeCounter = null;
		soundfontQuickSwitchButton = null;
		playerOverflowButton = null;










		stageSwitcherScroll = null;
		midiContainer = null;
		modePills = null;
		tracky = null;
		lyrical = null;
		metery = null;
		rollFrag = null;
		specFrag = null;
		tempo = null;
		pitch = null;
		voices = null;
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
						playButton.setImageResource(arg ? R.drawable.ic_studio_play : R.drawable.ic_studio_pause);
						playButton.setEnabled(true);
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
						trackBar.setEnabled(false);
					}
					if (timeElapsed != null) timeElapsed.setText(R.string.player_zero_time);
					if (timeCounter != null) timeCounter.setText(R.string.player_zero_time);
					if (rewindButton != null) rewindButton.setEnabled(false);
					if (fastForwardButton != null) fastForwardButton.setEnabled(false);
					if (playButton != null) {
						if (canEnablePlay) playButton.setEnabled(true);
						playButton.setImageResource(R.drawable.ic_studio_play);
					}
					updateTelemetryChips();
					refreshMixerSummary();
					wakeActiveVisualizer();
					if (mActivity != null) mActivity.updateMiniPlayerState(false);
				}
			});
		}
	}

	@SuppressLint("Recycle")
	@Override
	public void onViewCreated(View view, Bundle savedInstanceState) {
		super.onViewCreated(view, savedInstanceState);
		if (songTitle != null) {
			if (lastKnownTitle != null && !lastKnownTitle.isEmpty()) {
				songTitle.setText(lastKnownTitle);
			}
			songTitle.setSelected(true);
		}
		if (playButton != null && !JNIHandler.isActive()
				&& ((lastKnownTitle != null && !lastKnownTitle.isEmpty())
						|| com.xperia64.timidityae.MusicService.hasRestorableQueue(getContext()))) {
			canEnablePlay = true;
			playButton.setImageResource(R.drawable.ic_studio_play);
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
		applyEffectiveInterface(isMidi, true);
		updateTelemetryChips();
		updateLoopButtonIcon();
		updateShuffleButtonIcon();

		final int[] modeForPill = {4, 3, 5, 2};
		if (modePills != null) {
			for (int i = 0; i < modePills.length; i++) {
				final int targetMode = modeForPill[i];
				if (modePills[i] != null) {
					modePills[i].setOnClickListener(new OnClickListener() {
						@Override
						public void onClick(View v) {
							setInterface(targetMode);
						}
					});
				}
			}
		}
		OnClickListener openControls = new OnClickListener() {
			@Override
			public void onClick(View v) {
				if (JNIHandler.isActive()) {
					if (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY) {
						showMidiDialog();
					} else if (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_SOX) {
						showSoxDialog();
					}
				} else {
					showSoxDialog();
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
				if (JNIHandler.isActive()) {
					if (mActivity != null) mActivity.pause();
				} else {
					arg0.setEnabled(false);
					// removed expandedPlayButton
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
				if (++shuffleMode > 2) shuffleMode = 0;
				updateShuffleButtonIcon();
				mActivity.shuffle(shuffleMode);
			}
		});
		loopButton.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(final View arg0) {
				if (mActivity == null) return;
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
		trackBar.setEnabled(false);
		trackBar.setOnSeekBarChangeListener(new OnSeekBarChangeListener() {
			@Override
			public void onProgressChanged(SeekBar arg0, int arg1, boolean arg2) {
				if (arg2) {
					if (arg0.isEnabled() && JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER) {
						if (mActivity != null) mActivity.seek(arg1);
						wakeActiveVisualizer();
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

		});

		trackBar.setIndeterminate(false);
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
		if (playButton != null) playButton.setEnabled(!active);
		// removed expandedPlayButton
		if (tracky != null) tracky.reset();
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
						playButton.setImageResource(paused ? R.drawable.ic_studio_play : R.drawable.ic_studio_pause);
						if (paused) playButton.setEnabled(true);
					}
					if (trackBar != null) {
						trackBar.setMax(seekBarTime);
						trackBar.setProgress(Math.max(0, JNIHandler.currTime));
					}
					if (songTitle != null && title != null) {
						songTitle.setText(title);
						songTitle.setSelected(true);
						// removed expandedSongTitle
					}
					updateTelemetryChips();
					seekUpdation();
					if (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY) {
						lyricUpdation();
					}
					applyEffectiveInterface(JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY, false);
					refreshMixerSummary();
					wakeActiveVisualizer();
					if (mActivity != null) mActivity.updateMiniPlayer(title, isActiveNow && !paused);
				}
			});
		} else {
			applyEffectiveInterface(JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY, false);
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
					applyEffectiveInterface(true, false);
					refreshMixerSummary();
				}
			});
		} else {
			applyEffectiveInterface(true, false);
		}
	}

	public void incrementInterface() {
		stepInterface(1);
	}

	public void stepInterface(int delta) {
		boolean isMidi = !JNIHandler.isActive()
				|| JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY;
		if (!isMidi) return;
		final int[] cycle = {4, 3, 5, 2};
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
		SettingsStorage.saveLastPlayerView(getContext(), target);
		boolean isMidi = !JNIHandler.isActive()
				|| JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY;
		applyEffectiveInterface(isMidi, false);
	}

	private void applyEffectiveInterface(boolean isMidi, boolean forceReplace) {
		int target = PlayerViewPolicy.resolveEffectiveMode(desiredFragMode, isMidi);
		if (!isAdded() || getView() == null) {
			fragMode = target;
			return;
		}
		Fragment existingChild = getChildFragmentManager().findFragmentById(R.id.midiContainer);
		if (!forceReplace && fragMode == target && existingChild != null) {
			if (existingChild instanceof LyricFragment) lyrical = (LyricFragment) existingChild;
			else if (existingChild instanceof MeterFragment) metery = (MeterFragment) existingChild;
			else if (existingChild instanceof SpectrumFragment) specFrag = (SpectrumFragment) existingChild;
			else if (existingChild instanceof PianoRollFragment) rollFrag = (PianoRollFragment) existingChild;
			syncModePills();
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
	}

	/*
	 * public void updateMidiDialog(boolean which[], int t, int tr, int voices) {
	 * 
	 * }
	 */
	@SuppressLint("InflateParams")
	public void showMidiDialog() {
		if (getActivity() == null || !isAdded()) return;
		if (getActivity() == null || getActivity().isFinishing() || getActivity().isDestroyed() || !isAdded()) return; if (midiInfoDialog != null) { try { if (midiInfoDialog.isShowing()) midiInfoDialog.dismiss(); } catch (Exception ignored) {} midiInfoDialog = null; } AlertDialog.Builder midiInfoDialogBuilder = new AlertDialog.Builder(getActivity());
		View midiDialogView = getActivity().getLayoutInflater().inflate(R.layout.midi_options, null);
		Button speedUp = (Button) midiDialogView.findViewById(R.id.speedUp);
		Button slowDown = (Button) midiDialogView.findViewById(R.id.slowDown);
		Button keyUp = (Button) midiDialogView.findViewById(R.id.keyUp);
		Button keyDown = (Button) midiDialogView.findViewById(R.id.keyDown);
		Button vplus = (Button) midiDialogView.findViewById(R.id.vplus);
		Button vminus = (Button) midiDialogView.findViewById(R.id.vminus);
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
		Button export = (Button) midiDialogView.findViewById(R.id.exportButton);
		Button saveCfg = (Button) midiDialogView.findViewById(R.id.saveCfg);
		Button loadCfg = (Button) midiDialogView.findViewById(R.id.loadCfg);
		Button savedefCfg = (Button) midiDialogView.findViewById(R.id.savedefCfg);
		final Button deldefCfg = (Button) midiDialogView.findViewById(R.id.deldefCfg);
		deldefCfg.setEnabled(mActivity != null && mActivity.currSongName != null
				&& (new File(mActivity.currSongName + ".def.tcf").exists() || new File(mActivity.currSongName + ".def.tzf").exists()));
		tempo = (TextView) midiDialogView.findViewById(R.id.tempoText);
		pitch = (TextView) midiDialogView.findViewById(R.id.pitchText);
		voices = (TextView) midiDialogView.findViewById(R.id.voiceText);

		tempo.setText(String.format(getResources().getString(R.string.mop_tempo), JNIHandler.playbackPercentage, displayBpm()));
		pitch.setText(String.format(getResources().getString(R.string.mop_pitch), ((JNIHandler.keyOffset > 0) ? "+" : "") + Integer.toString(JNIHandler.keyOffset)));
		voices.setText(String.format(getResources().getString(R.string.mop_voice), JNIHandler.voice, JNIHandler.maxvoice));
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
		speedUp.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {
				JNIHandler.controlTimidity(Constants.jni_tim_speedup, 1);
				JNIHandler.tempoCount++;
				seekUpdation();
			}

		});
		slowDown.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {
				JNIHandler.controlTimidity(Constants.jni_tim_speeddown, 1);
				JNIHandler.tempoCount--;
				seekUpdation();
			}

		});
		keyUp.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {
				JNIHandler.controlTimidity(Constants.jni_tim_keyup, 1);
			}

		});
		keyDown.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {
				JNIHandler.controlTimidity(Constants.jni_tim_keydown, -1);
			}

		});
		vplus.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {
				JNIHandler.controlTimidity(Constants.jni_tim_voiceincr, 5);
			}

		});
		vminus.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {
				JNIHandler.controlTimidity(Constants.jni_tim_voicedecr, 5);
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
					AlertDialog dialog = new AlertDialog.Builder(mActivity).create();
					cfgConfirmDialog = dialog;
					dialog.setTitle("Warning");
					dialog.setMessage("Overwrite default config file?");
					dialog.setCancelable(false);
					dialog.setButton(DialogInterface.BUTTON_POSITIVE, getResources().getString(android.R.string.yes), new DialogInterface.OnClickListener() {
						public void onClick(DialogInterface dialog, int buttonId) {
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
						}
					});
					dialog.setButton(DialogInterface.BUTTON_NEGATIVE, getResources().getString(android.R.string.no), new DialogInterface.OnClickListener() {
						public void onClick(DialogInterface dialog, int buttonId) {

						}
					});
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
					AlertDialog dialog = new AlertDialog.Builder(mActivity).create();
					cfgConfirmDialog = dialog;
					dialog.setTitle("Warning");
					dialog.setMessage("Really delete default config file?");
					dialog.setCancelable(false);
					dialog.setButton(DialogInterface.BUTTON_POSITIVE, getResources().getString(android.R.string.yes), new DialogInterface.OnClickListener() {
						public void onClick(DialogInterface dialog, int buttonId) {
							if (!isAdded() || mActivity == null) return;

							if (!canWrite) {
								DocumentFileUtils.tryToDeleteFile(getActivity(), mActivity.currSongName + ".def.tzf");
								DocumentFileUtils.tryToDeleteFile(getActivity(), mActivity.currSongName + ".def.tcf");
							} else {
								new File(mActivity.currSongName + ".def.tcf").delete();
								new File(mActivity.currSongName + ".def.tzf").delete();
							}
							deldefCfg.setEnabled(false);
						}
					});
					dialog.setButton(DialogInterface.BUTTON_NEGATIVE, getResources().getString(android.R.string.no), new DialogInterface.OnClickListener() {
						public void onClick(DialogInterface dialog, int buttonId) {

						}
					});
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
		midiInfoDialogBuilder.setPositiveButton("OK", new DialogInterface.OnClickListener() {

			@Override
			public void onClick(DialogInterface dialog, int which) {

			}
		});
		midiInfoDialogBuilder.setTitle(getActivity().getResources().getString(R.string.mop));
		midiInfoDialog = midiInfoDialogBuilder.create();
		midiInfoDialog.show();
		midiInfoDialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
			@Override
			public void onDismiss(DialogInterface dialog) {
				tempo = null;
				pitch = null;
				voices = null;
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
	}

	private String formatTime(int ms) {
		if (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER) ms /= 1000;
		return String.format(Locale.US, "%d:%02d", ms / 60, ms % 60);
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
