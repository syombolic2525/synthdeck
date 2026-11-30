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

import androidx.fragment.app.Fragment;

import com.xperia64.timidityae.R;
import com.xperia64.timidityae.gui.AudioTap;
import com.xperia64.timidityae.gui.SpectrumView;
import com.xperia64.timidityae.util.SettingsStorage;

/** Drives the FFT analyser from the engine's PCM tap. */
public class SpectrumFragment extends Fragment {

	private static final int POLL_MS = 60;

	private SpectrumView spectrumView;
	private final Handler handler = new Handler(Looper.getMainLooper());
	private boolean polling;

	private final Runnable poll = new Runnable() {
		@Override
		public void run() {
			if (!polling || spectrumView == null) return;
			spectrumView.update();
			handler.postDelayed(this, POLL_MS);
		}
	};

	@Override
	public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
		return inflater.inflate(R.layout.spectrum_fragment, container, false);
	}

	@Override
	public void onViewCreated(View view, Bundle savedInstanceState) {
		spectrumView = (SpectrumView) view.findViewById(R.id.spectrumView);
		spectrumView.setSampleRate(SettingsStorage.audioRate);
	}

	@Override
	public void onResume() {
		super.onResume();
		AudioTap.setEnabled(true);
		polling = true;
		handler.removeCallbacks(poll);
		handler.post(poll);
	}

	@Override
	public void onPause() {
		polling = false;
		handler.removeCallbacks(poll);
		AudioTap.setEnabled(false);
		super.onPause();
	}

	@Override
	public void onDestroyView() {
		polling = false;
		handler.removeCallbacks(poll);
		AudioTap.setEnabled(false);
		spectrumView = null;
		super.onDestroyView();
	}
}
