/* Run from the repository root with a C11 compiler
 * cc -O2 -std=c11 jni/tests/audio_quality.c -lm -o audio_quality && ./audio_quality
 */
#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include "../peak_limiter.h"
typedef int16_t sample_t;
#include "../timidity/timidity/pitch_filter.h"

static void test_limiter(int rate)
{
    PeakLimiter lim = {0};
    float stereo[1024], copy[1024];
    for (int i = 0; i < 1024; ++i) stereo[i] = (i - 512) / 1024.0f;
    memcpy(copy, stereo, sizeof(stereo));
    sd_limit(&lim, stereo, stereo + 1, 2, 512, rate, 0.92f);
    assert(memcmp(stereo, copy, sizeof(stereo)) == 0);

    /* A periodic peak should cause steady attenuation without deforming
     * the sine wave or moving the stereo image, even across odd callbacks. */
    float l[127], r[127];
    for (int block = 0; block < 120; ++block) {
        for (int i = 0; i < 127; ++i) {
            l[i] = 1.6f * sinf((block * 127 + i) * (6.28318530718f / 48));
            r[i] = -0.25f * l[i];
        }
        sd_limit(&lim, l, r, 1, 127, rate, 0.92f);
        for (int i = 0; i < 127; ++i) {
            assert(fabsf(l[i]) <= 0.920001f && r[i] == -0.25f * l[i]);
            if (block > 0)
                assert(fabsf(l[i] - 0.92f * sinf((block * 127 + i) *
                            (6.28318530718f / 48))) < 0.00001f);
        }
    }
    double held = lim.gain;
    for (int block = 0; block < rate * 2 / 127; ++block) {
        for (int i = 0; i < 127; ++i) l[i] = 0.1f;
        sd_limit(&lim, l, NULL, 1, 127, rate, 0.92f);
        assert(lim.gain >= held && lim.gain <= 1.0f);
        held = lim.gain;
    }
    assert(lim.gain == 1.0f);
    float bad[] = {NAN, INFINITY, -INFINITY, 2.0f};
    sd_limit(&lim, bad, NULL, 1, 4, rate, 0.92f);
    assert(bad[0] == 0 && bad[1] == 0 && bad[2] == 0 && bad[3] == 0.92f);
}

static void test_pitch_filter(void)
{
    sample_t dc[SD_TAPS], pass[SD_TAPS], stop[SD_TAPS];
    sd_init_pitch_filter();
    for (int i = 0; i < SD_TAPS; ++i) {
        double t = (i - (SD_TAPS / 2 - 1)) * 6.283185307179586 / 48000;
        dc[i] = 12345;
        pass[i] = (sample_t)lrint(28000 * cos(4000 * t));
        stop[i] = (sample_t)lrint(28000 * cos(15000 * t));
    }
    for (int i = 0; i < 4096; i += 7) {
        float phase = i / 4096.0f;
        float cutoff = 0.955f / 2;
        assert(fabsf(sd_filter_sample(dc, phase, phase) - 12345) < 0.02f);
        assert(fabs(sd_filter_sample(pass, phase, cutoff) -
                    28000 * cos(phase * 6.283185307179586 / 12)) < 5);
        assert(fabsf(sd_filter_sample(stop, phase, cutoff)) < 8);
    }
}

int main(void)
{
    test_limiter(44100);
    test_limiter(48000);
    test_limiter(96000);
    test_limiter(192000);
    test_pitch_filter();
    puts("PCM limiter and pitch filter checks passed");
    return 0;
}
