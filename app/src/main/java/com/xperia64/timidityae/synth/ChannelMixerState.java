/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.synth;

/**
 * Pure-Java 64-channel mixer mute/solo state with DAW-style multi-solo semantics.
 *
 * <p>Manual mutes ({@code userMuteMask}) and solos ({@code soloMask}) are tracked
 * independently. When one or more channels are soloed, only soloed channels sound
 * (unless explicitly muted? Standard DAW behavior: solo overrides mute for soloed
 * channels and mutes all non-soloed channels; clearing the last solo restores any
 * manual mutes).</p>
 */
public final class ChannelMixerState {
	public static final int MAX_SUPPORTED_CHANNELS = 64;

	private long userMuteMask;
	private long soloMask;

	public synchronized void reset() {
		userMuteMask = 0L;
		soloMask = 0L;
	}

	public synchronized boolean isUserMuted(int ch) {
		if (ch < 0 || ch >= MAX_SUPPORTED_CHANNELS) return false;
		return (userMuteMask & (1L << ch)) != 0L;
	}

	public synchronized boolean isSoloed(int ch) {
		if (ch < 0 || ch >= MAX_SUPPORTED_CHANNELS) return false;
		return (soloMask & (1L << ch)) != 0L;
	}

	public synchronized boolean hasAnySolo() {
		return soloMask != 0L;
	}

	public synchronized boolean hasAnyUserMute() {
		return userMuteMask != 0L;
	}

	public synchronized boolean hasAnyMuteOrSolo() {
		return userMuteMask != 0L || soloMask != 0L;
	}

	public synchronized int soloCount() {
		return Long.bitCount(soloMask);
	}

	public synchronized int userMuteCount() {
		return Long.bitCount(userMuteMask);
	}

	/** Effective mute state sent to the audio engine for channel {@code ch}. */
	public synchronized boolean isEffectivelyMuted(int ch) {
		if (ch < 0 || ch >= MAX_SUPPORTED_CHANNELS) return false;
		long bit = 1L << ch;
		if (soloMask != 0L) {
			return (soloMask & bit) == 0L;
		}
		return (userMuteMask & bit) != 0L;
	}

	/**
	 * Sets manual mute on {@code ch}. If {@code ch} is currently soloed and the
	 * user explicitly mutes it, remove it from solo so the mute takes immediate effect.
	 */
	public synchronized void setUserMuted(int ch, boolean mute) {
		if (ch < 0 || ch >= MAX_SUPPORTED_CHANNELS) return;
		long bit = 1L << ch;
		if (mute) {
			userMuteMask |= bit;
			soloMask &= ~bit;
		} else {
			userMuteMask &= ~bit;
		}
	}

	public synchronized boolean toggleUserMute(int ch) {
		if (ch < 0 || ch >= MAX_SUPPORTED_CHANNELS) return false;
		long bit = 1L << ch;
		if ((soloMask & bit) != 0L) {
			// Muting a soloed channel un-solos and mutes it.
			soloMask &= ~bit;
			userMuteMask |= bit;
			return true;
		}
		boolean next = (userMuteMask & bit) == 0L;
		if (next) {
			userMuteMask |= bit;
		} else {
			userMuteMask &= ~bit;
		}
		return next;
	}

	public synchronized void setSoloed(int ch, boolean solo) {
		if (ch < 0 || ch >= MAX_SUPPORTED_CHANNELS) return;
		long bit = 1L << ch;
		if (solo) {
			soloMask |= bit;
			userMuteMask &= ~bit;
		} else {
			soloMask &= ~bit;
		}
	}

	public synchronized boolean toggleSolo(int ch) {
		if (ch < 0 || ch >= MAX_SUPPORTED_CHANNELS) return false;
		boolean next = !isSoloed(ch);
		setSoloed(ch, next);
		return next;
	}

	public synchronized void clearSolos() {
		soloMask = 0L;
	}

	public synchronized void clearMutes() {
		userMuteMask = 0L;
	}

	public synchronized long getSoloMask() {
		return soloMask;
	}

	public synchronized long getUserMuteMask() {
		return userMuteMask;
	}

	public synchronized void restoreMasks(long solo, long userMute) {
		soloMask = solo;
		userMuteMask = userMute & ~solo;
	}

	/** Returns a bitmask of channels 0..count-1 that are effectively muted. */
	public synchronized long effectiveMuteMask(int channelCount) {
		int limit = Math.max(0, Math.min(MAX_SUPPORTED_CHANNELS, channelCount));
		long out = 0L;
		for (int i = 0; i < limit; i++) {
			if (isEffectivelyMuted(i)) {
				out |= (1L << i);
			}
		}
		return out;
	}
}
