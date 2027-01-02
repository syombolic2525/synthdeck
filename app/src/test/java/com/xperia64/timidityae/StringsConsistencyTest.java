package com.xperia64.timidityae;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

public class StringsConsistencyTest {

	private static final Pattern FORMAT_ARG = Pattern.compile("%(\\d+\\$)?[-#+ 0,(]*\\d*(\\.\\d+)?[bBhHsScCdoxXeEfgGaAtT]");

	private static Map<String, Element> loadStrings(File xmlFile) throws Exception {
		Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlFile);
		NodeList nodes = doc.getElementsByTagName("string");
		Map<String, Element> map = new HashMap<>();
		for (int i = 0; i < nodes.getLength(); i++) {
			Element el = (Element) nodes.item(i);
			map.put(el.getAttribute("name"), el);
		}
		return map;
	}

	private static String formatSignature(String s) {
		Matcher m = FORMAT_ARG.matcher(s.replace("%%", ""));
		List<String> specs = new ArrayList<>();
		boolean allPositional = true;
		while (m.find()) {
			String g = m.group();
			if (m.group(1) == null) allPositional = false;
			specs.add(g);
		}
		if (allPositional) {
			Collections.sort(specs);
		}
		StringBuilder sb = new StringBuilder();
		for (String spec : specs) {
			if (sb.length() > 0) sb.append('|');
			sb.append(spec);
		}
		return sb.toString();
	}

	@Test
	public void japaneseStringsParseAndMatchFormatSpecifiers() throws Exception {
		File resDir = new File("src/main/res");
		if (!resDir.isDirectory()) resDir = new File("app/src/main/res");
		assertTrue(resDir.isDirectory());

		String[] files = { "strings.xml", "studio.xml", "library.xml", "studio_neon.xml", "soundfont_status.xml" };
		for (String fileName : files) {
			File enFile = new File(resDir, "values/" + fileName);
			File jaFile = new File(resDir, "values-ja/" + fileName);
			assertTrue("Missing " + enFile.getPath(), enFile.isFile());
			assertTrue("Missing " + jaFile.getPath(), jaFile.isFile());

			Map<String, Element> en = loadStrings(enFile);
			Map<String, Element> ja = loadStrings(jaFile);
			if ("strings.xml".equals(fileName)) {
				assertTrue(ja.size() > 100);
			} else {
				assertTrue("Empty JA resource: " + fileName, !ja.isEmpty());
				java.util.Set<String> translatableEnKeys = new java.util.HashSet<>();
				for (Map.Entry<String, Element> enEntry : en.entrySet()) {
					if (!"false".equals(enEntry.getValue().getAttribute("translatable"))) {
						translatableEnKeys.add(enEntry.getKey());
					}
				}
				assertEquals("Key set mismatch in " + fileName, translatableEnKeys, ja.keySet());
			}

			for (Map.Entry<String, Element> entry : ja.entrySet()) {
				String name = entry.getKey();
				Element jaEl = entry.getValue();
				if ("false".equals(jaEl.getAttribute("formatted"))) continue;
				Element enEl = en.get(name);
				if (enEl == null) continue;
				String enSig = formatSignature(enEl.getTextContent());
				String jaSig = formatSignature(jaEl.getTextContent());
				assertEquals("Format specifier mismatch for string '" + name + "' in " + fileName, enSig, jaSig);
			}
		}
	}
}
