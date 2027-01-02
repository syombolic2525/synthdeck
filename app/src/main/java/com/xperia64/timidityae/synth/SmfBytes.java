/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.synth;

/**
 * Shared big-endian SMF / RIFF-RMID byte-reading helpers.
 */
public final class SmfBytes {

	public static final int MAX_HEADER_SCAN = 4096;

	private SmfBytes() {
	}

	/** Reads a 1-to-4 byte SMF variable-length quantity, advancing {@code pos[0]}. Returns -1 on truncation or overflow. */
	public static int readVarLen(byte[] data, int[] pos, int end) {
		int value = 0;
		for (int i = 0; i < 4; i++) {
			if (pos[0] >= end) return -1;
			int b = data[pos[0]++] & 0xFF;
			value = (value << 7) | (b & 0x7F);
			if ((b & 0x80) == 0) return value;
		}
		return -1;
	}

	/** Finds the offset of the {@code MThd} header within the first {@link #MAX_HEADER_SCAN} bytes, or -1 if absent. */
	public static int findMThd(byte[] data, int length) {
		if (data == null || length < 4) return -1;
		int limit = Math.min(Math.min(length, data.length) - 4, MAX_HEADER_SCAN);
		for (int i = 0; i <= limit; i++) {
			if (isTag(data, i, 'M', 'T', 'h', 'd')) return i;
		}
		return -1;
	}

	/** Returns true if {@code data[pos..pos+3]} matches the four ASCII characters {@code abcd}. */
	public static boolean isTag(byte[] data, int pos, char a, char b, char c, char d) {
		return pos >= 0 && pos + 3 < data.length
				&& data[pos] == a && data[pos + 1] == b
				&& data[pos + 2] == c && data[pos + 3] == d;
	}

	/** Reads an unsigned 16-bit big-endian integer. */
	public static int readU16(byte[] data, int pos) {
		return ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
	}

	/** Reads an unsigned 32-bit big-endian integer as a non-negative {@code long}. */
	public static long readU32(byte[] data, int pos) {
		return ((long) (data[pos] & 0xFF) << 24) | ((data[pos + 1] & 0xFF) << 16)
				| ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
	}
}
