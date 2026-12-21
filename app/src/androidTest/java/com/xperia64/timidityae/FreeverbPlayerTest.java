package com.xperia64.timidityae;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.SettingsStorage;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.Espresso.pressBack;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.action.ViewActions.scrollTo;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.junit.Assert.assertEquals;

@RunWith(AndroidJUnit4.class)
public class FreeverbPlayerTest {
	@Test
	public void playerCanTrimReverbAndRestoreTheSongMix() throws Exception {
		Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
		SharedPreferences prefs = SettingsStorage.prefs(context);
		boolean hadValue = prefs.contains(Constants.sett_freeverb_return);
		int previous = JNIHandler.freeverbReturn(context);
		Intent intent = new Intent(context, TimidityActivity.class)
				.putExtra("fragmentpage", 1).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
		File song = File.createTempFile("freeverb-", ".mid", context.getCacheDir());
		boolean started = false;
		try (ActivityScenario<TimidityActivity> screen = ActivityScenario.launch(intent)) {
			try (FileOutputStream out = new FileOutputStream(song)) {
				out.write(LiveInstrumentSwapTest.score(2000));
			}
			awaitState(JNIHandler.PlaybackState.STATE_IDLE);
			assertEquals(0, JNIHandler.play(song.getPath(), true));
			started = true;
			awaitState(JNIHandler.PlaybackState.STATE_PLAYING);
			openFreeverb();
			onView(withId(R.id.freeverbSlider)).perform(click());
			assertEquals(50, JNIHandler.freeverbReturn(context));
			pressBack();
			screen.recreate();
			openFreeverb();
			onView(withId(R.id.freeverbValue)).check(matches(withText(context.getString(R.string.freeverb_percent, 50))));
			onView(withId(R.id.freeverbReset)).perform(click());
			onView(withId(R.id.freeverbValue)).check(matches(withText(context.getString(R.string.freeverb_percent, 100))));
			assertEquals(100, JNIHandler.freeverbReturn(context));
		} finally {
			if (started) { JNIHandler.stop(); JNIHandler.waitForStop(); }
			song.delete();
			JNIHandler.setFreeverbReturn(context, previous);
			if (!hadValue) prefs.edit().remove(Constants.sett_freeverb_return).apply();
		}
	}

	private static void openFreeverb() {
		onView(withId(R.id.controlsButton)).perform(click());
		onView(withId(R.id.freeverbButton)).perform(scrollTo(), click());
	}

	private static void awaitState(JNIHandler.PlaybackState expected) throws InterruptedException {
		long deadline = SystemClock.elapsedRealtime() + 30000;
		while (JNIHandler.state != expected && SystemClock.elapsedRealtime() < deadline) Thread.sleep(50);
		assertEquals(expected, JNIHandler.state);
	}
}
