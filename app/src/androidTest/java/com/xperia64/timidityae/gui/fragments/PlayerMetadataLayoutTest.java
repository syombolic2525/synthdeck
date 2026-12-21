package com.xperia64.timidityae.gui.fragments;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.Configuration;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.test.platform.app.InstrumentationRegistry;

import com.xperia64.timidityae.R;

import org.junit.Test;

public class PlayerMetadataLayoutTest {

	@Test
	public void visualizerHeightStaysFixedAcrossSongMetadata() {
		InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
			Context ctx = new ContextThemeWrapper(
					InstrumentationRegistry.getInstrumentation().getTargetContext(), R.style.Theme_TimidityAE);
			View root = LayoutInflater.from(ctx).inflate(R.layout.player, new FrameLayout(ctx), false);
			View stage = root.findViewById(R.id.midiContainer);
			View textBlock = root.findViewById(R.id.textWorkaround);
			TextView title = root.findViewById(R.id.songTitle);
			TextView file = root.findViewById(R.id.songFileName);
			TextView subtitle = root.findViewById(R.id.songSubtitle);
			TextView stats = root.findViewById(R.id.songStats);
			float d = ctx.getResources().getDisplayMetrics().density;
			int width = Math.round(392f * d), height = Math.round(800f * d);

			String[][] cases = {
					{"Embedded MIDI title", "track.mid", "1", "S23_SC88Pro_4fonts.cfg", "1", " \u00b7 138 BPM \u00b7 Key 0"},
					{"\u65e5\u672c\u8a9e\u306e\u66f2\u30bf\u30a4\u30c8\u30eb", "\u66f2\u540d_\u30d5\u30a1\u30a4\u30eb.mid", "1", "\u97f3\u6e90\u8a2d\u5b9a\u65e5\u672c\u8a9e.cfg", "1", " \u00b7 120 BPM \u00b7 Key +2"},
					{"\u66f2\u540d\ud83c\udfb5\u7d75\u6587\u5b57\ud83c\udfb9\u30c6\u30b9\u30c8", "\u30c6\u30b9\u30c8\ud83d\ude00.mid", "1", "Very_Long_Soundfont_Configuration.cfg", "1", " \u00b7 60 BPM \u00b7 Key -5"},
					{" ", "track.mid", "0", "Native MIDI", "1", ""},
					{" ", " ", "0", "", "0", ""}
			};
			int baseline = -1;
			String baselineCase = "";
			for (String[] item : cases) {
				title.setText(item[0]);
				file.setText(item[1]);
				file.setVisibility("1".equals(item[2]) ? View.VISIBLE : View.INVISIBLE);
				subtitle.setText(item[3]);
				subtitle.setVisibility(item[3].isEmpty() ? View.GONE : View.VISIBLE);
				stats.setText(item[5]);
				stats.setVisibility(item[5].isEmpty() ? View.GONE : View.VISIBLE);
				layout(root, width, height);
				int stageHeight = stage.getHeight();
				String detail = "title=" + title.getMeasuredHeight() + " file=" + file.getMeasuredHeight()
						+ " info=" + root.findViewById(R.id.songInfoRow).getMeasuredHeight()
						+ " block=" + textBlock.getMeasuredHeight();
				if (baseline < 0) {
					baseline = stageHeight;
					baselineCase = item[0] + " / " + detail;
					assertTrue("Title and visualizer need a small breathing gap",
							textBlock.getTop() - stage.getBottom() >= Math.round(7f * d));
				} else {
					assertEquals("Visualizer moved for '" + item[0] + "' vs '" + baselineCase + "' ("
							+ detail + ")", baseline, stageHeight);
				}
			}

			Configuration scaledConfig = new Configuration(ctx.getResources().getConfiguration());
			scaledConfig.fontScale = 1.3f;
			Context scaledCtx = new ContextThemeWrapper(
					ctx.createConfigurationContext(scaledConfig), R.style.Theme_TimidityAE);
			View scaledRoot = LayoutInflater.from(scaledCtx).inflate(R.layout.player, new FrameLayout(scaledCtx), false);
			View scaledStage = scaledRoot.findViewById(R.id.midiContainer);
			TextView scaledTitle = scaledRoot.findViewById(R.id.songTitle);
			TextView scaledFile = scaledRoot.findViewById(R.id.songFileName);
			TextView scaledSubtitle = scaledRoot.findViewById(R.id.songSubtitle);
			TextView scaledStats = scaledRoot.findViewById(R.id.songStats);
			scaledTitle.setText("\u66f2\u540d\ud83c\udfb5\u7d75\u6587\u5b57");
			scaledFile.setText("\u30c6\u30b9\u30c8\ud83d\ude00.mid");
			scaledFile.setVisibility(View.VISIBLE);
			scaledSubtitle.setText("\u97f3\u6e90\u8a2d\u5b9a\u65e5\u672c\u8a9e.cfg");
			scaledStats.setText(" \u00b7 120 BPM \u00b7 Key +2");
			layout(scaledRoot, width, height);
			int scaledFirst = scaledStage.getHeight();
			scaledTitle.setText(" ");
			scaledFile.setVisibility(View.INVISIBLE);
			scaledSubtitle.setVisibility(View.GONE);
			scaledStats.setVisibility(View.GONE);
			layout(scaledRoot, width, height);
			assertEquals("Scaled fonts must also keep the visualizer height", scaledFirst, scaledStage.getHeight());
		});
	}

	@Test
	public void longCfgMiddleEllipsizesWhileStatsStayIntactAndNamesMarquee() {
		InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
			Context ctx = new ContextThemeWrapper(
					InstrumentationRegistry.getInstrumentation().getTargetContext(), R.style.Theme_TimidityAE);
			View root = LayoutInflater.from(ctx).inflate(R.layout.player, new FrameLayout(ctx), false);
			LinearLayout row = root.findViewById(R.id.songInfoRow);
			TextView source = root.findViewById(R.id.songSubtitle);
			TextView stats = root.findViewById(R.id.songStats);
			TextView file = root.findViewById(R.id.songFileName);
			TextView title = root.findViewById(R.id.songTitle);

			assertEquals(TextUtils.TruncateAt.MARQUEE, title.getEllipsize());
			assertEquals(TextUtils.TruncateAt.MARQUEE, file.getEllipsize());
			assertEquals(TextUtils.TruncateAt.MIDDLE, source.getEllipsize());

			String longCfg = "Very_Long_Soundfont_Configuration_Name_For_S23_SC88Pro_Balanced_Final_Version.cfg";
			String statsText = " \u00b7 124 BPM \u00b7 Key 0";
			source.setText(longCfg);
			stats.setText(statsText);
			source.setVisibility(View.VISIBLE);
			stats.setVisibility(View.VISIBLE);
			int widthPx = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 340f,
					ctx.getResources().getDisplayMetrics()));
			int widthSpec = View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY);
			int heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
			row.measure(widthSpec, heightSpec);
			row.layout(0, 0, row.getMeasuredWidth(), row.getMeasuredHeight());

			PlayerFragment.fitSongInfoRow(row, source, stats);
			assertTrue(source.getMaxWidth() < source.getPaint().measureText(longCfg));
			row.measure(widthSpec, heightSpec);
			row.layout(0, 0, row.getMeasuredWidth(), row.getMeasuredHeight());

			assertNotNull(source.getLayout());
			assertTrue("long CFG name should be ellipsized", source.getLayout().getEllipsisCount(0) > 0);
			assertTrue(source.getMeasuredWidth() <= source.getMaxWidth());
			assertTrue(stats.getMeasuredWidth() >= Math.ceil(stats.getPaint().measureText(statsText)));
			assertTrue(source.getMeasuredWidth() + stats.getMeasuredWidth() <= widthPx + 1);
			assertEquals(statsText, stats.getText().toString());
		});
	}

	private static void layout(View root, int width, int height) {
		root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
				View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
		root.layout(0, 0, width, height);
	}
}
