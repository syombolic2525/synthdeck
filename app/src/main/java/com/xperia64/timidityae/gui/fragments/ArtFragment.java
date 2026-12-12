/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.fragments;

import android.app.Activity;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.fragment.app.Fragment;

import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.synth.EngineManager;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.SettingsStorage;

public class ArtFragment extends Fragment {
	private ImageView mImg;
	private TextView badge;
	private boolean artOk = false;

	@Override
	public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
		View v = inflater.inflate(R.layout.art_fragment, container, false);
		mImg = v.findViewById(R.id.albumArt);
		badge = v.findViewById(R.id.artBadge);
		return v;
	}

	@Override
	public void onViewCreated(View view, Bundle savedInstanceState) {
		artOk = true;
		setArt(Globals.currArt, getActivity());
	}

	public void setArt(final Bitmap art, Activity a) {
		if (artOk && mImg != null && a != null) {
			a.runOnUiThread(new Runnable() {
				@Override
				public void run() {
					if (!isAdded() || mImg == null) return;
					if (art != null && !art.isRecycled()) {
						mImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
						mImg.setImageBitmap(art);
					} else {
						mImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
						mImg.setImageResource(R.drawable.timidity);
					}
					mImg.invalidate();
					refreshBadge();
				}
			});
		}
	}

	private void refreshBadge() {
		if (badge == null || getContext() == null) return;
		String engineName = EngineManager.active(getContext()).displayName();
		int rate = JNIHandler.getRate();
		if (rate <= 0) rate = SettingsStorage.audioRate;
		String khz = (rate % 1000 == 0) ? (rate / 1000) + "kHz" : String.format(java.util.Locale.US, "%.1fkHz", rate / 1000.0);
		badge.setText(getString(R.string.info_separator_format, engineName, khz));
		badge.setVisibility(View.VISIBLE);
	}

	@Override
	public void onDestroyView() {
		artOk = false;
		mImg = null;
		badge = null;
		super.onDestroyView();
	}
}
