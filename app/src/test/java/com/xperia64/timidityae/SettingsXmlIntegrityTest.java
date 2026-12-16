package com.xperia64.timidityae;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.xml.parsers.DocumentBuilderFactory;

public class SettingsXmlIntegrityTest {

	@Test
	public void allSettingsXmlsHaveUniqueKeysAndUnifiedSwitches() throws Exception {
		File xmlDir = new File("src/main/res/xml");
		if (!xmlDir.isDirectory()) xmlDir = new File("app/src/main/res/xml");
		assertTrue(xmlDir.isDirectory());

		List<String> files = Arrays.asList(
				"settings_root.xml",
				"settings_tim.xml",
				"settings_effects.xml",
				"settings_disp.xml",
				"settings_playback.xml"
		);

		Set<String> seenKeys = new HashSet<>();
		DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
		dbf.setNamespaceAware(true);
		String androidNs = "http://schemas.android.com/apk/res/android";

		for (String name : files) {
			File f = new File(xmlDir, name);
			assertTrue("Missing " + name, f.isFile());
			Document doc = dbf.newDocumentBuilder().parse(f);
			assertEquals("CheckBoxPreference should be unified to SwitchPreferenceCompat in " + name,
					0, doc.getElementsByTagName("CheckBoxPreference").getLength());
			NodeList all = doc.getElementsByTagName("*");
			for (int i = 0; i < all.getLength(); i++) {
				Element el = (Element) all.item(i);
				String key = el.getAttributeNS(androidNs, "key");
				if (key != null && !key.isEmpty()) {
					assertFalse("Duplicate preference key: " + key, seenKeys.contains(key));
					seenKeys.add(key);
					if (key.startsWith("dspExt")) {
						// Inflating a default here overwrites the legacy all-effects preference.
						assertFalse(key, el.hasAttributeNS(androidNs, "defaultValue"));
					}
					if ("studioKeyLight".equals(key) || "studioRollKeyDepth".equals(key)) {
						assertFalse(key, el.hasAttributeNS(androidNs, "dependency"));
					}
				}
			}
		}

		for (String required : Arrays.asList(
				"tplusKey", "effectsKey", "dsKey", "playbackKey",
				"sfConfig", "sfLibrary", "synthEngine", "dspPolyphony",
				"dspPreset", "dspReverb", "freeverbReturnPercent", "soxKey",
				"dspExtDelay", "dspExtEq", "dspExtInsertion", "dspExtTva",
				"studioRollBend", "studioRollVibrato", "studioRollDynamics",
				"studioRollSustain", "studioRollKeyDepth", "studioKeyLight", "studioRollGlide",
				"fbTheme", "dynColor", "amoledTheme",
				"btStartPauseGuard", "btLatencyMs", "reShuffle", "defFold"
		)) {
			assertTrue("Missing expected preference key: " + required, seenKeys.contains(required));
		}
	}
}
