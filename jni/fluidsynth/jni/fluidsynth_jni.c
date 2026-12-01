/* JNI bridge for the FluidSynth 2.6.3 static library.
 *
 * Copyright (C) 2026 TiMidity AE Reborn contributors.
 * FluidSynth itself is LGPL-2.1; see ../LICENSE.
 *
 * Design notes
 * ------------
 * FluidSynth is used purely as a renderer here: no audio driver, no MIDI
 * driver and no shell are compiled in (see ../config/config.h). The Java side
 * owns an AudioTrack and pulls 16-bit interleaved blocks through
 * nativeRender(), exactly like the existing TiMidity++ callback path.
 *
 * That same call also advances fluid_player, because fluid_synth_write_s16()
 * runs the synth's sample timer which is what dispatches MIDI events. This is
 * the documented offline-rendering arrangement (it is how fluid_file_renderer
 * works) and it means playback and export share one code path.
 *
 * SoundFont paths: the Java vault hands out tiny ASCII stand-in files that
 * contain the single line "fd://<n>" instead of copying multi-gigabyte fonts
 * into app storage. nativeLoadSoundfont() resolves that token to
 * /proc/self/fd/<n> before calling into FluidSynth, so the font is read in
 * place through the descriptor the SAF bookmark already granted.
 */

#include <jni.h>
#include <android/log.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>

#include <fluidsynth.h>
#include <fluidsynth/gen.h>

#define TAG "FluidSynthJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

/* MIDI status bytes; the public FluidSynth headers do not export the event
 * type enum (it lives in src/midi/fluid_midi.h), and these values are fixed
 * by the MIDI spec. */
#define MIDI_EV_NOTE_ON 0x90
#define MIDI_EV_CONTROL_CHANGE 0xB0
#define MIDI_EV_PROGRAM_CHANGE 0xC0

/* One Java-visible synth instance. */
typedef struct
{
    fluid_settings_t *settings;
    fluid_synth_t *synth;
    fluid_player_t *player;
    int16_t *block;      /* interleaved stereo scratch buffer */
    int block_frames;
    /* GUS/timidity %font element map (see GusToneMap.java). Empty for the
     * plain "soundfont" form, where the MIDI bank select is ignored. */
    int block_bank_select;
    int *gus_mel;        /* {toneBank, program, sfBank, sfPreset} */
    int gus_mel_count;
    int *gus_drum;       /* {drumset, note, sfBank, sfPreset} */
    int gus_drum_count;
    int bank_msb[16];    /* last MIDI CC0 per channel (the GUS tone bank) */
    int bank_lsb[16];    /* last MIDI CC32 per channel (variation map) */
} fs_handle_t;

/** Copy of a Java string in a scratch buffer, released by free_utf(). */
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

/**
 * Resolves the vault's "fd://<n>" stand-in to a path FluidSynth can fopen().
 * Returns a malloc'd string (caller frees) or NULL when the file is absent.
 * For ordinary paths the input is returned unchanged as a copy.
 */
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
        /* Not a stand-in; the caller's path is the real file. */
        char *copy = (char *) malloc(strlen(path) + 1);
        if (copy != NULL) strcpy(copy, path);
        return copy;
    }
    long fd = strtol(head + 5, NULL, 10);
    if (fd < 0) return NULL;
    /* Check the descriptor is still open before FluidSynth reports an opaque
     * failure: a stale stand-in is the difference between "the engine cannot
     * read this font" and "the vault closed it". */
    if (fcntl((int) fd, F_GETFD) < 0)
    {
        LOGE("descriptor %ld from %s is closed (errno %d)", fd, path, errno);
        return NULL;
    }
    /* The token is handed to FluidSynth unchanged; fluid_fopen() recognises it
     * and wraps a dup() of the descriptor. Opening /proc/self/fd/<n> instead
     * fails with EACCES under Android's FUSE storage daemon. */
    /* Trim the newline the vault writes after the token. */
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

/* Looks up {toneBank, program} in the melodic table, falling back to tone
 * bank 0 exactly like TiMidity's "if(bank == NULL) bank = tonebank[0]". */
static int gus_mel_lookup(fs_handle_t *h, int bank, int program, int *sf_bank, int *sf_preset)
{
    for (int pass = 0; pass < 2; pass++)
    {
        int want = pass == 0 ? bank : 0;
        for (int i = 0; i < h->gus_mel_count; i++)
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

/* Same fallback for drumsets (unknown drumset -> drumset 0). */
static int gus_drum_lookup(fs_handle_t *h, int drumset, int note, int *sf_bank, int *sf_preset)
{
    for (int pass = 0; pass < 2; pass++)
    {
        int want = pass == 0 ? drumset : 0;
        for (int i = 0; i < h->gus_drum_count; i++)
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

/**
 * MIDI router installed on fluid_player.
 *
 * FluidSynth's GS bank-select style makes the SF2 bank CC0<<7|CC32, while
 * TiMidity uses CC0 as the tone bank and CC32 only as a variation map. A MIDI
 * file that asks for "bank 43" then resolves to the config's bank 0 element,
 * not to a substituted preset. This callback reproduces that: it owns bank
 * selection when a GUS element table is present, and otherwise leaves the
 * synth in GM bank-select mode (block_bank_select), which ignores the bytes.
 */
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
        /* The player's bank selection is done at program-change time; letting
         * the synth see these would reintroduce the CC0<<7|CC32 bank. */
        if (!h->block_bank_select && (cc == 0 || cc == 32)) return FLUID_OK;
        return fluid_synth_handle_midi_event(h->synth, evt);
    }

    if (type == MIDI_EV_PROGRAM_CHANGE)
    {
        int program = fluid_midi_event_get_program(evt);
        if (!h->block_bank_select)
        {
            int sf_bank, sf_preset;
            if (chan == 9)
            {
                /* Drum kits are chosen per note below; keep a defined kit
                 * selected so a stray program change cannot blank the channel. */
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
            /* No element anywhere: TiMidity falls back to tone bank 0. */
            fluid_synth_bank_select(h->synth, chan, 0);
        }
        return fluid_synth_handle_midi_event(h->synth, evt);
    }

    if (type == MIDI_EV_NOTE_ON && chan == 9 && !h->block_bank_select)
    {
        int sf_bank, sf_preset;
        int note = fluid_midi_event_get_key(evt);
        if (gus_drum_lookup(h, h->bank_msb[chan], note, &sf_bank, &sf_preset))
        {
            fluid_synth_bank_select(h->synth, chan, sf_bank);
            fluid_synth_program_change(h->synth, chan, sf_preset);
        }
    }

    return fluid_synth_handle_midi_event(h->synth, evt);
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
    h->block_frames = 4096;
    h->block = (int16_t *) calloc((size_t) h->block_frames * 2, sizeof(int16_t));
    if (h->block == NULL)
    {
        free(h);
        return 0;
    }
    h->settings = new_fluid_settings();
    if (h->settings == NULL) goto fail;
    if (rate <= 0) rate = 44100;
    fluid_settings_setnum(h->settings, "synth.sample-rate", (double) rate);
    fluid_settings_setnum(h->settings, "synth.gain", gainPermille / 1000.0);
    fluid_settings_setint(h->settings, "synth.polyphony", 256);
    fluid_settings_setint(h->settings, "synth.reverb.active", 1);
    fluid_settings_setint(h->settings, "synth.chorus.active", 0);
    /* With no GUS element table there is nothing to remap: ignore the MIDI
     * bank select the way TiMidity does for a config that only defines the
     * default bank. With a table, gus_midi_cb() selects the bank itself. */
    h->block_bank_select = blockBankSelect != 0;
    fluid_settings_setstr(h->settings, "synth.midi-bank-select",
                          h->block_bank_select ? "gm" : "gs");
    /* No audio driver exists in this build; make sure nothing tries. */
    fluid_settings_setstr(h->settings, "audio.file.name", "");
    h->synth = new_fluid_synth(h->settings);
    if (h->synth == NULL) goto fail;
    LOGI("synth created: rate=%d fluid=%s", (int) rate, fluid_version_str());
    return (jlong) (intptr_t) h;

fail:
    if (h->settings != NULL) delete_fluid_settings(h->settings);
    free(h->block);
    free(h);
    return 0;
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeDelete(JNIEnv *env, jclass clazz, jlong handle)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return;
    if (h->player != NULL) delete_fluid_player(h->player);
    if (h->synth != NULL) delete_fluid_synth(h->synth);
    if (h->settings != NULL) delete_fluid_settings(h->settings);
    free(h->gus_mel);
    free(h->gus_drum);
    free(h->block);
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
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeLoadSoundfont(JNIEnv *env, jclass clazz,
                                                                     jlong handle, jstring jpath,
                                                                     jint resetPresets)
{
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || h->synth == NULL) return -1;
    char *raw = dup_utf(env, jpath);
    if (raw == NULL) return -1;
    char *path = resolve_fd_ref(raw);
    free(raw);
    if (path == NULL)
    {
        LOGE("soundfont path is not readable");
        return -1;
    }
    int id = fluid_synth_sfload(h->synth, path, resetPresets != 0);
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
    if (h == NULL || h->synth == NULL) return -1;
    return fluid_synth_program_select(h->synth, chan, sfont, bank, preset);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeSetGain(JNIEnv *env, jclass clazz,
                                                               jlong handle, jint permille)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h != NULL && h->synth != NULL) fluid_synth_set_gain(h->synth, permille / 1000.0f);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeNoteOn(JNIEnv *env, jclass clazz, jlong handle,
                                                             jint chan, jint key, jint vel)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h != NULL && h->synth != NULL) fluid_synth_noteon(h->synth, chan, key, vel);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeNoteOff(JNIEnv *env, jclass clazz, jlong handle,
                                                              jint chan, jint key)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h != NULL && h->synth != NULL) fluid_synth_noteoff(h->synth, chan, key);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeControlChange(JNIEnv *env, jclass clazz,
                                                                     jlong handle, jint chan,
                                                                     jint cc, jint value)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h != NULL && h->synth != NULL) fluid_synth_cc(h->synth, chan, cc, value);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePitchBend(JNIEnv *env, jclass clazz,
                                                                 jlong handle, jint chan, jint value)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h != NULL && h->synth != NULL) fluid_synth_pitch_bend(h->synth, chan, value);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeAllNotesOff(JNIEnv *env, jclass clazz,
                                                                   jlong handle, jint chan)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || h->synth == NULL) return;
    if (chan < 0)
    {
        for (int c = 0; c < 16; c++) fluid_synth_all_notes_off(h->synth, c);
    }
    else
    {
        fluid_synth_all_notes_off(h->synth, chan);
    }
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeRender(JNIEnv *env, jclass clazz, jlong handle,
                                                              jshortArray out, jint frames)
{
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || h->synth == NULL || out == NULL) return -1;
    if (frames <= 0) return 0;
    if (frames > h->block_frames)
    {
        int16_t *grown = (int16_t *) realloc(h->block, (size_t) frames * 2 * sizeof(int16_t));
        if (grown == NULL) return -1;
        h->block = grown;
        h->block_frames = frames;
    }
    int rc = fluid_synth_write_s16(h->synth, frames, h->block, 0, 2, h->block, 1, 2);
    if (rc != FLUID_OK) return -1;
    (*env)->SetShortArrayRegion(env, out, 0, frames * 2, (const jshort *) h->block);
    return frames;
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerOpen(JNIEnv *env, jclass clazz,
                                                                  jlong handle, jstring jpath, jint loop)
{
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || h->synth == NULL) return -1;
    if (h->player != NULL)
    {
        delete_fluid_player(h->player);
        h->player = NULL;
    }
    char *raw = dup_utf(env, jpath);
    if (raw == NULL) return -1;
    char *path = resolve_fd_ref(raw);
    free(raw);
    if (path == NULL) return -1;
    h->player = new_fluid_player(h->synth);
    int ok = -1;
    if (h->player != NULL)
    {
        /* Route MIDI through the GUS bank/program resolver (gus_midi_cb). */
        fluid_player_set_playback_callback(h->player, gus_midi_cb, h);
        ok = fluid_player_add(h->player, path);
        if (ok == FLUID_OK) fluid_player_set_loop(h->player, loop);
    }
    LOGI("player open(%s) -> %d", path, ok);
    free(path);
    if (ok != FLUID_OK)
    {
        if (h->player != NULL) delete_fluid_player(h->player);
        h->player = NULL;
        return -1;
    }
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerStart(JNIEnv *env, jclass clazz, jlong handle)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || h->player == NULL) return -1;
    return fluid_player_play(h->player);
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerStatus(JNIEnv *env, jclass clazz, jlong handle)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || h->player == NULL) return -1;
    return fluid_player_get_status(h->player);
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerSeek(JNIEnv *env, jclass clazz, jlong handle,
                                                                  jint ticks)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || h->player == NULL) return -1;
    return fluid_player_seek(h->player, ticks);
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerTotalTicks(JNIEnv *env, jclass clazz,
                                                                       jlong handle)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || h->player == NULL) return 0;
    return fluid_player_get_total_ticks(h->player);
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerCurrentTick(JNIEnv *env, jclass clazz,
                                                                         jlong handle)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || h->player == NULL) return 0;
    return fluid_player_get_current_tick(h->player);
}

/* Tempo and division let the Java side turn ticks into milliseconds for the
 * seek bar without duplicating any MIDI parsing. */
JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerBpm(JNIEnv *env, jclass clazz, jlong handle)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || h->player == NULL) return 0;
    return fluid_player_get_bpm(h->player);
}

JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerDivision(JNIEnv *env, jclass clazz,
                                                                      jlong handle)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || h->player == NULL) return 0;
    return fluid_player_get_division(h->player);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerStop(JNIEnv *env, jclass clazz, jlong handle)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h != NULL && h->player != NULL) fluid_player_stop(h->player);
}

/* Playback tempo in beats per minute. The Java side adds the same bpm deltas
 * the TiMidity++ path takes, so the two engines respond to the tempo buttons
 * identically; EXTERNAL_BPM deliberately supersedes any tempo event inside
 * the file, which is what a manual speed control is expected to do. */
JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerSetTempo(JNIEnv *env, jclass clazz,
                                                                     jlong handle, jint bpm)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || h->player == NULL) return;
    if (bpm < 1) bpm = 1;
    if (bpm > 1000) bpm = 1000;
    fluid_player_set_tempo(h->player, FLUID_PLAYER_TEMPO_EXTERNAL_BPM, (double) bpm);
}

/* Coarse tuning on every channel. Applied to voices started after the call;
 * notes already sounding keep their pitch, which is the same behaviour the
 * TiMidity++ key shift has. */
JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeSynthSetTranspose(JNIEnv *env, jclass clazz,
                                                                        jlong handle, jint semitones)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || h->synth == NULL) return;
    if (semitones < -24) semitones = -24;
    if (semitones > 24) semitones = 24;
    for (int c = 0; c < 16; c++)
        fluid_synth_set_gen(h->synth, c, GEN_COARSETUNE, (float) semitones);
}

/* Mixer program change. fluid_synth_program_change keeps the bank the channel
 * already selected, which is what the track dialog expects. */
JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativeProgramChange(JNIEnv *env, jclass clazz,
                                                                    jlong handle, jint chan, jint program)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL || h->synth == NULL) return;
    if (chan < 0 || chan > 15) return;
    int sf_bank, sf_preset;
    if (!h->block_bank_select && chan != 9
            && gus_mel_lookup(h, h->bank_msb[chan], program, &sf_bank, &sf_preset))
    {
        /* The track dialog selects GM programs; a GUS config decides which
         * SF2 preset that program really means, for the same reason playback
         * does. */
        fluid_synth_bank_select(h->synth, chan, sf_bank);
        fluid_synth_program_change(h->synth, chan, sf_preset);
    }
    else
    {
        fluid_synth_program_change(h->synth, chan, program);
    }
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_synth_FluidSynthJNI_nativePlayerClose(JNIEnv *env, jclass clazz, jlong handle)
{
    (void) env;
    (void) clazz;
    fs_handle_t *h = as_handle(handle);
    if (h == NULL) return;
    if (h->player != NULL)
    {
        delete_fluid_player(h->player);
        h->player = NULL;
    }
}
