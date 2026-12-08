package com.xperia64.timidityae.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class DefaultSoundfontInstallerTest {

	@Rule
	public TemporaryFolder tempFolder = new TemporaryFolder();

	private static byte[] makeValidSf2(String tag, int extraBodyBytes) {
		byte[] tagBytes = tag.getBytes(StandardCharsets.US_ASCII);
		byte[] data = new byte[12 + tagBytes.length + extraBodyBytes];
		data[0] = 'R';
		data[1] = 'I';
		data[2] = 'F';
		data[3] = 'F';
		int riffSize = data.length - 8;
		data[4] = (byte) (riffSize & 0xFF);
		data[5] = (byte) ((riffSize >>> 8) & 0xFF);
		data[6] = (byte) ((riffSize >>> 16) & 0xFF);
		data[7] = (byte) ((riffSize >>> 24) & 0xFF);
		data[8] = 's';
		data[9] = 'f';
		data[10] = 'b';
		data[11] = 'k';
		System.arraycopy(tagBytes, 0, data, 12, tagBytes.length);
		for (int i = 0; i < extraBodyBytes; i++) {
			data[12 + tagBytes.length + i] = (byte) (i & 0xFF);
		}
		return data;
	}

	private static byte[] readAllBytes(File file) throws IOException {
		byte[] out = new byte[(int) file.length()];
		try (FileInputStream in = new FileInputStream(file)) {
			int offset = 0;
			while (offset < out.length) {
				int n = in.read(out, offset, out.length - offset);
				if (n == -1) break;
				offset += n;
			}
		}
		return out;
	}

	private static int countTempFiles(File dir) {
		if (!dir.isDirectory()) return 0;
		File[] files = dir.listFiles();
		if (files == null) return 0;
		int count = 0;
		for (File f : files) {
			if (f.getName().endsWith(".sf2.tmp")) count++;
		}
		return count;
	}

	@Test
	public void freshInstallCopiesUnmodifiedAssetToAppPrivateSoundfontsDir() throws Exception {
		File appFilesDir = tempFolder.newFolder("files");
		final byte[] payload = makeValidSf2("TimGM6mb-v1", 8192);
		final AtomicReference<String> requestedAsset = new AtomicReference<>();

		DefaultSoundfontInstaller.InstallResult res = DefaultSoundfontInstaller.install(
				appFilesDir,
				new DefaultSoundfontInstaller.AssetOpener() {
					@Override
					public InputStream open(String assetName) {
						requestedAsset.set(assetName);
						return new ByteArrayInputStream(payload);
					}
				});

		assertTrue(res.describeError(), res.isSuccess());
		assertEquals(DefaultSoundfontInstaller.CODE_OK, res.getErrorCode());
		assertEquals(DefaultSoundfontInstaller.LEGACY_SUCCESS_CODE, res.toLegacyCode());
		assertEquals(1, res.getAttempts());
		assertEquals(payload.length, res.getBytesWritten());
		assertEquals(DefaultSoundfontInstaller.DEFAULT_SOUNDFONT_ASSET, requestedAsset.get());

		File expected = new File(new File(appFilesDir, "soundfonts"), "TimGM6mb.sf2");
		assertEquals(expected, res.getTargetFile());
		assertTrue(expected.isFile());
		assertArrayEquals(payload, readAllBytes(expected));
		assertEquals(0, countTempFiles(expected.getParentFile()));
	}

	@Test
	public void reinstallAtomicallyReplacesExistingFileAndCleansStaleTemps() throws Exception {
		File appFilesDir = tempFolder.newFolder("files");
		File sfDir = new File(appFilesDir, "soundfonts");
		assertTrue(sfDir.mkdirs());
		File target = new File(sfDir, "TimGM6mb.sf2");
		byte[] oldPayload = makeValidSf2("OLD", 128);
		try (FileOutputStream fos = new FileOutputStream(target)) {
			fos.write(oldPayload);
		}
		File staleTmp = new File(sfDir, ".TimGM6mb-stale123.sf2.tmp");
		try (FileOutputStream fos = new FileOutputStream(staleTmp)) {
			fos.write(new byte[]{1, 2, 3});
		}

		final byte[] newPayload = makeValidSf2("NEW-TimGM6mb", 4096);
		DefaultSoundfontInstaller.InstallResult res = DefaultSoundfontInstaller.install(
				appFilesDir,
				new DefaultSoundfontInstaller.AssetOpener() {
					@Override
					public InputStream open(String assetName) {
						return new ByteArrayInputStream(newPayload);
					}
				});

		assertTrue(res.describeError(), res.isSuccess());
		assertArrayEquals(newPayload, readAllBytes(target));
		assertFalse("Stale temp file should be cleaned up", staleTmp.exists());
		assertEquals(0, countTempFiles(sfDir));
	}

	@Test
	public void midStreamIoFailurePreservesExistingSoundfontAndCleansTempFile() throws Exception {
		File appFilesDir = tempFolder.newFolder("files");
		File sfDir = new File(appFilesDir, "soundfonts");
		assertTrue(sfDir.mkdirs());
		File target = new File(sfDir, "TimGM6mb.sf2");
		byte[] existing = makeValidSf2("EXISTING-GOOD", 512);
		try (FileOutputStream fos = new FileOutputStream(target)) {
			fos.write(existing);
		}

		final AtomicInteger openCount = new AtomicInteger(0);
		DefaultSoundfontInstaller.InstallResult res = DefaultSoundfontInstaller.installWithRetry(
				appFilesDir,
				new DefaultSoundfontInstaller.AssetOpener() {
					@Override
					public InputStream open(String assetName) {
						openCount.incrementAndGet();
						return new InputStream() {
							private int sent = 0;
							@Override
							public int read() throws IOException {
								if (sent < 16) {
									sent++;
									return 'X';
								}
								throw new IOException("Simulated disk full / I/O error");
							}
						};
					}
				},
				2);

		assertFalse(res.isSuccess());
		assertEquals(DefaultSoundfontInstaller.ERR_IO_COPY, res.getErrorCode());
		assertEquals(2, res.getAttempts());
		assertEquals(2, openCount.get());
		assertNotNull(res.getCause());
		assertArrayEquals("Existing valid soundfont must stay intact", existing, readAllBytes(target));
		assertEquals(0, countTempFiles(sfDir));
	}

	@Test
	public void transientFailureRetriesAndSucceedsOnSecondAttempt() throws Exception {
		File appFilesDir = tempFolder.newFolder("files");
		final byte[] payload = makeValidSf2("RETRY-OK", 2048);
		final AtomicInteger calls = new AtomicInteger(0);

		DefaultSoundfontInstaller.InstallResult res = DefaultSoundfontInstaller.installWithRetry(
				appFilesDir,
				new DefaultSoundfontInstaller.AssetOpener() {
					@Override
					public InputStream open(String assetName) throws IOException {
						if (calls.incrementAndGet() == 1) {
							throw new IOException("Transient read error");
						}
						return new ByteArrayInputStream(payload);
					}
				},
				2);

		assertTrue(res.describeError(), res.isSuccess());
		assertEquals(2, res.getAttempts());
		assertArrayEquals(payload, readAllBytes(res.getTargetFile()));
	}

	@Test
	public void missingAssetFailsImmediatelyWithoutRetry() throws Exception {
		File appFilesDir = tempFolder.newFolder("files");
		final AtomicInteger calls = new AtomicInteger(0);

		DefaultSoundfontInstaller.InstallResult res = DefaultSoundfontInstaller.installWithRetry(
				appFilesDir,
				new DefaultSoundfontInstaller.AssetOpener() {
					@Override
					public InputStream open(String assetName) throws IOException {
						calls.incrementAndGet();
						throw new FileNotFoundException(assetName);
					}
				},
				3);

		assertFalse(res.isSuccess());
		assertEquals(DefaultSoundfontInstaller.ERR_ASSET_OPEN, res.getErrorCode());
		assertEquals(1, calls.get());
		assertEquals(1, res.getAttempts());
	}

	@Test
	public void invalidOrEmptyAssetIsRejectedWithoutTouchingExistingTarget() throws Exception {
		File appFilesDir = tempFolder.newFolder("files");
		File sfDir = new File(appFilesDir, "soundfonts");
		assertTrue(sfDir.mkdirs());
		File target = new File(sfDir, "TimGM6mb.sf2");
		byte[] existing = makeValidSf2("KEEP-ME", 256);
		try (FileOutputStream fos = new FileOutputStream(target)) {
			fos.write(existing);
		}

		final AtomicInteger calls = new AtomicInteger(0);
		DefaultSoundfontInstaller.InstallResult res = DefaultSoundfontInstaller.installWithRetry(
				appFilesDir,
				new DefaultSoundfontInstaller.AssetOpener() {
					@Override
					public InputStream open(String assetName) {
						calls.incrementAndGet();
						return new ByteArrayInputStream(
								"version https://git-lfs.github.com/spec/v1\n".getBytes(StandardCharsets.UTF_8));
					}
				},
				3);

		assertFalse(res.isSuccess());
		assertEquals(DefaultSoundfontInstaller.ERR_INVALID_SF2, res.getErrorCode());
		assertEquals("Corrupt asset should not be retried", 1, calls.get());
		assertArrayEquals(existing, readAllBytes(target));
		assertEquals(0, countTempFiles(sfDir));
	}

	@Test
	public void nullArgumentsFailCleanly() {
		DefaultSoundfontInstaller.InstallResult res = DefaultSoundfontInstaller.install(null, null);
		assertFalse(res.isSuccess());
		assertEquals(DefaultSoundfontInstaller.ERR_INVALID_ARGS, res.getErrorCode());
	}

	@Test
	public void asyncCallbacksAlwaysCompleteOnSuccessFailureRuntimeErrorAndRejection() throws Exception {
		File appFilesDir = tempFolder.newFolder("files");
		final byte[] payload = makeValidSf2("ASYNC-OK", 1024);
		Executor direct = new Executor() {
			@Override
			public void execute(Runnable command) {
				command.run();
			}
		};

		// 1. Success
		final AtomicReference<DefaultSoundfontInstaller.InstallResult> okRef = new AtomicReference<>();
		DefaultSoundfontInstaller.installAsync(
				appFilesDir,
				new DefaultSoundfontInstaller.AssetOpener() {
					@Override
					public InputStream open(String assetName) {
						return new ByteArrayInputStream(payload);
					}
				},
				2, direct, direct,
				new DefaultSoundfontInstaller.InstallCallback() {
					@Override
					public void onComplete(DefaultSoundfontInstaller.InstallResult result) {
						okRef.set(result);
					}
				});
		assertNotNull(okRef.get());
		assertTrue(okRef.get().isSuccess());

		// 2. Checked IO failure
		final AtomicReference<DefaultSoundfontInstaller.InstallResult> failRef = new AtomicReference<>();
		DefaultSoundfontInstaller.installAsync(
				appFilesDir,
				new DefaultSoundfontInstaller.AssetOpener() {
					@Override
					public InputStream open(String assetName) throws IOException {
						throw new FileNotFoundException("missing");
					}
				},
				2, direct, direct,
				new DefaultSoundfontInstaller.InstallCallback() {
					@Override
					public void onComplete(DefaultSoundfontInstaller.InstallResult result) {
						failRef.set(result);
					}
				});
		assertNotNull(failRef.get());
		assertFalse(failRef.get().isSuccess());
		assertEquals(DefaultSoundfontInstaller.ERR_ASSET_OPEN, failRef.get().getErrorCode());

		// 3. Unexpected RuntimeException
		final AtomicReference<DefaultSoundfontInstaller.InstallResult> rteRef = new AtomicReference<>();
		DefaultSoundfontInstaller.installAsync(
				appFilesDir,
				new DefaultSoundfontInstaller.AssetOpener() {
					@Override
					public InputStream open(String assetName) {
						throw new IllegalStateException("boom");
					}
				},
				2, direct, direct,
				new DefaultSoundfontInstaller.InstallCallback() {
					@Override
					public void onComplete(DefaultSoundfontInstaller.InstallResult result) {
						rteRef.set(result);
					}
				});
		assertNotNull(rteRef.get());
		assertFalse(rteRef.get().isSuccess());
		assertEquals(DefaultSoundfontInstaller.ERR_UNEXPECTED, rteRef.get().getErrorCode());

		// 4. RejectedExecutionException
		final AtomicReference<DefaultSoundfontInstaller.InstallResult> rejRef = new AtomicReference<>();
		Executor rejecting = new Executor() {
			@Override
			public void execute(Runnable command) {
				throw new RejectedExecutionException("shutdown");
			}
		};
		DefaultSoundfontInstaller.installAsync(
				appFilesDir,
				new DefaultSoundfontInstaller.AssetOpener() {
					@Override
					public InputStream open(String assetName) {
						return new ByteArrayInputStream(payload);
					}
				},
				2, rejecting, direct,
				new DefaultSoundfontInstaller.InstallCallback() {
					@Override
					public void onComplete(DefaultSoundfontInstaller.InstallResult result) {
						rejRef.set(result);
					}
				});
		assertNotNull(rejRef.get());
		assertFalse(rejRef.get().isSuccess());
		assertEquals(DefaultSoundfontInstaller.ERR_UNEXPECTED, rejRef.get().getErrorCode());
	}

	@Test
	public void configPreservationRulesNeverInjectDefaultNextToUserConfigOrSoundfonts() {
		assertTrue(DefaultSoundfontInstaller.shouldConfigureDefaultSoundfont(
				false, false, null));
		assertTrue(DefaultSoundfontInstaller.shouldConfigureDefaultSoundfont(
				false, false, Collections.<String>emptyList()));
		assertTrue(DefaultSoundfontInstaller.shouldConfigureDefaultSoundfont(
				false, false, Arrays.asList("", "   ")));

		assertFalse(DefaultSoundfontInstaller.shouldConfigureDefaultSoundfont(
				true, false, Collections.<String>emptyList()));
		assertFalse(DefaultSoundfontInstaller.shouldConfigureDefaultSoundfont(
				false, true, Collections.<String>emptyList()));
		assertFalse(DefaultSoundfontInstaller.shouldConfigureDefaultSoundfont(
				false, false, Arrays.asList("/storage/sf/FluidR3.sf2", "/storage/sf/Drums.sf2")));
	}

	@Test
	public void buildInitialSoundfontListReturnsSingleElementArrayList() throws Exception {
		File appFilesDir = tempFolder.newFolder("files");
		File sf = DefaultSoundfontInstaller.getDefaultSoundfontFile(appFilesDir);
		ArrayList<String> list = DefaultSoundfontInstaller.buildInitialSoundfontList(sf);
		assertEquals(1, list.size());
		assertEquals(sf.getAbsolutePath(), list.get(0));
	}
}
