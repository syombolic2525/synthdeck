/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.fragments;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.fragment.app.Fragment;
import androidx.preference.PreferenceManager;

import com.google.android.material.color.MaterialColors;
import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.gui.MidiLcdView;
import com.xperia64.timidityae.synth.AudioLatencyMonitor;
import com.xperia64.timidityae.synth.MidiTextExtractor;
import com.xperia64.timidityae.util.MidiTitleReader;
import com.xperia64.timidityae.util.SettingsStorage;
import com.xperia64.timidityae.util.TextDecoder;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Karaoke / lyric and embedded MIDI message view.
 *
 * <p>Combines pure-Java MIDI metadata/message extraction (meta text, copyright,
 * title, markers, karaoke lyrics, and Roland GS / Yamaha XG LCD text &amp;
 * 16x16 dot-matrix bitmaps) with TiMidity++'s live lyric callback fallback so
 * both TiMidity++ and FluidSynth display full embedded messages and timed lyrics.</p>
 */
public class LyricFragment extends Fragment implements JNIHandler.LyricListener {

	private static final String PREF_FOLLOW = "lyric_follow";
	private static final long TICK_INTERVAL_MS = 120L;
	private static final long PAUSED_TICK_INTERVAL_MS = 500L;

	private static final ExecutorService EXTRACTOR_EXEC = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "synthdeck-midi-text");
		t.setDaemon(true);
		return t;
	});

	private TextView lyrics;
	private ScrollView scrollContainer;
	private CheckBox followBox;
	private TextView encodingLabel;
	private TextView jumpLiveBtn;
	private MidiLcdView lcdView;
	private LinearLayout metaCard;
	private TextView metaHeader;
	private TextView metaBody;
	private LinearLayout systemCard;
	private TextView systemHeader;
	private TextView systemBody;

	private boolean follow = true;
	private boolean userScrolled;
	private boolean metaExpanded = true;
	private boolean systemExpanded = false;
	private int fontSizeSp = SettingsStorage.DEFAULT_LYRICS_FONT_SIZE_SP;

	private String lastText = "";
	private String lastEnc = "";
	private String lastSongPath = "";
	private String loadedSongPath = "";
	private boolean extractionPending = false;
	private final AtomicInteger loadGen = new AtomicInteger();

	private MidiTextExtractor.SongTextData extractedData = MidiTextExtractor.SongTextData.EMPTY;
	private List<MidiTextExtractor.LyricLine> extractedLines = Collections.emptyList();
	private int[] lineCharStarts = new int[0];
	private int[] lineCharEnds = new int[0];
	private boolean timelineBufferBound = false;
	private StyleSpan activeBoldSpan;
	private ForegroundColorSpan activeColorSpan;
	private int lastActiveLineIdx = -2;
	private boolean lastHasContent = false;

	private final Handler uiHandler = new Handler(Looper.getMainLooper());
	private final Runnable tickRunnable = new Runnable() {
		@Override
		public void run() {
			if (!isResumed() || lyrics == null) return;
			updateLiveTimelineAndLcd();
			if (needsClockTick()) {
				long delay = JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING
						? TICK_INTERVAL_MS : PAUSED_TICK_INTERVAL_MS;
				uiHandler.postDelayed(this, delay);
			}
		}
	};

	@Override
	public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
		return inflater.inflate(R.layout.lyrical_fragment, container, false);
	}

	@SuppressLint("ClickableViewAccessibility")
	@Override
	public void onViewCreated(View view, Bundle savedInstanceState) {
		lyrics = view.findViewById(R.id.lyrics);
		scrollContainer = view.findViewById(R.id.lyric_holder);
		followBox = view.findViewById(R.id.lyricFollow);
		encodingLabel = view.findViewById(R.id.lyricEncoding);
		jumpLiveBtn = view.findViewById(R.id.lyricJumpLive);
		lcdView = view.findViewById(R.id.lyricLcdView);
		metaCard = view.findViewById(R.id.lyricMetaCard);
		metaHeader = view.findViewById(R.id.lyricMetaHeader);
		metaBody = view.findViewById(R.id.lyricMetaBody);
		systemCard = view.findViewById(R.id.lyricSystemCard);
		systemHeader = view.findViewById(R.id.lyricSystemHeader);
		systemBody = view.findViewById(R.id.lyricSystemBody);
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
				scrollToLivePosition();
			} else {
				syncJumpButton();
			}
		});
		if (metaHeader != null) {
			metaHeader.setOnClickListener(v -> {
				v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				metaExpanded = !metaExpanded;
				renderMetaCard();
			});
		}
		if (systemHeader != null) {
			systemHeader.setOnClickListener(v -> {
				v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				systemExpanded = !systemExpanded;
				renderSystemCard();
			});
		}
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
			rebuildDecodedExtractedLines();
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
				scrollToLivePosition();
			});
		}

		// Pause auto-scroll only after the user drags past touch slop.
		final int touchSlop = ViewConfiguration.get(requireContext()).getScaledTouchSlop();
		final float[] touchDown = new float[2];
		final boolean[] touchArmed = {false};
		scrollContainer.setOnTouchListener((v, event) -> {
			int action = event.getActionMasked();
			if (action == MotionEvent.ACTION_DOWN) {
				touchDown[0] = event.getX();
				touchDown[1] = event.getY();
				touchArmed[0] = true;
			} else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
				touchArmed[0] = false;
			} else if (action == MotionEvent.ACTION_MOVE && follow && !userScrolled) {
				if (!touchArmed[0]) {
					touchDown[0] = event.getX();
					touchDown[1] = event.getY();
					touchArmed[0] = true;
				} else {
					float dx = event.getX() - touchDown[0];
					float dy = event.getY() - touchDown[1];
					if (dx * dx + dy * dy > (float) touchSlop * touchSlop
							&& (!extractedLines.isEmpty() || !lastText.isEmpty())) {
						userScrolled = true;
						syncJumpButton();
					}
				}
			}
			return false;
		});

		scrollContainer.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
			if (scrollContainer == null) return;
			View child = scrollContainer.getChildAt(0);
			if (child == null) return;
			if (extractedLines.isEmpty()) {
				int limit = Math.max(0, child.getHeight() - scrollContainer.getHeight());
				boolean scrolledAway = limit > 16 && scrollY < limit - 16;
				if (userScrolled != scrolledAway) {
					userScrolled = scrolledAway;
					syncJumpButton();
				}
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
		boolean show = follow && userScrolled && lastHasContent && (!extractedLines.isEmpty() || !lastText.isEmpty());
		jumpLiveBtn.setVisibility(show ? View.VISIBLE : View.GONE);
	}

	private boolean needsClockTick() {
		return (extractedData.hasLcd || !extractedLines.isEmpty());
	}

	private void scheduleTickIfNeeded() {
		uiHandler.removeCallbacks(tickRunnable);
		if (isResumed() && needsClockTick()) {
			long delay = JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING
					? TICK_INTERVAL_MS : PAUSED_TICK_INTERVAL_MS;
			uiHandler.postDelayed(tickRunnable, delay);
		}
	}

	@Override
	public void onResume() {
		super.onResume();
		JNIHandler.addLyricListener(this);
		render(true);
		scheduleTickIfNeeded();
	}

	@Override
	public void onPause() {
		uiHandler.removeCallbacks(tickRunnable);
		JNIHandler.removeLyricListener(this);
		super.onPause();
	}

	@Override
	public void onDestroyView() {
		uiHandler.removeCallbacks(tickRunnable);
		loadGen.incrementAndGet();
		if (extractionPending) {
			// Allow extraction to restart if the view is recreated while the same song plays
			loadedSongPath = "";
			extractionPending = false;
		}
		JNIHandler.removeLyricListener(this);
		lyrics = null;
		scrollContainer = null;
		followBox = null;
		encodingLabel = null;
		jumpLiveBtn = null;
		lcdView = null;
		metaCard = null;
		metaHeader = null;
		metaBody = null;
		systemCard = null;
		systemHeader = null;
		systemBody = null;
		timelineBufferBound = false;
		super.onDestroyView();
	}

	@Override
	public void onLyricChanged() {
		if (Looper.myLooper() == Looper.getMainLooper()) {
			render(false);
		} else {
			View v = getView();
			if (v != null) {
				v.post(() -> render(false));
			}
		}
	}

	/** Called by PlayerFragment on visibility / periodic updates. */
	public void updateLyrics() {
		render(false);
		scheduleTickIfNeeded();
	}

	private void ensureExtractedForSong(String songPath) {
		if (songPath.equals(loadedSongPath)) return;
		loadedSongPath = songPath;
		extractedData = MidiTextExtractor.SongTextData.EMPTY;
		extractedLines = Collections.emptyList();
		lineCharStarts = new int[0];
		lineCharEnds = new int[0];
		timelineBufferBound = false;
		lastActiveLineIdx = -2;
		systemExpanded = false;
		final int gen = loadGen.incrementAndGet();
		if (songPath.isEmpty() || getContext() == null) {
			extractionPending = false;
			return;
		}
		extractionPending = true;
		final Context appCtx = getContext().getApplicationContext();
		EXTRACTOR_EXEC.execute(() -> {
			MidiTextExtractor.SongTextData parsed = MidiTextExtractor.extract(appCtx, songPath);
			uiHandler.post(() -> {
				if (gen != loadGen.get() || lyrics == null || !isAdded()) return;
				extractionPending = false;
				String current = JNIHandler.currentSongPath != null ? JNIHandler.currentSongPath : "";
				if (!songPath.equals(current)) return;
				extractedData = parsed != null ? parsed : MidiTextExtractor.SongTextData.EMPTY;
				rebuildDecodedExtractedLines();
				metaExpanded = !extractedData.hasTimedLyrics();
				systemExpanded = false;
				render(true);
				if (!follow && scrollContainer != null) {
					scrollContainer.scrollTo(0, 0);
				}
				scheduleTickIfNeeded();
			});
		});
	}

	private void rebuildDecodedExtractedLines() {
		extractedLines = extractedData.buildLyricLines();
		timelineBufferBound = false;
		lastActiveLineIdx = -2;
	}

	private void render(boolean force) {
		if (lyrics == null || !isAdded()) return;
		String songPath = JNIHandler.currentSongPath != null ? JNIHandler.currentSongPath : "";
		boolean songChanged = !songPath.equals(lastSongPath);
		if (songChanged) {
			lastSongPath = songPath;
			userScrolled = false;
			lastActiveLineIdx = -2;
			timelineBufferBound = false;
			if (scrollContainer != null) scrollContainer.scrollTo(0, 0);
		}
		ensureExtractedForSong(songPath);

		String liveEngineText = JNIHandler.currentLyric;
		boolean haveEngineLyrics = liveEngineText != null && !liveEngineText.trim().isEmpty();
		if (!haveEngineLyrics) liveEngineText = "";

		String enc = TextDecoder.getLastEncoding();
		boolean encChanged = !enc.equals(lastEnc);
		boolean useExtractedTimeline = !extractedLines.isEmpty();

		if (useExtractedTimeline) {
			if (force || songChanged || encChanged) {
				encodingLabel.setText(getString(R.string.lyr_encoding, enc));
				renderMetaCard();
				renderSystemCard();
			}
			if (!timelineBufferBound || force) {
				bindExtractedTimelineBuffer();
			}
			updateLiveTimelineAndLcd();
			lastText = liveEngineText;
			lastEnc = enc;
			lastHasContent = true;
			syncJumpButton();
			return;
		}

		// No extracted timed lyrics: still render LCD + Song Info + collapsed Embedded Notes.
		// For Standard MIDI (.mid/.kar/.rmi), MidiTextExtractor is authoritative so we do NOT
		// fall back to TiMidity++'s raw currentLyric (which dumps 0x01 setup/SysEx text into lyrics).
		timelineBufferBound = false;
		updateLcdOnly();

		boolean isSmf = MidiTitleReader.isMidiPath(songPath);
		boolean useEngineFallback = !isSmf && haveEngineLyrics;
		String effectiveLiveText = useEngineFallback ? liveEngineText : "";
		if (!force && !songChanged && !encChanged && effectiveLiveText.equals(lastText)) return;

		renderMetaCard();
		renderSystemCard();

		boolean hasPrimaryMetaOrLcd = hasPrimaryMetaContent() || extractedData.hasLcd;
		if (!useEngineFallback || effectiveLiveText.length() < lastText.length()) {
			userScrolled = false;
		}
		lastText = effectiveLiveText;
		lastEnc = enc;
		lastHasContent = useEngineFallback || hasPrimaryMetaOrLcd;

		encodingLabel.setText(getString(R.string.lyr_encoding, enc));

		if (!useEngineFallback) {
			if (hasPrimaryMetaOrLcd) {
				lyrics.setText("");
				lyrics.setVisibility(View.GONE);
			} else {
				lyrics.setVisibility(View.VISIBLE);
				lyrics.setText(getString(R.string.lyr_none));
				lyrics.setAlpha(0.6f);
			}
			syncJumpButton();
			return;
		}
		lyrics.setVisibility(View.VISIBLE);
		lyrics.setText(highlightLastLine(liveEngineText));
		lyrics.setAlpha(1f);
		lyrics.invalidate();
		syncJumpButton();
		if (follow && !userScrolled) {
			scrollToBottom();
		}
	}

	/** Binds the full extracted lyric text once as an editable Spannable so highlight updates never trigger setText()/relayout. */
	private void bindExtractedTimelineBuffer() {
		if (lyrics == null || extractedLines.isEmpty()) return;
		int mutedColor = MaterialColors.getColor(lyrics, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF9FB2C2);
		SpannableStringBuilder sb = new SpannableStringBuilder();
		int n = extractedLines.size();
		lineCharStarts = new int[n];
		lineCharEnds = new int[n];
		for (int i = 0; i < n; i++) {
			MidiTextExtractor.LyricLine line = extractedLines.get(i);
			if (i > 0) sb.append('\n');
			int start = sb.length();
			sb.append(line.text);
			int end = sb.length();
			lineCharStarts[i] = start;
			lineCharEnds[i] = end;
			if (line.isMarkerOrCue) {
				sb.setSpan(new ForegroundColorSpan(mutedColor), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
			}
		}
		activeBoldSpan = new StyleSpan(Typeface.BOLD);
		int primaryColor = MaterialColors.getColor(lyrics, com.google.android.material.R.attr.colorPrimary, 0xFF4DD0E1);
		activeColorSpan = new ForegroundColorSpan(primaryColor);
		lyrics.setVisibility(View.VISIBLE);
		lyrics.setAlpha(1f);
		lyrics.setText(sb, TextView.BufferType.SPANNABLE);
		timelineBufferBound = true;
		lastActiveLineIdx = -2;
	}

	private void updateLiveTimelineAndLcd() {
		if (lyrics == null || !isAdded()) return;
		updateLcdOnly();
		if (extractedLines.isEmpty()) return;
		if (!timelineBufferBound) bindExtractedTimelineBuffer();

		int nowMs = resolvePlaybackTimeMs();
		int activeIdx = findActiveLineIndex(nowMs);
		if (activeIdx == lastActiveLineIdx) {
			return;
		}
		lastActiveLineIdx = activeIdx;

		CharSequence cs = lyrics.getText();
		if (cs instanceof Spannable) {
			Spannable sp = (Spannable) cs;
			if (activeBoldSpan != null) sp.removeSpan(activeBoldSpan);
			if (activeColorSpan != null) sp.removeSpan(activeColorSpan);
			if (activeIdx >= 0 && activeIdx < lineCharStarts.length) {
				int start = lineCharStarts[activeIdx];
				int end = lineCharEnds[activeIdx];
				if (start >= 0 && end > start && end <= sp.length()) {
					sp.setSpan(activeBoldSpan, start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
					sp.setSpan(activeColorSpan, start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
				}
			}
		}

		// Strictly obey Auto-scroll: never scroll when follow is OFF or user scrolled manually.
		if (follow && !userScrolled && activeIdx >= 0 && activeIdx < lineCharStarts.length) {
			scrollToCharOffset(lineCharStarts[activeIdx]);
		}
	}

	private void updateLcdOnly() {
		if (lcdView == null) return;
		if (!extractedData.hasLcd) {
			lcdView.setVisibility(View.GONE);
			return;
		}
		int nowMs = resolvePlaybackTimeMs();
		MidiTextExtractor.LcdState state = extractedData.lcdStateAt(nowMs);
		lcdView.setVisibility(View.VISIBLE);
		lcdView.setLcdState(state);
	}

	private int resolvePlaybackTimeMs() {
		long rawMs = JNIHandler.getPlaybackTimeMs();
		int latencyMs = 0;
		Context ctx = getContext();
		if (ctx != null) {
			try {
				latencyMs = AudioLatencyMonitor.calibratedLatency(
						JNIHandler.getAudioLatencySnapshot(ctx), SettingsStorage.prefs(ctx));
			} catch (Throwable ignored) {
			}
		}
		int trimOffsetMs = (!JNIHandler.isUsingFluidSynth() && !SettingsStorage.preserveSilence)
				? extractedData.firstNoteMs : 0;
		long adjusted = Math.max(0L, rawMs - latencyMs + trimOffsetMs);
		return (int) Math.min(Integer.MAX_VALUE, adjusted);
	}

	private int findActiveLineIndex(int nowMs) {
		int lo = 0;
		int hi = extractedLines.size() - 1;
		int active = -1;
		while (lo <= hi) {
			int mid = (lo + hi) >>> 1;
			if (extractedLines.get(mid).startMs <= nowMs) {
				active = mid;
				lo = mid + 1;
			} else {
				hi = mid - 1;
			}
		}
		return active;
	}

	private boolean hasPrimaryMetaContent() {
		return !buildMetaCardText().isEmpty();
	}

	private void renderMetaCard() {
		if (metaCard == null || metaHeader == null || metaBody == null || !isAdded()) return;
		String bodyText = buildMetaCardText();
		if (bodyText.isEmpty()) {
			metaCard.setVisibility(View.GONE);
			return;
		}
		metaCard.setVisibility(View.VISIBLE);
		String arrow = metaExpanded ? " ▴" : " ▾";
		String headerText = getString(R.string.lyr_meta_section_title) + arrow;
		if (!headerText.contentEquals(metaHeader.getText())) metaHeader.setText(headerText);
		if (!bodyText.contentEquals(metaBody.getText())) metaBody.setText(bodyText);
		metaBody.setVisibility(metaExpanded ? View.VISIBLE : View.GONE);
	}

	private void renderSystemCard() {
		if (systemCard == null || systemHeader == null || systemBody == null || !isAdded()) return;
		List<String> notes = extractedData.collectEmbeddedNotes();
		if (notes.isEmpty()) {
			systemCard.setVisibility(View.GONE);
			return;
		}
		systemCard.setVisibility(View.VISIBLE);
		String arrow = systemExpanded ? " ▴" : " ▾";
		String headerText = getString(R.string.lyr_system_memos, notes.size()) + arrow;
		if (!headerText.contentEquals(systemHeader.getText())) systemHeader.setText(headerText);
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < notes.size(); i++) {
			if (i > 0) sb.append('\n');
			sb.append(notes.get(i));
		}
		String bodyText = sb.toString();
		if (!bodyText.contentEquals(systemBody.getText())) systemBody.setText(bodyText);
		systemBody.setVisibility(systemExpanded ? View.VISIBLE : View.GONE);
	}

	private String buildMetaCardText() {
		StringBuilder sb = new StringBuilder();
		Set<String> titles = new LinkedHashSet<>();
		Set<String> copyrights = new LinkedHashSet<>();
		Set<String> comments = new LinkedHashSet<>();
		for (MidiTextExtractor.HeaderItem item : extractedData.headers) {
			String text = item.decode();
			if (text.isEmpty()) continue;
			switch (item.kind) {
				case TITLE:
					titles.add(text);
					break;
				case COPYRIGHT:
					copyrights.add(text);
					break;
				case COMMENT:
				case LANGUAGE:
					if (!MidiTextExtractor.isSystemMemo(text)) {
						comments.add(text);
					}
					break;
			}
		}
		if (!titles.isEmpty()) {
			appendSection(sb, getString(R.string.lyr_meta_title), titles);
		}
		if (!copyrights.isEmpty()) {
			appendSection(sb, getString(R.string.lyr_meta_copyright), copyrights);
		}
		if (!comments.isEmpty()) {
			appendSection(sb, getString(R.string.lyr_meta_comments), comments);
		}
		List<String> lcdMsgs = extractedData.uniqueLcdMessages();
		if (!lcdMsgs.isEmpty()) {
			appendSection(sb, getString(R.string.lyr_meta_lcd), new LinkedHashSet<>(lcdMsgs));
		}
		return sb.toString().trim();
	}

	private static void appendSection(StringBuilder sb, String label, Set<String> items) {
		if (sb.length() > 0) sb.append("\n\n");
		sb.append(label).append('\n');
		boolean first = true;
		for (String item : items) {
			if (!first) sb.append('\n');
			sb.append(item);
			first = false;
		}
	}

	private CharSequence highlightLastLine(String text) {
		SpannableStringBuilder span = new SpannableStringBuilder(text);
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

	private void scrollToLivePosition() {
		if (!follow) return;
		if (!extractedLines.isEmpty() && lastActiveLineIdx >= 0 && lastActiveLineIdx < lineCharStarts.length) {
			scrollToCharOffset(lineCharStarts[lastActiveLineIdx]);
		} else if (!lastText.isEmpty()) {
			scrollToBottom();
		}
	}

	private void scrollToCharOffset(final int charOffset) {
		if (scrollContainer == null || lyrics == null || !follow || userScrolled) return;
		scrollContainer.post(() -> {
			if (scrollContainer == null || lyrics == null || !follow || userScrolled) return;
			Layout layout = lyrics.getLayout();
			if (layout == null || charOffset < 0 || charOffset > lyrics.length()) return;
			int line = layout.getLineForOffset(charOffset);
			int targetY = lyrics.getTop() + layout.getLineTop(line) - scrollContainer.getHeight() / 3;
			scrollContainer.smoothScrollTo(0, Math.max(0, targetY));
		});
	}

	private void scrollToBottom() {
		if (scrollContainer == null || !follow || userScrolled) return;
		scrollContainer.post(() -> {
			if (scrollContainer != null && follow && !userScrolled) {
				scrollContainer.fullScroll(ScrollView.FOCUS_DOWN);
			}
		});
	}
}
