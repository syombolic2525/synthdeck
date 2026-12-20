#ifndef SYNTHDECK_FLUIDSYNTH_TELEMETRY_H
#define SYNTHDECK_FLUIDSYNTH_TELEMETRY_H

#include <stdint.h>
#include <string.h>

typedef struct {
    int sustain_on[16];
    uint32_t active_notes[16][4];
    uint32_t cc123_sustained_notes[16][4];
    uint8_t note_counts[16][128];
    int8_t drum_active_key[16][128];
    int chan_voices[16];
} fs_telemetry_t;

static inline void fs_tel_clear_channel(fs_telemetry_t *t, int chan)
{
    if (chan < 0 || chan > 15) return;
    memset(t->active_notes[chan], 0, sizeof(t->active_notes[chan]));
    memset(t->cc123_sustained_notes[chan], 0, sizeof(t->cc123_sustained_notes[chan]));
    memset(t->note_counts[chan], 0, sizeof(t->note_counts[chan]));
    memset(t->drum_active_key[chan], -1, sizeof(t->drum_active_key[chan]));
    t->chan_voices[chan] = 0;
}

static inline void fs_tel_clear_all(fs_telemetry_t *t)
{
    for (int c = 0; c < 16; c++)
    {
        fs_tel_clear_channel(t, c);
    }
}

static inline void fs_tel_reset_all(fs_telemetry_t *t)
{
    memset(t->sustain_on, 0, sizeof(t->sustain_on));
    fs_tel_clear_all(t);
}

static inline void fs_tel_note_on(fs_telemetry_t *t, int chan, int key)
{
    if (chan < 0 || chan > 15 || key < 0 || key > 127) return;
    if (t->note_counts[chan][key] < 255) t->note_counts[chan][key]++;
    uint32_t mask = 1u << (key & 31);
    t->cc123_sustained_notes[chan][key >> 5] &= ~mask;
    if ((t->active_notes[chan][key >> 5] & mask) == 0)
    {
        t->active_notes[chan][key >> 5] |= mask;
        t->chan_voices[chan]++;
    }
}

static inline void fs_tel_note_off(fs_telemetry_t *t, int chan, int key)
{
    if (chan < 0 || chan > 15 || key < 0 || key > 127) return;
    if (t->note_counts[chan][key] > 1)
    {
        t->note_counts[chan][key]--;
        return;
    }
    t->note_counts[chan][key] = 0;
    uint32_t mask = 1u << (key & 31);
    t->cc123_sustained_notes[chan][key >> 5] &= ~mask;
    if ((t->active_notes[chan][key >> 5] & mask) != 0)
    {
        t->active_notes[chan][key >> 5] &= ~mask;
        if (t->chan_voices[chan] > 0) t->chan_voices[chan]--;
    }
}

static inline void fs_tel_release_cc123_sustained(fs_telemetry_t *t, int chan)
{
    if (chan < 0 || chan > 15) return;
    for (int w = 0; w < 4; w++)
    {
        uint32_t pending = t->cc123_sustained_notes[chan][w];
        if (pending == 0) continue;
        t->cc123_sustained_notes[chan][w] = 0;
        for (int b = 0; b < 32; b++)
        {
            uint32_t mask = 1u << b;
            if ((pending & mask) == 0) continue;
            int key = (w << 5) | b;
            if (t->note_counts[chan][key] == 0)
            {
                if ((t->active_notes[chan][w] & mask) != 0)
                {
                    t->active_notes[chan][w] &= ~mask;
                    if (t->chan_voices[chan] > 0) t->chan_voices[chan]--;
                }
                t->drum_active_key[chan][key] = -1;
            }
        }
    }
}

static inline void fs_tel_cc64(fs_telemetry_t *t, int chan, int value)
{
    if (chan < 0 || chan > 15) return;
    int on = (value >= 64) ? 1 : 0;
    t->sustain_on[chan] = on;
    if (!on)
    {
        fs_tel_release_cc123_sustained(t, chan);
    }
}

static inline void fs_tel_cc120(fs_telemetry_t *t, int chan)
{
    fs_tel_clear_channel(t, chan);
}

static inline void fs_tel_cc121(fs_telemetry_t *t, int chan)
{
    if (chan < 0 || chan > 15) return;
    t->sustain_on[chan] = 0;
    fs_tel_release_cc123_sustained(t, chan);
}

static inline void fs_tel_cc123(fs_telemetry_t *t, int chan)
{
    if (chan < 0 || chan > 15) return;
    if (!t->sustain_on[chan])
    {
        fs_tel_clear_channel(t, chan);
        return;
    }
    for (int w = 0; w < 4; w++)
    {
        t->cc123_sustained_notes[chan][w] |= t->active_notes[chan][w];
    }
    memset(t->note_counts[chan], 0, sizeof(t->note_counts[chan]));
}

#endif /* SYNTHDECK_FLUIDSYNTH_TELEMETRY_H */
