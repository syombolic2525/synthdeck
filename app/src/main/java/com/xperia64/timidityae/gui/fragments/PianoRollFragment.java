/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.fragments;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.fragment.app.Fragment;
import androidx.preference.PreferenceManager;

import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.gui.PianoRollView;
import com.xperia64.timidityae.synth.MidiNoteTimeline;
import com.xperia64.timidityae.util.SettingsStorage;

/**
 * 60fps audio-synced Studio Piano Roll fragment.
 *
 * <p>Automatically parses the playing MIDI file on a background thread so
 * upcoming notes glide smoothly toward the keyboard and trigger right at the
 * strike line when heard. Smoothly interpolates between audio clock ticks at
 * 60fps and falls back cleanly to live active-voice mode for tracker modules.</p>
 */
public class PianoRollFragment extends Fragment {

	private static final String PREF_VERTICAL = "piano_roll_vertical";
	private static final long LIVE_POLL_INTERVAL_MS = 55L;

	private PianoRollView rollView;
	private TextView summary;
	private TextView modeBtn;
	private int[] masks;
	private boolean running;
	private boolean verticalMode;

	// Async timeline loader state
	private String loadedSongKey;
	private int loadGeneration;

	// 60fps smooth clock state
	private long lastFrameUptimeMs = 0L;
	private long lastLivePollUptimeMs = 0L;
	private long lastSummaryUptimeMs = 0L;
	private double smoothPlayheadMs = 0.0;
	private long lastEngineMs = -1L;

	private final Runnable frameLoop = new Runnable() {
		@Override
		public void run() {
			if (!running || rollView == null) return;
			tickFrame();
			rollView.postOnAnimation(this);
		}
	};

	@Override
	public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
		return inflater.inflate(R.layout.piano_roll_fragment, container, false);
	}

	@Override
	public void onViewCreated(View view, Bundle savedInstanceState) {
		rollView = view.findViewById(R.id.pianoRollView);
		summary = view.findViewById(R.id.pianoRollSummary);
		modeBtn = view.findViewById(R.id.pianoRollModeBtn);
		masks = new int[Math.max(1, JNIHandler.MAX_CHANNELS) * 4];

		SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
		verticalMode = prefs.getBoolean(PREF_VERTICAL, false);
		rollView.setVerticalFalling(verticalMode);
		updateModeButtonLabel();

		if (modeBtn != null) {
			modeBtn.setOnClickListener(new View.OnClickListener() {
				@Override
				public void onClick(View v) {
					verticalMode = !verticalMode;
					if (rollView != null) rollView.setVerticalFalling(verticalMode);
					updateModeButtonLabel();
					if (getContext() != null) {
						PreferenceManager.getDefaultSharedPreferences(getContext())
								.edit().putBoolean(PREF_VERTICAL, verticalMode).apply();
					}
				}
			});
		}
		ensureTimelineLoaded();
	}

	private void updateModeButtonLabel() {
		if (modeBtn == null || !isAdded()) return;
		modeBtn.setText(verticalMode ? R.string.piano_orient_vert : R.string.piano_orient_horiz);
	}

	@Override
	public void onResume() {
		super.onResume();
		running = true;
		lastFrameUptimeMs = SystemClock.uptimeMillis();
		lastEngineMs = -1L;
		if (rollView != null) {
			rollView.removeCallbacks(frameLoop);
			rollView.postOnAnimation(frameLoop);
		}
	}

	@Override
	public void onPause() {
		running = false;
		if (rollView != null) rollView.removeCallbacks(frameLoop);
		super.onPause();
	}

	@Override
	public void onDestroyView() {
		running = false;
		if (rollView != null) rollView.removeCallbacks(frameLoop);
		rollView = null;
		summary = null;
		modeBtn = null;
		super.onDestroyView();
	}

	private void ensureTimelineLoaded() {
		final String path = JNIHandler.currentSongPath;
		final boolean trimSilence = !JNIHandler.isUsingFluidSynth() && !SettingsStorage.preserveSilence;
		final String key = (path == null ? "" : path) + "|" + trimSilence;
		if (key.equals(loadedSongKey)) return;
		loadedSongKey = key;
		final int gen = ++loadGeneration;
		smoothPlayheadMs = 0.0;
		lastEngineMs = -1L;
		if (path == null || path.isEmpty()) {
			if (rollView != null) rollView.setTimeline(null);
			return;
		}
		new Thread(new Runnable() {
			@Override
			public void run() {
				MidiNoteTimeline tl = MidiNoteTimeline.parseFile(path);
				if (tl != null && trimSilence) {
					tl = tl.trimLeadingSilence();
				}
				final MidiNoteTimeline parsed = tl;
				if (getActivity() == null) return;
				getActivity().runOnUiThread(new Runnable() {
					@Override
					public void run() {
						if (gen != loadGeneration || rollView == null || !isAdded()) return;
						rollView.setTimeline(parsed);
					}
				});
			}
		}, "timidity-midi-timeline").start();
	}

	private void tickFrame() {
		if (rollView == null || !isAdded()) return;
		ensureTimelineLoaded();

		final long nowUptime = SystemClock.uptimeMillis();
		final long dt = Math.max(0L, Math.min(100L, nowUptime - lastFrameUptimeMs));
		lastFrameUptimeMs = nowUptime;

		final boolean engine = JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY;
		if (engine && rollView.hasTimeline()) {
			long engineMs = JNIHandler.getAudiblePlaybackTimeMs();
			boolean playing = JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING;
			if (lastEngineMs < 0L || Math.abs(engineMs - smoothPlayheadMs) > 140.0) {
				// Snap immediately on start, seek, or large discontinuity
				smoothPlayheadMs = engineMs;
			} else if (playing) {
				double speed = (JNIHandler.playbackPercentage > 0 ? JNIHandler.playbackPercentage : 100) / 100.0;
				smoothPlayheadMs += dt * speed;
				// Gently phase-lock to exact speaker clock so drift never exceeds ~15ms
				smoothPlayheadMs += (engineMs - smoothPlayheadMs) * 0.28;
			} else {
				smoothPlayheadMs = engineMs;
			}
			lastEngineMs = engineMs;
			rollView.setPlayheadMs((float) smoothPlayheadMs);
		} else if (nowUptime - lastLivePollUptimeMs >= LIVE_POLL_INTERVAL_MS) {
			lastLivePollUptimeMs = nowUptime;
			if (masks.length != Math.max(1, JNIHandler.MAX_CHANNELS) * 4) {
				masks = new int[Math.max(1, JNIHandler.MAX_CHANNELS) * 4];
			}
			if (engine) {
				try {
					JNIHandler.fetchActiveNotes(masks);
				} catch (Throwable ignored) {
					java.util.Arrays.fill(masks, 0);
				}
			} else {
				java.util.Arrays.fill(masks, 0);
			}
			rollView.push(masks);
		}

		if (summary != null && nowUptime - lastSummaryUptimeMs >= 150L) {
			lastSummaryUptimeMs = nowUptime;
			if (engine) {
				summary.setText(getString(R.string.meter_poly, JNIHandler.voice, JNIHandler.maxvoice));
			} else {
				summary.setText(R.string.meter_native);
			}
		}
	}
}
