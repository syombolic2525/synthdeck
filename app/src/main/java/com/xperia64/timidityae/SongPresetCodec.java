package com.xperia64.timidityae;

import com.xperia64.timidityae.util.ObjectSerializer;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.zip.GZIPInputStream;

/**
 * Atomic parser and validator for legacy and current song preset files (.tcf / gzipped .tcf).
 * Validates the entire payload before returning so callers never partially mutate channel state.
 */
final class SongPresetCodec {
	static final int MAX_CHANNELS = 32;
	static final int MIN_TEMPO_COUNT = -24;
	static final int MAX_TEMPO_COUNT = 24;
	static final int MIN_KEY_OFFSET = -24;
	static final int MAX_KEY_OFFSET = 24;
	static final int MIN_MAX_VOICE = 1;
	static final int MAX_MAX_VOICE = 1024;

	static final class PresetData {
		final boolean[] custInst;
		final boolean[] custVol;
		final int[] programs;
		final int[] volumes;
		final int tempoCount;
		final int keyOffset;
		final int maxVoice;

		PresetData(boolean[] custInst, boolean[] custVol, int[] programs, int[] volumes,
				int tempoCount, int keyOffset, int maxVoice) {
			this.custInst = custInst;
			this.custVol = custVol;
			this.programs = programs;
			this.volumes = volumes;
			this.tempoCount = tempoCount;
			this.keyOffset = keyOffset;
			this.maxVoice = maxVoice;
		}
	}

	private SongPresetCodec() {}

	static int clamp(int value, int min, int max) {
		return Math.max(min, Math.min(max, value));
	}

	@SuppressWarnings("unchecked")
	static PresetData parseAndValidate(InputStream raw, int maxChannels) throws IOException {
		if (raw == null || maxChannels <= 0) return null;
		BufferedInputStream in = new BufferedInputStream(raw);
		in.mark(2);
		int b0 = in.read();
		int b1 = in.read();
		if (b0 < 0 || b1 < 0) return null;
		boolean gzip = (b0 == 0x1f && b1 == 0x8b);
		in.reset();
		try (BufferedReader reader = new BufferedReader(new InputStreamReader(
				gzip ? new GZIPInputStream(in) : in, StandardCharsets.US_ASCII))) {
			Object oCustInst = ObjectSerializer.deserialize(reader.readLine());
			Object oCustVol = ObjectSerializer.deserialize(reader.readLine());
			Object oPrograms = ObjectSerializer.deserialize(reader.readLine());
			Object oVolumes = ObjectSerializer.deserialize(reader.readLine());
			Object oNumbers = ObjectSerializer.deserialize(reader.readLine());
			if (!(oCustInst instanceof ArrayList) || !(oCustVol instanceof ArrayList)
					|| !(oPrograms instanceof ArrayList) || !(oVolumes instanceof ArrayList)
					|| !(oNumbers instanceof int[])) {
				return null;
			}
			ArrayList<?> rawCustInst = (ArrayList<?>) oCustInst;
			ArrayList<?> rawCustVol = (ArrayList<?>) oCustVol;
			ArrayList<?> rawPrograms = (ArrayList<?>) oPrograms;
			ArrayList<?> rawVolumes = (ArrayList<?>) oVolumes;
			int[] numbers = (int[]) oNumbers;

			int size = rawCustInst.size();
			if (numbers.length < 3 || size > MAX_CHANNELS
					|| size != rawCustVol.size()
					|| size != rawPrograms.size()
					|| size != rawVolumes.size()) {
				return null;
			}
			int chLimit = Math.min(size, maxChannels);
			boolean[] custInst = new boolean[chLimit];
			boolean[] custVol = new boolean[chLimit];
			int[] programs = new int[chLimit];
			int[] volumes = new int[chLimit];
			for (int i = 0; i < chLimit; i++) {
				Object ci = rawCustInst.get(i);
				Object cv = rawCustVol.get(i);
				Object pr = rawPrograms.get(i);
				Object vo = rawVolumes.get(i);
				if (!(ci instanceof Boolean) || !(cv instanceof Boolean)
						|| !(pr instanceof Integer) || !(vo instanceof Integer)) {
					return null;
				}
				custInst[i] = (Boolean) ci;
				custVol[i] = (Boolean) cv;
				programs[i] = clamp((Integer) pr, 0, 127);
				volumes[i] = clamp((Integer) vo, 0, 127);
			}
			int tempoCount = clamp(numbers[0], MIN_TEMPO_COUNT, MAX_TEMPO_COUNT);
			int keyOffset = clamp(numbers[1], MIN_KEY_OFFSET, MAX_KEY_OFFSET);
			int maxVoice = clamp(numbers[2], MIN_MAX_VOICE, MAX_MAX_VOICE);
			return new PresetData(custInst, custVol, programs, volumes, tempoCount, keyOffset, maxVoice);
		} catch (ClassCastException | IllegalArgumentException e) {
			return null;
		}
	}
}
