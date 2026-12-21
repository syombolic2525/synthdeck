package com.xperia64.timidityae.gui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * Stage container that intercepts brisk, intentional horizontal swipes to switch
 * visualizers while ignoring slow drags, taps, vertical scrolls, horizontally
 * scrollable child strips, and multi-touch pinch zoom.
 */
public class SwipeStageLayout extends FrameLayout {
    public interface OnStageSwipeListener {
        void onStageSwipe(int delta);
    }

    private final int touchSlop;
    private final float dp;
    private final float minFlingVelocityPx;
    private final float interceptSlopPx;
    private final float maxDragOffsetPx;
    private OnStageSwipeListener swipeListener;
    private VelocityTracker velocityTracker;
    private long lastTrackedTime = Long.MIN_VALUE;
    private int lastTrackedAction = -1;
    private float downX;
    private float downY;
    private boolean swiping;
    private boolean multiTouchCancelled;
    private boolean verticalScrollLocked;

    public SwipeStageLayout(Context context) {
        this(context, null);
    }

    public SwipeStageLayout(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public SwipeStageLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        ViewConfiguration vc = ViewConfiguration.get(context);
        touchSlop = vc.getScaledTouchSlop();
        dp = context.getResources().getDisplayMetrics().density;
        minFlingVelocityPx = vc.getScaledMinimumFlingVelocity();
        interceptSlopPx = Math.max(touchSlop * 2f, 20f * dp);
        maxDragOffsetPx = 18f * dp;
    }

    static boolean shouldCommitSwipe(
            float dx, float velocityX, float velocityY,
            int widthPx, float dp, float minFlingVelocityPx) {
        float minDist = Math.max(56f * dp, widthPx * 0.16f);
        if (Math.abs(dx) < minDist) return false;
        if ((dx > 0f && velocityX <= 0f) || (dx < 0f && velocityX >= 0f)) return false;
        float minVel = Math.max(minFlingVelocityPx * 4f, 360f * dp);
        if (Math.abs(velocityX) < minVel) return false;
        return Math.abs(velocityX) > Math.abs(velocityY) * 1.4f;
    }

    public void setOnStageSwipeListener(OnStageSwipeListener listener) {
        this.swipeListener = listener;
    }

    private void resetVelocityTracker() {
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
        lastTrackedTime = Long.MIN_VALUE;
        lastTrackedAction = -1;
    }

    private void trackMotionEvent(MotionEvent ev) {
        if (velocityTracker == null) {
            velocityTracker = VelocityTracker.obtain();
        }
        long eventTime = ev.getEventTime();
        int action = ev.getActionMasked();
        if (eventTime == lastTrackedTime && action == lastTrackedAction) {
            return;
        }
        velocityTracker.addMovement(ev);
        lastTrackedTime = eventTime;
        lastTrackedAction = action;
    }

    @Override
    protected void onDetachedFromWindow() {
        resetVelocityTracker();
        super.onDetachedFromWindow();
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
        float offset = Math.max(-maxDragOffsetPx, Math.min(maxDragOffsetPx, dx * 0.15f));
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
            resetVelocityTracker();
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
                verticalScrollLocked = false;
                resetVelocityTracker();
                trackMotionEvent(ev);
                return false;
            case MotionEvent.ACTION_MOVE: {
                trackMotionEvent(ev);
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                if (multiTouchCancelled || verticalScrollLocked) return false;
                if (!swiping && Math.abs(dy) > touchSlop && Math.abs(dy) >= Math.abs(dx)) {
                    verticalScrollLocked = true;
                    return false;
                }
                if (Math.abs(dx) > interceptSlopPx && Math.abs(dx) > Math.abs(dy) * 2.0f) {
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
                resetVelocityTracker();
                if (swiping) resetDragOffset(true);
                swiping = false;
                multiTouchCancelled = false;
                verticalScrollLocked = false;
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
            resetVelocityTracker();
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
                verticalScrollLocked = false;
                resetVelocityTracker();
                trackMotionEvent(ev);
                return true;
            case MotionEvent.ACTION_MOVE: {
                trackMotionEvent(ev);
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                if (multiTouchCancelled || verticalScrollLocked) return true;
                if (!swiping && Math.abs(dy) > touchSlop && Math.abs(dy) >= Math.abs(dx)) {
                    verticalScrollLocked = true;
                    return true;
                }
                if (!swiping && Math.abs(dx) > interceptSlopPx && Math.abs(dx) > Math.abs(dy) * 2.0f) {
                    swiping = true;
                }
                if (swiping) {
                    applyDragOffset(dx);
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                trackMotionEvent(ev);
                float dx = ev.getX() - downX;
                float vx = 0f;
                float vy = 0f;
                if (velocityTracker != null) {
                    velocityTracker.computeCurrentVelocity(1000);
                    vx = velocityTracker.getXVelocity();
                    vy = velocityTracker.getYVelocity();
                }
                resetVelocityTracker();
                boolean wasSwiping = swiping;
                swiping = false;
                multiTouchCancelled = false;
                verticalScrollLocked = false;
                if (wasSwiping && shouldCommitSwipe(dx, vx, vy, getWidth(), dp, minFlingVelocityPx)) {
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
                resetVelocityTracker();
                if (swiping) resetDragOffset(true);
                swiping = false;
                multiTouchCancelled = false;
                verticalScrollLocked = false;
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
