#ifndef SYNTHDECK_PEAK_LIMITER_H
#define SYNTHDECK_PEAK_LIMITER_H

#include <math.h>
#include <stddef.h>

/* One envelope per stream. Zero-initialization starts at unity gain. */
typedef struct {
    double gain; /* avoid release stalling within a float ULP at high rates */
    int hold;
} PeakLimiter;

static inline float sd_peak_gain(float l, float r, float ceiling)
{
    float peak = fmaxf(fabsf(l), fabsf(r));
    return peak > ceiling ? ceiling / peak : 1.0f;
}

/* Look ahead only within PCM already rendered. No extra samples or tail to
 * flush. At a callback boundary the first sample is still peak protected.
 * One gain for both channels keeps the stereo image fixed. */
static inline void sd_limit(PeakLimiter *state, float *left, float *right,
                            int stride, int frames, int rate, float ceiling)
{
    if (!state || !left || frames <= 0 || stride <= 0 || !(ceiling > 0.0f) || !isfinite(ceiling)) return;
    enum { BLOCK = 128 };
    float target[BLOCK];
    double gain = state->gain > 0.0 ? state->gain : 1.0;
    int hold = state->hold;
    if (rate <= 0) rate = 44100;
    const int attack = rate / 500 + 1; /* up to 2 ms of anticipation */
    const float step = 1.0f / attack;
    const double release = 6.0 / rate; /* ~167 ms to recover 63% */
    const int sustain = rate / 25;     /* hold across low bass cycles */

    for (int base = 0; base < frames; ) {
        int n = frames - base < BLOCK ? frames - base : BLOCK;
        int end = frames - base - n < attack ? frames - base : n + attack;
        float next = 1.0f;
        /* Reverse slew limit. Revisit the edge of the following block to
         * make the result independent of the size of our scratch array. */
        for (int j = end - 1; j >= 0; --j) {
            int i = (base + j) * stride;
            float l = left[i], r = right ? right[i] : 0.0f;
            if (!isfinite(l)) left[i] = l = 0.0f;
            if (right && !isfinite(r)) right[i] = r = 0.0f;
            next = fminf(sd_peak_gain(l, r, ceiling), next + step);
            if (j < n) target[j] = next;
        }
        for (int j = 0; j < n; ++j) {
            if (target[j] <= gain) {
                gain = target[j];
                hold = gain < 1.0f ? sustain : 0;
            } else if (hold > 0) {
                --hold;
            } else {
                gain = fmin(target[j], gain + (1.0 - gain) * release);
                if (gain > 0.99999 && target[j] == 1.0f) gain = 1.0;
            }
            if (gain < 1.0f) {
                int i = (base + j) * stride;
                left[i] *= (float)gain;
                if (right) right[i] *= (float)gain;
            }
        }
        base += n;
    }
    if (gain < 1e-6) gain = 1e-6;
    state->gain = gain;
    state->hold = hold;
}
#endif
