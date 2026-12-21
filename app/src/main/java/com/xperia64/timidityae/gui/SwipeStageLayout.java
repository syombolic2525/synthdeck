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
 * Stage container that switches visualizers only on brisk, short-duration
 * horizontal flicks without pulling the stage sideways, leaving slow drags
 * (such as FFT crosshair scrubbing) completely uninterrupted.
 */
public class SwipeStageLayout extends FrameLayout {
    public interface OnStageSwipeListener {
        void onStageSwipe(int delta);
    }

    static final long MAX_INTERCEPT_ELAPSED_MS = 280L;
    static final long MAX_COMMIT_ELAPSED_MS = 420L;

    private final int touchSlop;
    private final float dp;
    private final float minFlingVelocityPx;
    private final float interceptSlopPx;
    private OnStageSwipeListener swipeListener;
    private VelocityTracker velocityTracker;
    private long lastTrackedTime = Long.MIN_VALUE;
    private int lastTrackedAction = -1;
    private float downX;
    private float downY;
    private long downTime;
    private boolean swiping;
    private boolean multiTouchCancelled;
    private boolean verticalScrollLocked;
    private boolean slowTouchLocked;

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
        interceptSlopPx = Math.max(touchSlop * 2f, 22f * dp);
    }

    static boolean shouldInterceptSwipe(
            float dx, float dy, float velocityX, float velocityY, long elapsedMs,
            float interceptSlopPx, float dp, float minFlingVelocityPx) {
        if (elapsedMs > MAX_INTERCEPT_ELAPSED_MS) return false;
        if (Math.abs(dx) <= interceptSlopPx || Math.abs(dx) <= Math.abs(dy) * 2.0f) return false;
        if ((dx > 0f && velocityX <= 0f) || (dx < 0f && velocityX >= 0f)) return false;
        float minInterceptVel = Math.max(minFlingVelocityPx * 3.5f, 320f * dp);
        return Math.abs(velocityX) >= minInterceptVel && Math.abs(velocityX) > Math.abs(velocityY) * 1.5f;
    }

    static boolean shouldCommitSwipe(
            float dx, float velocityX, float velocityY, long elapsedMs,
            int widthPx, float dp, float minFlingVelocityPx) {
        if (elapsedMs > MAX_COMMIT_ELAPSED_MS) return false;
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

    private void resetGestureState() {
        resetVelocityTracker();
        swiping = false;
        multiTouchCancelled = false;
        verticalScrollLocked = false;
        slowTouchLocked = false;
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

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (swipeListener == null) return super.onInterceptTouchEvent(ev);
        if (ev.getPointerCount() > 1) {
            multiTouchCancelled = true;
            resetVelocityTracker();
            swiping = false;
            return false;
        }
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                downTime = ev.getEventTime();
                resetGestureState();
                trackMotionEvent(ev);
                return false;
            case MotionEvent.ACTION_MOVE: {
                trackMotionEvent(ev);
                if (multiTouchCancelled || verticalScrollLocked || slowTouchLocked) return false;
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                long elapsed = Math.max(0L, ev.getEventTime() - downTime);
                if (!swiping && Math.abs(dy) > touchSlop && Math.abs(dy) >= Math.abs(dx)) {
                    verticalScrollLocked = true;
                    return false;
                }
                if (!swiping && elapsed > MAX_INTERCEPT_ELAPSED_MS) {
                    slowTouchLocked = true;
                    return false;
                }
                if (Math.abs(dx) > interceptSlopPx) {
                    velocityTracker.computeCurrentVelocity(1000);
                    float vx = velocityTracker.getXVelocity();
                    float vy = velocityTracker.getYVelocity();
                    if (shouldInterceptSwipe(dx, dy, vx, vy, elapsed, interceptSlopPx, dp, minFlingVelocityPx)) {
                        if (canChildConsumeHorizontal(this, false, (int) dx, (int) ev.getX(), (int) ev.getY())) {
                            return false;
                        }
                        swiping = true;
                        return true;
                    } else if (Math.abs(dx) > Math.abs(dy) * 1.5f) {
                        slowTouchLocked = true;
                        return false;
                    }
                }
                return false;
            }
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_UP:
                resetGestureState();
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
            swiping = false;
            return true;
        }
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                downTime = ev.getEventTime();
                resetGestureState();
                trackMotionEvent(ev);
                return true;
            case MotionEvent.ACTION_MOVE: {
                trackMotionEvent(ev);
                if (multiTouchCancelled || verticalScrollLocked || slowTouchLocked) return true;
                if (!swiping) {
                    float dx = ev.getX() - downX;
                    float dy = ev.getY() - downY;
                    long elapsed = Math.max(0L, ev.getEventTime() - downTime);
                    if (Math.abs(dy) > touchSlop && Math.abs(dy) >= Math.abs(dx)) {
                        verticalScrollLocked = true;
                        return true;
                    }
                    if (elapsed > MAX_INTERCEPT_ELAPSED_MS) {
                        slowTouchLocked = true;
                        return true;
                    }
                    if (Math.abs(dx) > interceptSlopPx) {
                        velocityTracker.computeCurrentVelocity(1000);
                        float vx = velocityTracker.getXVelocity();
                        float vy = velocityTracker.getYVelocity();
                        if (shouldInterceptSwipe(dx, dy, vx, vy, elapsed, interceptSlopPx, dp, minFlingVelocityPx)) {
                            swiping = true;
                        } else if (Math.abs(dx) > Math.abs(dy) * 1.5f) {
                            slowTouchLocked = true;
                        }
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                trackMotionEvent(ev);
                float dx = ev.getX() - downX;
                long elapsed = Math.max(0L, ev.getEventTime() - downTime);
                float vx = 0f;
                float vy = 0f;
                if (velocityTracker != null) {
                    velocityTracker.computeCurrentVelocity(1000);
                    vx = velocityTracker.getXVelocity();
                    vy = velocityTracker.getYVelocity();
                }
                boolean wasSwiping = swiping;
                resetGestureState();
                if (wasSwiping && shouldCommitSwipe(dx, vx, vy, elapsed, getWidth(), dp, minFlingVelocityPx)) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    // Swipe left (dx < 0) -> next visualizer (+1); swipe right (dx > 0) -> previous (-1)
                    swipeListener.onStageSwipe(dx < 0 ? 1 : -1);
                    return true;
                }
                if (!wasSwiping) {
                    performClick();
                }
                return wasSwiping || super.onTouchEvent(ev);
            }
            case MotionEvent.ACTION_CANCEL:
                resetGestureState();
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
