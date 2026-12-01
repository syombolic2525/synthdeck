package com.xperia64.timidityae.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * SF3 is an SF2 container whose `smpl` chunk holds Ogg Vorbis instead of PCM.
 * The library therefore has to list and describe it exactly like SF2; only
 * the decoding differs, and that happens in the FluidSynth backend.
 */
public class Sf3ContainerTest {

	@Test
	public void libraryAcceptsSf3Names() {
		assertTrue(SoundfontVault.isSupportedName("Piano.sf3"));
		assertTrue(SoundfontVault.isSupportedName("PIANO.SF3"));
		assertEquals("sf3", SoundfontVault.extensionOf("Piano.SF3"));
		assertFalse(SoundfontVault.isCfgName("Piano.sf3"));
	}

	/**
	 * A compressed sdta list sits in front of pdta in a real SF3, so this is
	 * the layout the header walk actually meets: skip the Ogg blob, then count
	 * the PHDR records.
	 */
	@Test
	public void presetWalkSkipsCompressedSampleData() {
		byte[] ogg = "OggS\u0000\u0002fake vorbis payload".getBytes(StandardCharsets.ISO_8859_1);
		ByteArrayOutputStream smpl = new ByteArrayOutputStream();
		ascii(smpl, "smpl");
		le32(smpl, ogg.length);
		smpl.write(ogg, 0, ogg.length);
		if ((ogg.length & 1) != 0) smpl.write(0); // RIFF chunks pad to even length
		byte[] sdta = list("sdta", smpl.toByteArray());

		byte[] phdr = new byte[38 * 4]; // 3 presets + terminator
		ByteArrayOutputStream pdtaBody = new ByteArrayOutputStream();
		ascii(pdtaBody, "phdr");
		le32(pdtaBody, phdr.length);
		pdtaBody.write(phdr, 0, phdr.length);
		byte[] pdta = list("pdta", pdtaBody.toByteArray());

		ByteArrayOutputStream body = new ByteArrayOutputStream();
		body.write(sdta, 0, sdta.length);
		body.write(pdta, 0, pdta.length);
		byte[] riff = riff("sfbk", body.toByteArray());

		assertEquals(3, SoundfontInfo.countSf2Presets(new ByteArrayInputStream(riff)));
	}

	/** RIFF/<type>/<body>. */
	private static byte[] riff(String type, byte[] body) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ascii(out, "RIFF");
		le32(out, body.length + 4);
		ascii(out, type);
		out.write(body, 0, body.length);
		return out.toByteArray();
	}

	/** LIST/<type>/<body>. */
	private static byte[] list(String type, byte[] body) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ascii(out, "LIST");
		le32(out, body.length + 4);
		ascii(out, type);
		out.write(body, 0, body.length);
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
