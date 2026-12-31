package com.xperia64.timidityae.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;

/**
 * The 44-byte header is shared by the path writer and the SAF descriptor
 * writer. A wrong field here produces a WAV that plays for two seconds and
 * then stops, which is exactly the bug fixed in audit C2.
 */
public class WavWriterHeaderTest {
	@Test
	public void onlyReadableEofConfirmsAnEmptyPlaceholder() throws Exception {
		assertFalse(WavSaver.confirmedEmpty(null));
		assertFalse(WavSaver.confirmedEmpty(new ByteArrayInputStream(new byte[]{0})));
		org.junit.Assert.assertTrue(WavSaver.confirmedEmpty(new ByteArrayInputStream(new byte[0])));
	}

	@Test
	public void readBackRequiresACompleteFrameAndHandlesShortReads() throws Exception {
		for (boolean mono : new boolean[]{false, true}) {
			int frameSize = mono ? 2 : 4;
			byte[] header = WavWriter.wavHeader(mono, 48000, frameSize);
			byte[] wav = Arrays.copyOf(header, 44 + frameSize);
			assertFalse(WavWriter.hasExportedFrame(new ByteArrayInputStream(wav, 0, wav.length - 1)));
			org.junit.Assert.assertTrue(WavWriter.hasExportedFrame(new ByteArrayInputStream(wav) {
				@Override public synchronized int read(byte[] b, int off, int len) {
					return super.read(b, off, Math.min(len, 1));
				}
			}));
		}
	}

	@Test(expected = IOException.class)
	public void unreadableBatchResultIsNotAnEmptyFile() throws Exception {
		WavWriter.hasExportedFrame(null);
	}

	@Test
	public void unavailableDestinationIsProtectedOnCancellation() {
		boolean protect = WavSaver.hasDocumentContent(null, null);
		assertFalse(WavSaver.shouldDeleteCancelledSafDocument(protect, false, false));
	}

	@Test
	public void rejectsTruncatedAndInconsistentExportHeaders() {
		assertFalse(WavWriter.isValidWavHeader(new byte[8], 44));
		byte[] hdr = WavWriter.wavHeader(false, 44100, 8);
		assertFalse(WavWriter.isValidWavHeader(hdr, 48));
		hdr[32] = 2;
		assertFalse(WavWriter.isValidWavHeader(hdr, hdr.length));
		hdr[32] = 4;
		hdr[40] = 4;
		assertFalse(WavWriter.isValidWavHeader(hdr, hdr.length));
		assertFalse(WavWriter.isValidWavHeader(WavWriter.wavHeader(false, 44100, 2), 44));
		org.junit.Assert.assertTrue(WavWriter.isValidWavHeader(WavWriter.wavHeader(false, 44100, 0xffffffd8), 44));
	}

	@Test
	public void failedWriteSurvivesFinalizationAndResetsForNextFile() throws Exception {
		java.io.File file = java.io.File.createTempFile("wav-test", ".wav");
		try {
			WavWriter writer = new WavWriter();
			org.junit.Assert.assertTrue(writer.setupOutputFile(file.getPath(), false, 44100));
			writer.write(new byte[8], 0, 8);
			java.lang.reflect.Field stream = WavWriter.class.getDeclaredField("outFile");
			stream.setAccessible(true);
			((java.io.DataOutputStream) stream.get(writer)).close();
			try {
				writer.write(new byte[16384], 0, 16384);
				org.junit.Assert.fail("closed stream accepted PCM");
			} catch (java.io.IOException expected) {}
			writer.finishOutput();
			org.junit.Assert.assertTrue(writer.hasFailed());
			org.junit.Assert.assertTrue(writer.setupOutputFile(file.getPath(), false, 44100));
			writer.write(new byte[8], 0, 8);
			writer.finishOutput();
			assertFalse(writer.hasFailed());
			assertEquals(52, file.length());
		} finally {
			file.delete();
		}
	}

	private static int le32(byte[] h, int at) {
		return (h[at] & 0xFF) | ((h[at + 1] & 0xFF) << 8)
				| ((h[at + 2] & 0xFF) << 16) | ((h[at + 3] & 0xFF) << 24);
	}

	private static int le16(byte[] h, int at) {
		return (h[at] & 0xFF) | ((h[at + 1] & 0xFF) << 8);
	}

	private static String ascii(byte[] h, int at, int len) {
		return new String(h, at, len, java.nio.charset.StandardCharsets.US_ASCII);
	}

	@Test
	public void stereoHeaderHasThePublishedFieldValues() {
		byte[] h = WavWriter.wavHeader(false, 48000, 0);
		assertEquals(44, h.length);
		assertEquals("RIFF", ascii(h, 0, 4));
		assertEquals(36, le32(h, 4));
		assertEquals("WAVE", ascii(h, 8, 4));
		assertEquals("fmt ", ascii(h, 12, 4));
		assertEquals(16, le32(h, 16));
		assertEquals(1, le16(h, 20));
		assertEquals(2, le16(h, 22));
		assertEquals(48000, le32(h, 24));
		assertEquals(192000, le32(h, 28));
		assertEquals(4, le16(h, 32));
		assertEquals(16, le16(h, 34));
		assertEquals("data", ascii(h, 36, 4));
		assertEquals(0, le32(h, 40));
	}

	@Test
	public void monoHeaderUsesHalfTheByteRate() {
		byte[] h = WavWriter.wavHeader(true, 22050, 1000);
		assertEquals(1, le16(h, 22));
		assertEquals(44100, le32(h, 28));
		assertEquals(2, le16(h, 32));
		assertEquals(1036, le32(h, 4));
		assertEquals(1000, le32(h, 40));
	}

	@Test
	public void sizesStartAtZeroUntilTheWriterPatchesThem() {
		byte[] h = WavWriter.wavHeader(false, 44100, 0);
		assertFalse(le32(h, 40) != 0);
	}

	@Test
	public void concurrentWriteAndAbortNeverThrowNonIoExceptions() throws Exception {
		java.io.File file = java.io.File.createTempFile("wav-race", ".wav");
		try {
			final java.util.concurrent.atomic.AtomicReference<Throwable> unexpected =
					new java.util.concurrent.atomic.AtomicReference<>();
			final byte[] pcm = new byte[4096];
			for (int round = 0; round < 30 && unexpected.get() == null; round++) {
				final WavWriter writer = new WavWriter();
				org.junit.Assert.assertTrue(writer.setupOutputFile(file.getPath(), false, 48000));
				Thread writeThread = new Thread(() -> {
					for (int i = 0; i < 64; i++) {
						try {
							writer.write(pcm, 0, pcm.length);
						} catch (java.io.IOException expected) {
							break;
						} catch (Throwable t) {
							unexpected.compareAndSet(null, t);
							break;
						}
					}
				});
				Thread abortThread = new Thread(() -> {
					try {
						if ((System.nanoTime() & 1L) == 0L) Thread.yield();
						writer.abortOutput();
					} catch (Throwable t) {
						unexpected.compareAndSet(null, t);
					}
				});
				writeThread.start();
				abortThread.start();
				writeThread.join();
				abortThread.join();
			}
			if (unexpected.get() != null) {
				throw new AssertionError("Unexpected exception during concurrent write/abort", unexpected.get());
			}
		} finally {
			file.delete();
		}
	}
}
