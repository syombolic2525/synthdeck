/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;

/**
 * Decodes the raw bytes TiMidity hands us for lyrics and messages.
 *
 * <p>The 3.0.5 code did {@code (char) b[i]}, which sign-extends every byte
 * above 0x7F into the U+FF80..U+FFFF range. All Japanese karaoke lyrics
 * (Shift-JIS/CP932, EUC-JP, UTF-8) were therefore unreadable garbage
 * (audit G1). Karaoke MIDI files in the wild are overwhelmingly CP932, with
 * newer ones in UTF-8, so both are tried before falling back.</p>
 */
public final class TextDecoder {

	private static final Charset[] CANDIDATES = new Charset[]{
			Charset.forName("UTF-8"),
			Charset.forName("Shift_JIS"),
			Charset.forName("EUC-JP"),
			Charset.forName("ISO-8859-1")
	};

	private TextDecoder() {
	}

	/** Name of the charset that produced the most recent successful decode. */
	private static volatile String lastEncoding = "ASCII";

	public static String getLastEncoding() {
		return lastEncoding;
	}

	public static String decode(byte[] data, int offset, int length) {
		if (data == null || length <= 0) return "";
		if (offset < 0 || offset + length > data.length) return "";
		for (int i = 0; i < CANDIDATES.length; i++) {
			CharsetDecoder dec = CANDIDATES[i].newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT);
			try {
			String out = dec.decode(ByteBuffer.wrap(data, offset, length)).toString();
			lastEncoding = CANDIDATES[i].name();
			return out;
			} catch (CharacterCodingException ignored) {
				// Try the next candidate.
			}
		}
		return new String(data, offset, length, Charset.forName("ISO-8859-1"));
	}
}

