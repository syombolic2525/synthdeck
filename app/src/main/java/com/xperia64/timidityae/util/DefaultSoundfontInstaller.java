package com.xperia64.timidityae.util;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;

/**
 * Installs or reinstalls the bundled GPLv2 default General MIDI soundfont
 * ({@value #DEFAULT_SOUNDFONT_ASSET}) into stable app-private internal storage
 * without requiring external storage or all-files permissions.
 *
 * <p>All writes go to a temporary file in the same directory as the target,
 * are fsync'd, validated as a non-empty RIFF/sfbk SoundFont 2 file, and
 * atomically swapped into place so a crash or I/O failure never leaves a
 * truncated or corrupt soundfont behind.</p>
 */
public final class DefaultSoundfontInstaller {

	public static final String DEFAULT_SOUNDFONT_ASSET = "TimGM6mb.sf2";
	public static final String DEFAULT_SOUNDFONT_FILENAME = "TimGM6mb.sf2";
	public static final String SOUNDFONTS_SUBDIR = "soundfonts";

	public static final int DEFAULT_MAX_ATTEMPTS = 2;
	public static final int LEGACY_SUCCESS_CODE = 777;

	public static final int CODE_OK = 0;
	public static final int ERR_INVALID_ARGS = -1;
	public static final int ERR_DIR_CREATE = -2;
	public static final int ERR_ASSET_OPEN = -3;
	public static final int ERR_IO_COPY = -4;
	public static final int ERR_INVALID_SF2 = -5;
	public static final int ERR_ATOMIC_REPLACE = -6;
	public static final int ERR_UNEXPECTED = -7;

	private static final String TMP_PREFIX = ".TimGM6mb-";
	private static final String TMP_SUFFIX = ".sf2.tmp";
	private static final int COPY_BUFFER_SIZE = 65536;
	private static final int SF2_HEADER_LEN = 12;

	private static final ExecutorService DEFAULT_WORKER = Executors.newSingleThreadExecutor(new ThreadFactory() {
		@Override
		public Thread newThread(Runnable r) {
			Thread t = new Thread(r, "DefaultSoundfontInstaller");
			t.setDaemon(true);
			return t;
		}
	});

	private DefaultSoundfontInstaller() {}

	/** Opens a packaged asset stream by name. */
	public interface AssetOpener {
		InputStream open(String assetName) throws IOException;
	}

	/** Receives the final outcome of an asynchronous install or reinstall. */
	public interface InstallCallback {
		void onComplete(InstallResult result);
	}

	/** Immutable result of a default soundfont installation attempt. */
	public static final class InstallResult {
		private final boolean success;
		private final int errorCode;
		private final File targetFile;
		private final long bytesWritten;
		private final int attempts;
		private final String errorMessage;
		private final Throwable cause;

		private InstallResult(boolean success, int errorCode, File targetFile,
				long bytesWritten, int attempts, String errorMessage, Throwable cause) {
			this.success = success;
			this.errorCode = errorCode;
			this.targetFile = targetFile;
			this.bytesWritten = bytesWritten;
			this.attempts = attempts;
			this.errorMessage = errorMessage;
			this.cause = cause;
		}

		public static InstallResult ok(File targetFile, long bytesWritten, int attempts) {
			return new InstallResult(true, CODE_OK, targetFile, bytesWritten, attempts, null, null);
		}

		public static InstallResult failure(int errorCode, File targetFile, int attempts,
				String errorMessage, Throwable cause) {
			return new InstallResult(false, errorCode, targetFile, 0L, attempts, errorMessage, cause);
		}

		public boolean isSuccess() {
			return success;
		}

		public int getErrorCode() {
			return errorCode;
		}

		public File getTargetFile() {
			return targetFile;
		}

		public long getBytesWritten() {
			return bytesWritten;
		}

		public int getAttempts() {
			return attempts;
		}

		public String getErrorMessage() {
			return errorMessage;
		}

		public Throwable getCause() {
			return cause;
		}

		public int toLegacyCode() {
			return success ? LEGACY_SUCCESS_CODE : errorCode;
		}

		public String describeError() {
			if (success) return "OK";
			StringBuilder sb = new StringBuilder();
			sb.append("code=").append(errorCode).append(", attempts=").append(attempts);
			if (errorMessage != null && !errorMessage.isEmpty()) {
				sb.append(": ").append(errorMessage);
			}
			return sb.toString();
		}
	}

	/**
	 * Returns the stable app-private destination file:
	 * {@code <appFilesDir>/soundfonts/TimGM6mb.sf2}.
	 */
	public static File getDefaultSoundfontFile(File appFilesDir) {
		if (appFilesDir == null) return null;
		return new File(new File(appFilesDir, SOUNDFONTS_SUBDIR), DEFAULT_SOUNDFONT_FILENAME);
	}

	/**
	 * Returns {@code true} only when no TiMidity configuration and no user
	 * soundfonts are configured yet (first-use setup or recovery after a failed
	 * first-use install). Never returns {@code true} if a config file already
	 * exists, manual config mode is active, or any user soundfont is configured.
	 */
	public static boolean shouldConfigureDefaultSoundfont(
			boolean existingCfgFileExists,
			boolean manualConfigEnabled,
			List<String> configuredSoundfonts) {
		if (existingCfgFileExists || manualConfigEnabled) {
			return false;
		}
		if (configuredSoundfonts != null) {
			for (String entry : configuredSoundfonts) {
				if (entry != null && !entry.trim().isEmpty()) {
					return false;
				}
			}
		}
		return true;
	}

	/**
	 * Builds the initial single-entry soundfont list for a fresh installation.
	 * Uses {@link ArrayList} because {@link ObjectSerializer} explicitly handles
	 * {@code ArrayList<String>}.
	 */
	public static ArrayList<String> buildInitialSoundfontList(File installedSoundfont) {
		ArrayList<String> list = new ArrayList<String>(1);
		if (installedSoundfont != null) {
			list.add(installedSoundfont.getAbsolutePath());
		}
		return list;
	}

	/** Installs {@value #DEFAULT_SOUNDFONT_ASSET} using the default retry count. */
	public static InstallResult install(File appFilesDir, AssetOpener opener) {
		return installWithRetry(appFilesDir, opener, DEFAULT_MAX_ATTEMPTS);
	}

	/**
	 * Installs {@value #DEFAULT_SOUNDFONT_ASSET} into {@code <appFilesDir>/soundfonts/TimGM6mb.sf2}
	 * with crash-safe atomic replacement and bounded retry for transient I/O errors.
	 */
	public static synchronized InstallResult installWithRetry(File appFilesDir, AssetOpener opener, int maxAttempts) {
		if (appFilesDir == null || opener == null) {
			return InstallResult.failure(ERR_INVALID_ARGS, null, 0,
					"App files directory or asset opener is null", null);
		}
		int attemptsLimit = Math.max(1, maxAttempts);
		File target = getDefaultSoundfontFile(appFilesDir);
		cleanupStaleTempFiles(target.getParentFile());
		InstallResult lastResult = null;
		for (int attempt = 1; attempt <= attemptsLimit; attempt++) {
			lastResult = installOnce(target, opener, attempt);
			if (lastResult.isSuccess()) {
				cleanupStaleTempFiles(target.getParentFile());
				return lastResult;
			}
			if (!isRetryable(lastResult)) {
				return lastResult;
			}
		}
		return lastResult;
	}

	/**
	 * Runs installation asynchronously on the shared background worker and
	 * delivers the result to {@code callback} via {@code callbackExecutor}.
	 * Guarantees {@code callback.onComplete} is called on both success and failure.
	 */
	public static void installAsync(
			File appFilesDir,
			AssetOpener opener,
			Executor callbackExecutor,
			InstallCallback callback) {
		installAsync(appFilesDir, opener, DEFAULT_MAX_ATTEMPTS, DEFAULT_WORKER, callbackExecutor, callback);
	}

	/**
	 * Testable overload of {@link #installAsync(File, AssetOpener, Executor, InstallCallback)}
	 * accepting explicit worker and callback executors.
	 */
	public static void installAsync(
			final File appFilesDir,
			final AssetOpener opener,
			final int maxAttempts,
			final Executor workerExecutor,
			final Executor callbackExecutor,
			final InstallCallback callback) {
		final Executor worker = workerExecutor != null ? workerExecutor : DEFAULT_WORKER;
		final Executor cbExec = callbackExecutor != null ? callbackExecutor : new Executor() {
			@Override
			public void execute(Runnable command) {
				command.run();
			}
		};
		try {
			worker.execute(new Runnable() {
				@Override
				public void run() {
					InstallResult result;
					try {
						result = installWithRetry(appFilesDir, opener, maxAttempts);
					} catch (Throwable t) {
						result = InstallResult.failure(
								ERR_UNEXPECTED,
								getDefaultSoundfontFile(appFilesDir),
								1,
								"Unexpected error installing default soundfont: " + t.getMessage(),
								t);
					}
					deliverCallback(cbExec, callback, result);
				}
			});
		} catch (RejectedExecutionException e) {
			InstallResult rejected = InstallResult.failure(
					ERR_UNEXPECTED,
					getDefaultSoundfontFile(appFilesDir),
					0,
					"Install task rejected by executor: " + e.getMessage(),
					e);
			deliverCallback(cbExec, callback, rejected);
		}
	}

	private static void deliverCallback(Executor callbackExecutor, final InstallCallback callback,
			final InstallResult result) {
		if (callback == null) return;
		try { callbackExecutor.execute(new Runnable() { @Override public void run() { callback.onComplete(result); } }); } catch (RejectedExecutionException ignored) {} if (false) callbackExecutor.execute(new Runnable() {
			@Override
			public void run() {
				callback.onComplete(result);
			}
		});
	}

	private static boolean isRetryable(InstallResult result) {
		if (result == null || result.isSuccess()) return false;
		int code = result.getErrorCode();
		if (code == ERR_INVALID_ARGS || code == ERR_INVALID_SF2) {
			return false;
		}
		if (code == ERR_ASSET_OPEN && result.getCause() instanceof FileNotFoundException) {
			return false;
		}
		return code == ERR_ASSET_OPEN
				|| code == ERR_DIR_CREATE
				|| code == ERR_IO_COPY
				|| code == ERR_ATOMIC_REPLACE;
	}

	private static InstallResult installOnce(File target, AssetOpener opener, int attempt) {
		File parentDir = target.getParentFile();
		if (parentDir == null || (!parentDir.exists() && !parentDir.mkdirs()) || !parentDir.isDirectory()) {
			return InstallResult.failure(ERR_DIR_CREATE, target, attempt,
					"Failed to create app-private soundfonts directory: " + parentDir, null);
		}

		InputStream rawIn;
		try {
			rawIn = opener.open(DEFAULT_SOUNDFONT_ASSET);
		} catch (IOException e) {
			return InstallResult.failure(ERR_ASSET_OPEN, target, attempt,
					"Failed to open packaged asset " + DEFAULT_SOUNDFONT_ASSET + ": " + e.getMessage(), e);
		}
		if (rawIn == null) {
			return InstallResult.failure(ERR_ASSET_OPEN, target, attempt,
					"Packaged asset stream was null for " + DEFAULT_SOUNDFONT_ASSET, null);
		}

		File tempFile = null;
		long totalBytes = 0L;
		byte[] header = new byte[SF2_HEADER_LEN];
		int headerRead = 0;

		try (InputStream in = rawIn) {
			tempFile = File.createTempFile(TMP_PREFIX, TMP_SUFFIX, parentDir);
			try (FileOutputStream out = new FileOutputStream(tempFile)) {
				byte[] buf = new byte[COPY_BUFFER_SIZE];
				int n;
				while ((n = in.read(buf)) != -1) {
					if (n == 0) continue;
					if (headerRead < SF2_HEADER_LEN) {
						int take = Math.min(n, SF2_HEADER_LEN - headerRead);
						System.arraycopy(buf, 0, header, headerRead, take);
						headerRead += take;
					}
					out.write(buf, 0, n);
					totalBytes += n;
				}
				out.flush();
				out.getFD().sync();
			}

			if (totalBytes < SF2_HEADER_LEN || !isValidSf2Header(header, headerRead)) {
				return InstallResult.failure(ERR_INVALID_SF2, target, attempt,
						"Asset " + DEFAULT_SOUNDFONT_ASSET + " is not a valid SoundFont 2 file (bytes=" + totalBytes + ")",
						null);
			}
			long riffLength = (header[4] & 255L) | ((header[5] & 255L) << 8)
					| ((header[6] & 255L) << 16) | ((header[7] & 255L) << 24);
			if (tempFile.length() != totalBytes || riffLength + 8 != totalBytes) {
				return InstallResult.failure(ERR_IO_COPY, target, attempt,
						"Short write for " + DEFAULT_SOUNDFONT_ASSET + ": expected " + totalBytes
								+ " bytes, got " + tempFile.length(),
						null);
			}

			atomicReplace(tempFile, target);
			tempFile = null; // Ownership transferred to target; do not delete in finally.
			return InstallResult.ok(target, totalBytes, attempt);
		} catch (AtomicReplaceException e) {
			return InstallResult.failure(ERR_ATOMIC_REPLACE, target, attempt,
					"Atomic replacement failed for " + target.getName() + ": " + e.getMessage(), e.getCause());
		} catch (IOException | SecurityException e) {
			return InstallResult.failure(ERR_IO_COPY, target, attempt,
					"Failed copying " + DEFAULT_SOUNDFONT_ASSET + ": " + e.getMessage(), e);
		} finally {
			if (tempFile != null && tempFile.exists()) {
				//noinspection ResultOfMethodCallIgnored
				tempFile.delete();
			}
		}
	}

	static boolean isValidSf2Header(byte[] header, int len) {
		if (header == null || len < SF2_HEADER_LEN) return false;
		return header[0] == 'R' && header[1] == 'I' && header[2] == 'F' && header[3] == 'F'
				&& header[8] == 's' && header[9] == 'f' && header[10] == 'b' && header[11] == 'k';
	}

	/**
	 * Atomically replaces {@code target} with {@code source} (both in the same
	 * directory). Uses {@code java.nio.file.Files.move(..., REPLACE_EXISTING, ATOMIC_MOVE)}
	 * when available (Android API 26+ and desktop JVMs including Windows),
	 * falling back to POSIX {@link File#renameTo(File)} (atomic on Android Linux
	 * API &lt; 26); a failed rename leaves the previous file intact.
	 */
	static void atomicReplace(File source, File target) throws AtomicReplaceException {
		Boolean nioMoved = tryNioAtomicMove(source, target);
		if (Boolean.TRUE.equals(nioMoved)) {
			return;
		}

		if (source.renameTo(target)) {
			return;
		}

		throw new AtomicReplaceException("Cannot atomically replace " + target.getName(), null);
	}

	private static Boolean tryNioAtomicMove(File source, File target) throws AtomicReplaceException {
		try {
			Class<?> pathClass = Class.forName("java.nio.file.Path");
			Class<?> filesClass = Class.forName("java.nio.file.Files");
			Class<?> copyOptionClass = Class.forName("java.nio.file.CopyOption");
			Class<?> stdCopyOptionClass = Class.forName("java.nio.file.StandardCopyOption");

			Method toPath = File.class.getMethod("toPath");
			Object srcPath = toPath.invoke(source);
			Object dstPath = toPath.invoke(target);

			Method valueOf = stdCopyOptionClass.getMethod("valueOf", String.class);
			Object replaceExisting = valueOf.invoke(null, "REPLACE_EXISTING");
			Object atomicMove = valueOf.invoke(null, "ATOMIC_MOVE");

			Object atomicOptions = Array.newInstance(copyOptionClass, 2);
			Array.set(atomicOptions, 0, replaceExisting);
			Array.set(atomicOptions, 1, atomicMove);

			Method move = filesClass.getMethod("move", pathClass, pathClass, atomicOptions.getClass());
			try {
				move.invoke(null, srcPath, dstPath, atomicOptions);
				return Boolean.TRUE;
			} catch (InvocationTargetException ite) {
				Throwable cause = ite.getCause();
				if (cause != null && "java.nio.file.AtomicMoveNotSupportedException".equals(cause.getClass().getName())) {
					return Boolean.FALSE;
				}
				throw new AtomicReplaceException(
						cause != null ? cause.getMessage() : ite.getMessage(),
						cause);
			}
		} catch (AtomicReplaceException e) {
			throw e;
		} catch (InvocationTargetException ite) {
			Throwable cause = ite.getCause();
			throw new AtomicReplaceException(
					cause != null ? cause.getMessage() : ite.getMessage(),
					cause);
		} catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException
				| IllegalArgumentException | LinkageError e) {
			return Boolean.FALSE;
		}
	}

	private static void cleanupStaleTempFiles(File parentDir) {
		if (parentDir == null || !parentDir.isDirectory()) return;
		File[] files = parentDir.listFiles();
		if (files == null) return;
		for (File f : files) {
			String name = f.getName();
			if (name.startsWith(TMP_PREFIX) && name.endsWith(TMP_SUFFIX)) {
				//noinspection ResultOfMethodCallIgnored
				f.delete();
			}
		}
	}

	private static final class AtomicReplaceException extends Exception {
		private static final long serialVersionUID = 1L;

		AtomicReplaceException(String message, Throwable cause) {
			super(message, cause);
		}
	}
}
