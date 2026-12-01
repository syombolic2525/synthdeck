/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.fragments;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import androidx.fragment.app.Fragment;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.xperia64.timidityae.R;
import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.gui.LevelMeterView;

public class MeterFragment extends Fragment {

	private static final int POLL_MS = 60;

	private LevelMeterView meterView;
	private TextView summary;
	private int[] voices;
	private final Handler handler = new Handler(Looper.getMainLooper());
	private boolean polling = false;

	private final Runnable poll = new Runnable() {
		@Override
		public void run() {
			if (!polling || meterView == null) return;
			update();
			handler.postDelayed(this, POLL_MS);
		}
	};

	@Override
	public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
		return inflater.inflate(R.layout.meter_fragment, container, false);
	}

	@Override
	public void onViewCreated(View view, Bundle savedInstanceState) {
		meterView = (LevelMeterView) view.findViewById(R.id.meterView);
		summary = (TextView) view.findViewById(R.id.meterSummary);
		int n = Math.max(1, JNIHandler.MAX_CHANNELS);
		voices = new int[n];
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
		meterView = null;
		summary = null;
		super.onDestroyView();
	}

	private void update() {
		if (meterView == null) return;
		if (voices.length != Math.max(1, JNIHandler.MAX_CHANNELS)) {
			voices = new int[Math.max(1, JNIHandler.MAX_CHANNELS)];
		}
		boolean engine = JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY;
		if (engine) {
			try {
				JNIHandler.fetchChannelActivity(voices);
			} catch (Throwable ignored) {
				java.util.Arrays.fill(voices, 0);
			}
		} else {
			java.util.Arrays.fill(voices, 0);
		}
		meterView.setActivity(voices, JNIHandler.MAX_CHANNELS);
		if (summary != null) {
			if (engine) {
				summary.setText(getString(R.string.meter_poly, JNIHandler.voice, JNIHandler.maxvoice));
			} else {
				summary.setText(R.string.meter_native);
			}
		}
	}
}
