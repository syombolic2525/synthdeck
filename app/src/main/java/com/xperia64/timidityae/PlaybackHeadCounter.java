package com.xperia64.timidityae;

/** Extends AudioTrack's unsigned 32-bit frame counter across natural rollovers. */
final class PlaybackHeadCounter {
	private long previous, wraps;
	synchronized long update(int raw) {
		long head = Integer.toUnsignedLong(raw);
		if (wraps > 0 && head - previous >= 0xFFFF0000L) return last();
		if (previous - head >= 0x80000000L) wraps += 1L << 32;
		else if (head < previous) {
			if (wraps > 0 && previous - head <= 65536L) return last();
			wraps = 0; // Device reset or an asynchronous flush.
		}
		previous = head;
		return last();
	}
	synchronized long last() { return wraps + previous; }
	synchronized void reset() { previous = wraps = 0; }
}
