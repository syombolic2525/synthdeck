package com.xperia64.timidityae.gui;
import static org.junit.Assert.*;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;

public class WaterfallDirectionTest {
    private void feed(SpectrumView view, int tick, int hz) {
        for (int i = 0; i < view.left.length; i++)
            view.left[i] = view.right[i] = (float) Math.sin(2 * Math.PI * hz * i / 48000);
        view.frame = tick * 1920L;
        view.rate = 48000;
        view.elapsed = .04f;
        view.analyze();
    }
    private int sample(SpectrumView view, Bitmap image, int hz, int row) {
        float density = view.dp;
        int band = (int) (StereoSpectrum.BANDS * Math.log(hz / 32.0) / Math.log(18000.0 / 32.0));
        int x = (int) (32 * density
            + (image.getWidth() - (32 + 6) * density) * (band + .5f) / StereoSpectrum.BANDS);
        float top = image.getHeight() * .60f + 16 * density;
        int y = (int) (top + (image.getHeight() - top) * (row + .5f) / 72);
        return Color.green(image.getPixel(x, y));
    }

    @Test
    public void bandScrollsBetweenAudioReportsAndFreezesOnPause() {
        android.app.Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        inst.runOnMainSync(() -> {
            SpectrumView view = new SpectrumView(inst.getTargetContext(), null);
            Bitmap bitmap = Bitmap.createBitmap(460, 2400, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            // Put an isolated stripe inside the visible area, across the ring boundary.
            for (int i = 0; i <= 75; i++) feed(view, i, i == 71 ? 750 : 6000);
            view.advanceWaterfall(1000, true);
            view.plot(canvas, bitmap.getWidth(), 0, bitmap.getHeight());
            double previous = stripeCenter(view, bitmap);
            for (int ms : new int[]{8, 17, 25, 33, 40}) {
                // The output device reports its consumed frames in 40 ms batches.
                if (ms == 40) feed(view, 76, 6000);
                view.advanceWaterfall(1000 + ms, true);
                view.plot(canvas, bitmap.getWidth(), 0, bitmap.getHeight());
                double center = stripeCenter(view, bitmap);
                assertTrue("Stripe should advance at " + ms + " ms", center > previous + 0.5);
                assertTrue("Scroll should not jump a full row", center - previous < 7);
                previous = center;
            }
            view.advanceWaterfall(1050, false);
            view.plot(canvas, bitmap.getWidth(), 0, bitmap.getHeight());
            double paused = stripeCenter(view, bitmap);
            view.advanceWaterfall(2050, false);
            view.plot(canvas, bitmap.getWidth(), 0, bitmap.getHeight());
            assertEquals("Paused history must stay still", paused, stripeCenter(view, bitmap), .01);
            bitmap.recycle();
        });
    }

    private double stripeCenter(SpectrumView view, Bitmap image) {
        int band = (int) (StereoSpectrum.BANDS * Math.log(750.0 / 32.0) / Math.log(18000.0 / 32.0));
        int x = (int) (32 * view.dp + (image.getWidth() - (32 + 6) * view.dp) * (band + .5f) / StereoSpectrum.BANDS);
        float top = image.getHeight() * .60f + 16 * view.dp;
        float rowHeight = (image.getHeight() - top) / 72;
        double weighted = 0, sum = 0;
        for (int y = (int) (top + 1.5f * rowHeight); y < top + 8 * rowHeight; y++) {
            int weight = Math.max(0, Color.green(image.getPixel(x, y)) - 80);
            weighted += weight * y;
            sum += weight;
        }
        assertTrue("Synthetic stripe must be visible", sum > 0);
        return weighted / sum;
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion = 28)
    public void adjacentBandsKeepSharpEdgesOnSoftwareAndHardwareCanvas() {
        android.app.Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        inst.runOnMainSync(() -> {
            SpectrumView view = new SpectrumView(inst.getTargetContext(), null);
            for (int i = 0; i < 75; i++) feed(view, i, 750);
            int w = 1600, h = 1000;
            Bitmap raster = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            view.plot(new Canvas(raster), w, 0, h);
            assertCrispBandEdges(view, raster);
            android.graphics.Picture picture = new android.graphics.Picture();
            view.plot(picture.beginRecording(w, h), w, 0, h);
            picture.endRecording();
            Bitmap gpu = Bitmap.createBitmap(picture, w, h, Bitmap.Config.HARDWARE);
            Bitmap readback = gpu.copy(Bitmap.Config.ARGB_8888, false);
            assertCrispBandEdges(view, readback);
            readback.recycle(); gpu.recycle(); raster.recycle();
        });
    }

    private void assertCrispBandEdges(SpectrumView view, Bitmap image) {
        float left = 32 * view.dp;
        float bandWidth = (image.getWidth() - (32 + 6) * view.dp) / StereoSpectrum.BANDS;
        int y = (int) (image.getHeight() * .80f);
        int sharpTransitions = 0;
        for (int b = 1; b < StereoSpectrum.BANDS; b++) {
            float edge = left + b * bandWidth;
            int a = image.getPixel((int) (edge - bandWidth / 2), y);
            int z = image.getPixel((int) (edge + bandWidth / 2), y);
            if (Math.abs(Color.green(a) - Color.green(z)) < 40) continue;
            assertEquals("Left band bleeds at edge " + b, a, image.getPixel((int) edge - 2, y));
            assertEquals("Right band bleeds at edge " + b, z, image.getPixel((int) edge + 2, y));
            sharpTransitions++;
        }
        assertTrue("Fixture should have two contrasting frequency edges", sharpTransitions >= 2);
    }
    @Test
    public void newestToneIsAtTopAndMovesDownThroughRingWrap() {
        android.app.Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        inst.runOnMainSync(() -> {
            SpectrumView view = new SpectrumView(inst.getTargetContext(), null);
            Bitmap bitmap = Bitmap.createBitmap(1000, 1200, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            // 72nd write reaches head zero, then wraps again.
            for (int i = 0; i < 71; i++) feed(view, i, 6000);
            feed(view, 71, 750);
            view.plot(canvas, 1000, 0, 1200);
            assertTrue(sample(view, bitmap, 750, 0) > 160);
            assertTrue(sample(view, bitmap, 6000, 0) < 80);
            assertTrue(sample(view, bitmap, 6000, 1) > 160);
            feed(view, 72, 6000);
            view.plot(canvas, 1000, 0, 1200);
            assertTrue(sample(view, bitmap, 6000, 0) > 160);
            assertTrue(sample(view, bitmap, 750, 1) > 160);
            assertTrue(sample(view, bitmap, 6000, 2) > 160);
            bitmap.recycle();
        });
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion = 28)
    public void bottomEdgeNeverWrapsNewestRowAcrossRingWrap() {
        android.app.Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        inst.runOnMainSync(() -> {
            SpectrumView view = new SpectrumView(inst.getTargetContext(), null);
            int w = 1000, h = 1200;
            // Fill more than one full ring with quiet 6000 Hz history, then inject a bright 750 Hz tone at head.
            for (int i = 0; i < 80; i++) feed(view, i, 6000);
            feed(view, 80, 750);
            int band750 = (int) (StereoSpectrum.BANDS * Math.log(750.0 / 32.0) / Math.log(18000.0 / 32.0));
            int x750 = (int) (32 * view.dp + (w - (32 + 6) * view.dp) * (band750 + .5f) / StereoSpectrum.BANDS);
            float top = h * .60f + 16 * view.dp;
            float rowH = (h - top) / 72f;

            // Check across multiple sub-row scroll fractions including shift=0 and near-wrap.
            view.advanceWaterfall(1000, true);
            for (int ms : new int[]{0, 8, 17, 25, 33, 39}) {
                view.advanceWaterfall(1000 + ms, true);
                Bitmap raster = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                view.plot(new Canvas(raster), w, 0, h);
                for (int dy = 1; dy <= Math.max(2, (int) rowH); dy++) {
                    int bottomGreen = Color.green(raster.getPixel(x750, h - dy));
                    assertTrue("Newest 750Hz row leaked to bottom edge at ms=" + ms + " dy=" + dy
                            + " green=" + bottomGreen, bottomGreen < 80);
                }
                android.graphics.Picture picture = new android.graphics.Picture();
                view.plot(picture.beginRecording(w, h), w, 0, h);
                picture.endRecording();
                Bitmap gpu = Bitmap.createBitmap(picture, w, h, Bitmap.Config.HARDWARE);
                Bitmap readback = gpu.copy(Bitmap.Config.ARGB_8888, false);
                int gpuBottomGreen = Color.green(readback.getPixel(x750, h - 2));
                assertTrue("Hardware canvas leaked newest 750Hz row to bottom edge at ms=" + ms
                        + " green=" + gpuBottomGreen, gpuBottomGreen < 80);
                readback.recycle();
                gpu.recycle();
                raster.recycle();
            }
        });
    }
}
