package com.xperia64.timidityae.gui;

/** Sample peak and root mean square, relative to 16-bit digital full scale. */
final class StereoLevels {
    static final float FLOOR = -72;
    final float[] rms = new float[2], peak = new float[2];
    void measure(float[] left, float[] right, int frames) {
        for (int ch = 0; ch < 2; ch++) {
            float[] pcm = ch == 0 ? left : right;
            if (pcm == null || pcm.length == 0) {
                rms[ch] = FLOOR;
                peak[ch] = FLOOR;
                continue;
            }
            int n = Math.min(pcm.length, Math.max(1, frames));
            double sum = 0;
            float max = 0;
            for (int i = pcm.length - n; i < pcm.length; i++) {
                float s = pcm[i];
                if (!Float.isFinite(s)) s = 0f;
                max = Math.max(max, Math.abs(s));
                sum += s * s;
            }
            rms[ch] = db(Math.sqrt(sum / n));
            peak[ch] = db(max);
        }
    }
    private static float db(double linear) {
        return Math.max(FLOOR, (float) (20 * Math.log10(Math.max(1e-9, linear))));
    }
}
