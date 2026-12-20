/* Host regression: cc -O2 test_pitch_kernel.c -lm -o test_pitch_kernel */
#include <assert.h>
#include <stdio.h>
#include "pitch_kernel.h"

static sd_pitch_table table;

/* Measure the gain of a source frequency in cycles/sample, including the
 * interpolation between adjacent cutoff rows used by both renderers. */
static double gain(double frequency, float speed, int phase)
{
    float band = sd_pitch_cutoff(speed) * SD_BANDS;
    int b = (int)band;
    if (b == SD_BANDS) --b;
    double real = 0, imag = 0;
    for (int i = 0; i < SD_TAPS; ++i) {
        double a = table[b][phase][i];
        double w = a + (band - b) * (table[b + 1][phase][i] - a);
        double angle = 6.283185307179586 * frequency * i;
        real += w * cos(angle);
        imag += w * sin(angle);
    }
    return hypot(real, imag);
}

int main(void)
{
    sd_build_pitch_table(table);
    for (int p = 0; p <= SD_PHASES; ++p) {
        for (int step = 8; step <= 32; ++step) {
            float speed = step / 8.0f;
            assert(fabs(gain(0, speed, p) - 1) < 1e-6);
            assert(fabs(gain(15000.0 / (48000 * speed), speed, p) - 1) < 0.005);
        }
        /* 48 kHz playback, one octave up. Keep 9 kHz -> 18 kHz intact
         * while rejecting 15 kHz -> 30 kHz folding onto the same 18 kHz. */
        assert(fabs(gain(9000.0 / 48000, 2, p) - 1) < 0.005);
        assert(gain(15000.0 / 48000, 2, p) < 0.0003);
        assert(gain(13500.0 / 48000, 2, p) < 0.001);
    }
    puts("Pitch kernel: DC, passband and stopband checks passed");
    return 0;
}
