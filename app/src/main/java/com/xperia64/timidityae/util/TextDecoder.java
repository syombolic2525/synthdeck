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

	private static final Charset UTF8 = Charset.forName("UTF-8");
	private static final Charset CP932 = Charset.forName("Windows-31J");
	private static final Charset EUC_JP = Charset.forName("EUC-JP");
	private static final Charset LATIN1 = Charset.forName("ISO-8859-1");

	private static Charset resolveOverrideCharset(String mode) {
		if ("Shift_JIS".equalsIgnoreCase(mode)) return CP932;
		return Charset.forName(mode);
	}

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
				Charset cs = resolveOverrideCharset(mode);
				lastEncoding = "Shift_JIS".equalsIgnoreCase(mode) ? "Shift_JIS" : cs.name();
				return new String(data, offset, length, cs);
			} catch (Exception ignored) {
			}
		}
		Detected detected = detectAndDecode(data, offset, length);
		lastEncoding = detected.charsetName;
		return detected.text;
	}

	/**
	 * Decodes bytes using automatic charset detection (UTF-8 -&gt; Shift_JIS -&gt;
	 * EUC-JP -&gt; ISO-8859-1), ignoring {@link #overrideMode} and leaving lyric
	 * encoding state untouched. Intended for {@code .cfg} / {@code .sf2} metadata.
	 */
	public static String decodeAuto(byte[] data, int offset, int length) {
		if (data == null || length <= 0) return "";
		if (offset < 0 || offset + length > data.length) return "";
		return detectAndDecode(data, offset, length).text;
	}

	/** Strips a leading UTF-8/UTF-16 BOM ({@code \uFEFF}) if present. */
	public static String stripBom(String text) {
		if (text != null && !text.isEmpty() && text.charAt(0) == '\uFEFF') {
			return text.substring(1);
		}
		return text;
	}

	private static final class Detected {
		final String text;
		final String charsetName;

		Detected(String text, String charsetName) {
			this.text = text;
			this.charsetName = charsetName;
		}
	}

	private static String tryDecodeStrict(Charset cs, byte[] data, int offset, int length) {
		CharsetDecoder dec = cs.newDecoder()
				.onMalformedInput(CodingErrorAction.REPORT)
				.onUnmappableCharacter(CodingErrorAction.REPORT);
		try {
			return dec.decode(ByteBuffer.wrap(data, offset, length)).toString();
		} catch (CharacterCodingException ignored) {
			return null;
		}
	}

	private static int scoreJapaneseText(String s) {
		int score = 0;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c >= '\u3040' && c <= '\u30FF') {
				score += 4; // Hiragana / full-width Katakana
			} else if (c >= '\u4E00' && c <= '\u9FFF') {
				score += 3; // Common CJK Unified Ideographs
			} else if (c >= '\uFF01' && c <= '\uFF60') {
				score += 2; // Full-width ASCII / punctuation
			} else if (c >= '\uFF61' && c <= '\uFF9F') {
				score -= 1; // Half-width katakana (frequent false positive in EUC-JP)
			} else if (c < 0x20 && c != '\n' && c != '\r' && c != '\t') {
				score -= 5;
			} else if (c >= 0x80 && c <= 0xFF) {
				score -= 3;
			}
		}
		return score;
	}

	private static Detected detectAndDecode(byte[] data, int offset, int length) {
		String utf8 = tryDecodeStrict(UTF8, data, offset, length);
		if (utf8 != null) {
			return new Detected(utf8, UTF8.name());
		}
		String cp932 = tryDecodeStrict(CP932, data, offset, length);
		String eucJp = tryDecodeStrict(EUC_JP, data, offset, length);
		if (cp932 != null && eucJp != null) {
			if (scoreJapaneseText(eucJp) > scoreJapaneseText(cp932)) {
				return new Detected(eucJp, EUC_JP.name());
			}
			return new Detected(cp932, "Shift_JIS");
		}
		if (cp932 != null) return new Detected(cp932, "Shift_JIS");
		if (eucJp != null) return new Detected(eucJp, EUC_JP.name());
		return new Detected(new String(data, offset, length, LATIN1), LATIN1.name());
	}
}
