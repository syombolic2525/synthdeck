package com.xperia64.timidityae.gui.dialogs;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;

import com.xperia64.timidityae.BuildConfig;
import com.xperia64.timidityae.R;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;

/** About / Credits / Support dialog and bundled license notice browser. */
public final class ReleaseInfoDialogs {
    private ReleaseInfoDialogs() {}

    private static boolean canShowDialog(Context context) {
        while (context instanceof android.content.ContextWrapper) {
            if (context instanceof android.app.Activity) {
                android.app.Activity a = (android.app.Activity) context;
                return !a.isFinishing() && !a.isDestroyed();
            }
            context = ((android.content.ContextWrapper) context).getBaseContext();
        }
        return false;
    }

    public static AlertDialog showAbout(Context context) {
        if (!canShowDialog(context)) return null;
        View root = LayoutInflater.from(context).inflate(R.layout.about_dialog, null);
        final String tipUrl = safeHttpsUrl(context.getString(R.string.about_tip_url));
        TextView tipBtn = root.findViewById(R.id.aboutTipButton);
        if (tipBtn != null) {
            if (tipUrl != null) {
                tipBtn.setVisibility(View.VISIBLE);
                tipBtn.setOnClickListener(v -> openExternalUrl(context, tipUrl));
            } else {
                tipBtn.setVisibility(View.GONE);
            }
        }

        final String homepageUrl = safeHttpsUrl(context.getString(R.string.about_homepage_url));
        TextView homepageBtn = root.findViewById(R.id.aboutHomepageButton);
        if (homepageBtn != null) {
            if (homepageUrl != null) {
                homepageBtn.setVisibility(View.VISIBLE);
                homepageBtn.setOnClickListener(v -> openExternalUrl(context, homepageUrl));
            } else {
                homepageBtn.setVisibility(View.GONE);
            }
        }

        View licensesBtn = root.findViewById(R.id.aboutLicensesButton);
        if (licensesBtn != null) {
            licensesBtn.setOnClickListener(v -> showNotices(context));
        }

        return new AlertDialog.Builder(context)
                .setTitle(context.getString(R.string.about_title_with_version, BuildConfig.VERSION_NAME))
                .setView(root)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    public static AlertDialog showNotices(Context context) {
        if (!canShowDialog(context)) return null;
        try {
            ArrayList<String> names = new ArrayList<>();
            collect(context, "licenses", names);
            if (names.isEmpty()) return null;
            Collections.sort(names);
            String[] labels = new String[names.size()];
            for (int i = 0; i < labels.length; i++) labels[i] = noticeLabel(names.get(i));
            return new AlertDialog.Builder(context)
                    .setTitle("SynthDeck " + BuildConfig.VERSION_NAME)
                    .setItems(labels, (d, index) -> showFile(context, names.get(index), labels[index]))
                    .setNegativeButton(android.R.string.ok, null).show();
        } catch (IOException ex) {
            Log.e("ReleaseInfo", "Cannot list packaged notices", ex); return null;
        }
    }

    static String noticeLabel(String assetPath) {
        if (assetPath == null) return "";
        return assetPath.startsWith("licenses/") ? assetPath.substring("licenses/".length()) : assetPath;
    }

    public static String safeHttpsUrl(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (!trimmed.startsWith("https://") || trimmed.length() <= "https://".length()) {
            return null;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            if (Character.isWhitespace(trimmed.charAt(i))) {
                return null;
            }
        }
        return trimmed;
    }

    private static void openExternalUrl(Context context, String url) {
        if (context == null) return;
        String safe = safeHttpsUrl(url);
        if (safe == null) return;
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(safe));
        intent.addCategory(Intent.CATEGORY_BROWSABLE);
        if (!(context instanceof android.app.Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        try {
            context.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException ignored) {
            // No browser available on device or launch blocked.
        }
    }

    private static void collect(Context c, String path, ArrayList<String> out) throws IOException {
        String[] children = c.getAssets().list(path);
        if (children == null || children.length == 0) {
            if (path.startsWith("licenses/")) {
                out.add(path);
            }
            return;
        }
        for (String child : children) collect(c, path + "/" + child, out);
    }

    private static AlertDialog showFile(Context c, String path, String label) {
        if (!canShowDialog(c)) return null;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open(path), StandardCharsets.UTF_8))) {
            StringBuilder text = new StringBuilder();
            for (String line; (line = r.readLine()) != null;) text.append(line).append('\n');
            return new AlertDialog.Builder(c).setTitle(label).setMessage(text)
                    .setPositiveButton(android.R.string.ok, null).show();
        } catch (IOException ex) {
            Log.e("ReleaseInfo", "Cannot read " + path, ex); return null;
        }
    }
}
