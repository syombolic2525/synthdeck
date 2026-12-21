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
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.fragment.app.Fragment;

import com.google.android.material.color.MaterialColors;
import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.util.SettingsStorage;
import com.xperia64.timidityae.util.TextDecoder;

/**
 * Karaoke/lyric view.
 *
 * <p>Updates arrive from {@link JNIHandler.LyricListener} the moment the engine
 * emits a lyric event. The line currently being sung is highlighted, auto-scrolling
 * yields to manual reading with a 1-tap "Resume live" pill, and users can adjust
 * font size or cycle charset encoding directly in-stage.</p>
 */
public class LyricFragment extends Fragment implements JNIHandler.LyricListener {

	private static final String PREF_FOLLOW = "lyric_follow";

	private TextView lyrics;
	private ScrollView scrollContainer;
	private CheckBox followBox;
	private TextView encodingLabel;
	private TextView jumpLiveBtn;

	private boolean follow = true;
	private boolean userScrolled;
	private int fontSizeSp = SettingsStorage.DEFAULT_LYRICS_FONT_SIZE_SP;

	private String lastText = "";
	private String lastEnc = "";
	private String lastSongPath = "";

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
		jumpLiveBtn = view.findViewById(R.id.lyricJumpLive);
		View sizeDown = view.findViewById(R.id.lyricSizeDown);
		View sizeUp = view.findViewById(R.id.lyricSizeUp);

		SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
		follow = prefs.getBoolean(PREF_FOLLOW, true);
		fontSizeSp = SettingsStorage.getLyricsFontSizeSp(requireContext());
		applyFontSize();

		followBox.setChecked(follow);
		followBox.setOnCheckedChangeListener((buttonView, isChecked) -> {
			follow = isChecked;
			if (getContext() != null) {
				PreferenceManager.getDefaultSharedPreferences(getContext())
						.edit().putBoolean(PREF_FOLLOW, isChecked).apply();
			}
			if (isChecked) {
				userScrolled = false;
				syncJumpButton();
				scrollToBottom();
			} else {
				syncJumpButton();
			}
		});
		if (sizeDown != null) {
			sizeDown.setOnClickListener(v -> {
				v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				adjustFontSize(-2);
			});
		}
		if (sizeUp != null) {
			sizeUp.setOnClickListener(v -> {
				v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				adjustFontSize(2);
			});
		}
		encodingLabel.setOnClickListener(v -> {
			v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
			TextDecoder.cycleOverrideMode();
			JNIHandler.redecodeLyrics();
			render(true);
		});
		if (jumpLiveBtn != null) {
			jumpLiveBtn.setSelected(true);
			jumpLiveBtn.setOnClickListener(v -> {
				v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				userScrolled = false;
				if (!follow && followBox != null) {
					followBox.setChecked(true);
				}
				syncJumpButton();
				scrollToBottom();
			});
		}

		scrollContainer.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
			if (scrollContainer == null) return;
			View child = scrollContainer.getChildAt(0);
			if (child == null) return;
			int limit = Math.max(0, child.getHeight() - scrollContainer.getHeight());
			boolean scrolledAway = limit > 16 && scrollY < limit - 16;
			if (userScrolled != scrolledAway) {
				userScrolled = scrolledAway;
				syncJumpButton();
			}
		});

		render(true);
	}

	private void adjustFontSize(int delta) {
		fontSizeSp = Math.max(14, Math.min(32, fontSizeSp + delta));
		SettingsStorage.setLyricsFontSizeSp(getContext(), fontSizeSp);
		applyFontSize();
	}

	private void applyFontSize() {
		if (lyrics != null) {
			lyrics.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp);
		}
	}

	private void syncJumpButton() {
		if (jumpLiveBtn == null) return;
		boolean show = userScrolled && lastText != null && !lastText.isEmpty();
		jumpLiveBtn.setVisibility(show ? View.VISIBLE : View.GONE);
	}

	@Override
	public void onResume() {
		super.onResume();
		JNIHandler.addLyricListener(this);
		render(true);
	}

	@Override
	public void onPause() {
		JNIHandler.removeLyricListener(this);
		super.onPause();
	}

	@Override
	public void onDestroyView() {
		JNIHandler.removeLyricListener(this);
		lyrics = null;
		scrollContainer = null;
		followBox = null;
		encodingLabel = null;
		jumpLiveBtn = null;
		super.onDestroyView();
	}

	@Override
	public void onLyricChanged() {
		if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
			render(false);
		} else {
			View v = getView();
			if (v != null) {
				v.post(() -> render(false));
			}
		}
	}

	/** Kept so the player fragment can force a redraw when it becomes visible. */
	public void updateLyrics() {
		render(false);
	}

	private void render(boolean force) {
		if (lyrics == null || !isAdded()) return;
		String text = JNIHandler.currentLyric;
		boolean haveLyrics = text != null && !text.trim().isEmpty();
		if (!haveLyrics) {
			text = "";
		}
		String songPath = JNIHandler.currentSongPath != null ? JNIHandler.currentSongPath : "";
		boolean songChanged = !songPath.equals(lastSongPath);
		if (songChanged) {
			lastSongPath = songPath;
			userScrolled = false;
		}
		String enc = TextDecoder.getLastEncoding();
		if (!force && !songChanged && text.equals(lastText) && enc.equals(lastEnc)) return;
		if (!haveLyrics || text.length() < lastText.length()) {
			userScrolled = false;
		}
		lastText = text;
		lastEnc = enc;

		encodingLabel.setText(getString(R.string.lyr_encoding, enc));

		if (!haveLyrics) {
			lyrics.setText(getString(R.string.lyr_none));
			lyrics.setAlpha(0.6f);
			syncJumpButton();
			return;
		}
		lyrics.setText(highlightCurrentLine(text));
		lyrics.setAlpha(1f);
		lyrics.invalidate();
		syncJumpButton();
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
		scrollContainer.post(() -> {
			if (scrollContainer != null) {
				scrollContainer.fullScroll(ScrollView.FOCUS_DOWN);
			}
		});
	}
}
