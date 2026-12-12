/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.synth;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Fast, zero-dependency Standard MIDI File (.mid / .smf / .kar / RIFF .rmi)
 * note-event timeline parser for lookahead Piano Roll rendering.
 *
 * <p>Converts every Note On / Note Off pair across all tracks into exact
 * original-tempo milliseconds using the file's full FF 51 tempo map. Stored in
 * primitive parallel arrays sorted by startMs so 60fps rendering allocates
 * zero objects per frame.</p>
 */
public final class MidiNoteTimeline {

	/** Guard against pathological multi-million-note Black MIDI files. */
	private static final int MAX_NOTES = 200_000;
	private static final int MAX_FILE_BYTES = 16 * 1024 * 1024;

	public final int count;
	public final int[] startMs;
	public final int[] endMs;
	public final int[] longestEndMs;
	public final byte[] note;
	public final byte[] channel;
	public final byte[] velocity;
	public final int durationMs;
	public final int firstNoteMs;
	public final int maxNoteDurationMs;
	public final int[] beatMs;
	public final boolean[] isBar;
	public final int[] barNumber;

	private MidiNoteTimeline(int[] startMs, int[] endMs, byte[] note, byte[] channel, byte[] velocity,
			int durationMs, int firstNoteMs, int maxNoteDurationMs, int[] beatMs, boolean[] isBar, int[] barNumber) {
		this.count = startMs.length;
		this.startMs = startMs;
		this.endMs = endMs;
		this.longestEndMs = buildLongestEndMs(endMs);
		this.note = note;
		this.channel = channel;
		this.velocity = velocity;
		this.durationMs = durationMs;
		this.firstNoteMs = firstNoteMs;
		this.maxNoteDurationMs = maxNoteDurationMs;
		this.beatMs = beatMs != null ? beatMs : new int[0];
		this.isBar = isBar != null ? isBar : new boolean[0];
		this.barNumber = barNumber != null ? barNumber : new int[0];
	}

	/**
	 * Returns a timeline with leading silence removed (matching TiMidity++
	 * when opt_preserve_silence == 0).
	 */
	public MidiNoteTimeline trimLeadingSilence() {
		if (count == 0 || firstNoteMs <= 0) return this;
		int[] s = new int[count];
		int[] e = new int[count];
		for (int i = 0; i < count; i++) {
			s[i] = Math.max(0, startMs[i] - firstNoteMs);
			e[i] = Math.max(s[i] + 20, endMs[i] - firstNoteMs);
		}
		int keep = 0;
		for (int i = 0; i < beatMs.length; i++) {
			if (beatMs[i] >= firstNoteMs) keep++;
		}
		int[] tb = new int[keep];
		boolean[] tbar = new boolean[keep];
		int[] tnum = new int[keep];
		int k = 0;
		for (int i = 0; i < beatMs.length; i++) {
			if (beatMs[i] >= firstNoteMs) {
				tb[k] = beatMs[i] - firstNoteMs;
				tbar[k] = isBar[i];
				tnum[k] = i < barNumber.length ? barNumber[i] : 0;
				k++;
			}
		}
		return new MidiNoteTimeline(s, e, note, channel, velocity,
				Math.max(0, durationMs - firstNoteMs), 0, maxNoteDurationMs, tb, tbar, tnum);
	}

	/** Binary search for the first musical beat index whose beatMs >= targetMs. */
	public int firstBeatAt(int targetMs) {
		int lo = 0;
		int hi = beatMs.length;
		while (lo < hi) {
			int mid = (lo + hi) >>> 1;
			if (beatMs[mid] < targetMs) lo = mid + 1;
			else hi = mid;
		}
		return lo;
	}

	/**
	 * Binary search for the first note index whose startMs >= targetMs.
	 * Callers subtract {@link #maxNoteDurationMs} when scanning for notes that
	 * started earlier and are still sounding at {@code nowMs}.
	 */
	private static int[] buildLongestEndMs(int[] endMs) {
		int[] prefix = new int[endMs.length];
		int max = 0;
		for (int i = 0; i < endMs.length; i++) {
			if (endMs[i] > max) max = endMs[i];
			prefix[i] = max;
		}
		return prefix;
	}

	/**
	 * O(log N) binary search for the first note index that could still be active
	 * at {@code nowMs} (i.e. {@code longestEndMs[idx] > nowMs}).
	 */
	public int firstActiveAt(int nowMs) {
		int lo = 0;
		int hi = count;
		while (lo < hi) {
			int mid = (lo + hi) >>> 1;
			if (longestEndMs[mid] <= nowMs) lo = mid + 1;
			else hi = mid;
		}
		return lo;
	}

	public int lowerBoundStartMs(int targetMs) {
		int lo = 0;
		int hi = count;
		while (lo < hi) {
			int mid = (lo + hi) >>> 1;
			if (startMs[mid] < targetMs) lo = mid + 1;
			else hi = mid;
		}
		return lo;
	}

	public static MidiNoteTimeline parseFile(String path) {
		return readFile(path, null);
	}

	public static MidiNoteTimeline parse(InputStream input) throws IOException {
		if (input == null) return null;
		return parse(readAll(input, 4096), null);
	}

	public static MidiPartScore readParts(String path, boolean trim) {
		MidiPartScore.Programs programs = new MidiPartScore.Programs();
		MidiNoteTimeline notes = readFile(path, programs);
		return notes == null ? null : new MidiPartScore(notes, programs, trim);
	}

	public static MidiPartScore readParts(InputStream input, boolean trim) throws IOException {
		if (input == null) return null;
		MidiPartScore.Programs programs = new MidiPartScore.Programs();
		MidiNoteTimeline notes = parse(readAll(input, 4096), programs);
		return notes == null ? null : new MidiPartScore(notes, programs, trim);
	}

	private static MidiNoteTimeline readFile(String path, MidiPartScore.Programs programs) {
		if (path == null || path.isEmpty()) return null;
		File f = new File(path);
		if (!f.isFile() || f.length() <= 14 || f.length() > MAX_FILE_BYTES) return null;
		try (FileInputStream in = new FileInputStream(f)) {
			byte[] data = readAll(in, (int) f.length());
			return parse(data, programs);
		} catch (Exception ignored) {
			return null;
		}
	}

	private static byte[] readAll(InputStream in, int expected) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, expected));
		byte[] buf = new byte[8192];
		int n;
		while ((n = in.read(buf)) > 0) {
			out.write(buf, 0, n);
			if (out.size() > MAX_FILE_BYTES) throw new IOException("MIDI too large");
		}
		return out.toByteArray();
	}

	private static final class TempoPoint {
		final long tick;
		final int usPerQuarter;
		final int seq;
		TempoPoint(long tick, int usPerQuarter, int seq) {
			this.tick = tick;
			this.usPerQuarter = usPerQuarter;
			this.seq = seq;
		}
	}

	private static final class TimeSigPoint {
		final long tick;
		final int num;
		final int denPow;
		final int seq;
		TimeSigPoint(long tick, int num, int denPow, int seq) {
			this.tick = tick;
			this.num = num;
			this.denPow = denPow;
			this.seq = seq;
		}
	}

	private static final class RawNote {
		final long startTick;
		long endTick;
		final byte note;
		final byte channel;
		final byte velocity;
		RawNote(long startTick, byte note, byte channel, byte velocity) {
			this.startTick = startTick;
			this.endTick = startTick;
			this.note = note;
			this.channel = channel;
			this.velocity = velocity;
		}
	}

	/** Parses raw SMF (.mid/.kar) or RIFF-wrapped .rmi bytes. Returns null if not SMF. */
	public static MidiNoteTimeline parse(byte[] data) {
		return parse(data, null);
	}

	static MidiNoteTimeline parse(byte[] data, MidiPartScore.Programs programs) {
		if (data == null || data.length < 14) return null;
		int pos = findMThd(data);
		if (pos < 0 || pos + 14 > data.length) return null;

		int headerLen = readU32(data, pos + 4);
		if (headerLen < 6 || (long) pos + 8L + headerLen > data.length) return null;
		boolean mergeTracks = readU16(data, pos + 8) == 1;
		int numTracks = readU16(data, pos + 10);
		int division = readU16(data, pos + 12);
		// SMPTE negative division fallback: approximate ticks/sec
		final boolean isSmpte = (division & 0x8000) != 0;
		final int ppq = isSmpte ? 480 : Math.max(1, division);
		final double smpteTicksPerSec;
		if (isSmpte) {
			int fpsByte = (byte) ((division >> 8) & 0xFF);
			double fps = fpsByte == -29 ? 29.97 : Math.max(1, -fpsByte);
			int subFrames = Math.max(1, division & 0xFF);
			smpteTicksPerSec = fps * subFrames;
		} else {
			smpteTicksPerSec = 0.0;
		}

		pos += 8 + headerLen;
		List<TempoPoint> tempos = new ArrayList<>();
		tempos.add(new TempoPoint(0L, 500_000, 0)); // 120 BPM default
		int tempoSeq = 1;
		List<TimeSigPoint> timeSigs = new ArrayList<>();
		timeSigs.add(new TimeSigPoint(0L, 4, 2, 0)); // 4/4 default
		int tsSeq = 1;

		List<RawNote> rawNotes = new ArrayList<>(1024);
		long maxTick = 0L;

		// SMF 1 tracks share a channel per port. Preserve track order for ties.
		class ChannelEvent {
			final long tick;
			final int hi, ch, n, v;
			ChannelEvent(long tick, int hi, int ch, int n, int v) {
				this.tick = tick;
				this.hi = hi;
				this.ch = ch;
				this.n = n;
				this.v = v;
			}
		}
		List<ChannelEvent> events = new ArrayList<>();
		int tracksParsed = 0;
		while (pos + 8 <= data.length && tracksParsed < Math.max(1, numTracks) + 4) {
			int chunkLen = readU32(data, pos + 4);
			if (chunkLen < 0 || pos + 8L + chunkLen > data.length) {
				// Tolerate truncated last track
				chunkLen = Math.max(0, data.length - (pos + 8));
			}
			boolean isTrack = data[pos] == 'M' && data[pos + 1] == 'T'
					&& data[pos + 2] == 'r' && data[pos + 3] == 'k';
			int trkStart = pos + 8;
			int trkEnd = trkStart + chunkLen;
			pos = trkEnd;
			if (!isTrack) continue;
			tracksParsed++;

			int port = 0;
			long tick = 0L;
			int p = trkStart;
			int runningStatus = 0;

			while (p < trkEnd) {
				long delta = 0L;
				int shift = 0;
				while (p < trkEnd) {
					int b = data[p++] & 0xFF;
					delta = (delta << 7) | (b & 0x7F);
					if ((b & 0x80) == 0 || ++shift >= 4) break;
				}
				tick += delta;
				if (tick > maxTick) maxTick = tick;
				if (p >= trkEnd) break;

				int status = data[p] & 0xFF;
				if (status >= 0x80) {
					p++;
					if (status < 0xF0) runningStatus = status;
				} else {
					status = runningStatus;
					if (status < 0x80) break;
				}

				if (status == 0xFF) {
					if (p >= trkEnd) break;
					int metaType = data[p++] & 0xFF;
					int metaLen = 0;
					for (int k = 0; k < 4 && p < trkEnd; k++) {
						int b = data[p++] & 0xFF;
						metaLen = (metaLen << 7) | (b & 0x7F);
						if ((b & 0x80) == 0) break;
					}
					if (metaType == 0x51 && metaLen == 3 && p + 3 <= trkEnd) {
						int us = ((data[p] & 0xFF) << 16) | ((data[p + 1] & 0xFF) << 8) | (data[p + 2] & 0xFF);
						if (us > 0) tempos.add(new TempoPoint(tick, us, tempoSeq++));
					} else if (metaType == 0x58 && metaLen >= 2 && p + 2 <= trkEnd) {
						int num = Math.max(1, Math.min(32, data[p] & 0xFF));
						int denPow = Math.max(0, Math.min(6, data[p + 1] & 0xFF));
						timeSigs.add(new TimeSigPoint(tick, num, denPow, tsSeq++));
					}
					if (metaType == 0x21 && metaLen == 1 && p < trkEnd)
						port = (data[p] & 1) * 16;
					if (metaLen < 0 || metaLen > trkEnd - p) { p = trkEnd; break; }
					p += metaLen;
					if (metaType == 0x2F) break; // End of track
				} else if (status == 0xF0 || status == 0xF7) {
					int len = 0;
					for (int k = 0; k < 4 && p < trkEnd; k++) {
						int b = data[p++] & 0xFF;
						len = (len << 7) | (b & 0x7F);
						if ((b & 0x80) == 0) break;
					}
					if (len < 0 || len > trkEnd - p) { p = trkEnd; break; }
					p += len;
				} else {
					int hi = status & 0xF0;
					int ch = port + (status & 0x0F);
					if (hi == 0xC0 || hi == 0xD0) {
						if (p >= trkEnd) break;
						if (programs != null && hi == 0xC0)
							programs.add(tick, ch, data[p] & 127);
						p += 1;
					} else if (hi == 0x80 || hi == 0x90 || hi == 0xB0) {
						if (p + 2 > trkEnd) break;
						int n = data[p++] & 127;
						int v = data[p++] & 127;
						if (hi == 0xB0 && n != 64 && n != 120 && n != 121 && n != 123) continue;
						if (events.size() >= MAX_NOTES * 4) return null;
						events.add(new ChannelEvent(tick, hi, ch, n, v));
					} else if (hi == 0xA0 || hi == 0xE0) {
						if (p + 2 > trkEnd) break;
						p += 2;
					} else {
						break;
					}
				}
			}
			if (mergeTracks) continue;
			// Format 0/2 tracks have independent note state.
			events.add(new ChannelEvent(tick, 0, 0, 0, 0));
		}
		if (mergeTracks) {
			Collections.sort(events, (a, b) -> Long.compare(a.tick, b.tick));
			events.add(new ChannelEvent(maxTick, 0, 0, 0, 0));
		}
		int chCount = 32;
		RawNote[] active = new RawNote[chCount * 128];
		boolean[] sustain = new boolean[chCount];
		@SuppressWarnings("unchecked")
		List<RawNote>[] sustained = new List[chCount];
		for (ChannelEvent event : events) {
			long tick = event.tick;
			int hi = event.hi, ch = event.ch, n = event.n, v = event.v;
			if (hi == 0x80 || hi == 0x90) {
				int slot = (ch << 7) | n;
				if (hi == 0x90 && v > 0) {
					if (active[slot] != null) {
						active[slot].endTick = Math.max(active[slot].startTick + 1, tick);
					}
					if (sustained[ch] != null && !sustained[ch].isEmpty()) {
						for (int si = sustained[ch].size() - 1; si >= 0; si--) {
							RawNote sn = sustained[ch].get(si);
							if ((sn.note & 0x7F) == n) {
								sn.endTick = Math.max(sn.startTick + 1, tick);
								sustained[ch].remove(si);
							}
						}
					}
					if (rawNotes.size() < MAX_NOTES) {
						RawNote rn = new RawNote(tick, (byte) n, (byte) ch, (byte) v);
						active[slot] = rn;
						rawNotes.add(rn);
					}
				} else {
					if (active[slot] != null) {
						if (sustain[ch]) {
							if (sustained[ch] == null) sustained[ch] = new ArrayList<>(8);
							sustained[ch].add(active[slot]);
						} else {
							active[slot].endTick = Math.max(active[slot].startTick + 1, tick);
						}
						active[slot] = null;
					}
				}
			} else if (hi == 0xB0) {
				int cc = n, val = v;
				if (cc == 64) {
					boolean down = val >= 64;
					sustain[ch] = down;
					if (!down && sustained[ch] != null && !sustained[ch].isEmpty()) {
						for (RawNote sn : sustained[ch]) {
							sn.endTick = Math.max(sn.startTick + 1, tick);
						}
						sustained[ch].clear();
					}
				} else if (cc == 120 || cc == 121 || cc == 123) {
					if (cc == 120 || cc == 123) {
						int base = ch << 7;
						for (int k = 0; k < 128; k++) {
							RawNote an = active[base | k];
							if (an != null) {
								if (cc == 123 && sustain[ch]) {
									if (sustained[ch] == null) sustained[ch] = new ArrayList<>(8);
									sustained[ch].add(an);
								} else {
									an.endTick = Math.max(an.startTick + 1, tick);
								}
								active[base | k] = null;
							}
						}
					}
					if (cc == 120 || cc == 121) {
						sustain[ch] = false;
						if (sustained[ch] != null && !sustained[ch].isEmpty()) {
							for (RawNote sn : sustained[ch]) {
								sn.endTick = Math.max(sn.startTick + 1, tick);
							}
							sustained[ch].clear();
						}
					}
				}
			} else {
				// Close any unterminated or still-sustained notes at end of track
				for (int c = 0; c < chCount; c++) {
					if (sustained[c] != null) {
						for (RawNote sn : sustained[c]) {
							sn.endTick = Math.max(sn.startTick + ppq / 4, tick);
						}
					}
				}
				for (int s = 0; s < active.length; s++) {
					if (active[s] != null) {
						active[s].endTick = Math.max(active[s].startTick + ppq / 4, tick);
					}
				}
				java.util.Arrays.fill(active, null);
				java.util.Arrays.fill(sustain, false);
				java.util.Arrays.fill(sustained, null);
			}
		}
		events.clear();

		if (rawNotes.isEmpty()) return null;

		// Sort tempo map and precompute cumulative ms at each tempo change
		Collections.sort(tempos, new Comparator<TempoPoint>() {
			@Override
			public int compare(TempoPoint a, TempoPoint b) {
				int c = Long.compare(a.tick, b.tick);
				return c != 0 ? c : Integer.compare(a.seq, b.seq);
			}
		});
		// Collapse same-tick tempo events (last wins)
		List<TempoPoint> cleanTempos = new ArrayList<>(tempos.size());
		for (TempoPoint tp : tempos) {
			if (!cleanTempos.isEmpty() && cleanTempos.get(cleanTempos.size() - 1).tick == tp.tick) {
				cleanTempos.set(cleanTempos.size() - 1, tp);
			} else {
				cleanTempos.add(tp);
			}
		}
		int tc = cleanTempos.size();
		long[] tempoTicks = new long[tc];
		double[] tempoMs = new double[tc];
		int[] tempoUs = new int[tc];
		for (int i = 0; i < tc; i++) {
			TempoPoint tp = cleanTempos.get(i);
			tempoTicks[i] = tp.tick;
			tempoUs[i] = tp.usPerQuarter;
			if (i == 0) {
				tempoMs[0] = 0.0;
			} else {
				double dt = (double) (tp.tick - tempoTicks[i - 1]);
				tempoMs[i] = tempoMs[i - 1] + (dt * tempoUs[i - 1]) / (ppq * 1000.0);
			}
		}

		Collections.sort(rawNotes, new Comparator<RawNote>() {
			@Override
			public int compare(RawNote a, RawNote b) {
				return Long.compare(a.startTick, b.startTick);
			}
		});

		if (programs != null) {
			for (MidiPartScore.Program change : programs.changes)
				change.ms = isSmpte ? (int)(change.tick * 1000.0 / smpteTicksPerSec)
						: tickToMs(change.tick, tempoTicks, tempoMs, tempoUs, ppq);
		}

		int n = rawNotes.size();
		int[] sMs = new int[n];
		int[] eMs = new int[n];
		byte[] notes = new byte[n];
		byte[] chs = new byte[n];
		byte[] vels = new byte[n];
		int maxDur = 0;
		int durMs = 0;
		for (int i = 0; i < n; i++) {
			RawNote rn = rawNotes.get(i);
			int sm = isSmpte ? (int) (rn.startTick * 1000.0 / smpteTicksPerSec)
					: tickToMs(rn.startTick, tempoTicks, tempoMs, tempoUs, ppq);
			int em = isSmpte ? (int) (rn.endTick * 1000.0 / smpteTicksPerSec)
					: tickToMs(rn.endTick, tempoTicks, tempoMs, tempoUs, ppq);
			int minimum = programs == null ? 35 : 1;
			sm = Math.min(sm, Integer.MAX_VALUE - minimum);
			em = Math.max(em, sm + minimum);
			sMs[i] = sm;
			eMs[i] = em;
			notes[i] = rn.note;
			chs[i] = rn.channel;
			vels[i] = rn.velocity;
			int d = em - sm;
			if (d > maxDur) maxDur = d;
			if (em > durMs) durMs = em;
		}
		// Build musical beat/bar grid from FF 58 time signatures + FF 51 tempo map
		Collections.sort(timeSigs, new Comparator<TimeSigPoint>() {
			@Override
			public int compare(TimeSigPoint a, TimeSigPoint b) {
				int c = Long.compare(a.tick, b.tick);
				return c != 0 ? c : Integer.compare(a.seq, b.seq);
			}
		});
		List<TimeSigPoint> cleanTs = new ArrayList<>(timeSigs.size());
		for (TimeSigPoint ts : timeSigs) {
			if (!cleanTs.isEmpty() && cleanTs.get(cleanTs.size() - 1).tick == ts.tick) {
				cleanTs.set(cleanTs.size() - 1, ts);
			} else {
				cleanTs.add(ts);
			}
		}
		final int MAX_BEATS = 20_000;
		int[] beatBuf = new int[256];
		boolean[] barBuf = new boolean[256];
		int[] numBuf = new int[256];
		int beatCount = 0;
		int barNo = 0;
		if (!isSmpte && maxTick > 0) {
			for (int ti = 0; ti < cleanTs.size() && beatCount < MAX_BEATS; ti++) {
				TimeSigPoint cur = cleanTs.get(ti);
				long segEnd = (ti + 1 < cleanTs.size()) ? Math.min(maxTick, cleanTs.get(ti + 1).tick) : maxTick;
				long beatTicks = Math.max(1L, Math.round((ppq * 4.0) / (1 << cur.denPow)));
				int beatInBar = 0;
				for (long bt = cur.tick; bt <= segEnd && beatCount < MAX_BEATS; bt += beatTicks) {
					if (ti + 1 < cleanTs.size() && bt == segEnd) break;
					if (beatCount == beatBuf.length) {
						beatBuf = Arrays.copyOf(beatBuf, beatBuf.length * 2);
						barBuf = Arrays.copyOf(barBuf, barBuf.length * 2);
						numBuf = Arrays.copyOf(numBuf, numBuf.length * 2);
					}
					beatBuf[beatCount] = tickToMs(bt, tempoTicks, tempoMs, tempoUs, ppq);
					boolean bar = (beatInBar == 0);
					if (bar) barNo++;
					barBuf[beatCount] = bar;
					numBuf[beatCount] = bar ? barNo : 0;
					beatCount++;
					beatInBar = (beatInBar + 1) % cur.num;
				}
			}
		}
		int[] beatMsArr = Arrays.copyOf(beatBuf, beatCount);
		boolean[] isBarArr = Arrays.copyOf(barBuf, beatCount);
		int[] barNumArr = Arrays.copyOf(numBuf, beatCount);
		return new MidiNoteTimeline(sMs, eMs, notes, chs, vels, durMs, sMs[0], maxDur, beatMsArr, isBarArr, barNumArr);
	}

	private static int tickToMs(long tick, long[] tempoTicks, double[] tempoMs, int[] tempoUs, int ppq) {
		int idx = Arrays.binarySearch(tempoTicks, tick);
		if (idx < 0) idx = Math.max(0, -idx - 2);
		double dt = (double) (tick - tempoTicks[idx]);
		double ms = tempoMs[idx] + (dt * tempoUs[idx]) / (ppq * 1000.0);
		return (int) Math.max(0L, Math.min(Integer.MAX_VALUE, Math.round(ms)));
	}

	private static int findMThd(byte[] data) {
		if (data[0] == 'M' && data[1] == 'T' && data[2] == 'h' && data[3] == 'd') return 0;
		// RIFF RMID wrapper (.rmi): scan first 256 bytes for MThd
		int limit = Math.min(data.length - 14, 256);
		for (int i = 1; i <= limit; i++) {
			if (data[i] == 'M' && data[i + 1] == 'T' && data[i + 2] == 'h' && data[i + 3] == 'd') {
				return i;
			}
		}
		return -1;
	}

	private static int readU16(byte[] b, int o) {
		return ((b[o] & 0xFF) << 8) | (b[o + 1] & 0xFF);
	}

	private static int readU32(byte[] b, int o) {
		return ((b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16)
				| ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
	}
}
