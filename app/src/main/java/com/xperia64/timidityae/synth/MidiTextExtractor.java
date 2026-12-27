/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 * <p>
 * This program is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation, either version 2 of the License, or (at your option) any later
 * version.
 ******************************************************************************/
package com.xperia64.timidityae.synth;

import android.content.Context;
import android.net.Uri;

import com.xperia64.timidityae.util.MidiTitleReader;
import com.xperia64.timidityae.util.MusicDocument;
import com.xperia64.timidityae.util.SafPathResolver;
import com.xperia64.timidityae.util.TextDecoder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure-Java extractor for embedded MIDI text, metadata, timed lyrics/markers,
 * and Roland GS / Yamaha XG LCD text &amp; 16x16 bitmap SysEx messages.
 *
 * <p>Keeps raw event bytes so {@link TextDecoder} can re-decode immediately when
 * the user switches between AUTO / Shift_JIS / UTF-8 / EUC-JP, and works
 * identically regardless of whether TiMidity++ or FluidSynth is active.</p>
 */
public final class MidiTextExtractor {

	private static final int MAX_FILE_BYTES = 16 * 1024 * 1024;
	private static final int MAX_HEADER_SCAN = 4096;
	private static final int MAX_EVENTS = 20_000;
	private static final int MAX_EVENT_BYTES = 4096;
	private static final int DEFAULT_TEMPO_US = 500_000;

	public enum HeaderKind {
		TITLE,
		COPYRIGHT,
		COMMENT,
		LANGUAGE
	}

	public enum EventKind {
		LYRIC,
		KARAOKE,
		TEXT,
		MARKER,
		CUE,
		GS_LCD_TEXT,
		GS_LCD_BITMAP,
		XG_LCD_TEXT,
		XG_LCD_BITMAP
	}

	public enum LcdSystem {
		NONE,
		GS,
		XG
	}

	public static final class HeaderItem {
		public final HeaderKind kind;
		public final byte[] rawBytes;

		public HeaderItem(HeaderKind kind, byte[] rawBytes) {
			this.kind = kind;
			this.rawBytes = rawBytes != null ? rawBytes : new byte[0];
		}

		public String decode() {
			return cleanLine(TextDecoder.decode(rawBytes, 0, rawBytes.length));
		}
	}

	public static final class TimedEvent {
		public final int timeMs;
		public final int order;
		public final EventKind kind;
		public final byte[] rawBytes;
		public final int[] bitmapRows; // length 16 for 16x16 LCD bitmaps, else null
		public final boolean newLine;  // karaoke / lyric line break hint

		public TimedEvent(int timeMs, int order, EventKind kind, byte[] rawBytes,
		                  int[] bitmapRows, boolean newLine) {
			this.timeMs = timeMs;
			this.order = order;
			this.kind = kind;
			this.rawBytes = rawBytes != null ? rawBytes : new byte[0];
			this.bitmapRows = bitmapRows;
			this.newLine = newLine;
		}

		public boolean isLcdEvent() {
			return kind == EventKind.GS_LCD_TEXT || kind == EventKind.GS_LCD_BITMAP
					|| kind == EventKind.XG_LCD_TEXT || kind == EventKind.XG_LCD_BITMAP;
		}

		public boolean isLyricEvent() {
			return kind == EventKind.LYRIC || kind == EventKind.KARAOKE;
		}

		public String decode() {
			return TextDecoder.stripBom(TextDecoder.decode(rawBytes, 0, rawBytes.length));
		}
	}

	public static final class LcdState {
		public final LcdSystem system;
		public final byte[] textBytes;
		public final int[] bitmapRows; // 16 rows, bit (15 - col) = pixel (col, row)

		public LcdState(LcdSystem system, byte[] textBytes, int[] bitmapRows) {
			this.system = system != null ? system : LcdSystem.NONE;
			this.textBytes = textBytes != null ? textBytes : new byte[0];
			this.bitmapRows = bitmapRows;
		}

		public String decodeText() {
			if (textBytes.length == 0) return "";
			return TextDecoder.stripBom(TextDecoder.decode(textBytes, 0, textBytes.length)).trim();
		}
	}

	public static final class LyricLine {
		public final int startMs;
		public final String text;
		public final boolean isMarkerOrCue;

		public LyricLine(int startMs, String text, boolean isMarkerOrCue) {
			this.startMs = startMs;
			this.text = text;
			this.isMarkerOrCue = isMarkerOrCue;
		}
	}

	public static final class SongTextData {
		public static final SongTextData EMPTY = new SongTextData(
				Collections.emptyList(), Collections.emptyList(), false);

		public final List<HeaderItem> headers;
		public final List<TimedEvent> events;
		public final boolean hasLcd;

		public SongTextData(List<HeaderItem> headers, List<TimedEvent> events, boolean hasLcd) {
			this.headers = Collections.unmodifiableList(new ArrayList<>(headers));
			this.events = Collections.unmodifiableList(new ArrayList<>(events));
			this.hasLcd = hasLcd;
		}

		public boolean isEmpty() {
			return headers.isEmpty() && events.isEmpty();
		}

		public boolean hasTimedLyrics() {
			for (TimedEvent ev : events) {
				if (ev.isLyricEvent()) return true;
			}
			return false;
		}

		public boolean hasTimelineMessages() {
			for (TimedEvent ev : events) {
				if (!ev.isLcdEvent()) return true;
			}
			return false;
		}

		/** Resolves active GS/XG LCD text &amp; bitmap at {@code timeMs}. */
		public LcdState lcdStateAt(int timeMs) {
			if (!hasLcd) return new LcdState(LcdSystem.NONE, null, null);
			LcdSystem sys = LcdSystem.NONE;
			byte[] text = null;
			int[] bmp = null;
			for (TimedEvent ev : events) {
				if (!ev.isLcdEvent()) continue;
				if (ev.timeMs > timeMs) break;
				switch (ev.kind) {
					case GS_LCD_TEXT:
						sys = LcdSystem.GS;
						text = ev.rawBytes;
						break;
					case GS_LCD_BITMAP:
						sys = LcdSystem.GS;
						bmp = ev.bitmapRows;
						break;
					case XG_LCD_TEXT:
						sys = LcdSystem.XG;
						text = ev.rawBytes;
						break;
					case XG_LCD_BITMAP:
						sys = LcdSystem.XG;
						bmp = ev.bitmapRows;
						break;
					default:
						break;
				}
			}
			// Before the first LCD event fires, preview the system & first text if at tick 0
			if (sys == LcdSystem.NONE) {
				for (TimedEvent ev : events) {
					if (!ev.isLcdEvent()) continue;
					if (ev.kind == EventKind.GS_LCD_TEXT || ev.kind == EventKind.GS_LCD_BITMAP) {
						sys = LcdSystem.GS;
					} else {
						sys = LcdSystem.XG;
					}
					break;
				}
			}
			return new LcdState(sys, text, bmp);
		}

		/** Collects unique decoded LCD text messages in chronological order. */
		public List<String> uniqueLcdMessages() {
			if (!hasLcd) return Collections.emptyList();
			Set<String> seen = new LinkedHashSet<>();
			for (TimedEvent ev : events) {
				if (ev.kind == EventKind.GS_LCD_TEXT || ev.kind == EventKind.XG_LCD_TEXT) {
					String line = cleanLine(ev.decode());
					if (!line.isEmpty()) seen.add(line);
				}
			}
			return new ArrayList<>(seen);
		}

		/**
		 * Builds displayable timed karaoke/lyric lines.
		 * Only populated when the MIDI actually contains lyric/karaoke events (0x05 or .kar),
		 * so setup/DAW 0x01 text events on instrumental songs never masquerade as karaoke lyrics.
		 */
		public List<LyricLine> buildLyricLines() {
			if (!hasTimedLyrics()) return Collections.emptyList();
			List<LyricLine> out = new ArrayList<>();
			StringBuilder cur = new StringBuilder();
			int curStartMs = 0;

			for (TimedEvent ev : events) {
				if (ev.isLcdEvent()) continue;
				if (ev.isLyricEvent()) {
					String raw = ev.decode();
					if (ev.newLine && cur.length() > 0) {
						flushLine(out, cur, curStartMs, false);
					}
					if (raw.isEmpty()) continue;
					String normalized = raw.replace("\r\n", "\n").replace('\r', '\n');
					int idx = 0;
					while (idx < normalized.length()) {
						int nl = normalized.indexOf('\n', idx);
						if (nl < 0) {
							String chunk = normalized.substring(idx);
							if (cur.length() == 0) curStartMs = ev.timeMs;
							cur.append(chunk);
							break;
						} else {
							String chunk = normalized.substring(idx, nl);
							if (cur.length() == 0) curStartMs = ev.timeMs;
							cur.append(chunk);
							flushLine(out, cur, curStartMs, false);
							idx = nl + 1;
						}
					}
				} else if (ev.kind == EventKind.MARKER || ev.kind == EventKind.CUE) {
					String text = cleanLine(ev.decode());
					if (text.isEmpty() || isSystemMemo(text)) continue;
					if (cur.length() > 0) flushLine(out, cur, curStartMs, false);
					out.add(new LyricLine(ev.timeMs, "▸ " + text, true));
				}
			}
			if (cur.length() > 0) flushLine(out, cur, curStartMs, false);
			return out;
		}

		/**
		 * Collects embedded non-lyric text events, technical/setup memos, and
		 * (for instrumental songs) markers/cues for the collapsed notes card.
		 */
		public List<String> collectEmbeddedNotes() {
			List<String> out = new ArrayList<>();
			boolean hasLyrics = hasTimedLyrics();
			String prev = null;
			for (HeaderItem item : headers) {
				if (item.kind == HeaderKind.COMMENT) {
					String line = item.decode();
					if (!line.isEmpty() && isSystemMemo(line) && !line.equals(prev)) {
						out.add(line);
						prev = line;
					}
				}
			}
			for (TimedEvent ev : events) {
				if (ev.kind == EventKind.TEXT) {
					String line = cleanLine(ev.decode());
					if (!line.isEmpty() && !line.equals(prev)) {
						out.add(line);
						prev = line;
					}
				} else if (ev.kind == EventKind.MARKER || ev.kind == EventKind.CUE) {
					String line = cleanLine(ev.decode());
					if (!line.isEmpty() && (!hasLyrics || isSystemMemo(line)) && !line.equals(prev)) {
						out.add(line);
						prev = line;
					}
				}
			}
			return out;
		}

		/** Backward-compatible alias returning technical/embedded notes. */
		public List<String> uniqueSystemMemos() {
			return new ArrayList<>(new LinkedHashSet<>(collectEmbeddedNotes()));
		}

		private static void flushLine(List<LyricLine> out, StringBuilder cur, int startMs, boolean marker) {
			String s = cur.toString().trim();
			cur.setLength(0);
			if (!s.isEmpty()) {
				out.add(new LyricLine(startMs, s, marker));
			}
		}
	}

	private static final class RawEvent {
		final long tick;
		final int order;
		final EventKind kind;
		final byte[] bytes;
		final int[] bitmap;
		final boolean newLine;

		RawEvent(long tick, int order, EventKind kind, byte[] bytes, int[] bitmap, boolean newLine) {
			this.tick = tick;
			this.order = order;
			this.kind = kind;
			this.bytes = bytes;
			this.bitmap = bitmap;
			this.newLine = newLine;
		}
	}

	private static final class TempoPoint {
		final long tick;
		final int tempoUs;

		TempoPoint(long tick, int tempoUs) {
			this.tick = tick;
			this.tempoUs = tempoUs;
		}
	}

	private MidiTextExtractor() {
	}

	/** Loads and extracts embedded text/messages from a MIDI/KAR/RMI path or SAF URI. */
	public static SongTextData extract(Context context, String songPath) {
		if (context == null || songPath == null || !MidiTitleReader.isMidiPath(songPath)) {
			return SongTextData.EMPTY;
		}
		try (InputStream in = open(context, songPath)) {
			if (in == null) return SongTextData.EMPTY;
			byte[] data = readBounded(in, MAX_FILE_BYTES);
			if (data == null) return SongTextData.EMPTY;
			return parse(data);
		} catch (Exception ignored) {
			return SongTextData.EMPTY;
		}
	}

	private static InputStream open(Context context, String path) throws IOException {
		String clean = path.trim();
		if (clean.startsWith("content://")) {
			return context.getContentResolver().openInputStream(Uri.parse(clean));
		}
		if (clean.startsWith("file://")) {
			String fp = Uri.parse(clean).getPath();
			if (fp != null) {
				File f = new File(fp);
				if (f.isFile() && f.canRead()) return new FileInputStream(f);
			}
		}
		File direct = new File(clean);
		if (direct.isFile() && direct.canRead()) return new FileInputStream(direct);
		Uri source = MusicDocument.source(context, clean);
		if (source != null) return context.getContentResolver().openInputStream(source);
		Uri saf = SafPathResolver.toDocumentUri(context, clean);
		if (saf != null) return context.getContentResolver().openInputStream(saf);
		return null;
	}

	private static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		byte[] buf = new byte[16384];
		int total = 0;
		int n;
		while ((n = in.read(buf)) != -1) {
			total += n;
			if (total > maxBytes) return null;
			out.write(buf, 0, n);
		}
		return out.toByteArray();
	}

	/** Pure-Java SMF / RIFF-RMID parser. */
	public static SongTextData parse(byte[] data) {
		if (data == null || data.length < 14) return SongTextData.EMPTY;
		int header = findMThd(data, data.length);
		if (header < 0 || header + 14 > data.length) return SongTextData.EMPTY;
		long headerLenLong = readU32(data, header + 4);
		if (headerLenLong < 6 || headerLenLong > 65535) return SongTextData.EMPTY;
		int headerLen = (int) headerLenLong;
		long headerEndLong = (long) header + 8L + headerLen;
		if (headerEndLong > data.length) return SongTextData.EMPTY;
		int format = readU16(data, header + 8);
		if (format > 2) return SongTextData.EMPTY;
		int division = readU16(data, header + 12);
		boolean isSmpte = (division & 0x8000) != 0;
		int ppq = isSmpte ? 480 : Math.max(1, division);
		double smpteTicksPerSec = 1000.0;
		if (isSmpte) {
			int negFps = (byte) ((division >> 8) & 0xFF);
			int fps = Math.max(1, -negFps);
			double actualFps = (fps == 29) ? 29.97 : fps;
			int tpf = Math.max(1, division & 0xFF);
			smpteTicksPerSec = actualFps * tpf;
		}

		List<TempoPoint> tempos = new ArrayList<>();
		List<HeaderItem> headers = new ArrayList<>();
		List<RawEvent> rawEvents = new ArrayList<>();
		int[] seqCounter = {0};
		boolean[] karDetected = {false};
		boolean[] hasLcd = {false};

		int pos = (int) headerEndLong;
		int trackIndex = 0;
		while (pos + 8 <= data.length) {
			long chunkLen = readU32(data, pos + 4);
			int chunkStart = pos + 8;
			if (chunkLen < 0) break;
			long chunkEndLong = (long) chunkStart + chunkLen;
			int chunkEnd = (int) Math.min((long) data.length, chunkEndLong);
			if (isTag(data, pos, 'M', 'T', 'r', 'k')) {
				parseTrack(data, chunkStart, chunkEnd, trackIndex, tempos, headers, rawEvents,
						seqCounter, karDetected, hasLcd);
				trackIndex++;
			}
			if (chunkEndLong > data.length || chunkEndLong <= pos) break;
			pos = (int) chunkEndLong;
		}

		if (headers.isEmpty() && rawEvents.isEmpty()) return SongTextData.EMPTY;

		// Build tempo lookup arrays
		Collections.sort(tempos, Comparator.comparingLong(t -> t.tick));
		List<TempoPoint> dedupTempos = new ArrayList<>();
		for (TempoPoint tp : tempos) {
			if (!dedupTempos.isEmpty() && dedupTempos.get(dedupTempos.size() - 1).tick == tp.tick) {
				dedupTempos.set(dedupTempos.size() - 1, tp);
			} else {
				dedupTempos.add(tp);
			}
		}
		int tn = dedupTempos.size();
		long[] tempoTicks = new long[tn + 1];
		double[] tempoMs = new double[tn + 1];
		int[] tempoUs = new int[tn + 1];
		tempoTicks[0] = 0;
		tempoMs[0] = 0.0;
		tempoUs[0] = DEFAULT_TEMPO_US;
		int tCount = 1;
		for (TempoPoint tp : dedupTempos) {
			if (tp.tick == 0) {
				tempoUs[0] = tp.tempoUs;
			} else {
				double prevMs = tempoMs[tCount - 1];
				long dt = tp.tick - tempoTicks[tCount - 1];
				double segMs = (dt * (double) tempoUs[tCount - 1]) / (ppq * 1000.0);
				tempoTicks[tCount] = tp.tick;
				tempoMs[tCount] = prevMs + segMs;
				tempoUs[tCount] = tp.tempoUs;
				tCount++;
			}
		}

		Collections.sort(rawEvents, (a, b) -> {
			int c = Long.compare(a.tick, b.tick);
			return c != 0 ? c : Integer.compare(a.order, b.order);
		});

		List<TimedEvent> timed = new ArrayList<>(rawEvents.size());
		for (RawEvent re : rawEvents) {
			int ms = isSmpte
					? (int) Math.min(Integer.MAX_VALUE, Math.round((re.tick * 1000.0) / smpteTicksPerSec))
					: tickToMs(re.tick, tempoTicks, tempoMs, tempoUs, tCount, ppq);
			timed.add(new TimedEvent(ms, re.order, re.kind, re.bytes, re.bitmap, re.newLine));
		}

		return new SongTextData(headers, timed, hasLcd[0]);
	}

	private static void parseTrack(byte[] data, int start, int end, int trackIndex,
	                               List<TempoPoint> tempos, List<HeaderItem> headers,
	                               List<RawEvent> events, int[] seqCounter,
	                               boolean[] karDetected, boolean[] hasLcd) {
		int[] pos = {start};
		int runningStatus = 0;
		long tick = 0;
		boolean trackIsKaraoke = false;
		byte[] gsLcdBuf = new byte[32];
		byte[] xgLcdBuf = new byte[32];
		Arrays.fill(gsLcdBuf, (byte) ' ');
		Arrays.fill(xgLcdBuf, (byte) ' ');

		while (pos[0] < end) {
			int delta = readVarLen(data, pos, end);
			if (delta < 0) break;
			tick += delta;
			if (pos[0] >= end) break;
			int status = data[pos[0]] & 0xFF;
			if (status >= 0x80) {
				pos[0]++;
				runningStatus = status < 0xF0 ? status : 0;
			} else {
				status = runningStatus;
				if (status < 0x80) break;
			}

			if (status == 0xFF) {
				if (pos[0] >= end) break;
				int metaType = data[pos[0]++] & 0xFF;
				int metaLen = readVarLen(data, pos, end);
				if (metaLen < 0 || metaLen > end - pos[0]) break;
				int payloadStart = pos[0];
				pos[0] += metaLen;

				if (metaType == 0x2F) {
					break;
				} else if (metaType == 0x51 && metaLen == 3) {
					int us = ((data[payloadStart] & 0xFF) << 16)
							| ((data[payloadStart + 1] & 0xFF) << 8)
							| (data[payloadStart + 2] & 0xFF);
					if (us > 0) tempos.add(new TempoPoint(tick, us));
				} else if (metaLen > 0 && events.size() < MAX_EVENTS) {
					int cappedLen = Math.min(metaLen, MAX_EVENT_BYTES);
					byte[] raw = Arrays.copyOfRange(data, payloadStart, payloadStart + cappedLen);
					handleMetaText(metaType, trackIndex, tick, raw, headers, events,
							seqCounter, karDetected, trackIsKaraoke);
					if (metaType == 0x03 && isKaraokeTrackName(raw)) {
						trackIsKaraoke = true;
						karDetected[0] = true;
					} else if (metaType == 0x01 && isKarHeaderTag(raw)) {
						karDetected[0] = true;
						trackIsKaraoke = true;
					}
				}
			} else if (status == 0xF0 || status == 0xF7) {
				int sysexLen = readVarLen(data, pos, end);
				if (sysexLen < 0 || sysexLen > end - pos[0]) break;
				int payloadStart = pos[0];
				pos[0] += sysexLen;
				runningStatus = 0;
				if (status == 0xF0 && sysexLen >= 7 && events.size() < MAX_EVENTS) {
					handleSysEx(data, payloadStart, sysexLen, tick, events, seqCounter, hasLcd, gsLcdBuf, xgLcdBuf);
				}
			} else {
				int high = status & 0xF0;
				int dataLen = (high == 0xC0 || high == 0xD0) ? 1
						: (high == 0x80 || high == 0x90 || high == 0xA0 || high == 0xB0 || high == 0xE0) ? 2 : 0;
				if (dataLen == 0 || pos[0] + dataLen > end) break;
				pos[0] += dataLen;
			}
		}
	}

	private static void handleMetaText(int metaType, int trackIndex, long tick, byte[] raw,
	                                   List<HeaderItem> headers, List<RawEvent> events,
	                                   int[] seqCounter, boolean[] karDetected, boolean trackIsKaraoke) {
		switch (metaType) {
			case 0x02: // Copyright
				if (!isBlankAscii(raw)) {
					headers.add(new HeaderItem(HeaderKind.COPYRIGHT, raw));
				}
				break;
			case 0x03: // Sequence / Track Name
				if (trackIndex == 0 && !isBlankAscii(raw)) {
					String check = MidiTitleReader.cleanTitle(TextDecoder.decodeAuto(raw, 0, raw.length));
					if (check != null) {
						headers.add(new HeaderItem(HeaderKind.TITLE, raw));
					}
				}
				break;
			case 0x05: // Lyric
				if (raw.length > 0) {
					boolean nl = false;
					byte[] body = raw;
					if (raw[0] == '/' || raw[0] == '\\') {
						nl = true;
						body = Arrays.copyOfRange(raw, 1, raw.length);
					}
					events.add(new RawEvent(tick, seqCounter[0]++, EventKind.LYRIC, body, null, nl));
				}
				break;
			case 0x06: // Marker
				if (!isBlankAscii(raw)) {
					events.add(new RawEvent(tick, seqCounter[0]++, EventKind.MARKER, raw, null, true));
				}
				break;
			case 0x07: // Cue Point
				if (!isBlankAscii(raw)) {
					events.add(new RawEvent(tick, seqCounter[0]++, EventKind.CUE, raw, null, true));
				}
				break;
			case 0x01: // Text Event (comments or Soft Karaoke .kar lyrics)
				if (raw.length == 0) break;
				if (raw[0] == '@' && raw.length >= 2) {
					char tag = (char) (raw[1] & 0xFF);
					if (tag == 'T' && raw.length > 2) {
						headers.add(new HeaderItem(HeaderKind.TITLE, Arrays.copyOfRange(raw, 2, raw.length)));
						karDetected[0] = true;
						break;
					} else if (tag == 'L' && raw.length > 2) {
						headers.add(new HeaderItem(HeaderKind.LANGUAGE, Arrays.copyOfRange(raw, 2, raw.length)));
						karDetected[0] = true;
						break;
					} else if (tag == 'I' && raw.length > 2) {
						headers.add(new HeaderItem(HeaderKind.COMMENT, Arrays.copyOfRange(raw, 2, raw.length)));
						karDetected[0] = true;
						break;
					} else if (tag == 'K' || tag == 'V') {
						karDetected[0] = true;
						break;
					}
				}
				if (trackIsKaraoke || (karDetected[0] && (tick > 0 || raw[0] == '/' || raw[0] == '\\'))) {
					boolean nl = (raw[0] == '/' || raw[0] == '\\');
					byte[] body = nl ? Arrays.copyOfRange(raw, 1, raw.length) : raw;
					events.add(new RawEvent(tick, seqCounter[0]++, EventKind.KARAOKE, body, null, nl));
				} else if (tick == 0) {
					if (!isBlankAscii(raw)) {
						headers.add(new HeaderItem(HeaderKind.COMMENT, raw));
					}
				} else {
					if (!isBlankAscii(raw)) {
						events.add(new RawEvent(tick, seqCounter[0]++, EventKind.TEXT, raw, null, true));
					}
				}
				break;
			default:
				break;
		}
	}

	private static void handleSysEx(byte[] data, int off, int len, long tick,
	                                List<RawEvent> events, int[] seqCounter,
	                                boolean[] hasLcd, byte[] gsLcdBuf, byte[] xgLcdBuf) {
		// Trim trailing 0xF7 if present
		int n = len;
		while (n > 0 && (data[off + n - 1] & 0xFF) == 0xF7) n--;
		if (n < 7) return;
		int mfr = data[off] & 0xFF;
		int dev = data[off + 1] & 0xFF;

		// Roland GS (0x41, dev 0x10..0x1F, model 0x45 = Sound Canvas Display, cmd 0x12 = DT1)
		if (mfr == 0x41 && (dev >= 0x10 && dev <= 0x1F)
				&& (data[off + 2] & 0xFF) == 0x45 && (data[off + 3] & 0xFF) == 0x12) {
			int a1 = data[off + 4] & 0xFF;
			int a2 = data[off + 5] & 0xFF;
			int a3 = data[off + 6] & 0xFF;
			// Body starts at off + 7; last byte before F7 is Roland checksum
			int bodyLen = n - 8;
			if (bodyLen <= 0) return;
			if (a1 == 0x10 && a2 == 0x00 && a3 < 32) {
				// Roland GS Display Letter (ASCII/Shift_JIS text up to 32 bytes; may update from offset a3)
				byte[] text;
				if (a3 == 0 && bodyLen > 32) {
					text = Arrays.copyOfRange(data, off + 7, off + 7 + Math.min(bodyLen, 256));
				} else {
					if (a3 == 0) Arrays.fill(gsLcdBuf, (byte) ' ');
					int copy = Math.min(bodyLen, 32 - a3);
					System.arraycopy(data, off + 7, gsLcdBuf, a3, copy);
					text = Arrays.copyOf(gsLcdBuf, 32);
				}
				if (!isBlankAscii(text)) {
					hasLcd[0] = true;
					events.add(new RawEvent(tick, seqCounter[0]++, EventKind.GS_LCD_TEXT, text, null, true));
				}
			} else if (a1 == 0x10 && a2 == 0x01 && bodyLen >= 16) {
				// Roland GS 16x16 Dot Matrix Display Bitmap (64 bytes = 4 blocks x 16 rows x 5 bits)
				int[] rows = decodeGsBitmap16x16(data, off + 7, Math.min(bodyLen, 64));
				hasLcd[0] = true;
				events.add(new RawEvent(tick, seqCounter[0]++, EventKind.GS_LCD_BITMAP, null, rows, false));
			}
			return;
		}

		// Yamaha XG (0x43, dev 0x10..0x1F, model 0x4C)
		if (mfr == 0x43 && (dev >= 0x10 && dev <= 0x1F) && (data[off + 2] & 0xFF) == 0x4C) {
			int a1 = data[off + 3] & 0xFF;
			int a2 = data[off + 4] & 0xFF;
			int a3 = data[off + 5] & 0xFF;
			int bodyLen = n - 6;
			if (bodyLen <= 0) return;
			if (a1 == 0x06 && a2 == 0x00 && a3 < 32) {
				// Yamaha XG Display Letter (32-byte buffer starting at offset a3)
				if (a3 == 0) Arrays.fill(xgLcdBuf, (byte) ' ');
				int copy = Math.min(bodyLen, 32 - a3);
				System.arraycopy(data, off + 6, xgLcdBuf, a3, copy);
				byte[] snap = Arrays.copyOf(xgLcdBuf, 32);
				if (!isBlankAscii(snap)) {
					hasLcd[0] = true;
					events.add(new RawEvent(tick, seqCounter[0]++, EventKind.XG_LCD_TEXT, snap, null, true));
				}
			} else if (a1 == 0x07 && a2 == 0x00 && a3 == 0x00 && bodyLen >= 16) {
				// Yamaha XG 16x16 Display Bitmap (48 bytes = 3 blocks x 16 rows x 7 bits)
				int[] rows = decodeXgBitmap16x16(data, off + 6, Math.min(bodyLen, 48));
				hasLcd[0] = true;
				events.add(new RawEvent(tick, seqCounter[0]++, EventKind.XG_LCD_BITMAP, null, rows, false));
			}
		}
	}

	/** Decodes Roland SC-55/SC-88 16x16 LCD bitmap (up to 64 bytes: 4 column blocks of 16 rows, 5 bits/byte). */
	static int[] decodeGsBitmap16x16(byte[] data, int off, int len) {
		int[] rows = new int[16];
		for (int block = 0; block < 4; block++) {
			for (int y = 0; y < 16; y++) {
				int idx = block * 16 + y;
				if (idx >= len) break;
				int bits = data[off + idx] & 0x1F;
				for (int b = 0; b < 5; b++) {
					int col = block * 5 + b;
					if (col >= 16) break;
					if ((bits & (0x10 >> b)) != 0) {
						rows[y] |= (1 << (15 - col));
					}
				}
			}
		}
		return rows;
	}

	/** Decodes Yamaha XG 16x16 LCD bitmap (up to 48 bytes: 3 column blocks of 16 rows, 7 bits/byte). */
	static int[] decodeXgBitmap16x16(byte[] data, int off, int len) {
		int[] rows = new int[16];
		for (int block = 0; block < 3; block++) {
			for (int y = 0; y < 16; y++) {
				int idx = block * 16 + y;
				if (idx >= len) break;
				int bits = data[off + idx] & 0x7F;
				for (int b = 0; b < 7; b++) {
					int col = block * 7 + b;
					if (col >= 16) break;
					if ((bits & (0x40 >> b)) != 0) {
						rows[y] |= (1 << (15 - col));
					}
				}
			}
		}
		return rows;
	}

	private static boolean isKaraokeTrackName(byte[] raw) {
		String s = TextDecoder.decodeAuto(raw, 0, raw.length).trim().toLowerCase(java.util.Locale.ROOT);
		return s.equals("words") || s.equals("lyrics") || s.contains("karaoke");
	}

	private static boolean isKarHeaderTag(byte[] raw) {
		return raw.length >= 2 && raw[0] == '@' && (raw[1] == 'K' || raw[1] == 'T' || raw[1] == 'L' || raw[1] == 'I');
	}

	private static boolean isBlankAscii(byte[] raw) {
		for (byte b : raw) {
			int v = b & 0xFF;
			if (v > 0x20 && v != 0x7F) return false;
		}
		return true;
	}

	/**
	 * Heuristic classifying technical DAW/sequencer/MIDI-control memos (such as
	 * "GS Reset", "control track", "Created with Cakewalk", "LoopStart", or
	 * punctuation-only dividers) separately from human-readable liner notes.
	 */
	public static boolean isSystemMemo(String raw) {
		if (raw == null) return true;
		String s = raw.trim();
		if (s.isEmpty()) return true;
		// Pure punctuation, whitespace, or numbers (e.g. "---", "=====", "120", "4/4")
		boolean hasLetterOrCjk = false;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (Character.isLetter(c)) {
				hasLetterOrCjk = true;
				break;
			}
		}
		if (!hasLetterOrCjk) return true;
		// Internal sequencer directives ($..., %..., ::..., R:..., E:...) or bracketed/starred SysEx headers
		if (s.startsWith("$") || s.startsWith("%") || s.startsWith("::")
				|| s.startsWith("R:") || s.startsWith("E:") || s.startsWith("S:")
				|| (s.startsWith("<") && s.endsWith(">"))
				|| s.startsWith("***") || s.startsWith("---") || s.startsWith("===")) {
			return true;
		}
		String lower = s.toLowerCase(java.util.Locale.ROOT)
				.replaceAll("[\\s_\\-]+", " ")
				.trim();
		// Exact control / setup / reset / loop / placeholder tags
		if (lower.equals("control track") || lower.equals("conductor") || lower.equals("conductor track")
				|| lower.equals("master") || lower.equals("master track") || lower.equals("tempo")
				|| lower.equals("tempo track") || lower.equals("setup") || lower.equals("init")
				|| lower.equals("initialize") || lower.equals("initialization") || lower.equals("reset")
				|| lower.equals("sysex") || lower.equals("sys ex") || lower.equals("meta")
				|| lower.equals("untitled") || lower.equals("gm") || lower.equals("gs") || lower.equals("xg")
				|| lower.equals("gm2") || lower.equals("gm on") || lower.equals("gs on") || lower.equals("xg on")
				|| lower.equals("gm reset") || lower.equals("gs reset") || lower.equals("xg reset")
				|| lower.equals("gm system on") || lower.equals("gs system on") || lower.equals("xg system on")
				|| lower.equals("gm2 system on") || lower.equals("loopstart") || lower.equals("loopend")
				|| lower.equals("loop start") || lower.equals("loop end") || lower.equals("loop")
				|| lower.equals("end") || lower.equals("start") || lower.equals("midi")
				|| lower.equals("midi file") || lower.equals("smf") || lower.equals("midiout")) {
			return true;
		}
		// Generic numbered track / bar / BPM markers
		if (lower.matches("^(track|trk|ch|channel|bar|measure|meas|part|pattern)\\s*#?\\d+$")
				|| lower.matches("^\\d+(\\.\\d+)?\\s*bpm$")
				|| lower.matches("^(gm|gs|xg)\\s*(setup|init|reset|mode|system).*")) {
			return true;
		}
		// Short DAW/tool auto-stamps (keep longer human notes that happen to mention a synth!)
		if (lower.length() <= 64) {
			if (lower.startsWith("created with ") || lower.startsWith("created by ")
					|| lower.startsWith("generated by ") || lower.startsWith("generated with ")
					|| lower.startsWith("exported from ") || lower.startsWith("exported by ")
					|| lower.startsWith("recorded with ") || lower.startsWith("converted by ")
					|| lower.startsWith("converted with ") || lower.startsWith("encoded by ")
					|| lower.startsWith("cakewalk") || lower.startsWith("sonar")
					|| lower.startsWith("domino") || lower.startsWith("xgworks")
					|| lower.startsWith("music studio") || lower.startsWith("singer song writer")
					|| lower.startsWith("musescore") || lower.startsWith("finale")
					|| lower.startsWith("sibelius") || lower.startsWith("cubase")
					|| lower.startsWith("fl studio") || lower.startsWith("anvil studio")
					|| lower.startsWith("noteworthy") || lower.startsWith("band-in-a-box")
					|| lower.startsWith("rosegarden") || lower.startsWith("lmms")
					|| lower.startsWith("midieditor") || lower.startsWith("timidity")) {
				return true;
			}
		}
		return false;
	}

	private static String cleanLine(String s) {
		if (s == null) return "";
		String v = TextDecoder.stripBom(s).replace('\r', '\n');
		StringBuilder sb = new StringBuilder(v.length());
		for (int i = 0; i < v.length(); i++) {
			char c = v.charAt(i);
			if (c == '\n' || c == '\t' || c >= 0x20) sb.append(c);
		}
		return sb.toString().trim();
	}

	private static int tickToMs(long tick, long[] tempoTicks, double[] tempoMs, int[] tempoUs, int count, int ppq) {
		int lo = 0, hi = count;
		while (lo < hi) {
			int mid = (lo + hi) >>> 1;
			if (tempoTicks[mid] <= tick) lo = mid + 1;
			else hi = mid;
		}
		int idx = Math.max(0, lo - 1);
		long dt = tick - tempoTicks[idx];
		double ms = tempoMs[idx] + (dt * (double) tempoUs[idx]) / (ppq * 1000.0);
		return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, Math.round(ms)));
	}

	private static int readVarLen(byte[] data, int[] pos, int end) {
		int value = 0;
		for (int i = 0; i < 4; i++) {
			if (pos[0] >= end) return -1;
			int b = data[pos[0]++] & 0xFF;
			value = (value << 7) | (b & 0x7F);
			if ((b & 0x80) == 0) return value;
		}
		return -1;
	}

	private static int findMThd(byte[] data, int length) {
		int limit = Math.min(length - 4, MAX_HEADER_SCAN);
		for (int i = 0; i <= limit; i++) {
			if (isTag(data, i, 'M', 'T', 'h', 'd')) return i;
		}
		return -1;
	}

	private static boolean isTag(byte[] data, int pos, char a, char b, char c, char d) {
		return pos >= 0 && pos + 3 < data.length
				&& data[pos] == a && data[pos + 1] == b
				&& data[pos + 2] == c && data[pos + 3] == d;
	}

	private static int readU16(byte[] data, int pos) {
		return ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
	}

	private static long readU32(byte[] data, int pos) {
		return ((long) (data[pos] & 0xFF) << 24) | ((data[pos + 1] & 0xFF) << 16)
				| ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
	}
}
