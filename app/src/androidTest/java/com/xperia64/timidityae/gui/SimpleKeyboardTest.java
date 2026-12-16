package com.xperia64.timidityae.gui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;

import androidx.test.platform.app.InstrumentationRegistry;

import com.xperia64.timidityae.synth.MidiNoteTimeline;

import org.junit.Test;

import static org.junit.Assert.*;

public class SimpleKeyboardTest {
	private static final int W = 1040, H = 1056;

	@Test
	public void keysLightWithoutMovingOrFading() {
		Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
		InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
			for (boolean vertical : new boolean[]{false, true}) {
				for (int note : new int[]{62, 63}) checkKey(context, vertical, note);
			}
		});
	}

	static void checkKey(Context context, boolean vertical, int note) {
		PianoRollView view = new PianoRollView(context);
		view.layout(0, 0, W, H);
		view.setVerticalFalling(vertical);
		view.setKeyDepthEnabled(false);
		view.setKeyLightEnabled(true);
		Bitmap frame = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
		Bitmap idle = keys(view, frame);
		int[] live = new int[4];
		live[note / 32] = 1 << (note % 32);
		view.push(live);
		Bitmap lit = keys(view, frame);
		assertFalse(lit.sameAs(idle));
		checkGlow(view, frame, note, true);
		int x = vertical ? (int) (PianoRollView.continuousKeyCenterUnit(note) * 20) : 2;
		int y = vertical ? 2 : H - (note - PianoRollView.NOTE_LOW) * 12 - 6;
		int color = lit.getPixel(x, y);
		assertNotEquals(idle.getPixel(x, y), color);
		int span = vertical ? lit.getHeight() : lit.getWidth();
		int end = note == 63 ? (int) (span * 0.60f) : span - 2;
		for (int i = 2; i < end; i++) {
			assertEquals(color, lit.getPixel(vertical ? x : i, vertical ? i : y));
		}
		if (!vertical && note == 63) {
			assertEquals(idle.getPixel(span - 4, y), lit.getPixel(span - 4, y));
		}
		view.push(null);
		assertTrue(idle.sameAs(keys(view, frame)));

		// Bend one semitone at 250 ms. The pedal holds the sound from 500 to 1000 ms.
		for (int velocity : new int[]{10, 127}) {
			MidiNoteTimeline song = MidiNoteTimeline.parse(new byte[]{
					'M','T','h','d', 0,0,0,6, 0,0, 0,1, 0,96,
					'M','T','r','k', 0,0,0,24,
					0,(byte)0xb0,64,127, 0,(byte)0x90,(byte)note,(byte)velocity,
					48,(byte)0xe0,0,96, 48,(byte)0x80,(byte)note,0,
					96,(byte)0xb0,64,0, 0,(byte)0xff,47,0});
			assertNotNull(song);
			assertEquals(1f, song.pitchBendSemisAt(0, 320), 0.01f);
			view.setTimeline(song);
			view.setPlayheadMsImmediate(0);
			assertTrue(lit.sameAs(keys(view, frame)));
			view.setPlayheadMsImmediate(320);
			assertTrue(lit.sameAs(keys(view, frame)));
			checkGlow(view, frame, note, true);
			view.setKeyDepthEnabled(true);
			assertFalse(lit.sameAs(keys(view, frame)));
			checkGlow(view, frame, note + 1, false);
			view.setKeyDepthEnabled(false);
			assertTrue(lit.sameAs(keys(view, frame)));
			view.setPlayheadMsImmediate(500);
			assertTrue(idle.sameAs(keys(view, frame)));
			Bitmap released = edge(view, frame, note);
			view.setKeyLightEnabled(false);
			assertTrue(released.sameAs(edge(view, frame, note)));
			view.setKeyLightEnabled(true);
		}

		// Even when the roll gives a very short bar a minimum width, the key must release.
		view.setTimeline(MidiNoteTimeline.parse(new byte[]{
				'M','T','h','d', 0,0,0,6, 0,0, 0,1, 0,96,
				'M','T','r','k', 0,0,0,12,
				0,(byte)0x90,(byte)note,100, 2,(byte)0x80,(byte)note,0, 0,(byte)0xff,47,0}));
		view.setPlayheadMsImmediate(0);
		assertTrue(lit.sameAs(keys(view, frame)));
		view.setPlayheadMsImmediate(15);
		assertTrue(idle.sameAs(keys(view, frame)));
	}

	private static void checkGlow(PianoRollView view, Bitmap frame, int note, boolean flat) {
		view.setKeyLightEnabled(false);
		Bitmap unlit = edge(view, frame, note);
		Bitmap keyFaces = keys(view, frame);
		view.setKeyLightEnabled(true);
		assertFalse("Missing glow at the keyboard edge", unlit.sameAs(edge(view, frame, note)));
		if (flat) assertTrue("Glow changed flat keys", keyFaces.sameAs(keys(view, frame)));
	}

	private static Bitmap edge(PianoRollView view, Bitmap frame, int note) {
		view.draw(new Canvas(frame));
		float density = view.getResources().getDisplayMetrics().density;
		if (view.isVerticalFalling()) {
			int center = Math.round(PianoRollView.continuousKeyCenterUnit(note) * W / 52);
			int bottom = H - (int) Math.min(H * .20f, 48 * density);
			return Bitmap.createBitmap(frame, center - 8, bottom - 12, 16, 8);
		}
		int center = H - (note - PianoRollView.NOTE_LOW) * 12 - 6;
		int left = (int) Math.min(W * .125f, 30 * density);
		return Bitmap.createBitmap(frame, left + 4, center - 5, 8, 10);
	}

	private static Bitmap keys(PianoRollView view, Bitmap frame) {
		view.draw(new Canvas(frame));
		float density = view.getResources().getDisplayMetrics().density;
		// Exclude the strike line shared by the roll and the keyboard.
		if (view.isVerticalFalling()) {
			int top = H - (int) Math.min(H * .20f, 48 * density) + 2;
			return Bitmap.createBitmap(frame, 0, top, W, H - top);
		}
		return Bitmap.createBitmap(frame, 0, 0, (int) Math.min(W * .125f, 30 * density) - 3, H);
	}
}
