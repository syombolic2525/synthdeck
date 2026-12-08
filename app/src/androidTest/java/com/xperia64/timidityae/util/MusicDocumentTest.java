package com.xperia64.timidityae.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class MusicDocumentTest {
    @Test public void queueEntriesKeepTheirSourceAfterEvictionAndNeverMixIdenticalNames() throws Exception {
        Context c = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File a = File.createTempFile("songA", ".mid", c.getCacheDir());
        File b = File.createTempFile("songB", ".mid", c.getCacheDir());
        Uri first = Uri.fromFile(a), second = Uri.fromFile(b);
        SharedPreferences prefs = MusicDocument.sources(c);
        SharedPreferences.Editor edit = prefs.edit();
        String pathA = MusicDocument.register(c, edit, first, "同名.MID");
        String pathB = MusicDocument.register(c, edit, second, "同名.MID");
        edit.apply();
        try {
            Files.write(a.toPath(), new byte[]{1});
            Files.write(b.toPath(), new byte[]{2});
            assertNotEquals(pathA, pathB);
            assertEquals("同名.MID", new File(pathA).getName());
            assertEquals(first, MusicDocument.source(c, pathA));
            MusicDocument.prepare(c, first, pathA);
            MusicDocument.prepare(c, second, pathB);
            assertArrayEquals(new byte[]{1}, Files.readAllBytes(new File(pathA).toPath()));
            assertTrue(new File(pathA).delete());
            Files.write(a.toPath(), new byte[]{3});
            MusicDocument.prepare(c, MusicDocument.source(c, pathA), pathA);
            assertArrayEquals(new byte[]{3}, Files.readAllBytes(new File(pathA).toPath()));
            assertArrayEquals(new byte[]{2}, Files.readAllBytes(new File(pathB).toPath()));
            assertTrue(a.delete());
            try {
                MusicDocument.prepare(c, first, pathA);
                fail("Missing source must fail without publishing a partial file");
            } catch (IOException expected) {
                assertArrayEquals(new byte[]{3}, Files.readAllBytes(new File(pathA).toPath()));
            }
        } finally {
            prefs.edit().remove(pathA).remove(pathB).apply();
            for (File f : new File[]{a, b, new File(pathA), new File(pathB)}) f.delete();
            new File(pathA).getParentFile().delete();
            new File(pathB).getParentFile().delete();
        }
    }
}
