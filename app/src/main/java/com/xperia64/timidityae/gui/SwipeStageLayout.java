package com.xperia64.timidityae.gui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * Stage container that intercepts clear horizontal swipes to switch visualizers
 * without blocking taps, vertical scrolls, horizontally scrollable child strips,
 * or multi-touch pinch zoom, while providing subtle drag-follow and haptic feedback.
 */
public class SwipeStageLayout extends FrameLayout {
    public interface OnStageSwipeListener {
        void onStageSwipe(int delta);
    }

    private final int touchSlop;
    private final float swipeThresholdPx;
    private final float maxDragOffsetPx;
    private OnStageSwipeListener swipeListener;
    private float downX;
    private float downY;
    private boolean swiping;
    private boolean multiTouchCancelled;

    public SwipeStageLayout(Context context) {
        this(context, null);
    }

    public SwipeStageLayout(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public SwipeStageLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        float dp = context.getResources().getDisplayMetrics().density;
        swipeThresholdPx = 48f * dp;
        maxDragOffsetPx = 24f * dp;
    }

    public void setOnStageSwipeListener(OnStageSwipeListener listener) {
        this.swipeListener = listener;
    }

    private boolean canChildConsumeHorizontal(View view, boolean checkSelf, int dx, int x, int y) {
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            int scrollX = view.getScrollX();
            int scrollY = view.getScrollY();
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View child = group.getChildAt(i);
                if (child.getVisibility() != VISIBLE) continue;
                int childX = x + scrollX - child.getLeft();
                int childY = y + scrollY - child.getTop();
                if (childX >= 0 && childX < child.getWidth() && childY >= 0 && childY < child.getHeight()) {
                    if (canChildConsumeHorizontal(child, true, dx, childX, childY)) {
                        return true;
                    }
                }
            }
        }
        if (checkSelf) {
            if (view.canScrollHorizontally(-dx)) return true;
            if (view instanceof TextView && ((TextView) view).hasSelection()) return true;
        }
        return false;
    }

    private void applyDragOffset(float dx) {
        float offset = Math.max(-maxDragOffsetPx, Math.min(maxDragOffsetPx, dx * 0.22f));
        for (int i = 0; i < getChildCount(); i++) {
            getChildAt(i).setTranslationX(offset);
        }
    }

    private void resetDragOffset(boolean animate) {
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (animate) {
                child.animate().translationX(0f).setDuration(140L).start();
            } else {
                child.animate().cancel();
                child.setTranslationX(0f);
            }
        }
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (swipeListener == null) return super.onInterceptTouchEvent(ev);
        if (ev.getPointerCount() > 1) {
            multiTouchCancelled = true;
            if (swiping) resetDragOffset(true);
            swiping = false;
            return false;
        }
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                swiping = false;
                multiTouchCancelled = false;
                return false;
            case MotionEvent.ACTION_MOVE: {
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                if (multiTouchCancelled) return false;
                if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                    if (canChildConsumeHorizontal(this, false, (int) dx, (int) ev.getX(), (int) ev.getY())) {
                        return false;
                    }
                    swiping = true;
                    return true;
                }
                return false;
            }
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_UP:
                if (swiping) resetDragOffset(true);
                swiping = false;
                multiTouchCancelled = false;
                return false;
            default:
                return super.onInterceptTouchEvent(ev);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (swipeListener == null) return super.onTouchEvent(ev);
        if (ev.getPointerCount() > 1) {
            multiTouchCancelled = true;
            if (swiping) resetDragOffset(true);
            swiping = false;
            return true;
        }
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                swiping = false;
                multiTouchCancelled = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                if (multiTouchCancelled) return true;
                if (!swiping && Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                    swiping = true;
                }
                if (swiping) {
                    applyDragOffset(dx);
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                float dx = ev.getX() - downX;
                boolean wasSwiping = swiping;
                swiping = false;
                multiTouchCancelled = false;
                if (wasSwiping && Math.abs(dx) >= swipeThresholdPx) {
                    resetDragOffset(false);
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    // Swipe left (dx < 0) -> next visualizer (+1); swipe right (dx > 0) -> previous (-1)
                    swipeListener.onStageSwipe(dx < 0 ? 1 : -1);
                    return true;
                }
                if (wasSwiping) {
                    resetDragOffset(true);
                } else {
                    performClick();
                }
                return wasSwiping || super.onTouchEvent(ev);
            }
            case MotionEvent.ACTION_CANCEL:
                if (swiping) resetDragOffset(true);
                swiping = false;
                multiTouchCancelled = false;
                return true;
            default:
                return super.onTouchEvent(ev);
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}
