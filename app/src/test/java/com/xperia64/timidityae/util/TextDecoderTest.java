package com.xperia64.timidityae.util;

import org.junit.Test;

import java.nio.charset.Charset;

import static org.junit.Assert.assertEquals;

public class TextDecoderTest {

	@Test
	public void decodesCp932Extensions() {
		String sample = "①﨑㈱―";
		byte[] bytes = sample.getBytes(Charset.forName("Windows-31J"));
		assertEquals(sample, TextDecoder.decodeAuto(bytes, 0, bytes.length));
	}

	@Test
	public void prefersEucJpOverShiftJisHalfWidthKana() {
		String sample = "あいうえお歌詞テスト";
		byte[] euc = sample.getBytes(Charset.forName("EUC-JP"));
		assertEquals(sample, TextDecoder.decodeAuto(euc, 0, euc.length));
	}

	@Test
	public void decodeAutoDoesNotClobberLastEncoding() {
		byte[] sjis = "ピアノ".getBytes(Charset.forName("Windows-31J"));
		TextDecoder.decode(sjis, 0, sjis.length);
		String before = TextDecoder.getLastEncoding();
		byte[] ascii = "Engine log".getBytes(Charset.forName("UTF-8"));
		TextDecoder.decodeAuto(ascii, 0, ascii.length);
		assertEquals(before, TextDecoder.getLastEncoding());
	}

	@Test
	public void guardsAgainstOffsetLengthOverflow() {
		byte[] data = new byte[]{65, 66};
		assertEquals("", TextDecoder.decode(data, Integer.MAX_VALUE, 10));
		assertEquals("", TextDecoder.decodeAuto(data, Integer.MAX_VALUE, 10));
	}
}
