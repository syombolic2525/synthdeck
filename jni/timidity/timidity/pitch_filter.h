#ifndef SYNTHDECK_PITCH_FILTER_H
#define SYNTHDECK_PITCH_FILTER_H

#include <math.h>

/* Gaussian interpolation alone does not remove frequencies above the new
 * Nyquist limit when a sample is played faster. Tabulate a Blackman-windowed
 * low-pass sinc once, outside the render loop. Interpolate in both phase and
 * bandwidth so pitch bends don't step through discrete filter settings. */
enum { SD_TAPS = 48, SD_PHASES = 128, SD_BANDS = 32 };
static float sd_kernel[SD_BANDS + 1][SD_PHASES + 1][SD_TAPS];

static void sd_init_pitch_filter(void)
{
    static int initialized;
    if (initialized) return;
    const double pi = 3.14159265358979323846;
    for (int p = 0; p <= SD_PHASES; ++p) {
        double window[SD_TAPS], x[SD_TAPS];
        for (int k = 0; k < SD_TAPS; ++k) {
            x[k] = pi * (k - (SD_TAPS / 2 - 1) - (double)p / SD_PHASES);
            double a = x[k] * (2.0 / SD_TAPS);
            window[k] = 0.42 + 0.5 * cos(a) + 0.08 * cos(2.0 * a);
        }
        for (int b = 0; b <= SD_BANDS; ++b) {
            float *row = sd_kernel[b][p];
            double sum = 0;
            for (int k = 0; k < SD_TAPS; ++k) {
                double t = x[k] * ((double)b / SD_BANDS);
                double c = window[k] * (t == 0 ? 1.0 : sin(t) / t);
                row[k] = (float)c;
                sum += c;
            }
            for (int k = 0; k < SD_TAPS; ++k) row[k] /= sum;
        }
    }
    initialized = 1;
}

/* phase in [0,1), cutoff in [0,1]. Keep four independent accumulators so
 * short dot products vectorize without globally enabling fast-math. */
static inline float sd_filter_sample(const sample_t *s, float phase, float cutoff)
{
    float band = cutoff * SD_BANDS;
    int b = (int)band;
    if (b >= SD_BANDS) b = SD_BANDS - 1;
    float mix = band - b;
    float pos = phase * SD_PHASES;
    int p = (int)pos;
    float frac = pos - p;
    const float *lo = sd_kernel[b][p], *hi = sd_kernel[b + 1][p];
    const float *lo1 = sd_kernel[b][p + 1], *hi1 = sd_kernel[b + 1][p + 1];
    float acc[4] = {0};
    for (int k = 0; k < SD_TAPS; k += 4) {
        for (int j = 0; j < 4; ++j) {
            int i = k + j;
            float a = lo[i] + frac * (lo1[i] - lo[i]);
            float z = hi[i] + frac * (hi1[i] - hi[i]);
            acc[j] += s[i] * (a + mix * (z - a));
        }
    }
    return (acc[0] + acc[1]) + (acc[2] + acc[3]);
}
#endif
