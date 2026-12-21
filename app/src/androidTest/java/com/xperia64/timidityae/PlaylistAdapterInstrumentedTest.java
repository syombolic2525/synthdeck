package com.xperia64.timidityae;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.net.Uri;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.xperia64.timidityae.gui.PlaylistAdapter;
import com.xperia64.timidityae.util.MusicDocument;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * Instrumented guard for the RecyclerView playlist: the drag must edit the
 * caller's own list (that list is what gets written to the .tpl), and the
 * filter must keep the mapping back to real playlist positions.
 */
@RunWith(AndroidJUnit4.class)
public class PlaylistAdapterInstrumentedTest {

	private static final PlaylistAdapter.Listener NOOP = new PlaylistAdapter.Listener() {
		@Override public void onRowClick(int position) {}
		@Override public void onRowMenu(int position) {}
		@Override public void onGripLongPress(PlaylistAdapter.VH holder) {}
	};

	private PlaylistAdapter adapter(ArrayList<String> items) {
		Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
		return new PlaylistAdapter(ctx, items, false, true, NOOP);
	}

	@Test
	public void dragMoveMutatesTheCallersListInPlace() {
		ArrayList<String> items = new ArrayList<>(Arrays.asList("/a/one.mid", "/a/two.mid", "/a/three.mid"));
		PlaylistAdapter a = adapter(items);
		a.moveItem(0, 2);
		assertEquals(Arrays.asList("/a/two.mid", "/a/three.mid", "/a/one.mid"), items);
		assertEquals(3, a.getItemCount());
	}

	@Test
	public void filterKeepsTheRealPlaylistPosition() {
		ArrayList<String> items = new ArrayList<>(Arrays.asList("/a/alpha.mid", "/a/beta.mid", "/a/alpha2.mid"));
		PlaylistAdapter a = adapter(items);
		a.filter("alpha");
		assertEquals(2, a.getItemCount());
		assertEquals(0, a.currentToReal(0));
		assertEquals(2, a.currentToReal(1));
		assertTrue(a.isFiltering());
		a.filter("");
		assertFalse(a.isFiltering());
		assertEquals(3, a.getItemCount());
	}

	@Test
	public void bracketedSearchFallsBackToALiteralInsteadOfCrashing() {
		ArrayList<String> items = new ArrayList<>(Arrays.asList("/a/rock[a].mid", "/a/jazz.mid"));
		PlaylistAdapter a = adapter(items);
		a.filter("[");
		assertEquals(1, a.getItemCount());
		assertEquals(0, a.currentToReal(0));
	}

	@Test
	public void playbackMarkerSurvivesFilteringAndClearsOnRecycledRows() {
		InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
			Context ctx = new android.view.ContextThemeWrapper(
					InstrumentationRegistry.getInstrumentation().getTargetContext(), R.style.Theme_TimidityAE);
			PlaylistAdapter a = new PlaylistAdapter(ctx, Arrays.asList("/a/x.mid", "/b/x.mid", "/c/y.mid"),
					false, false, NOOP);
			a.tracks = true;
			PlaylistAdapter.VH holder = a.onCreateViewHolder(new android.widget.FrameLayout(ctx), 0);
			android.widget.TextView sub = holder.itemView.findViewById(R.id.libSub);
			a.setPlayback("/b/x.mid", 0, false);
			a.filter("x");
			a.onBindViewHolder(holder, 1);
			assertTrue(holder.itemView.isActivated());
			assertTrue(sub.getText().toString().startsWith(ctx.getString(R.string.plist_playing)));
			a.onBindViewHolder(holder, 0);
			assertFalse(holder.itemView.isActivated());
			a.setPlayback("/b/x.mid", 0, true);
			a.onBindViewHolder(holder, 1);
			assertTrue(sub.getText().toString().startsWith(ctx.getString(R.string.plist_paused)));
			a.setPlayback(null, -1, false);
			a.onBindViewHolder(holder, 1);
			assertFalse(holder.itemView.isActivated());
		});
	}

	@Test
	public void stableIdMarkerIsHiddenFromTheRowLabel() {
		assertEquals("song.mid", PlaylistAdapter.displayName("/x/song.mid*1a2b3c4d"));
		assertEquals("song.mid", PlaylistAdapter.displayName("/x/song.mid"));
	}

	@Test
	public void savedPlaylistFindsStagedSafSongByItsSourceDocument() {
		InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
			Context ctx = new android.view.ContextThemeWrapper(
					InstrumentationRegistry.getInstrumentation().getTargetContext(), R.style.Theme_TimidityAE);
			Uri source = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ATimidityAE%2FMIDI/document/primary%3ATimidityAE%2FMIDI%2FHeart.mid");
			android.content.SharedPreferences.Editor ed = MusicDocument.sources(ctx).edit();
			String staged = MusicDocument.register(ctx, ed, source, "Heart.mid");
			ed.commit();
			try {
				PlaylistAdapter a = new PlaylistAdapter(ctx, Arrays.asList(
						"/sdcard/TimidityAE/MIDI/other.mid",
						"/sdcard/TimidityAE/MIDI/Heart.mid"),
						false, false, NOOP);
				a.tracks = true;
				a.setPlayback(staged, 0, false);
				PlaylistAdapter.VH holder = a.onCreateViewHolder(new android.widget.FrameLayout(ctx), 0);
				a.onBindViewHolder(holder, 1);
				assertTrue(holder.itemView.isActivated());
				a.onBindViewHolder(holder, 0);
				assertFalse(holder.itemView.isActivated());
			} finally {
				MusicDocument.sources(ctx).edit().remove(staged).commit();
			}
		});
	}
}

