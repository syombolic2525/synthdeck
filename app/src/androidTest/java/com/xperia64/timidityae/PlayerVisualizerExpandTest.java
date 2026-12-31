package com.xperia64.timidityae;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.View;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.SettingsStorage;

import org.junit.Test;
import org.junit.runner.RunWith;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.action.ViewActions.scrollTo;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withContentDescription;
import static androidx.test.espresso.matcher.ViewMatchers.isSelected;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static org.hamcrest.Matchers.not;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class PlayerVisualizerExpandTest {

    @Test
    public void topBarKeepsControlsAcrossModesAndRecreate() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences prefs = SettingsStorage.prefs(context);
        boolean hadKeyboardMode = prefs.contains(Constants.sett_meter_keyboard_mode);
        boolean previousKeyboardMode = SettingsStorage.getMeterKeyboardMode(context);
        boolean hadLastView = prefs.contains(Constants.sett_last_player_view);
        int previousLastView = prefs.getInt(Constants.sett_last_player_view, 4);

        boolean hadStageMask = prefs.contains(SettingsStorage.PREF_EXPANDED_STAGE_MASK);
        int previousStageMask = SettingsStorage.getExpandedStageMask(context);
        SettingsStorage.setExpandedStageMask(context, 0);
        Intent intent = new Intent(context, TimidityActivity.class)
                .putExtra("fragmentpage", 1)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try (ActivityScenario<TimidityActivity> screen = ActivityScenario.launch(intent)) {
            onView(withId(R.id.modeRoll)).perform(scrollTo(), click());
            onView(withId(R.id.soundfontQuickSwitchButton)).check(matches(isDisplayed()));
            onView(withId(R.id.soundfontQuickSwitchButton))
                    .check(matches(withContentDescription(R.string.player_switch_soundfont)));
            onView(withId(R.id.playerOverflowButton)).check(matches(isDisplayed()));
            onView(withId(R.id.songTitle)).check(matches(isDisplayed()));
            onView(withId(R.id.seekBar)).check(matches(isDisplayed()));
            onView(withId(R.id.playButton)).check(matches(isDisplayed()));
            onView(withId(R.id.stopButton)).check(matches(isDisplayed()));

            screen.onActivity(activity -> {
                View midiContainer = activity.findViewById(R.id.midiContainer);
                View quickButton = activity.findViewById(R.id.soundfontQuickSwitchButton);
                View overflowButton = activity.findViewById(R.id.playerOverflowButton);
                View mainToolbar = activity.findViewById(R.id.main_toolbar);
                assertNotNull(quickButton);
                assertNotNull(overflowButton);
                assertEquals(View.VISIBLE, quickButton.getVisibility());
                assertEquals(View.VISIBLE, overflowButton.getVisibility());
                if (activity.findViewById(R.id.browse_pane) == null && mainToolbar != null) {
                    assertEquals(View.GONE, mainToolbar.getVisibility());
                }
                assertTrue(midiContainer.getHeight() > 0);
            });

            onView(withId(R.id.modeSpectrum)).perform(scrollTo(), click());
            onView(withId(R.id.playButton)).check(matches(isDisplayed()));

            onView(withId(R.id.modeMeters)).perform(scrollTo(), click());
            onView(withId(R.id.meterView)).check(matches(isDisplayed()));
            onView(withId(R.id.keyboardColumnsToggle)).check(matches(not(isDisplayed())));
            onView(withId(R.id.modeKeyboard)).perform(scrollTo(), click());
            onView(withId(R.id.keyboardColumnsToggle)).check(matches(isDisplayed()));
            screen.onActivity(activity -> activity.findViewById(R.id.expandStage).performClick());
            onView(withId(R.id.stageRestore)).check(matches(isDisplayed()));
            onView(withId(R.id.stagePlaybackStrip)).check(matches(isDisplayed()));
            onView(withId(R.id.modeMeters)).perform(scrollTo(), click());
            onView(withId(R.id.keyboardColumnsToggle)).check(matches(not(isDisplayed())));
            onView(withId(R.id.expandStage)).check(matches(isDisplayed()));
            onView(withId(R.id.stagePlaybackStrip)).check(matches(not(isDisplayed())));

            // Keyboard keeps its own expanded state when returning from Meters.
            onView(withId(R.id.modeKeyboard)).perform(scrollTo(), click());
            onView(withId(R.id.stageRestore)).check(matches(isDisplayed()));
            onView(withId(R.id.stagePlaybackStrip)).check(matches(isDisplayed()));
            screen.onActivity(activity -> activity.findViewById(R.id.stageRestore).performClick());
            onView(withId(R.id.expandStage)).check(matches(isDisplayed()));

            // The first tap after restoring the keyboard must switch modes, even on a narrow screen.
            onView(withId(R.id.modeSpectrum)).perform(scrollTo(), click()).check(matches(isSelected()));
            screen.onActivity(activity -> activity.findViewById(R.id.expandStage).performClick());
            onView(withId(R.id.stageRestore)).check(matches(isDisplayed()));
            onView(withId(R.id.modeLyrics)).perform(scrollTo(), click());
            onView(withId(R.id.playButton)).check(matches(isDisplayed()));

            screen.recreate();
            onView(withId(R.id.songTitle)).check(matches(isDisplayed()));
            onView(withId(R.id.expandStage)).check(matches(isDisplayed()));
            onView(withId(R.id.modeMeters)).perform(scrollTo(), click());
            onView(withId(R.id.expandStage)).check(matches(isDisplayed()));
            onView(withId(R.id.modeSpectrum)).perform(scrollTo(), click());
            onView(withId(R.id.stageRestore)).check(matches(isDisplayed()));
            onView(withId(R.id.modeKeyboard)).perform(scrollTo(), click());
            onView(withId(R.id.expandStage)).check(matches(isDisplayed()));
        } finally {
            if (hadStageMask) SettingsStorage.setExpandedStageMask(context, previousStageMask);
            else prefs.edit().remove(SettingsStorage.PREF_EXPANDED_STAGE_MASK).apply();
            if (hadKeyboardMode) SettingsStorage.setMeterKeyboardMode(context, previousKeyboardMode);
            else prefs.edit().remove(Constants.sett_meter_keyboard_mode).apply();
            if (hadLastView) {
                prefs.edit().putInt(Constants.sett_last_player_view, previousLastView).apply();
            } else {
                prefs.edit().remove(Constants.sett_last_player_view).apply();
            }
        }
    }
}
