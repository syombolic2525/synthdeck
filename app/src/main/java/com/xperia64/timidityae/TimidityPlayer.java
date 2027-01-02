/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.common.SimpleBasePlayer;
import androidx.media3.common.util.UnstableApi;

import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.xperia64.timidityae.util.Globals;

import java.io.ByteArrayOutputStream;
import java.util.Collections;
import java.util.List;

/**
 * Bridges the native TiMidity++/FluidSynth/SoX/MediaPlayer engine to Media3.
 */
@UnstableApi
public final class TimidityPlayer extends SimpleBasePlayer {

	private static final String EMPTY_UID = "timidity.empty";

	private static final Player.Commands COMMANDS = new Player.Commands.Builder()
			.addAll(Player.COMMAND_PLAY_PAUSE,
					Player.COMMAND_STOP,
					Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
					Player.COMMAND_SEEK_TO_NEXT,
					Player.COMMAND_SEEK_TO_PREVIOUS,
					Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
					Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
					Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
					Player.COMMAND_GET_TIMELINE,
					Player.COMMAND_GET_METADATA)
			.build();

	private final MusicService service;
	private final Handler mainHandler = new Handler(Looper.getMainLooper());

	@Nullable
	private Bitmap cachedArt;
	@Nullable
	private byte[] cachedArtBytes;
	private volatile boolean released;

	public TimidityPlayer(MusicService service) {
		super(Looper.getMainLooper());
		this.service = service;
	}

	@Override
	protected State getState() {
		String title = service.currTitle;
		boolean mediaPlayer = JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER;
		long durationMs = 0;
		long positionMs = 0;
		try {
			durationMs = mediaPlayer ? JNIHandler.maxTime : JNIHandler.maxTime * 1000L;
			if (mediaPlayer) {
				long liveMs = JNIHandler.getPlaybackTimeMs();
				positionMs = liveMs >= 0 ? liveMs : JNIHandler.currTime;
			} else {
				positionMs = service.enginePositionMs();
			}
		} catch (Throwable ignored) {
		}
		if (durationMs < 0) durationMs = 0;
		if (positionMs < 0) positionMs = 0;
		if (durationMs > 0 && positionMs > durationMs) positionMs = durationMs;

		int playbackState;
		boolean playWhenReady;
		JNIHandler.PlaybackState engine = JNIHandler.state;
		if (title == null) {
			playbackState = Player.STATE_IDLE;
			playWhenReady = false;
		} else if (engine == JNIHandler.PlaybackState.STATE_LOADING) {
			playbackState = Player.STATE_BUFFERING;
			playWhenReady = !service.paused;
		} else if (engine == JNIHandler.PlaybackState.STATE_ERROR) {
			playbackState = Player.STATE_IDLE;
			playWhenReady = false;
		} else if (engine == JNIHandler.PlaybackState.STATE_IDLE
				|| engine == JNIHandler.PlaybackState.STATE_STOPPING
				|| engine == JNIHandler.PlaybackState.STATE_REQSTOP
				|| engine == JNIHandler.PlaybackState.STATE_UNINIT) {
			playbackState = (durationMs > 0 && positionMs >= durationMs)
					? Player.STATE_ENDED : Player.STATE_IDLE;
			playWhenReady = false;
		} else {
			playbackState = Player.STATE_READY;
			playWhenReady = !service.paused
					&& engine != JNIHandler.PlaybackState.STATE_PAUSED
					&& engine != JNIHandler.PlaybackState.STATE_PAUSING;
		}

		String subtitle = service.currentSubtitle();
		MediaMetadata.Builder metadata = new MediaMetadata.Builder()
				.setTitle(title == null ? "" : title)
				.setDurationMs(durationMs > 0 ? durationMs : null)
				.setArtist(subtitle != null ? subtitle : service.getString(R.string.app_name))
				.setAlbumTitle(service.getString(R.string.app_name))
				.setIsPlayable(true);
		byte[] art = artworkBytes();
		if (art != null) {
			metadata.setArtworkData(art, MediaMetadata.PICTURE_TYPE_FRONT_COVER);
		}
		String uid = service.currentMediaUid();
		if (uid == null || uid.isEmpty()) uid = title == null ? EMPTY_UID : title;
		MediaMetadata songMetadata = metadata.build();
		MediaItem mediaItem = new MediaItem.Builder()
				.setMediaId(uid)
				.setMediaMetadata(songMetadata)
				.build();
		long durationUs = (durationMs > 0 && durationMs <= Long.MAX_VALUE / 1000L)
				? durationMs * 1000L : C.TIME_UNSET;
		List<MediaItemData> playlist = title == null
				? Collections.emptyList()
				: Collections.singletonList(new MediaItemData.Builder(uid)
						.setMediaItem(mediaItem)
						.setMediaMetadata(songMetadata)
						.setIsSeekable(durationUs != C.TIME_UNSET)
						.setDurationUs(durationUs)
						.build());

		int repeatMode = Player.REPEAT_MODE_OFF;
		if (service.loopMode == 1) repeatMode = Player.REPEAT_MODE_ALL;
		else if (service.loopMode == 2) repeatMode = Player.REPEAT_MODE_ONE;
		float speed = 1.0f;
		if (JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_TIMIDITY
				&& JNIHandler.playbackPercentage > 0) {
			speed = Math.max(0.25f, Math.min(4.0f, JNIHandler.playbackPercentage / 100.0f));
		}

		return new State.Builder()
				.setAvailableCommands(COMMANDS)
				.setPlaylist(playlist)
				.setCurrentMediaItemIndex(playlist.isEmpty() ? C.INDEX_UNSET : 0)
				.setPlaybackState(playbackState)
				.setPlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
				.setContentPositionMs(positionMs)
				.setPlaybackParameters(new androidx.media3.common.PlaybackParameters(speed))
				.setRepeatMode(repeatMode)
				.setShuffleModeEnabled(service.shuffleMode != 0)
				.build();
	}

	@Override
	protected ListenableFuture<?> handlePrepare() {
		return Futures.immediateVoidFuture();
	}

	public void refresh() {
		if (released) return;
		if (Looper.myLooper() == Looper.getMainLooper()) {
			invalidateState();
		} else {
			mainHandler.post(new Runnable() {
				@Override
				public void run() {
					if (!released) invalidateState();
				}
			});
		}
	}

	@Override
	protected ListenableFuture<?> handleSetPlayWhenReady(boolean playWhenReady) {
		if (released) return Futures.immediateVoidFuture();
		// Taskbar / Quick Settings / Lockscreen / Bluetooth AVRCP Play/Pause:
		// Must be idempotent — resuming from pause must NEVER restart at 0:00,
		// and pausing when already paused must NEVER accidentally resume.
		if (playWhenReady) {
			service.resumeOrPlay();
		} else {
			service.pauseIfPlaying();
		}
		invalidateState();
		return Futures.immediateVoidFuture();
	}

	static boolean canHandleTimelineSeek(boolean engineActive, boolean reloadRunning, boolean exportingWav) {
		return engineActive && !reloadRunning && !exportingWav;
	}

	@Override
	protected ListenableFuture<?> handleSeek(int mediaItemIndex, long positionMs, int seekCommand) {
		if (released) return Futures.immediateVoidFuture();
		switch (seekCommand) {
			case Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM:
			case Player.COMMAND_SEEK_TO_NEXT:
				service.shouldAdvance = false;
				service.next();
				break;
			case Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM:
			case Player.COMMAND_SEEK_TO_PREVIOUS:
				service.shouldAdvance = false;
				service.previous();
				break;
			default:
				if (!canHandleTimelineSeek(JNIHandler.isActive(), service.reloadCoord.reloadRunning, JNIHandler.isExportingWav())) break;
				long effectiveMs = (positionMs == C.TIME_UNSET) ? 0L : positionMs;
				boolean mediaPlayer = JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER;
				long target = mediaPlayer ? effectiveMs : effectiveMs / 1000L;
				int clamped = (int) Math.max(0, Math.min(Integer.MAX_VALUE, target));
				if (JNIHandler.maxTime > 0 && clamped > JNIHandler.maxTime) {
					clamped = JNIHandler.maxTime;
				}
				JNIHandler.PlaybackState st = JNIHandler.state;
				if (st == JNIHandler.PlaybackState.STATE_PLAYING || st == JNIHandler.PlaybackState.STATE_PAUSED) {
					JNIHandler.currTime = clamped;
					JNIHandler.seekTo(clamped);
					service.syncSessionPosition();
				}
				break;
		}
		invalidateState();
		return Futures.immediateVoidFuture();
	}

	@Override
	protected ListenableFuture<?> handleStop() {
		if (released || JNIHandler.isExportingWav()) return Futures.immediateVoidFuture();
		service.shouldAdvance = false;
		service.fullStop = true;
		Globals.hardStop = true;
		service.stop();
		invalidateState();
		return Futures.immediateVoidFuture();
	}

	@Override
	protected ListenableFuture<?> handleRelease() {
		released = true;
		mainHandler.removeCallbacksAndMessages(null);
		cachedArt = null;
		cachedArtBytes = null;
		return Futures.immediateVoidFuture();
	}

	@Nullable
	private byte[] artworkBytes() {
		Bitmap art = Globals.currArt;
		if (art == null || art.isRecycled()) {
			cachedArt = null;
			cachedArtBytes = null;
			return null;
		}
		if (art == cachedArt && cachedArtBytes != null) {
			return cachedArtBytes;
		}
		try {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			art.compress(Bitmap.CompressFormat.JPEG, 85, out);
			cachedArtBytes = out.toByteArray();
			cachedArt = art;
			return cachedArtBytes;
		} catch (Throwable ignored) {
			return null;
		}
	}
}
