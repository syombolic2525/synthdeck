package com.xperia64.timidityae.gui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;

/** Stage container that intercepts clear horizontal swipes to switch visualizers without blocking taps or vertical scrolls. */
public class SwipeStageLayout extends FrameLayout {
    public interface OnStageSwipeListener {
        void onStageSwipe(int delta);
    }

    private final int touchSlop;
    private final float swipeThresholdPx;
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
        swipeThresholdPx = 48f * context.getResources().getDisplayMetrics().density;
    }

    public void setOnStageSwipeListener(OnStageSwipeListener listener) {
        this.swipeListener = listener;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (swipeListener == null) return super.onInterceptTouchEvent(ev);
        if (ev.getPointerCount() > 1) { multiTouchCancelled = true;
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
                    swiping = true;
                    return true;
                }
                return false;
            }
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_UP:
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
        if (ev.getPointerCount() > 1) { multiTouchCancelled = true; swiping = false; return true; }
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
                return true;
            }
            case MotionEvent.ACTION_UP: {
                float dx = ev.getX() - downX;
                boolean wasSwiping = swiping;
                swiping = false;
                multiTouchCancelled = false;
                if (wasSwiping && Math.abs(dx) >= swipeThresholdPx) {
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
