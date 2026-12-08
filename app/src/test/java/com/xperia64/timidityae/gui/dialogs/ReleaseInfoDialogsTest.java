package com.xperia64.timidityae.gui.dialogs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class ReleaseInfoDialogsTest {

	@Test
	public void safeHttpsUrlAcceptsOnlyTrimmedHttpsLinksWithoutWhitespace() {
		assertEquals("https://ko-fi.com/synthdeck",
				ReleaseInfoDialogs.safeHttpsUrl("  https://ko-fi.com/synthdeck  "));
		assertEquals("https://github.com/sponsors/synthdeck",
				ReleaseInfoDialogs.safeHttpsUrl("https://github.com/sponsors/synthdeck"));

		assertNull(ReleaseInfoDialogs.safeHttpsUrl(null));
		assertNull(ReleaseInfoDialogs.safeHttpsUrl(""));
		assertNull(ReleaseInfoDialogs.safeHttpsUrl("   "));
		assertNull(ReleaseInfoDialogs.safeHttpsUrl("https://"));
		assertNull(ReleaseInfoDialogs.safeHttpsUrl("http://ko-fi.com/synthdeck"));
		assertNull(ReleaseInfoDialogs.safeHttpsUrl("javascript:alert(1)"));
		assertNull(ReleaseInfoDialogs.safeHttpsUrl("https://ko-fi.com/bad url"));
	}
}
