package com.xperia64.timidityae.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;
import android.widget.TextView;

import androidx.test.platform.app.InstrumentationRegistry;

import com.xperia64.timidityae.R;
import com.xperia64.timidityae.gui.PlaylistAdapter;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class MidiTitleLoaderInstrumentedTest {

	private static byte[] sampleMidi(String title) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try {
			byte[] titleBytes = title.getBytes(StandardCharsets.UTF_8);
			out.write(new byte[]{'M', 'T', 'h', 'd', 0, 0, 0, 6, 0, 0, 0, 1, 0, 96});
			ByteArrayOutputStream trk = new ByteArrayOutputStream();
			trk.write(new byte[]{0, (byte) 0xFF, 0x03, (byte) titleBytes.length});
			trk.write(titleBytes);
			trk.write(new byte[]{0, (byte) 0xFF, 0x2F, 0});
			byte[] track = trk.toByteArray();
			out.write(new byte[]{'M', 'T', 'r', 'k', (byte) (track.length >> 24),
					(byte) (track.length >> 16), (byte) (track.length >> 8), (byte) track.length});
			out.write(track);
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
		return out.toByteArray();
	}

	@Test
	public void loadsTitleAsynchronouslyAndBindsOnlyMidiRows() throws Exception {
		Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
		File file = new File(ctx.getCacheDir(), "midi-title-" + UUID.randomUUID() + ".mid");
		try (FileOutputStream out = new FileOutputStream(file)) {
			out.write(sampleMidi("Instrumented Title"));
		}
		try {
			final String[] loaded = {null};
			final CountDownLatch latch = new CountDownLatch(1);
			MidiTitleLoader.request(ctx, file.getAbsolutePath(), title -> {
				loaded[0] = title;
				latch.countDown();
			});
			assertTrue("title request timed out", latch.await(5, TimeUnit.SECONDS));
			assertEquals("Instrumented Title", loaded[0]);
			assertEquals("Instrumented Title", MidiTitleLoader.peek(file.getAbsolutePath()));

			InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
				TextView view = new TextView(ctx);
				MidiTitleLoader.bindRow(view, ctx, file.getAbsolutePath(), "file.mid");
				assertEquals(View.VISIBLE, view.getVisibility());
				assertEquals("Instrumented Title", view.getText().toString());
				MidiTitleLoader.bindRow(view, ctx, file.getAbsolutePath(), "Instrumented Title.mid");
				assertEquals(View.GONE, view.getVisibility());
				MidiTitleLoader.bindRow(view, ctx, "/tmp/song.mp3", "song.mp3");
				assertEquals(View.GONE, view.getVisibility());
			});
		} finally {
			file.delete();
		}
	}

	@Test
	public void playlistAdapterShowsTheResolvedTitleOnSongRows() throws Exception {
		Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
		File file = new File(ctx.getCacheDir(), "midi-title-" + UUID.randomUUID() + ".mid");
		try (FileOutputStream out = new FileOutputStream(file)) {
			out.write(sampleMidi("Adapter Title"));
		}
		try {
			CountDownLatch latch = new CountDownLatch(1);
			MidiTitleLoader.request(ctx, file.getAbsolutePath(), title -> latch.countDown());
			assertTrue(latch.await(5, TimeUnit.SECONDS));
			InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
				Context themed = new android.view.ContextThemeWrapper(ctx, R.style.Theme_TimidityAE);
				PlaylistAdapter adapter = new PlaylistAdapter(themed,
						Arrays.asList(file.getAbsolutePath(), "/missing/no-title.mid"),
						false, false, new PlaylistAdapter.Listener() {
							@Override public void onRowClick(int position) {}
							@Override public void onRowMenu(int position) {}
							@Override public void onGripLongPress(PlaylistAdapter.VH holder) {}
						});
				adapter.tracks = true;
				PlaylistAdapter.VH holder = adapter.onCreateViewHolder(new android.widget.FrameLayout(themed), 0);
				adapter.onBindViewHolder(holder, 0);
				TextView midiTitle = holder.itemView.findViewById(R.id.libMidiTitle);
				assertEquals(View.VISIBLE, midiTitle.getVisibility());
				assertEquals("Adapter Title", midiTitle.getText().toString());
			});
		} finally {
			file.delete();
		}
	}
}
