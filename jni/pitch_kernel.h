#ifndef SYNTHDECK_PITCH_KERNEL_H
#define SYNTHDECK_PITCH_KERNEL_H

#include <math.h>

/* One unit of speed consumes one input sample per output sample. At higher
 * speeds the input Nyquist limit scales down as 1/speed. Bring in a small
 * transition margin continuously over the first semitone of a pitch bend. */
static inline float sd_pitch_cutoff(float speed)
{
    if (!(speed > 1.0f)) return 1.0f;
    float blend = fminf(1.0f, (speed - 1.0f) * 16.0f);
    return (1.0f - 0.05f * blend) / speed;
}

enum { SD_TAPS = 64, SD_PHASES = 64, SD_BANDS = 64 };
typedef float sd_pitch_table[SD_BANDS + 1][SD_PHASES + 1][SD_TAPS];

/* Blackman-windowed sinc. Tap 31 is the current input sample. Include both
 * endpoints in each dimension so linear interpolation can read the next row.
 * Normalize every row independently to preserve DC during pitch changes. */
static void sd_build_pitch_table(sd_pitch_table table)
{
    const double pi = 3.14159265358979323846;
    for (int p = 0; p <= SD_PHASES; ++p) {
        double window[SD_TAPS], x[SD_TAPS];
        for (int k = 0; k < SD_TAPS; ++k) {
            x[k] = pi * (k - (SD_TAPS / 2 - 1) - (double)p / SD_PHASES);
            double a = x[k] * (2.0 / SD_TAPS);
            window[k] = 0.42 + 0.5 * cos(a) + 0.08 * cos(2.0 * a);
        }
        for (int b = 0; b <= SD_BANDS; ++b) {
            float *row = table[b][p];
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
}

#endif
