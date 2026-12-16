package com.xperia64.timidityae.util;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/** Direct tracks first, then each child folder in browser order. No search-result limit. */
public final class FolderQueue {
    private FolderQueue() {}

    public interface Directory {
        void read(String id, ArrayList<String> tracks, ArrayList<String> children) throws IOException;
    }

    public static ArrayList<String> collect(String root, Directory directory,
            BooleanSupplier cancelled, IntConsumer progress) throws IOException {
        ArrayDeque<String> pending = new ArrayDeque<>();
        HashSet<String> visited = new HashSet<>();
        ArrayList<String> tracks = new ArrayList<>();
        if (root == null || directory == null) return tracks;
        ArrayList<String> children = new ArrayList<>();
        pending.push(root);
        while (!pending.isEmpty()) {
            if (cancelled != null && cancelled.getAsBoolean()) return null;
            String id = pending.pop();
            if (!visited.add(id)) continue;
            children.clear();
            directory.read(id, tracks, children);
            if (cancelled != null && cancelled.getAsBoolean()) return null;
            if (progress != null) progress.accept(tracks.size());
            for (int i = children.size() - 1; i >= 0; i--) {
                String child = children.get(i);
                if (child != null) pending.push(child);
            }
        }
        return tracks;
    }
}
