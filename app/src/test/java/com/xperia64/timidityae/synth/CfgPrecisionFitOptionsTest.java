package com.xperia64.timidityae.synth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

public class CfgPrecisionFitOptionsTest {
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
