package com.xperia64.timidityae.util;

import static org.junit.Assert.*;
import android.system.Os;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import java.io.File;

@RunWith(AndroidJUnit4.class)
public class SoundfontVaultStagingTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder(
            InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir());

    @Test public void refreshReusesExternalFontButRejectsExternalDirectory() throws Exception {
        File root = tmp.newFolder("staging");
        File outside = tmp.newFolder("outside");
        File font = tmp.newFile("SGM-V2.01.sf2");
        File next = tmp.newFile("replacement.sf2");
        File leaf = new File(root, font.getName());
        File parent = new File(root, "redirect");
        try {
            assertTrue(SoundfontVault.linkInto(root, font.getName(), font.getPath()));
            long inode = Os.lstat(leaf.getPath()).st_ino;
            assertTrue(SoundfontVault.linkInto(root, font.getName(), font.getPath()));
            assertEquals(inode, Os.lstat(leaf.getPath()).st_ino);
            assertEquals(font.getPath(), Os.readlink(leaf.getPath()));
            assertTrue(SoundfontVault.linkInto(root, font.getName(), next.getPath()));
            assertEquals(next.getPath(), Os.readlink(leaf.getPath()));
            Os.symlink(outside.getPath(), parent.getPath());
            assertFalse(SoundfontVault.linkInto(root, "redirect/font.sf2", font.getPath()));
            assertFalse(SoundfontVault.linkInto(root, "redirect/new/font.sf2", font.getPath()));
            assertEquals(0, outside.list().length);
        } finally {
            leaf.delete();
            parent.delete();
        }
    }
}
