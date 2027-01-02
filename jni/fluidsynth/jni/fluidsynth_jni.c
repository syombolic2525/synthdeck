/* JNI bridge for the FluidSynth 2.6.3 static library.
 *
 * Copyright (C) 2026 TiMidity AE Reborn contributors.
 * FluidSynth itself is LGPL-2.1; see ../LICENSE.
 */

#include <jni.h>
#include <android/log.h>
#include <fcntl.h>
#include <limits.h>
#include <math.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <unistd.h>

#include "../../peak_limiter.h"
#include "fluidsynth_telemetry.h"
#include <fluidsynth.h>
#include <fluidsynth/gen.h>

#define TAG "FluidSynthJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

#define MIDI_EV_NOTE_OFF 0x80
#define MIDI_EV_NOTE_ON 0x90
#define MIDI_EV_CONTROL_CHANGE 0xB0
#define MIDI_EV_PROGRAM_CHANGE 0xC0
#define MIDI_EV_SYSEX 0xF0
#define MIDI_EV_SYSTEM_RESET 0xFF

#define GUS_ENTRY_STRIDE 8
#define GUS_REF_AMP_CAP 450
#define MAX_VOICE_SNAPSHOT 1024

typedef struct
{
    int tick;
    int seq;
    uint32_t tempo_us;
    double cum_ms;
} tempo_point_t;

typedef struct
{
    pthread_mutex_t lock;
    fluid_settings_t *settings;
    fluid_synth_t *synth;
    fluid_player_t *player;
    float *fleft;
    float *fright;
    float *fblock;       /* interleaved stereo float32 scratch buffer */
    int16_t *block;      /* interleaved stereo s16 scratch buffer */
    int block_frames;
    int sample_rate;
    int midi_mode;       /* 0=GS, 1=XG, 2=GM2, 3=GM1 */
    int cur_vol_curve_mode; /* -1=unset, 0=GS, 1=GM1/XG, 2=GM2 */
    int reverb_macro;    /* -1=default, 0..7=GS macro, 100+msb=XG type */
    int chorus_macro;    /* -1=default, 0..7=GS macro, 100+msb=XG type */
    int reverb_mode;     /* 0=OFF, 1/3=Channel Freeverb, 2/4=Global Freeverb */
    int reverb_level_setting; /* 0=Auto (CC91=40 default), 1..127=fixed send */
    int gs_reverb_char;  /* 0..7, default 4 (Hall 2) */
    int gs_reverb_level; /* 0..127, default 64 */
    int gs_reverb_time;  /* 0..127, default 64 */
    int gs_reverb_pre_lpf; /* 0..7, default 0 */
    int xg_reverb_return;  /* 0..127, default 64 */
    int reverb_return_percent; /* 0..100 live trim applied to reverb wet level */
    int user_chorus_active;
    double user_chorus_level;
    int gs_chorus_level;   /* 0..127, default 64 */
    int xg_chorus_return;  /* 0..127, default 64 */
    double sysex_master_vol; /* 0.0..1.0 from Universal/GS/XG Master Volume SysEx */
    PeakLimiter limiter;
    int fade_in_rem;
    int fade_in_total;
    uint32_t dither_rng;

    int block_bank_select;
    int base_gain_permille;
    int ref_amp;         /* max GUS amp ceiling (100..450) */
    int base_ref_amp;    /* base GUS map amp ceiling (100..450) */
    int transpose_semitones;
    int *gus_mel;        /* {toneBank, program, sfBank, sfPreset, sfontId, amp, pan, sfKey} */
    int gus_mel_count;
    int *gus_drum;       /* {drumset, note, sfBank, sfPreset, sfontId, amp, pan, sfKey} */
    int gus_drum_count;

    int bank_msb[16];
    int bank_lsb[16];
    int is_drum[16];
    int prev_is_drum[16];
    int has_prev_is_drum[16];
    int drum_program[16];
    int drum_remapped[16];
    int cur_program[16];
    int cur_volume[16];
    float cur_mel_att[16];
    float cur_mel_pan[16];

    /* Base soundfont IDs (loaded during init) so override SF2s never hijack other channels */
    int *base_sf_ids;
    int base_sf_count;
    int base_sf_cap;

    /* Mixer overrides & live telemetry */
    int muted[16];
    int forced_prog[16]; /* -1 when not locked */
    int forced_vol[16];  /* -1 when not locked */
    int forced_sfont[16]; /* >0 when externally overridden, else -1 */
    int forced_sf_bank[16];
    int forced_sf_preset[16];
    int forced_sf_amp[16];
    int forced_sf_pan[16];
    int *override_drum_map[16];
    int override_drum_count[16];
    fs_telemetry_t tel;

    /* Scratch buffers for per-note drum voice isolation */
    fluid_voice_t *voice_scratch[MAX_VOICE_SNAPSHOT];
    unsigned int prev_voice_ids[MAX_VOICE_SNAPSHOT];

    /* Exact MIDI tempo map for duration / seek / progress across tempo changes */
    tempo_point_t *tempo_map;
    int tempo_map_count;
    int smf_division;
    int interp_method;
} fs_handle_t;

static char *dup_utf(JNIEnv *env, jstring s)
{
    if (s == NULL) return NULL;
    const char *utf = (*env)->GetStringUTFChars(env, s, NULL);
    if (utf == NULL) return NULL;
    size_t n = strlen(utf) + 1;
    char *out = (char *) malloc(n);
    if (out != NULL) memcpy(out, utf, n);
    (*env)->ReleaseStringUTFChars(env, s, utf);
    return out;
}

static char *resolve_fd_ref(const char *path)
{
    FILE *f = fopen(path, "rb");
    if (f == NULL) return NULL;
    char head[64];
    size_t n = fread(head, 1, sizeof(head) - 1, f);
    fclose(f);
    head[n] = '\0';
    if (n < 6 || strncmp(head, "fd://", 5) != 0)
    {
        char *copy = (char *) malloc(strlen(path) + 1);
        if (copy != NULL) strcpy(copy, path);
        return copy;
    }
    char *endptr = NULL;
    long fd = strtol(head + 5, &endptr, 10);
    if (endptr == head + 5 || (*endptr != '\0' && *endptr != '\n' && *endptr != '\r' && *endptr != ' ')
            || fd < 0 || fd >= 65536)
    {
        return NULL;
    }
    if (fcntl((int) fd, F_GETFD) < 0)
    {
        LOGE("descriptor %ld from %s is closed (errno %d)", fd, path, errno);
        return NULL;
    }
    size_t len = strlen(head);
    while (len > 0 && (head[len - 1] == '\n' || head[len - 1] == '\r' || head[len - 1] == ' '))
    {
        head[--len] = '\0';
    }
    char *out = (char *) malloc(len + 1);
    if (out != NULL) memcpy(out, head, len + 1);
    return out;
}

static fs_handle_t *as_handle(jlong h)
{
    return (fs_handle_t *) (intptr_t) h;
}

/* Last-wins lookup matching TiMidity++ override semantics. */
static int gus_mel_lookup(fs_handle_t *h, int bank, int program,
                          int *sf_id, int *sf_bank, int *sf_preset, int *amp, int *pan)
{
    for (int pass = 0; pass < 2; pass++)
    {
        int want = pass == 0 ? bank : 0;
        for (int i = h->gus_mel_count - 1; i >= 0; i--)
        {
            const int *e = h->gus_mel + i * GUS_ENTRY_STRIDE;
            if (e[0] == want && e[1] == program)
            {
                *sf_bank = e[2];
                *sf_preset = e[3];
                *sf_id = e[4];
                *amp = e[5];
                *pan = e[6];
                return 1;
            }
        }
        if (bank == 0) break;
    }
    return 0;
}

static int gus_drum_lookup(fs_handle_t *h, int drumset, int note,
                           int *sf_id, int *sf_bank, int *sf_preset,
                           int *amp, int *pan, int *sf_key)
{
    for (int pass = 0; pass < 2; pass++)
    {
        int want = pass == 0 ? drumset : 0;
        for (int i = h->gus_drum_count - 1; i >= 0; i--)
        {
            const int *e = h->gus_drum + i * GUS_ENTRY_STRIDE;
            if (e[0] == want && e[1] == note)
            {
                *sf_bank = e[2];
                *sf_preset = e[3];
                *sf_id = e[4];
                *amp = e[5];
                *pan = e[6];
                *sf_key = e[7];
                return 1;
            }
        }
        if (drumset == 0) break;
    }
    return 0;
}

/* Converts GUS amp (percent, 0..1000) to FluidSynth GEN_ATTENUATION centibels
 * (0.1 dB per unit, fluid_cb2amp = 10^(-cb/200)) relative to ref_amp. */
static float gus_amp_to_att_cb(int amp, int ref_amp)
{
    if (ref_amp <= 0) ref_amp = 100;
    if (amp <= 0) return 1440.0f;
    if (amp >= ref_amp) return 0.0f;
    double cb = -200.0 * log10((double) amp / (double) ref_amp);
    if (cb < 0.0) cb = 0.0;
    if (cb > 1440.0) cb = 1440.0;
    return (float) cb;
}

/* Maps GUS pan (0..127, center=64) to FluidSynth GEN_PAN (-500..+500). */
static float gus_pan_to_gen(int pan)
{
    if (pan < 0) return 0.0f;
    if (pan > 127) pan = 127;
    if (pan <= 64) return (float) (pan - 64) * (500.0f / 64.0f);
    return (float) (pan - 64) * (500.0f / 63.0f);
}

static void apply_effective_gain(fs_handle_t *h)
{
    if (h->synth == NULL) return;
    if (h->base_gain_permille <= 0)
    {
        fluid_synth_set_gain(h->synth, 0.0f);
        return;
    }
    int ref = (h->ref_amp > 100) ? h->ref_amp : 100;
    double mvol = h->sysex_master_vol;
    if (mvol < 0.0) mvol = 0.0;
    if (mvol > 1.0) mvol = 1.0;
    double gain = ((double) h->base_gain_permille / 1000.0) * ((double) ref / 100.0) * mvol;
    if (gain > 4.5) gain = 4.5;
    fluid_synth_set_gain(h->synth, (float) gain);
}

/* TiMidity++ SC-88STPro velocity table (from jni/timidity/timidity/tables.c). */
static const double k_sc_vel_table[128] = {
    0.000000, 0.801328, 1.047122, 1.297056, 1.551953, 1.812583, 2.079668, 2.353885,
    2.635863, 2.926190, 3.225412, 3.534034, 3.852525, 4.181317, 4.520806, 4.871357,
    5.233303, 5.606946, 5.992560, 6.390392, 6.800666, 7.223577, 7.659301, 8.107993,
    8.569785, 9.044792, 9.533111, 10.034824, 10.549997, 11.078680, 11.620912, 12.176722,
    12.746124, 13.329126, 13.925725, 14.535911, 15.159666, 15.796968, 16.447787, 17.112090,
    17.789842, 18.481003, 19.185529, 19.903380, 20.634509, 21.378873, 22.136426, 22.907127,
    23.690932, 24.487801, 25.297696, 26.120582, 26.956425, 27.805197, 28.666872, 29.541428,
    30.428848, 31.329119, 32.242232, 33.168184, 34.106974, 35.058609, 36.023099, 37.000459,
    37.990710, 38.993877, 40.009989, 41.039080, 42.081190, 43.136361, 44.204639, 45.286075,
    46.380723, 47.488640, 48.609885, 49.744520, 50.892609, 52.054217, 53.229410, 54.418254,
    55.620816, 56.837160, 58.067351, 59.311450, 60.569517, 61.841607, 63.127770, 64.428053,
    65.742497, 67.071133, 68.413988, 69.771079, 71.142412, 72.527985, 73.927782, 75.341776,
    76.769925, 78.212172, 79.668444, 81.138652, 82.622687, 84.120420, 85.631702, 87.156361,
    88.694200, 90.244998, 91.808507, 93.384452, 94.972526, 96.572391, 98.183679, 99.805985,
    101.438869, 103.081852, 104.734417, 106.396007, 108.066018, 109.743805, 111.428675, 113.119886,
    114.816648, 116.518116, 118.223392, 119.931522, 121.641492, 123.352230, 125.062599, 127.000000
};

static double timidity_sc_vel_map(const fluid_mod_t *mod, int value, int range, int is_src1, void *data)
{
    (void) mod; (void) range; (void) is_src1; (void) data;
    if (value <= 0) return 1.0;
    if (value >= 127) return 0.0;
    double amp = k_sc_vel_table[value] / 127.0;
    if (amp <= 0.0) return 1.0;
    double cb = -200.0 * log10(amp);
    if (cb < 0.0) cb = 0.0;
    if (cb > 1440.0) cb = 1440.0;
    return cb / 1440.0;
}

static double timidity_perceived_map(const fluid_mod_t *mod, int value, int range, int is_src1, void *data)
{
    (void) mod; (void) range; (void) is_src1; (void) data;
    if (value <= 0) return 1.0;
    if (value >= 127) return 0.0;
    double amp = pow((double) value / 127.0, 1.660964);
    if (amp <= 0.0) return 1.0;
    double cb = -200.0 * log10(amp);
    if (cb < 0.0) cb = 0.0;
    if (cb > 1440.0) cb = 1440.0;
    return cb / 1440.0;
}

static void remove_att_mod_variants(fluid_synth_t *synth, int src, int is_cc)
{
    fluid_mod_t *mod = new_fluid_mod();
    if (mod == NULL) return;
    int base_flag = is_cc ? FLUID_MOD_CC : FLUID_MOD_GC;
    fluid_mod_set_source2(mod, 0, 0);
    fluid_mod_set_dest(mod, GEN_ATTENUATION);
    fluid_mod_set_transform(mod, FLUID_MOD_TRANSFORM_LINEAR);

    fluid_mod_set_source1(mod, src, base_flag | FLUID_MOD_CONCAVE | FLUID_MOD_UNIPOLAR | FLUID_MOD_NEGATIVE);
    fluid_synth_remove_default_mod(synth, mod);

    fluid_mod_set_source1(mod, src, base_flag | FLUID_MOD_CUSTOM | FLUID_MOD_UNIPOLAR | FLUID_MOD_POSITIVE);
    fluid_synth_remove_default_mod(synth, mod);

    delete_fluid_mod(mod);
}

static void add_att_mod(fluid_synth_t *synth, int src, int is_cc, fluid_mod_mapping_t custom_fn)
{
    fluid_mod_t *mod = new_fluid_mod();
    if (mod == NULL) return;
    int base_flag = is_cc ? FLUID_MOD_CC : FLUID_MOD_GC;
    fluid_mod_set_source2(mod, 0, 0);
    fluid_mod_set_dest(mod, GEN_ATTENUATION);
    fluid_mod_set_transform(mod, FLUID_MOD_TRANSFORM_LINEAR);
    if (custom_fn != NULL)
    {
        fluid_mod_set_source1(mod, src, base_flag | FLUID_MOD_CUSTOM | FLUID_MOD_UNIPOLAR | FLUID_MOD_POSITIVE);
        fluid_mod_set_custom_mapping(mod, custom_fn, NULL);
        fluid_mod_set_amount(mod, 1440.0);
    }
    else
    {
        fluid_mod_set_source1(mod, src, base_flag | FLUID_MOD_CONCAVE | FLUID_MOD_UNIPOLAR | FLUID_MOD_NEGATIVE);
        fluid_mod_set_amount(mod, 960.0);
    }
    fluid_synth_add_default_mod(synth, mod, FLUID_SYNTH_OVERWRITE);
    delete_fluid_mod(mod);
}

/* Installs TiMidity++-parity Velocity / CC7 / CC11 curves for GS, GM1/XG, or GM2. */
static void apply_volume_curves(fs_handle_t *h)
{
    if (h->synth == NULL) return;
    int target = (h->midi_mode == 2) ? 2 : ((h->midi_mode == 1 || h->midi_mode == 3) ? 1 : 0);
    if (h->cur_vol_curve_mode == target) return;
    h->cur_vol_curve_mode = target;

    remove_att_mod_variants(h->synth, FLUID_MOD_VELOCITY, 0);
    remove_att_mod_variants(h->synth, 7, 1);
    remove_att_mod_variants(h->synth, 11, 1);

    if (target == 1)
    {
        /* GM1 / XG: TiMidity++ perceived_vol_table (x^1.660964) */
        add_att_mod(h->synth, FLUID_MOD_VELOCITY, 0, timidity_perceived_map);
        add_att_mod(h->synth, 7, 1, timidity_perceived_map);
        add_att_mod(h->synth, 11, 1, timidity_perceived_map);
    }
    else if (target == 0)
    {
        /* GS: SC-88STPro velocity curve + standard concave CC7/CC11 (~sc_vol_table) */
        add_att_mod(h->synth, FLUID_MOD_VELOCITY, 0, timidity_sc_vel_map);
        add_att_mod(h->synth, 7, 1, NULL);
        add_att_mod(h->synth, 11, 1, NULL);
    }
    else
    {
        /* GM2: standard SF2.01 960 cB concave (~gm2_vol_table) */
        add_att_mod(h->synth, FLUID_MOD_VELOCITY, 0, NULL);
        add_att_mod(h->synth, 7, 1, NULL);
        add_att_mod(h->synth, 11, 1, NULL);
    }
}

/* Overwrite CC91 default modulator from SF2 20% cap (200) to 100% (1000) for TiMidity++ parity. */
static void install_reverb_send_mod(fluid_synth_t *synth)
{
    fluid_mod_t *mod = new_fluid_mod();
    if (mod == NULL) return;
    fluid_mod_set_source1(mod, 91, FLUID_MOD_CC | FLUID_MOD_UNIPOLAR | FLUID_MOD_POSITIVE | FLUID_MOD_LINEAR);
    fluid_mod_set_source2(mod, 0, 0);
    fluid_mod_set_dest(mod, GEN_REVERBSEND);
    fluid_mod_set_amount(mod, 1000.0);
    fluid_mod_set_transform(mod, FLUID_MOD_TRANSFORM_LINEAR);
    fluid_synth_add_default_mod(synth, mod, FLUID_SYNTH_OVERWRITE);
    delete_fluid_mod(mod);
}

static int is_global_reverb_mode(const fs_handle_t *h)
{
    return (h->reverb_mode == 2 || h->reverb_mode == 4);
}

static int default_cc91_send(const fs_handle_t *h)
{
    if (h->reverb_level_setting > 0)
    {
        return h->reverb_level_setting > 127 ? 127 : h->reverb_level_setting;
    }
    return 40; /* TiMidity++ DEFAULT_REVERB_SEND_LEVEL */
}

static void apply_default_reverb_cc91(fs_handle_t *h)
{
    if (h->synth == NULL) return;
    int send = (h->reverb_mode == 0) ? 0 : default_cc91_send(h);
    for (int c = 0; c < 16; c++)
    {
        fluid_synth_cc(h->synth, c, 91, send);
    }
}

static void reset_reverb_chorus_params(fs_handle_t *h)
{
    h->reverb_macro = -1;
    h->chorus_macro = -1;
    h->gs_reverb_char = 4;     /* Hall 2 */
    h->gs_reverb_level = 64;   /* GS default */
    h->gs_reverb_time = 64;    /* GS default */
    h->gs_reverb_pre_lpf = 0;
    h->xg_reverb_return = 64;
    h->gs_chorus_level = 64;
    h->xg_chorus_return = 64;
    h->sysex_master_vol = 1.0;
}

static int apply_forced_channel_override(fs_handle_t *h, int c);
static int resolve_melodic_bank(const fs_handle_t *h, int chan);

static void restore_melodic_channel_gens(fs_handle_t *h, int chan)
{
    if (h->synth == NULL || chan < 0 || chan > 15) return;
    if (apply_forced_channel_override(h, chan)) return;
    if (h->is_drum[chan]) return;
    fluid_synth_set_gen(h->synth, chan, GEN_ATTENUATION, h->cur_mel_att[chan]);
    fluid_synth_set_gen(h->synth, chan, GEN_PAN, h->cur_mel_pan[chan]);
    if (h->transpose_semitones != 0)
    {
        fluid_synth_set_gen(h->synth, chan, GEN_COARSETUNE, (float) h->transpose_semitones);
    }
}

static void refresh_all_melodic_attenuations(fs_handle_t *h)
{
    if (h->synth == NULL) return;
    for (int c = 0; c < 16; c++)
    {
        if (h->is_drum[c]) continue;
        if (h->forced_sfont[c] > 0)
        {
            apply_forced_channel_override(h, c);
            continue;
        }
        int sf_id = -1, sf_bank = 0, sf_preset = 0, amp = 100, pan = -1;
        int wantBank = resolve_melodic_bank(h, c);
        if (!h->block_bank_select && gus_mel_lookup(h, wantBank, h->cur_program[c], &sf_id, &sf_bank, &sf_preset, &amp, &pan))
        {
            h->cur_mel_att[c] = gus_amp_to_att_cb(amp, h->ref_amp);
            h->cur_mel_pan[c] = pan >= 0 ? gus_pan_to_gen(pan) : 0.0f;
        }
        else
        {
            h->cur_mel_att[c] = gus_amp_to_att_cb(100, h->ref_amp);
            h->cur_mel_pan[c] = 0.0f;
        }
        fluid_synth_set_gen(h->synth, c, GEN_ATTENUATION, h->cur_mel_att[c]);
        fluid_synth_set_gen(h->synth, c, GEN_PAN, h->cur_mel_pan[c]);
    }
}

static int select_sfont_preset(fluid_synth_t *synth, int chan, int sf_id, int sf_bank, int sf_preset)
{
    if (sf_id > 0)
    {
        int cur_sf = 0, cur_bank = 0, cur_prog = 0;
        if (fluid_synth_get_channel_preset(synth, chan) != NULL
                && fluid_synth_get_program(synth, chan, &cur_sf, &cur_bank, &cur_prog) == FLUID_OK
                && cur_sf == sf_id && cur_bank == sf_bank && cur_prog == sf_preset)
        {
            return FLUID_OK;
        }
        if (fluid_synth_program_select(synth, chan, sf_id, sf_bank, sf_preset) == FLUID_OK)
        {
            return FLUID_OK;
        }
    }
    fluid_synth_bank_select(synth, chan, sf_bank);
    return fluid_synth_program_change(synth, chan, sf_preset);
}

static int select_base_preset(fs_handle_t *h, int chan, int bank, int prog)
{
    if (h->synth == NULL) return 0;
    if (h->base_sf_count > 0)
    {
        for (int i = h->base_sf_count - 1; i >= 0; i--)
        {
            int id = h->base_sf_ids[i];
            fluid_sfont_t *sf = fluid_synth_get_sfont_by_id(h->synth, id);
            if (sf != NULL && fluid_sfont_get_preset(sf, bank, prog) != NULL)
            {
                fluid_synth_program_select(h->synth, chan, id, bank, prog);
                return 1;
            }
        }
        if (bank != 0 && bank < 128)
        {
            for (int i = h->base_sf_count - 1; i >= 0; i--)
            {
                int id = h->base_sf_ids[i];
                fluid_sfont_t *sf = fluid_synth_get_sfont_by_id(h->synth, id);
                if (sf != NULL && fluid_sfont_get_preset(sf, 0, prog) != NULL)
                {
                    fluid_synth_program_select(h->synth, chan, id, 0, prog);
                    return 1;
                }
            }
        }
        else if (bank >= 128 && prog != 0)
        {
            for (int i = h->base_sf_count - 1; i >= 0; i--)
            {
                int id = h->base_sf_ids[i];
                fluid_sfont_t *sf = fluid_synth_get_sfont_by_id(h->synth, id);
                if (sf != NULL && fluid_sfont_get_preset(sf, 128, 0) != NULL)
                {
                    fluid_synth_program_select(h->synth, chan, id, 128, 0);
                    return 1;
                }
            }
        }
    }
    fluid_synth_bank_select(h->synth, chan, bank);
    fluid_synth_program_change(h->synth, chan, prog);
    return 0;
}

static void clear_channel_ext_override(fs_handle_t *h, int chan)
{
    if (chan < 0 || chan > 15) return;
    int restore_drum = h->has_prev_is_drum[chan] ? h->prev_is_drum[chan] : ((chan == 9) ? 1 : 0);
    int had_ext_drum_change = (h->override_drum_map[chan] != NULL)
        || h->has_prev_is_drum[chan]
        || (h->forced_sfont[chan] > 0 && ((h->forced_sf_bank[chan] >= 128) != (chan == 9)));
    h->forced_sfont[chan] = -1;
    h->forced_sf_bank[chan] = 0;
    h->forced_sf_preset[chan] = 0;
    h->forced_sf_amp[chan] = -1;
    h->forced_sf_pan[chan] = -1;
    if (h->override_drum_map[chan] != NULL)
    {
        free(h->override_drum_map[chan]);
        h->override_drum_map[chan] = NULL;
    }
    h->override_drum_count[chan] = 0;
    h->has_prev_is_drum[chan] = 0;
    h->prev_is_drum[chan] = (chan == 9) ? 1 : 0;
    if (had_ext_drum_change)
    {
        h->is_drum[chan] = restore_drum;
        if (h->synth != NULL)
        {
            fluid_synth_set_channel_type(h->synth, chan, h->is_drum[chan] ? CHANNEL_TYPE_DRUM : CHANNEL_TYPE_MELODIC);
            fluid_synth_set_gen(h->synth, chan, GEN_COARSETUNE, h->is_drum[chan] ? 0.0f : (float) h->transpose_semitones);
        }
    }
    if (h->synth != NULL)
    {
        fluid_synth_set_gen(h->synth, chan, GEN_ATTENUATION, 0.0f);
        fluid_synth_set_gen(h->synth, chan, GEN_PAN, 0.0f);
    }
}

static void recompute_ref_amp(fs_handle_t *h)
{
    int max_amp = (!h->block_bank_select && h->base_ref_amp > 100) ? h->base_ref_amp : 100;
    for (int c = 0; c < 16; c++)
    {
        if (h->forced_sfont[c] > 0 && h->forced_sf_amp[c] > max_amp)
            max_amp = h->forced_sf_amp[c];
        if (h->override_drum_map[c] != NULL)
        {
            for (int i = 0; i < h->override_drum_count[c]; i++)
            {
                int a = h->override_drum_map[c][i * GUS_ENTRY_STRIDE + 5];
                if (a > max_amp) max_amp = a;
            }
        }
    }
    if (max_amp > GUS_REF_AMP_CAP) max_amp = GUS_REF_AMP_CAP;
    if (max_amp != h->ref_amp)
    {
        h->ref_amp = max_amp;
        apply_effective_gain(h);
        refresh_all_melodic_attenuations(h);
    }
}

static int apply_forced_channel_override(fs_handle_t *h, int c)
{
    if (h->synth == NULL || c < 0 || c > 15 || h->forced_sfont[c] <= 0) return 0;
    select_sfont_preset(h->synth, c, h->forced_sfont[c], h->forced_sf_bank[c], h->forced_sf_preset[c]);
    int amp = h->forced_sf_amp[c] > 0 ? h->forced_sf_amp[c] : 100;
    fluid_synth_set_gen(h->synth, c, GEN_ATTENUATION, gus_amp_to_att_cb(amp, h->ref_amp));
    fluid_synth_set_gen(h->synth, c, GEN_PAN, h->forced_sf_pan[c] >= 0 ? gus_pan_to_gen(h->forced_sf_pan[c]) : 0.0f);
    if (!h->is_drum[c] && h->transpose_semitones != 0)
    {
        fluid_synth_set_gen(h->synth, c, GEN_COARSETUNE, (float) h->transpose_semitones);
    }
    return 1;
}

static int resolve_melodic_bank(const fs_handle_t *h, int chan)
{
    if (h->block_bank_select) return 0;
    if (h->midi_mode == 1)
    {
        /* XG: melodic variations use MSB=0, LSB=variation; SFX uses MSB=64. */
        return (h->bank_msb[chan] == 0 && h->bank_lsb[chan] > 0)
               ? h->bank_lsb[chan] : h->bank_msb[chan];
    }
    if (h->midi_mode == 2)
    {
        /* GM2: melodic bank MSB=121, variation in LSB. */
        return (h->bank_msb[chan] == 121) ? h->bank_lsb[chan] : h->bank_msb[chan];
    }
    /* GS and GM1: honor CC 0 Bank MSB just like TiMidity++ (missing banks fall back to 0). */
    return h->bank_msb[chan];
}

static int apply_melodic_program(fs_handle_t *h, int chan, int program, int fallback_passthrough)
{
    int sf_id = -1, sf_bank = 0, sf_preset = 0, amp = 100, pan = -1;
    int wantBank = resolve_melodic_bank(h, chan);
    if (gus_mel_lookup(h, wantBank, program, &sf_id, &sf_bank, &sf_preset, &amp, &pan))
    {
        select_sfont_preset(h->synth, chan, sf_id, sf_bank, sf_preset);
        h->cur_mel_att[chan] = gus_amp_to_att_cb(amp, h->ref_amp);
        h->cur_mel_pan[chan] = pan >= 0 ? gus_pan_to_gen(pan) : 0.0f;
        fluid_synth_set_gen(h->synth, chan, GEN_ATTENUATION, h->cur_mel_att[chan]);
        fluid_synth_set_gen(h->synth, chan, GEN_PAN, h->cur_mel_pan[chan]);
        return 1;
    }
    h->cur_mel_att[chan] = gus_amp_to_att_cb(100, h->ref_amp);
    h->cur_mel_pan[chan] = 0.0f;
    fluid_synth_set_gen(h->synth, chan, GEN_ATTENUATION, h->cur_mel_att[chan]);
    fluid_synth_set_gen(h->synth, chan, GEN_PAN, 0.0f);
    if (!fallback_passthrough || h->base_sf_count > 0)
    {
        select_base_preset(h, chan, wantBank, program);
        return 1;
    }
    if (!h->block_bank_select)
    {
        fluid_synth_bank_select(h->synth, chan, 0);
    }
    return 0;
}

static int effective_reset_is_drum(const fs_handle_t *h, int c)
{
    if (h->forced_sfont[c] > 0)
    {
        return (h->forced_sf_bank[c] >= 128) ? 1 : 0;
    }
    return (c == 9 || h->override_drum_map[c] != NULL) ? 1 : 0;
}

static void reset_gus_channel_state(fs_handle_t *h)
{
    memset(h->bank_msb, 0, sizeof(h->bank_msb));
    memset(h->bank_lsb, 0, sizeof(h->bank_lsb));
    memset(h->drum_program, 0, sizeof(h->drum_program));
    memset(h->drum_remapped, 0, sizeof(h->drum_remapped));
    memset(h->cur_program, 0, sizeof(h->cur_program));
    memset(h->tel.sustain_on, 0, sizeof(h->tel.sustain_on));
    for (int c = 0; c < 16; c++)
    {
        h->is_drum[c] = effective_reset_is_drum(h, c);
        if (h->synth != NULL)
        {
            fluid_synth_set_channel_type(h->synth, c, h->is_drum[c] ? CHANNEL_TYPE_DRUM : CHANNEL_TYPE_MELODIC);
        }
        h->cur_volume[c] = 100;
    }
}

static int handle_drum_note_on(fs_handle_t *h, int chan, int key, fluid_midi_event_t *evt, int vel)
{
    int sf_id = -1, sf_bank = 128, sf_preset = 0, amp = 100, pan = -1, sf_key = -1;
    int found = 0;
    if (h->override_drum_map[chan] != NULL && h->override_drum_count[chan] > 0)
    {
        const int *tbl = h->override_drum_map[chan];
        int n = h->override_drum_count[chan];
        for (int i = 0; i < n; i++)
        {
            const int *e = tbl + i * GUS_ENTRY_STRIDE;
            if (e[1] == key)
            {
                sf_bank = e[2];
                sf_preset = e[3];
                sf_id = e[4];
                amp = e[5] > 0 ? e[5] : 100;
                pan = e[6];
                sf_key = e[7];
                select_sfont_preset(h->synth, chan, sf_id, sf_bank, sf_preset);
                h->drum_remapped[chan] = 1;
                found = 1;
                break;
            }
        }
        if (!found && h->drum_remapped[chan])
        {
            select_base_preset(h, chan, 128, h->drum_program[chan]);
            h->drum_remapped[chan] = 0;
        }
    }
    else if (!h->block_bank_select && h->forced_prog[chan] < 0 && h->forced_sfont[chan] <= 0)
    {
        found = gus_drum_lookup(h, h->drum_program[chan], key,
                                &sf_id, &sf_bank, &sf_preset, &amp, &pan, &sf_key);
        if (found)
        {
            select_sfont_preset(h->synth, chan, sf_id, sf_bank, sf_preset);
            h->drum_remapped[chan] = 1;
        }
        else if (h->drum_remapped[chan])
        {
            select_base_preset(h, chan, 128, h->drum_program[chan]);
            h->drum_remapped[chan] = 0;
        }
    }

    int target_key = (found && sf_key >= 0 && sf_key <= 127) ? sf_key : key;
    if (chan >= 0 && chan <= 15 && key >= 0 && key <= 127)
    {
        int prev_key = h->tel.drum_active_key[chan][key];
        if (prev_key >= 0 && prev_key != target_key)
        {
            fluid_synth_noteoff(h->synth, chan, prev_key);
        }
        h->tel.drum_active_key[chan][key] = (target_key != key) ? (int8_t) target_key : -1;
    }

    int skip_att = (h->forced_sfont[chan] > 0 && h->override_drum_map[chan] == NULL);
    int need_voice_patch = ((!skip_att && h->ref_amp > 100) || (found && ((!skip_att && amp != 100) || pan >= 0)));
    int prev_count = 0;
    if (need_voice_patch)
    {
        fluid_synth_get_voicelist(h->synth, h->voice_scratch, MAX_VOICE_SNAPSHOT, -1);
        for (int i = 0; i < MAX_VOICE_SNAPSHOT && h->voice_scratch[i] != NULL; i++)
        {
            if (fluid_voice_get_channel(h->voice_scratch[i]) == chan)
            {
                h->prev_voice_ids[prev_count++] = fluid_voice_get_id(h->voice_scratch[i]);
            }
        }
    }

    int rc = (evt != NULL && target_key == key)
             ? fluid_synth_handle_midi_event(h->synth, evt)
             : fluid_synth_noteon(h->synth, chan, target_key, vel);

    if (need_voice_patch)
    {
        float att = skip_att ? 0.0f : gus_amp_to_att_cb(found ? amp : 100, h->ref_amp);
        int set_pan = (found && pan >= 0);
        float gen_pan = set_pan ? gus_pan_to_gen(pan) : 0.0f;
        fluid_synth_get_voicelist(h->synth, h->voice_scratch, MAX_VOICE_SNAPSHOT, -1);
        for (int i = 0; i < MAX_VOICE_SNAPSHOT && h->voice_scratch[i] != NULL; i++)
        {
            fluid_voice_t *v = h->voice_scratch[i];
            if (fluid_voice_get_channel(v) != chan) continue;
            unsigned int vid = fluid_voice_get_id(v);
            int seen = 0;
            for (int j = 0; j < prev_count; j++)
            {
                if (h->prev_voice_ids[j] == vid)
                {
                    seen = 1;
                    break;
                }
            }
            if (!seen)
            {
                if (att > 0.0f)
                {
                    fluid_voice_gen_incr(v, GEN_ATTENUATION, att);
                    fluid_voice_update_param(v, GEN_ATTENUATION);
                }
                if (set_pan)
                {
                    fluid_voice_gen_incr(v, GEN_PAN, gen_pan);
                    fluid_voice_update_param(v, GEN_PAN);
                }
            }
        }
    }
    return rc;
}

static void clear_single_channel_telemetry(fs_handle_t *h, int chan)
{
    fs_tel_clear_channel(&h->tel, chan);
}

static void clear_channel_telemetry(fs_handle_t *h)
{
    fs_tel_clear_all(&h->tel);
}

static void record_note_on(fs_handle_t *h, int chan, int key)
{
    fs_tel_note_on(&h->tel, chan, key);
}

static void record_note_off(fs_handle_t *h, int chan, int key)
{
    fs_tel_note_off(&h->tel, chan, key);
}

static int handle_note_off_event(fs_handle_t *h, int chan, int key, fluid_midi_event_t *evt)
{
    int off_key = key;
    if (chan >= 0 && chan <= 15 && key >= 0 && key <= 127)
    {
        int mapped = h->tel.drum_active_key[chan][key];
        if (mapped >= 0 && mapped <= 127)
        {
            off_key = mapped;
        }
        record_note_off(h, chan, key);
        if (h->tel.note_counts[chan][key] == 0)
        {
            h->tel.drum_active_key[chan][key] = -1;
        }
    }
    else
    {
        record_note_off(h, chan, key);
    }
    if (evt != NULL && off_key == key)
    {
        return fluid_synth_handle_midi_event(h->synth, evt);
    }
    return fluid_synth_noteoff(h->synth, chan, off_key);
}

static int read_be16(const uint8_t *p)
{
    return ((int) p[0] << 8) | (int) p[1];
}

static uint32_t read_be32(const uint8_t *p)
{
    return ((uint32_t) p[0] << 24) | ((uint32_t) p[1] << 16)
           | ((uint32_t) p[2] << 8) | (uint32_t) p[3];
}

static int read_vlq(const uint8_t *buf, size_t len, size_t *pos, uint32_t *out)
{
    uint32_t v = 0;
    for (int i = 0; i < 4; i++)
    {
        if (*pos >= len) return 0;
        uint8_t b = buf[(*pos)++];
        v = (v << 7) | (b & 0x7Fu);
        if ((b & 0x80u) == 0)
        {
            *out = v;
            return 1;
        }
    }
    return 0;
}

static int cmp_tempo_point(const void *a, const void *b)
{
    const tempo_point_t *pa = (const tempo_point_t *) a;
    const tempo_point_t *pb = (const tempo_point_t *) b;
    if (pa->tick < pb->tick) return -1;
    if (pa->tick > pb->tick) return 1;
    if (pa->seq < pb->seq) return -1;
    if (pa->seq > pb->seq) return 1;
    return 0;
}

static void free_tempo_map(fs_handle_t *h)
{
    free(h->tempo_map);
    h->tempo_map = NULL;
    h->tempo_map_count = 0;
    h->smf_division = 480;
}

static void close_tempo_file(FILE *f, int fd_dup, off_t orig_off)
{
    if (fd_dup >= 0 && orig_off >= 0)
    {
        lseek(fd_dup, orig_off, SEEK_SET);
    }
    if (f != NULL) fclose(f);
}

static void build_midi_tempo_map(fs_handle_t *h, const char *path)
{
    free_tempo_map(h);
    h->midi_mode = 0;
    h->reverb_macro = -1;
    h->chorus_macro = -1;
    if (path == NULL) return;
    FILE *f = NULL;
    int fd_dup = -1;
    off_t orig_fd_off = -1;
    if (strncmp(path, "fd://", 5) == 0)
    {
        char *endptr = NULL;
        long src = strtol(path + 5, &endptr, 10);
        if (endptr != path + 5
                && (*endptr == '\0' || *endptr == '\n' || *endptr == '\r' || *endptr == ' ')
                && src >= 0 && src < 65536)
        {
            orig_fd_off = lseek((int) src, 0, SEEK_CUR);
            int d = dup((int) src);
            if (d >= 0)
            {
                if (lseek(d, 0, SEEK_SET) == 0)
                {
                    f = fdopen(d, "rb");
                    if (f != NULL) fd_dup = d;
                    else close(d);
                }
                else
                {
                    close(d);
                }
            }
            if (f == NULL && orig_fd_off >= 0)
            {
                lseek((int) src, orig_fd_off, SEEK_SET);
                orig_fd_off = -1;
            }
        }
    }
    else
    {
        f = fopen(path, "rb");
    }
    if (f == NULL) return;

    uint8_t probe[270];
    size_t probeLen = fread(probe, 1, sizeof(probe), f);
    int mthdOff = -1;
    for (size_t pi = 0; pi + 14 <= probeLen && pi <= 256; pi++)
    {
        if (memcmp(probe + pi, "MThd", 4) == 0)
        {
            mthdOff = (int) pi;
            break;
        }
    }
    if (mthdOff < 0 || fseek(f, (long) (mthdOff + 14), SEEK_SET) != 0)
    {
        close_tempo_file(f, fd_dup, orig_fd_off);
        return;
    }
    uint8_t *hdr = probe + mthdOff;
    uint32_t hdrLen = read_be32(hdr + 4);
    if (hdrLen < 6 || hdrLen > (uint32_t) INT_MAX)
    {
        close_tempo_file(f, fd_dup, orig_fd_off);
        return;
    }
    if (hdrLen > 6 && fseek(f, (long) (hdrLen - 6), SEEK_CUR) != 0)
    {
        close_tempo_file(f, fd_dup, orig_fd_off);
        return;
    }
    int ntracks = read_be16(hdr + 10);
    int divRaw = read_be16(hdr + 12);
    if (divRaw <= 0 || (divRaw & 0x8000) != 0)
    {
        close_tempo_file(f, fd_dup, orig_fd_off);
        return;
    }
    h->smf_division = divRaw;

    int cap = 16;
    int count = 1;
    tempo_point_t *pts = (tempo_point_t *) malloc((size_t) cap * sizeof(tempo_point_t));
    if (pts == NULL)
    {
        close_tempo_file(f, fd_dup, orig_fd_off);
        return;
    }
    pts[0].tick = 0;
    pts[0].seq = 0;
    pts[0].tempo_us = 500000u; /* 120 BPM default */
    pts[0].cum_ms = 0.0;

    int detected_mode = -1;
    int detected_rev = -1;
    int detected_cho = -1;

    for (int t = 0; t < ntracks && t < 512; t++)
    {
        uint8_t chdr[8];
        if (fread(chdr, 1, 8, f) != 8) break;
        uint32_t clen = read_be32(chdr + 4);
        if (clen > (uint32_t) INT_MAX) break;
        if (memcmp(chdr, "MTrk", 4) != 0)
        {
            if (clen > 0 && fseek(f, (long) clen, SEEK_CUR) != 0) break;
            continue;
        }
        if (clen > 16u * 1024u * 1024u)
        {
            if (fseek(f, (long) clen, SEEK_CUR) != 0) break;
            continue;
        }
        uint8_t *trk = (uint8_t *) malloc(clen > 0 ? clen : 1);
        if (trk == NULL) break;
        if (clen > 0 && fread(trk, 1, clen, f) != clen)
        {
            free(trk);
            break;
        }
        size_t pos = 0;
        int64_t curTick = 0;
        uint8_t runStatus = 0;
        while (pos < clen)
        {
            uint32_t delta = 0;
            if (!read_vlq(trk, clen, &pos, &delta)) break;
            curTick += (int64_t) delta;
            if (curTick > INT_MAX) curTick = INT_MAX;
            if (pos >= clen) break;
            uint8_t st = trk[pos];
            if (st < 0x80u)
            {
                if (runStatus < 0x80u || runStatus >= 0xF0u) break;
                st = runStatus;
            }
            else
            {
                pos++;
                if (st < 0xF0u) runStatus = st;
                else if (st < 0xF8u) runStatus = 0;
            }

            if (st == 0xFFu)
            {
                if (pos >= clen) break;
                uint8_t meta = trk[pos++];
                uint32_t mlen = 0;
                if (!read_vlq(trk, clen, &pos, &mlen) || mlen > clen - pos) break;
                if (meta == 0x51u && mlen == 3)
                {
                    uint32_t tus = ((uint32_t) trk[pos] << 16)
                                   | ((uint32_t) trk[pos + 1] << 8)
                                   | (uint32_t) trk[pos + 2];
                    if (tus > 0 && count < 262144)
                    {
                        if (count >= cap)
                        {
                            int ncap = cap * 2;
                            if (ncap > 262144) ncap = 262144;
                            tempo_point_t *npts = (tempo_point_t *) realloc(pts, (size_t) ncap * sizeof(tempo_point_t));
                            if (npts != NULL)
                            {
                                pts = npts;
                                cap = ncap;
                            }
                        }
                        if (count < cap)
                        {
                            pts[count].tick = (int) curTick;
                            pts[count].seq = count;
                            pts[count].tempo_us = tus;
                            pts[count].cum_ms = 0.0;
                            count++;
                        }
                    }
                }
                pos += mlen;
                if (meta == 0x2Fu) break;
            }
            else if (st == 0xF0u || st == 0xF7u)
            {
                uint32_t slen = 0;
                if (!read_vlq(trk, clen, &pos, &slen) || slen > clen - pos) break;
                if (st == 0xF0u && slen >= 4)
                {
                    const uint8_t *sx = trk + pos;
                    uint32_t eff = slen;
                    if (eff > 0 && sx[eff - 1] == 0xF7u) eff--;
                    if (eff >= 4 && sx[0] == 0x7Eu && sx[1] == 0x7Fu && sx[2] == 0x09u)
                    {
                        if (sx[3] == 0x03u) detected_mode = 2; /* GM2 */
                        else if (sx[3] == 0x01u && detected_mode < 0) detected_mode = 3; /* GM1 */
                    }
                    else if (eff >= 8 && sx[0] == 0x41u && sx[2] == 0x42u && sx[3] == 0x12u
                             && (sx[4] == 0x40u || sx[4] == 0x00u) && sx[5] == 0x00u
                             && sx[6] == 0x7Fu && sx[7] == 0x00u)
                    {
                        detected_mode = 0; /* Roland GS Reset (40 00 7F 00) or SC-88 Mode Set (00 00 7F 00) */
                    }
                    else if (eff >= 7 && sx[0] == 0x43u && (sx[1] & 0xF0u) == 0x10u
                             && sx[2] == 0x4Cu && sx[3] == 0x00u && sx[4] == 0x00u
                             && sx[5] == 0x7Eu && sx[6] == 0x00u)
                    {
                        detected_mode = 1; /* Yamaha XG System On */
                    }
                    else if (eff >= 8 && sx[0] == 0x41u && sx[2] == 0x42u && sx[3] == 0x12u
                             && sx[4] == 0x40u && sx[5] == 0x01u && sx[6] == 0x30u)
                    {
                        detected_rev = sx[7] & 0x07u; /* GS Reverb Macro */
                    }
                    else if (eff >= 8 && sx[0] == 0x41u && sx[2] == 0x42u && sx[3] == 0x12u
                             && sx[4] == 0x40u && sx[5] == 0x01u && sx[6] == 0x38u)
                    {
                        detected_cho = sx[7] & 0x07u; /* GS Chorus Macro */
                    }
                    else if (eff >= 8 && sx[0] == 0x43u && (sx[1] & 0xF0u) == 0x10u
                             && sx[2] == 0x4Cu && sx[3] == 0x02u && sx[4] == 0x01u
                             && sx[5] == 0x00u)
                    {
                        detected_rev = 100 + (sx[6] & 0x7Fu); /* XG Reverb Type MSB */
                    }
                    else if (eff >= 8 && sx[0] == 0x43u && (sx[1] & 0xF0u) == 0x10u
                             && sx[2] == 0x4Cu && sx[3] == 0x02u && sx[4] == 0x01u
                             && sx[5] == 0x20u)
                    {
                        detected_cho = 100 + (sx[6] & 0x7Fu); /* XG Chorus Type MSB */
                    }
                }
                pos += slen;
            }
            else if (st >= 0xF1u)
            {
                size_t dbytes = 0;
                if (st == 0xF1u || st == 0xF3u) dbytes = 1;
                else if (st == 0xF2u) dbytes = 2;
                if (dbytes > clen - pos) break;
                pos += dbytes;
            }
            else
            {
                uint8_t hi = st & 0xF0u;
                size_t dbytes = (hi == 0xC0u || hi == 0xD0u) ? 1 : 2;
                if (dbytes > clen - pos) break;
                pos += dbytes;
            }
        }
        free(trk);
    }
    close_tempo_file(f, fd_dup, orig_fd_off);

    /* Stable merge of duplicate ticks (keep last tempo at same tick) after qsort.
     * Tag order isn't critical except at tick 0 where parsed event beats default. */
    if (count > 1)
    {
        qsort(pts + 1, (size_t) (count - 1), sizeof(tempo_point_t), cmp_tempo_point);
        if (pts[1].tick == 0)
        {
            pts[0].tempo_us = pts[1].tempo_us;
        }
        int outIdx = 0;
        for (int i = 1; i < count; i++)
        {
            if (pts[i].tick == pts[outIdx].tick)
            {
                pts[outIdx].tempo_us = pts[i].tempo_us;
            }
            else
            {
                pts[++outIdx] = pts[i];
            }
        }
        count = outIdx + 1;
    }
    for (int i = 1; i < count; i++)
    {
        int dt = pts[i].tick - pts[i - 1].tick;
        pts[i].cum_ms = pts[i - 1].cum_ms
                + ((double) dt * (double) pts[i - 1].tempo_us) / (1000.0 * (double) h->smf_division);
    }
    h->tempo_map = pts;
    h->tempo_map_count = count;
    h->midi_mode = (detected_mode >= 0) ? detected_mode : 0;
    h->reverb_macro = detected_rev;
    h->chorus_macro = detected_cho;
}

static void apply_reverb_preset(fs_handle_t *h);
static void apply_chorus_preset(fs_handle_t *h);

static int gus_midi_cb(void *data, fluid_midi_event_t *evt)
{
    fs_handle_t *h = (fs_handle_t *) data;
    if (h == NULL || h->synth == NULL) return FLUID_FAILED;
    int type = fluid_midi_event_get_type(evt);

    if (type == MIDI_EV_SYSTEM_RESET)
    {
        int rc = fluid_synth_handle_midi_event(h->synth, evt);
        fluid_synth_set_interp_method(h->synth, -1, h->interp_method);
        reset_gus_channel_state(h);
        reset_reverb_chorus_params(h);
        clear_channel_telemetry(h);
        for (int c = 0; c < 16; c++)
        {
            if (apply_forced_channel_override(h, c))
            {
                h->drum_remapped[c] = 0;
            }
            else
            {
                int targetProg = h->forced_prog[c] >= 0 ? h->forced_prog[c] : 0;
                if (!h->is_drum[c])
                {
                    if (!h->block_bank_select) apply_melodic_program(h, c, targetProg, 0);
                    else select_base_preset(h, c, 0, targetProg);
                    if (h->transpose_semitones != 0)
                    {
                        fluid_synth_set_gen(h->synth, c, GEN_COARSETUNE, (float) h->transpose_semitones);
                    }
                }
                else
                {
                    h->drum_program[c] = targetProg;
                    h->drum_remapped[c] = 0;
                    select_base_preset(h, c, 128, targetProg);
                }
            }
            if (h->forced_vol[c] >= 0)
            {
                fluid_synth_cc(h->synth, c, 7, h->forced_vol[c]);
            }
        }
        apply_effective_gain(h);
        apply_default_reverb_cc91(h);
        apply_reverb_preset(h);
        apply_chorus_preset(h);
        return rc;
    }

    if (type == MIDI_EV_SYSEX)
    {
        void *sx_ptr = NULL;
        int sx_len = 0;
        fluid_midi_event_get_sysex(evt, &sx_ptr, &sx_len);
        const uint8_t *sx = (const uint8_t *) sx_ptr;
        int is_sys_reset_sx = 0;
        if (sx != NULL && sx_len >= 4)
        {
            if (sx[0] == 0x7Eu && sx[1] == 0x7Fu && sx[2] == 0x09u && (sx[3] == 0x01u || sx[3] == 0x03u))
            {
                h->midi_mode = (sx[3] == 0x03u) ? 2 : 3;
                is_sys_reset_sx = 1;
            }
            else if (sx_len >= 9 && sx[0] == 0x41u && sx[2] == 0x42u && sx[3] == 0x12u
                     && sx[5] == 0x00u && sx[6] == 0x7Fu
                     && ((sx[4] == 0x40u && (sx[7] == 0x00u || sx[7] == 0x7Fu))
                         || (sx[4] == 0x00u && (sx[7] == 0x00u || sx[7] == 0x01u))))
            {
                h->midi_mode = (sx[4] == 0x00u || sx[7] == 0x00u) ? 0 : 3;
                is_sys_reset_sx = 1;
            }
            else if (sx_len >= 7 && sx[0] == 0x43u && (sx[1] & 0xF0u) == 0x10u
                     && sx[2] == 0x4Cu && sx[3] == 0x00u && sx[4] == 0x00u
                     && (sx[5] == 0x7Eu || sx[5] == 0x7Fu) && sx[6] == 0x00u)
            {
                h->midi_mode = 1;
                is_sys_reset_sx = 1;
            }
        }

        int prev_sf[16], prev_bank[16], prev_prog[16], prev_vol[16];
        float prev_att[16];
        for (int c = 0; c < 16; c++)
        {
            prev_sf[c] = 0;
            prev_bank[c] = 0;
            prev_prog[c] = 0;
            prev_vol[c] = h->cur_volume[c];
            fluid_synth_get_program(h->synth, c, &prev_sf[c], &prev_bank[c], &prev_prog[c]);
            fluid_synth_get_cc(h->synth, c, 7, &prev_vol[c]);
            prev_att[c] = fluid_synth_get_gen(h->synth, c, GEN_ATTENUATION);
        }
        int rc = fluid_synth_handle_midi_event(h->synth, evt);
        for (int c = 0; c < 16; c++)
        {
            int sf = 0, b = 0, p = 0, cur_vol = prev_vol[c];
            if (fluid_synth_get_program(h->synth, c, &sf, &b, &p) != FLUID_OK) continue;
            if (fluid_synth_get_cc(h->synth, c, 7, &cur_vol) == FLUID_OK && cur_vol != prev_vol[c])
            {
                h->cur_volume[c] = cur_vol & 0x7F;
            }
            if (b >= 128)
            {
                if (!h->is_drum[c] || prev_bank[c] < 128 || sf != prev_sf[c] || p != prev_prog[c])
                {
                    h->is_drum[c] = 1;
                    h->drum_program[c] = p & 0x7F;
                    clear_single_channel_telemetry(h, c);
                    h->drum_remapped[c] = 0;
                    fluid_synth_set_gen(h->synth, c, GEN_ATTENUATION, 0.0f);
                    fluid_synth_set_gen(h->synth, c, GEN_PAN, 0.0f);
                    fluid_synth_set_gen(h->synth, c, GEN_COARSETUNE, 0.0f);
                }
            }
            else
            {
                float cur_att = fluid_synth_get_gen(h->synth, c, GEN_ATTENUATION);
                int switched_from_drum = (prev_bank[c] >= 128);
                int reset_occurred = (sf != prev_sf[c]) || (b != prev_bank[c]) || (p != prev_prog[c])
                                     || (cur_att != prev_att[c]) || is_sys_reset_sx;
                if (switched_from_drum || reset_occurred)
                {
                    clear_single_channel_telemetry(h, c);
                    if (h->override_drum_map[c] != NULL || (h->forced_sfont[c] > 0 && h->forced_sf_bank[c] >= 128))
                    {
                        h->is_drum[c] = 1;
                        h->drum_remapped[c] = 0;
                        fluid_synth_set_channel_type(h->synth, c, CHANNEL_TYPE_DRUM);
                        fluid_synth_set_gen(h->synth, c, GEN_COARSETUNE, 0.0f);
                    }
                    else
                    {
                        h->is_drum[c] = 0;
                        h->drum_remapped[c] = 0;
                        fluid_synth_set_channel_type(h->synth, c, CHANNEL_TYPE_MELODIC);
                        if (switched_from_drum || p != prev_prog[c])
                        {
                            h->cur_program[c] = p & 0x7F;
                        }
                        if (is_sys_reset_sx || (reset_occurred && !switched_from_drum && b == 0 && p == 0))
                        {
                            h->bank_msb[c] = 0;
                            h->bank_lsb[c] = 0;
                        }
                        if (!apply_forced_channel_override(h, c))
                        {
                            int targetProg = h->forced_prog[c] >= 0 ? h->forced_prog[c] : h->cur_program[c];
                            if (!h->block_bank_select)
                            {
                                apply_melodic_program(h, c, targetProg, 0);
                            }
                            else
                            {
                                select_base_preset(h, c, 0, targetProg);
                            }
                        }
                        if (h->transpose_semitones != 0)
                        {
                            fluid_synth_set_gen(h->synth, c, GEN_COARSETUNE, (float) h->transpose_semitones);
                        }
                    }
                }
            }
            if (h->is_drum[c])
            {
                if (apply_forced_channel_override(h, c))
                {
                    h->drum_remapped[c] = 0;
                }
                else if (h->forced_prog[c] >= 0)
                {
                    h->drum_program[c] = h->forced_prog[c];
                    h->drum_remapped[c] = 0;
                    select_base_preset(h, c, 128, h->forced_prog[c]);
                }
            }
            if (h->forced_vol[c] >= 0)
            {
                fluid_synth_cc(h->synth, c, 7, h->forced_vol[c]);
            }
        }

        if (is_sys_reset_sx)
        {
            fluid_synth_set_interp_method(h->synth, -1, h->interp_method);
            reset_reverb_chorus_params(h);
            apply_effective_gain(h);
            apply_volume_curves(h);
            apply_default_reverb_cc91(h);
            apply_reverb_preset(h);
            apply_chorus_preset(h);
        }
        else if (sx != NULL && sx_len >= 6)
        {
            /* Universal Realtime Master Volume: 7F 7F 04 01 ll mm */
            if (sx[0] == 0x7Fu && sx[2] == 0x04u && sx[3] == 0x01u)
            {
                int val14 = ((int) (sx[5] & 0x7Fu) << 7) | (int) (sx[4] & 0x7Fu);
                h->sysex_master_vol = (val14 <= 0) ? 0.0 : pow((double) val14 / 16383.0, 1.660964);
                apply_effective_gain(h);
            }
            /* Roland GS DT1: 41 dev 42 12 aa bb cc vv ... */
            else if (sx_len >= 8 && sx[0] == 0x41u && sx[2] == 0x42u && sx[3] == 0x12u && sx[4] == 0x40u)
            {
                if (sx[5] == 0x00u && sx[6] == 0x04u) /* GS Master Volume */
                {
                    int v = sx[7] & 0x7Fu;
                    h->sysex_master_vol = (v <= 0) ? 0.0 : pow((double) v / 127.0, 1.660964);
                    apply_effective_gain(h);
                }
                else if (sx[5] == 0x01u)
                {
                    int v = sx[7] & 0x7Fu;
                    if (sx[6] == 0x30u) /* Reverb Macro */
                    {
                        h->reverb_macro = v & 7;
                        h->gs_reverb_char = v & 7;
                        h->gs_reverb_time = 64;
                        h->gs_reverb_pre_lpf = 0;
                        apply_reverb_preset(h);
                    }
                    else if (sx[6] == 0x31u) /* Reverb Character */
                    {
                        h->gs_reverb_char = v & 7;
                        h->reverb_macro = v & 7;
                        apply_reverb_preset(h);
                    }
                    else if (sx[6] == 0x32u) /* Reverb Pre-LPF */
                    {
                        h->gs_reverb_pre_lpf = v & 7;
                        apply_reverb_preset(h);
                    }
                    else if (sx[6] == 0x33u) /* Reverb Level */
                    {
                        h->gs_reverb_level = v;
                        apply_reverb_preset(h);
                    }
                    else if (sx[6] == 0x34u) /* Reverb Time */
                    {
                        h->gs_reverb_time = v;
                        apply_reverb_preset(h);
                    }
                    else if (sx[6] == 0x38u) /* Chorus Macro */
                    {
                        h->chorus_macro = v & 7;
                        apply_chorus_preset(h);
                    }
                    else if (sx[6] == 0x3Au) /* Chorus Level */
                    {
                        h->gs_chorus_level = v;
                        apply_chorus_preset(h);
                    }
                }
                else if ((sx[5] & 0xF0u) == 0x10u && sx[6] == 0x22u && is_global_reverb_mode(h))
                {
                    /* Global Reverb mode: keep channel CC91 locked to global send. */
                    int ch = sx[5] & 0x0Fu;
                    ch = ch >= 0x0A ? ch : (ch == 0 ? 9 : ch - 1);
                    if (ch >= 0 && ch < 16) fluid_synth_cc(h->synth, ch, 91, default_cc91_send(h));
                }
            }
            /* Yamaha XG Parameter Change: 43 1n 4C aa bb cc vv */
            else if (sx_len >= 7 && sx[0] == 0x43u && (sx[1] & 0xF0u) == 0x10u && sx[2] == 0x4Cu)
            {
                if (sx[3] == 0x00u && sx[4] == 0x00u && sx[5] == 0x04u) /* XG Master Volume */
                {
                    int v = sx[6] & 0x7Fu;
                    h->sysex_master_vol = (v <= 0) ? 0.0 : pow((double) v / 127.0, 1.660964);
                    apply_effective_gain(h);
                }
                else if (sx[3] == 0x02u && sx[4] == 0x01u)
                {
                    int v = sx[6] & 0x7Fu;
                    if (sx[5] == 0x00u) /* XG Reverb Type MSB */
                    {
                        h->reverb_macro = 100 + v;
                        apply_reverb_preset(h);
                    }
                    else if (sx[5] == 0x0Cu) /* XG Reverb Return */
                    {
                        h->xg_reverb_return = v;
                        apply_reverb_preset(h);
                    }
                    else if (sx[5] == 0x20u) /* XG Chorus Type MSB */
                    {
                        h->chorus_macro = 100 + v;
                        apply_chorus_preset(h);
                    }
                    else if (sx[5] == 0x2Cu) /* XG Chorus Return */
                    {
                        h->xg_chorus_return = v;
                        apply_chorus_preset(h);
                    }
                }
                else if (sx[3] == 0x08u && sx[5] == 0x13u && is_global_reverb_mode(h))
                {
                    int ch = sx[4] & 0x7Fu;
                    if (ch >= 0 && ch < 16) fluid_synth_cc(h->synth, ch, 91, default_cc91_send(h));
                }
            }
        }
        return rc;
    }

    int chan = fluid_midi_event_get_channel(evt);
    if (chan < 0 || chan > 15) return fluid_synth_handle_midi_event(h->synth, evt);

    if (type == MIDI_EV_CONTROL_CHANGE)
    {
        int cc = fluid_midi_event_get_control(evt);
        int value = fluid_midi_event_get_value(evt) & 0x7F;
        if (cc == 0)
        {
            h->bank_msb[chan] = value;
            if (h->forced_prog[chan] >= 0) return FLUID_OK;
            if (!h->block_bank_select)
            {
                int sf = 0, prev_b = 0, p = 0;
                fluid_synth_get_program(h->synth, chan, &sf, &prev_b, &p);
                int rc = fluid_synth_handle_midi_event(h->synth, evt);
                int new_b = 0;
                if (fluid_synth_get_program(h->synth, chan, &sf, &new_b, &p) == FLUID_OK)
                {
                    if (prev_b < 128 && new_b >= 128)
                    {
                        h->is_drum[chan] = 1;
                        h->drum_remapped[chan] = 0;
                        clear_single_channel_telemetry(h, chan);
                        fluid_synth_set_gen(h->synth, chan, GEN_ATTENUATION, 0.0f);
                        fluid_synth_set_gen(h->synth, chan, GEN_PAN, 0.0f);
                        fluid_synth_set_gen(h->synth, chan, GEN_COARSETUNE, 0.0f);
                    }
                    else if (prev_b >= 128 && new_b < 128)
                    {
                        h->is_drum[chan] = 0;
                        h->drum_remapped[chan] = 0;
                        clear_single_channel_telemetry(h, chan);
                        h->cur_mel_att[chan] = gus_amp_to_att_cb(100, h->ref_amp);
                        h->cur_mel_pan[chan] = 0.0f;
                        restore_melodic_channel_gens(h, chan);
                    }
                }
                return rc;
            }
        }
        else if (cc == 32)
        {
            h->bank_lsb[chan] = value;
            if (h->forced_prog[chan] >= 0) return FLUID_OK;
            if (!h->block_bank_select && h->midi_mode != 1 && h->midi_mode != 2) return FLUID_OK;
        }
        else if (cc == 7)
        {
            h->cur_volume[chan] = value;
            if (h->forced_vol[chan] >= 0) return FLUID_OK;
        }
        else if (cc == 91)
        {
            if (h->reverb_mode == 0 || is_global_reverb_mode(h))
            {
                return FLUID_OK;
            }
        }
        else if (cc == 121)
        {
            /* FluidSynth CC121 (Reset All Controllers) zeroes channel GEN_ATTENUATION/PAN/COARSETUNE!
             * Restore melodic GUS attenuation/pan/transpose and Global CC91 immediately afterward. */
            int rc = fluid_synth_handle_midi_event(h->synth, evt);
            fs_tel_cc121(&h->tel, chan);
            restore_melodic_channel_gens(h, chan);
            if (h->reverb_mode == 0)
            {
                fluid_synth_cc(h->synth, chan, 91, 0);
            }
            else if (is_global_reverb_mode(h))
            {
                fluid_synth_cc(h->synth, chan, 91, default_cc91_send(h));
            }
            return rc;
        }
        else if (cc == 64)
        {
            fs_tel_cc64(&h->tel, chan, value);
        }
        else if (cc == 120)
        {
            fs_tel_cc120(&h->tel, chan);
        }
        else if (cc == 123)
        {
            fs_tel_cc123(&h->tel, chan);
        }
        return fluid_synth_handle_midi_event(h->synth, evt);
    }

    if (type == MIDI_EV_PROGRAM_CHANGE)
    {
        int program = fluid_midi_event_get_program(evt) & 0x7F;
        if (!h->block_bank_select && h->forced_prog[chan] < 0 && h->forced_sfont[chan] <= 0 && h->override_drum_map[chan] == NULL)
        {
            int want_drum = h->is_drum[chan];
            if (h->midi_mode == 1)
            {
                if (h->bank_msb[chan] == 127 || h->bank_msb[chan] == 126) want_drum = 1;
                else if (h->bank_msb[chan] == 0 && chan != 9) want_drum = 0;
            }
            else if (h->midi_mode == 2)
            {
                if (h->bank_msb[chan] == 120) want_drum = 1;
                else if (h->bank_msb[chan] == 121) want_drum = 0;
            }
            if (want_drum != h->is_drum[chan])
            {
                h->is_drum[chan] = want_drum;
                h->drum_remapped[chan] = 0;
                clear_single_channel_telemetry(h, chan);
                fluid_synth_set_channel_type(h->synth, chan, want_drum ? CHANNEL_TYPE_DRUM : CHANNEL_TYPE_MELODIC);
                if (want_drum)
                {
                    fluid_synth_set_gen(h->synth, chan, GEN_ATTENUATION, 0.0f);
                    fluid_synth_set_gen(h->synth, chan, GEN_PAN, 0.0f);
                    fluid_synth_set_gen(h->synth, chan, GEN_COARSETUNE, 0.0f);
                }
                else
                {
                    h->cur_mel_att[chan] = gus_amp_to_att_cb(100, h->ref_amp);
                    h->cur_mel_pan[chan] = 0.0f;
                    restore_melodic_channel_gens(h, chan);
                }
            }
        }
        if (h->is_drum[chan]) h->drum_program[chan] = program;
        h->cur_program[chan] = program;
        if (h->forced_prog[chan] >= 0 || h->forced_sfont[chan] > 0 || h->override_drum_map[chan] != NULL) return FLUID_OK;

        if (h->is_drum[chan])
        {
            select_base_preset(h, chan, 128, program);
            h->drum_remapped[chan] = 0;
            return FLUID_OK;
        }
        if (!h->block_bank_select)
        {
            if (apply_melodic_program(h, chan, program, 1))
            {
                return FLUID_OK;
            }
        }
        else if (h->base_sf_count > 0)
        {
            select_base_preset(h, chan, 0, program);
            return FLUID_OK;
        }
        return fluid_synth_handle_midi_event(h->synth, evt);
    }

    if (type == MIDI_EV_NOTE_OFF)
    {
        return handle_note_off_event(h, chan, fluid_midi_event_get_key(evt), evt);
    }

    if (type == MIDI_EV_NOTE_ON)
    {
        int key = fluid_midi_event_get_key(evt);
        int vel = fluid_midi_event_get_velocity(evt);
        if (vel <= 0)
        {
            return handle_note_off_event(h, chan, key, evt);
        }
        if (h->muted[chan])
        {
            return FLUID_OK;
        }
        record_note_on(h, chan, key);
        if (h->is_drum[chan])
        {
            return handle_drum_note_on(h, chan, key, evt, vel);
        }
    }

    return fluid_synth_handle_midi_event(h->synth, evt);
}

static void arm_fade_in(fs_handle_t *h)
{
    int sr = h->sample_rate > 0 ? h->sample_rate : 44100;
    int n = sr / 250; /* 4 ms anti-click micro-fade */
    if (n < 64) n = 64;
    h->fade_in_total = n;
    h->fade_in_rem = n;
}

static void apply_reverb_preset(fs_handle_t *h)
{
    if (h->synth == NULL) return;
    if (h->reverb_mode == 0)
    {
        fluid_synth_reverb_on(h->synth, -1, 0);
        return;
    }
    double room = 0.607, damp = 0.20, width = 0.50, char_gain = 1.0;
    int rev_level_byte = h->gs_reverb_level;
    int m = h->reverb_macro;
    if (m >= 100)
    {
        int msb = m - 100;
        if (msb == 0)
        {
            fluid_synth_reverb_on(h->synth, -1, 0);
            return;
        }
        if (msb == 1)      { room = 0.64; damp = 0.22; width = 0.65; char_gain = 1.00; } /* XG Hall */
        else if (msb == 2) { room = 0.42; damp = 0.38; width = 0.45; char_gain = 0.90; } /* XG Room */
        else if (msb == 3) { room = 0.54; damp = 0.28; width = 0.60; char_gain = 0.95; } /* XG Stage */
        else if (msb == 4) { room = 0.58; damp = 0.15; width = 0.70; char_gain = 1.00; } /* XG Plate */
        rev_level_byte = h->xg_reverb_return;
    }
    else
    {
        /* TiMidity++ Freeverb GS reverb character mapping (char=4 Hall 2 default). */
        static const double gs_base_room[8]  = { 0.30, 0.42, 0.52, 0.57, 0.607, 0.55, 0.48, 0.50 };
        static const double gs_base_damp[8]  = { 0.38, 0.32, 0.28, 0.24, 0.20,  0.12, 0.25, 0.25 };
        static const double gs_base_width[8] = { 0.40, 0.45, 0.50, 0.50, 0.50,  0.60, 0.70, 0.85 };
        static const double gs_char_gain[8]  = { 0.80, 0.85, 0.90, 0.95, 1.00,  1.00, 0.90, 0.95 };
        int ch = (h->gs_reverb_char >= 0 && h->gs_reverb_char <= 7) ? h->gs_reverb_char : 4;
        if (m >= 0 && m <= 7) ch = m;
        room = gs_base_room[ch] + ((double) (h->gs_reverb_time - 64) / 64.0) * 0.22;
        if (room < 0.05) room = 0.05;
        if (room > 0.96) room = 0.96;
        damp = gs_base_damp[ch] + (double) h->gs_reverb_pre_lpf * 0.06;
        if (damp < 0.0) damp = 0.0;
        if (damp > 0.95) damp = 0.95;
        width = gs_base_width[ch];
        char_gain = gs_char_gain[ch];
        rev_level_byte = h->gs_reverb_level;
    }
    if (rev_level_byte < 0) rev_level_byte = 0;
    if (rev_level_byte > 127) rev_level_byte = 127;
    /* Exact wet-level calibration matching TiMidity++ Freeverb (0.0 dB error at GS default). */
    double level = 0.3928 * (1.0 + 0.2 * width) * sqrt((double) rev_level_byte / 127.0)
                   * char_gain * ((double) h->reverb_return_percent / 100.0);
    if (level < 0.0) level = 0.0;
    if (level > 1.0) level = 1.0;
    fluid_synth_reverb_on(h->synth, -1, 1);
    fluid_synth_set_reverb_group_roomsize(h->synth, -1, room);
    fluid_synth_set_reverb_group_damp(h->synth, -1, damp);
    fluid_synth_set_reverb_group_width(h->synth, -1, width);
    fluid_synth_set_reverb_group_level(h->synth, -1, level);
}

static void apply_chorus_preset(fs_handle_t *h)
{
    if (h->synth == NULL) return;
    fluid_synth_chorus_on(h->synth, -1, h->user_chorus_active ? 1 : 0);
    if (!h->user_chorus_active) return;
    int nr = 3;
    double speed = 0.35, depth = 6.0;
    int cho_byte = h->gs_chorus_level;
    int m = h->chorus_macro;
    if (m >= 0 && m <= 7)
    {
        static const int gs_nr[8]       = { 3, 3, 3, 4, 4, 2, 2, 2 };
        static const double gs_speed[8] = { 0.30, 0.40, 0.55, 0.45, 0.35, 0.25, 0.15, 0.15 };
        static const double gs_depth[8] = { 4.0,  6.0,  8.0,  9.0,  7.0,  12.0, 10.0, 10.0 };
        nr = gs_nr[m];
        speed = gs_speed[m];
        depth = gs_depth[m];
        cho_byte = h->gs_chorus_level;
    }
    else if (m >= 100)
    {
        int msb = m - 100;
        if (msb == 0)
        {
            fluid_synth_chorus_on(h->synth, -1, 0);
            return;
        }
        if (msb == 65)      { nr = 3; speed = 0.40; depth = 6.5; }  /* XG Chorus */
        else if (msb == 66) { nr = 3; speed = 0.55; depth = 8.5; }  /* XG Celeste */
        else if (msb == 67) { nr = 2; speed = 0.25; depth = 12.0; } /* XG Flanger */
        cho_byte = h->xg_chorus_return;
    }
    double clevel = h->user_chorus_level * ((double) cho_byte / 64.0);
    if (clevel < 0.0) clevel = 0.0;
    if (clevel > 5.0) clevel = 5.0;
    fluid_synth_set_chorus_group_nr(h->synth, -1, nr);
    fluid_synth_set_chorus_group_speed(h->synth, -1, speed);
    fluid_synth_set_chorus_group_depth(h->synth, -1, depth);
    fluid_synth_set_chorus_group_type(h->synth, -1, FLUID_CHORUS_MOD_SINE);
    fluid_synth_set_chorus_group_level(h->synth, -1, clevel);
}

static inline uint32_t xorshift32(uint32_t *state)
{
    uint32_t x = *state;
    if (x == 0) x = 0x12345678u;
    x ^= x << 13;
    x ^= x >> 17;
    x ^= x << 5;
    *state = x;
    return x;
}

static int ensure_render_buffers(fs_handle_t *h, int frames)
{
    if (frames <= 0 || (size_t) frames > SIZE_MAX / (2 * sizeof(float))) return 0;
    if (frames <= h->block_frames && h->fleft != NULL && h->fright != NULL
            && h->fblock != NULL && h->block != NULL)
        return 1;
    float *nl = (float *) realloc(h->fleft, (size_t) frames * sizeof(float));
    if (nl == NULL) return 0;
    h->fleft = nl;
    float *nr = (float *) realloc(h->fright, (size_t) frames * sizeof(float));
    if (nr == NULL) return 0;
    h->fright = nr;
    float *nfb = (float *) realloc(h->fblock, (size_t) frames * 2 * sizeof(float));
    if (nfb == NULL) return 0;
    h->fblock = nfb;
    int16_t *nb = (int16_t *) realloc(h->block, (size_t) frames * 2 * sizeof(int16_t));
    if (nb == NULL) return 0;
    h->block = nb;
    h->block_frames = frames;
    return 1;
}

JNIEXPORT jstring JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeVersion(JNIEnv *env, jclass clazz)
{
    (void) clazz;
    return (*env)->NewStringUTF(env, fluid_version_str());
}

JNIEXPORT jlong JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeCreate(JNIEnv *env, jclass clazz,
                                                              jint rate, jint gainPermille,
                                                              jint blockBankSelect)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = (fs_handle_t *) calloc(1, sizeof(fs_handle_t));
    if (h == NULL) return 0;
    pthread_mutex_init(&h->lock, NULL);
    for (int c = 0; c < 16; c++)
    {
        h->is_drum[c] = (c == 9) ? 1 : 0;
        h->prev_is_drum[c] = h->is_drum[c];
        h->has_prev_is_drum[c] = 0;
        h->cur_volume[c] = 100;
        h->forced_prog[c] = -1;
        h->forced_vol[c] = -1;
        h->forced_sfont[c] = -1;
        h->forced_sf_amp[c] = -1;
        h->forced_sf_pan[c] = -1;
    }
    clear_channel_telemetry(h);
    if (!ensure_render_buffers(h, 4096)) goto fail;
    h->settings = new_fluid_settings();
    if (h->settings == NULL) goto fail;
    if (rate <= 0) rate = 44100;
    else if (rate < 8000) rate = 8000;
    else if (rate > 96000) rate = 96000;
    if (gainPermille < 0) gainPermille = 0;
    if (gainPermille > 2000) gainPermille = 2000;
    h->sample_rate = rate;
    h->cur_vol_curve_mode = -1;
    h->reverb_macro = -1;
    h->chorus_macro = -1;
    h->reverb_mode = 3;
    h->reverb_level_setting = 0;
    h->reverb_return_percent = 100;
    h->user_chorus_active = 0;
    h->user_chorus_level = 0.50;
    reset_reverb_chorus_params(h);
    h->dither_rng = 0x12345678u;
    h->base_gain_permille = gainPermille;
    h->ref_amp = 100;
    h->base_ref_amp = 100;
    fluid_settings_setnum(h->settings, "synth.sample-rate", (double) rate);
    fluid_settings_setnum(h->settings, "synth.gain", gainPermille / 1000.0);
    fluid_settings_setint(h->settings, "synth.polyphony", 256);
    fluid_settings_setint(h->settings, "synth.threadsafe-api", 0);
    fluid_settings_setstr(h->settings, "synth.reverb.engine", "free");
    fluid_settings_setint(h->settings, "synth.reverb.active", 1);
    fluid_settings_setint(h->settings, "synth.chorus.active", 0);
    fluid_settings_setnum(h->settings, "synth.overflow.released", -4000.0);
    fluid_settings_setnum(h->settings, "synth.overflow.sustained", -1500.0);
    fluid_settings_setnum(h->settings, "synth.overflow.percussion", 1500.0);
    fluid_settings_setnum(h->settings, "synth.overflow.age", 200.0);
    fluid_settings_setnum(h->settings, "synth.overflow.volume", 2500.0);
    h->block_bank_select = blockBankSelect != 0;
    fluid_settings_setstr(h->settings, "synth.midi-bank-select",
                          h->block_bank_select ? "gm" : "gs");
    fluid_settings_setstr(h->settings, "audio.file.name", "");
    h->synth = new_fluid_synth(h->settings);
    if (h->synth == NULL) goto fail;
    h->interp_method = FLUID_INTERP_7THORDER;
    fluid_synth_set_interp_method(h->synth, -1, h->interp_method);
    install_reverb_send_mod(h->synth);
    apply_volume_curves(h);
    apply_default_reverb_cc91(h);
    apply_reverb_preset(h);
    apply_chorus_preset(h);
    LOGI("synth created: rate=%d gain=%.3f fluid=%s (freeverb+timidity-parity)", (int) rate, gainPermille / 1000.0, fluid_version_str());
    return (jlong) (intptr_t) h;

fail:
    if (h->settings != NULL) delete_fluid_settings(h->settings);
    free(h->fleft);
    free(h->fright);
    free(h->fblock);
    free(h->block);
    pthread_mutex_destroy(&h->lock);
    free(h);
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeConfigureDsp(JNIEnv *env, jclass clazz,
                                                                    jlong handle,
                                                                    jint polyphony,
                                                                    jint reverbMode,
                                                                    jint reverbLevel,
                                                                    jint chorusActive,
                                                                    jint chorusLevelPermille)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return 0;
    int actual_polyphony = 0;
    pthread_mutex_lock(&h->lock);
    if (h->synth != NULL)
    {
        if (polyphony > 0)
        {
            int p = polyphony < 16 ? 16 : (polyphony > 1024 ? 1024 : polyphony);
            fluid_synth_set_polyphony(h->synth, p);
        }
        actual_polyphony = fluid_synth_get_polyphony(h->synth);
        h->reverb_mode = (reverbMode < 0 || reverbMode > 4) ? 3 : reverbMode;
        h->reverb_level_setting = reverbLevel < 0 ? 0 : (reverbLevel > 127 ? 127 : reverbLevel);
        apply_reverb_preset(h);
        apply_default_reverb_cc91(h);

        h->user_chorus_active = chorusActive ? 1 : 0;
        double clevel = chorusLevelPermille / 1000.0;
        if (clevel < 0.0) clevel = 0.0;
        if (clevel > 5.0) clevel = 5.0;
        h->user_chorus_level = clevel;
        apply_chorus_preset(h);
    }
    pthread_mutex_unlock(&h->lock);
    return actual_polyphony;
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeSetReverbReturn(JNIEnv *env, jclass clazz,
                                                                       jlong handle, jint percent)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return;
    int p = percent < 0 ? 0 : (percent > 100 ? 100 : percent);
    pthread_mutex_lock(&h->lock);
    h->reverb_return_percent = p;
    apply_reverb_preset(h);
    pthread_mutex_unlock(&h->lock);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeSetInterpMethod(JNIEnv *env, jclass clazz,
                                                                       jlong handle, jint method)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return;
    int m = FLUID_INTERP_7THORDER;
    switch (method)
    {
        case 0: m = FLUID_INTERP_NONE; break;
        case 1: m = FLUID_INTERP_LINEAR; break;
        case 4: m = FLUID_INTERP_4THORDER; break;
        case 7:
        default: m = FLUID_INTERP_7THORDER; break;
    }
    pthread_mutex_lock(&h->lock);
    h->interp_method = m;
    if (h->synth != NULL)
    {
        fluid_synth_set_interp_method(h->synth, -1, m);
    }
    pthread_mutex_unlock(&h->lock);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeDelete(JNIEnv *env, jclass clazz, jlong handle)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return;
    pthread_mutex_lock(&h->lock);
    if (h->player != NULL) { delete_fluid_player(h->player); h->player = NULL; }
    if (h->synth != NULL) { delete_fluid_synth(h->synth); h->synth = NULL; }
    if (h->settings != NULL) { delete_fluid_settings(h->settings); h->settings = NULL; }
    for (int c = 0; c < 16; c++) clear_channel_ext_override(h, c);
    free(h->base_sf_ids);
    h->base_sf_ids = NULL;
    h->base_sf_count = 0;
    h->base_sf_cap = 0;
    free(h->gus_mel);
    free(h->gus_drum);
    free_tempo_map(h);
    free(h->fleft);
    free(h->fright);
    free(h->fblock);
    free(h->block);
    pthread_mutex_unlock(&h->lock);
    pthread_mutex_destroy(&h->lock);
    free(h);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeSetGusMap(JNIEnv *env, jclass clazz,
                                                                 jlong handle, jintArray melodic,
                                                                 jintArray drums)
{
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return;
    int *new_mel = NULL;
    int new_mel_count = 0;
    int *new_drum = NULL;
    int new_drum_count = 0;
    int max_amp = 100;
    if (melodic != NULL)
    {
        jsize n = (*env)->GetArrayLength(env, melodic);
        if (n >= GUS_ENTRY_STRIDE && n % GUS_ENTRY_STRIDE == 0)
        {
            new_mel = (int *) malloc(sizeof(int) * (size_t) n);
            if (new_mel == NULL)
            {
                return;
            }
            (*env)->GetIntArrayRegion(env, melodic, 0, n, (jint *) new_mel);
            new_mel_count = n / GUS_ENTRY_STRIDE;
            for (int i = 0; i < new_mel_count; i++)
            {
                int amp = new_mel[i * GUS_ENTRY_STRIDE + 5];
                if (amp > max_amp) max_amp = amp;
            }
        }
    }
    if (drums != NULL)
    {
        jsize n = (*env)->GetArrayLength(env, drums);
        if (n >= GUS_ENTRY_STRIDE && n % GUS_ENTRY_STRIDE == 0)
        {
            new_drum = (int *) malloc(sizeof(int) * (size_t) n);
            if (new_drum == NULL)
            {
                free(new_mel);
                return;
            }
            (*env)->GetIntArrayRegion(env, drums, 0, n, (jint *) new_drum);
            new_drum_count = n / GUS_ENTRY_STRIDE;
            for (int i = 0; i < new_drum_count; i++)
            {
                int amp = new_drum[i * GUS_ENTRY_STRIDE + 5];
                if (amp > max_amp) max_amp = amp;
            }
        }
    }
    if (max_amp > GUS_REF_AMP_CAP) max_amp = GUS_REF_AMP_CAP;
    pthread_mutex_lock(&h->lock);
    free(h->gus_mel);
    h->gus_mel = new_mel;
    h->gus_mel_count = new_mel_count;
    free(h->gus_drum);
    h->gus_drum = new_drum;
    h->gus_drum_count = new_drum_count;
    h->base_ref_amp = max_amp;
    h->ref_amp = 0;
    recompute_ref_amp(h);
    LOGI("gus map: %d melodic, %d drum elements, ref_amp=%d, bank select %s",
         h->gus_mel_count, h->gus_drum_count, h->ref_amp,
         h->block_bank_select ? "ignored" : "from config");
    pthread_mutex_unlock(&h->lock);
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeLoadSoundfont(JNIEnv *env, jclass clazz,
                                                                     jlong handle, jstring jpath,
                                                                     jint resetPresets)
{
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return -1;
    char *raw = dup_utf(env, jpath);
    if (raw == NULL) return -1;
    char *path = resolve_fd_ref(raw);
    free(raw);
    if (path == NULL)
    {
        LOGE("soundfont path is not readable");
        return -1;
    }
    /* Path validation (dup_utf/resolve_fd_ref) is already done outside h->lock;
     * h->lock must remain held around fluid_synth_sfload and base_sf_ids because
     * fluid_synth_t* is not safe for concurrent access with fluid_synth_write_float. */
    pthread_mutex_lock(&h->lock);
    int id = (h->synth != NULL) ? fluid_synth_sfload(h->synth, path, resetPresets != 0) : -1;
    if (id > 0)
    {
        if (h->base_sf_count >= h->base_sf_cap)
        {
            int new_cap = (h->base_sf_cap > 0) ? h->base_sf_cap * 2 : 16;
            int *grown = (int *) realloc(h->base_sf_ids, sizeof(int) * (size_t) new_cap);
            if (grown != NULL)
            {
                h->base_sf_ids = grown;
                h->base_sf_cap = new_cap;
            }
            else
            {
                LOGE("out of memory growing base_sf_ids");
            }
        }
        if (h->base_sf_count < h->base_sf_cap)
        {
            h->base_sf_ids[h->base_sf_count++] = id;
        }
    }
    pthread_mutex_unlock(&h->lock);
    LOGI("sfload(%s) -> %d", path, id);
    free(path);
    return id;
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeLoadOverrideSoundfont(JNIEnv *env, jclass clazz,
                                                                             jlong handle, jstring jpath)
{
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return -1;
    char *raw = dup_utf(env, jpath);
    if (raw == NULL) return -1;
    char *path = resolve_fd_ref(raw);
    free(raw);
    if (path == NULL) return -1;
    pthread_mutex_lock(&h->lock);
    int id = -1;
    if (h->synth != NULL && h->settings != NULL)
    {
        /* Load samples on demand per preset so auditioning large SF2s stays light on RAM. */
        fluid_settings_setint(h->settings, "synth.dynamic-sample-loading", 1);
        id = fluid_synth_sfload(h->synth, path, 0);
        fluid_settings_setint(h->settings, "synth.dynamic-sample-loading", 0);
    }
    pthread_mutex_unlock(&h->lock);
    LOGI("sfload override(%s) -> %d", path, id);
    free(path);
    return id;
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeUnloadSoundfont(JNIEnv *env, jclass clazz,
                                                                       jlong handle, jint sfId)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || sfId <= 0) return -1;
    pthread_mutex_lock(&h->lock);
    if (h->synth == NULL)
    {
        pthread_mutex_unlock(&h->lock);
        return -1;
    }
    for (int i = 0; i < h->base_sf_count; i++)
    {
        if (h->base_sf_ids[i] == (int) sfId)
        {
            pthread_mutex_unlock(&h->lock);
            LOGE("refusing to unload base soundfont id=%d", (int) sfId);
            return -1;
        }
    }
    int rc = fluid_synth_sfunload(h->synth, (int) sfId, 0);
    pthread_mutex_unlock(&h->lock);
    LOGI("sfunload(%d) -> %d", (int) sfId, rc);
    return rc;
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeNoteOn(JNIEnv *env, jclass clazz, jlong handle,
                                                             jint chan, jint key, jint vel)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || chan < 0 || chan > 15) return;
    int k = key & 0x7F;
    int v = vel & 0x7F;
    pthread_mutex_lock(&h->lock);
    if (h->synth != NULL)
    {
        if (v > 0)
        {
            if (!h->muted[chan])
            {
                record_note_on(h, chan, k);
                if (h->is_drum[chan])
                {
                    handle_drum_note_on(h, chan, k, NULL, v);
                }
                else
                {
                    fluid_synth_noteon(h->synth, chan, k, v);
                }
            }
        }
        else
        {
            handle_note_off_event(h, chan, k, NULL);
        }
    }
    pthread_mutex_unlock(&h->lock);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeNoteOff(JNIEnv *env, jclass clazz, jlong handle,
                                                              jint chan, jint key)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || chan < 0 || chan > 15) return;
    int k = key & 0x7F;
    pthread_mutex_lock(&h->lock);
    if (h->synth != NULL)
    {
        handle_note_off_event(h, chan, k, NULL);
    }
    pthread_mutex_unlock(&h->lock);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeControlChange(JNIEnv *env, jclass clazz,
                                                                     jlong handle, jint chan,
                                                                     jint cc, jint value)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || chan < 0 || chan > 15) return;
    int c = cc & 0x7F;
    int v = value & 0x7F;
    pthread_mutex_lock(&h->lock);
    if (h->synth != NULL)
    {
        if (c == 0)
        {
            h->bank_msb[chan] = v;
            if (h->forced_prog[chan] >= 0 || h->forced_sfont[chan] > 0 || h->override_drum_map[chan] != NULL)
            {
                pthread_mutex_unlock(&h->lock);
                return;
            }
            if (!h->block_bank_select)
            {
                int sf = 0, prev_b = 0, p = 0;
                fluid_synth_get_program(h->synth, chan, &sf, &prev_b, &p);
                fluid_synth_cc(h->synth, chan, c, v);
                int new_b = 0;
                if (fluid_synth_get_program(h->synth, chan, &sf, &new_b, &p) == FLUID_OK)
                {
                    if (prev_b < 128 && new_b >= 128)
                    {
                        h->is_drum[chan] = 1;
                        h->drum_remapped[chan] = 0;
                        clear_single_channel_telemetry(h, chan);
                        fluid_synth_set_gen(h->synth, chan, GEN_ATTENUATION, 0.0f);
                        fluid_synth_set_gen(h->synth, chan, GEN_PAN, 0.0f);
                        fluid_synth_set_gen(h->synth, chan, GEN_COARSETUNE, 0.0f);
                    }
                    else if (prev_b >= 128 && new_b < 128)
                    {
                        h->is_drum[chan] = 0;
                        h->drum_remapped[chan] = 0;
                        clear_single_channel_telemetry(h, chan);
                        h->cur_mel_att[chan] = gus_amp_to_att_cb(100, h->ref_amp);
                        h->cur_mel_pan[chan] = 0.0f;
                        restore_melodic_channel_gens(h, chan);
                    }
                }
                pthread_mutex_unlock(&h->lock);
                return;
            }
        }
        else if (c == 32)
        {
            h->bank_lsb[chan] = v;
            if (h->forced_prog[chan] >= 0 || h->forced_sfont[chan] > 0 || h->override_drum_map[chan] != NULL)
            {
                pthread_mutex_unlock(&h->lock);
                return;
            }
        }
        else if (c == 7)
        {
            h->cur_volume[chan] = v;
            if (h->forced_vol[chan] >= 0)
            {
                pthread_mutex_unlock(&h->lock);
                return;
            }
        }
        if (c == 91 && (h->reverb_mode == 0 || is_global_reverb_mode(h)))
        {
            pthread_mutex_unlock(&h->lock);
            return;
        }
        if (c == 64)
        {
            fs_tel_cc64(&h->tel, chan, v);
        }
        else if (c == 120)
        {
            fs_tel_cc120(&h->tel, chan);
        }
        else if (c == 123)
        {
            fs_tel_cc123(&h->tel, chan);
        }
        fluid_synth_cc(h->synth, chan, c, v);
        if (c == 121)
        {
            fs_tel_cc121(&h->tel, chan);
            restore_melodic_channel_gens(h, chan);
            if (h->reverb_mode == 0)
            {
                fluid_synth_cc(h->synth, chan, 91, 0);
            }
            else if (is_global_reverb_mode(h))
            {
                fluid_synth_cc(h->synth, chan, 91, default_cc91_send(h));
            }
        }
    }
    pthread_mutex_unlock(&h->lock);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePitchBend(JNIEnv *env, jclass clazz,
                                                                 jlong handle, jint chan, jint value)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || chan < 0 || chan > 15) return;
    int v = value < 0 ? 0 : (value > 16383 ? 16383 : value);
    pthread_mutex_lock(&h->lock);
    if (h->synth != NULL) fluid_synth_pitch_bend(h->synth, chan, v);
    pthread_mutex_unlock(&h->lock);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeAllNotesOff(JNIEnv *env, jclass clazz,
                                                                   jlong handle, jint chan)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return;
    pthread_mutex_lock(&h->lock);
    if (h->synth != NULL)
    {
        if (chan < 0)
        {
            for (int c = 0; c < 16; c++)
            {
                fluid_synth_cc(h->synth, c, 64, 0);
                fluid_synth_cc(h->synth, c, 66, 0);
                fluid_synth_all_notes_off(h->synth, c);
            }
            fs_tel_reset_all(&h->tel);
        }
        else if (chan < 16)
        {
            fluid_synth_cc(h->synth, chan, 64, 0);
            fluid_synth_cc(h->synth, chan, 66, 0);
            fluid_synth_all_notes_off(h->synth, chan);
            h->tel.sustain_on[chan] = 0;
            clear_single_channel_telemetry(h, chan);
        }
    }
    pthread_mutex_unlock(&h->lock);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeSetChannelMute(JNIEnv *env, jclass clazz,
                                                                      jlong handle, jint chan, jint mute)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || chan < 0 || chan > 15) return;
    pthread_mutex_lock(&h->lock);
    h->muted[chan] = mute != 0 ? 1 : 0;
    if (h->muted[chan] && h->synth != NULL)
    {
        fluid_synth_all_sounds_off(h->synth, chan);
        clear_single_channel_telemetry(h, chan);
    }
    pthread_mutex_unlock(&h->lock);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeClearChannelMutes(JNIEnv *env, jclass clazz,
                                                                         jlong handle)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return;
    pthread_mutex_lock(&h->lock);
    memset(h->muted, 0, sizeof(h->muted));
    pthread_mutex_unlock(&h->lock);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeSetChannelVolumeOverride(JNIEnv *env, jclass clazz,
                                                                               jlong handle, jint chan,
                                                                               jint vol, jint locked)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || chan < 0 || chan > 15) return;
    int v = vol < 0 ? 0 : (vol > 127 ? 127 : vol);
    pthread_mutex_lock(&h->lock);
    if (locked)
    {
        h->forced_vol[chan] = v;
        if (h->synth != NULL) fluid_synth_cc(h->synth, chan, 7, v);
    }
    else
    {
        h->forced_vol[chan] = -1;
        if (h->synth != NULL) fluid_synth_cc(h->synth, chan, 7, h->cur_volume[chan]);
    }
    pthread_mutex_unlock(&h->lock);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeSetChannelProgramOverride(JNIEnv *env, jclass clazz,
                                                                                jlong handle, jint chan,
                                                                                jint prog, jint locked)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || chan < 0 || chan > 15) return;
    int p = prog < 0 ? 0 : (prog > 127 ? 127 : prog);
    pthread_mutex_lock(&h->lock);
    clear_channel_ext_override(h, chan);
    recompute_ref_amp(h);
    int target = locked ? p : (h->is_drum[chan] ? h->drum_program[chan] : h->cur_program[chan]);
    h->forced_prog[chan] = locked ? p : -1;
    if (h->synth != NULL)
    {
        if (!h->is_drum[chan])
        {
            if (!h->block_bank_select)
            {
                apply_melodic_program(h, chan, target, 0);
            }
            else
            {
                select_base_preset(h, chan, 0, target);
            }
        }
        else
        {
            h->drum_remapped[chan] = 0;
            select_base_preset(h, chan, 128, target);
        }
    }
    pthread_mutex_unlock(&h->lock);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeSetChannelSoundfontOverride(JNIEnv *env, jclass clazz,
                                                                                   jlong handle, jint chan,
                                                                                   jint sfontId, jint bank,
                                                                                   jint preset, jint amp, jint pan)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || chan < 0 || chan > 15 || sfontId <= 0) return;
    pthread_mutex_lock(&h->lock);
    int was_is_drum = h->is_drum[chan];
    int had_prev = h->has_prev_is_drum[chan];
    int saved_prev = h->prev_is_drum[chan];
    clear_channel_ext_override(h, chan);
    h->prev_is_drum[chan] = had_prev ? saved_prev : was_is_drum;
    h->has_prev_is_drum[chan] = 1;
    h->forced_sfont[chan] = (int) sfontId;
    h->forced_sf_bank[chan] = (int) bank;
    h->forced_sf_preset[chan] = (int) preset;
    h->forced_sf_amp[chan] = (int) amp;
    h->forced_sf_pan[chan] = (int) pan;
    int want_drum = (bank >= 128) ? 1 : 0;
    h->is_drum[chan] = want_drum;
    h->forced_prog[chan] = ((int) preset) & 0x7F;
    h->drum_remapped[chan] = 0;
    recompute_ref_amp(h);
    if (h->synth != NULL)
    {
        fluid_synth_all_notes_off(h->synth, chan);
        fluid_synth_all_sounds_off(h->synth, chan);
        fluid_synth_set_channel_type(h->synth, chan, want_drum ? CHANNEL_TYPE_DRUM : CHANNEL_TYPE_MELODIC);
        if (want_drum) fluid_synth_set_gen(h->synth, chan, GEN_COARSETUNE, 0.0f);
        clear_single_channel_telemetry(h, chan);
        apply_forced_channel_override(h, chan);
    }
    pthread_mutex_unlock(&h->lock);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeSetChannelDrumOverrideMap(JNIEnv *env, jclass clazz,
                                                                                 jlong handle, jint chan,
                                                                                 jintArray map)
{
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || chan < 0 || chan > 15 || map == NULL) return;
    jsize n = (*env)->GetArrayLength(env, map);
    if (n < GUS_ENTRY_STRIDE || n > 128 * GUS_ENTRY_STRIDE || n % GUS_ENTRY_STRIDE != 0) return;
    int *buf = (int *) malloc(sizeof(int) * (size_t) n);
    if (buf == NULL) return;
    (*env)->GetIntArrayRegion(env, map, 0, n, (jint *) buf);
    pthread_mutex_lock(&h->lock);
    int was_is_drum = h->is_drum[chan];
    int had_prev = h->has_prev_is_drum[chan];
    int saved_prev = h->prev_is_drum[chan];
    clear_channel_ext_override(h, chan);
    h->prev_is_drum[chan] = had_prev ? saved_prev : was_is_drum;
    h->has_prev_is_drum[chan] = 1;
    h->is_drum[chan] = 1;
    h->drum_remapped[chan] = 0;
    h->override_drum_map[chan] = buf;
    h->override_drum_count[chan] = n / GUS_ENTRY_STRIDE;
    h->forced_prog[chan] = h->drum_program[chan] & 0x7F;
    recompute_ref_amp(h);
    if (h->synth != NULL)
    {
        fluid_synth_all_notes_off(h->synth, chan);
        fluid_synth_all_sounds_off(h->synth, chan);
        fluid_synth_set_channel_type(h->synth, chan, CHANNEL_TYPE_DRUM);
        fluid_synth_set_gen(h->synth, chan, GEN_COARSETUNE, 0.0f);
    }
    clear_single_channel_telemetry(h, chan);
    pthread_mutex_unlock(&h->lock);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeGetChannelState(JNIEnv *env, jclass clazz,
                                                                       jlong handle, jintArray progs,
                                                                       jintArray banks, jintArray vols,
                                                                       jintArray drums)
{
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return;
    jint p[16], b[16], v[16], d[16];
    pthread_mutex_lock(&h->lock);
    for (int c = 0; c < 16; c++)
    {
        p[c] = h->forced_prog[c] >= 0 ? h->forced_prog[c] : (h->is_drum[c] ? h->drum_program[c] : h->cur_program[c]);
        b[c] = h->forced_sfont[c] > 0 ? h->forced_sf_bank[c] : (h->is_drum[c] ? p[c] : resolve_melodic_bank(h, c));
        v[c] = h->forced_vol[c] >= 0 ? h->forced_vol[c] : h->cur_volume[c];
        d[c] = h->is_drum[c] ? 1 : 0;
    }
    pthread_mutex_unlock(&h->lock);
    if (progs != NULL && (*env)->GetArrayLength(env, progs) >= 16)
        (*env)->SetIntArrayRegion(env, progs, 0, 16, p);
    if (banks != NULL && (*env)->GetArrayLength(env, banks) >= 16)
        (*env)->SetIntArrayRegion(env, banks, 0, 16, b);
    if (vols != NULL && (*env)->GetArrayLength(env, vols) >= 16)
        (*env)->SetIntArrayRegion(env, vols, 0, 16, v);
    if (drums != NULL && (*env)->GetArrayLength(env, drums) >= 16)
        (*env)->SetIntArrayRegion(env, drums, 0, 16, d);
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeRenderFloat(JNIEnv *env, jclass clazz, jlong handle,
                                                                   jfloatArray out, jint frames)
{
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || out == NULL) return -1;
    if (frames <= 0) return 0;
    if (frames > INT_MAX / 2) return -1;
    jsize outLen = (*env)->GetArrayLength(env, out);
    if (outLen < frames * 2) return -1;

    pthread_mutex_lock(&h->lock);
    if (h->synth == NULL || !ensure_render_buffers(h, frames))
    {
        pthread_mutex_unlock(&h->lock);
        return -1;
    }
    int rc = fluid_synth_write_float(h->synth, frames, h->fleft, 0, 1, h->fright, 0, 1);
    if (rc != FLUID_OK)
    {
        pthread_mutex_unlock(&h->lock);
        return -1;
    }
    sd_limit(&h->limiter, h->fleft, h->fright, 1, frames, h->sample_rate, 0.891f);
    for (int i = 0; i < frames; i++)
    {
        float l = h->fleft[i];
        float r = h->fright[i];
        if (h->fade_in_rem > 0)
        {
            float g = (float) (h->fade_in_total - h->fade_in_rem + 1) / (float) (h->fade_in_total > 0 ? h->fade_in_total : 1);
            l *= g;
            r *= g;
            h->fade_in_rem--;
        }
        h->fblock[i * 2]     = l;
        h->fblock[i * 2 + 1] = r;
    }
    (*env)->SetFloatArrayRegion(env, out, 0, frames * 2, (const jfloat *) h->fblock);
    pthread_mutex_unlock(&h->lock);
    return frames;
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeGetActiveVoiceCount(JNIEnv *env, jclass clazz,
                                                                           jlong handle)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return 0;
    pthread_mutex_lock(&h->lock);
    int v = (h->synth != NULL) ? fluid_synth_get_active_voice_count(h->synth) : 0;
    pthread_mutex_unlock(&h->lock);
    return v;
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeGetChannelActivity(JNIEnv *env, jclass clazz,
                                                                          jlong handle, jintArray out)
{
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || out == NULL) return;
    jsize len = (*env)->GetArrayLength(env, out);
    if (len <= 0) return;
    int n = len < 16 ? (int) len : 16;
    jint tmp[32];
    memset(tmp, 0, sizeof(tmp));
    pthread_mutex_lock(&h->lock);
    for (int c = 0; c < n; c++) tmp[c] = h->tel.chan_voices[c];
    pthread_mutex_unlock(&h->lock);
    int copy = len < 32 ? (int) len : 32;
    (*env)->SetIntArrayRegion(env, out, 0, copy, tmp);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeGetActiveNotes(JNIEnv *env, jclass clazz,
                                                                      jlong handle, jintArray out)
{
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || out == NULL) return;
    jsize len = (*env)->GetArrayLength(env, out);
    if (len < 16 * 4) return;
    jint tmp[32 * 4];
    memset(tmp, 0, sizeof(tmp));
    pthread_mutex_lock(&h->lock);
    for (int c = 0; c < 16; c++)
    {
        for (int w = 0; w < 4; w++)
        {
            tmp[c * 4 + w] = (jint) h->tel.active_notes[c][w];
        }
    }
    pthread_mutex_unlock(&h->lock);
    int copy = len < 32 * 4 ? (int) len : 32 * 4;
    (*env)->SetIntArrayRegion(env, out, 0, copy, tmp);
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerOpen(JNIEnv *env, jclass clazz,
                                                                  jlong handle, jstring jpath, jint loop)
{
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return -1;
    char *raw = dup_utf(env, jpath);
    if (raw == NULL) return -1;
    char *path = resolve_fd_ref(raw);
    free(raw);
    if (path == NULL) return -1;

    pthread_mutex_lock(&h->lock);
    if (h->synth == NULL)
    {
        pthread_mutex_unlock(&h->lock);
        free(path);
        return -1;
    }
    if (h->player != NULL)
    {
        delete_fluid_player(h->player);
        h->player = NULL;
    }
    /* Full clean reset between songs so sustain, pitch bend, transpose,
     * bank selects, and mixer overrides never leak from the prior song. */
    fluid_synth_system_reset(h->synth);
    fluid_synth_set_interp_method(h->synth, -1, h->interp_method);
    for (int c = 0; c < 16; c++)
    {
        h->prev_is_drum[c] = (c == 9) ? 1 : 0;
        h->has_prev_is_drum[c] = 0;
    }
    reset_gus_channel_state(h);
    reset_reverb_chorus_params(h);
    h->limiter = (PeakLimiter){0};
    h->transpose_semitones = 0;
    memset(h->muted, 0, sizeof(h->muted));
    clear_channel_telemetry(h);
    for (int c = 0; c < 16; c++)
    {
        clear_channel_ext_override(h, c);
        h->forced_prog[c] = -1;
        h->forced_vol[c] = -1;
        fluid_synth_set_gen(h->synth, c, GEN_COARSETUNE, 0.0f);
        if (!h->is_drum[c])
        {
            if (!h->block_bank_select) apply_melodic_program(h, c, 0, 0);
            else select_base_preset(h, c, 0, 0);
        }
        else
        {
            select_base_preset(h, c, 128, 0);
        }
    }
    recompute_ref_amp(h);

    h->player = new_fluid_player(h->synth);
    int ok = -1;
    if (h->player != NULL)
    {
        fluid_player_set_playback_callback(h->player, gus_midi_cb, h);
        ok = fluid_player_add(h->player, path);
        if (ok == FLUID_OK)
        {
            fluid_player_set_loop(h->player, loop);
            build_midi_tempo_map(h, path);
            if (h->settings != NULL)
            {
                const char *bs = "gs";
                if (h->block_bank_select) bs = "gm";
                else if (h->midi_mode == 1) bs = "xg";
                else if (h->midi_mode == 2) bs = "mma";
                fluid_settings_setstr(h->settings, "synth.midi-bank-select", bs);
            }
            apply_effective_gain(h);
            apply_volume_curves(h);
            apply_default_reverb_cc91(h);
            apply_reverb_preset(h);
            apply_chorus_preset(h);
            arm_fade_in(h);
        }
    }
    LOGI("player open(%s) -> %d", path, ok);
    if (ok != FLUID_OK)
    {
        if (h->player != NULL) delete_fluid_player(h->player);
        h->player = NULL;
        free_tempo_map(h);
        apply_reverb_preset(h);
        apply_chorus_preset(h);
    }
    pthread_mutex_unlock(&h->lock);
    free(path);
    return ok == FLUID_OK ? 0 : -1;
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerStart(JNIEnv *env, jclass clazz, jlong handle)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return -1;
    pthread_mutex_lock(&h->lock);
    int r = (h->player != NULL) ? fluid_player_play(h->player) : -1;
    pthread_mutex_unlock(&h->lock);
    return r;
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerStatus(JNIEnv *env, jclass clazz, jlong handle)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return -1;
    pthread_mutex_lock(&h->lock);
    int r = (h->player != NULL) ? fluid_player_get_status(h->player) : -1;
    pthread_mutex_unlock(&h->lock);
    return r;
}

static void silence_all_channels(fs_handle_t *h)
{
    if (h->synth == NULL) return;
    for (int c = 0; c < 16; c++)
    {
        fluid_synth_cc(h->synth, c, 64, 0);
        fluid_synth_cc(h->synth, c, 66, 0);
        fluid_synth_all_notes_off(h->synth, c);
        fluid_synth_all_sounds_off(h->synth, c);
    }
    fs_tel_reset_all(&h->tel);
}

static void reset_channels_for_seek(fs_handle_t *h)
{
    if (h->synth == NULL) return;
    fluid_synth_system_reset(h->synth);
    fluid_synth_set_interp_method(h->synth, -1, h->interp_method);
    reset_reverb_chorus_params(h);
    h->limiter = (PeakLimiter){0};
    for (int c = 0; c < 16; c++)
    {
        h->bank_msb[c] = 0;
        h->bank_lsb[c] = 0;
        h->cur_volume[c] = 100;
        h->cur_program[c] = 0;
        h->is_drum[c] = effective_reset_is_drum(h, c);
        if (h->synth != NULL)
        {
            fluid_synth_set_channel_type(h->synth, c, h->is_drum[c] ? CHANNEL_TYPE_DRUM : CHANNEL_TYPE_MELODIC);
        }
        h->drum_program[c] = 0;
        h->drum_remapped[c] = 0;
        if (!apply_forced_channel_override(h, c))
        {
            int targetProg = h->forced_prog[c] >= 0 ? h->forced_prog[c] : 0;
            if (!h->is_drum[c])
            {
                if (!h->block_bank_select) apply_melodic_program(h, c, targetProg, 0);
                else select_base_preset(h, c, 0, targetProg);
            }
            else
            {
                h->drum_program[c] = targetProg;
                select_base_preset(h, c, 128, targetProg);
            }
        }
        if (!h->is_drum[c] && h->transpose_semitones != 0)
        {
            fluid_synth_set_gen(h->synth, c, GEN_COARSETUNE, (float) h->transpose_semitones);
        }
        if (h->forced_vol[c] >= 0)
        {
            fluid_synth_cc(h->synth, c, 7, h->forced_vol[c]);
        }
    }
    apply_effective_gain(h);
    apply_default_reverb_cc91(h);
    apply_reverb_preset(h);
    apply_chorus_preset(h);
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerSeek(JNIEnv *env, jclass clazz, jlong handle,
                                                                  jint ticks)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return -1;
    if (ticks < 0) ticks = 0;
    pthread_mutex_lock(&h->lock);
    int cur_tick = (h->player != NULL) ? fluid_player_get_current_tick(h->player) : 0;
    int prev_status = (h->player != NULL) ? fluid_player_get_status(h->player) : FLUID_PLAYER_DONE;
    int backward = (ticks <= cur_tick);
    silence_all_channels(h);
    if (backward)
    {
        reset_channels_for_seek(h);
    }
    int r = (h->player != NULL) ? fluid_player_seek(h->player, ticks) : FLUID_FAILED;
    if (r != FLUID_OK && h->player != NULL && h->synth != NULL && ticks >= 0)
    {
        /* A previous seek_ticks may still be pending while renderLoop is paused:
         * advance 64 frames (~1.4ms, discarded) so fluid_player_callback consumes
         * the stale seek_ticks, then re-silence and apply the new seek target. */
        if (ensure_render_buffers(h, 64))
        {
            if (fluid_synth_write_float(h->synth, 64, h->fleft, 0, 1, h->fright, 0, 1) == FLUID_OK)
            {
                cur_tick = fluid_player_get_current_tick(h->player);
                backward = (ticks <= cur_tick);
                silence_all_channels(h);
                if (backward)
                {
                    reset_channels_for_seek(h);
                }
                r = fluid_player_seek(h->player, ticks);
            }
        }
    }
    if (r == FLUID_OK && h->player != NULL && prev_status == FLUID_PLAYER_DONE)
    {
        fluid_player_play(h->player);
    }
    if (r == FLUID_OK) h->limiter = (PeakLimiter){0};
    arm_fade_in(h);
    pthread_mutex_unlock(&h->lock);
    return r == FLUID_OK ? 0 : -1;
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerTotalTicks(JNIEnv *env, jclass clazz,
                                                                       jlong handle)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return 0;
    pthread_mutex_lock(&h->lock);
    int r = (h->player != NULL) ? fluid_player_get_total_ticks(h->player) : 0;
    pthread_mutex_unlock(&h->lock);
    return r;
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerCurrentTick(JNIEnv *env, jclass clazz,
                                                                         jlong handle)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return 0;
    pthread_mutex_lock(&h->lock);
    int r = (h->player != NULL) ? fluid_player_get_current_tick(h->player) : 0;
    pthread_mutex_unlock(&h->lock);
    return r;
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerBpm(JNIEnv *env, jclass clazz, jlong handle)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return 0;
    pthread_mutex_lock(&h->lock);
    int r = (h->player != NULL) ? fluid_player_get_bpm(h->player) : 0;
    pthread_mutex_unlock(&h->lock);
    return r;
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerDivision(JNIEnv *env, jclass clazz,
                                                                      jlong handle)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return 0;
    pthread_mutex_lock(&h->lock);
    int r = (h->player != NULL) ? fluid_player_get_division(h->player) : 0;
    pthread_mutex_unlock(&h->lock);
    return r;
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerStop(JNIEnv *env, jclass clazz, jlong handle)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return;
    pthread_mutex_lock(&h->lock);
    if (h->player != NULL) fluid_player_stop(h->player);
    clear_channel_telemetry(h);
    pthread_mutex_unlock(&h->lock);
}

/* Proportional tempo scaling preserving all in-song MIDI Set Tempo events. */
JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerSetTempoFactor(JNIEnv *env, jclass clazz,
                                                                           jlong handle, jdouble factor)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return;
    if (!isfinite(factor)) factor = 1.0;
    if (factor < 0.1) factor = 0.1;
    if (factor > 10.0) factor = 10.0;
    pthread_mutex_lock(&h->lock);
    if (h->player != NULL)
        fluid_player_set_tempo(h->player, FLUID_PLAYER_TEMPO_INTERNAL, (double) factor);
    pthread_mutex_unlock(&h->lock);
}

/* Coarse tuning on melodic channels only (never pitch-shift drum channels). */
JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeSynthSetTranspose(JNIEnv *env, jclass clazz,
                                                                        jlong handle, jint semitones)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return;
    if (semitones < -24) semitones = -24;
    if (semitones > 24) semitones = 24;
    pthread_mutex_lock(&h->lock);
    h->transpose_semitones = semitones;
    if (h->synth != NULL)
    {
        for (int c = 0; c < 16; c++)
        {
            if (h->is_drum[c]) continue;
            fluid_synth_set_gen(h->synth, c, GEN_COARSETUNE, (float) semitones);
        }
    }
    pthread_mutex_unlock(&h->lock);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeProgramChange(JNIEnv *env, jclass clazz,
                                                                    jlong handle, jint chan, jint program)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || chan < 0 || chan > 15) return;
    int prog = program & 0x7F;
    pthread_mutex_lock(&h->lock);
    if (h->is_drum[chan]) h->drum_program[chan] = prog;
    h->cur_program[chan] = prog;
    if (h->synth != NULL
            && h->forced_prog[chan] < 0
            && h->forced_sfont[chan] <= 0
            && h->override_drum_map[chan] == NULL)
    {
        if (!h->block_bank_select && !h->is_drum[chan])
        {
            apply_melodic_program(h, chan, prog, 0);
        }
        else
        {
            if (h->is_drum[chan])
            {
                h->drum_remapped[chan] = 0;
                select_base_preset(h, chan, 128, prog);
            }
            else
            {
                select_base_preset(h, chan, 0, prog);
            }
        }
    }
    pthread_mutex_unlock(&h->lock);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerClose(JNIEnv *env, jclass clazz, jlong handle)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return;
    pthread_mutex_lock(&h->lock);
    if (h->player != NULL)
    {
        delete_fluid_player(h->player);
        h->player = NULL;
    }
    free_tempo_map(h);
    clear_channel_telemetry(h);
    pthread_mutex_unlock(&h->lock);
}

JNIEXPORT jlong JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerTickToMs(JNIEnv *env, jclass clazz,
                                                                        jlong handle, jint ticks)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || ticks <= 0) return 0;
    pthread_mutex_lock(&h->lock);
    double ms = 0.0;
    if (h->tempo_map != NULL && h->tempo_map_count > 0 && h->smf_division > 0)
    {
        int lo = 0, hi = h->tempo_map_count - 1;
        while (lo < hi)
        {
            int mid = lo + (hi - lo + 1) / 2;
            if (h->tempo_map[mid].tick <= ticks) lo = mid;
            else hi = mid - 1;
        }
        const tempo_point_t *pt = &h->tempo_map[lo];
        ms = pt->cum_ms + ((double) (ticks - pt->tick) * (double) pt->tempo_us)
                          / (1000.0 * (double) h->smf_division);
    }
    else if (h->player != NULL)
    {
        int b = fluid_player_get_bpm(h->player);
        int d = fluid_player_get_division(h->player);
        if (b <= 0) b = 120;
        if (d <= 0) d = 480;
        ms = (double) ticks * 60000.0 / ((double) b * (double) d);
    }
    pthread_mutex_unlock(&h->lock);
    return ms > 0.0 ? (jlong) llround(ms) : 0;
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerMsToTick(JNIEnv *env, jclass clazz,
                                                                        jlong handle, jlong ms)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || ms <= 0) return 0;
    pthread_mutex_lock(&h->lock);
    jint outTick = 0;
    if (h->tempo_map != NULL && h->tempo_map_count > 0 && h->smf_division > 0)
    {
        int lo = 0, hi = h->tempo_map_count - 1;
        while (lo < hi)
        {
            int mid = lo + (hi - lo + 1) / 2;
            if (h->tempo_map[mid].cum_ms <= (double) ms) lo = mid;
            else hi = mid - 1;
        }
        const tempo_point_t *pt = &h->tempo_map[lo];
        double remMs = (double) ms - pt->cum_ms;
        double tempoUs = pt->tempo_us > 0 ? (double) pt->tempo_us : 500000.0;
        double dt = remMs * 1000.0 * (double) h->smf_division / tempoUs;
        double t = (double) pt->tick + dt;
        if (t > (double) INT_MAX) outTick = INT_MAX;
        else if (t > 0.0) outTick = (jint) llround(t);
    }
    else if (h->player != NULL)
    {
        int b = fluid_player_get_bpm(h->player);
        int d = fluid_player_get_division(h->player);
        if (b <= 0) b = 120;
        if (d <= 0) d = 480;
        double t = (double) ms * (double) b * (double) d / 60000.0;
        if (t > (double) INT_MAX) outTick = INT_MAX;
        else if (t > 0.0) outTick = (jint) llround(t);
    }
    pthread_mutex_unlock(&h->lock);
    return outTick;
}
