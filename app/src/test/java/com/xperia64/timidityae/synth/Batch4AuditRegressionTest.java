package com.xperia64.timidityae.synth;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class Batch4AuditRegressionTest {

    @Test
    public void cfgStudio_outputNameChecksUtf8Bytes() {
        // 85 Japanese chars * 3 bytes = 255 bytes + "_SC88Pro.cfg" (12 bytes) -> exceeds 255 UTF-8 bytes
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 85; i++) sb.append('\u3042');
        String longName = sb.append(".sf2").toString();
        assertTrue(longName.length() < 255);
        assertTrue(longName.getBytes(StandardCharsets.UTF_8).length > 255);
        try {
            CfgStudio.outputName(longName);
            fail("Expected IOException for filename exceeding 255 UTF-8 bytes");
        } catch (IOException expected) {
            // OK
        }
    }

    @Test
    public void cfgStudio_rowMappingClampsAmp() {
        CfgStudio.Preset p = new CfgStudio.Preset(0, 0, "Piano", Collections.emptyList());
        CfgStudio.Row row = new CfgStudio.Row(false, 0, 0, p, null, null, null);
        assertTrue(row.mapping("test.sf2", -50).endsWith(" amp=0"));
        assertTrue(row.mapping("test.sf2", 5000).endsWith(" amp=800"));
        assertTrue(row.mapping("test.sf2", 123).endsWith(" amp=123"));
    }

    @Test
    public void cfgAcoustics_phraseHandlesNullPreset() {
        CfgStudio.Row row = new CfgStudio.Row(false, 0, 0, null, null, null, null);
        assertTrue(CfgAcoustics.phrase(row).isEmpty());
    }

    @Test
    public void cfgPrecisionFit_levelShiftExactBoundaries() {
        assertEquals(-60.0, CfgPrecisionFit.parseLevelShift("-60.0"), 1e-9);
        assertEquals(24.0, CfgPrecisionFit.parseLevelShift("24,0"), 1e-9);
        assertEquals(3.5, CfgPrecisionFit.parseLevelShift(" +3.5 "), 1e-9);
        assertEquals(0.0, CfgPrecisionFit.parseLevelShift(null), 1e-9);
    }

    @Test(expected = IllegalArgumentException.class)
    public void cfgPrecisionFit_rejectsEmptyFonts() throws IOException {
        CfgStudio.Inputs inputs = new CfgStudio.Inputs(Collections.emptyList(), null, Collections.emptySet());
        CfgPrecisionFit.export(inputs, "out.cfg", "timidity", null, null, new java.util.concurrent.atomic.AtomicBoolean(false));
    }

    @Test
    public void cfgPrecisionFit_referenceBankHandlesNullPreset() {
        CfgStudio.Row drumRow = new CfgStudio.Row(true, 0, 36, null, 36, null, null);
        assertNull(CfgPrecisionFit.referenceBank(drumRow, Collections.emptySet()));
    }
}
