package com.xperia64.timidityae.util;

import org.junit.Test;

import java.lang.reflect.Method;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class Round2RegressionTest {

	private static String callQuoteCfgToken(String token) throws Exception {
		Method m = SoundfontVault.class.getDeclaredMethod("quoteCfgToken", String.class);
		m.setAccessible(true);
		return (String) m.invoke(null, token);
	}

	@Test
	public void quoteCfgToken_sanitizesConflictingQuotesAndNewlines() throws Exception {
		String bothQuotes = "a\"b'c.sf2";
		String quoted = callQuoteCfgToken(bothQuotes);
		assertTrue("Expected double-quoted token: " + quoted, quoted.startsWith("\"") && quoted.endsWith("\""));
		String inner = quoted.substring(1, quoted.length() - 1);
		assertFalse("Unescaped delimiter quote inside quoted token breaks TiMidity cfg: " + quoted, inner.contains("\""));

		String withNewline = "bad\nline.sf2";
		String quotedNl = callQuoteCfgToken(withNewline);
		assertFalse("Newline must not survive into cfg token", quotedNl.contains("\n") || quotedNl.contains("\r"));

		assertEquals("plain.sf2", callQuoteCfgToken("plain.sf2"));
		assertEquals("\"my font.sf2\"", callQuoteCfgToken("my font.sf2"));
		assertEquals("'has\"quote.sf2'", callQuoteCfgToken("has\"quote.sf2"));
	}
}
