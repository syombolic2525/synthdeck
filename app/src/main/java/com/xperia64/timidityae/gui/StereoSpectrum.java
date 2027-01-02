package com.xperia64.timidityae.gui;

import java.util.Arrays;

/** Two real signals share one complex FFT. Combine channel powers so opposite phase never cancels. */
public final class StereoSpectrum {
    static final int BANDS = 64;
    static final float FLOOR = -78f;
    static final int LOW_SAMPLES = 1024;
    static final int LOW_FFT_SIZE = AudioTap.FFT_SIZE;
    private static final double MIN_HZ = 32.0;
    private static final double CROSS_LO_HZ = 320.0;
    private static final double CROSS_HI_HZ = 520.0;

    final float[] db = new float[BANDS];
    private final float[] re = new float[AudioTap.FFT_SIZE], im = new float[AudioTap.FFT_SIZE];
    private final float[] lowRe = new float[LOW_FFT_SIZE], lowIm = new float[LOW_FFT_SIZE];
    private final float[] window = new float[re.length];
    private final float[] lowWindow = new float[LOW_SAMPLES];
    private final float[] scratchDecimL = new float[LOW_SAMPLES];
    private final float[] scratchDecimR = new float[LOW_SAMPLES];
    private final double[] lowBandPower = new double[BANDS];
    private final int[] first = new int[BANDS], last = new int[BANDS];
    private final int[] gateFirst = new int[BANDS], gateLast = new int[BANDS];
    private final int[] lowFirst = new int[BANDS], lowLast = new int[BANDS];
    private final float[] lowWeight = new float[BANDS];
    private float[] fir = new float[0];
    private int decim = 16;
    private int rate;
    private double maxHz = 18000.0;
    private double logRatio = Math.log(18000.0 / MIN_HZ);
    private boolean hasLowPower;

    StereoSpectrum() {
        for (int i = 0; i < window.length; i++)
            window[i] = (float) (.5 - .5 * Math.cos(2 * Math.PI * i / (window.length - 1)));
        for (int i = 0; i < lowWindow.length; i++)
            lowWindow[i] = (float) (.5 - .5 * Math.cos(2 * Math.PI * i / (lowWindow.length - 1)));
    }

    static int decimationForRate(int sampleRate) {
        if (sampleRate <= 24000) return 8;
        if (sampleRate <= 64000) return 16;
        return 32;
    }

    private static float[] buildFir(int decimation) {
        int taps = decimation * 5 - 1;
        if ((taps & 1) == 0) taps++;
        if (taps < 47) taps = 47;
        float[] coeffs = new float[taps];
        double fc = 0.20 / decimation;
        int half = taps / 2;
        double sum = 0.0;
        for (int i = 0; i < taps; i++) {
            int m = i - half;
            double sinc = (m == 0) ? (2.0 * fc) : (Math.sin(2.0 * Math.PI * fc * m) / (Math.PI * m));
            double a = 2.0 * Math.PI * i / (taps - 1);
            double blackman = 0.42 - 0.5 * Math.cos(a) + 0.08 * Math.cos(2.0 * a);
            double v = sinc * blackman;
            coeffs[i] = (float) v;
            sum += v;
        }
        if (sum != 0.0) {
            float inv = (float) (1.0 / sum);
            for (int i = 0; i < taps; i++) coeffs[i] *= inv;
        }
        return coeffs;
    }

    void ensureRate(int sampleRate) {
        if (sampleRate <= 0 || rate == sampleRate) return;
        int n = re.length;
        rate = sampleRate;
        maxHz = Math.max(MIN_HZ * 2.0, Math.min(18000.0, rate / 2.0));
        logRatio = Math.log(maxHz / MIN_HZ);
        decim = decimationForRate(rate);
        fir = buildFir(decim);
        double lowRate = rate / (double) decim;
        for (int b = 0; b < BANDS; b++) {
            double lo = MIN_HZ * Math.pow(maxHz / MIN_HZ, b / (double) BANDS);
            double hi = MIN_HZ * Math.pow(maxHz / MIN_HZ, (b + 1) / (double) BANDS);
            first[b] = Math.max(1, (int) Math.round(lo * n / rate));
            last[b] = Math.min(n / 2 - 1, Math.max(first[b], (int) Math.round(hi * n / rate) - 1));
            gateFirst[b] = Math.max(1, (int) Math.floor(lo * n / rate));
            gateLast[b] = Math.min(n / 2 - 1, Math.max(gateFirst[b], (int) Math.ceil(hi * n / rate)));
            lowFirst[b] = Math.max(1, (int) Math.round(lo * LOW_FFT_SIZE / lowRate));
            lowLast[b] = Math.min(LOW_FFT_SIZE / 2 - 1, Math.max(lowFirst[b], (int) Math.round(hi * LOW_FFT_SIZE / lowRate) - 1));
            double center = Math.sqrt(lo * hi);
            if (center <= CROSS_LO_HZ) {
                lowWeight[b] = 1f;
            } else if (center >= CROSS_HI_HZ) {
                lowWeight[b] = 0f;
            } else {
                lowWeight[b] = (float) ((CROSS_HI_HZ - center) / (CROSS_HI_HZ - CROSS_LO_HZ));
            }
        }
        hasLowPower = false;
        Arrays.fill(lowBandPower, 0.0);
    }

    int decimation() {
        return decim;
    }

    float[] fir() {
        return fir;
    }

    boolean hasLowBand() {
        return hasLowPower;
    }

    int lowBinFirst(int band) {
        return lowFirst[band];
    }

    int lowBinLast(int band) {
        return lowLast[band];
    }

    void clearLowBand() {
        hasLowPower = false;
        Arrays.fill(lowBandPower, 0.0);
    }

    public double maxHz() {
        return maxHz;
    }

    float position(double hz) {
        if (hz <= MIN_HZ) return 0f;
        return (float) (Math.log(hz / MIN_HZ) / logRatio);
    }

    void updateLowBand(float[] decimatedLeft, float[] decimatedRight, int sampleRate) {
        if (sampleRate <= 0 || decimatedLeft == null || decimatedRight == null
                || decimatedLeft.length < LOW_SAMPLES || decimatedRight.length < LOW_SAMPLES) {
            return;
        }
        ensureRate(sampleRate);
        int n = LOW_FFT_SIZE;
        for (int i = 0; i < LOW_SAMPLES; i++) {
            lowRe[i] = decimatedLeft[i] * lowWindow[i];
            lowIm[i] = decimatedRight[i] * lowWindow[i];
        }
        Arrays.fill(lowRe, LOW_SAMPLES, n, 0f);
        Arrays.fill(lowIm, LOW_SAMPLES, n, 0f);
        fft(lowRe, lowIm);
        double norm = 4.0 / ((LOW_SAMPLES - 1.0) * (LOW_SAMPLES - 1.0));
        for (int b = 0; b < BANDS; b++) {
            if (lowWeight[b] <= 0f) {
                lowBandPower[b] = 0.0;
                continue;
            }
            double power = 0.0;
            for (int k = lowFirst[b]; k <= lowLast[b]; k++) {
                double p = (double) lowRe[k] * lowRe[k] + (double) lowIm[k] * lowIm[k]
                        + (double) lowRe[n - k] * lowRe[n - k] + (double) lowIm[n - k] * lowIm[n - k];
                if (p > power) power = p;
            }
            lowBandPower[b] = power * norm;
        }
        hasLowPower = true;
    }

    void measure(float[] left, float[] right, int sampleRate) {
        measure(left, right, sampleRate, false);
    }

    void measure(float[] left, float[] right, float[] longLeft, float[] longRight, int validLongFrames, int sampleRate) {
        if (sampleRate <= 0) return;
        ensureRate(sampleRate);
        boolean useLow = false;
        if (longLeft != null && longRight != null && validLongFrames >= decim * 16) {
            int len = Math.min(longLeft.length, longRight.length);
            int windowFrames = LOW_SAMPLES * decim;
            int start = len - windowFrames;
            int validStart = len - Math.min(len, validLongFrames);
            int taps = fir.length;
            int half = taps >> 1;
            for (int i = 0; i < LOW_SAMPLES; i++) {
                int center = start + i * decim + (decim - 1);
                int baseIdx = center - half;
                float sumL = 0f;
                float sumR = 0f;
                if (baseIdx >= validStart && baseIdx + taps <= len) {
                    for (int t = 0; t < taps; t++) {
                        float w = fir[t];
                        sumL += longLeft[baseIdx + t] * w;
                        sumR += longRight[baseIdx + t] * w;
                    }
                } else {
                    for (int t = 0; t < taps; t++) {
                        int idx = baseIdx + t;
                        if (idx < validStart || idx >= len) continue;
                        float w = fir[t];
                        sumL += longLeft[idx] * w;
                        sumR += longRight[idx] * w;
                    }
                }
                scratchDecimL[i] = sumL;
                scratchDecimR[i] = sumR;
            }
            updateLowBand(scratchDecimL, scratchDecimR, sampleRate);
            useLow = true;
        }
        measure(left, right, sampleRate, useLow);
    }

    void measure(float[] left, float[] right, int sampleRate, boolean useCachedLow) {
        int n = re.length;
        if (sampleRate <= 0) return;
        ensureRate(sampleRate);
        for (int i = 0; i < n; i++) {
            re[i] = left[i] * window[i];
            im[i] = right[i] * window[i];
        }
        fft(re, im);
        double shortNorm = 4.0 / ((n - 1.0) * (n - 1.0));
        boolean blendLow = useCachedLow && hasLowPower;
        for (int b = 0; b < BANDS; b++) {
            double power = 0.0;
            for (int k = first[b]; k <= last[b]; k++) {
                double p = (double) re[k] * re[k] + (double) im[k] * im[k]
                        + (double) re[n - k] * re[n - k] + (double) im[n - k] * im[n - k];
                if (p > power) power = p;
            }
            double pShort = power * shortNorm;
            double finalPower = pShort;
            if (blendLow && lowWeight[b] > 0f) {
                double gateMax = power;
                for (int k = gateFirst[b]; k <= gateLast[b]; k++) {
                    if (k >= first[b] && k <= last[b]) continue;
                    double p = (double) re[k] * re[k] + (double) im[k] * im[k]
                            + (double) re[n - k] * re[n - k] + (double) im[n - k] * im[n - k];
                    if (p > gateMax) gateMax = p;
                }
                double pShortGate = gateMax * shortNorm;
                double pLow = Math.min(lowBandPower[b], 4.0 * pShortGate);
                double w = lowWeight[b];
                finalPower = w * pLow + (1.0 - w) * pShort;
            }
            db[b] = Math.max(FLOOR, (float) (10.0 * Math.log10(Math.max(1e-16, finalPower))));
        }
    }
    private static void fft(float[] re, float[] im) {
        final int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                float t = re[i];
                re[i] = re[j];
                re[j] = t;
                t = im[i];
                im[i] = im[j];
                im[j] = t;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            final double ang = -2.0 * Math.PI / len;
            final float wr = (float) Math.cos(ang);
            final float wi = (float) Math.sin(ang);
            for (int i = 0; i < n; i += len) {
                float cr = 1f, ci = 0f;
                for (int k = 0; k < len / 2; k++) {
                    final int a = i + k;
                    final int b = a + len / 2;
                    final float tr = re[b] * cr - im[b] * ci;
                    final float ti = re[b] * ci + im[b] * cr;
                    re[b] = re[a] - tr;
                    im[b] = im[a] - ti;
                    re[a] += tr;
                    im[a] += ti;
                    final float ncr = cr * wr - ci * wi;
                    ci = cr * wi + ci * wr;
                    cr = ncr;
                }
            }
        }
    }
}
