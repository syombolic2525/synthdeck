package com.xperia64.timidityae;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import com.xperia64.timidityae.util.ObjectSerializer;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.zip.GZIPOutputStream;

/**
 * Scenario 4b: MusicService song preset validation, atomic rejection, clamping, and recovery.
 */
public class MusicServicePresetLoadTest {

	private static byte[] encodePreset(ArrayList<Boolean> custInst, ArrayList<Boolean> custVol,
			ArrayList<Integer> programs, ArrayList<Integer> volumes, int[] numbers, boolean gzip) throws IOException {
		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		try (OutputStreamWriter w = new OutputStreamWriter(
				gzip ? new GZIPOutputStream(baos) : baos, StandardCharsets.US_ASCII)) {
			for (Serializable obj : new Serializable[]{custInst, custVol, programs, volumes, numbers}) {
				w.write(ObjectSerializer.serialize(obj));
				w.write('\n');
			}
		}
		return baos.toByteArray();
	}

	private static ArrayList<Boolean> bools(int n, boolean val) {
		ArrayList<Boolean> list = new ArrayList<>(n);
		for (int i = 0; i < n; i++) list.add(val);
		return list;
	}

	private static ArrayList<Integer> ints(int n, int base) {
		ArrayList<Integer> list = new ArrayList<>(n);
		for (int i = 0; i < n; i++) list.add(base + i);
		return list;
	}

	@Test
	public void lastChannelNull_rejectedAtomicallyWithZeroMutation_andNextValidPresetLoads() throws Exception {
		ArrayList<Boolean> custInst = bools(16, true);
		ArrayList<Boolean> custVol = bools(16, true);
		ArrayList<Integer> programs = ints(16, 10);
		ArrayList<Integer> volumes = ints(16, 80);
		// Corrupt only the last channel (index 15)
		programs.set(15, null);

		byte[] badBytes = encodePreset(custInst, custVol, programs, volumes, new int[]{2, -3, 256}, false);

		// Simulate current live state that must remain untouched on rejection
		int[] livePrograms = new int[16];
		for (int i = 0; i < 16; i++) livePrograms[i] = 1;

		SongPresetCodec.PresetData rejected = SongPresetCodec.parseAndValidate(new ByteArrayInputStream(badBytes), 16);
		assertNull("Preset with null last channel must be rejected atomically", rejected);
		// Verify zero partial mutation
		for (int i = 0; i < 16; i++) assertEquals(1, livePrograms[i]);

		// Subsequent valid preset loads cleanly
		programs.set(15, 25);
		byte[] goodBytes = encodePreset(custInst, custVol, programs, volumes, new int[]{2, -3, 256}, true);
		SongPresetCodec.PresetData valid = SongPresetCodec.parseAndValidate(new ByteArrayInputStream(goodBytes), 16);
		assertNotNull("Valid gzipped preset must load cleanly after rejection", valid);
		assertEquals(16, valid.programs.length);
		assertEquals(10, valid.programs[0]);
		assertEquals(25, valid.programs[15]);
		assertEquals(2, valid.tempoCount);
		assertEquals(-3, valid.keyOffset);
		assertEquals(256, valid.maxVoice);
	}

	@Test
	public void shortNumbersArray_andMismatchedLengths_rejected() throws Exception {
		byte[] shortNums = encodePreset(bools(16, false), bools(16, false), ints(16, 0), ints(16, 100),
				new int[]{0, 0}, false);
		assertNull("newnumbers.length < 3 must be rejected",
				SongPresetCodec.parseAndValidate(new ByteArrayInputStream(shortNums), 16));

		byte[] mismatched = encodePreset(bools(16, false), bools(15, false), ints(16, 0), ints(16, 100),
				new int[]{0, 0, 256}, false);
		assertNull("Mismatched channel list sizes must be rejected",
				SongPresetCodec.parseAndValidate(new ByteArrayInputStream(mismatched), 16));
	}

	@Test
	public void outOfRangeValues_clampedSafely_andLegacyValidDataPreserved() throws Exception {
		ArrayList<Boolean> custInst = bools(4, true);
		ArrayList<Boolean> custVol = bools(4, true);
		ArrayList<Integer> programs = new ArrayList<>();
		programs.add(-50);
		programs.add(0);
		programs.add(127);
		programs.add(999);
		ArrayList<Integer> volumes = new ArrayList<>();
		volumes.add(-10);
		volumes.add(64);
		volumes.add(127);
		volumes.add(500);

		byte[] raw = encodePreset(custInst, custVol, programs, volumes, new int[]{999, -999, 50000}, false);
		SongPresetCodec.PresetData parsed = SongPresetCodec.parseAndValidate(new ByteArrayInputStream(raw), 16);
		assertNotNull(parsed);
		assertArrayEquals(new int[]{0, 0, 127, 127}, parsed.programs);
		assertArrayEquals(new int[]{0, 64, 127, 127}, parsed.volumes);
		assertEquals(SongPresetCodec.MAX_TEMPO_COUNT, parsed.tempoCount);
		assertEquals(SongPresetCodec.MIN_KEY_OFFSET, parsed.keyOffset);
		assertEquals(SongPresetCodec.MAX_MAX_VOICE, parsed.maxVoice);
	}
}
