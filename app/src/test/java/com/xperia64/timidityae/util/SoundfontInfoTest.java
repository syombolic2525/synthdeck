package com.xperia64.timidityae.util;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * The library picker labels every SoundFont with its preset count, so the
 * header walk has to be right for real SF2s, tolerant of junk, and cheap.
 */
public class SoundfontInfoTest {

	@Test
	public void countsPresetsInMinimalSf2() {
		assertEquals(2, SoundfontInfo.countSf2Presets(new ByteArrayInputStream(sf2(3))));
		assertEquals(127, SoundfontInfo.countSf2Presets(new ByteArrayInputStream(sf2(128))));
	}

	@Test
	public void rejectsNonSf2Streams() {
		byte[] junk = "OggS and then some ogg data".getBytes(StandardCharsets.US_ASCII);
		assertEquals(SoundfontInfo.UNKNOWN,
				SoundfontInfo.countSf2Presets(new ByteArrayInputStream(junk)));
		assertEquals(SoundfontInfo.UNKNOWN, SoundfontInfo.countSf2Presets(new ByteArrayInputStream(new byte[0])));
	}

	@Test
	public void truncatedPhdrIsUnknownNotAWrongNumber() {
		byte[] full = sf2(4);
		// Cut inside the phdr chunk header (RIFF 12 + LIST 8 + "pdta" 4 = 24).
		byte[] cut = new byte[30];
		System.arraycopy(full, 0, cut, 0, cut.length);
		assertEquals(SoundfontInfo.UNKNOWN, SoundfontInfo.countSf2Presets(new ByteArrayInputStream(cut)));
	}

	@Test
	public void countsCfgFontDirectives() {
		String cfg = "# ESFM bank map\n"
				+ "bank 0\n"
				+ "    0 %font ESFM.SF2 0 0\n"
				+ "    1 %font \u97f3\u6e90.SF2 0 1\n"
				+ "# %font commented-out.sf2 0 2\n"
				+ "%font plain.sf2 0 3\n"
				+ "soundfont \"other.sf2\"\n";
		byte[] bytes = cfg.getBytes(StandardCharsets.UTF_8);
		assertEquals(3, SoundfontInfo.countCfgFonts(bytes, bytes.length));
	}

	@Test
	public void emptyCfgIsUnknown() {
		byte[] bytes = "# nothing here\n".getBytes(StandardCharsets.UTF_8);
		assertEquals(SoundfontInfo.UNKNOWN, SoundfontInfo.countCfgFonts(bytes, bytes.length));
	}

	@Test
	public void handlesNullStreamAndShortListChunk() {
		assertEquals(SoundfontInfo.UNKNOWN, SoundfontInfo.countSf2Presets((java.io.InputStream) null));
		assertEquals(0, SoundfontInfo.listSf2Presets((java.io.InputStream) null).size());
		ByteArrayOutputStream malformed = new ByteArrayOutputStream();
		ascii(malformed, "RIFF");
		le32(malformed, 16);
		ascii(malformed, "sfbk");
		ascii(malformed, "LIST");
		le32(malformed, 2); // < 4 bytes: must not underflow size - 4
		ascii(malformed, "INFO");
		byte[] bytes = malformed.toByteArray();
		assertEquals(SoundfontInfo.UNKNOWN, SoundfontInfo.countSf2Presets(new ByteArrayInputStream(bytes)));
		assertEquals(0, SoundfontInfo.listSf2Presets(new ByteArrayInputStream(bytes)).size());
	}

	/** RIFF/sfbk/LIST pdta/phdr with {@code records} 38-byte PHDR entries. */
	private static byte[] sf2(int records) {
		ByteArrayOutputStream phdr = new ByteArrayOutputStream();
		for (int i = 0; i < records * 38; i++) phdr.write(0);
		byte[] phdrBytes = phdr.toByteArray();
		ByteArrayOutputStream pdta = new ByteArrayOutputStream();
		ascii(pdta, "phdr");
		le32(pdta, phdrBytes.length);
		pdta.write(phdrBytes, 0, phdrBytes.length);
		if ((phdrBytes.length & 1) != 0) pdta.write(0);
		byte[] pdtaBytes = pdta.toByteArray();
		ByteArrayOutputStream list = new ByteArrayOutputStream();
		ascii(list, "LIST");
		le32(list, pdtaBytes.length + 4);
		ascii(list, "pdta");
		list.write(pdtaBytes, 0, pdtaBytes.length);
		byte[] listBytes = list.toByteArray();
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ascii(out, "RIFF");
		le32(out, listBytes.length + 4);
		ascii(out, "sfbk");
		out.write(listBytes, 0, listBytes.length);
		return out.toByteArray();
	}

	private static void ascii(ByteArrayOutputStream out, String s) {
		byte[] b = s.getBytes(StandardCharsets.US_ASCII);
		out.write(b, 0, b.length);
	}

	private static void le32(ByteArrayOutputStream out, int v) {
		out.write(v & 0xFF);
		out.write((v >>> 8) & 0xFF);
		out.write((v >>> 16) & 0xFF);
		out.write((v >>> 24) & 0xFF);
	}
}
