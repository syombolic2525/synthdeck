package com.xperia64.timidityae;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.os.IBinder;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.service.notification.StatusBarNotification;

import androidx.media3.common.Player;
import androidx.media3.session.MediaSession;
import androidx.preference.PreferenceManager;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.Before;
import org.junit.After;
import org.junit.runner.RunWith;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import com.xperia64.timidityae.util.AppBroadcast;
import com.xperia64.timidityae.synth.EngineManager;
import com.xperia64.timidityae.util.Constants;

/**
 * The playback service must come up with a Media3 session whose player
 * advertises the transport commands the notification and the lockscreen use.
 */
@RunWith(AndroidJUnit4.class)
public class MusicServiceSessionTest {

	private Context ctx;
	private MusicService service;
	private ServiceConnection conn;

	@Before
	public void bindService() throws Exception {
		ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
		final CountDownLatch connected = new CountDownLatch(1);
		final AtomicReference<MusicService> ref = new AtomicReference<>();
		conn = new ServiceConnection() {
			@Override
			public void onServiceConnected(ComponentName name, IBinder binder) {
				ref.set(((MusicService.MusicBinder) binder).getService());
				connected.countDown();
			}

			@Override
			public void onServiceDisconnected(ComponentName name) {
			}
		};
		assertTrue(ctx.bindService(new Intent(ctx, MusicService.class), conn, Context.BIND_AUTO_CREATE));
		assertTrue("service did not bind", connected.await(20, TimeUnit.SECONDS));
		service = ref.get();
		assertNotNull(service);
	}

	@After
	public void unbindService() {
		ctx.unbindService(conn);
	}

	@Test
	public void serviceBuildsAPlayableMedia3Session() {
		// Media3 checks the application thread on every session/player
		// callback, so the queries have to run on the main looper.
		final AtomicReference<MediaSession> sessionRef = new AtomicReference<>();
		final AtomicBoolean play = new AtomicBoolean();
		final AtomicBoolean next = new AtomicBoolean();
		final AtomicBoolean previous = new AtomicBoolean();
		InstrumentationRegistry.getInstrumentation().runOnMainSync(new Runnable() {
			@Override
			public void run() {
				MediaSession session = service.onGetSession(null);
				sessionRef.set(session);
				if (session == null) return;
				assertTrue("Local bind must register the session before a system controller connects",
						service.getSessions().contains(session));
				Player player = session.getPlayer();
				if (player == null) return;
				play.set(player.isCommandAvailable(Player.COMMAND_PLAY_PAUSE));
				next.set(player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM));
				previous.set(player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM));
			}
		});
		assertNotNull("Media3 session was not created", sessionRef.get());
		assertTrue("no play/pause command", play.get());
		assertTrue("no next command", next.get());
		assertTrue("no previous command", previous.get());
	}

	@Test
	public void repeatedColdPlayWaitsForInitAndStartsLatestSelection() throws Exception {
		// Put both presses on the main loop before native preparation, exactly as
		// when a large external cfg is still being staged on the worker.
		File dir = new File(ctx.getCacheDir(), "cold-play-test");
		assertTrue(dir.isDirectory() || dir.mkdirs());
		File song = new File(dir, "latest.mid");
		try (FileOutputStream out = new FileOutputStream(song)) {
			out.write(new byte[]{'M','T','h','d', 0,0,0,6, 0,0,0,1,0,96,
					'M','T','r','k', 0,0,0,13, 0,(byte)0x90,60,100,
					(byte)0xdd,0,(byte)0x80,60,0, 0,(byte)0xff,0x2f,0});
		}
		File cfg = new File(dir, "test.cfg");
		try (FileOutputStream out = new FileOutputStream(cfg)) {
			out.write("bank 0\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
		}
		InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
			if (JNIHandler.state == JNIHandler.PlaybackState.STATE_IDLE) {
				// A previous ActivityScenario can leave the engine initialized in the same instrumentation process.
				assertTrue(!JNIHandler.playbackWorkerAlive());
				JNIHandler.unloadLib();
				JNIHandler.state = JNIHandler.PlaybackState.STATE_UNINIT;
				JNIHandler.loadLib(com.xperia64.timidityae.util.Globals.getLibDir(ctx) + "libtimidityplusplus.so");
			}
			assertEquals(JNIHandler.PlaybackState.STATE_UNINIT, JNIHandler.state);
			String priorSong = JNIHandler.currentSongPath;
			service.playList = new ArrayList<>();
			service.playList.add(new File(dir, "previous.mid").getPath());
			service.playList.add(song.getPath());
			service.currSongNumber = 0;
			service.play();
			service.currSongNumber = 1;
			service.play();
			assertEquals(JNIHandler.PlaybackState.STATE_UNINIT, JNIHandler.state);
			assertEquals(priorSong, JNIHandler.currentSongPath);
			SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(ctx);
			String previousEngine = prefs.getString(EngineManager.PREF_KEY, null);
			prefs.edit().putString(EngineManager.PREF_KEY, EngineManager.ID_TIMIDITY).apply();
			try {
				assertEquals(0, JNIHandler.init(dir.getPath() + "/", cfg.getName(),
						2, 0, 4096, 48000, true, false, true, -1, 100));
			} finally {
				prefs.edit().putString(EngineManager.PREF_KEY, previousEngine).apply();
			}
			service.loopMode = 0;
			notifyInitFinished();
		});
		long deadline = android.os.SystemClock.elapsedRealtime() + 12000;
		try {
			while (!JNIHandler.dataWritten && android.os.SystemClock.elapsedRealtime() < deadline) {
				Thread.sleep(25);
			}
			assertEquals(song.getPath(), JNIHandler.currentSongPath);
			assertTrue("no synthesized output", JNIHandler.dataWritten);
			await(() -> playbackNotification() != null, "no media notification on first play");
			Notification card = playbackNotification();
			android.media.session.MediaSession.Token sessionHandle = card.extras.getParcelable(Notification.EXTRA_MEDIA_SESSION);
			assertNotNull("first notification must identify the playing session", sessionHandle);
			MediaController system = new MediaController(ctx, sessionHandle);
			await(() -> {
				PlaybackState state = system.getPlaybackState();
				return state != null && state.getState() == PlaybackState.STATE_PLAYING
						&& system.getMetadata() != null
						&& system.getMetadata().getLong(MediaMetadata.METADATA_KEY_DURATION) > 0;
			}, "system controls need duration and PLAYING without any notification input");
			long actions = system.getPlaybackState().getActions();
			long required = PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
					| PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_PAUSE;
			assertEquals(required, actions & required);
			InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
					assertTrue(service.onGetSession(null).getPlayer().isCurrentMediaItemSeekable()));
			android.media.AudioManager audio = ctx.getSystemService(android.media.AudioManager.class);
			android.media.AudioManager.OnAudioFocusChangeListener interruption = change -> {};
			try {
				assertEquals(android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
						audio.requestAudioFocus(interruption, android.media.AudioManager.STREAM_MUSIC,
								android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT));
				await(() -> JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED,
						"temporary audio focus loss did not pause the track");
				InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
						assertTrue("temporary pause detached the foreground service", service.foreground));
			} finally {
				audio.abandonAudioFocus(interruption);
			}
			await(() -> JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING,
					"track did not resume when audio focus returned");
			assertEquals(song.getPath(), JNIHandler.currentSongPath);
			await(() -> JNIHandler.currTime >= 3, "transport did not advance");
			system.getTransportControls().seekTo(9000);
			await(() -> JNIHandler.getPlaybackTimeMs() >= 8500, "framework seek did not reach the engine");
			system.getTransportControls().pause();
			await(() -> JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED, "session did not pause");
			int pausedAt = JNIHandler.currTime;
			// A backend can finish reporting length while the transport and ticker are paused.
			int duration = JNIHandler.maxTime;
			JNIHandler.initSeekBar(0);
			await(() -> system.getMetadata().getLong(MediaMetadata.METADATA_KEY_DURATION) <= 0,
					"old duration stayed on the system card");
			JNIHandler.initSeekBar(duration);
			await(() -> system.getMetadata().getLong(MediaMetadata.METADATA_KEY_DURATION) == duration * 1000L,
					"late duration required a notification tap");
			system.getTransportControls().play();
			await(() -> JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING, "session did not resume");
			assertTrue("resume returned to start", JNIHandler.currTime >= pausedAt - 1);
			sendMarker();
			await(() -> MusicService.repeatStart() >= 0, "A missing without player activity");
			await(() -> JNIHandler.currTime >= MusicService.repeatStart() + 3, "B not reached");
			sendMarker();
			await(() -> MusicService.repeatEnd() > MusicService.repeatStart(), "B missing");
			await(() -> JNIHandler.currTime < MusicService.repeatEnd() - 1, "background repeat did not seek back");
		} finally {
			InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> service.stop());
			JNIHandler.waitForStop();
			song.delete();
			cfg.delete();
			dir.delete();
		}
	}

	private Notification playbackNotification() {
		for (StatusBarNotification posted : ctx.getSystemService(NotificationManager.class).getActiveNotifications()) {
			if (posted.getId() == com.xperia64.timidityae.util.Globals.NOTIFICATION_ID) return posted.getNotification();
		}
		return null;
	}

	private void await(java.util.function.BooleanSupplier condition, String message) throws Exception {
		long end = android.os.SystemClock.elapsedRealtime() + 15000;
		while (!condition.getAsBoolean() && android.os.SystemClock.elapsedRealtime() < end) Thread.sleep(25);
		assertTrue(message, condition.getAsBoolean());
	}

	private void sendMarker() {
		Intent intent = new Intent(Constants.msrv_rec);
		intent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_ab_marker);
		AppBroadcast.send(ctx, intent);
	}

	private void notifyInitFinished() {
		Intent ready = new Intent(Constants.msrv_rec);
		ready.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_init_finished);
		AppBroadcast.send(ctx, ready);
	}
}

