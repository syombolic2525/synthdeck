package com.xperia64.timidityae.gui;

import com.xperia64.timidityae.synth.MidiNoteTimeline;
import com.xperia64.timidityae.synth.MidiPartScore;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

public class MidiScoreCacheTest {

	@Before
	@After
	public void resetCache() {
		MidiScoreCache.clear();
	}

	private static byte[] simpleMidiBytes(int note) throws Exception {
		ByteArrayOutputStream file = new ByteArrayOutputStream();
		DataOutputStream out = new DataOutputStream(file);
		int[] track = {
				0, 0xc0, 0,
				10, 0x90, note, 100,
				40, 0x80, note, 0
		};
		out.writeBytes("MThd");
		out.writeInt(6);
		out.writeShort(0);
		out.writeShort(1);
		out.writeShort(500);
		out.writeBytes("MTrk");
		out.writeInt(track.length + 4);
		for (int b : track) out.writeByte(b);
		out.write(new byte[]{0, -1, 47, 0});
		return file.toByteArray();
	}

	private static MidiNoteTimeline parseSimpleTimeline(int note) throws Exception {
		return MidiNoteTimeline.parse(simpleMidiBytes(note));
	}

	private static MidiPartScore parseSimpleScore(int note, boolean trim) throws Exception {
		return MidiNoteTimeline.readParts(new ByteArrayInputStream(simpleMidiBytes(note)), trim);
	}

	@Test
	public void missThenHitReturnsSameInstance() throws Exception {
		assertNull(MidiScoreCache.getCached("/music/a.mid", 0));

		MidiNoteTimeline tl = parseSimpleTimeline(60);
		MidiScoreCache.put("/music/a.mid", 0, tl);

		assertSame(tl, MidiScoreCache.getCached("/music/a.mid", 0));
		assertNull(MidiScoreCache.getCached("/music/a.mid", 1));
		assertNull(MidiScoreCache.getCached("/music/b.mid", 0));
	}

	@Test
	public void keyReplacementEvictsPreviousEntryAndPartScore() throws Exception {
		MidiNoteTimeline tlA = parseSimpleTimeline(60);
		MidiPartScore scoreA = parseSimpleScore(60, false);
		MidiNoteTimeline tlB = parseSimpleTimeline(64);

		MidiScoreCache.put("/music/a.mid", 0, tlA);
		MidiScoreCache.putPartScore("/music/a.mid", 0, scoreA);
		assertSame(tlA, MidiScoreCache.getCached("/music/a.mid", 0));
		assertSame(scoreA, MidiScoreCache.getCachedPartScore("/music/a.mid", 0));

		// Same path, different trim replaces the single slot and clears stale part score.
		MidiScoreCache.put("/music/a.mid", 1, tlB);
		assertNull(MidiScoreCache.getCached("/music/a.mid", 0));
		assertNull(MidiScoreCache.getCachedPartScore("/music/a.mid", 0));
		assertSame(tlB, MidiScoreCache.getCached("/music/a.mid", 1));

		// Different path replaces again.
		MidiScoreCache.put("/music/b.mid", 1, tlA);
		assertNull(MidiScoreCache.getCached("/music/a.mid", 1));
		assertSame(tlA, MidiScoreCache.getCached("/music/b.mid", 1));
		assertNotSame(tlB, MidiScoreCache.getCached("/music/b.mid", 1));
	}

	@Test
	public void getOrParseInvokesParserOnlyOnMiss() throws Exception {
		MidiNoteTimeline tl = parseSimpleTimeline(67);
		AtomicInteger calls = new AtomicInteger(0);

		MidiNoteTimeline first = MidiScoreCache.getOrParse("/music/song.mid", 0, () -> {
			calls.incrementAndGet();
			return tl;
		});
		MidiNoteTimeline second = MidiScoreCache.getOrParse("/music/song.mid", 0, () -> {
			calls.incrementAndGet();
			return tl;
		});

		assertSame(tl, first);
		assertSame(tl, second);
		assertEquals(1, calls.get());
	}

	@Test
	public void clearRemovesTimelineAndPartScoreAndNullOrEmptyPathIgnored() throws Exception {
		MidiNoteTimeline tl = parseSimpleTimeline(62);
		MidiPartScore score = parseSimpleScore(62, true);

		MidiScoreCache.put(null, 0, tl);
		MidiScoreCache.put("", 0, tl);
		assertNull(MidiScoreCache.getCached(null, 0));
		assertNull(MidiScoreCache.getCached("", 0));

		MidiScoreCache.put("/music/c.mid", 1, tl);
		MidiScoreCache.putPartScore("/music/c.mid", 1, score);
		assertSame(tl, MidiScoreCache.getCached("/music/c.mid", 1));
		assertSame(score, MidiScoreCache.getCachedPartScore("/music/c.mid", 1));

		MidiScoreCache.clear();
		assertNull(MidiScoreCache.getCached("/music/c.mid", 1));
		assertNull(MidiScoreCache.getCachedPartScore("/music/c.mid", 1));
	}
}
