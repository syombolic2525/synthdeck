#include <assert.h>
#include <stdio.h>
#include "fluidsynth_telemetry.h"

static int bit_set(const fs_telemetry_t *t, int ch, int key)
{
    return (t->active_notes[ch][key >> 5] & (1u << (key & 31))) != 0;
}

static void test_cc64_on_note_held_cc123_then_cc64_off(void)
{
    fs_telemetry_t t;
    fs_tel_reset_all(&t);

    /* CC64 ON -> Note On 60 & 64 (held) -> CC123 -> stays lit while pedal down */
    fs_tel_cc64(&t, 0, 127);
    fs_tel_note_on(&t, 0, 60);
    fs_tel_note_on(&t, 0, 64);
    assert(t.chan_voices[0] == 2);
    assert(bit_set(&t, 0, 60) && bit_set(&t, 0, 64));

    fs_tel_cc123(&t, 0);
    assert(t.sustain_on[0] == 1);
    assert(t.chan_voices[0] == 2);
    assert(bit_set(&t, 0, 60) && bit_set(&t, 0, 64));

    /* Pedal OFF -> sustained voices released, UI telemetry MUST drop to 0 */
    fs_tel_cc64(&t, 0, 0);
    assert(t.sustain_on[0] == 0);
    assert(t.chan_voices[0] == 0);
    assert(!bit_set(&t, 0, 60) && !bit_set(&t, 0, 64));
    assert(t.cc123_sustained_notes[0][1] == 0 && t.cc123_sustained_notes[0][2] == 0);
}

static void test_cc64_on_cc123_then_repress_then_cc64_off(void)
{
    fs_telemetry_t t;
    fs_tel_reset_all(&t);

    fs_tel_cc64(&t, 1, 127);
    fs_tel_note_on(&t, 1, 60);
    fs_tel_note_on(&t, 1, 64);
    fs_tel_cc123(&t, 1);

    /* Re-press key 60 while pedal is still down */
    fs_tel_note_on(&t, 1, 60);
    fs_tel_cc64(&t, 1, 0);

    /* Key 64 clears on pedal release, but re-pressed key 60 stays lit */
    assert(t.chan_voices[1] == 1);
    assert(bit_set(&t, 1, 60));
    assert(!bit_set(&t, 1, 64));

    /* Releasing key 60 clears it */
    fs_tel_note_off(&t, 1, 60);
    assert(t.chan_voices[1] == 0);
    assert(!bit_set(&t, 1, 60));
}

static void test_cc64_on_cc123_then_cc121_reset_all_controllers(void)
{
    fs_telemetry_t t;
    fs_tel_reset_all(&t);

    fs_tel_cc64(&t, 2, 127);
    fs_tel_note_on(&t, 2, 72);
    fs_tel_cc123(&t, 2);
    assert(t.chan_voices[2] == 1);

    /* CC121 resets sustain to 0 and must clear CC123-sustained notes */
    fs_tel_cc121(&t, 2);
    assert(t.sustain_on[2] == 0);
    assert(t.chan_voices[2] == 0);
    assert(!bit_set(&t, 2, 72));
}

static void test_cc64_off_cc123_clears_immediately(void)
{
    fs_telemetry_t t;
    fs_tel_reset_all(&t);

    fs_tel_note_on(&t, 3, 48);
    assert(t.chan_voices[3] == 1);
    fs_tel_cc123(&t, 3);
    assert(t.chan_voices[3] == 0);
    assert(!bit_set(&t, 3, 48));
}

static void test_cc120_all_sound_off_clears_even_under_sustain(void)
{
    fs_telemetry_t t;
    fs_tel_reset_all(&t);

    fs_tel_cc64(&t, 4, 127);
    fs_tel_note_on(&t, 4, 67);
    fs_tel_cc123(&t, 4);
    assert(t.chan_voices[4] == 1);

    fs_tel_cc120(&t, 4);
    assert(t.chan_voices[4] == 0);
    assert(!bit_set(&t, 4, 67));
    assert(t.cc123_sustained_notes[4][2] == 0);
}

static void test_seek_stop_next_song_reset_all_clears_everything(void)
{
    fs_telemetry_t t;
    fs_tel_reset_all(&t);

    fs_tel_cc64(&t, 0, 127);
    fs_tel_note_on(&t, 0, 60);
    fs_tel_cc123(&t, 0);
    fs_tel_note_on(&t, 9, 36);

    /* Explicit app silence / seek / stop / open next song */
    fs_tel_reset_all(&t);
    for (int ch = 0; ch < 16; ch++)
    {
        assert(t.sustain_on[ch] == 0);
        assert(t.chan_voices[ch] == 0);
        for (int w = 0; w < 4; w++)
        {
            assert(t.active_notes[ch][w] == 0);
            assert(t.cc123_sustained_notes[ch][w] == 0);
        }
    }
}

int main(void)
{
    test_cc64_on_note_held_cc123_then_cc64_off();
    test_cc64_on_cc123_then_repress_then_cc64_off();
    test_cc64_on_cc123_then_cc121_reset_all_controllers();
    test_cc64_off_cc123_clears_immediately();
    test_cc120_all_sound_off_clears_even_under_sustain();
    test_seek_stop_next_song_reset_all_clears_everything();
    printf("ALL 6 NATIVE TELEMETRY TESTS PASSED\n");
    return 0;
}
