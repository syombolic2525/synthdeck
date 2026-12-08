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
    int16_t *block;      /* interleaved stereo scratch buffer */
    int block_frames;

    int block_bank_select;
    int base_gain_permille;
    int ref_amp;         /* max GUS amp ceiling (100..450) */
    int transpose_semitones;
    int *gus_mel;        /* {toneBank, program, sfBank, sfPreset, sfontId, amp, pan, sfKey} */
    int gus_mel_count;
    int *gus_drum;       /* {drumset, note, sfBank, sfPreset, sfontId, amp, pan, sfKey} */
    int gus_drum_count;

    int bank_msb[16];
    int bank_lsb[16];
    int is_drum[16];
    int drum_program[16];
    int drum_remapped[16];
    int cur_program[16];
    int cur_volume[16];

    /* Base soundfont IDs (loaded during init) so override SF2s never hijack other channels */
    int base_sf_ids[64];
    int base_sf_count;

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
    uint32_t active_notes[16][4];
    uint8_t note_counts[16][128];
    int8_t drum_active_key[16][128]; /* remapped target key while held, or -1 */
    int chan_voices[16];

    /* Scratch buffers for per-note drum voice isolation */
    fluid_voice_t *voice_scratch[MAX_VOICE_SNAPSHOT];
    unsigned int prev_voice_ids[MAX_VOICE_SNAPSHOT];

    /* Exact MIDI tempo map for duration / seek / progress across tempo changes */
    tempo_point_t *tempo_map;
    int tempo_map_count;
    int smf_division;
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
    int ref = h->ref_amp > 100 ? h->ref_amp : 100;
    double gain = ((double) h->base_gain_permille / 1000.0) * ((double) ref / 100.0);
    if (gain > 4.5) gain = 4.5;
    fluid_synth_set_gain(h->synth, (float) gain);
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

static int apply_melodic_program(fs_handle_t *h, int chan, int program, int fallback_passthrough)
{
    int sf_id = -1, sf_bank = 0, sf_preset = 0, amp = 100, pan = -1;
    if (gus_mel_lookup(h, h->bank_msb[chan], program, &sf_id, &sf_bank, &sf_preset, &amp, &pan))
    {
        select_sfont_preset(h->synth, chan, sf_id, sf_bank, sf_preset);
        fluid_synth_set_gen(h->synth, chan, GEN_ATTENUATION, gus_amp_to_att_cb(amp, h->ref_amp));
        fluid_synth_set_gen(h->synth, chan, GEN_PAN, pan >= 0 ? gus_pan_to_gen(pan) : 0.0f);
        return 1;
    }
    fluid_synth_set_gen(h->synth, chan, GEN_ATTENUATION, gus_amp_to_att_cb(100, h->ref_amp));
    fluid_synth_set_gen(h->synth, chan, GEN_PAN, 0.0f);
    int wantBank = h->block_bank_select ? 0 : h->bank_msb[chan];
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

static void reset_gus_channel_state(fs_handle_t *h)
{
    memset(h->bank_msb, 0, sizeof(h->bank_msb));
    memset(h->bank_lsb, 0, sizeof(h->bank_lsb));
    memset(h->drum_program, 0, sizeof(h->drum_program));
    memset(h->drum_remapped, 0, sizeof(h->drum_remapped));
    memset(h->cur_program, 0, sizeof(h->cur_program));
    for (int c = 0; c < 16; c++)
    {
        h->is_drum[c] = (c == 9) ? 1 : 0;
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
        int prev_key = h->drum_active_key[chan][key];
        if (prev_key >= 0 && prev_key != target_key)
        {
            fluid_synth_noteoff(h->synth, chan, prev_key);
        }
        h->drum_active_key[chan][key] = (target_key != key) ? (int8_t) target_key : -1;
    }

    int need_voice_patch = ((!h->block_bank_select && h->ref_amp > 100) || (found && (amp != 100 || pan >= 0)));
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
        float att = gus_amp_to_att_cb(found ? amp : 100, h->ref_amp);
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
                    fluid_voice_gen_set(v, GEN_PAN, gen_pan);
                    fluid_voice_update_param(v, GEN_PAN);
                }
            }
        }
    }
    return rc;
}

static void clear_single_channel_telemetry(fs_handle_t *h, int chan)
{
    if (chan < 0 || chan > 15) return;
    memset(h->active_notes[chan], 0, sizeof(h->active_notes[chan]));
    memset(h->note_counts[chan], 0, sizeof(h->note_counts[chan]));
    memset(h->drum_active_key[chan], -1, sizeof(h->drum_active_key[chan]));
    h->chan_voices[chan] = 0;
}

static void clear_channel_telemetry(fs_handle_t *h)
{
    for (int c = 0; c < 16; c++)
    {
        clear_single_channel_telemetry(h, c);
    }
}

static void record_note_on(fs_handle_t *h, int chan, int key)
{
    if (chan < 0 || chan > 15 || key < 0 || key > 127) return;
    if (h->note_counts[chan][key] < 255) h->note_counts[chan][key]++;
    uint32_t mask = 1u << (key & 31);
    if ((h->active_notes[chan][key >> 5] & mask) == 0)
    {
        h->active_notes[chan][key >> 5] |= mask;
        h->chan_voices[chan]++;
    }
}

static void record_note_off(fs_handle_t *h, int chan, int key)
{
    if (chan < 0 || chan > 15 || key < 0 || key > 127) return;
    if (h->note_counts[chan][key] > 1)
    {
        h->note_counts[chan][key]--;
        return;
    }
    h->note_counts[chan][key] = 0;
    uint32_t mask = 1u << (key & 31);
    if ((h->active_notes[chan][key >> 5] & mask) != 0)
    {
        h->active_notes[chan][key >> 5] &= ~mask;
        if (h->chan_voices[chan] > 0) h->chan_voices[chan]--;
    }
}

static int handle_note_off_event(fs_handle_t *h, int chan, int key, fluid_midi_event_t *evt)
{
    int off_key = key;
    if (chan >= 0 && chan <= 15 && key >= 0 && key <= 127)
    {
        int mapped = h->drum_active_key[chan][key];
        if (mapped >= 0 && mapped <= 127)
        {
            off_key = mapped;
        }
        record_note_off(h, chan, key);
        if (h->note_counts[chan][key] == 0)
        {
            h->drum_active_key[chan][key] = -1;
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
    return 0;
}

static void free_tempo_map(fs_handle_t *h)
{
    free(h->tempo_map);
    h->tempo_map = NULL;
    h->tempo_map_count = 0;
    h->smf_division = 480;
}

static void build_midi_tempo_map(fs_handle_t *h, const char *path)
{
    free_tempo_map(h);
    if (path == NULL) return;
    FILE *f = NULL;
    if (strncmp(path, "fd://", 5) == 0)
    {
        long src = strtol(path + 5, NULL, 10);
        if (src >= 0 && src < 65536)
        {
            int d = dup((int) src);
            if (d >= 0)
            {
                lseek(d, 0, SEEK_SET);
                f = fdopen(d, "rb");
                if (f == NULL) close(d);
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
        fclose(f);
        return;
    }
    uint8_t *hdr = probe + mthdOff;
    uint32_t hdrLen = read_be32(hdr + 4);
    if (hdrLen < 6)
    {
        fclose(f);
        return;
    }
    if (hdrLen > 6 && fseek(f, (long) (hdrLen - 6), SEEK_CUR) != 0)
    {
        fclose(f);
        return;
    }
    int ntracks = read_be16(hdr + 10);
    int divRaw = read_be16(hdr + 12);
    if (divRaw <= 0 || (divRaw & 0x8000) != 0)
    {
        fclose(f);
        return;
    }
    h->smf_division = divRaw;

    int cap = 16;
    int count = 1;
    tempo_point_t *pts = (tempo_point_t *) malloc((size_t) cap * sizeof(tempo_point_t));
    if (pts == NULL)
    {
        fclose(f);
        return;
    }
    pts[0].tick = 0;
    pts[0].tempo_us = 500000u; /* 120 BPM default */
    pts[0].cum_ms = 0.0;

    for (int t = 0; t < ntracks && t < 512; t++)
    {
        uint8_t chdr[8];
        if (fread(chdr, 1, 8, f) != 8) break;
        uint32_t clen = read_be32(chdr + 4);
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
        int curTick = 0;
        uint8_t runStatus = 0;
        while (pos < clen)
        {
            uint32_t delta = 0;
            if (!read_vlq(trk, clen, &pos, &delta)) break;
            curTick += (int) delta;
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
                if (!read_vlq(trk, clen, &pos, &mlen) || pos + mlen > clen) break;
                if (meta == 0x51u && mlen == 3)
                {
                    uint32_t tus = ((uint32_t) trk[pos] << 16)
                                   | ((uint32_t) trk[pos + 1] << 8)
                                   | (uint32_t) trk[pos + 2];
                    if (tus > 0)
                    {
                        if (count >= cap)
                        {
                            int ncap = cap * 2;
                            tempo_point_t *npts = (tempo_point_t *) realloc(pts, (size_t) ncap * sizeof(tempo_point_t));
                            if (npts != NULL)
                            {
                                pts = npts;
                                cap = ncap;
                            }
                        }
                        if (count < cap)
                        {
                            pts[count].tick = curTick;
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
                if (!read_vlq(trk, clen, &pos, &slen) || pos + slen > clen) break;
                pos += slen;
            }
            else
            {
                uint8_t hi = st & 0xF0u;
                size_t dbytes = (hi == 0xC0u || hi == 0xD0u) ? 1 : 2;
                if (pos + dbytes > clen) break;
                pos += dbytes;
            }
        }
        free(trk);
    }
    fclose(f);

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
}

static int gus_midi_cb(void *data, fluid_midi_event_t *evt)
{
    fs_handle_t *h = (fs_handle_t *) data;
    if (h == NULL || h->synth == NULL) return FLUID_FAILED;
    int type = fluid_midi_event_get_type(evt);

    if (type == MIDI_EV_SYSTEM_RESET)
    {
        int rc = fluid_synth_handle_midi_event(h->synth, evt);
        reset_gus_channel_state(h);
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
        return rc;
    }

    if (type == MIDI_EV_SYSEX)
    {
        int prev_sf[16], prev_bank[16], prev_prog[16];
        float prev_att[16];
        for (int c = 0; c < 16; c++)
        {
            prev_sf[c] = 0;
            prev_bank[c] = 0;
            prev_prog[c] = 0;
            fluid_synth_get_program(h->synth, c, &prev_sf[c], &prev_bank[c], &prev_prog[c]);
            prev_att[c] = fluid_synth_get_gen(h->synth, c, GEN_ATTENUATION);
        }
        int rc = fluid_synth_handle_midi_event(h->synth, evt);
        for (int c = 0; c < 16; c++)
        {
            int sf = 0, b = 0, p = 0;
            if (fluid_synth_get_program(h->synth, c, &sf, &b, &p) != FLUID_OK) continue;
            if (b >= 128)
            {
                if (!h->is_drum[c] || prev_bank[c] < 128 || sf != prev_sf[c] || p != prev_prog[c])
                {
                    h->is_drum[c] = 1;
                    h->drum_program[c] = p & 0x7F;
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
                                     || (cur_att != prev_att[c]);
                if (switched_from_drum || reset_occurred)
                {
                    h->is_drum[c] = 0;
                    h->drum_remapped[c] = 0;
                    if (switched_from_drum || p != prev_prog[c])
                    {
                        h->cur_program[c] = p & 0x7F;
                    }
                    if (reset_occurred && !switched_from_drum && b == 0 && p == 0)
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
                if (fluid_synth_get_program(h->synth, chan, &sf, &new_b, &p) == FLUID_OK
                        && prev_b < 128 && new_b >= 128)
                {
                    h->is_drum[chan] = 1;
                    h->drum_remapped[chan] = 0;
                    fluid_synth_set_gen(h->synth, chan, GEN_ATTENUATION, 0.0f);
                    fluid_synth_set_gen(h->synth, chan, GEN_PAN, 0.0f);
                    fluid_synth_set_gen(h->synth, chan, GEN_COARSETUNE, 0.0f);
                }
                return rc;
            }
        }
        else if (cc == 32)
        {
            h->bank_lsb[chan] = value;
            if (!h->block_bank_select) return FLUID_OK;
        }
        else if (cc == 7)
        {
            h->cur_volume[chan] = value;
            if (h->forced_vol[chan] >= 0) return FLUID_OK;
        }
        else if (cc == 120 || cc == 123)
        {
            clear_single_channel_telemetry(h, chan);
        }
        return fluid_synth_handle_midi_event(h->synth, evt);
    }

    if (type == MIDI_EV_PROGRAM_CHANGE)
    {
        int program = fluid_midi_event_get_program(evt) & 0x7F;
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

/* Soft-knee audiophile ceiling above 0.85 (-1.4 dBFS) so dense orchestral/GM
 * passages stay crystal clear and never hard-clip to flat-top square waves. */
static inline int16_t soft_limit_to_s16(float x)
{
    if (!isfinite(x)) return 0;
    const float knee = 0.85f;
    float ax = fabsf(x);
    if (ax > knee)
    {
        float excess = (ax - knee) / (1.0f - knee);
        float shaped = knee + (1.0f - knee) * tanhf(excess);
        x = (x < 0.0f) ? -shaped : shaped;
    }
    if (x > 1.0f) x = 1.0f;
    else if (x < -1.0f) x = -1.0f;
    int v = (int) lrintf(x * 32767.0f);
    if (v > 32767) v = 32767;
    else if (v < -32768) v = -32768;
    return (int16_t) v;
}

static int ensure_render_buffers(fs_handle_t *h, int frames)
{
    if (frames <= h->block_frames && h->fleft != NULL && h->fright != NULL && h->block != NULL)
        return 1;
    float *nl = (float *) realloc(h->fleft, (size_t) frames * sizeof(float));
    if (nl == NULL) return 0;
    h->fleft = nl;
    float *nr = (float *) realloc(h->fright, (size_t) frames * sizeof(float));
    if (nr == NULL) return 0;
    h->fright = nr;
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
    if (gainPermille < 0) gainPermille = 0;
    if (gainPermille > 2000) gainPermille = 2000;
    h->base_gain_permille = gainPermille;
    h->ref_amp = 100;
    fluid_settings_setnum(h->settings, "synth.sample-rate", (double) rate);
    fluid_settings_setnum(h->settings, "synth.gain", gainPermille / 1000.0);
    fluid_settings_setint(h->settings, "synth.polyphony", 256);
    fluid_settings_setint(h->settings, "synth.threadsafe-api", 0);
    fluid_settings_setint(h->settings, "synth.reverb.active", 1);
    fluid_settings_setint(h->settings, "synth.chorus.active", 0);
    h->block_bank_select = blockBankSelect != 0;
    fluid_settings_setstr(h->settings, "synth.midi-bank-select",
                          h->block_bank_select ? "gm" : "gs");
    fluid_settings_setstr(h->settings, "audio.file.name", "");
    h->synth = new_fluid_synth(h->settings);
    if (h->synth == NULL) goto fail;
    LOGI("synth created: rate=%d gain=%.3f fluid=%s", (int) rate, gainPermille / 1000.0, fluid_version_str());
    return (jlong) (intptr_t) h;

fail:
    if (h->settings != NULL) delete_fluid_settings(h->settings);
    free(h->fleft);
    free(h->fright);
    free(h->block);
    pthread_mutex_destroy(&h->lock);
    free(h);
    return 0;
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeConfigureDsp(JNIEnv *env, jclass clazz,
                                                                    jlong handle,
                                                                    jint polyphony,
                                                                    jint reverbActive,
                                                                    jint reverbLevelPermille,
                                                                    jint chorusActive,
                                                                    jint chorusLevelPermille)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return;
    pthread_mutex_lock(&h->lock);
    if (h->synth != NULL)
    {
        if (polyphony > 0)
        {
            int p = polyphony < 16 ? 16 : (polyphony > 1024 ? 1024 : polyphony);
            fluid_synth_set_polyphony(h->synth, p);
        }
        fluid_synth_reverb_on(h->synth, -1, reverbActive ? 1 : 0);
        if (reverbActive)
        {
            double level = reverbLevelPermille / 1000.0;
            if (level < 0.0) level = 0.0;
            if (level > 1.0) level = 1.0;
            fluid_synth_set_reverb_group_level(h->synth, -1, level);
        }
        fluid_synth_chorus_on(h->synth, -1, chorusActive ? 1 : 0);
        if (chorusActive)
        {
            double level = chorusLevelPermille / 1000.0;
            if (level < 0.0) level = 0.0;
            if (level > 5.0) level = 5.0;
            fluid_synth_set_chorus_group_level(h->synth, -1, level);
        }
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
    free(h->gus_mel);
    free(h->gus_drum);
    free_tempo_map(h);
    free(h->fleft);
    free(h->fright);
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
    pthread_mutex_lock(&h->lock);
    free(h->gus_mel);
    h->gus_mel = NULL;
    h->gus_mel_count = 0;
    free(h->gus_drum);
    h->gus_drum = NULL;
    h->gus_drum_count = 0;
    int max_amp = 100;
    if (melodic != NULL)
    {
        jsize n = (*env)->GetArrayLength(env, melodic);
        if (n >= GUS_ENTRY_STRIDE && n % GUS_ENTRY_STRIDE == 0)
        {
            h->gus_mel = (int *) malloc(sizeof(int) * (size_t) n);
            if (h->gus_mel != NULL)
            {
                (*env)->GetIntArrayRegion(env, melodic, 0, n, (jint *) h->gus_mel);
                h->gus_mel_count = n / GUS_ENTRY_STRIDE;
                for (int i = 0; i < h->gus_mel_count; i++)
                {
                    int amp = h->gus_mel[i * GUS_ENTRY_STRIDE + 5];
                    if (amp > max_amp) max_amp = amp;
                }
            }
        }
    }
    if (drums != NULL)
    {
        jsize n = (*env)->GetArrayLength(env, drums);
        if (n >= GUS_ENTRY_STRIDE && n % GUS_ENTRY_STRIDE == 0)
        {
            h->gus_drum = (int *) malloc(sizeof(int) * (size_t) n);
            if (h->gus_drum != NULL)
            {
                (*env)->GetIntArrayRegion(env, drums, 0, n, (jint *) h->gus_drum);
                h->gus_drum_count = n / GUS_ENTRY_STRIDE;
                for (int i = 0; i < h->gus_drum_count; i++)
                {
                    int amp = h->gus_drum[i * GUS_ENTRY_STRIDE + 5];
                    if (amp > max_amp) max_amp = amp;
                }
            }
        }
    }
    if (max_amp > GUS_REF_AMP_CAP) max_amp = GUS_REF_AMP_CAP;
    h->ref_amp = max_amp;
    apply_effective_gain(h);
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
    pthread_mutex_lock(&h->lock);
    int id = (h->synth != NULL) ? fluid_synth_sfload(h->synth, path, resetPresets != 0) : -1;
    if (id > 0 && h->base_sf_count < 64)
    {
        h->base_sf_ids[h->base_sf_count++] = id;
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
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeProgramSelect(JNIEnv *env, jclass clazz,
                                                                     jlong handle, jint chan,
                                                                     jint sfont, jint bank, jint preset)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return -1;
    pthread_mutex_lock(&h->lock);
    int r = (h->synth != NULL) ? fluid_synth_program_select(h->synth, chan, sfont, bank, preset) : -1;
    pthread_mutex_unlock(&h->lock);
    return r;
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeSetGain(JNIEnv *env, jclass clazz,
                                                               jlong handle, jint permille)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return;
    if (permille < 0) permille = 0;
    if (permille > 2000) permille = 2000;
    pthread_mutex_lock(&h->lock);
    h->base_gain_permille = permille;
    apply_effective_gain(h);
    pthread_mutex_unlock(&h->lock);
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
        if (c == 120 || c == 123)
        {
            clear_single_channel_telemetry(h, chan);
        }
        fluid_synth_cc(h->synth, chan, c, v);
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
            clear_channel_telemetry(h);
        }
        else if (chan < 16)
        {
            fluid_synth_cc(h->synth, chan, 64, 0);
            fluid_synth_cc(h->synth, chan, 66, 0);
            fluid_synth_all_notes_off(h->synth, chan);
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
    clear_channel_ext_override(h, chan);
    h->forced_sfont[chan] = (int) sfontId;
    h->forced_sf_bank[chan] = (int) bank;
    h->forced_sf_preset[chan] = (int) preset;
    h->forced_sf_amp[chan] = (int) amp;
    h->forced_sf_pan[chan] = (int) pan;
    h->forced_prog[chan] = ((int) preset) & 0x7F;
    h->drum_remapped[chan] = 0;
    if (h->synth != NULL)
    {
        fluid_synth_all_notes_off(h->synth, chan);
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
    if (n < GUS_ENTRY_STRIDE || n % GUS_ENTRY_STRIDE != 0) return;
    int *buf = (int *) malloc(sizeof(int) * (size_t) n);
    if (buf == NULL) return;
    (*env)->GetIntArrayRegion(env, map, 0, n, (jint *) buf);
    pthread_mutex_lock(&h->lock);
    clear_channel_ext_override(h, chan);
    h->override_drum_map[chan] = buf;
    h->override_drum_count[chan] = n / GUS_ENTRY_STRIDE;
    h->forced_prog[chan] = 0;
    if (h->synth != NULL)
    {
        fluid_synth_all_notes_off(h->synth, chan);
    }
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
        b[c] = h->is_drum[c] ? p[c] : h->bank_msb[c];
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
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeRender(JNIEnv *env, jclass clazz, jlong handle,
                                                              jshortArray out, jint frames)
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
    for (int i = 0; i < frames; i++)
    {
        h->block[i * 2]     = soft_limit_to_s16(h->fleft[i]);
        h->block[i * 2 + 1] = soft_limit_to_s16(h->fright[i]);
    }
    (*env)->SetShortArrayRegion(env, out, 0, frames * 2, (const jshort *) h->block);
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
    int n = len < 16 ? (int) len : 16;
    jint tmp[32];
    memset(tmp, 0, sizeof(tmp));
    pthread_mutex_lock(&h->lock);
    for (int c = 0; c < n; c++) tmp[c] = h->chan_voices[c];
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
            tmp[c * 4 + w] = (jint) h->active_notes[c][w];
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
    reset_gus_channel_state(h);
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
        }
    }
    LOGI("player open(%s) -> %d", path, ok);
    if (ok != FLUID_OK)
    {
        if (h->player != NULL) delete_fluid_player(h->player);
        h->player = NULL;
        free_tempo_map(h);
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
    clear_channel_telemetry(h);
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerSeek(JNIEnv *env, jclass clazz, jlong handle,
                                                                  jint ticks)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return -1;
    pthread_mutex_lock(&h->lock);
    silence_all_channels(h);
    int r = (h->player != NULL) ? fluid_player_seek(h->player, ticks) : FLUID_FAILED;
    if (r != FLUID_OK && h->player != NULL && h->synth != NULL && ticks >= 0)
    {
        /* A previous seek_ticks may still be pending while renderLoop is paused:
         * advance 64 frames (~1.4ms, discarded) so fluid_player_callback consumes
         * the stale seek_ticks, then re-silence and apply the new seek target. */
        if (ensure_render_buffers(h, 64))
        {
            fluid_synth_write_float(h->synth, 64, h->fleft, 0, 1, h->fright, 0, 1);
            silence_all_channels(h);
            r = fluid_player_seek(h->player, ticks);
        }
    }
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

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerSetTempo(JNIEnv *env, jclass clazz,
                                                                     jlong handle, jint bpm)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return;
    if (bpm < 1) bpm = 1;
    if (bpm > 1000) bpm = 1000;
    pthread_mutex_lock(&h->lock);
    if (h->player != NULL)
        fluid_player_set_tempo(h->player, FLUID_PLAYER_TEMPO_EXTERNAL_BPM, (double) bpm);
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
    if (h->synth != NULL)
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
                fluid_synth_bank_select(h->synth, chan, 128);
            }
            fluid_synth_program_change(h->synth, chan, prog);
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
        double dt = remMs * 1000.0 * (double) h->smf_division / (double) pt->tempo_us;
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
