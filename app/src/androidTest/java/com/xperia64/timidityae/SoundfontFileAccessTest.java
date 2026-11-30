package com.xperia64.timidityae;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.xperia64.timidityae.util.SettingsStorage;
import com.xperia64.timidityae.util.SoundfontInfo;
import com.xperia64.timidityae.util.SoundfontVault;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Real device file IO for the SoundFont path, using the kind of Japanese
 * folder/file names the acceptance library lives in. This is the on-device
 * counterpart of SoundfontInfoTest/SoundfontVaultCfgTest.
 */
@RunWith(AndroidJUnit4.class)
public class SoundfontFileAccessTest {

	@Test
	public void readsSf2AndCfgFromAJapaneseDirectory() throws Exception {
		Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
		File dir = new File(ctx.getCacheDir(), "新しいフォルダー");
		assertTrue(dir.isDirectory() || dir.mkdirs());
		File sf2 = new File(dir, "テスト音源.SF2");
		File cfg = new File(dir, "テスト音源.cfg");
		// The trailing PHDR record is a terminator, so 3 records = 2 presets.
		write(sf2, sf2(3));
		write(cfg, "# bank map\nbank 0\n    0 %font テスト音源.SF2 0 0\n"
				.getBytes(StandardCharsets.UTF_8));

		assertEquals(2, SoundfontInfo.countSf2Presets(new FileInputStream(sf2)));

		byte[] cfgBytes = readAll(cfg);
		assertEquals(1, SoundfontInfo.countCfgFonts(cfgBytes, cfgBytes.length));
		List<String> refs = SoundfontVault.referencedFiles(new String(cfgBytes, StandardCharsets.UTF_8));
		assertTrue(refs.contains("テスト音源.SF2"));

		String line = SettingsStorage.cfgSoundfontLine(sf2.getAbsolutePath());
		assertTrue(line.startsWith("soundfont \""));
		assertTrue(line.contains("テスト音源.SF2"));
	}

	private static void write(File file, byte[] data) throws Exception {
		try (FileOutputStream out = new FileOutputStream(file)) {
			out.write(data);
		}
	}

	private static byte[] readAll(File file) throws Exception {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (FileInputStream in = new FileInputStream(file)) {
			byte[] buf = new byte[4096];
			int n;
			while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
		}
		return out.toByteArray();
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

