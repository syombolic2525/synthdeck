package com.xperia64.timidityae.util;

import android.content.Context;
import android.net.Uri;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class WavDestinationTest {
    @Test public void onlyAnEmptyReadableDocumentCanBeDiscarded() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File placeholder = File.createTempFile("wav-probe", ".wav", context.getCacheDir());
        Uri uri = Uri.fromFile(placeholder);
        try {
            assertFalse(WavSaver.hasDocumentContent(context, uri));
            try (FileOutputStream stream = new FileOutputStream(placeholder)) {
                stream.write(0);
            }
            assertTrue(WavSaver.hasDocumentContent(context, uri));
        } finally {
            assertTrue(placeholder.delete());
        }
        // Simulate a provider that can no longer serve reads after the initial probe.
        assertTrue(WavSaver.hasDocumentContent(context, uri));
    }
}
