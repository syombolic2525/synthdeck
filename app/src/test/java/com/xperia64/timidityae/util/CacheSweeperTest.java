package com.xperia64.timidityae.util;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CacheSweeperTest {

	@Rule
	public TemporaryFolder tempFolder = new TemporaryFolder();

	private File createSizedFile(File dir, String name, int bytes, long lastModifiedMs) throws IOException {
		if (!dir.isDirectory() && !dir.mkdirs()) {
			throw new IOException("Cannot create dir " + dir);
		}
		File f = new File(dir, name);
		byte[] buf = new byte[bytes];
		Arrays.fill(buf, (byte) 1);
		try (FileOutputStream fos = new FileOutputStream(f)) {
			fos.write(buf);
		}
		assertTrue(f.setLastModified(lastModifiedMs));
		return f;
	}

	@Test
	public void sweepLruDir_evictsOldestFilesFirstUntilWithinBudget() throws Exception {
		File root = tempFolder.newFolder("music-documents");
		long now = 1_000_000_000L;
		long minAge = 5L * 60L * 1000L;

		File oldest = createSizedFile(new File(root, "u1"), "old.mid", 100, now - 60 * 60 * 1000L);
		File middle = createSizedFile(new File(root, "u2"), "mid.mid", 100, now - 30 * 60 * 1000L);
		File newest = createSizedFile(new File(root, "u3"), "new.mid", 100, now - 10 * 60 * 1000L);

		long freed = CacheSweeper.sweepLruDir(root, 150, minAge, now);

		assertEquals(200L, freed);
		assertFalse(oldest.exists());
		assertFalse(middle.exists());
		assertTrue(newest.exists());
		// Empty parent directories for evicted entries are cleaned up.
		assertFalse(oldest.getParentFile().exists());
		assertFalse(middle.getParentFile().exists());
	}

	@Test
	public void sweepLruDir_neverDeletesFilesWithinMinAge() throws Exception {
		File root = tempFolder.newFolder("music-documents-fresh");
		long now = 1_000_000_000L;
		long minAge = 5L * 60L * 1000L;

		File recentA = createSizedFile(new File(root, "u1"), "a.mid", 200, now - 60 * 1000L);
		File recentB = createSizedFile(new File(root, "u2"), "b.mid", 200, now - 2 * 60 * 1000L);
		File stale = createSizedFile(new File(root, "u3"), "c.mid", 200, now - 10 * 60 * 1000L);

		long freed = CacheSweeper.sweepLruDir(root, 100, minAge, now);

		assertEquals(200L, freed);
		assertFalse(stale.exists());
		assertTrue(recentA.exists());
		assertTrue(recentB.exists());
	}

	@Test
	public void sweepLruDir_doesNothingWhenUnderBudget() throws Exception {
		File root = tempFolder.newFolder("music-documents-small");
		long now = 1_000_000_000L;

		File f = createSizedFile(root, "a.mid", 50, now - 60 * 60 * 1000L);
		long freed = CacheSweeper.sweepLruDir(root, 100, 1000L, now);

		assertEquals(0L, freed);
		assertTrue(f.exists());
	}

	@Test
	public void sweepStaleFiles_cleansOldTmpFilesOnlyAndPreservesRecentOrOtherExtensions() throws Exception {
		File root = tempFolder.newFolder("wav-export");
		long now = 1_000_000_000L;
		long oneHour = 60L * 60L * 1000L;

		File staleTmp = createSizedFile(root, "aborted.tmp", 128, now - oneHour - 1000L);
		File freshTmp = createSizedFile(root, "active.tmp", 128, now - oneHour + 60_000L);
		File staleWav = createSizedFile(root, "done.wav", 256, now - 10 * oneHour);

		long freed = CacheSweeper.sweepStaleFiles(root, ".tmp", oneHour, now);

		assertEquals(128L, freed);
		assertFalse(staleTmp.exists());
		assertTrue(freshTmp.exists());
		assertTrue(staleWav.exists());
	}

	@Test
	public void sweepStaleFiles_withNullSuffixRemovesOldOrphanedEntriesExceptActive() throws Exception {
		File root = tempFolder.newFolder("sf-cache");
		long now = 1_000_000_000L;
		long oneDay = 24L * 60L * 60L * 1000L;

		File orphan = createSizedFile(root, "old.sf2", 300, now - oneDay - 5000L);
		File active = createSizedFile(root, "active.sf2", 300, now - oneDay - 5000L);
		File recent = createSizedFile(root, "recent.sf2", 300, now - 60_000L);

		long freed = CacheSweeper.sweepStaleFiles(
				root, null, oneDay, now,
				java.util.Collections.singleton(active.getAbsolutePath()));

		assertEquals(300L, freed);
		assertFalse(orphan.exists());
		assertTrue(active.exists());
		assertTrue(recent.exists());
	}
}
