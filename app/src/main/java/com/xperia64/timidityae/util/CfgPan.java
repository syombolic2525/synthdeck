package com.xperia64.timidityae.util;

/** Pan conversion shared by the CFG picker, FluidSynth and mixer export. */
public final class CfgPan {
	private CfgPan() {}

	/** Match the integer conversion in TiMidity++ timidity.c, including center. */
	public static int parse(String value) {
		if ("left".equalsIgnoreCase(value)) return 0;
		if ("center".equalsIgnoreCase(value)) return 64;
		if ("right".equalsIgnoreCase(value)) return 127;
		try {
			int pan = Integer.parseInt(value);
			if (pan < -100 || pan > 100) return -1;
			return pan == 0 ? 64 : (pan + 100) * 100 / 157;
		} catch (NumberFormatException invalid) {
			return -1;
		}
	}

	/** Choose the first CFG value mapping back to this MIDI pan, with 0 for center. */
	public static int fromMidi(int pan) {
		if (pan == 64) return 0;
		return (Math.max(0, Math.min(127, pan)) * 157 + 99) / 100 - 100;
	}
}
