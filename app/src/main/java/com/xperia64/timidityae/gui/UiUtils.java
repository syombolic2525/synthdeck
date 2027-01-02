/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui;

import android.content.Context;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.xperia64.timidityae.R;

/**
 * Shared UI helpers for programmatically constructed dialogs and controls.
 */
public final class UiUtils {

	private UiUtils() {
	}

	public static int dp(Context ctx, int value) {
		return Math.round(value * ctx.getResources().getDisplayMetrics().density);
	}

	public static int resolveThemeColor(Context ctx, int attr, int fallback) {
		TypedValue tv = new TypedValue();
		return ctx.getTheme().resolveAttribute(attr, tv, true) ? tv.data : fallback;
	}

	public static TextView makeRangeLabel(Context ctx, String text, int gravity, int color) {
		TextView tv = new TextView(ctx);
		tv.setText(text);
		tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
		tv.setTextColor(color);
		tv.setGravity(gravity);
		tv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
		return tv;
	}

	public static TextView makeChipButton(Context ctx, String text, int textColor) {
		TextView tv = new TextView(ctx);
		tv.setText(text);
		tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
		tv.setTextColor(textColor);
		tv.setGravity(Gravity.CENTER);
		tv.setClickable(true);
		tv.setFocusable(true);
		tv.setBackgroundResource(R.drawable.bg_studio_chip);
		tv.setPadding(dp(ctx, 12), dp(ctx, 7), dp(ctx, 12), dp(ctx, 7));
		return tv;
	}
}
