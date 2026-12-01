package com.xperia64.timidityae.synth;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

public class MidiEventParserTest {

	private final List<int[]> events = new ArrayList<>();
	private final MidiEventParser parser = new MidiEventParser(
			new MidiEventParser.Sink() {
				@Override
				public void onChannelMessage(int status, int data1, int data2) {
					events.add(new int[]{status, data1, data2});
				}
			});

	private void feed(int... bytes) {
		byte[] buf = new byte[bytes.length];
		for (int i = 0; i < bytes.length; i++) buf[i] = (byte) bytes[i];
		parser.feed(buf, 0, buf.length);
	}

	@Test
	public void runningStatusRepeatsNotes() {
		feed(0x90, 60, 100, 62, 101, 64, 102);
		assertEquals(3, events.size());
		assertArrayEquals(new int[]{0x90, 60, 100}, events.get(0));
		assertArrayEquals(new int[]{0x90, 62, 101}, events.get(1));
		assertArrayEquals(new int[]{0x90, 64, 102}, events.get(2));
	}

	@Test
	public void noteOffAndReleaseVelocity() {
		feed(0x80, 60, 64);
		assertEquals(1, events.size());
		assertArrayEquals(new int[]{0x80, 60, 64}, events.get(0));
	}

	@Test
	public void oneDataByteMessagesEmitImmediately() {
		feed(0xC3, 42, 0xD3, 7);
		assertEquals(2, events.size());
		assertArrayEquals(new int[]{0xC3, 42, 0}, events.get(0));
		assertArrayEquals(new int[]{0xD3, 7, 0}, events.get(1));
	}

	@Test
	public void realtimeBytesAreSkippedEverywhere() {
		feed(0x90, 0xF8, 60, 0xFE, 100, 0xFA);
		assertEquals(1, events.size());
		assertArrayEquals(new int[]{0x90, 60, 100}, events.get(0));
	}

	@Test
	public void sysexDoesNotDesynchroniseTheStream() {
		feed(0xF0, 0x7E, 0x01, 0x02, 0xF7, 0x90, 72, 33);
		assertEquals(1, events.size());
		assertArrayEquals(new int[]{0x90, 72, 33}, events.get(0));
	}

	@Test
	public void messageSplitAcrossCallbacksIsJoined() {
		feed(0x90, 60);
		assertEquals(0, events.size());
		feed(99);
		assertEquals(1, events.size());
		assertArrayEquals(new int[]{0x90, 60, 99}, events.get(0));
	}

	@Test
	public void pitchBendKeepsBothDataBytes() {
		feed(0xE1, 0x00, 0x40);
		assertEquals(1, events.size());
		assertArrayEquals(new int[]{0xE1, 0x00, 0x40}, events.get(0));
	}

	@Test
	public void resetDropsRunningStatus() {
		feed(0x90, 60, 100);
		parser.reset();
		feed(62, 101);
		assertEquals(1, events.size());
	}

	@Test
	public void unterminatedSysexEndsOnChannelStatusByte() {
		feed(0xF0, 0x7E, 0x01, 0x90, 64, 110);
		assertEquals(1, events.size());
		assertArrayEquals(new int[]{0x90, 64, 110}, events.get(0));
	}
}
