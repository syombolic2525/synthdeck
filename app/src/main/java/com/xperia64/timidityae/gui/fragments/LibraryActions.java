package com.xperia64.timidityae.gui.fragments;

import android.content.Context;
import android.view.View;
import android.widget.*;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.button.MaterialButton;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.SettingsStorage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class LibraryActions {
    private LibraryActions() {} private static final android.os.Handler MAIN = new android.os.Handler(android.os.Looper.getMainLooper()); private static android.app.Activity findActivity(Context c) { Context cur = c; while (cur instanceof android.content.ContextWrapper) { if (cur instanceof android.app.Activity) return (android.app.Activity) cur; cur = ((android.content.ContextWrapper) cur).getBaseContext(); } return null; } private static boolean isUiAlive(Context c) { android.app.Activity activity = findActivity(c); return activity == null || (!activity.isFinishing() && !activity.isDestroyed()); } private static void postUi(Context c, Runnable task) { MAIN.post(() -> { if (!isUiAlive(c)) return; task.run(); }); }

    static TextView label(LinearLayout bar, String text) {
        TextView v = new TextView(bar.getContext());
        v.setSingleLine();
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        v.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall);
        v.setText(text);
        bar.addView(v, new LinearLayout.LayoutParams(0,-2,1));
        return v;
    }

    static void button(LinearLayout bar, int id, boolean primary, Runnable click) {
        Context c = bar.getContext();
        MaterialButton b = new MaterialButton(c, null, primary ?
                com.google.android.material.R.attr.materialButtonStyle :
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        int dp = Math.round(c.getResources().getDisplayMetrics().density * 8);
        b.setMinWidth(dp*6);
        b.setMinHeight(dp*6);
        b.setPaddingRelative(dp,0,dp,0);
        b.setTextSize(13);
        b.setText(id);
        b.setOnClickListener(v -> click.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2,-2);
        lp.setMarginStart(dp/2);
        bar.addView(b,lp);
    }

    static void menu(Context c, String title, int[] ids, java.util.function.IntConsumer action) {
        String[] names = new String[ids.length];
        for (int i=0;i<ids.length;i++) names[i]=c.getString(ids[i]);
        new MaterialAlertDialogBuilder(c).setTitle(title).setItems(names,(d,i)->action.accept(ids[i]))
                .setNegativeButton(android.R.string.cancel,null).show();
    }

    static void choose(Context c, List<String> songs, File suggested, Runnable success) {
        if (songs.isEmpty()) return;
        final ArrayList<String> songList = new ArrayList<>(songs); final File dir = new File(SettingsStorage.dataFolder,"playlists"); final String newLabel = c.getString(R.string.lib_new); final String chooseTitle = c.getString(R.string.lib_choose)+" · "+songList.size(); new Thread(() -> {
        File[] files = dir.listFiles(f -> f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".tpl"));
        ArrayList<File> targets = new ArrayList<>();
        if (files != null) targets.addAll(Arrays.asList(files));
        targets.sort((x,y)->x.getName().compareToIgnoreCase(y.getName()));
        if (suggested != null && targets.remove(suggested)) targets.add(0,suggested);
        ArrayList<String> labels = new ArrayList<>();
        labels.add(newLabel);
        for (File file:targets) labels.add((file.equals(suggested) ? "★  " : "") + title(file));
        final String[] labelArray = labels.toArray(new String[0]); postUi(c, () -> new MaterialAlertDialogBuilder(c).setTitle(chooseTitle)
            .setItems(labelArray,(d,i)->{
                if (i>0) append(c,targets.get(i-1),songList,success);
                else create(c,dir,songList,success);
            }).setNegativeButton(android.R.string.cancel,null).show()); }, "timidity-library-io").start();
    }

    static String title(File file) {
        return file.getName().replaceFirst("(?i)\\.tpl$","");
    }

    private static void create(Context c, File dir, List<String> songs, Runnable success) {
        EditText input = new EditText(c);
        input.setSingleLine();
        input.setHint(R.string.lib_title);
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(c)
                .setTitle(R.string.lib_new).setView(input)
                .setPositiveButton(android.R.string.ok,null).setNegativeButton(android.R.string.cancel,null).show();
        dialog.getButton(-1).setOnClickListener(v->{
            String name = PlaylistFragment.sanitizePlaylistName(input.getText().toString());
            File target = new File(dir,name+".tpl");
            if (name==null || target.exists()) { input.setError(c.getString(R.string.lib_bad)); return; }
            dialog.dismiss();
            save(c,target,null,new ArrayList<>(songs),()->{
                toast(c,c.getString(R.string.lib_saved,title(target),songs.size()));
                success.run();
            });
        });
    }

    static ArrayList<String> read(File file) throws IOException {
        ArrayList<String> rows = new ArrayList<>();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(file),StandardCharsets.UTF_8))) {
            String line;
            while ((line=in.readLine())!=null) { String trimmed = com.xperia64.timidityae.util.TextDecoder.stripBom(line).trim(); if (Globals.isStoredPlaylistEntry(trimmed)) rows.add(trimmed); }
        }
        return rows;
    }

    static void append(Context c, File target, List<String> songs, Runnable success) { final ArrayList<String> songList = new ArrayList<>(songs); new Thread(() -> {
        try {
            ArrayList<String> before = read(target);
            Set<String> seen = new HashSet<>(before);
            ArrayList<String> unique = new ArrayList<>();
            for (String s:songList) if (seen.add(s)) unique.add(s);
            int dup = songList.size()-unique.size();
            java.util.function.Consumer<List<String>> add = batch -> {
                ArrayList<String> after = new ArrayList<>(before);
                after.addAll(batch);
                save(c,target,before,after,()->{
                    toast(c,c.getString(R.string.lib_saved,title(target),batch.size()));
                    success.run();
                });
            };
            if (dup==0) add.accept(songList);
            else postUi(c, () -> new MaterialAlertDialogBuilder(c).setMessage(c.getString(R.string.lib_dup,dup))
                    .setPositiveButton(R.string.lib_skip,(d,i)->add.accept(unique))
                    .setNeutralButton(R.string.lib_keep,(d,i)->add.accept(songList))
                    .setNegativeButton(android.R.string.cancel,null).show());
        } catch (IOException e) { postUi(c, () -> toast(c,c.getString(R.string.plist_save_failed))); } }, "timidity-library-io").start();
    }

    static void toast(Context c,String text) { Toast.makeText(c,text,Toast.LENGTH_SHORT).show(); }

    private static final Object SAVE_LOCK = new Object();

    static void save(Context c, File file, List<String> expected, List<String> rows, Runnable success) { final List<String> expectedCopy = expected == null ? null : new ArrayList<>(expected); final List<String> rowsCopy = new ArrayList<>(rows); new Thread(() -> {
        File part = null;
        try {
            File dir = file.getParentFile();
            if (dir==null || (!dir.isDirectory() && !dir.mkdirs())) throw new IOException();
            part = File.createTempFile("playlist-", ".part",dir);
            try (FileOutputStream out = new FileOutputStream(part);
                 Writer writer = new BufferedWriter(new OutputStreamWriter(out,StandardCharsets.UTF_8))) {
                for (String row:rowsCopy) {
                    if (row == null || row.contains("\n") || row.contains("\r")) throw new IOException();
                    writer.write(row);
                    writer.write('\n');
                }
                writer.flush();
                out.getFD().sync();
            }
            synchronized (SAVE_LOCK) {
                if (expectedCopy==null ? file.exists() : !read(file).equals(expectedCopy)) {
                    postUi(c, () -> toast(c,c.getString(R.string.lib_refresh)));
                    return;
                }
                if (!part.renameTo(file)) throw new IOException();
            }
        } catch (IOException | SecurityException e) {
            postUi(c, () -> toast(c,c.getString(R.string.plist_save_failed)));
            return;
        } finally {
            if (part!=null && part.exists()) part.delete();
        }
        if (success != null) postUi(c, success); }, "timidity-library-io").start();
    }
}
