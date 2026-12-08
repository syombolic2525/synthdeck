package com.xperia64.timidityae.gui.dialogs;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class QuickSoundfontPickerTest {

	@Test
	public void preservesDuplicateNamesInDifferentFolders() {
		List<String> current = Arrays.asList("/dirA/gm.sf2", "#/dirB/gm.sf2");
		List<String> next = QuickSoundfontPickerDialog.buildSingleActiveList(current, "/dirB/gm.sf2");
		assertEquals(2, next.size());
		assertTrue(next.contains("#/dirA/gm.sf2"));
		assertTrue(next.contains("/dirB/gm.sf2"));
	}

	@Test
	public void preservesDistinctContentUrisWithSameName() {
		String u1 = "content://com.android.externalstorage.documents/tree/primary/document/A%2Fgm.sf2";
		String u2 = "content://com.android.externalstorage.documents/tree/primary/document/B%2Fgm.sf2";
		List<String> current = Arrays.asList(u1, "#" + u2);
		List<String> next = QuickSoundfontPickerDialog.buildSingleActiveList(current, u2);
		assertEquals(2, next.size());
		assertTrue(next.contains("#" + u1));
		assertTrue(next.contains(u2));
	}
}
