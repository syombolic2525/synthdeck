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
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;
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
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.DocumentFileUtils;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.SettingsStorage;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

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
	// Studio telemetry chips & 6-view direct switcher
	private TextView chipEngine;
	private TextView chipTempo;
	private TextView chipKey;
	private TextView chipVoices;
	private TextView chipAB;
	private TextView[] modePills;
	private ArtFragment artsy;
	private TrackFragment tracky;
	private LyricFragment lyrical;
	private MeterFragment metery;
	private PianoRollFragment rollFrag;
	private SpectrumFragment specFrag;
	private int totalMinutes;
	private int totalSeconds;
	private int currMinutes;
	private int currSeconds;
	private int fragMode = 0; // 0=Art, 1=Mixer, 2=Lyrics, 3=Meters, 4=PianoRoll, 5=Spectrum
	private boolean ffrw = false;
	private boolean enabledControls = false;
	public boolean canEnablePlay = true;
	private boolean shouldUpdateSeekBar = false;
	private int abA = -1;
	private int abB = -1;
	private long lastAbSeek = 0L;
	public AlertDialog midiInfoDialog;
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
			fragMode = savedInstanceState.getInt("state_frag_mode", 0);
		}
	}

	@Override
	public void onSaveInstanceState(Bundle outState) {
		super.onSaveInstanceState(outState);
		outState.putInt("state_frag_mode", fragMode);
	}

	Handler seekHandler = new Handler();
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
				if (JNIHandler.mAudioTrack != null) {
					if ((JNIHandler.exceptional & 1) != 0) {
						Toast.makeText(getActivity(), "Error initializing AudioTrack. Try decreasing the buffer size.", Toast.LENGTH_LONG).show();
						canEnablePlay = true;
						if (mActivity != null) mActivity.stop();
					}
					try {
						if (!enabledControls && (JNIHandler.mAudioTrack.getPlaybackHeadPosition() >= 500 || JNIHandler.currTime > 0)) {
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
			if (fragMode == 1 && tracky != null) {
				tracky.updateList();
			}
			if (midiInfoDialog != null && midiInfoDialog.isShowing()) {
				if (tempo != null)
					tempo.setText(String.format(getResources().getString(R.string.mop_tempo), JNIHandler.playbackPercentage, displayBpm()));
				if (pitch != null)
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
			checkABRepeat();
			if (getActivity() != null && !changingTime) {
				shouldUpdateSeekBar = false;
				totalSeconds = Math.max(0, JNIHandler.maxTime);
				currSeconds = Math.max(0, JNIHandler.currTime);
				if ((JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER)) {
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
				getActivity().runOnUiThread(new Runnable() {
					@Override
					public void run() {
						if (!isAdded() || trackBar == null) return;
						trackBar.setMax(JNIHandler.maxTime);
						trackBar.setProgress(JNIHandler.currTime);
						if (timeElapsed != null) {
							timeElapsed.setText(String.format(Locale.US, "%d:%02d", currMinutes, currSeconds));
						}
						if (timeCounter != null) {
							timeCounter.setText(String.format(Locale.US, "%d:%02d", totalMinutes, totalSeconds));
						}
						updateTelemetryChips();
					}
				});
				seekHandler.removeCallbacks(seekbarUpdater);
				seekHandler.postDelayed(seekbarUpdater, 500);
			} else {
				shouldUpdateSeekBar = true;
			}
		}
	}

	private void updateTelemetryChips() {
		if (!isAdded() || getContext() == null) return;
		if (chipEngine != null) {
			String eng = com.xperia64.timidityae.synth.EngineManager.active(getContext()).displayName();
			int rate = JNIHandler.getRate();
			if (rate <= 0) rate = SettingsStorage.audioRate;
			String khz = (rate % 1000 == 0) ? (rate / 1000) + "kHz" : String.format(Locale.US, "%.1fkHz", rate / 1000.0);
			chipEngine.setText(eng + " · " + khz);
		}
		boolean isMidiEngine = JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY;
		if (chipTempo != null) {
			chipTempo.setVisibility(isMidiEngine ? View.VISIBLE : View.GONE);
			int pct = JNIHandler.playbackPercentage > 0 ? JNIHandler.playbackPercentage : 100;
			chipTempo.setText(displayBpm() + " BPM" + (pct != 100 ? " (" + pct + "%)" : ""));
			chipTempo.setActivated(pct != 100);
		}
		if (chipKey != null) {
			chipKey.setVisibility(isMidiEngine ? View.VISIBLE : View.GONE);
			int k = JNIHandler.keyOffset;
			chipKey.setText(getString(R.string.chip_key, (k > 0 ? "+" : "") + k));
			chipKey.setActivated(k != 0);
		}
		if (chipVoices != null) {
			chipVoices.setVisibility(isMidiEngine ? View.VISIBLE : View.GONE);
			chipVoices.setText(JNIHandler.voice + "/" + Math.max(1, JNIHandler.maxvoice));
		}
		if (chipAB != null) {
			if (abA >= 0 && abB > abA) {
				chipAB.setText("A-B " + formatTime(abA) + "-" + formatTime(abB));
				chipAB.setActivated(true);
			} else if (abA >= 0) {
				chipAB.setText("A " + formatTime(abA) + "…");
				chipAB.setActivated(true);
			} else {
				chipAB.setText("A-B");
				chipAB.setActivated(false);
			}
		}
		if (songSubtitle != null && getContext() != null) {
			String sf = com.xperia64.timidityae.util.SoundfontVault.activeSummary(getContext());
			songSubtitle.setText(sf);
		}
	}

	private void syncModePills() {
		if (modePills == null) return;
		// modePills order: [0:Art(0), 1:Piano(4), 2:Mixer(1), 3:FFT(5), 4:Meters(3), 5:Lyrics(2)]
		final int[] modeForPill = {0, 4, 1, 5, 3, 2};
		for (int i = 0; i < modePills.length; i++) {
			if (modePills[i] != null) {
				modePills[i].setSelected(fragMode == modeForPill[i]);
			}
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
		shuffleButton.setImageResource(R.drawable.ic_studio_shuffle);
		if (shuffleMode == 0) {
			shuffleButton.setImageTintList(android.content.res.ColorStateList.valueOf(muted));
			shuffleButton.setAlpha(0.45f);
		} else {
			shuffleButton.setImageTintList(android.content.res.ColorStateList.valueOf(primary));
			shuffleButton.setAlpha(1.0f);
		}
	}

	@Override
	public void onAttach(Context activity) {
		super.onAttach(activity);
		if (activity instanceof TimidityActivity) {
			mActivity = (TimidityActivity) activity;
		}
		if (Globals.shouldRestore && getActivity() != null) {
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
		chipEngine = v.findViewById(R.id.chipEngine);
		chipTempo = v.findViewById(R.id.chipTempo);
		chipKey = v.findViewById(R.id.chipKey);
		chipVoices = v.findViewById(R.id.chipVoices);
		chipAB = v.findViewById(R.id.chipAB);
		modePills = new TextView[]{
				v.findViewById(R.id.modeArt),
				v.findViewById(R.id.modeRoll),
				v.findViewById(R.id.modeMixer),
				v.findViewById(R.id.modeSpectrum),
				v.findViewById(R.id.modeMeters),
				v.findViewById(R.id.modeLyrics)
		};
		return v;
	}

	@Override
	public void onDestroyView() {
		seekHandler.removeCallbacks(seekbarUpdater);
		if (midiInfoDialog != null && midiInfoDialog.isShowing()) {
			try { midiInfoDialog.dismiss(); } catch (Exception ignored) {}
		}
		midiInfoDialog = null;
		super.onDestroyView();
	}

	public void pauseStop(boolean cmd, final boolean arg) {
		if (getActivity() == null) return;
		if (cmd) {
			getActivity().runOnUiThread(new Runnable() {
				@Override
				public void run() {
					if (playButton != null) {
						playButton.setImageResource(arg ? R.drawable.ic_studio_play : R.drawable.ic_studio_pause);
						playButton.setEnabled(true);
					}
					if (mActivity != null) mActivity.updateMiniPlayerState(!arg);
				}
			});
		} else {
			seekHandler.removeCallbacks(seekbarUpdater);
			getActivity().runOnUiThread(new Runnable() {
				@Override
				public void run() {
					if (trackBar != null) {
						trackBar.setProgress(0);
						trackBar.setMax(0);
						trackBar.setEnabled(false);
					}
					if (timeElapsed != null) timeElapsed.setText("0:00");
					if (timeCounter != null) timeCounter.setText("0:00");
					if (rewindButton != null) rewindButton.setEnabled(false);
					if (fastForwardButton != null) fastForwardButton.setEnabled(false);
					if (playButton != null) {
						if (canEnablePlay) playButton.setEnabled(true);
						playButton.setImageResource(R.drawable.ic_studio_play);
					}
					updateTelemetryChips();
					if (mActivity != null) mActivity.updateMiniPlayerState(false);
				}
			});
		}
	}

	@SuppressLint("Recycle")
	@Override
	public void onViewCreated(View view, Bundle savedInstanceState) {
		super.onViewCreated(view, savedInstanceState);
		if (songTitle != null) songTitle.setSelected(true);
		setInterface(fragMode);
		updateTelemetryChips();
		updateLoopButtonIcon();
		updateShuffleButtonIcon();

		final int[] modeForPill = {0, 4, 1, 5, 3, 2};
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
		if (chipEngine != null) chipEngine.setOnClickListener(openControls);
		if (chipTempo != null) chipTempo.setOnClickListener(openControls);
		if (chipKey != null) chipKey.setOnClickListener(openControls);
		if (controlsButton != null) controlsButton.setOnClickListener(openControls);
		if (chipVoices != null) {
			chipVoices.setOnClickListener(new OnClickListener() {
				@Override
				public void onClick(View v) {
					setInterface(3);
				}
			});
		}
		if (chipAB != null) {
			chipAB.setOnClickListener(new OnClickListener() {
				@Override
				public void onClick(View v) {
					toggleABRepeat();
					updateTelemetryChips();
				}
			});
		}
		previousButton.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View arg0) {
				canEnablePlay = false;
				playButton.setEnabled(false);
				mActivity.prev();
			}
		});
		rewindButton.setEnabled(false);
		rewindButton.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {
				ffrw = true;
				int to = trackBar.getProgress() - ((JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER) ? 3000 : 3);
				to = (to > trackBar.getMax() ? trackBar.getMax() : to < 0 ? 0 : to);
				trackBar.setProgress(to);
			}

		});
		rewindButton.setOnLongClickListener(new OnLongClickListener() {

			private Handler mHandler = new Handler();
			int count;
			int mult;

			@Override
			public boolean onLongClick(View arg0) {
				count = 0;
				mult = 1;
				ffrw = true;
				mHandler.post(mAction);
				return true;
			}

			Runnable mAction = new Runnable() {
				@Override
				public void run() {
					changingTime = true;
					int to = trackBar.getProgress() - (3 * mult * ((JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER) ? 1000 : 1));
					to = (to > trackBar.getMax() ? trackBar.getMax() : to < 0 ? 0 : to);
					trackBar.setProgress(to);
					if (rewindButton.isPressed()) {
						if (count++ > 5) {
							count = 0;
							mult++;
						}
						mHandler.postDelayed(this, 500);
					} else {
						changingTime = false;
						if (JNIHandler.mediaBackendFormat != JNIHandler.MediaFormat.FMT_MEDIAPLAYER)
							mActivity.seek(trackBar.getProgress());
						seekUpdation();
					}
				}
			};

		});
		playButton.setEnabled(false); // >
		playButton.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View arg0) {
				if (JNIHandler.isActive()) {
					mActivity.pause();
				} else {
					arg0.setEnabled(false);
					mActivity.play();
				}
			}
		});
		fastForwardButton.setEnabled(false);
		fastForwardButton.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {
				ffrw = true;
				int to = trackBar.getProgress() + ((JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER) ? 3000 : 3);
				to = (to > trackBar.getMax() ? trackBar.getMax() : to < 0 ? 0 : to);
				trackBar.setProgress(to);
			}

		});
		fastForwardButton.setOnLongClickListener(new OnLongClickListener() {

			private Handler mHandler = new Handler();
			int count;
			int mult;

			@Override
			public boolean onLongClick(View arg0) {
				count = 0;
				mult = 1;
				ffrw = true;
				mHandler.post(mAction);
				return true;
			}

			Runnable mAction = new Runnable() {
				@Override
				public void run() {
					changingTime = true;
					int to = trackBar.getProgress() + (3 * mult * ((JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER) ? 1000 : 1));
					to = (to > trackBar.getMax() ? trackBar.getMax() : to < 0 ? 0 : to);
					trackBar.setProgress(to);
					if (fastForwardButton.isPressed()) {
						if (count++ > 5) {
							count = 0;
							mult++;
						}
						mHandler.postDelayed(this, 500);
					} else {
						changingTime = false;
						if (JNIHandler.mediaBackendFormat != JNIHandler.MediaFormat.FMT_MEDIAPLAYER)
							mActivity.seek(trackBar.getProgress());
						seekUpdation();
					}
				}
			};

		});
		nextButton.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View arg0) {
				canEnablePlay = false;
				playButton.setEnabled(false);
				mActivity.next();
			}
		});
		shuffleButton.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View arg0) {
				if (++shuffleMode > 2) shuffleMode = 0;
				updateShuffleButtonIcon();
				if (mActivity != null) mActivity.shuffle(shuffleMode);
			}
		});
		loopButton.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(final View arg0) {
				if (++loopMode > 2) loopMode = 0;
				updateLoopButtonIcon();
				if (mActivity != null) mActivity.loop(loopMode);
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
				if (arg2 || ffrw) {
					if (arg0.isEnabled() && ((JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER) || ffrw)) {
						if (mActivity != null) mActivity.seek(arg1);
					}
					if (!fastForwardButton.isPressed() && !rewindButton.isPressed())
						ffrw = false;
					totalSeconds = Math.max(0, arg0.getMax());
					currSeconds = Math.max(0, arg1);
					if (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER) {
						totalSeconds /= 1000;
						currSeconds /= 1000;
					}
					totalMinutes = totalSeconds / 60;
					totalSeconds %= 60;
					currMinutes = currSeconds / 60;
					currSeconds %= 60;
					if (getActivity() != null) {
						getActivity().runOnUiThread(new Runnable() {
							@Override
							public void run() {
								if (timeElapsed != null) {
									timeElapsed.setText(String.format(Locale.US, "%d:%02d", currMinutes, currSeconds));
								}
								if (timeCounter != null) {
									timeCounter.setText(String.format(Locale.US, "%d:%02d", totalMinutes, totalSeconds));
								}
							}
						});
					}
				}
			}

			@Override
			public void onStartTrackingTouch(SeekBar arg0) {
				changingTime = true;
			}

			@Override
			public void onStopTrackingTouch(SeekBar arg0) {

				changingTime = false;
				if (JNIHandler.mediaBackendFormat != JNIHandler.MediaFormat.FMT_MEDIAPLAYER)
					mActivity.seek(arg0.getProgress());
				if (shouldUpdateSeekBar)
					seekUpdation();
			}

		});

		trackBar.setIndeterminate(false);
	}

	public void play(final int seekBarTime, final String title, final int shuffleMode, final int loopMode) {
		this.shuffleMode = shuffleMode;
		this.loopMode = loopMode;
		play(seekBarTime, title);
		if (getActivity() != null) {
			getActivity().runOnUiThread(new Runnable() {
				@Override
				public void run() {
					updateLoopButtonIcon();
					updateShuffleButtonIcon();
				}
			});
		}
	}

	public void play(final int seekBarTime, final String title) {
		seekHandler.removeCallbacks(seekbarUpdater);
		enabledControls = false;
		abA = abB = -1;
		canEnablePlay = false;
		if (playButton != null) playButton.setEnabled(false);
		if (tracky != null) tracky.reset();
		if (midiInfoDialog != null && midiInfoDialog.isShowing()) {
			try { midiInfoDialog.dismiss(); } catch (Exception ignored) {}
			midiInfoDialog = null;
		}
		if (getActivity() != null) {
			getActivity().runOnUiThread(new Runnable() {
				@Override
				public void run() {
					boolean paused = JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED;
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
					}
					updateTelemetryChips();
					seekUpdation();
					if (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY) {
						lyricUpdation();
					}
					if (mActivity != null) mActivity.updateMiniPlayer(title, !paused);
				}
			});
		}
		if ((JNIHandler.mediaBackendFormat != JNIHandler.MediaFormat.FMT_TIMIDITY) && fragMode != 0 && fragMode != 5) {
			setInterface(0);
		}
	}

	public void incrementInterface() {
		final int[] cycle = {0, 4, 1, 5, 3, 2};
		int next = 0;
		for (int i = 0; i < cycle.length; i++) {
			if (cycle[i] == fragMode) {
				next = cycle[(i + 1) % cycle.length];
				break;
			}
		}
		setInterface(next);
	}

	public void setInterface(int which) {
		if (!isAdded() || getView() == null) {
			fragMode = which;
			return;
		}
		int target = which;
		if (target < 0 || target > 5) target = 0;
		boolean isMidi = JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY;
		// Allow Art (0) and Spectrum (5) for all backends; MIDI visualizers/mixer on MIDI backend
		if (!isMidi && target != 0 && target != 5) {
			target = 0;
		}
		fragMode = target;
		syncModePills();
		FragmentManager fm = getChildFragmentManager();
		FragmentTransaction ft = fm.beginTransaction();
		switch (fragMode) {
			case 0:
				artsy = new ArtFragment();
				ft.replace(R.id.midiContainer, artsy);
				break;
			case 1:
				tracky = new TrackFragment();
				ft.replace(R.id.midiContainer, tracky);
				break;
			case 2:
				lyrical = new LyricFragment();
				ft.replace(R.id.midiContainer, lyrical);
				break;
			case 3:
				metery = new MeterFragment();
				ft.replace(R.id.midiContainer, metery);
				break;
			case 4:
				rollFrag = new PianoRollFragment();
				ft.replace(R.id.midiContainer, rollFrag);
				break;
			case 5:
				specFrag = new SpectrumFragment();
				ft.replace(R.id.midiContainer, specFrag);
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
		AlertDialog.Builder midiInfoDialogBuilder = new AlertDialog.Builder(getActivity());
		View midiDialogView = getActivity().getLayoutInflater().inflate(R.layout.midi_options, null);
		Button speedUp = (Button) midiDialogView.findViewById(R.id.speedUp);
		Button slowDown = (Button) midiDialogView.findViewById(R.id.slowDown);
		Button keyUp = (Button) midiDialogView.findViewById(R.id.keyUp);
		Button keyDown = (Button) midiDialogView.findViewById(R.id.keyDown);
		Button vplus = (Button) midiDialogView.findViewById(R.id.vplus);
		Button vminus = (Button) midiDialogView.findViewById(R.id.vminus);
		Button export = (Button) midiDialogView.findViewById(R.id.exportButton);
		Button saveCfg = (Button) midiDialogView.findViewById(R.id.saveCfg);
		Button loadCfg = (Button) midiDialogView.findViewById(R.id.loadCfg);
		Button savedefCfg = (Button) midiDialogView.findViewById(R.id.savedefCfg);
		final Button deldefCfg = (Button) midiDialogView.findViewById(R.id.deldefCfg);
		deldefCfg.setEnabled(new File(mActivity.currSongName + ".def.tcf").exists() || new File(mActivity.currSongName + ".def.tzf").exists());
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
				if (!fromUser) return;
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
				if (!fromUser) return;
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
			}

		});
		slowDown.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {
				JNIHandler.controlTimidity(Constants.jni_tim_speeddown, 1);
				JNIHandler.tempoCount--;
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
				mActivity.dynExport(true);
			}

		});
		saveCfg.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {
				mActivity.saveCfg();
			}

		});
		loadCfg.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {
				mActivity.loadCfg();
			}

		});
		savedefCfg.setOnClickListener(new OnClickListener() {

			@Override
			public void onClick(View arg0) {

				String value1;
				String value2;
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
				} else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && DocumentFileUtils.docFileDevice != null) {
					// TODO
					// Write the file to getExternalFilesDir, then move it with the Uri
					// We need to tell JNIHandler that movement is needed.
					// This is pretty much done now?
					String[] tmp = DocumentFileUtils.getExternalFilePaths(getActivity(), mActivity.currSongName);
					probablyTheDirectory = tmp[0];
					probablyTheRoot = tmp[1];
					if (probablyTheDirectory.length() > 1) {
						needRename1 = (mActivity.currSongName).substring(mActivity.currSongName.indexOf(probablyTheRoot) + probablyTheRoot.length()) + (SettingsStorage.compressCfg ? ".def.tzf" : ".def.tcf");
						needRename2 = (mActivity.currSongName).substring(mActivity.currSongName.indexOf(probablyTheRoot) + probablyTheRoot.length()) + (SettingsStorage.compressCfg ? ".def.tcf" : ".def.tzf");
						value1 = probablyTheDirectory + mActivity.currSongName.substring(mActivity.currSongName.lastIndexOf('/')) + (SettingsStorage.compressCfg ? ".def.tzf" : ".def.tcf");
						value2 = probablyTheDirectory + mActivity.currSongName.substring(mActivity.currSongName.lastIndexOf('/')) + (SettingsStorage.compressCfg ? ".def.tcf" : ".def.tzf");
					} else {
						Toast.makeText(getActivity(), "Could not write config file. Did you give Timidity write access to the root of your external sd card?", Toast.LENGTH_SHORT).show();
						return;
					}
				} else {
					if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
						Toast.makeText(getActivity(), "Could not write config file. Did you give Timidity write access to the root of your external sd card?", Toast.LENGTH_SHORT).show();
					} else {
						Toast.makeText(getActivity(), "Could not write config file. Permission denied.", Toast.LENGTH_SHORT).show();
					}
					return;
				}
				final String finalval1 = value1;
				final String finalval2 = value2;
				final String needToRename1 = needRename1;
				final String needToRename2 = needRename2;
				final String probRoot = probablyTheRoot;
				if (alreadyExists) {
					AlertDialog dialog = new AlertDialog.Builder(mActivity).create();
					dialog.setTitle("Warning");
					dialog.setMessage("Overwrite default config file?");
					dialog.setCancelable(false);
					dialog.setButton(DialogInterface.BUTTON_POSITIVE, getResources().getString(android.R.string.yes), new DialogInterface.OnClickListener() {
						public void onClick(DialogInterface dialog, int buttonId) {
							if (!canWrite && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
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

				if (new File(mActivity.currSongName + ".def.tcf").exists() || new File(mActivity.currSongName + ".def.tzf").exists()) {
					boolean aWrite = true;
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
					AlertDialog dialog = new AlertDialog.Builder(mActivity).create();
					dialog.setTitle("Warning");
					dialog.setMessage("Really delete default config file?");
					dialog.setCancelable(false);
					dialog.setButton(DialogInterface.BUTTON_POSITIVE, getResources().getString(android.R.string.yes), new DialogInterface.OnClickListener() {
						public void onClick(DialogInterface dialog, int buttonId) {

							if (!canWrite && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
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
		x.setSelection(JNIHandler.currsamp);
		if (Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.ICE_CREAM_SANDWICH)
			midiDialogView.setBackgroundColor(SettingsStorage.theme == 1 ? Color.WHITE : Color.BLACK);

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
		if (fragMode == 0 && artsy != null && getActivity() != null) {
			artsy.setArt(Globals.currArt, getActivity());
		}
	}

	/**
	 * A-B repeat, driven from the overflow menu: the first press marks A, the
	 * second marks B and starts looping, the third clears both. The seek itself
	 * is done through the service so it works on both back ends.
	 */
	public void toggleABRepeat() {
		if (getActivity() == null) return;
		if (abB > abA && abA >= 0) {
			abA = abB = -1;
			Toast.makeText(getActivity(), R.string.ab_cleared, Toast.LENGTH_SHORT).show();
			return;
		}
		if (abA < 0) {
			abA = JNIHandler.currTime;
			abB = -1;
			Toast.makeText(getActivity(), getString(R.string.ab_a_set, formatTime(abA)), Toast.LENGTH_LONG).show();
			return;
		}
		int now = JNIHandler.currTime;
		int minSpan = (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER) ? 500 : 1;
		if (now <= abA + minSpan) {
			Toast.makeText(getActivity(), R.string.ab_too_short, Toast.LENGTH_SHORT).show();
			return;
		}
		abB = now;
		Toast.makeText(getActivity(), getString(R.string.ab_b_set, formatTime(abA), formatTime(abB)), Toast.LENGTH_LONG).show();
	}

	private void checkABRepeat() {
		if (abA < 0 || abB <= abA || mActivity == null) return;
		long now = System.currentTimeMillis();
		if (now - lastAbSeek < 1200L) return;
		int guard = (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER) ? 250 : 0;
		if (JNIHandler.currTime >= abB - guard) {
			lastAbSeek = now;
			mActivity.seek(abA);
		}
	}

	private String formatTime(int ms) {
		if (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER) ms /= 1000;
		return String.format(Locale.US, "%d:%02d", ms / 60, ms % 60);
	}

	public void showSoxDialog() {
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
		new SoxEffectsDialog().create(getActivity(), getActivity().getLayoutInflater());
	}
}
