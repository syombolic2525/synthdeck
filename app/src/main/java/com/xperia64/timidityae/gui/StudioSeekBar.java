package com.xperia64.timidityae.gui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;

import androidx.appcompat.widget.AppCompatSeekBar;

import com.google.android.material.color.MaterialColors;

/**
 * SeekBar subclass that overlays subtle A-B repeat range shading and A/B pins
 * directly on the progress track without changing the control's height.
 */
public class StudioSeekBar extends AppCompatSeekBar {

    private int repeatStart = -1;
    private int repeatEnd = -1;

    private final Paint rangePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint markerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rangeRect = new RectF();
    private final float dp;

    public StudioSeekBar(Context context) {
        this(context, null);
    }

    public StudioSeekBar(Context context, AttributeSet attrs) {
        this(context, attrs, androidx.appcompat.R.attr.seekBarStyle);
    }

    public StudioSeekBar(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        dp = context.getResources().getDisplayMetrics().density;
        int primary = MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimary, 0xFF00BFA5);
        int tertiary = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSecondary, primary);
        rangePaint.setStyle(Paint.Style.FILL);
        rangePaint.setColor((primary & 0x00FFFFFF) | 0x44000000);
        markerPaint.setStyle(Paint.Style.FILL);
        markerPaint.setColor(tertiary);
        labelPaint.setColor(primary);
        labelPaint.setTextSize(7.5f * dp);
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setFakeBoldText(true);
    }

    public void setRepeatRange(int start, int end) {
        if (this.repeatStart == start && this.repeatEnd == end) return;
        this.repeatStart = start;
        this.repeatEnd = end;
        invalidate();
    }

    public int getRepeatStart() {
        return repeatStart;
    }

    public int getRepeatEnd() {
        return repeatEnd;
    }

    @Override
    protected synchronized void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int max = getMax();
        if (max <= 0 || repeatStart < 0) return;

        int left = getPaddingLeft();
        int right = getWidth() - getPaddingRight();
        int trackW = right - left;
        if (trackW <= 0) return;

        float fracA = clamp01((float) repeatStart / (float) max);
        float xA = left + fracA * trackW;
        float cy = getHeight() * 0.5f;
        float halfBand = 3.5f * dp;
        float pinHalfH = 5.5f * dp;
        float pinW = 2.0f * dp;
        float labelY = Math.max(8.0f * dp, cy - pinHalfH - 1.5f * dp);

        if (repeatEnd > repeatStart) {
            float fracB = clamp01((float) repeatEnd / (float) max);
            float xB = left + fracB * trackW;
            rangeRect.set(xA, cy - halfBand, Math.max(xA + 2f * dp, xB), cy + halfBand);
            canvas.drawRoundRect(rangeRect, 2f * dp, 2f * dp, rangePaint);
            canvas.drawRoundRect(xB - pinW * 0.5f, cy - pinHalfH, xB + pinW * 0.5f, cy + pinHalfH,
                    dp, dp, markerPaint);
            canvas.drawText("B", clampX(xB, left + 5f * dp, right - 5f * dp), labelY, labelPaint);
        }

        canvas.drawRoundRect(xA - pinW * 0.5f, cy - pinHalfH, xA + pinW * 0.5f, cy + pinHalfH,
                dp, dp, markerPaint);
        canvas.drawText("A", clampX(xA, left + 5f * dp, right - 5f * dp), labelY, labelPaint);
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private static float clampX(float x, float min, float max) {
        return Math.max(min, Math.min(max, x));
    }
}
