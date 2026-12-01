/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.fragments;

import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
import androidx.preference.PreferenceManager;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.fragment.app.Fragment;

import com.google.android.material.color.MaterialColors;
import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.util.TextDecoder;

/**
 * Karaoke/lyric view.
 *
 * <p>Updates arrive from {@link JNIHandler.LyricListener} the moment the engine
 * emits a lyric event, so the old 100 Hz poll (audit G2) is gone. The line the
 * song is currently singing is highlighted, auto-scrolling only happens while
 * the user has not scrolled away from the bottom, and every line is decoded
 * with the charset that actually produced readable text.</p>
 */
public class LyricFragment extends Fragment implements JNIHandler.LyricListener {

	private static final String PREF_FOLLOW = "lyric_follow";

	private TextView lyrics;
	private ScrollView scrollContainer;
	private CheckBox followBox;
	private TextView encodingLabel;

	private boolean follow = true;
	private boolean userScrolled;

	private String lastText = "";
	private String lastEnc = "";

	@Override
	public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
		return inflater.inflate(R.layout.lyrical_fragment, container, false);
	}

	@Override
	public void onViewCreated(View view, Bundle savedInstanceState) {
		lyrics = view.findViewById(R.id.lyrics);
		scrollContainer = view.findViewById(R.id.lyric_holder);
		followBox = view.findViewById(R.id.lyricFollow);
		encodingLabel = view.findViewById(R.id.lyricEncoding);

		SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
		follow = prefs.getBoolean(PREF_FOLLOW, true);
		followBox.setChecked(follow);
		followBox.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
			@Override
			public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
				follow = isChecked;
				if (getContext() != null) {
					PreferenceManager.getDefaultSharedPreferences(getContext())
							.edit().putBoolean(PREF_FOLLOW, isChecked).apply();
				}
				if (isChecked) {
					userScrolled = false;
					scrollToBottom();
				}
			}
		});
		encodingLabel.setOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View v) {
				TextDecoder.cycleOverrideMode();
				render(true);
			}
		});

		scrollContainer.setOnScrollChangeListener(new View.OnScrollChangeListener() {
			@Override
			public void onScrollChange(View v, int scrollX, int scrollY, int oldScrollX, int oldScrollY) {
				View child = scrollContainer.getChildAt(0);
				if (child == null) return;
				int limit = Math.max(0, child.getHeight() - scrollContainer.getHeight());
				userScrolled = scrollY < limit - 8;
			}
		});

		JNIHandler.addLyricListener(this);
		render(true);
	}

	@Override
	public void onDestroyView() {
		JNIHandler.removeLyricListener(this);
		lyrics = null;
		scrollContainer = null;
		followBox = null;
		encodingLabel = null;
		super.onDestroyView();
	}

	@Override
	public void onLyricChanged() {
		render(false);
	}

	/** Kept so the player fragment can force a redraw when it becomes visible. */
	public void updateLyrics() {
		render(false);
	}

	private void render(boolean force) {
		if (lyrics == null || !isAdded()) return;
		String text = JNIHandler.currentLyric;
		boolean haveLyrics = !text.isEmpty();
		if (!haveLyrics) {
			/* Songs without lyrics used to dump the engine trace here, which
			 * made the tab look broken. Show it dimmed instead, and only
			 * when there is nothing to sing. */
			text = JNIHandler.engineLog;
		}
		String enc = TextDecoder.getLastEncoding();
		if (!force && text.equals(lastText) && enc.equals(lastEnc)) return;
		lastText = text;
		lastEnc = enc;

		encodingLabel.setText(getString(R.string.lyr_encoding, enc));

		if (text.isEmpty()) {
			lyrics.setText(getString(R.string.lyr_none));
			return;
		}
		lyrics.setText(haveLyrics ? highlightCurrentLine(text) : text);
		lyrics.setAlpha(haveLyrics ? 1f : 0.6f);
		lyrics.invalidate();
		if (follow && !userScrolled) {
			scrollToBottom();
		}
	}

	private CharSequence highlightCurrentLine(String text) {
		SpannableString span = new SpannableString(text);
		int end = text.length();
		while (end > 0 && text.charAt(end - 1) == '\n') {
			end--;
		}
		int start = text.lastIndexOf('\n', end - 1) + 1;
		if (start < 0) start = 0;
		if (end > start) {
			int color = MaterialColors.getColor(lyrics, com.google.android.material.R.attr.colorPrimary, 0);
			span.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
			span.setSpan(new ForegroundColorSpan(color), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
		}
		return span;
	}

	private void scrollToBottom() {
		if (scrollContainer == null) return;
		scrollContainer.post(new Runnable() {
			@Override
			public void run() {
				if (scrollContainer != null) {
					scrollContainer.fullScroll(ScrollView.FOCUS_DOWN);
				}
			}
		});
	}
}
