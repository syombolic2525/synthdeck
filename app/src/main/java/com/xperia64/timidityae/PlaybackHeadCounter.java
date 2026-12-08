package com.xperia64.timidityae;

/** Extends AudioTrack's unsigned 32-bit frame counter across natural rollovers. */
final class PlaybackHeadCounter {
	private long previous, wraps;
	long update(int raw) {
		long head = Integer.toUnsignedLong(raw);
		if (previous - head > 0x80000000L) wraps += 1L << 32;
		else if (head < previous) wraps = 0; // Device reset or an asynchronous flush.
		previous = head;
		return last();
	}
	long last() { return wraps + previous; }
	void reset() { previous = wraps = 0; }
}
