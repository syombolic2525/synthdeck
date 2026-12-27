/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.fragments;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.TypefaceSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.preference.PreferenceManager;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.gui.PianoRollClockSmoother;
import com.xperia64.timidityae.gui.PianoRollView;
import com.xperia64.timidityae.synth.AudioLatencyMonitor;
import com.xperia64.timidityae.synth.MidiNoteTimeline;
import com.xperia64.timidityae.util.DocStage;
import com.xperia64.timidityae.util.SettingsStorage;
import android.net.Uri;
import java.io.InputStream;

import java.util.Locale;

/**
 * 60fps audio-synced Studio Piano Roll fragment.
 *
 * <p>Automatically parses the playing MIDI file on a background thread (with a
 * 1-entry cache for instant tab switching) so upcoming notes glide smoothly
 * toward the keyboard and trigger at the strike line in sync with speaker or
 * Bluetooth audio output. Uses {@link PianoRollClockSmoother} for monotonic
 * interpolation and {@link AudioLatencyMonitor} for route-aware latency
 * compensation and live user calibration.</p>
 */
public class PianoRollFragment extends Fragment {

	private static final String PREF_VERTICAL = "piano_roll_vertical";
	private static final String PREF_SPEED_PERCENT = "piano_roll_speed_percent";
	private static final String PREF_OFFSET_BT_MS = AudioLatencyMonitor.PREF_OFFSET_BT_MS;
	private static final String PREF_OFFSET_LOCAL_MS = AudioLatencyMonitor.PREF_OFFSET_LOCAL_MS;
	private static final long LIVE_POLL_INTERVAL_MS = 55L;
	private static final long LATENCY_POLL_INTERVAL_MS = 250L;
	private static final int OFFSET_MIN_MS = -300;
	private static final int OFFSET_MAX_MS = 300;
	private static final int OFFSET_STEP_MS = 5;

	// 1-entry static cache for instant tab switches with zero flash or re-parse
	private static volatile String cachedSongKey;
	private static volatile MidiNoteTimeline cachedTimeline;

	private PianoRollView rollView;
	private TextView summary;
	private TextView modeBtn;
	private TextView speedBtn;
	private TextView latencyBtn;
	private AlertDialog calibrationDialog;
	private AlertDialog speedDialog;
	private AlertDialog styleDialog;
	private int[] masks;
	private boolean running;
	private boolean verticalMode;
	private int speedPercent = PianoRollView.SPEED_DEFAULT_PERCENT;

	// Async timeline loader state
	private final Handler mainHandler = new Handler(Looper.getMainLooper());
	private String loadedSongKey;
	private int loadGeneration;

	// 60fps smooth clock & latency state
	private final PianoRollClockSmoother smoother = new PianoRollClockSmoother();
	private AudioLatencyMonitor.Snapshot latencySnap;
	private int btUserOffsetMs = 0;
	private int localUserOffsetMs = 0;
	private int lastRenderedEffectiveLatencyMs = Integer.MIN_VALUE;
	private boolean lastRenderedIsBt = false;
	private long lastFrameUptimeMs = 0L;
	private long lastLivePollUptimeMs = 0L;
	private long lastSummaryUptimeMs = 0L;
	private long lastLatencyPollUptimeMs = 0L;
	private int lastSummaryVoice = Integer.MIN_VALUE;
	private int lastSummaryMaxVoice = Integer.MIN_VALUE;
	private boolean lastSummaryEngine = false;
	private boolean lastSummaryInitialized = false;
	private long pausedSettleUntilUptimeMs = 0L;

	private final Runnable frameLoop = new Runnable() {
		@Override
		public void run() {
			if (!running || rollView == null) return;
			tickFrame();
			JNIHandler.PlaybackState st = JNIHandler.state;
			if (st == JNIHandler.PlaybackState.STATE_PLAYING
					|| st == JNIHandler.PlaybackState.STATE_SEEKING
					|| st == JNIHandler.PlaybackState.STATE_RESUMING) {
				rollView.postOnAnimation(this);
			} else if (st == JNIHandler.PlaybackState.STATE_LOADING
					|| (st == JNIHandler.PlaybackState.STATE_PAUSED && SystemClock.uptimeMillis() < pausedSettleUntilUptimeMs)) {
				rollView.postDelayed(this, 50L);
			}
		}
	};

	public void wakeFrameLoop() {
		if (!running || rollView == null) return;
		long now = SystemClock.uptimeMillis();
		lastFrameUptimeMs = now;
		JNIHandler.PlaybackState st = JNIHandler.state;
		if (st == JNIHandler.PlaybackState.STATE_PLAYING
				|| st == JNIHandler.PlaybackState.STATE_LOADING
				|| st == JNIHandler.PlaybackState.STATE_SEEKING
				|| st == JNIHandler.PlaybackState.STATE_RESUMING) {
			smoother.reset();
		} else if (st == JNIHandler.PlaybackState.STATE_PAUSED) {
			pausedSettleUntilUptimeMs = now + 600L;
		}
		rollView.removeCallbacks(frameLoop);
		rollView.postOnAnimation(frameLoop);
	}

	@Override
	public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
		return inflater.inflate(R.layout.piano_roll_fragment, container, false);
	}

	@Override
	public void onViewCreated(View view, Bundle savedInstanceState) {
		rollView = view.findViewById(R.id.pianoRollView);
		summary = view.findViewById(R.id.pianoRollSummary);
		modeBtn = view.findViewById(R.id.pianoRollModeBtn);
		speedBtn = view.findViewById(R.id.pianoRollSpeedBtn);
		latencyBtn = view.findViewById(R.id.pianoRollLatencyBtn);
		masks = new int[64 * 4];

		SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
		verticalMode = prefs.getBoolean(PREF_VERTICAL, false);
		speedPercent = PianoRollView.clampSpeedPercent(
				prefs.getInt(PREF_SPEED_PERCENT, PianoRollView.SPEED_DEFAULT_PERCENT));
		btUserOffsetMs = clampOffset(prefs.getInt(PREF_OFFSET_BT_MS, 0));
		localUserOffsetMs = clampOffset(prefs.getInt(PREF_OFFSET_LOCAL_MS, 0));

		rollView.setVerticalFalling(verticalMode);
		rollView.setSpeedPercent(speedPercent);
		rollView.setOnSpeedChangeListener(new PianoRollView.OnSpeedChangeListener() {
			@Override
			public void onSpeedChanged(int newSpeedPercent, boolean finished) {
				speedPercent = newSpeedPercent;
				updateSpeedChip();
				if (finished) {
					persistSpeedPercent(newSpeedPercent);
				}
			}
		});
		updateModeButtonLabel();
		updateSpeedChip();
		refreshLatencySnapshot(true);

		if (speedBtn != null) {
			speedBtn.setOnClickListener(new View.OnClickListener() {
				@Override
				public void onClick(View v) {
					showSpeedDialog();
				}
			});
			speedBtn.setOnLongClickListener(new View.OnLongClickListener() {
				@Override
				public boolean onLongClick(View v) {
					applySpeedPercent(PianoRollView.SPEED_DEFAULT_PERCENT, true);
					return true;
				}
			});
		}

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

		View styleBtn = view.findViewById(R.id.pianoRollStyleBtn);
		if (styleBtn != null) {
			styleBtn.setOnClickListener(v -> {
				v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
				showStyleQuickDialog();
			});
		}

		if (latencyBtn != null) {
			latencyBtn.setOnClickListener(new View.OnClickListener() {
				@Override
				public void onClick(View v) {
					showLatencyCalibrationDialog();
				}
			});
		}

		// timeline loaded in onResume()/tickFrame()
	}

	private void updateModeButtonLabel() {
		if (modeBtn == null || !isAdded()) return;
		modeBtn.setText(verticalMode ? R.string.piano_orient_vert : R.string.piano_orient_horiz);
	}

	private void showStyleQuickDialog() {
		android.content.Context ctx = getContext();
		android.app.Activity act = getActivity();
		if (ctx == null || act == null || act.isFinishing() || act.isDestroyed() || !isAdded()) return;
		if (styleDialog != null && styleDialog.isShowing()) {
			try { styleDialog.dismiss(); } catch (IllegalArgumentException ignored) {}
		}
		final SharedPreferences prefs = com.xperia64.timidityae.util.SettingsStorage.prefs(ctx);
		final float dp = ctx.getResources().getDisplayMetrics().density;
		android.widget.ScrollView scroll = new android.widget.ScrollView(ctx);
		android.widget.LinearLayout root = new android.widget.LinearLayout(ctx);
		root.setOrientation(android.widget.LinearLayout.VERTICAL);
		root.setPadding(Math.round(20 * dp), Math.round(10 * dp), Math.round(20 * dp), Math.round(6 * dp));
		scroll.addView(root);

		TextView palHeader = new TextView(ctx);
		palHeader.setText(R.string.viz_color);
		palHeader.setTextColor(com.google.android.material.color.MaterialColors.getColor(
				root, com.google.android.material.R.attr.colorPrimary, 0xFF00BFA5));
		palHeader.setTextSize(12f);
		root.addView(palHeader);

		final String[] palVals = getResources().getStringArray(R.array.viz_palette_values);
		final String[] palNames = getResources().getStringArray(R.array.viz_palettes);
		final String[] curPal = {prefs.getString("studioPianoPalette", "studio")};
		android.widget.LinearLayout palRow = new android.widget.LinearLayout(ctx);
		palRow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
		palRow.setPadding(0, Math.round(6 * dp), 0, Math.round(10 * dp));
		final int onPrimaryContainer = com.google.android.material.color.MaterialColors.getColor(
				root, com.google.android.material.R.attr.colorOnPrimaryContainer, 0xFFFFFFFF);
		final int onSurface = com.google.android.material.color.MaterialColors.getColor(
				root, com.google.android.material.R.attr.colorOnSurface, 0xFFE6F0F8);
		final TextView[] palChips = new TextView[Math.min(palVals.length, palNames.length)];
		for (int i = 0; i < palChips.length; i++) {
			final int idx = i;
			TextView chip = new TextView(ctx);
			boolean selected = palVals[i].equals(curPal[0]);
			chip.setText(palNames[i]);
			chip.setTextSize(11.5f);
			chip.setMaxLines(1);
			chip.setEllipsize(android.text.TextUtils.TruncateAt.END);
			chip.setGravity(android.view.Gravity.CENTER);
			chip.setBackgroundResource(R.drawable.bg_studio_chip);
			chip.setPadding(Math.round(4 * dp), Math.round(6 * dp), Math.round(4 * dp), Math.round(6 * dp));
			chip.setSelected(selected);
			chip.setTextColor(selected ? onPrimaryContainer : onSurface);
			android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
					0, Math.round(34 * dp), 1f);
			if (i > 0) lp.setMarginStart(Math.round(4 * dp));
			chip.setLayoutParams(lp);
			chip.setOnClickListener(v -> {
				v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
				curPal[0] = palVals[idx];
				prefs.edit().putString("studioPianoPalette", curPal[0]).apply();
				for (int j = 0; j < palChips.length; j++) {
					boolean active = (j == idx);
					palChips[j].setSelected(active);
					palChips[j].setTextColor(active ? onPrimaryContainer : onSurface);
				}
				if (rollView != null) rollView.refreshStyle();
			});
			palChips[i] = chip;
			palRow.addView(chip);
		}
		root.addView(palRow);

		TextView rangeHeader = new TextView(ctx);
		rangeHeader.setText(R.string.viz_roll_range);
		rangeHeader.setTextColor(com.google.android.material.color.MaterialColors.getColor(
				root, com.google.android.material.R.attr.colorPrimary, 0xFF00BFA5));
		rangeHeader.setTextSize(12f);
		root.addView(rangeHeader);

		final String[] rangeVals = getResources().getStringArray(R.array.viz_roll_range_values);
		final String[] rangeNames = getResources().getStringArray(R.array.viz_roll_ranges);
		final String[] curRange = {prefs.getString(PianoRollView.PREF_KEY_RANGE, PianoRollView.KEY_RANGE_AUTO)};
		android.widget.LinearLayout rangeChipRow = new android.widget.LinearLayout(ctx);
		rangeChipRow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
		rangeChipRow.setPadding(0, Math.round(6 * dp), 0, Math.round(10 * dp));
		final TextView[] rangeChips = new TextView[Math.min(rangeVals.length, rangeNames.length)];
		for (int i = 0; i < rangeChips.length; i++) {
			final int idx = i;
			TextView chip = new TextView(ctx);
			boolean selected = rangeVals[i].equals(curRange[0]);
			chip.setText(rangeNames[i]);
			chip.setTextSize(11.5f);
			chip.setMaxLines(1);
			chip.setEllipsize(android.text.TextUtils.TruncateAt.END);
			chip.setGravity(android.view.Gravity.CENTER);
			chip.setBackgroundResource(R.drawable.bg_studio_chip);
			chip.setPadding(Math.round(4 * dp), Math.round(6 * dp), Math.round(4 * dp), Math.round(6 * dp));
			chip.setSelected(selected);
			chip.setTextColor(selected ? onPrimaryContainer : onSurface);
			android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
					0, Math.round(34 * dp), 1f);
			if (i > 0) lp.setMarginStart(Math.round(4 * dp));
			chip.setLayoutParams(lp);
			chip.setOnClickListener(v -> {
				v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
				curRange[0] = rangeVals[idx];
				prefs.edit().putString(PianoRollView.PREF_KEY_RANGE, curRange[0]).apply();
				for (int j = 0; j < rangeChips.length; j++) {
					boolean active = (j == idx);
					rangeChips[j].setSelected(active);
					rangeChips[j].setTextColor(active ? onPrimaryContainer : onSurface);
				}
				if (rollView != null) rollView.refreshStyle();
			});
			rangeChips[i] = chip;
			rangeChipRow.addView(chip);
		}
		root.addView(rangeChipRow);

		final String[][] toggles = {
				{"studioKeyLight", getString(R.string.viz_glow)},
				{PianoRollView.PREF_MOTION_KEY_DEPTH, getString(R.string.viz_roll_key_depth)},
				{PianoRollView.PREF_MOTION_BEND, getString(R.string.viz_roll_bend)},
				{PianoRollView.PREF_MOTION_VIBRATO, getString(R.string.viz_roll_vibrato)},
				{PianoRollView.PREF_MOTION_DYNAMICS, getString(R.string.viz_roll_dynamics)},
				{PianoRollView.PREF_MOTION_SUSTAIN, getString(R.string.viz_roll_sustain)},
				{PianoRollView.PREF_MOTION_GLIDE, getString(R.string.viz_roll_glide)}
		};
		for (String[] entry : toggles) {
			final String key = entry[0];
			com.google.android.material.materialswitch.MaterialSwitch sw =
					new com.google.android.material.materialswitch.MaterialSwitch(ctx);
			sw.setText(entry[1]);
			sw.setChecked(prefs.getBoolean(key, true));
			sw.setPadding(0, Math.round(2 * dp), 0, Math.round(2 * dp));
			sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
				buttonView.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
				prefs.edit().putBoolean(key, isChecked).apply();
				if (rollView != null) rollView.refreshStyle();
			});
			root.addView(sw);
		}

		AlertDialog dlg = new com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
				.setTitle(R.string.piano_style_title)
				.setView(scroll)
				.setPositiveButton(android.R.string.ok, null)
				.create();
		dlg.setOnDismissListener(d -> {
			if (styleDialog == dlg) styleDialog = null;
		});
		styleDialog = dlg;
		dlg.show();
	}

	@Override
	public void onResume() {
		super.onResume();
		running = true;
		long now = SystemClock.uptimeMillis();
		lastFrameUptimeMs = now;
		lastLatencyPollUptimeMs = now;
		smoother.reset();
		refreshLatencySnapshot(true);
		if (rollView != null) {
			rollView.removeCallbacks(frameLoop);
			{
				ensureTimelineLoaded();
				// onResume timeline load
			}
			if (rollView.hasTimeline()) updateScoreClock(0L);
			rollView.refreshStyle();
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
		if (rollView != null) {
			rollView.setOnSpeedChangeListener(null);
			rollView.removeCallbacks(frameLoop);
		}
		if (calibrationDialog != null) {
			try { calibrationDialog.dismiss(); } catch (IllegalArgumentException ignored) {}
			calibrationDialog = null;
		}
		if (speedDialog != null) {
			try { speedDialog.dismiss(); } catch (IllegalArgumentException ignored) {}
			speedDialog = null;
		}
		if (styleDialog != null) {
			try { styleDialog.dismiss(); } catch (IllegalArgumentException ignored) {}
			styleDialog = null;
		}
		++loadGeneration;
		if (pendingLoad != null) {
			pendingLoad.cancel(false);
			pendingLoad = null;
		}
		loadedSongKey = null;
		lastSummaryInitialized = false;
		lastSummaryUptimeMs = 0L;
		lastRenderedEffectiveLatencyMs = Integer.MIN_VALUE;
		pausedSettleUntilUptimeMs = 0L;
		rollView = null;
		summary = null;
		modeBtn = null;
		speedBtn = null;
		latencyBtn = null;
		mainHandler.removeCallbacksAndMessages(null); super.onDestroyView();
	}

	private void ensureTimelineLoaded() {
		final String path = JNIHandler.currentSongPath;
		final boolean trimSilence = !JNIHandler.isUsingFluidSynth() && !SettingsStorage.preserveSilence;
		final String key = (path == null ? "" : path) + "|" + trimSilence;
		if (key.equals(loadedSongKey)) return;
		if (path == null || path.isEmpty()) {
			loadedSongKey = key;
			++loadGeneration;
			smoother.reset();
			if (rollView != null) rollView.setTimeline(null);
			return;
		}
		if (key.equals(cachedSongKey)) {
			loadedSongKey = key;
			++loadGeneration;
			smoother.reset();
			bindTimeline(cachedTimeline);
			return;
		}
		Context ctx = getContext();
		if (ctx == null) return;
		final Context appCtx = ctx.getApplicationContext();
		loadedSongKey = key;
		final int gen = ++loadGeneration;
		smoother.reset();
		if (rollView != null) rollView.setTimelinePending(true);
		if (pendingLoad != null) pendingLoad.cancel(false);
		pendingLoad = TIMELINE_EXECUTOR.submit(new Runnable() {
			@Override
			public void run() {
				MidiNoteTimeline tl = null;
				Uri docUri = path.startsWith("content://") ? Uri.parse(path) : DocStage.documentForPath(path);
				if (docUri == null) {
					docUri = com.xperia64.timidityae.util.MusicDocument.source(appCtx, path);
				}
				if (docUri == null && !new java.io.File(path).canRead()) {
					docUri = com.xperia64.timidityae.util.SafPathResolver.toDocumentUri(appCtx, path);
				}
				if (docUri != null) {
					try (InputStream in = appCtx.getContentResolver().openInputStream(docUri)) {
						if (in != null) tl = MidiNoteTimeline.parse(in);
					} catch (Exception ignored) {}
				}
				if (tl == null && !path.startsWith("content://")) {
					tl = MidiNoteTimeline.parseFile(path);
				}
				if (tl != null && trimSilence) {
					tl = tl.trimLeadingSilence();
				}
				final MidiNoteTimeline parsed = tl;
				mainHandler.post(new Runnable() {
					@Override
					public void run() {
						if (gen != loadGeneration || rollView == null || !isAdded()) return; if (parsed != null) {
							cachedTimeline = parsed;
							cachedSongKey = key;
						}
						if (gen != loadGeneration || rollView == null || !isAdded()) return;
						bindTimeline(parsed);
					}
				});
			}
		});
	}

	private static final java.util.concurrent.ExecutorService TIMELINE_EXECUTOR =
			java.util.concurrent.Executors.newSingleThreadExecutor();
	private java.util.concurrent.Future<?> pendingLoad;

	private void bindTimeline(MidiNoteTimeline timeline) {
		if (rollView == null) return;
		if (timeline != null) {
			smoother.reset();
			refreshLatencySnapshot(false);
			if (!JNIHandler.hasPlaybackAudioStarted()) {
				rollView.setPlayheadMsImmediate(0f);
			} else {
				updateScoreClock(0L);
			}
		}
		rollView.setTimeline(timeline);
		if (running) {
			wakeFrameLoop();
		}
	}

	private void updateScoreClock(long dt) {
		boolean audioStarted = JNIHandler.hasPlaybackAudioStarted();
		boolean playing = JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING && audioStarted;
		long rawMs = JNIHandler.getPlaybackTimeMs();
		if (rawMs < 0L) {
			return;
		}
		int epoch = JNIHandler.getPlaybackClockEpoch();
		double speed = (JNIHandler.playbackPercentage > 0 ? JNIHandler.playbackPercentage : 100) / 100.0;
		int effectiveLatencyMs = getEffectiveLatencyMs();
		double smoothMs = smoother.update(rawMs, epoch, playing, speed, dt, effectiveLatencyMs);
		rollView.setPlayheadMsImmediate((float) smoothMs);
	}

	private void tickFrame() {
		if (rollView == null || !isAdded()) return; ensureTimelineLoaded();
		// timeline loaded in onResume()/tickFrame()

		final long nowUptime = SystemClock.uptimeMillis();
		final long dt = Math.max(0L, nowUptime - lastFrameUptimeMs);
		lastFrameUptimeMs = nowUptime;

		if (nowUptime - lastLatencyPollUptimeMs >= LATENCY_POLL_INTERVAL_MS) {
			lastLatencyPollUptimeMs = nowUptime;
			refreshLatencySnapshot(false);
		}

		final boolean engine = JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY;
		final JNIHandler.PlaybackState st = JNIHandler.state;
		final boolean stoppedState = !engine
				|| st == JNIHandler.PlaybackState.STATE_IDLE
				|| st == JNIHandler.PlaybackState.STATE_STOPPING
				|| st == JNIHandler.PlaybackState.STATE_REQSTOP
				|| st == JNIHandler.PlaybackState.STATE_ERROR
				|| st == JNIHandler.PlaybackState.STATE_UNINIT;
		if (stoppedState) {
			smoother.reset();
			rollView.clearActiveKeys();
		} else if (rollView.hasTimeline()) {
			updateScoreClock(dt);
		} else if (rollView.isTimelinePending()) {
			// MIDI timeline is still parsing asynchronously; hold clean grid without live flash.
		} else if (nowUptime - lastLivePollUptimeMs >= livePollIntervalMs()) {
			lastLivePollUptimeMs = nowUptime;
			boolean activeLive = engine
					&& JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING
					&& JNIHandler.hasPlaybackAudioStarted();
			if (activeLive) {
				int neededMasks = Math.max(1, JNIHandler.MAX_CHANNELS) * 4;
				if (masks.length < neededMasks) {
					masks = new int[Math.max(64 * 4, neededMasks)];
				}
				try {
					JNIHandler.fetchActiveNotes(masks);
				} catch (Throwable ignored) {
					java.util.Arrays.fill(masks, 0);
				}
				rollView.push(masks);
			}
		}

		if (summary != null && nowUptime - lastSummaryUptimeMs >= 150L) {
			lastSummaryUptimeMs = nowUptime;
			int v = JNIHandler.voice;
			int mv = JNIHandler.maxvoice;
			if (!lastSummaryInitialized || engine != lastSummaryEngine
					|| (engine && (v != lastSummaryVoice || mv != lastSummaryMaxVoice))) {
				lastSummaryInitialized = true;
				lastSummaryEngine = engine;
				lastSummaryVoice = v;
				lastSummaryMaxVoice = mv;
				if (engine) {
					String counter = formatPolyphonyCounter(v, mv);
					String full = getString(R.string.piano_roll_poly, counter);
					int start = full.indexOf(counter);
					if (start >= 0) {
						SpannableString span = new SpannableString(full);
						span.setSpan(new TypefaceSpan("monospace"), start, start + counter.length(),
								Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
						summary.setText(span);
					} else {
						summary.setText(full);
					}
				} else {
					summary.setText(null);
				}
			}
		}
	}

	public static String formatPolyphonyCounter(int voices, int maxVoices) {
		int safeVoices = Math.max(0, voices);
		int safeMax = Math.max(0, maxVoices);
		int width = Math.max(3, Integer.toString(safeMax).length());
		return String.format(Locale.US, "%" + width + "d/%d", safeVoices, safeMax);
	}

	private AudioLatencyMonitor.Snapshot getSafeSnapshot() {
		if (latencySnap != null) return latencySnap;
		return new AudioLatencyMonitor.Snapshot(
				AudioLatencyMonitor.RouteKind.STANDARD, false, "", 30, 0);
	}

	private int getActiveUserOffsetMs(AudioLatencyMonitor.Snapshot snap) {
		return snap.isBluetooth ? btUserOffsetMs : localUserOffsetMs;
	}

	private int getEffectiveLatencyMs() {
		AudioLatencyMonitor.Snapshot snap = getSafeSnapshot();
		return AudioLatencyMonitor.calibratedLatency(snap, getActiveUserOffsetMs(snap));
	}

	private void refreshLatencySnapshot(boolean forceUpdateChip) {
		Context ctx = getContext();
		AudioLatencyMonitor.Snapshot snap = null;
		if (ctx != null) {
			try {
				snap = JNIHandler.getAudioLatencySnapshot(ctx);
			} catch (Throwable ignored) {
			}
		}
		if (snap == null) {
			snap = new AudioLatencyMonitor.Snapshot(
					AudioLatencyMonitor.RouteKind.STANDARD, false, "", 30, 0);
		}
		latencySnap = snap;
		updateLatencyChip(forceUpdateChip);
	}

	private void updateLatencyChip(boolean force) {
		if (latencyBtn == null || !isAdded()) return;
		AudioLatencyMonitor.Snapshot snap = getSafeSnapshot();
		int effectiveMs = getEffectiveLatencyMs();
		if (!force && effectiveMs == lastRenderedEffectiveLatencyMs && snap.isBluetooth == lastRenderedIsBt) {
			return;
		}
		lastRenderedEffectiveLatencyMs = effectiveMs;
		lastRenderedIsBt = snap.isBluetooth;
		latencyBtn.setSelected(snap.isBluetooth);
		latencyBtn.setText(getString(
				snap.isBluetooth ? R.string.piano_latency_chip_bt : R.string.piano_latency_chip_local,
				effectiveMs));
	}

	private void showLatencyCalibrationDialog() {
		Context ctx = getContext();
		Activity act = getActivity(); if (ctx == null || act == null || act.isFinishing() || act.isDestroyed() || !isAdded()) return;
		if (calibrationDialog != null) {
			try { calibrationDialog.dismiss(); } catch (IllegalArgumentException ignored) {}
			calibrationDialog = null;
		}

		refreshLatencySnapshot(true);
		final AudioLatencyMonitor.Snapshot openSnap = getSafeSnapshot();
		final boolean editingBt = openSnap.isBluetooth;

		final int padH = dp(ctx, 22);
		final int padV = dp(ctx, 12);
		final int colorOnSurface = resolveThemeColor(ctx, com.google.android.material.R.attr.colorOnSurface, 0xFFECEFF4);
		final int colorMuted = resolveThemeColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFFB0B8C4);

		LinearLayout root = new LinearLayout(ctx);
		root.setOrientation(LinearLayout.VERTICAL);
		root.setPadding(padH, padV, padH, dp(ctx, 4));

		TextView routeView = new TextView(ctx);
		routeView.setText(formatRouteLabel(ctx, openSnap));
		routeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
		routeView.setTextColor(colorOnSurface);
		root.addView(routeView);

		final TextView statsView = new TextView(ctx);
		statsView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
		statsView.setTextColor(colorMuted);
		LinearLayout.LayoutParams statsLp = new LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
		statsLp.topMargin = dp(ctx, 6);
		statsLp.bottomMargin = dp(ctx, 12);
		root.addView(statsView, statsLp);

		final SeekBar seekBar = new SeekBar(ctx);
		seekBar.setMax((OFFSET_MAX_MS - OFFSET_MIN_MS) / OFFSET_STEP_MS);
		root.addView(seekBar);

		LinearLayout rangeRow = new LinearLayout(ctx);
		rangeRow.setOrientation(LinearLayout.HORIZONTAL);
		LinearLayout.LayoutParams rangeLp = new LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
		rangeLp.topMargin = dp(ctx, 2);
		rangeRow.addView(makeRangeLabel(ctx, getString(R.string.piano_latency_range_min), Gravity.START, colorMuted));
		rangeRow.addView(makeRangeLabel(ctx, getString(R.string.piano_latency_range_zero), Gravity.CENTER_HORIZONTAL, colorMuted));
		rangeRow.addView(makeRangeLabel(ctx, getString(R.string.piano_latency_range_max), Gravity.END, colorMuted));
		root.addView(rangeRow, rangeLp);

		LinearLayout btnRow = new LinearLayout(ctx);
		btnRow.setOrientation(LinearLayout.HORIZONTAL);
		btnRow.setGravity(Gravity.CENTER);
		LinearLayout.LayoutParams btnRowLp = new LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
		btnRowLp.topMargin = dp(ctx, 14);

		TextView minusBtn = makeChipButton(ctx, getString(R.string.piano_latency_minus_25), colorOnSurface);
		TextView resetBtn = makeChipButton(ctx, getString(R.string.piano_latency_auto_reset), colorOnSurface);
		TextView plusBtn = makeChipButton(ctx, getString(R.string.piano_latency_plus_25), colorOnSurface);

		LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
		chipLp.setMarginEnd(dp(ctx, 8));
		btnRow.addView(minusBtn, chipLp);

		LinearLayout.LayoutParams midChipLp = new LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
		midChipLp.setMarginEnd(dp(ctx, 8));
		btnRow.addView(resetBtn, midChipLp);

		btnRow.addView(plusBtn, new LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
		root.addView(btnRow, btnRowLp);

		final boolean[] updatingSeek = { false };
		final Runnable refreshDialogLabels = new Runnable() {
			@Override
			public void run() {
				int offset = editingBt ? btUserOffsetMs : localUserOffsetMs;
				int total = AudioLatencyMonitor.calibratedLatency(openSnap, offset);
				String signedOffset = offset > 0
						? "+" + offset
						: String.format(Locale.US, "%d", offset);
				statsView.setText(ctx.getString(R.string.piano_latency_stats,
						AudioLatencyMonitor.calibratedLatency(openSnap, 0), signedOffset, total));
				updatingSeek[0] = true;
				seekBar.setProgress((offset - OFFSET_MIN_MS) / OFFSET_STEP_MS);
				updatingSeek[0] = false;
			}
		};

		refreshDialogLabels.run();

		seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
			@Override
			public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
				if (!fromUser || updatingSeek[0]) return;
				int newOffset = clampOffset(OFFSET_MIN_MS + progress * OFFSET_STEP_MS);
				applyUserOffset(editingBt, newOffset);
				refreshDialogLabels.run();
			}

			@Override
			public void onStartTrackingTouch(SeekBar sb) {
			}

			@Override
			public void onStopTrackingTouch(SeekBar sb) {
			}
		});

		minusBtn.setOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View v) {
				int cur = editingBt ? btUserOffsetMs : localUserOffsetMs;
				applyUserOffset(editingBt, clampOffset(cur - 25));
				refreshDialogLabels.run();
			}
		});

		resetBtn.setOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View v) {
				applyUserOffset(editingBt, 0);
				refreshDialogLabels.run();
			}
		});

		plusBtn.setOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View v) {
				int cur = editingBt ? btUserOffsetMs : localUserOffsetMs;
				applyUserOffset(editingBt, clampOffset(cur + 25));
				refreshDialogLabels.run();
			}
		});

		ScrollView scroll = new ScrollView(ctx);
		scroll.setFillViewport(true);
		scroll.addView(root);

		calibrationDialog = new MaterialAlertDialogBuilder(ctx)
				.setTitle(R.string.piano_latency_dialog_title)
				.setView(scroll)
				.setPositiveButton(R.string.done, null)
				.setOnDismissListener(new DialogInterface.OnDismissListener() {
					@Override
					public void onDismiss(DialogInterface dialog) {
						if (calibrationDialog == dialog) {
							calibrationDialog = null;
						}
					}
				})
				.show();
	}

	private long livePollIntervalMs() {
		return Math.max(16L, Math.round(LIVE_POLL_INTERVAL_MS * 100.0 / Math.max(1, speedPercent)));
	}

	private void updateSpeedChip() {
		if (speedBtn == null || !isAdded()) return;
		speedBtn.setText(PianoRollView.formatSpeedLabel(speedPercent));
		speedBtn.setSelected(speedPercent != PianoRollView.SPEED_DEFAULT_PERCENT);
	}

	private void applySpeedPercent(int newSpeedPercent, boolean persist) {
		int clamped = PianoRollView.clampSpeedPercent(newSpeedPercent);
		speedPercent = clamped;
		if (rollView != null) {
			rollView.setSpeedPercent(clamped);
		}
		updateSpeedChip();
		if (persist) {
			persistSpeedPercent(clamped);
		}
	}

	private void persistSpeedPercent(int newSpeedPercent) {
		Context ctx = getContext();
		if (ctx != null) {
			PreferenceManager.getDefaultSharedPreferences(ctx)
					.edit()
					.putInt(PREF_SPEED_PERCENT, PianoRollView.clampSpeedPercent(newSpeedPercent))
					.apply();
		}
	}

	private void showSpeedDialog() {
		Context ctx = getContext();
		Activity act = getActivity(); if (ctx == null || act == null || act.isFinishing() || act.isDestroyed() || !isAdded()) return;
		if (speedDialog != null) {
			try { speedDialog.dismiss(); } catch (IllegalArgumentException ignored) {}
			speedDialog = null;
		}
		if (styleDialog != null) {
			try { styleDialog.dismiss(); } catch (IllegalArgumentException ignored) {}
			styleDialog = null;
		}

		final int padH = dp(ctx, 22);
		final int padV = dp(ctx, 12);
		final int colorOnSurface = resolveThemeColor(ctx, com.google.android.material.R.attr.colorOnSurface, 0xFFECEFF4);
		final int colorMuted = resolveThemeColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFFB0B8C4);

		LinearLayout root = new LinearLayout(ctx);
		root.setOrientation(LinearLayout.VERTICAL);
		root.setPadding(padH, padV, padH, dp(ctx, 4));

		final TextView statsView = new TextView(ctx);
		statsView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
		statsView.setTextColor(colorOnSurface);
		root.addView(statsView);

		TextView hintView = new TextView(ctx);
		hintView.setText(R.string.piano_speed_hint);
		hintView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
		hintView.setTextColor(colorMuted);
		LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
		hintLp.topMargin = dp(ctx, 4);
		hintLp.bottomMargin = dp(ctx, 12);
		root.addView(hintView, hintLp);

		final SeekBar seekBar = new SeekBar(ctx);
		seekBar.setMax((PianoRollView.SPEED_MAX_PERCENT - PianoRollView.SPEED_MIN_PERCENT)
				/ PianoRollView.SPEED_STEP_PERCENT);
		root.addView(seekBar);

		LinearLayout rangeRow = new LinearLayout(ctx);
		rangeRow.setOrientation(LinearLayout.HORIZONTAL);
		LinearLayout.LayoutParams rangeLp = new LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
		rangeLp.topMargin = dp(ctx, 2);
		rangeRow.addView(makeRangeLabel(ctx, getString(R.string.piano_speed_range_min), Gravity.START, colorMuted));
		rangeRow.addView(makeRangeLabel(ctx, getString(R.string.piano_speed_range_max), Gravity.END, colorMuted));
		root.addView(rangeRow, rangeLp);

		LinearLayout presetRow = new LinearLayout(ctx);
		presetRow.setOrientation(LinearLayout.HORIZONTAL);
		presetRow.setGravity(Gravity.CENTER);
		LinearLayout.LayoutParams presetRowLp = new LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
		presetRowLp.topMargin = dp(ctx, 14);

		final int[] presetValues = { 20, 50, 100, 150, 200 };
		final int[] presetLabels = {
				R.string.piano_speed_preset_02,
				R.string.piano_speed_preset_05,
				R.string.piano_speed_preset_10,
				R.string.piano_speed_preset_15,
				R.string.piano_speed_preset_20
		};
		final TextView[] presetButtons = new TextView[presetValues.length];
		for (int i = 0; i < presetValues.length; i++) {
			TextView btn = makeChipButton(ctx, getString(presetLabels[i]), colorOnSurface);
			btn.setPadding(dp(ctx, 10), dp(ctx, 7), dp(ctx, 10), dp(ctx, 7));
			LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
					ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
			if (i < presetValues.length - 1) {
				lp.setMarginEnd(dp(ctx, 6));
			}
			presetRow.addView(btn, lp);
			presetButtons[i] = btn;
		}
		root.addView(presetRow, presetRowLp);

		final boolean[] updatingSeek = { false };
		final Runnable refreshDialogLabels = new Runnable() {
			@Override
			public void run() {
				float windowSec = PianoRollView.lookaheadMsForSpeedPercent(speedPercent) / 1000f;
				statsView.setText(ctx.getString(R.string.piano_speed_stats,
						PianoRollView.formatSpeedLabel(speedPercent), windowSec));
				updatingSeek[0] = true;
				seekBar.setProgress((speedPercent - PianoRollView.SPEED_MIN_PERCENT)
						/ PianoRollView.SPEED_STEP_PERCENT);
				updatingSeek[0] = false;
				for (int i = 0; i < presetValues.length; i++) {
					presetButtons[i].setSelected(speedPercent == presetValues[i]);
				}
			}
		};

		refreshDialogLabels.run();

		seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
			@Override
			public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
				if (!fromUser || updatingSeek[0]) return;
				int nextPct = PianoRollView.clampSpeedPercent(
						PianoRollView.SPEED_MIN_PERCENT + progress * PianoRollView.SPEED_STEP_PERCENT);
				applySpeedPercent(nextPct, true);
				refreshDialogLabels.run();
			}

			@Override
			public void onStartTrackingTouch(SeekBar sb) {
			}

			@Override
			public void onStopTrackingTouch(SeekBar sb) {
			}
		});

		for (int i = 0; i < presetValues.length; i++) {
			final int targetPct = presetValues[i];
			presetButtons[i].setOnClickListener(new View.OnClickListener() {
				@Override
				public void onClick(View v) {
					applySpeedPercent(targetPct, true);
					refreshDialogLabels.run();
				}
			});
		}

		ScrollView speedScroll = new ScrollView(ctx);
		speedScroll.setFillViewport(true);
		speedScroll.addView(root);

		speedDialog = new MaterialAlertDialogBuilder(ctx)
				.setTitle(R.string.piano_speed_dialog_title)
				.setView(speedScroll)
				.setPositiveButton(R.string.done, null)
				.setOnDismissListener(new DialogInterface.OnDismissListener() {
					@Override
					public void onDismiss(DialogInterface dialog) {
						if (speedDialog == dialog) {
							speedDialog = null;
						}
					}
				})
				.show();
	}

	private void applyUserOffset(boolean isBluetooth, int newOffsetMs) {
		int clamped = clampOffset(newOffsetMs);
		if (isBluetooth) {
			btUserOffsetMs = clamped;
		} else {
			localUserOffsetMs = clamped;
		}
		Context ctx = getContext();
		if (ctx != null) {
			PreferenceManager.getDefaultSharedPreferences(ctx)
					.edit()
					.putInt(isBluetooth ? PREF_OFFSET_BT_MS : PREF_OFFSET_LOCAL_MS, clamped)
					.apply();
		}
		updateLatencyChip(true); smoother.reset(); if (rollView != null) { if (rollView.hasTimeline()) updateScoreClock(0L); rollView.invalidate(); }
	}

	private String formatRouteLabel(Context ctx, AudioLatencyMonitor.Snapshot snap) {
		int resId;
		switch (snap.routeKind) {
			case BLUETOOTH_A2DP:
				resId = R.string.piano_latency_route_bt_a2dp;
				break;
			case BLUETOOTH_LE:
				resId = R.string.piano_latency_route_bt_le;
				break;
			case BLUETOOTH_SCO:
				resId = R.string.piano_latency_route_bt_sco;
				break;
			case HEARING_AID:
				resId = R.string.piano_latency_route_hearing_aid;
				break;
			case STANDARD:
			default:
				resId = R.string.piano_latency_route_standard;
				break;
		}
		String routeName = ctx.getString(resId);
		if (snap.deviceName != null && !snap.deviceName.isEmpty()) {
			return ctx.getString(R.string.piano_latency_route_with_device, routeName, snap.deviceName);
		}
		return routeName;
	}

	private static TextView makeRangeLabel(Context ctx, String text, int gravity, int color) {
		TextView tv = new TextView(ctx);
		tv.setText(text);
		tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
		tv.setTextColor(color);
		tv.setGravity(gravity);
		tv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
		return tv;
	}

	private static TextView makeChipButton(Context ctx, String text, int textColor) {
		TextView tv = new TextView(ctx);
		tv.setText(text);
		tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
		tv.setTextColor(textColor);
		tv.setGravity(Gravity.CENTER);
		tv.setClickable(true);
		tv.setFocusable(true);
		tv.setBackgroundResource(R.drawable.bg_studio_chip);
		tv.setPadding(dp(ctx, 12), dp(ctx, 7), dp(ctx, 12), dp(ctx, 7));
		return tv;
	}

	private static int clampOffset(int offsetMs) {
		return Math.max(OFFSET_MIN_MS, Math.min(OFFSET_MAX_MS, offsetMs));
	}

	private static int dp(Context ctx, int value) {
		return Math.round(value * ctx.getResources().getDisplayMetrics().density);
	}

	private static int resolveThemeColor(Context ctx, int attr, int fallback) {
		TypedValue tv = new TypedValue();
		return ctx.getTheme().resolveAttribute(attr, tv, true) ? tv.data : fallback;
	}
}
