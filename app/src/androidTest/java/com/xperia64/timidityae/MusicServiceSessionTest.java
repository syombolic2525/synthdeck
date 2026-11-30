package com.xperia64.timidityae;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;

import androidx.media3.common.Player;
import androidx.media3.session.MediaSession;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The playback service must come up with a Media3 session whose player
 * advertises the transport commands the notification and the lockscreen use.
 */
@RunWith(AndroidJUnit4.class)
public class MusicServiceSessionTest {

	@Test
	public void serviceBuildsAPlayableMedia3Session() throws Exception {
		Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
		final CountDownLatch connected = new CountDownLatch(1);
		final AtomicReference<MusicService> ref = new AtomicReference<>();
		ServiceConnection conn = new ServiceConnection() {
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
		try {
			assertTrue("service did not bind", connected.await(20, TimeUnit.SECONDS));
			final MusicService service = ref.get();
			assertNotNull(service);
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
		} finally {
			ctx.unbindService(conn);
		}
	}
}

