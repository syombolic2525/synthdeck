package com.xperia64.timidityae.synth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

import com.xperia64.timidityae.synth.CfgStudio.Preset;
import com.xperia64.timidityae.synth.CfgStudio.Row;
import com.xperia64.timidityae.synth.CfgStudio.Zone;

import org.junit.Test;

import java.util.Collections;

public class CfgPrecisionFitOptionsTest {
    @Test
    public void referenceBankCoversAll26Sc88ProDrumKitsAndGsKeys25To88() {
        int[] kits = {0, 1, 2, 8, 9, 10, 11, 16, 24, 25, 26, 27, 28, 29, 30, 32, 40,
                48, 49, 50, 52, 53, 56, 57, 58, 127};
        for (int kit : kits) {
            Preset preset = new Preset(128, kit, "Kit " + kit, Collections.singletonList(Zone.ALL));
            Row key25 = new Row(true, kit, 25, preset, 25, "");
            Row key82 = new Row(true, kit, 82, preset, 82, "");
            Row key88 = new Row(true, kit, 88, preset, 88, "");
            Row key24 = new Row(true, kit, 24, preset, 24, "");
            Row key89 = new Row(true, kit, 89, preset, 89, "");
            assertEquals(Integer.valueOf(128 + kit), CfgPrecisionFit.referenceBank(key25, Collections.emptySet()));
            assertEquals(Integer.valueOf(128 + kit), CfgPrecisionFit.referenceBank(key82, Collections.emptySet()));
            assertEquals(Integer.valueOf(128 + kit), CfgPrecisionFit.referenceBank(key88, Collections.emptySet()));
            assertNull(CfgPrecisionFit.referenceBank(key24, Collections.emptySet()));
            assertNull(CfgPrecisionFit.referenceBank(key89, Collections.emptySet()));
        }
        Preset customKit = new Preset(128, 64, "Custom", Collections.singletonList(Zone.ALL));
        assertNull(CfgPrecisionFit.referenceBank(new Row(true, 64, 36, customKit, 36, ""), Collections.emptySet()));

        // Non-bank-128 single-kit drum SF2 (e.g. SD-90 Pack stored at bank 0 prog 0 without sourceKey)
        // resolves its SC-88Pro reference kit from the target MIDI drumset (row.bank).
        Preset singleKit = new Preset(0, 0, "St.Power", Collections.singletonList(Zone.ALL));
        assertEquals(Integer.valueOf(128), CfgPrecisionFit.referenceBank(new Row(true, 0, 36, singleKit, null, ""), Collections.emptySet()));
        assertEquals(Integer.valueOf(128 + 8), CfgPrecisionFit.referenceBank(new Row(true, 8, 38, singleKit, null, ""), Collections.emptySet()));
        assertEquals(Integer.valueOf(128 + 16), CfgPrecisionFit.referenceBank(new Row(true, 16, 42, singleKit, null, ""), Collections.emptySet()));
        assertNull(CfgPrecisionFit.referenceBank(new Row(true, 31, 36, singleKit, null, ""), Collections.emptySet()));
        assertNull(CfgPrecisionFit.referenceBank(new Row(true, 0, 36, singleKit, 36, ""), Collections.emptySet()));
        assertNull(CfgPrecisionFit.referenceBank(new Row(true, 0, 24, singleKit, null, ""), Collections.emptySet()));
    }
    @Test
    public void defaultReferenceMatchesStandardTargets() {
        assertEquals(0.0, CfgPrecisionFit.parseLevelShift(""), 0.0);
        assertEquals(0.0, CfgPrecisionFit.parseLevelShift("0"), 0.0);
        assertEquals(CfgPrecisionFit.SHARED_ANCHOR_DB,
                CfgPrecisionFit.targetAnchorDb(0.0), 1e-9);
        assertEquals(CfgPrecisionFit.SHARED_LUFS,
                CfgPrecisionFit.targetLufs(0.0), 1e-9);
    }

    @Test
    public void customShiftMovesBothReferencesTogether() {
        assertEquals(3.5, CfgPrecisionFit.parseLevelShift("3,5"), 0.0);
        assertEquals(-3.25, CfgPrecisionFit.parseLevelShift("-3.25"), 0.0);
        assertEquals(-6.016, CfgPrecisionFit.targetAnchorDb(3.5), 1e-9);
        assertEquals(-20.18, CfgPrecisionFit.targetLufs(3.5), 1e-9);
        assertEquals(CfgPrecisionFit.SHARED_ANCHOR_DB - 4.0,
                CfgPrecisionFit.targetAnchorDb(-4.0), 1e-9);
        assertEquals(CfgPrecisionFit.SHARED_LUFS - 4.0,
                CfgPrecisionFit.targetLufs(-4.0), 1e-9);
    }

    @Test
    public void invalidOrOutOfRangeReferenceIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> CfgPrecisionFit.validateLevelShiftDb(Double.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> CfgPrecisionFit.validateLevelShiftDb(Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class,
                () -> CfgPrecisionFit.validateLevelShiftDb(CfgPrecisionFit.MIN_LEVEL_SHIFT_DB - 0.1));
        assertThrows(IllegalArgumentException.class,
                () -> CfgPrecisionFit.validateLevelShiftDb(CfgPrecisionFit.MAX_LEVEL_SHIFT_DB + 0.1));
        assertThrows(IllegalArgumentException.class,
                () -> CfgPrecisionFit.parseLevelShift("not-a-number"));
    }
}
