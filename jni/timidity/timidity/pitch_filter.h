#ifndef SYNTHDECK_PITCH_FILTER_H
#define SYNTHDECK_PITCH_FILTER_H

#include <math.h>
#if (defined(__ARM_NEON) || defined(__aarch64__)) && !defined(LOOKUP_HACK)
#include <arm_neon.h>
#endif

#include "../../pitch_kernel.h"

static sd_pitch_table sd_kernel;
#if (defined(__ARM_NEON) || defined(__aarch64__)) && !defined(LOOKUP_HACK)
static float sd_kernel_dp[SD_BANDS + 1][SD_PHASES + 1][SD_TAPS];
static float sd_kernel_db[SD_BANDS + 1][SD_PHASES + 1][SD_TAPS];
static float sd_kernel_dc[SD_BANDS + 1][SD_PHASES + 1][SD_TAPS];
#endif

#if (defined(__ARM_NEON) || defined(__aarch64__)) && !defined(LOOKUP_HACK)
/* Use AArch64's fused multiply-add explicitly. The project keeps
 * -ffp-contract=off for predictable DSP elsewhere, which otherwise makes
 * Clang split each NEON multiply-add into separate multiply and add steps. */
static inline float32x4_t sd_mlaq_f32(float32x4_t acc, float32x4_t a, float32x4_t b)
{
#if defined(__aarch64__)
    return vfmaq_f32(acc, a, b);
#else
    return vmlaq_f32(acc, a, b);
#endif
}

static inline float sd_hsum_f32(float32x4_t v)
{
    float32x2_t pair = vadd_f32(vget_low_f32(v), vget_high_f32(v));
    return vget_lane_f32(vpadd_f32(pair, pair), 0);
}
#endif

static void sd_init_pitch_filter(void)
{
    static int initialized;
    if (initialized) return;
    sd_build_pitch_table(sd_kernel);
#if (defined(__ARM_NEON) || defined(__aarch64__)) && !defined(LOOKUP_HACK)
    /* Precompute the bilinear basis at each grid cell. NEON can then form
     * one interpolated row and update one accumulator instead of carrying
     * four separate dot products through the whole FIR loop. */
    for (int b = 0; b < SD_BANDS; ++b) {
        for (int p = 0; p < SD_PHASES; ++p) {
            for (int k = 0; k < SD_TAPS; ++k) {
                float lo0 = sd_kernel[b][p][k];
                float lo1 = sd_kernel[b][p + 1][k];
                float hi0 = sd_kernel[b + 1][p][k];
                float hi1 = sd_kernel[b + 1][p + 1][k];
                sd_kernel_dp[b][p][k] = lo1 - lo0;
                sd_kernel_db[b][p][k] = hi0 - lo0;
                sd_kernel_dc[b][p][k] = hi1 - hi0 - lo1 + lo0;
            }
        }
    }
#endif
    initialized = 1;
}

/* phase in [0,1), cutoff in [0,1]. AArch64 takes the explicit-FMA SIMD path;
 * other targets keep the scalar fallback with predictable FP contraction. */
static inline float sd_filter_sample(const sample_t *s, float phase, float cutoff)
{
    if (!isfinite(cutoff)) cutoff = 1.0f;
    if (!isfinite(phase)) phase = 0.0f;
    float band = cutoff * SD_BANDS;
    int b = (int)band;
    if (b < 0) b = 0;
    if (b >= SD_BANDS) b = SD_BANDS - 1;
    float mix = band - (float)b;
    if (mix < 0.0f) mix = 0.0f;
    else if (mix > 1.0f) mix = 1.0f;
    float pos = phase * SD_PHASES;
    int p = (int)pos;
    if (p < 0) p = 0;
    if (p >= SD_PHASES) p = SD_PHASES - 1;
    float frac = pos - (float)p;
    if (frac < 0.0f) frac = 0.0f;
    else if (frac > 1.0f) frac = 1.0f;
#if (defined(__ARM_NEON) || defined(__aarch64__)) && !defined(LOOKUP_HACK)
    const float *base = sd_kernel[b][p];
    const float *dp = sd_kernel_dp[b][p];
    const float *db = sd_kernel_db[b][p];
    const float *dc = sd_kernel_dc[b][p];
    float32x4_t vfrac = vdupq_n_f32(frac);
    float32x4_t vmix = vdupq_n_f32(mix);
    float32x4_t vfmix = vdupq_n_f32(frac * mix);
    float32x4_t acc = vdupq_n_f32(0.0f);
    for (int k = 0; k < SD_TAPS; k += 8) {
        int16x8_t sv = vld1q_s16((const int16_t *)(s + k));
        float32x4_t s0 = vcvtq_f32_s32(vmovl_s16(vget_low_s16(sv)));
        float32x4_t s1 = vcvtq_f32_s32(vmovl_s16(vget_high_s16(sv)));
        int i = k + 4;
        float32x4_t w0 = sd_mlaq_f32(vld1q_f32(base + k), vld1q_f32(dp + k), vfrac);
        w0 = sd_mlaq_f32(w0, vld1q_f32(db + k), vmix);
        w0 = sd_mlaq_f32(w0, vld1q_f32(dc + k), vfmix);
        acc = sd_mlaq_f32(acc, s0, w0);
        float32x4_t w1 = sd_mlaq_f32(vld1q_f32(base + i), vld1q_f32(dp + i), vfrac);
        w1 = sd_mlaq_f32(w1, vld1q_f32(db + i), vmix);
        w1 = sd_mlaq_f32(w1, vld1q_f32(dc + i), vfmix);
        acc = sd_mlaq_f32(acc, s1, w1);
    }
    return sd_hsum_f32(acc);
#else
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
#endif
}
#endif
