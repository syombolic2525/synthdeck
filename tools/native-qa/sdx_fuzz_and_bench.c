/*
 * Host C native parser fuzzing & Natural Polish (sdx_engine.c) acoustic QA suite.
 * Build with:
 *   gcc -O2 -Wall -Wextra -DSDX_HOST_STANDALONE -Itools/native-qa -Ijni/timidity/timidity \
 *       tools/native-qa/sdx_fuzz_and_bench.c jni/timidity/timidity/sdx_engine.c -lm -o sdx_qa
 */
#include <assert.h>
#include <limits.h>
#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "sdx_host_stubs.h"
#include "sdx_engine.h"

#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif

static uint32_t xorshift32(uint32_t *state) {
    uint32_t x = *state;
    x ^= x << 13;
    x ^= x >> 17;
    x ^= x << 5;
    *state = x;
    return x;
}

static void fuzz_sdx_cfg_parser(void) {
    ToneBank bank;
    memset(&bank, 0, sizeof(bank));
    sdx_reset_config();

    /* Edge cases: NULL, empty, huge tokens, invalid keys, overflow ints */
    (void)sdx_parse_cfg_line(NULL, &bank, 0);
    (void)sdx_parse_cfg_line("", &bank, 0);
    (void)sdx_parse_cfg_line("   \t\r\n  ", &bank, 1);
    (void)sdx_parse_cfg_line("default preset=999999 stage=-500 fatigue=99999999999 recover=99999999", &bank, 0);
    (void)sdx_parse_cfg_line("patch -1 stage=50", &bank, 0);
    (void)sdx_parse_cfg_line("patch 128 stage=50", &bank, 0);
    (void)sdx_parse_cfg_line("patch 999999999999999999 stage=50", &bank, 0);
    (void)sdx_parse_cfg_line("patch all stage=60 fatigue=60 hand_alt=69 groove=51 dynamics=60 density=60 lead_protect=1", &bank, 0);

    /* Very long line */
    char huge[4096];
    memset(huge, 'A', sizeof(huge) - 1);
    huge[sizeof(huge) - 1] = '\0';
    memcpy(huge, "default ", 8);
    (void)sdx_parse_cfg_line(huge, &bank, 0);

    /* 1500 deterministic fuzzed directive lines */
    uint32_t rng = 0x5D30C0DEu;
    const char *prefixes[] = { "default ", "patch 0 ", "patch all ", "patch 127 ", "unknown ", "" };
    const char *keys[] = {
        "stage=", "fatigue=", "hand_alt=", "groove=", "dynamics=", "density=",
        "recover=", "thresh=", "scope=", "preset=", "lead_protect=", "living=", "bogus="
    };
    char line[512];
    for (int i = 0; i < 1500; i++) {
        size_t pos = 0;
        const char *pre = prefixes[xorshift32(&rng) % 6];
        size_t plen = strlen(pre);
        memcpy(line + pos, pre, plen);
        pos += plen;
        int toks = (int)(xorshift32(&rng) % 10);
        for (int t = 0; t < toks && pos + 32 < sizeof(line); t++) {
            if ((xorshift32(&rng) & 3u) == 0u) {
                /* Random printable/control bytes */
                int rlen = 1 + (int)(xorshift32(&rng) % 20);
                for (int j = 0; j < rlen && pos + 2 < sizeof(line); j++) {
                    char c = (char)(1 + (xorshift32(&rng) % 126));
                    line[pos++] = c;
                }
                line[pos++] = ' ';
            } else {
                const char *k = keys[xorshift32(&rng) % 13];
                int64_t raw = (int64_t)xorshift32(&rng) - 0x80000000LL;
                int n = snprintf(line + pos, sizeof(line) - pos, "%s%lld ", k, (long long)raw);
                if (n > 0 && (size_t)n < sizeof(line) - pos) pos += (size_t)n;
            }
        }
        line[pos] = '\0';
        (void)sdx_parse_cfg_line(line, (i & 1) ? (void *)&bank : NULL, i & 1);
    }
    printf("PASS fuzz_sdx_cfg_parser (1500+ directives)\n");
}

static void fuzz_voice_start_boundaries(void) {
    sdx_reset_config();
    sdx_reset_playback();
    sdx_set_live_override(1, SDX_PRESET_CUSTOM, SDX_SCOPE_ALL, 100, 100, 100, 100, 100, 100, 1);

    uint32_t rng = 0xB00B1E55u;
    int weird_rates[] = { 0, -44100, 8000, 22050, 44100, 48000, 96000, 192000 };
    for (int i = 0; i < 600; i++) {
        SdxVoiceState vs;
        memset(&vs, 0, sizeof(vs));
        uint8_t vel = (uint8_t)(xorshift32(&rng) % 128);
        uint8_t in_vel = vel;
        int32_t freq = 440000 + (int32_t)(xorshift32(&rng) % 1000000);
        int pan = (int)(xorshift32(&rng) % 128);
        int delay = 0;
        int ch = (int)(xorshift32(&rng) % 40) - 4;
        int note = (int)(xorshift32(&rng) % 140) - 6;
        int prog = (int)(xorshift32(&rng) % 140) - 4;
        int rate = weird_rates[xorshift32(&rng) % 8];
        int32_t sample_pos = (i % 5 == 0)
                ? (INT32_MAX - 1000 + (i % 1000))
                : (i * 1200);
        sdx_on_voice_start(&vs, NULL, (uint32_t)(i + 1), ch, note, prog, i & 1, i & 2,
                           pan, rate, sample_pos, (int)(xorshift32(&rng) % 80),
                           &vel, &freq, &pan, &delay);
        assert((in_vel == 0 ? vel == 0 : vel >= 1) && vel <= 127);
        assert(pan >= 0 && pan <= 127);
        assert(delay >= 0);

        /* Run DSP block with extreme input values and assert boundedness */
        int32_t sp[64], dst[64];
        const int sample_max = 32767;
        for (int s = 0; s < 64; s++) {
            sp[s] = ((s & 1) ? sample_max : -sample_max);
        }
        int wrote = sdx_process_voice_samples(&vs, sp, dst, 64, rate > 0 ? rate : 48000, sample_max);
        if (wrote) {
            for (int s = 0; s < 64; s++) {
                assert(dst[s] >= -sample_max && dst[s] <= sample_max);
            }
        }
    }
    printf("PASS fuzz_voice_start_boundaries (600 extreme voices)\n");
}

static double measure_sine_gain(SdxVoiceState *vs, double freq_hz, int sr) {
    const int n = 4800;
    const int sample_max = 32767;
    int32_t sp[4800], dst[4800];
    for (int i = 0; i < n; i++) {
        sp[i] = (int32_t)llround(16000.0 * sin(2.0 * M_PI * freq_hz * i / (double)sr));
    }
    int wrote = sdx_process_voice_samples(vs, sp, dst, n, sr, sample_max);
    int32_t *out = wrote ? dst : sp;
    double in_p = 0.0, out_p = 0.0;
    for (int i = n / 2; i < n; i++) {
        assert(out[i] >= -sample_max && out[i] <= sample_max);
        in_p += (double)sp[i] * (double)sp[i];
        out_p += (double)out[i] * (double)out[i];
    }
    return sqrt(out_p / in_p);
}

static void benchmark_natural_polish_acoustics(void) {
    /* 1. Stereo layer coherence: identical event_id must yield identical params */
    sdx_reset_config();
    sdx_reset_playback();
    sdx_set_live_override(1, SDX_PRESET_CUSTOM, SDX_SCOPE_SMART, 60, 60, 69, 51, 60, 60, 1);

    SdxVoiceState vsL, vsR;
    uint8_t velL = 100, velR = 100;
    int32_t freqL = 440000, freqR = 440000;
    int panL = 64, panR = 64, delayL = 0, delayR = 0;
    sdx_on_voice_start(&vsL, NULL, 777u, 0, 60, 0, 0, 0, 64, 48000, 48000, 4,
                       &velL, &freqL, &panL, &delayL);
    sdx_on_voice_start(&vsR, NULL, 777u, 0, 60, 0, 0, 0, 64, 48000, 48000, 4,
                       &velR, &freqR, &panR, &delayR);
    assert(velL == velR && freqL == freqR && panL == panR && delayL == delayR);

    /* 2. Stage=0% must strictly preserve original panning even during rapid snare rolls */
    sdx_reset_playback();
    sdx_set_live_override(1, SDX_PRESET_CUSTOM, SDX_SCOPE_SMART, 0, 100, 100, 100, 100, 100, 1);
    int sum_vel = 0;
    for (int hit = 0; hit < 6; hit++) {
        SdxVoiceState vs;
        uint8_t vel = 100;
        int32_t freq = 440000;
        int pan = 64, delay = 0;
        sdx_on_voice_start(&vs, NULL, (uint32_t)(1000 + hit), 9, 38, 0, 1, 0, 64, 48000,
                           48000 + hit * 3600, 4, &vel, &freq, &pan, &delay);
        assert(pan == 64); /* Stage 0% never moves pan */
        sum_vel += vel;
    }
    double avg_roll_vel = sum_vel / 6.0;
    assert(avg_roll_vel >= 93.0 && avg_roll_vel <= 104.0); /* Loudness-neutral average */

    /* 3. Dense pad frequency balance & headroom at 60% / 60% Natural Polish */
    sdx_reset_playback();
    sdx_set_live_override(1, SDX_PRESET_CUSTOM, SDX_SCOPE_SMART, 60, 60, 69, 51, 60, 60, 1);
    SdxVoiceState vs120, vs1k2, vs10k;
    uint8_t v = 80; int32_t f = 440000; int p = 64, d = 0;
    sdx_on_voice_start(&vs120, NULL, 2001u, 3, 48, 89, 0, 1, 64, 48000, 96000, 24, &v, &f, &p, &d);
    assert(v == 80); /* Zero accompaniment velocity ducking */
    vs1k2 = vs120;
    vs10k = vs120;
    double g120 = measure_sine_gain(&vs120, 120.0, 48000);
    double g1k2 = measure_sine_gain(&vs1k2, 1200.0, 48000);
    double g10k = measure_sine_gain(&vs10k, 10000.0, 48000);
    assert(g120 < 0.98 && g120 > 0.65);  /* Gentle low-mid mud trim */
    assert(g1k2 >= 0.92 && g1k2 <= 1.06); /* Midrange flat */
    assert(g10k >= 0.92 && g10k <= 1.15); /* Highs remain open */

    printf("PASS benchmark_natural_polish_acoustics (roll_avg_vel=%.1f pad_gains: 120Hz=%.3f 1.2kHz=%.3f 10kHz=%.3f)\n",
           avg_roll_vel, g120, g1k2, g10k);
}

int main(void) {
    fuzz_sdx_cfg_parser();
    fuzz_voice_start_boundaries();
    benchmark_natural_polish_acoustics();
    printf("ALL_NATIVE_QA_PASSED\n");
    return 0;
}
