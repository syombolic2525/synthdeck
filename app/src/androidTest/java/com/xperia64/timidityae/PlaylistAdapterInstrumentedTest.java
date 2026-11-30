package com.xperia64.timidityae;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.xperia64.timidityae.gui.PlaylistAdapter;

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
	public void stableIdMarkerIsHiddenFromTheRowLabel() {
		assertEquals("song.mid", PlaylistAdapter.displayName("/x/song.mid*1a2b3c4d"));
		assertEquals("song.mid", PlaylistAdapter.displayName("/x/song.mid"));
	}
}

