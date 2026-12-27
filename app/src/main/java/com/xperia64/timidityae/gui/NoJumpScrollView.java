/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 * <p>
 * This program is free software: you can redistribute it and/or modify it under
 * the terms of the GNU Public License as published by the Free Software
 * Foundation, either version 2 of the License, or (at your option) any later
 * version.
 ******************************************************************************/
package com.xperia64.timidityae.gui;

import android.content.Context;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.widget.ScrollView;

/**
 * ScrollView that suppresses automatic focus/selection-driven jumps (such as
 * {@code TextView} with {@code textIsSelectable="true"} calling
 * {@code bringPointIntoView} during {@code setText}). Explicit user scrolling
 * and programmatic {@code scrollTo}/{@code smoothScrollTo} remain unaffected.
 */
public class NoJumpScrollView extends ScrollView {

	public NoJumpScrollView(Context context) {
		super(context);
	}

	public NoJumpScrollView(Context context, AttributeSet attrs) {
		super(context, attrs);
	}

	public NoJumpScrollView(Context context, AttributeSet attrs, int defStyleAttr) {
		super(context, attrs, defStyleAttr);
	}

	@Override
	protected int computeScrollDeltaToGetChildRectOnScreen(Rect rect) {
		return 0;
	}
}
