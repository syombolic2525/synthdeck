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

#include <fluidsynth.h>
#include <fluidsynth/gen.h>

#define TAG "FluidSynthJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

#define MIDI_EV_NOTE_OFF 0x80
#define MIDI_EV_NOTE_ON 0x90
#define MIDI_EV_CONTROL_CHANGE 0xB0
#define MIDI_EV_PROGRAM_CHANGE 0xC0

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
    int *gus_mel;        /* {toneBank, program, sfBank, sfPreset} */
    int gus_mel_count;
    int *gus_drum;       /* {drumset, note, sfBank, sfPreset} */
    int gus_drum_count;

    int bank_msb[16];
    int bank_lsb[16];
    int drum_program[16];
    int cur_program[16];
    int cur_volume[16];

    /* Mixer overrides & live telemetry */
    int muted[16];
    int forced_prog[16]; /* -1 when not locked */
    int forced_vol[16];  /* -1 when not locked */
    uint32_t active_notes[16][4];
    int chan_voices[16];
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
static int gus_mel_lookup(fs_handle_t *h, int bank, int program, int *sf_bank, int *sf_preset)
{
    for (int pass = 0; pass < 2; pass++)
    {
        int want = pass == 0 ? bank : 0;
        for (int i = h->gus_mel_count - 1; i >= 0; i--)
        {
            const int *e = h->gus_mel + i * 4;
            if (e[0] == want && e[1] == program)
            {
                *sf_bank = e[2];
                *sf_preset = e[3];
                return 1;
            }
        }
        if (bank == 0) break;
    }
    return 0;
}

static int gus_drum_lookup(fs_handle_t *h, int drumset, int note, int *sf_bank, int *sf_preset)
{
    for (int pass = 0; pass < 2; pass++)
    {
        int want = pass == 0 ? drumset : 0;
        for (int i = h->gus_drum_count - 1; i >= 0; i--)
        {
            const int *e = h->gus_drum + i * 4;
            if (e[0] == want && e[1] == note)
            {
                *sf_bank = e[2];
                *sf_preset = e[3];
                return 1;
            }
        }
        if (drumset == 0) break;
    }
    return 0;
}

static void clear_channel_telemetry(fs_handle_t *h)
{
    memset(h->active_notes, 0, sizeof(h->active_notes));
    memset(h->chan_voices, 0, sizeof(h->chan_voices));
}

static void record_note_on(fs_handle_t *h, int chan, int key)
{
    if (chan < 0 || chan > 15 || key < 0 || key > 127) return;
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
    uint32_t mask = 1u << (key & 31);
    if ((h->active_notes[chan][key >> 5] & mask) != 0)
    {
        h->active_notes[chan][key >> 5] &= ~mask;
        if (h->chan_voices[chan] > 0) h->chan_voices[chan]--;
    }
}

static int gus_midi_cb(void *data, fluid_midi_event_t *evt)
{
    fs_handle_t *h = (fs_handle_t *) data;
    if (h == NULL || h->synth == NULL) return FLUID_FAILED;
    int type = fluid_midi_event_get_type(evt);
    int chan = fluid_midi_event_get_channel(evt);
    if (chan < 0 || chan > 15) return fluid_synth_handle_midi_event(h->synth, evt);

    if (type == MIDI_EV_CONTROL_CHANGE)
    {
        int cc = fluid_midi_event_get_control(evt);
        int value = fluid_midi_event_get_value(evt) & 0x7F;
        if (cc == 0) h->bank_msb[chan] = value;
        else if (cc == 32) h->bank_lsb[chan] = value;
        else if (cc == 7)
        {
            h->cur_volume[chan] = value;
            if (h->forced_vol[chan] >= 0) return FLUID_OK;
        }
        else if (cc == 120 || cc == 123)
        {
            memset(h->active_notes[chan], 0, sizeof(h->active_notes[chan]));
            h->chan_voices[chan] = 0;
        }
        if (!h->block_bank_select && (cc == 0 || cc == 32)) return FLUID_OK;
        return fluid_synth_handle_midi_event(h->synth, evt);
    }

    if (type == MIDI_EV_PROGRAM_CHANGE)
    {
        int program = fluid_midi_event_get_program(evt) & 0x7F;
        if (chan == 9) h->drum_program[chan] = program;
        h->cur_program[chan] = program;
        if (h->forced_prog[chan] >= 0) return FLUID_OK;

        if (!h->block_bank_select)
        {
            int sf_bank, sf_preset;
            if (chan == 9)
            {
                fluid_synth_bank_select(h->synth, chan, 128);
                fluid_synth_program_change(h->synth, chan, program);
                return FLUID_OK;
            }
            if (gus_mel_lookup(h, h->bank_msb[chan], program, &sf_bank, &sf_preset))
            {
                fluid_synth_bank_select(h->synth, chan, sf_bank);
                fluid_synth_program_change(h->synth, chan, sf_preset);
                return FLUID_OK;
            }
            fluid_synth_bank_select(h->synth, chan, 0);
        }
        return fluid_synth_handle_midi_event(h->synth, evt);
    }

    if (type == MIDI_EV_NOTE_OFF)
    {
        record_note_off(h, chan, fluid_midi_event_get_key(evt));
        return fluid_synth_handle_midi_event(h->synth, evt);
    }

    if (type == MIDI_EV_NOTE_ON)
    {
        int key = fluid_midi_event_get_key(evt);
        int vel = fluid_midi_event_get_velocity(evt);
        if (vel <= 0)
        {
            record_note_off(h, chan, key);
            return fluid_synth_handle_midi_event(h->synth, evt);
        }
        if (h->muted[chan])
        {
            return FLUID_OK;
        }
        record_note_on(h, chan, key);
        if (chan == 9 && !h->block_bank_select && h->forced_prog[chan] < 0)
        {
            int sf_bank, sf_preset;
            if (gus_drum_lookup(h, h->drum_program[chan], key, &sf_bank, &sf_preset))
            {
                fluid_synth_bank_select(h->synth, chan, sf_bank);
                fluid_synth_program_change(h->synth, chan, sf_preset);
            }
        }
    }

    return fluid_synth_handle_midi_event(h->synth, evt);
}

/* Soft-knee audiophile ceiling above 0.85 (-1.4 dBFS) so dense orchestral/GM
 * passages stay crystal clear and never hard-clip to flat-top square waves. */
static inline int16_t soft_limit_to_s16(float x)
{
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
        h->cur_volume[c] = 100;
        h->forced_prog[c] = -1;
        h->forced_vol[c] = -1;
    }
    if (!ensure_render_buffers(h, 4096)) goto fail;
    h->settings = new_fluid_settings();
    if (h->settings == NULL) goto fail;
    if (rate <= 0) rate = 44100;
    if (gainPermille < 10) gainPermille = 10;
    if (gainPermille > 2000) gainPermille = 2000;
    fluid_settings_setnum(h->settings, "synth.sample-rate", (double) rate);
    fluid_settings_setnum(h->settings, "synth.gain", gainPermille / 1000.0);
    fluid_settings_setint(h->settings, "synth.polyphony", 256);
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
    free(h->gus_mel);
    free(h->gus_drum);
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
    if (melodic != NULL)
    {
        jsize n = (*env)->GetArrayLength(env, melodic);
        if (n >= 4 && n % 4 == 0)
        {
            h->gus_mel = (int *) malloc(sizeof(int) * (size_t) n);
            if (h->gus_mel != NULL)
            {
                (*env)->GetIntArrayRegion(env, melodic, 0, n, (jint *) h->gus_mel);
                h->gus_mel_count = n / 4;
            }
        }
    }
    if (drums != NULL)
    {
        jsize n = (*env)->GetArrayLength(env, drums);
        if (n >= 4 && n % 4 == 0)
        {
            h->gus_drum = (int *) malloc(sizeof(int) * (size_t) n);
            if (h->gus_drum != NULL)
            {
                (*env)->GetIntArrayRegion(env, drums, 0, n, (jint *) h->gus_drum);
                h->gus_drum_count = n / 4;
            }
        }
    }
    LOGI("gus map: %d melodic, %d drum elements, bank select %s",
         h->gus_mel_count, h->gus_drum_count,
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
    pthread_mutex_unlock(&h->lock);
    LOGI("sfload(%s) -> %d", path, id);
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
    pthread_mutex_lock(&h->lock);
    if (h->synth != NULL) fluid_synth_set_gain(h->synth, permille / 1000.0f);
    pthread_mutex_unlock(&h->lock);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeNoteOn(JNIEnv *env, jclass clazz, jlong handle,
                                                             jint chan, jint key, jint vel)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return;
    pthread_mutex_lock(&h->lock);
    if (h->synth != NULL)
    {
        if (vel > 0) record_note_on(h, chan, key);
        else record_note_off(h, chan, key);
        fluid_synth_noteon(h->synth, chan, key, vel);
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
    if (h == NULL) return;
    pthread_mutex_lock(&h->lock);
    if (h->synth != NULL)
    {
        record_note_off(h, chan, key);
        fluid_synth_noteoff(h->synth, chan, key);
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
    if (h == NULL) return;
    pthread_mutex_lock(&h->lock);
    if (h->synth != NULL) fluid_synth_cc(h->synth, chan, cc, value);
    pthread_mutex_unlock(&h->lock);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePitchBend(JNIEnv *env, jclass clazz,
                                                                 jlong handle, jint chan, jint value)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return;
    pthread_mutex_lock(&h->lock);
    if (h->synth != NULL) fluid_synth_pitch_bend(h->synth, chan, value);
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
            for (int c = 0; c < 16; c++) fluid_synth_all_notes_off(h->synth, c);
            clear_channel_telemetry(h);
        }
        else if (chan < 16)
        {
            fluid_synth_all_notes_off(h->synth, chan);
            memset(h->active_notes[chan], 0, sizeof(h->active_notes[chan]));
            h->chan_voices[chan] = 0;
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
        fluid_synth_all_notes_off(h->synth, chan);
        memset(h->active_notes[chan], 0, sizeof(h->active_notes[chan]));
        h->chan_voices[chan] = 0;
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
    if (locked)
    {
        h->forced_prog[chan] = p;
        if (h->synth != NULL)
        {
            int sf_bank, sf_preset;
            if (!h->block_bank_select && chan != 9
                    && gus_mel_lookup(h, h->bank_msb[chan], p, &sf_bank, &sf_preset))
            {
                fluid_synth_bank_select(h->synth, chan, sf_bank);
                fluid_synth_program_change(h->synth, chan, sf_preset);
            }
            else
            {
                if (chan == 9) fluid_synth_bank_select(h->synth, chan, 128);
                fluid_synth_program_change(h->synth, chan, p);
            }
        }
    }
    else
    {
        h->forced_prog[chan] = -1;
        if (h->synth != NULL)
        {
            int orig = h->cur_program[chan];
            int sf_bank, sf_preset;
            if (!h->block_bank_select && chan != 9
                    && gus_mel_lookup(h, h->bank_msb[chan], orig, &sf_bank, &sf_preset))
            {
                fluid_synth_bank_select(h->synth, chan, sf_bank);
                fluid_synth_program_change(h->synth, chan, sf_preset);
            }
            else
            {
                if (chan == 9) fluid_synth_bank_select(h->synth, chan, 128);
                fluid_synth_program_change(h->synth, chan, orig);
            }
        }
    }
    pthread_mutex_unlock(&h->lock);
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
    memset(h->bank_msb, 0, sizeof(h->bank_msb));
    memset(h->bank_lsb, 0, sizeof(h->bank_lsb));
    memset(h->drum_program, 0, sizeof(h->drum_program));
    memset(h->cur_program, 0, sizeof(h->cur_program));
    memset(h->muted, 0, sizeof(h->muted));
    clear_channel_telemetry(h);
    for (int c = 0; c < 16; c++)
    {
        h->cur_volume[c] = 100;
        h->forced_prog[c] = -1;
        h->forced_vol[c] = -1;
        fluid_synth_set_gen(h->synth, c, GEN_COARSETUNE, 0.0f);
    }

    h->player = new_fluid_player(h->synth);
    int ok = -1;
    if (h->player != NULL)
    {
        fluid_player_set_playback_callback(h->player, gus_midi_cb, h);
        ok = fluid_player_add(h->player, path);
        if (ok == FLUID_OK) fluid_player_set_loop(h->player, loop);
    }
    LOGI("player open(%s) -> %d", path, ok);
    if (ok != FLUID_OK)
    {
        if (h->player != NULL) delete_fluid_player(h->player);
        h->player = NULL;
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

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerSeek(JNIEnv *env, jclass clazz, jlong handle,
                                                                  jint ticks)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return -1;
    pthread_mutex_lock(&h->lock);
    clear_channel_telemetry(h);
    int r = (h->player != NULL) ? fluid_player_seek(h->player, ticks) : -1;
    pthread_mutex_unlock(&h->lock);
    return r;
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

/* Coarse tuning on melodic channels only (never pitch-shift drum channel 9). */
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
    if (h->synth != NULL)
    {
        for (int c = 0; c < 16; c++)
        {
            if (c == 9) continue;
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
    pthread_mutex_lock(&h->lock);
    if (h->synth != NULL)
    {
        int sf_bank, sf_preset;
        if (!h->block_bank_select && chan != 9
                && gus_mel_lookup(h, h->bank_msb[chan], program, &sf_bank, &sf_preset))
        {
            fluid_synth_bank_select(h->synth, chan, sf_bank);
            fluid_synth_program_change(h->synth, chan, sf_preset);
        }
        else
        {
            fluid_synth_program_change(h->synth, chan, program);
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
    clear_channel_telemetry(h);
    pthread_mutex_unlock(&h->lock);
}
