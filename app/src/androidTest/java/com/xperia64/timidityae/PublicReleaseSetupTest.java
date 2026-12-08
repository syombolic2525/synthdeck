package com.xperia64.timidityae;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.ObjectSerializer;
import com.xperia64.timidityae.util.SettingsStorage;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class PublicReleaseSetupTest {
    @Test public void initializedFactoryAndUserCfgSurviveReopen() throws Exception {
        Context c = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File factory = Globals.getDefaultSoundfontFile(c);
        File cfg = new File(SettingsStorage.getDefaultDataRoot(c), "timidity/timidity.cfg");
        try (ActivityScenario<TimidityActivity> screen = ActivityScenario.launch(TimidityActivity.class)) {
            long deadline = SystemClock.elapsedRealtime() + 45000;
            while ((!cfg.isFile() || SettingsStorage.getSoundfontList(c).isEmpty())
                    && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100);
            assertEquals(5969788, factory.length());
            assertEquals(Collections.singletonList(factory.getPath()), SettingsStorage.getSoundfontList(c));
            assertTrue(read(cfg).contains("soundfont \"" + factory.getPath() + "\""));
            assertFalse((c.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0);
        }
        File external = new File(c.getExternalFilesDir(null), "外部音源テスト");
        assertTrue(external.isDirectory() || external.mkdirs());
        File custom = new File(external, "音量調整.cfg");
        Files.write(custom.toPath(), ("bank 0\n0 %font \"" + factory.getAbsolutePath() + "\" 0 0 amp=79\n")
                .getBytes(StandardCharsets.UTF_8));
        ArrayList<String> selected = new ArrayList<>(Collections.singletonList(custom.getAbsolutePath()));
        SharedPreferences prefs = SettingsStorage.prefs(c);
        String saved = prefs.getString(Constants.sett_soundfonts, null);
        try {
            assertTrue(prefs.edit().putString(Constants.sett_soundfonts, ObjectSerializer.serialize(selected)).commit());
            SettingsStorage.refreshCfg(c);
            try (ActivityScenario<TimidityActivity> ignored = ActivityScenario.launch(TimidityActivity.class)) {
                assertEquals(selected, SettingsStorage.getSoundfontList(c));
                String generated = read(cfg);
                assertTrue(generated, generated.contains("source "));
                assertFalse(generated, generated.contains("soundfont \"" + factory.getPath() + "\""));
                assertTrue(read(custom).contains("amp=79"));
            }
        } finally {
            prefs.edit().putString(Constants.sett_soundfonts, saved).commit();
            SettingsStorage.refreshCfg(c);
            custom.delete();
            external.delete();
        }
    }

    private static String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
