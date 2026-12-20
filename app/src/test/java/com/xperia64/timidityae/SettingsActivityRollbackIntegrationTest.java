package com.xperia64.timidityae;

import android.annotation.SuppressLint;
import android.content.SharedPreferences;

import androidx.arch.core.executor.ArchTaskExecutor;
import androidx.arch.core.executor.TaskExecutor;

import com.xperia64.timidityae.gui.dialogs.QuickSoundfontPickerDialog;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.ObjectSerializer;
import com.xperia64.timidityae.util.SettingsStorage;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Production-path integration tests for SettingsActivity state save/restore/forward/flush
 * chained directly into MusicService.reloadCoord and MusicService.finishEngineReload().
 *
 * Never injects rollback target A directly from the test; A flows from persisted SharedPreferences
 * through SettingsActivity -> Bundle/Intent StateStore -> MusicService -> SharedPreferences rollback.
 */
public class SettingsActivityRollbackIntegrationTest {

    private InMemorySharedPreferences prefs;
    private String rawA;
    private String rawB;
    private String rawC;

    @SuppressLint("RestrictedApi")
    @Before
    public void setUp() throws IOException {
        ArchTaskExecutor.getInstance().setDelegate(new TaskExecutor() {
            @Override
            public void executeOnDiskIO(Runnable runnable) {
                runnable.run();
            }

            @Override
            public void postToMainThread(Runnable runnable) {
                runnable.run();
            }

            @Override
            public boolean isMainThread() {
                return true;
            }
        });
        prefs = new InMemorySharedPreferences();
        rawA = ObjectSerializer.serialize(new ArrayList<>(Arrays.asList("/sf/A.sf2", "#/sf/B.sf2")));
        rawB = ObjectSerializer.serialize(new ArrayList<>(Arrays.asList("#/sf/A.sf2", "/sf/B.sf2")));
        rawC = ObjectSerializer.serialize(new ArrayList<>(Arrays.asList("#/sf/A.sf2", "#/sf/B.sf2", "/sf/C.sf2")));
        prefs.edit()
                .putString(Constants.sett_soundfonts, rawA)
                .putBoolean(Constants.sett_man_config, false)
                .putBoolean(Constants.sett_native_midi, false)
                .apply();
        SettingsStorage.manualConfig = false;
        SettingsStorage.onlyNative = false;
        SettingsStorage.nativeMidi = false;
    }

    @SuppressLint("RestrictedApi")
    @After
    public void tearDown() {
        ArchTaskExecutor.getInstance().setDelegate(null);
    }

    @Test
    public void soundfontOnlyChange_rotationAndSubScreenForward_bFails_rollsBackPersistedPrefsAndReinitializesA() throws Exception {
        // 1. Open SettingsActivity with A persisted in prefs
        SettingsActivity act1 = new SettingsActivity();
        act1.restoreFromLaunchIntent(new MapStateStore(),
                prefs.getString(Constants.sett_soundfonts, ""),
                prefs.getBoolean(Constants.sett_man_config, false));

        // 2. User switches SoundFont list from A to B (soundfont-only change: needRestart=true, needUpdateSf=false)
        assertTrue(act1.applySoundfontListChange(new ArrayList<>(Arrays.asList("#/sf/A.sf2", "/sf/B.sf2")), prefs));
        assertEquals(rawB, prefs.getString(Constants.sett_soundfonts, ""));

        // 3. Screen rotation: onSaveInstanceState -> recreated SettingsActivity.onCreate(savedInstanceState)
        MapStateStore savedBundle = new MapStateStore();
        act1.saveToInstanceState(savedBundle);

        SettingsActivity act2 = new SettingsActivity();
        act2.restoreFromSavedState(savedBundle,
                prefs.getString(Constants.sett_soundfonts, ""),
                prefs.getBoolean(Constants.sett_man_config, false));

        // 4. DisplayPrefsFragment sub-screen restart handoff: forwardPendingSettings -> new SettingsActivity
        MapStateStore forwardedIntent = new MapStateStore();
        act2.writeForwardedExtras(forwardedIntent);

        SettingsActivity act3 = new SettingsActivity();
        act3.restoreFromLaunchIntent(forwardedIntent,
                prefs.getString(Constants.sett_soundfonts, ""),
                prefs.getBoolean(Constants.sett_man_config, false));

        // 5. User leaves SettingsActivity -> flushPendingChanges builds reload intent extras
        SettingsActivity.FlushPlan plan = act3.consumePendingChangesForFlush(prefs);
        assertTrue("Soundfont-only change after rotation+forward must trigger engine restart", plan.doRestart);
        assertTrue("Rollback extras must be attached from original A", plan.attachRollback);
        MapStateStore reloadIntentExtras = new MapStateStore();
        SettingsActivity.populateReloadIntentExtras(reloadIntentExtras, plan);

        // 6. Deliver reload intent extras into MusicService (never injecting A from test)
        MusicService service = new MusicService();
        RecordingReloadHost host = new RecordingReloadHost(prefs);
        service.reloadHost = host;

        assertFalse(service.reloadCoord.onReloadRequest(
                reloadIntentExtras.contains(Constants.msrv_prev_soundfonts),
                reloadIntentExtras.getString(Constants.msrv_prev_soundfonts, null),
                reloadIntentExtras.getBoolean(Constants.msrv_prev_manual_cfg, false),
                "B.sf2"));
        service.reloadCoord.beginReload(true, 12000L, false);
        host.simulateEngineInitAttempt(); // Reads B from prefs

        assertEquals(rawB, host.lastInitializedSoundfonts);

        // 7. B fails (-1) -> MusicService.finishEngineReload rolls back prefs to A and triggers rollback reload
        service.finishEngineReload(-1);
        assertEquals("Persisted sett_soundfonts must roll back to A", rawA, prefs.getString(Constants.sett_soundfonts, ""));
        assertFalse("Persisted sett_man_config must roll back to false", prefs.getBoolean(Constants.sett_man_config, true));
        assertFalse("SettingsStorage.manualConfig must match rolled-back A", SettingsStorage.manualConfig);
        assertEquals("Rollback reload must be started automatically", 1, host.reloadStartCount.get());
        assertTrue(service.reloadCoord.reloadRunning);

        // 8. Rollback reload reads A from prefs and succeeds (0)
        host.simulateEngineInitAttempt();
        assertEquals("Last initialized soundfont must be rolled-back A", rawA, host.lastInitializedSoundfonts);
        service.finishEngineReload(0);

        assertEquals(1, host.soundfontChangedBroadcasts.get());
        assertEquals(1, host.playAfterReloadCount.get());
        assertFalse(service.reloadCoord.reloadRunning);
        assertFalse(SettingsStorage.onlyNative);

        // Verify QuickSoundfontPicker single-active list matches rolled-back A
        @SuppressWarnings("unchecked")
        List<String> restoredList = (List<String>) ObjectSerializer.deserialize(prefs.getString(Constants.sett_soundfonts, ""));
        assertEquals(Arrays.asList("/sf/A.sf2", "#/sf/B.sf2"),
                QuickSoundfontPickerDialog.buildSingleActiveList(restoredList, "/sf/A.sf2"));
    }

    @Test
    public void soundfontChange_delayedStopMinus99_rollsBackPrefsAndEmitsSoundfontChangedWithoutLoop() {
        SettingsActivity act = new SettingsActivity();
        act.restoreFromLaunchIntent(new MapStateStore(),
                prefs.getString(Constants.sett_soundfonts, ""),
                prefs.getBoolean(Constants.sett_man_config, false));
        act.applySoundfontListChange(new ArrayList<>(Arrays.asList("#/sf/A.sf2", "/sf/B.sf2")), prefs);

        MapStateStore saved = new MapStateStore();
        act.saveToInstanceState(saved);
        SettingsActivity recreated = new SettingsActivity();
        recreated.restoreFromSavedState(saved,
                prefs.getString(Constants.sett_soundfonts, ""),
                prefs.getBoolean(Constants.sett_man_config, false));

        SettingsActivity.FlushPlan plan = recreated.consumePendingChangesForFlush(prefs);
        MapStateStore reloadExtras = new MapStateStore();
        SettingsActivity.populateReloadIntentExtras(reloadExtras, plan);

        MusicService service = new MusicService();
        RecordingReloadHost host = new RecordingReloadHost(prefs);
        service.reloadHost = host;
        service.reloadCoord.onReloadRequest(
                reloadExtras.contains(Constants.msrv_prev_soundfonts),
                reloadExtras.getString(Constants.msrv_prev_soundfonts, null),
                reloadExtras.getBoolean(Constants.msrv_prev_manual_cfg, false),
                "B.sf2");
        service.reloadCoord.beginReload(true, 9000L, false);

        // Worker did not stop in time -> status == -99
        service.finishEngineReload(-99);

        assertEquals("Prefs must be rolled back to A on -99", rawA, prefs.getString(Constants.sett_soundfonts, ""));
        assertFalse(prefs.getBoolean(Constants.sett_man_config, true));
        assertFalse(SettingsStorage.manualConfig);
        assertEquals("Must broadcast ta_cmd_soundfont_changed so quick-switcher updates to A",
                1, host.soundfontChangedBroadcasts.get());
        assertEquals("Must NOT start a retry reload loop on -99", 0, host.reloadStartCount.get());
        assertEquals(0, host.playAfterReloadCount.get());
        assertFalse(service.reloadCoord.reloadRunning);
    }

    @Test
    public void soundfontChange_bFailsAndRollbackAAlsoFails_fallsBackToNativeOnlyWithoutLoop() {
        SettingsActivity act = new SettingsActivity();
        act.restoreFromLaunchIntent(new MapStateStore(),
                prefs.getString(Constants.sett_soundfonts, ""),
                prefs.getBoolean(Constants.sett_man_config, false));
        act.applySoundfontListChange(new ArrayList<>(Arrays.asList("#/sf/A.sf2", "/sf/B.sf2")), prefs);
        SettingsActivity.FlushPlan plan = act.consumePendingChangesForFlush(prefs);
        MapStateStore reloadExtras = new MapStateStore();
        SettingsActivity.populateReloadIntentExtras(reloadExtras, plan);

        MusicService service = new MusicService();
        RecordingReloadHost host = new RecordingReloadHost(prefs);
        service.reloadHost = host;
        service.reloadCoord.onReloadRequest(
                reloadExtras.contains(Constants.msrv_prev_soundfonts),
                reloadExtras.getString(Constants.msrv_prev_soundfonts, null),
                reloadExtras.getBoolean(Constants.msrv_prev_manual_cfg, false),
                "B.sf2");
        service.reloadCoord.beginReload(true, 5000L, false);

        // B fails (-1) -> rolls back prefs to A and triggers 1 rollback reload
        service.finishEngineReload(-1);
        assertEquals(1, host.reloadStartCount.get());
        assertEquals(rawA, prefs.getString(Constants.sett_soundfonts, ""));

        // Rollback A also fails (-2) -> fallback to native MIDI only, no further retry
        service.finishEngineReload(-2);
        assertTrue(SettingsStorage.onlyNative);
        assertTrue(SettingsStorage.nativeMidi);
        assertEquals(1, host.reloadStartCount.get());
        assertEquals(1, host.abandonAudioFocusCount.get());
        assertEquals(1, host.refreshFileBrowserBroadcasts.get());
        assertEquals(0, host.playAfterReloadCount.get());
        assertFalse(service.reloadCoord.reloadRunning);
    }

    @Test
    public void selectCWhileBReloading_preservesRollbackTargetA_andIfCFailsRollsBackToA() {
        MusicService service = new MusicService();
        RecordingReloadHost host = new RecordingReloadHost(prefs);
        service.reloadHost = host;

        // First switch: A -> B via SettingsActivity
        SettingsActivity actB = new SettingsActivity();
        actB.restoreFromLaunchIntent(new MapStateStore(), rawA, false);
        actB.applySoundfontListChange(new ArrayList<>(Arrays.asList("#/sf/A.sf2", "/sf/B.sf2")), prefs);
        SettingsActivity.FlushPlan planB = actB.consumePendingChangesForFlush(prefs);
        MapStateStore extrasB = new MapStateStore();
        SettingsActivity.populateReloadIntentExtras(extrasB, planB);

        assertFalse(service.reloadCoord.onReloadRequest(
                extrasB.contains(Constants.msrv_prev_soundfonts),
                extrasB.getString(Constants.msrv_prev_soundfonts, null),
                extrasB.getBoolean(Constants.msrv_prev_manual_cfg, false),
                "B.sf2"));
        service.reloadCoord.beginReload(true, 4000L, false);

        // While B is reloading, user switches from B -> C
        prefs.edit().putString(Constants.sett_soundfonts, rawC).putBoolean(Constants.sett_man_config, false).apply();
        assertTrue("Second reload while B runs must coalesce via reloadAgain",
                service.reloadCoord.onReloadRequest(true, rawB, false, "C.sf2"));

        // B finishes -> RUN_AGAIN starts C
        service.finishEngineReload(0);
        assertEquals(1, host.reloadStartCount.get());
        assertTrue(service.reloadCoord.reloadRunning);
        host.simulateEngineInitAttempt();
        assertEquals(rawC, host.lastInitializedSoundfonts);

        // C fails (-1) -> must roll back to A (not B!)
        service.finishEngineReload(-1);
        assertEquals("Rollback target after C failure must remain original working A",
                rawA, prefs.getString(Constants.sett_soundfonts, ""));
        assertEquals(2, host.reloadStartCount.get());

        // Rollback reload of A succeeds
        host.simulateEngineInitAttempt();
        assertEquals(rawA, host.lastInitializedSoundfonts);
        service.finishEngineReload(0);
        assertEquals(1, host.soundfontChangedBroadcasts.get());
        assertEquals(1, host.playAfterReloadCount.get());
        assertFalse(service.reloadCoord.reloadRunning);
    }

    static final class RecordingReloadHost implements MusicService.ReloadHost {
        final SharedPreferences prefs;
        final AtomicInteger reloadStartCount = new AtomicInteger();
        final AtomicInteger playAfterReloadCount = new AtomicInteger();
        final AtomicInteger abandonAudioFocusCount = new AtomicInteger();
        final AtomicInteger soundfontChangedBroadcasts = new AtomicInteger();
        final AtomicInteger refreshFileBrowserBroadcasts = new AtomicInteger();
        String lastInitializedSoundfonts;
        String lastToastLabel;
        int lastFailedStatus;

        RecordingReloadHost(SharedPreferences prefs) {
            this.prefs = prefs;
        }

        void simulateEngineInitAttempt() {
            lastInitializedSoundfonts = prefs.getString(Constants.sett_soundfonts, null);
        }

        @Override public SharedPreferences prefs() { return prefs; }
        @Override public void startEngineReload() { reloadStartCount.incrementAndGet(); }
        @Override public void playAfterReloadSucceeded() { playAfterReloadCount.incrementAndGet(); }
        @Override public void abandonAudioFocus() { abandonAudioFocusCount.incrementAndGet(); }
        @Override public void sendSoundfontChangedBroadcast() { soundfontChangedBroadcasts.incrementAndGet(); }
        @Override public void sendRefreshFileBrowserBroadcast() { refreshFileBrowserBroadcasts.incrementAndGet(); }
        @Override public void showReloadAppliedToast(String label) { lastToastLabel = label; }
        @Override public void showReloadFailedToast(String label, int status) { lastToastLabel = label; lastFailedStatus = status; }
    }

    static final class MapStateStore implements SettingsActivity.StateStore {
        private final Map<String, Object> map = new HashMap<>();

        @Override public boolean contains(String key) { return map.containsKey(key); }
        @Override public String getString(String key, String def) {
            return map.containsKey(key) ? (String) map.get(key) : def;
        }
        @Override public boolean getBoolean(String key, boolean def) {
            Object v = map.get(key);
            return v instanceof Boolean ? (Boolean) v : def;
        }
        @SuppressWarnings("unchecked")
        @Override public ArrayList<String> getStringArrayList(String key) {
            Object v = map.get(key);
            return v instanceof ArrayList ? new ArrayList<>((ArrayList<String>) v) : null;
        }
        @Override public void putString(String key, String value) { map.put(key, value); }
        @Override public void putBoolean(String key, boolean value) { map.put(key, value); }
        @Override public void putStringArrayList(String key, ArrayList<String> value) {
            map.put(key, value != null ? new ArrayList<>(value) : null);
        }
    }

    static final class InMemorySharedPreferences implements SharedPreferences {
        private final Map<String, Object> data = new HashMap<>();

        @Override public Map<String, ?> getAll() { return new HashMap<>(data); }
        @Override public String getString(String key, String defValue) {
            Object v = data.get(key);
            return v instanceof String ? (String) v : defValue;
        }
        @SuppressWarnings("unchecked")
        @Override public Set<String> getStringSet(String key, Set<String> defValues) {
            Object v = data.get(key);
            return v instanceof Set ? new HashSet<>((Set<String>) v) : defValues;
        }
        @Override public int getInt(String key, int defValue) {
            Object v = data.get(key);
            return v instanceof Integer ? (Integer) v : defValue;
        }
        @Override public long getLong(String key, long defValue) {
            Object v = data.get(key);
            return v instanceof Long ? (Long) v : defValue;
        }
        @Override public float getFloat(String key, float defValue) {
            Object v = data.get(key);
            return v instanceof Float ? (Float) v : defValue;
        }
        @Override public boolean getBoolean(String key, boolean defValue) {
            Object v = data.get(key);
            return v instanceof Boolean ? (Boolean) v : defValue;
        }
        @Override public boolean contains(String key) { return data.containsKey(key); }
        @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {}
        @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {}

        @Override
        public Editor edit() {
            return new Editor() {
                private final Map<String, Object> pending = new HashMap<>();
                private final Set<String> removals = new HashSet<>();
                private boolean clearAll = false;

                @Override public Editor putString(String key, String value) { pending.put(key, value); return this; }
                @Override public Editor putStringSet(String key, Set<String> values) { pending.put(key, values); return this; }
                @Override public Editor putInt(String key, int value) { pending.put(key, value); return this; }
                @Override public Editor putLong(String key, long value) { pending.put(key, value); return this; }
                @Override public Editor putFloat(String key, float value) { pending.put(key, value); return this; }
                @Override public Editor putBoolean(String key, boolean value) { pending.put(key, value); return this; }
                @Override public Editor remove(String key) { removals.add(key); return this; }
                @Override public Editor clear() { clearAll = true; return this; }
                @Override public boolean commit() { apply(); return true; }
                @Override public void apply() {
                    if (clearAll) data.clear();
                    for (String k : removals) data.remove(k);
                    data.putAll(pending);
                }
            };
        }
    }
}
