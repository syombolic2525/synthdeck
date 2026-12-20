package com.xperia64.timidityae.gui;

import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class AudioTapTest {

	@Before
	public void enableTap() {
		AudioTap.setEnabled(false);
		AudioTap.setEnabled(true);
	}

	@After
	public void disableTap() {
		AudioTap.setEnabled(false);
	}

	@Test
	public void accumulatesFluidSynthSizedShortBlocks() {
		short[] block = new short[1024 * 2]; // 1024 stereo frames
		for (int i = 0; i < block.length; i += 2) {
			short v = (short) (Math.sin(i * 0.05) * 16000);
			block[i] = v;
			block[i + 1] = v;
		}
		float[] out = new float[AudioTap.FFT_SIZE];
		AudioTap.feedShorts(block, block.length, 2);
		assertTrue("1024-frame FluidSynth block should immediately populate ring tail", AudioTap.take(out));
		float peak = 0f;
		for (int i = 1024; i < AudioTap.FFT_SIZE; i++) peak = Math.max(peak, Math.abs(out[i]));
		assertTrue("Expected non-zero audio energy in newest 1024 frames", peak > 0.1f);
	}

	@Test
	public void handlesMonoByteStreamWithoutSkippingSamples() {
		byte[] pcm = new byte[AudioTap.FFT_SIZE * 2]; // 2048 mono 16-bit samples
		for (int i = 0; i < AudioTap.FFT_SIZE; i++) {
			short v = 16384;
			pcm[i * 2] = (byte) (v & 0xFF);
			pcm[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
		}
		AudioTap.feed(pcm, pcm.length, true);
		float[] out = new float[AudioTap.FFT_SIZE];
		assertTrue(AudioTap.take(out));
		assertTrue(out[0] > 0.45f && out[AudioTap.FFT_SIZE - 1] > 0.45f);
	}

	@Test
	public void accumulatesFloat32StereoBlocksAndClampsOvers() {
		float[] block = new float[1024 * 2];
		for (int i = 0; i < block.length; i += 2) {
			block[i] = 0.75f;
			block[i + 1] = -0.25f;
		}
		block[0] = 1.5f;
		block[1] = -1.5f; block[2] = 1.5f; block[3] = 1.5f; block[4] = -1.5f; block[5] = -1.5f;
		AudioTap.append(block, 0, block.length, 2);
		float[] out = new float[AudioTap.FFT_SIZE];
		assertTrue(AudioTap.take(out));
		assertTrue(Math.abs(out[AudioTap.FFT_SIZE - 1024]) <= 1.0f); assertTrue(out[AudioTap.FFT_SIZE - 1023] >= 0.99f && out[AudioTap.FFT_SIZE - 1023] <= 1.0f); assertTrue(out[AudioTap.FFT_SIZE - 1022] <= -0.99f && out[AudioTap.FFT_SIZE - 1022] >= -1.0f); assertTrue(out[AudioTap.FFT_SIZE - 1] > 0.2f && out[AudioTap.FFT_SIZE - 1] < 0.3f);
	}

	@Test
	public void handlesNaNInfAndNullBuffersSafely() {
		AudioTap.append((float[]) null, 0, 10, 2);
		AudioTap.append((short[]) null, 0, 10, 2);
		AudioTap.append((byte[]) null, 0, 10, 2);
		AudioTap.recordVoices(null);
		AudioTap.voicesAt(0L, null);
		float[] bad = new float[1024 * 2];
		bad[0] = Float.NaN;
		bad[1] = Float.POSITIVE_INFINITY;
		bad[2] = Float.NEGATIVE_INFINITY;
		bad[3] = 0.5f;
		AudioTap.append(bad, 0, bad.length, 0);
		float[] out = new float[AudioTap.FFT_SIZE];
		assertTrue(AudioTap.take(out));
		for (float v : out) {
			assertTrue("Expected finite output", Float.isFinite(v));
		}
	}
}
