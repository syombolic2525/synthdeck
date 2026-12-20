package com.xperia64.timidityae.gui.fragments;

import com.xperia64.timidityae.R;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.SettingsStorage;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FileBrowserSelectionTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private boolean savedOnlyNative;
    private boolean savedNativeMedia;
    private boolean savedShowVideos;

    @Before
    public void setUp() {
        savedOnlyNative = SettingsStorage.onlyNative;
        savedNativeMedia = SettingsStorage.nativeMedia;
        savedShowVideos = SettingsStorage.showVideos;
        SettingsStorage.onlyNative = false;
        SettingsStorage.nativeMedia = false;
        SettingsStorage.showVideos = false;
    }

    @After
    public void tearDown() {
        SettingsStorage.onlyNative = savedOnlyNative;
        SettingsStorage.nativeMedia = savedNativeMedia;
        SettingsStorage.showVideos = savedShowVideos;
    }

    private File writeNonEmpty(File dir, String name) throws Exception {
        if (!dir.exists()) assertTrue(dir.mkdirs());
        File f = new File(dir, name);
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(new byte[]{'M', 'T', 'h', 'd', 0, 0, 0, 6});
        }
        return f;
    }

    @Test
    public void safMode_selectAllMatchesIndividualToggle_onMixedList() {
        List<String> paths = Arrays.asList(
                Globals.parentString,
                "content://prov/tree/root/document/sub",
                "content://prov/tree/root/document/fake.mid",
                "content://prov/tree/root/document/s1",
                "content://prov/tree/root/document/s2",
                "content://prov/tree/root/document/readme",
                "content://prov/tree/root/document/folderA_dup",
                "content://prov/tree/root/document/folderB_dup",
                "content://prov/tree/root/document/opaque_id_999"
        );
        List<Boolean> dirs = Arrays.asList(
                true, true, true, false, false, false, false, false, false
        );
        List<String> names = Arrays.asList(
                Globals.parentString,
                "Sub/",
                "FakeDir.mid",   // directory whose name ends with .mid and has no trailing slash
                "normal.mid",
                "UPPER.MID",
                "notes.txt",
                "FolderA/dup.mid",
                "FolderB/dup.mid",
                "DisplayDifferentFromUriTail.MP3"
        );

        LinkedHashMap<String, String> pickedAll = new LinkedHashMap<>();
        FileBrowserFragment.selectAllSelectable(true, paths, dirs, names, pickedAll);

        LinkedHashMap<String, String> pickedEach = new LinkedHashMap<>();
        for (int i = 0; i < paths.size(); i++) {
            FileBrowserFragment.toggleSelectable(i, true, paths, dirs, names, pickedEach);
        }

        assertEquals(pickedEach, pickedAll);
        assertEquals(5, pickedAll.size());
        assertFalse(pickedAll.containsKey(Globals.parentString));
        assertFalse(pickedAll.containsKey("content://prov/tree/root/document/sub"));
        assertFalse(pickedAll.containsKey("content://prov/tree/root/document/fake.mid"));
        assertFalse(pickedAll.containsKey("content://prov/tree/root/document/readme"));
        assertTrue(pickedAll.containsKey("content://prov/tree/root/document/s1"));
        assertTrue(pickedAll.containsKey("content://prov/tree/root/document/s2"));
        assertTrue(pickedAll.containsKey("content://prov/tree/root/document/folderA_dup"));
        assertTrue(pickedAll.containsKey("content://prov/tree/root/document/folderB_dup"));
        assertTrue(pickedAll.containsKey("content://prov/tree/root/document/opaque_id_999"));
    }

    @Test
    public void localMode_selectAllMatchesIndividualToggle_andRejectsDirsUnsupportedAndEmpty() throws Exception {
        File root = tmp.newFolder("local_root");
        File subDir = new File(root, "SubDir");
        assertTrue(subDir.mkdirs());
        File midDir = new File(root, "DirNamed.mid");
        assertTrue(midDir.mkdirs());
        File song1 = writeNonEmpty(root, "alpha.mid");
        File song2 = writeNonEmpty(root, "BETA.MID");
        File unsupported = writeNonEmpty(root, "readme.txt");
        File emptyMid = new File(root, "empty.mid");
        assertTrue(emptyMid.createNewFile());
        File dupA = writeNonEmpty(new File(root, "DirA"), "same.mid");
        File dupB = writeNonEmpty(new File(root, "DirB"), "same.mid");

        List<String> paths = Arrays.asList(
                root.getParentFile().getAbsolutePath() + File.separator,
                subDir.getAbsolutePath() + File.separator,
                midDir.getAbsolutePath(), // no trailing slash, still a directory
                song1.getAbsolutePath(),
                song2.getAbsolutePath(),
                unsupported.getAbsolutePath(),
                emptyMid.getAbsolutePath(),
                dupA.getAbsolutePath(),
                dupB.getAbsolutePath()
        );
        List<Boolean> dirs = Arrays.asList(
                true, true, true, false, false, false, false, false, false
        );
        List<String> names = Arrays.asList(
                Globals.parentString,
                "SubDir/",
                "DirNamed.mid",
                "alpha.mid",
                "BETA.MID",
                "readme.txt",
                "empty.mid",
                "DirA/same.mid",
                "DirB/same.mid"
        );

        LinkedHashMap<String, String> pickedAll = new LinkedHashMap<>();
        FileBrowserFragment.selectAllSelectable(false, paths, dirs, names, pickedAll);

        LinkedHashMap<String, String> pickedEach = new LinkedHashMap<>();
        for (int i = 0; i < paths.size(); i++) {
            FileBrowserFragment.toggleSelectable(i, false, paths, dirs, names, pickedEach);
        }

        assertEquals(pickedEach, pickedAll);
        assertEquals(4, pickedAll.size());
        assertTrue(pickedAll.containsKey(song1.getAbsolutePath()));
        assertTrue(pickedAll.containsKey(song2.getAbsolutePath()));
        assertTrue(pickedAll.containsKey(dupA.getAbsolutePath()));
        assertTrue(pickedAll.containsKey(dupB.getAbsolutePath()));
        assertFalse(pickedAll.containsKey(midDir.getAbsolutePath()));
        assertFalse(pickedAll.containsKey(unsupported.getAbsolutePath()));
        assertFalse(pickedAll.containsKey(emptyMid.getAbsolutePath()));
    }

    @Test
    public void partialSelectionThenSelectAll_noDuplicates_andSortAndTapTargetAgree() throws Exception {
        File root = tmp.newFolder("sort_root");
        File fZ = writeNonEmpty(root, "z_song.mid");
        File fA = writeNonEmpty(root, "a_song.mid");
        File fM = writeNonEmpty(root, "M_SONG.MID");

        FileBrowserFragment.Listing src = new FileBrowserFragment.Listing();
        src.names.add(Globals.parentString); src.paths.add(root.getParent() + File.separator); src.dirs.add(true); src.docIds.add(null);
        src.names.add("z_song.mid"); src.paths.add(fZ.getAbsolutePath()); src.dirs.add(false); src.docIds.add(null);
        src.names.add("a_song.mid"); src.paths.add(fA.getAbsolutePath()); src.dirs.add(false); src.docIds.add(null);
        src.names.add("M_SONG.MID"); src.paths.add(fM.getAbsolutePath()); src.dirs.add(false); src.docIds.add(null);

        FileBrowserFragment.Listing desc = FileBrowserFragment.sortListing(src, R.string.lib_desc);
        assertEquals(Arrays.asList(Globals.parentString, "z_song.mid", "M_SONG.MID", "a_song.mid"), desc.names);

        // Tap target after sort: tapping M_SONG.MID at index 2 must point to index 1 in file-only queue
        ArrayList<String> tappedQueue = new ArrayList<>();
        int clickedIdx = FileBrowserFragment.collectTappedPlayList(
                desc.paths, desc.dirs, desc.names, 2, (p, d) -> p, tappedQueue);
        assertEquals(1, clickedIdx);
        assertEquals(fM.getAbsolutePath(), tappedQueue.get(clickedIdx));

        // Partial selection (a_song.mid already selected) + Select All -> no duplicates, 3 total
        LinkedHashMap<String, String> picked = new LinkedHashMap<>();
        assertTrue(FileBrowserFragment.toggleSelectable(3, false, desc.paths, desc.dirs, desc.names, picked));
        assertEquals(1, picked.size());
        FileBrowserFragment.selectAllSelectable(false, desc.paths, desc.dirs, desc.names, picked);
        assertEquals(3, picked.size());

        // Save to .tpl and reload via both LibraryActions.read and PlaylistFragment.parsePlist
        File tpl = tmp.newFile("roundtrip.tpl");
        ArrayList<String> saved = new ArrayList<>(picked.keySet());
        try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(tpl), StandardCharsets.UTF_8)) {
            for (String row : saved) {
                w.write(row);
                w.write('\n');
            }
        }
        ArrayList<String> viaLibraryActions = LibraryActions.read(tpl);
        ArrayList<String> viaPlaylistFragment = new PlaylistFragment().parsePlist(tpl.getAbsolutePath());
        assertEquals(saved, viaLibraryActions);
        assertEquals(saved, viaPlaylistFragment);
    }
}
