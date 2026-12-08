package com.xperia64.timidityae;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class PlaybackClockStateTest {

	private JNIHandler.PlaybackState savedState;
	private JNIHandler.MediaFormat savedFormat;
	private boolean savedDataWritten;
	private boolean savedReloadSeeking;

	@Before
	public void setUp() {
		savedState = JNIHandler.state;
		savedFormat = JNIHandler.mediaBackendFormat;
		savedDataWritten = JNIHandler.dataWritten;
		savedReloadSeeking = JNIHandler.reloadSeekingInProgress;
	}

	@After
	public void tearDown() {
		JNIHandler.state = savedState;
		JNIHandler.mediaBackendFormat = savedFormat;
		JNIHandler.dataWritten = savedDataWritten;
		JNIHandler.reloadSeekingInProgress = savedReloadSeeking;
	}

	@Test
	public void returnsZeroWhileLoadingOrBeforeFirstTimidityAudioFrame() {
		JNIHandler.mediaBackendFormat = JNIHandler.MediaFormat.FMT_TIMIDITY;
		JNIHandler.reloadSeekingInProgress = false;
		JNIHandler.dataWritten = false;

		JNIHandler.state = JNIHandler.PlaybackState.STATE_LOADING;
		assertFalse(JNIHandler.hasPlaybackAudioStarted());
		assertEquals(0L, JNIHandler.getPlaybackTimeMs());

		// Even after playThread sets STATE_PLAYING, stale native trace offset must not be read until dataWritten
		JNIHandler.state = JNIHandler.PlaybackState.STATE_PLAYING;
		assertFalse(JNIHandler.hasPlaybackAudioStarted());
		assertEquals(0L, JNIHandler.getPlaybackTimeMs());

		JNIHandler.dataWritten = true;
		assertTrue(JNIHandler.hasPlaybackAudioStarted());
	}

	@Test
	public void returnsNegativeOneWhileStoppingOrIdleToHoldLastVisualFrame() {
		JNIHandler.mediaBackendFormat = JNIHandler.MediaFormat.FMT_TIMIDITY;
		JNIHandler.reloadSeekingInProgress = false;
		JNIHandler.dataWritten = true;

		JNIHandler.state = JNIHandler.PlaybackState.STATE_REQSTOP;
		assertEquals(-1L, JNIHandler.getPlaybackTimeMs());

		JNIHandler.state = JNIHandler.PlaybackState.STATE_STOPPING;
		assertEquals(-1L, JNIHandler.getPlaybackTimeMs());

		JNIHandler.state = JNIHandler.PlaybackState.STATE_IDLE;
		assertEquals(-1L, JNIHandler.getPlaybackTimeMs());
	}

	@Test
	public void reloadSeekHoldWinsOverLoadingZero() {
		JNIHandler.mediaBackendFormat = JNIHandler.MediaFormat.FMT_TIMIDITY;
		JNIHandler.dataWritten = false;
		JNIHandler.state = JNIHandler.PlaybackState.STATE_LOADING;
		JNIHandler.reloadSeekingInProgress = true;

		assertEquals(-1L, JNIHandler.getPlaybackTimeMs());
	}
}
