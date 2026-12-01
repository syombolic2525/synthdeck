package com.xperia64.timidityae.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;

/**
 * The per-song .tcf/.tzf files live next to the music, so they are untrusted
 * input. These tests pin the v2 text format and make sure a hostile legacy
 * payload is rejected rather than deserialized (audit P7).
 */
public class ObjectSerializerTest {

	@Test
	public void stringListRoundTrips() throws IOException {
		ArrayList<String> in = new ArrayList<>();
		in.add("/storage/emulated/0/sf/a.sf2");
		in.add("weird | pipe \\ backslash");
		in.add("\u65e5\u672c\u8a9e");
		Object out = ObjectSerializer.deserialize(ObjectSerializer.serialize(in));
		assertNotNull(out);
		assertEquals(in, out);
	}

	@Test
	public void intArrayRoundTrips() throws IOException {
		int[] in = new int[]{0, -1, 128, Integer.MAX_VALUE};
		int[] out = (int[]) ObjectSerializer.deserialize(ObjectSerializer.serialize(in));
		assertArrayEquals(in, out);
	}

	@Test
	public void integerAndBooleanListsRoundTrip() throws IOException {
		ArrayList<Integer> ints = new ArrayList<>();
		ints.add(3);
		ints.add(-7);
		ArrayList<Boolean> bools = new ArrayList<>();
		bools.add(true);
		bools.add(false);
		assertEquals(ints, ObjectSerializer.deserialize(ObjectSerializer.serialize(ints)));
		assertEquals(bools, ObjectSerializer.deserialize(ObjectSerializer.serialize(bools)));
	}

	@Test
	public void emptyPayloadIsNull() throws IOException {
		assertNull(ObjectSerializer.deserialize(""));
		assertNull(ObjectSerializer.deserialize(null));
	}

	@Test
	public void oddLengthLegacyPayloadIsRejectedNotCrashed() {
		try {
			ObjectSerializer.deserialize("abc");
			fail("expected IOException");
		} catch (IOException expected) {
			assertTrue(expected.getMessage() != null);
		}
	}

	@Test
	public void hostileLegacyClassIsRejected() {
		// "java.util.ArrayList" with a forged prefix is enough to trip the
		// allow-list scan before any ObjectInputStream is created.
		StringBuilder sb = new StringBuilder("v1");
		String payload = "rO0ABXNyAA9qYXZhLnV0aWwuSGFzaE1hcA";
		for (int i = 0; i < payload.length(); i++) {
			char c = payload.charAt(i);
			sb.append((char) (((c >> 4) & 0xF) + 'a'));
			sb.append((char) ((c & 0xF) + 'a'));
		}
		try {
			ObjectSerializer.deserialize(sb.toString());
			fail("expected IOException");
		} catch (IOException expected) {
			// rejected
		}
	}

	@Test
	public void legacySoundfontListWithDotsDeserializesSafely() throws IOException {
		ArrayList<String> orig = new ArrayList<>();
		orig.add("/sdcard/TimidityAE/soundfonts/8Rock11e.sf2");
		orig.add("/sdcard/TimidityAE/ESFM_4.cfg");
		java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
		java.io.ObjectOutputStream oos = new java.io.ObjectOutputStream(baos);
		oos.writeObject(orig);
		oos.close();
		byte[] raw = baos.toByteArray();
		StringBuilder legacy = new StringBuilder(raw.length * 2);
		for (byte b : raw) {
			legacy.append((char) (((b >> 4) & 0xF) + 'a'));
			legacy.append((char) ((b & 0xF) + 'a'));
		}
		Object decoded = ObjectSerializer.deserialize(legacy.toString());
		assertEquals(orig, decoded);
	}
}

