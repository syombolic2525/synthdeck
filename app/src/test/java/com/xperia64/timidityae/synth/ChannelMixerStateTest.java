package com.xperia64.timidityae.synth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ChannelMixerStateTest {

	@Test
	public void muteAndMultiSoloFollowDawSemantics() {
		ChannelMixerState s = new ChannelMixerState();
		assertFalse(s.hasAnyMuteOrSolo());

		// Manual mute on ch 2
		assertTrue(s.toggleUserMute(2));
		assertTrue(s.isUserMuted(2));
		assertTrue(s.isEffectivelyMuted(2));
		assertFalse(s.isEffectivelyMuted(0));
		assertEquals(1, s.userMuteCount());

		// Solo ch 0: only ch 0 sounds; ch 1, 2, 9 are effectively muted
		assertTrue(s.toggleSolo(0));
		assertTrue(s.hasAnySolo());
		assertEquals(1, s.soloCount());
		assertFalse(s.isEffectivelyMuted(0));
		assertTrue(s.isEffectivelyMuted(1));
		assertTrue(s.isEffectivelyMuted(2));
		assertTrue(s.isEffectivelyMuted(9));

		// Multi-solo: add ch 9 (drums) while ch 0 stays soloed
		assertTrue(s.toggleSolo(9));
		assertEquals(2, s.soloCount());
		assertFalse(s.isEffectivelyMuted(0));
		assertFalse(s.isEffectivelyMuted(9));
		assertTrue(s.isEffectivelyMuted(1));

		// Clear all solos: manual mute on ch 2 is preserved
		s.clearSolos();
		assertFalse(s.hasAnySolo());
		assertFalse(s.isEffectivelyMuted(0));
		assertFalse(s.isEffectivelyMuted(1));
		assertTrue(s.isEffectivelyMuted(2));
		assertTrue(s.isUserMuted(2));
	}

	@Test
	public void mutingSoloedChannelUnSolosItAndSoloingMutedChannelUnMutesIt() {
		ChannelMixerState s = new ChannelMixerState();
		s.setUserMuted(4, true);
		assertTrue(s.isUserMuted(4));

		// Soloing a muted channel un-mutes it and solos it
		s.setSoloed(4, true);
		assertFalse(s.isUserMuted(4));
		assertTrue(s.isSoloed(4));
		assertFalse(s.isEffectivelyMuted(4));
		assertTrue(s.isEffectivelyMuted(0));

		// Explicitly muting the soloed channel drops its solo and marks it muted
		assertTrue(s.toggleUserMute(4));
		assertFalse(s.isSoloed(4));
		assertTrue(s.isUserMuted(4));
		assertTrue(s.isEffectivelyMuted(4));
		assertFalse(s.isEffectivelyMuted(0));
	}

	@Test
	public void supports64ChannelsAndIgnoresOutOfRangeIndices() {
		ChannelMixerState s = new ChannelMixerState();
		s.setUserMuted(-1, true);
		s.setUserMuted(64, true);
		s.setSoloed(100, true);
		assertFalse(s.hasAnyMuteOrSolo());

		s.setSoloed(31, true);
		s.setSoloed(63, true);
		assertFalse(s.isEffectivelyMuted(31));
		assertFalse(s.isEffectivelyMuted(63));
		assertTrue(s.isEffectivelyMuted(30));

		s.reset();
		assertEquals(0L, s.effectiveMuteMask(64));
	}

	@Test
	public void restoreMasksPreservesSoloPrecedenceAndExportsState() {
		ChannelMixerState s = new ChannelMixerState();
		s.toggleSolo(0);
		s.toggleUserMute(3);
		long solo = s.getSoloMask();
		long mute = s.getUserMuteMask();
		assertEquals(1L, solo);
		assertEquals(1L << 3, mute);

		s.reset();
		assertFalse(s.hasAnyMuteOrSolo());

		s.restoreMasks(solo, mute | (1L << 0));
		assertTrue(s.isSoloed(0));
		assertFalse(s.isUserMuted(0));
		assertTrue(s.isUserMuted(3));
		assertFalse(s.isEffectivelyMuted(0));
		assertTrue(s.isEffectivelyMuted(1));
		assertTrue(s.isEffectivelyMuted(3));
	}
}
