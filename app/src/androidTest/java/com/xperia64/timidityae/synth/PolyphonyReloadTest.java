package com.xperia64.timidityae.synth;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.preference.PreferenceManager;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.SettingsStorage;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class PolyphonyReloadTest {
    @Test public void timidityReloadReplacesThePreviousLimitAndRestoresCfgOnAuto() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File cfg = File.createTempFile("voices", ".cfg", ctx.getCacheDir());
        try (FileOutputStream out = new FileOutputStream(cfg)) {
            out.write("#extension opt --polyphony=96\nbank 0\n".getBytes(StandardCharsets.UTF_8));
        }
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(ctx);
        String previous = prefs.getString(EngineManager.PREF_KEY, null);
        int original = SettingsStorage.polyphony;
        assertTrue(JNIHandler.state == JNIHandler.PlaybackState.STATE_UNINIT
                || JNIHandler.state == JNIHandler.PlaybackState.STATE_IDLE);
        try {
            prefs.edit().putString(EngineManager.PREF_KEY, EngineManager.ID_TIMIDITY).apply();
            for (int limit : new int[]{32, 512, 128, 0}) {
                synchronized (JNIHandler.getInitLock()) {
                    if (JNIHandler.state != JNIHandler.PlaybackState.STATE_UNINIT) JNIHandler.unloadLib();
                    JNIHandler.state = JNIHandler.PlaybackState.STATE_UNINIT;
                    JNIHandler.loadLib(Globals.getLibDir(ctx) + "libtimidityplusplus.so");
                    SettingsStorage.polyphony = limit;
                    assertEquals(0, JNIHandler.init(cfg.getParent() + "/", cfg.getName(),
                            2, 0, 4096, 48000, true, true, true, -1, 100));
                    assertEquals(limit == 0 ? 96 : limit, JNIHandler.maxvoice);
                }
            }
        } finally {
            SettingsStorage.polyphony = original;
            prefs.edit().putString(EngineManager.PREF_KEY, previous).apply();
            JNIHandler.unloadLib();
            JNIHandler.state = JNIHandler.PlaybackState.STATE_UNINIT;
            cfg.delete();
        }
    }

    @Test public void fluidSynthReturnsItsEffectiveLimit() {
        assertTrue(FluidSynthJNI.isLoaded());
        long handle = FluidSynthJNI.nativeCreate(48000, 500, 0);
        assertNotEquals(0L, handle);
        try {
            assertEquals(16, FluidSynthJNI.nativeConfigureDsp(handle, 1, 0, 0, 0, 0));
            assertEquals(512, FluidSynthJNI.nativeConfigureDsp(handle, 512, 0, 0, 0, 0));
        } finally {
            FluidSynthJNI.nativeDelete(handle);
        }
    }
}
