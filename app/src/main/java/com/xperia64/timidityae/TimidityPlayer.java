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
 * Bridges the native TiMidity/SoX/MediaPlayer engine to Media3.
 *
 * <p>Media3 needs a {@link Player} before it will publish a
 * {@code MediaSession}, and the app's playback loops are not ExoPlayer, so
 * this is a thin {@link SimpleBasePlayer} view over the engine: the state is
 * derived from {@link JNIHandler} and the commands are forwarded to
 * {@link MusicService}, exactly like the notification buttons already do.
 * Transport control, lockscreen metadata and Bluetooth AVRCP therefore keep
 * working without moving the audio pipeline.
 */
@UnstableApi
public final class TimidityPlayer extends SimpleBasePlayer {

	private static final String EMPTY_UID = "timidity.empty";

	private static final Player.Commands COMMANDS = new Player.Commands.Builder()
			.addAll(Player.COMMAND_PLAY_PAUSE,
					Player.COMMAND_STOP,
					Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
					Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
					Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
					Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
					Player.COMMAND_GET_TIMELINE,
					Player.COMMAND_GET_METADATA)
			.build();

	private final MusicService service;

	/** Player state may only be touched on the player's application thread. */
	private final Handler mainHandler = new Handler(Looper.getMainLooper());

	/** Encoded cover art, cached per Bitmap instance. */
	@Nullable
	private Bitmap cachedArt;
	@Nullable
	private byte[] cachedArtBytes;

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
			// TiMidity and SoX report seconds; MediaPlayer reports milliseconds.
			durationMs = mediaPlayer ? JNIHandler.maxTime : JNIHandler.maxTime * 1000L;
			positionMs = mediaPlayer ? JNIHandler.currTime : JNIHandler.currTime * 1000L;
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
			playWhenReady = true;
		} else if (engine == JNIHandler.PlaybackState.STATE_IDLE
				|| engine == JNIHandler.PlaybackState.STATE_STOPPING
				|| engine == JNIHandler.PlaybackState.STATE_REQSTOP
				|| engine == JNIHandler.PlaybackState.STATE_UNINIT
				|| engine == JNIHandler.PlaybackState.STATE_ERROR) {
			// Nothing is driving the transport any more. When the song ran to
			// its end the service parks currTime at maxTime, so report ENDED:
			// that is what turns a lockscreen card from "playing" into
			// "finished at 3:00" instead of leaving it to drift past the end.
			playbackState = (durationMs > 0 && positionMs >= durationMs)
					? Player.STATE_ENDED : Player.STATE_IDLE;
			playWhenReady = false;
		} else {
			playbackState = Player.STATE_READY;
			// JNIHandler.isActive() is true while paused too, so the paused flag
			// is the only reliable source for the transport state.
			playWhenReady = !service.paused
					&& engine != JNIHandler.PlaybackState.STATE_PAUSED
					&& engine != JNIHandler.PlaybackState.STATE_PAUSING;
		}

		MediaMetadata.Builder metadata = new MediaMetadata.Builder()
				.setTitle(title == null ? "" : title)
				.setArtist(service.getString(R.string.app_name))
				.setAlbumTitle(service.getString(R.string.app_name))
				.setIsPlayable(true);
		byte[] art = artworkBytes();
		if (art != null) {
			metadata.setArtworkData(art, MediaMetadata.PICTURE_TYPE_FRONT_COVER);
		}
		MediaItem mediaItem = new MediaItem.Builder()
				.setMediaId(title == null ? EMPTY_UID : title)
				.setMediaMetadata(metadata.build())
				.build();
		List<MediaItemData> playlist = title == null
				? Collections.emptyList()
				: Collections.singletonList(new MediaItemData.Builder(title)
						.setMediaItem(mediaItem)
						.setMediaMetadata(metadata.build())
						.setDurationUs(durationMs > 0 ? durationMs * 1000L : C.TIME_UNSET)
						.build());

		return new State.Builder()
				.setAvailableCommands(COMMANDS)
				.setPlaylist(playlist)
				.setCurrentMediaItemIndex(0)
				.setPlaybackState(playbackState)
				.setPlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
				.setContentPositionMs(positionMs)
				.setRepeatMode(Player.REPEAT_MODE_OFF)
				.setShuffleModeEnabled(false)
				.build();
	}

	@Override
	protected ListenableFuture<?> handlePrepare() {
		return Futures.immediateVoidFuture();
	}

	/** Lets the service re-publish title/position/state after an engine change. */
	public void refresh() {
		if (Looper.myLooper() == Looper.getMainLooper()) {
			invalidateState();
		} else {
			mainHandler.post(new Runnable() {
				@Override
				public void run() {
					invalidateState();
				}
			});
		}
	}

	@Override
	protected ListenableFuture<?> handleSetPlayWhenReady(boolean playWhenReady) {
		if (playWhenReady) {
			service.play();
		} else {
			service.pause();
		}
		invalidateState();
		return Futures.immediateVoidFuture();
	}

	@Override
	protected ListenableFuture<?> handleSeek(int mediaItemIndex, long positionMs, int seekCommand) {
		switch (seekCommand) {
			case Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM:
			case Player.COMMAND_SEEK_TO_NEXT:
				service.next();
				break;
			case Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM:
			case Player.COMMAND_SEEK_TO_PREVIOUS:
				service.previous();
				break;
			default:
				boolean mediaPlayer = JNIHandler.mediaBackendFormat == JNIHandler.MediaFormat.FMT_MEDIAPLAYER;
				long target = mediaPlayer ? positionMs : positionMs / 1000L;
				JNIHandler.seekTo((int) Math.max(0, Math.min(Integer.MAX_VALUE, target)));
				break;
		}
		invalidateState();
		return Futures.immediateVoidFuture();
	}

	@Override
	protected ListenableFuture<?> handleStop() {
		service.shouldAdvance = false;
		service.fullStop = true;
		service.stop();
		invalidateState();
		return Futures.immediateVoidFuture();
	}

	@Override
	protected ListenableFuture<?> handleRelease() {
		return Futures.immediateVoidFuture();
	}

	@Nullable
	private byte[] artworkBytes() {
		Bitmap art = Globals.currArt;
		if (art == null || art.isRecycled()) {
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
