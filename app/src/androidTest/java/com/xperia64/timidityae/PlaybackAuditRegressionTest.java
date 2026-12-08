package com.xperia64.timidityae;

import static org.junit.Assert.*;
import android.content.Context;
import android.content.res.XmlResourceParser;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import androidx.test.platform.app.InstrumentationRegistry;
import com.xperia64.timidityae.util.TextDecoder;
import java.util.HashSet;
import org.junit.Test;
import org.xmlpull.v1.XmlPullParser;

public class PlaybackAuditRegressionTest {
    @Test public void modernSettingsAndBrowserActionsRemainVisible() throws Exception {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        HashSet<String> keys = new HashSet<>();
        try (XmlResourceParser parser = app.getResources().getXml(R.xml.settings_disp)) {
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.getEventType() == XmlPullParser.START_TAG) {
                    keys.add(parser.getAttributeValue("http://schemas.android.com/apk/res/android", "key"));
                }
            }
        }
        assertTrue(keys.contains("btLatencyMs"));
        assertTrue(keys.contains("btLatencyForce"));
        assertTrue(keys.contains("listFontSizeSp"));
        assertTrue(keys.contains("fftColorScheme"));
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context themed = new ContextThemeWrapper(app, R.style.Theme_TimidityAE);
            View browser = LayoutInflater.from(themed).inflate(R.layout.filebrowser, null);
            assertNotNull(browser.findViewById(R.id.path));
            View row = LayoutInflater.from(themed).inflate(R.layout.music_notification, null);
            for (int id : new int[] {R.id.notPrev, R.id.notPause, R.id.notStop, R.id.notNext}) {
                assertNotNull(row.findViewById(id).getContentDescription());
            }
        });
    }

    private static void select(String name) {
        for (int i = 0; i < TextDecoder.MODES.length && !name.equals(TextDecoder.getOverrideMode()); ++i)
            TextDecoder.cycleOverrideMode();
        assertEquals(name, TextDecoder.getOverrideMode());
    }

    @Test public void encodingSwitchRedecodesAlreadyReceivedLyrics() {
        String original = TextDecoder.getOverrideMode();
        try {
            select("Shift_JIS");
            byte[] lyric = {(byte)'L', 0, (byte)0x82, (byte)0xa0, 0};
            JNIHandler.updateLyrics(lyric);
            assertTrue(JNIHandler.currentLyric.endsWith("あ"));
            select("UTF-8");
            JNIHandler.redecodeLyrics();
            assertFalse(JNIHandler.currentLyric.endsWith("あ"));
            select("Shift_JIS");
            JNIHandler.redecodeLyrics();
            assertTrue(JNIHandler.currentLyric.endsWith("あ"));
        } finally {
            select(original);
            JNIHandler.redecodeLyrics();
        }
    }
}
