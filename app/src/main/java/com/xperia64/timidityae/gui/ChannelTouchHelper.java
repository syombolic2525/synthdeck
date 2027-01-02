/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui;

import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.Toast;

import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;

/**
 * Shared touch handler for {@link LevelMeterView} and {@link MidiKeyboardView}:
 * master peak-hold reset tap, mute/solo pills, exclusive-solo long-press, and card selection.
 *
 * <p>Touches beginning over the sticky master-meter card never arm exclusive solo and
 * cancel any previously queued long-press callback.</p>
 */
final class ChannelTouchHelper {
	private final PlaybackAnalysisView view;
	private final MidiPartLanes lanes;
	private final MasterStereoMeter master;
	private final int touchSlopSq;
	private MixerInteractionListener mixerListener;
	private float downX;
	private float downY;
	private boolean tapCandidate;

	private final Runnable exclusiveSoloRunnable = new Runnable() {
		@Override
		public void run() {
			if (!tapCandidate) return;
			if (downY < stickyBottom()) {
				tapCandidate = false;
				return;
			}
			int hit = lanes.hitTest(downX, downY);
			if ((hit & 3) == MidiPartLanes.HIT_SOLO) {
				int ch = hit >>> 2;
				tapCandidate = false;
				view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
				JNIHandler.clearChannelSolos();
				JNIHandler.toggleChannelSolo(ch);
				view.invalidate();
				if (mixerListener != null) mixerListener.onMixerStateChanged();
				Toast.makeText(view.getContext(),
						view.getContext().getString(R.string.mixer_exclusive_solo, ch + 1),
						Toast.LENGTH_SHORT).show();
			}
		}
	};

	ChannelTouchHelper(PlaybackAnalysisView view, MidiPartLanes lanes, MasterStereoMeter master) {
		this.view = view;
		this.lanes = lanes;
		this.master = master;
		int touchSlop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
		this.touchSlopSq = touchSlop * touchSlop;
	}

	void setOnMixerInteractionListener(MixerInteractionListener listener) {
		mixerListener = listener;
	}

	private float stickyBottom() {
		return view.parentScrollY()
				+ (MasterStereoMeter.CARD_HEIGHT_DP + MasterStereoMeter.CARD_GAP_DP) * view.dp;
	}

	/**
	 * Handles channel-grid and sticky master-meter touch events.
	 *
	 * @return {@code true} if the event action was consumed; {@code false} to delegate to super.
	 */
	boolean onTouchEvent(MotionEvent event) {
		switch (event.getActionMasked()) {
			case MotionEvent.ACTION_DOWN:
				downX = event.getX();
				downY = event.getY();
				tapCandidate = true;
				view.removeCallbacks(exclusiveSoloRunnable);
				if (downY >= stickyBottom()
						&& (lanes.hitTest(downX, downY) & 3) == MidiPartLanes.HIT_SOLO) {
					view.postDelayed(exclusiveSoloRunnable, ViewConfiguration.getLongPressTimeout());
				}
				return true;
			case MotionEvent.ACTION_MOVE:
				if (tapCandidate) {
					float dx = event.getX() - downX;
					float dy = event.getY() - downY;
					if (dx * dx + dy * dy > touchSlopSq) {
						tapCandidate = false;
						view.removeCallbacks(exclusiveSoloRunnable);
					}
				}
				return true;
			case MotionEvent.ACTION_UP:
				view.removeCallbacks(exclusiveSoloRunnable);
				if (tapCandidate) {
					tapCandidate = false;
					if (event.getY() < stickyBottom()) {
						view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
						master.resetPeakHold();
						view.invalidate();
						return true;
					}
					view.performClick();
					int hit = lanes.hitTest(event.getX(), event.getY());
					int kind = hit & 3;
					int ch = hit >>> 2;
					if (kind == MidiPartLanes.HIT_MUTE) {
						view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
						JNIHandler.toggleChannelMute(ch);
						view.invalidate();
						if (mixerListener != null) mixerListener.onMixerStateChanged();
						return true;
					}
					if (kind == MidiPartLanes.HIT_SOLO) {
						view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
						JNIHandler.toggleChannelSolo(ch);
						view.invalidate();
						if (mixerListener != null) mixerListener.onMixerStateChanged();
						return true;
					}
					if (kind == MidiPartLanes.HIT_CARD) {
						view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
						if (mixerListener != null) {
							mixerListener.onChannelSelected(ch, lanes.scoreProgramForChannel(ch));
						}
						return true;
					}
				}
				return true;
			case MotionEvent.ACTION_CANCEL:
				cancel();
				return true;
			default:
				return false;
		}
	}

	void cancel() {
		view.removeCallbacks(exclusiveSoloRunnable);
		tapCandidate = false;
	}
}
