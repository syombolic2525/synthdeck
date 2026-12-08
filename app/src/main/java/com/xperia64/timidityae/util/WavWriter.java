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
import java.io.OutputStream;
import java.io.RandomAccessFile;

public class WavWriter {
	//private boolean writeToFile = false;
	private long filesize = 0;
	private String fileToWrite = "";
	/**
	 * Non-null when the destination is a SAF document: the bytes go through
	 * this descriptor and the two size fields of the header are patched with
	 * pwrite instead of reopening a path (SAF paths are not writable files).
	 */
	private FileDescriptor fd = null;
	public volatile boolean finishedWriting = false;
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

	/**
	 * Builds the 44-byte PCM header. Both size fields are left at zero and are
	 * patched when the data is complete, so a crash leaves a file the player
	 * can still scan instead of one with a bogus length.
	 */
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
		//this.sampleRate = sampleRate;
		this.mono = mono;
		finishedWriting = false;
		fileToWrite = filename;
		this.fd = null;
		filesize = 0;
		outFile = null;
		try {
			OutputStream os;
			os = new FileOutputStream(new File(fileToWrite));
			BufferedOutputStream bos = new BufferedOutputStream(os);
			outFile = new DataOutputStream(bos);
			outFile.write(wavHeader(mono, mySampleRate, 0));
			return true;
		} catch (IOException e) {
			e.printStackTrace();
			if (outFile != null) {
				try {
					outFile.close();
				} catch (IOException ignored) {}
				outFile = null;
			}
			finishedWriting = true;
			return false;
		}
	}

	/**
	 * Same as the path variant, but the destination is held as a descriptor
	 * (a SAF document or any other caller-owned {@link FileDescriptor}). The
	 * caller keeps ownership and must keep the descriptor open until
	 * {@link #finishOutput()} returns.
	 */
	public boolean setupOutputFile(FileDescriptor fd, boolean mono, long mySampleRate) {
		this.mono = mono;
		finishedWriting = false;
		fileToWrite = "";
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

	public void finishOutput() {
		if (outFile == null) {
			finishedWriting = true;
			return;
		}
		try {
			outFile.flush();
			// A descriptor-backed stream must stay open until the header patch
			// below runs: closing the stream closes the descriptor, and every
			// pwrite afterwards fails with EBADF. The caller owns the
			// descriptor (JNIHandler closes the ParcelFileDescriptor), so only
			// a flush is needed here before patching.
			if (fd == null)
				outFile.close();
		} catch (IOException e1) {
			e1.printStackTrace();
		}
		outFile = null;
		finishedWriting = true;
		long myDataSize = filesize; // this changes
		// filesize already counts every byte written (all channels, 16 bit),
		// so multiplying by channels/bytes-per-sample again produced a header
		// that claimed 2x (stereo) or 4x (mono) the real amount of PCM data
		// and made the file unplayable past the first seconds (audit C2).
		long myChunk2Size = myDataSize;
		long myChunkSize = 36 + myChunk2Size;

		if (fd != null) {
			// SAF output: no path to reopen, so patch the two size fields with
			// positioned writes. If the provider rejects that (rare), the file
			// keeps zero sizes but the PCM is intact; log so it is diagnosable.
			try {
				byte[] h = wavHeader(mono, 0, (int) myDataSize);
				Os.pwrite(fd, h, 4, 4, 4);
				Os.pwrite(fd, h, 40, 4, 40);
			} catch (Exception e) {
				Log.w("WavWriter", "Could not patch the WAV header on the descriptor", e);
			}
			return;
		}

		try (RandomAccessFile raf = new RandomAccessFile(fileToWrite, "rw")) {
			raf.seek(4);
			raf.write(intToByteArray((int) myChunkSize));
			raf.seek(40);
			raf.write(intToByteArray((int) myDataSize));
		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	public void write(byte[] data, int offset, int length) throws IOException {
		if (outFile == null)
			throw new IOException("WavWriter is not open");
		filesize += length;
		outFile.write(data, offset, length);
	}
}
