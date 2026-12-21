package com.xperia64.timidityae.gui.fragments;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.xperia64.timidityae.util.PlayerViewPolicy;

import org.junit.Test;

public class PlayerStageExpansionMaskTest {
    @Test
    public void expandedStateIsIndependentPerVisualizer() {
        int mask = 0;
        mask = PlayerFragment.withStageExpanded(mask, PlayerViewPolicy.MODE_KEYBOARD, true);
        assertTrue(PlayerFragment.isStageExpanded(mask, PlayerViewPolicy.MODE_KEYBOARD));
        assertFalse(PlayerFragment.isStageExpanded(mask, PlayerViewPolicy.MODE_METERS));

        mask = PlayerFragment.withStageExpanded(mask, PlayerViewPolicy.MODE_SPECTRUM, true);
        assertTrue(PlayerFragment.isStageExpanded(mask, PlayerViewPolicy.MODE_KEYBOARD));
        assertTrue(PlayerFragment.isStageExpanded(mask, PlayerViewPolicy.MODE_SPECTRUM));

        mask = PlayerFragment.withStageExpanded(mask, PlayerViewPolicy.MODE_KEYBOARD, false);
        assertFalse(PlayerFragment.isStageExpanded(mask, PlayerViewPolicy.MODE_KEYBOARD));
        assertTrue(PlayerFragment.isStageExpanded(mask, PlayerViewPolicy.MODE_SPECTRUM));

        assertEquals(mask, PlayerFragment.withStageExpanded(mask, -1, true));
        assertEquals(mask, PlayerFragment.withStageExpanded(mask, 31, true));
        assertFalse(PlayerFragment.isStageExpanded(mask, -1));
        assertFalse(PlayerFragment.isStageExpanded(mask, 31));
    }
}
