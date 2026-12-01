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
 * Decodes raw lyric/message bytes from the synth engine with automatic
 * UTF-8 / Shift_JIS / EUC-JP detection plus optional user override.
 */
public final class TextDecoder {

	public static final String[] MODES = new String[]{"AUTO", "Shift_JIS", "UTF-8", "EUC-JP"};

	private static final Charset[] CANDIDATES = new Charset[]{
			Charset.forName("UTF-8"),
			Charset.forName("Shift_JIS"),
			Charset.forName("EUC-JP"),
			Charset.forName("ISO-8859-1")
	};

	private TextDecoder() {
	}

	private static volatile String lastEncoding = "AUTO";
	private static volatile String overrideMode = "AUTO";

	public static String getLastEncoding() {
		return "AUTO".equals(overrideMode) ? lastEncoding : overrideMode;
	}

	public static String getOverrideMode() {
		return overrideMode;
	}

	public static String cycleOverrideMode() {
		int idx = 0;
		for (int i = 0; i < MODES.length; i++) {
			if (MODES[i].equals(overrideMode)) {
				idx = (i + 1) % MODES.length;
				break;
			}
		}
		overrideMode = MODES[idx];
		return overrideMode;
	}

	public static String decode(byte[] data, int offset, int length) {
		if (data == null || length <= 0) return "";
		if (offset < 0 || offset + length > data.length) return "";
		String mode = overrideMode;
		if (mode != null && !"AUTO".equals(mode)) {
			try {
				Charset cs = Charset.forName(mode);
				lastEncoding = cs.name();
				return new String(data, offset, length, cs);
			} catch (Exception ignored) {
			}
		}
		for (int i = 0; i < CANDIDATES.length; i++) {
			CharsetDecoder dec = CANDIDATES[i].newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT);
			try {
				String out = dec.decode(ByteBuffer.wrap(data, offset, length)).toString();
				lastEncoding = CANDIDATES[i].name();
				return out;
			} catch (CharacterCodingException ignored) {
			}
		}
		return new String(data, offset, length, Charset.forName("ISO-8859-1"));
	}
}
