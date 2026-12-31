/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

import android.system.Os;
import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;

public class WavWriter {
	/** Callback that commits a finalized local WAV file into a non-file destination (e.g. SAF). */
	public interface StagedCommitter {
		void commit(File finalizedWav) throws IOException;
	}

	//private boolean writeToFile = false;
	private final Object ioLock = new Object();
	private long filesize = 0;
	private String fileToWrite = "";
	private File tempFile = null;
	private StagedCommitter stagedCommitter = null;
	private boolean targetHadExistingContent = false;
	/**
	 * Non-null when the destination is a SAF document: the bytes go through
	 * this descriptor and the two size fields of the header are patched with
	 * pwrite instead of reopening a path (SAF paths are not writable files).
	 */
	private FileDescriptor fd = null;
	public volatile boolean finishedWriting = false;
	private volatile boolean failed;
	public boolean hasFailed() { return failed; }
	//public boolean dataWritten = false;
	private DataOutputStream outFile;

	private boolean mono;
	//private long sampleRate;

	private byte[] intToByteArray(int i) {
		byte[] b = new byte[4];
		b[0] = (byte) (i & 0xFF);
		b[1] = (byte) ((i >> 8) & 0xFF);
		b[2] = (byte) ((i >> 16) & 0xFF);
		b[3] = (byte) ((i >> 24) & 0xFF);
		return b;
	}

	private byte[] shortToByteArray(short data) {
		return new byte[]{(byte) (data & 0xff), (byte) ((data >>> 8) & 0xff)};
	}

	/** @return true when {@code hdr} begins with a valid RIFF/WAVE header with non-zero PCM payload sizes. */
	public static boolean isValidWavHeader(byte[] hdr, int len) {
		if (hdr == null || len < 44 || len > hdr.length) return false;
		if (hdr[0] != 'R' || hdr[1] != 'I' || hdr[2] != 'F' || hdr[3] != 'F') return false;
		if (hdr[8] != 'W' || hdr[9] != 'A' || hdr[10] != 'V' || hdr[11] != 'E') return false;
		if (hdr[36] != 'd' || hdr[37] != 'a' || hdr[38] != 't' || hdr[39] != 'a') return false;
		long chunkSize = (hdr[4] & 0xFFL) | ((hdr[5] & 0xFFL) << 8)
				| ((hdr[6] & 0xFFL) << 16) | ((hdr[7] & 0xFFL) << 24);
		long dataSize = dataSize(hdr);
		int align = (hdr[32] & 0xFF) | ((hdr[33] & 0xFF) << 8);
		return (hdr[22] == 1 || hdr[22] == 2) && hdr[23] == 0
				&& hdr[34] == 16 && hdr[35] == 0 && align == 2 * hdr[22]
				&& dataSize > 0 && dataSize % align == 0
				&& chunkSize == 36L + dataSize;
	}

	/** Unsigned data length in a validated SynthDeck WAV header. */
	public static long dataSize(byte[] hdr) {
		if (hdr == null || hdr.length < 44) return -1;
		return (hdr[40] & 0xFFL) | ((hdr[41] & 0xFFL) << 8)
				| ((hdr[42] & 0xFFL) << 16) | ((hdr[43] & 0xFFL) << 24);
	}

	/** Read back the header and at least one PCM frame. Unavailable is distinct from invalid. */
	public static boolean hasExportedFrame(InputStream in) throws IOException {
		if (in == null) throw new IOException("Document unavailable");
		byte[] prefix = new byte[48];
		int total = 0;
		while (total < prefix.length) {
			int n = in.read(prefix, total, prefix.length - total);
			if (n < 0) break;
			if (n == 0) throw new IOException("Document read made no progress");
			total += n;
		}
		return isValidWavHeader(prefix, total) && total >= 44 + prefix[32];
	}

	public static byte[] wavHeader(boolean mono, long mySampleRate, int dataSize) {
		byte[] h = new byte[44];
		long myChannels = (mono) ? 1 : 2;
		long myByteRate = mySampleRate * myChannels * 16 / 8;
		int myBlockAlign = (int) (myChannels * 16 / 8);
		int chunkSize = 36 + dataSize;
		putAscii(h, 0, "RIFF");
		putInt(h, 4, chunkSize);
		putAscii(h, 8, "WAVE");
		putAscii(h, 12, "fmt ");
		putInt(h, 16, 16);
		putShort(h, 20, 1);
		putShort(h, 22, (int) myChannels);
		putInt(h, 24, (int) mySampleRate);
		putInt(h, 28, (int) myByteRate);
		putShort(h, 32, myBlockAlign);
		putShort(h, 34, 16);
		putAscii(h, 36, "data");
		putInt(h, 40, dataSize);
		return h;
	}

	private static void putAscii(byte[] h, int at, String s) {
		for (int i = 0; i < s.length(); i++) h[at + i] = (byte) s.charAt(i);
	}

	private static void putInt(byte[] h, int at, int v) {
		h[at] = (byte) (v & 0xFF);
		h[at + 1] = (byte) ((v >> 8) & 0xFF);
		h[at + 2] = (byte) ((v >> 16) & 0xFF);
		h[at + 3] = (byte) ((v >> 24) & 0xFF);
	}

	private static void putShort(byte[] h, int at, int v) {
		h[at] = (byte) (v & 0xFF);
		h[at + 1] = (byte) ((v >> 8) & 0xFF);
	}

	public boolean setupOutputFile(String filename, boolean mono, long mySampleRate) {
		synchronized (ioLock) {
			closeExistingOutput();
		failed = false;
		long maxSampleRate = 0xFFFFFFFFL / (mono ? 2L : 4L);
		if (filename == null || filename.isEmpty() || mySampleRate <= 0 || mySampleRate > maxSampleRate) {
			finishedWriting = true;
			return false;
		}
		//this.sampleRate = sampleRate;
		this.mono = mono;
		finishedWriting = false;
		fileToWrite = filename;
		this.fd = null;
		this.stagedCommitter = null;
		this.targetHadExistingContent = false;
		filesize = 0;
		outFile = null;
		File target = new File(fileToWrite);
		File tmp = null;
		File parent = target.getAbsoluteFile().getParentFile();
		if (parent != null && !parent.exists()) parent.mkdirs();
		try {
			tmp = File.createTempFile(".synthdeck-wav-", ".tmp", parent);
			OutputStream os = new FileOutputStream(tmp);
			BufferedOutputStream bos = new BufferedOutputStream(os);
			outFile = new DataOutputStream(bos);
			outFile.write(wavHeader(mono, mySampleRate, 0));
			tempFile = tmp;
			return true;
		} catch (IOException e) {
			e.printStackTrace();
			if (outFile != null) {
				try {
					outFile.close();
				} catch (IOException ignored) {}
				outFile = null;
			}
			if (tmp != null) tmp.delete();
			tempFile = null;
			finishedWriting = true;
			return false;
		}
		}
	}

	/**
	 * Same as the path variant, but the destination is held as a descriptor
	 * (a SAF document or any other caller-owned {@link FileDescriptor}). The
	 * caller keeps ownership and must keep the descriptor open until
	 * {@link #finishOutput()} returns.
	 */
	public boolean setupOutputFile(FileDescriptor fd, boolean mono, long mySampleRate) {
		synchronized (ioLock) {
			closeExistingOutput();
		failed = false;
		long maxSampleRate = 0xFFFFFFFFL / (mono ? 2L : 4L);
		if (fd == null || !fd.valid() || mySampleRate <= 0 || mySampleRate > maxSampleRate) {
			finishedWriting = true;
			return false;
		}
		this.mono = mono;
		finishedWriting = false;
		fileToWrite = "";
		this.tempFile = null;
		this.stagedCommitter = null;
		this.targetHadExistingContent = false;
		this.fd = fd;
		filesize = 0;
		outFile = null;
		try {
			outFile = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(fd)));
			outFile.write(wavHeader(mono, mySampleRate, 0));
			return true;
		} catch (IOException e) {
			e.printStackTrace();
			outFile = null;
			this.fd = null;
			finishedWriting = true;
			return false;
		}
		}
	}

	/**
	 * Stages the WAV recording in a local temporary file under {@code stagingDir}
	 * and invokes {@code committer} only after the 44-byte WAV header is finalized.
	 * This protects existing SAF targets from truncation on error or cancellation
	 * and avoids requiring positioned pwrite support on cloud SAF providers.
	 */
	public boolean setupStagedOutput(File stagingDir, boolean mono, long mySampleRate,
									 boolean targetHadExistingContent, StagedCommitter committer) {
		synchronized (ioLock) {
			closeExistingOutput();
			failed = false;
			long maxSampleRate = 0xFFFFFFFFL / (mono ? 2L : 4L);
			if (stagingDir == null || committer == null || mySampleRate <= 0 || mySampleRate > maxSampleRate) {
				finishedWriting = true;
				return false;
			}
			this.mono = mono;
			finishedWriting = false;
			this.fileToWrite = "";
			this.fd = null;
			this.stagedCommitter = committer;
			this.targetHadExistingContent = targetHadExistingContent;
			filesize = 0;
			outFile = null;
			if (!stagingDir.exists() && !stagingDir.mkdirs() && !stagingDir.isDirectory()) {
				this.stagedCommitter = null;
				finishedWriting = true;
				return false;
			}
			File tmp = null;
			try {
				tmp = File.createTempFile(".synthdeck-wav-", ".tmp", stagingDir);
				OutputStream os = new FileOutputStream(tmp);
				BufferedOutputStream bos = new BufferedOutputStream(os);
				outFile = new DataOutputStream(bos);
				outFile.write(wavHeader(mono, mySampleRate, 0));
				tempFile = tmp;
				return true;
			} catch (IOException e) {
				e.printStackTrace();
				if (outFile != null) {
					try { outFile.close(); } catch (IOException ignored) {}
					outFile = null;
				}
				if (tmp != null) tmp.delete();
				tempFile = null;
				this.stagedCommitter = null;
				finishedWriting = true;
				return false;
			}
		}
	}

	private long maxDataBytes() {
		long blockAlign = mono ? 2L : 4L;
		return ((0xFFFFFFFFL - 36L) / blockAlign) * blockAlign;
	}

	private void closeExistingOutput() {
		if (outFile != null) {
			try {
				outFile.flush();
			} catch (IOException ignored) {
			} finally {
				if (this.fd == null) {
					try { outFile.close(); } catch (IOException ignored) {}
				}
				outFile = null;
			}
		}
		if (tempFile != null) {
			tempFile.delete();
			tempFile = null;
		}
		stagedCommitter = null;
		targetHadExistingContent = false;
	}

	/** A partial recording may be kept in a new document, never over a previous local or SAF recording. */
	public boolean canKeepPartial() {
		synchronized (ioLock) {
			if (filesize <= 0) return false;
			if (stagedCommitter != null) return !targetHadExistingContent;
			return fd != null || !new File(fileToWrite).exists();
		}
	}

	/** Aborts an in-progress export without committing any staged temp file over an existing target. */
	public void abortOutput() {
		synchronized (ioLock) {
			closeExistingOutput();
			this.fd = null;
			failed = true;
			finishedWriting = true;
		}
	}

	public void finishOutput() {
		synchronized (ioLock) {
		if (outFile == null) {
			finishedWriting = true;
			return;
		}
		try {
			if (fd == null) outFile.close();
			else outFile.flush();
		} catch (IOException e) {
			failed = true;
			e.printStackTrace();
		}
		outFile = null;
		long maxData = maxDataBytes();
		if (filesize > maxData || filesize == 0) failed = true;
		long myDataSize = Math.min(filesize, maxData);
		// filesize already counts every byte written (all channels, 16 bit),
		// so multiplying by channels/bytes-per-sample again produced a header
		// that claimed 2x (stereo) or 4x (mono) the real amount of PCM data
		// and made the file unplayable past the first seconds (audit C2).
		long myChunk2Size = myDataSize;
		long myChunkSize = 36 + myChunk2Size;

		if (fd != null) {
			FileDescriptor curFd = fd;
			this.fd = null;
			// SAF output: no path to reopen, so patch the two size fields with
			// positioned writes. If the provider rejects that (rare), the file
			// keeps zero sizes but the PCM is intact; log so it is diagnosable.
			if (!failed) {
				try {
					byte[] h = wavHeader(mono, 0, (int) myDataSize);
					pwriteAll(curFd, h, 4, 4, 4);
					pwriteAll(curFd, h, 40, 4, 40);
				} catch (Exception e) {
					failed = true;
					Log.w("WavWriter", "Could not patch the WAV header on the descriptor", e);
				}
			}
			finishedWriting = true;
			return;
		}

		File staged = tempFile;
		tempFile = null;
		StagedCommitter committer = stagedCommitter;
		stagedCommitter = null;
		targetHadExistingContent = false;
		if (staged == null) {
			failed = true;
			finishedWriting = true;
			return;
		}
		if (failed) {
			staged.delete();
			finishedWriting = true;
			return;
		}
		try (RandomAccessFile raf = new RandomAccessFile(staged, "rw")) {
			raf.seek(4);
			raf.write(intToByteArray((int) myChunkSize));
			raf.seek(40);
			raf.write(intToByteArray((int) myDataSize));
		} catch (Exception e) {
			failed = true;
			staged.delete();
			e.printStackTrace();
			finishedWriting = true;
			return;
		}
		if (committer != null) {
			try {
				committer.commit(staged);
			} catch (IOException | RuntimeException e) {
				failed = true;
				Log.w("WavWriter", "Could not commit staged WAV to destination", e);
			} finally {
				staged.delete();
			}
			finishedWriting = true;
			return;
		}
		File dst = new File(fileToWrite);
		boolean moved = false;
		try {
			Os.rename(staged.getAbsolutePath(), dst.getAbsolutePath());
			moved = !staged.exists();
		} catch (Throwable ignored) {}
		if (!moved) {
			moved = staged.renameTo(dst);
		}
		if (!moved && (android.os.Build.VERSION.SDK_INT >= 26 || android.os.Build.VERSION.SDK_INT == 0)) {
			try {
				java.nio.file.Files.move(staged.toPath(), dst.toPath(),
						java.nio.file.StandardCopyOption.REPLACE_EXISTING);
				moved = true;
			} catch (Throwable ignored) {}
		}
		if (!moved) {
			failed = true;
			staged.delete();
		}
		finishedWriting = true;
		}
	}

	private static void pwriteAll(FileDescriptor fd, byte[] buf, int bufOffset, int len, long fileOffset) throws Exception {
		int done = 0;
		while (done < len) {
			int n = Os.pwrite(fd, buf, bufOffset + done, len - done, fileOffset + done);
			if (n <= 0) throw new IOException("Short WAV header write");
			done += n;
		}
	}

	public void write(byte[] data, int offset, int length) throws IOException {
		synchronized (ioLock) {
			if (outFile == null)
				throw new IOException("WavWriter is not open");
			if (data == null || offset < 0 || length < 0 || offset > data.length - length)
				throw new IOException("Invalid PCM buffer bounds");
			if (length == 0 || failed) return;
			int blockAlign = mono ? 2 : 4;
			if (length % blockAlign != 0) {
				failed = true;
				throw new IOException("Unaligned PCM write length: " + length);
			}
			long maxData = maxDataBytes();
			if (filesize >= maxData || length > maxData - filesize) {
				failed = true;
				throw new IOException("WAV 4GB limit exceeded");
			}
			try {
				outFile.write(data, offset, length);
				filesize += length;
			} catch (IOException e) {
				failed = true;
				throw e;
			}
		}
	}
}
