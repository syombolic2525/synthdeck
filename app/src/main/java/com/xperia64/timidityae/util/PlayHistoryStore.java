package com.xperia64.timidityae.util;

import android.content.Context;
import android.content.SharedPreferences;

import com.xperia64.timidityae.gui.PlaylistAdapter;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Persists recently played song paths (newest first, deduplicated, up to 100 entries). */
public final class PlayHistoryStore {
    private static final String PREFS_FILE = "synthdeck_play_history";
    private static final String PREF_KEY = "playHistoryPaths";
    private static final String PREF_MIGRATED = "migratedFromDefault";
    private static final int MAX_ENTRIES = 100;

    private PlayHistoryStore() {}

    private static SharedPreferences historyPrefs(Context ctx) {
        Context app = ctx.getApplicationContext();
        SharedPreferences dedicated = (app != null ? app : ctx)
                .getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE);
        if (!dedicated.getBoolean(PREF_MIGRATED, false)) {
            SharedPreferences legacy = SettingsStorage.prefs(ctx);
            String legacyRaw = legacy.getString(PREF_KEY, "");
            SharedPreferences.Editor ed = dedicated.edit().putBoolean(PREF_MIGRATED, true);
            if (legacyRaw != null && !legacyRaw.isEmpty() && !dedicated.contains(PREF_KEY)) {
                ed.putString(PREF_KEY, legacyRaw);
            }
            if (ed.commit() && legacy.contains(PREF_KEY)) {
                legacy.edit().remove(PREF_KEY).apply();
            }
        }
        return dedicated;
    }

    private static String dedupKey(Context ctx, String path) {
        String key = PlaylistAdapter.playbackPathKey(ctx, path);
        return key != null ? key : path;
    }

    public static synchronized void record(Context ctx, String path) {
        if (ctx == null || path == null) return;
        path = path.trim();
        if (path.isEmpty() || path.indexOf('\n') >= 0 || path.indexOf('\r') >= 0) return;
        if (!Globals.isStoredPlaylistEntry(path)) return;
        ArrayList<String> items = list(ctx);
        if (!items.isEmpty() && path.equals(items.get(0))) return;
        String targetKey = dedupKey(ctx, path);
        for (int i = items.size() - 1; i >= 0; i--) {
            if (targetKey.equals(dedupKey(ctx, items.get(i)))) {
                items.remove(i);
            }
        }
        items.add(0, path);
        while (items.size() > MAX_ENTRIES) {
            items.remove(items.size() - 1);
        }
        save(ctx, items);
    }

    public static synchronized ArrayList<String> list(Context ctx) {
        ArrayList<String> out = new ArrayList<>();
        if (ctx == null) return out;
        String raw = historyPrefs(ctx).getString(PREF_KEY, "");
        if (raw == null || raw.isEmpty()) return out;
        Set<String> seenKeys = new HashSet<>();
        String[] lines = raw.split("\n");
        for (String line : lines) {
            if (line != null && !line.isEmpty() && Globals.isStoredPlaylistEntry(line)
                    && seenKeys.add(dedupKey(ctx, line))) {
                out.add(line);
                if (out.size() >= MAX_ENTRIES) break;
            }
        }
        return out;
    }

    public static synchronized void remove(Context ctx, String path) {
        if (ctx == null || path == null) return;
        path = path.trim();
        if (path.isEmpty()) return;
        String targetKey = dedupKey(ctx, path);
        ArrayList<String> items = list(ctx);
        boolean changed = false;
        for (int i = items.size() - 1; i >= 0; i--) {
            if (targetKey.equals(dedupKey(ctx, items.get(i)))) {
                items.remove(i);
                changed = true;
            }
        }
        if (changed) {
            save(ctx, items);
        }
    }

    public static synchronized void clear(Context ctx) {
        if (ctx == null) return;
        historyPrefs(ctx).edit().remove(PREF_KEY).apply();
    }

    private static void save(Context ctx, List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(items.get(i));
        }
        historyPrefs(ctx).edit().putString(PREF_KEY, sb.toString()).apply();
    }
}
