/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.fragments;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.fragment.app.Fragment;

import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.gui.PianoRollView;

/**
 * Live piano roll. The engine side exposes one 128-bit active-note mask per
 * channel, so the view needs no note bookkeeping of its own.
 */
public class PianoRollFragment extends Fragment {

	private static final int POLL_MS = 60;

	private PianoRollView rollView;
	private TextView summary;
	private int[] masks;
	private final Handler handler = new Handler(Looper.getMainLooper());
	private boolean polling;

	private final Runnable poll = new Runnable() {
		@Override
		public void run() {
			if (!polling || rollView == null) return;
			update();
			handler.postDelayed(this, POLL_MS);
		}
	};

	@Override
	public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
		return inflater.inflate(R.layout.piano_roll_fragment, container, false);
	}

	@Override
	public void onViewCreated(View view, Bundle savedInstanceState) {
		rollView = (PianoRollView) view.findViewById(R.id.pianoRollView);
		summary = (TextView) view.findViewById(R.id.pianoRollSummary);
		masks = new int[Math.max(1, JNIHandler.MAX_CHANNELS) * 4];
		update();
	}

	@Override
	public void onResume() {
		super.onResume();
		polling = true;
		handler.removeCallbacks(poll);
		handler.post(poll);
	}

	@Override
	public void onPause() {
		polling = false;
		handler.removeCallbacks(poll);
		super.onPause();
	}

	@Override
	public void onDestroyView() {
		polling = false;
		handler.removeCallbacks(poll);
		rollView = null;
		summary = null;
		super.onDestroyView();
	}

	private void update() {
		if (rollView == null) return;
		if (masks.length != Math.max(1, JNIHandler.MAX_CHANNELS) * 4) {
			masks = new int[Math.max(1, JNIHandler.MAX_CHANNELS) * 4];
		}
		boolean engine = JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY;
		if (engine) {
			try {
				JNIHandler.getActiveNotes(masks);
			} catch (Throwable ignored) {
				java.util.Arrays.fill(masks, 0);
			}
		} else {
			java.util.Arrays.fill(masks, 0);
		}
		rollView.push(masks);
		if (summary != null) {
			if (engine) {
				summary.setText(getString(R.string.meter_poly, JNIHandler.voice, JNIHandler.maxvoice));
			} else {
				summary.setText(R.string.meter_native);
			}
		}
	}
}
