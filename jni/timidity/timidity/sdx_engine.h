/*
 * SynthDeck Extended CFG (#sdx) — Living Stateful CFG Engine v3.2
 *
 * Transparent, Stereo-Coherent, Balance-Preserving Musical Stage & Articulation Engine.
 * Backward-compatible with upstream TiMidity++: all directives live inside
 * "#sdx ..." comment lines that standard TiMidity++ ignores.
 *
 * Zero heap allocations on the audio render path.
 */
#ifndef TIMIDITY_SDX_ENGINE_H
#define TIMIDITY_SDX_ENGINE_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define SDX_FLAG_LIVING   (1u << 0)

enum {
	SDX_SCOPE_SMART = 0,  /* Instrument/drum-family aware (default) */
	SDX_SCOPE_DRUMS = 1,  /* Fatigue/L-R alternation on drums only */
	SDX_SCOPE_ALL   = 2   /* Full fatigue across all channels */
};

enum {
	SDX_PRESET_OFF       = 0,
	SDX_PRESET_NATURAL   = 1, /* Studio Natural (recommended balanced stage) */
	SDX_PRESET_BAND      = 2, /* Wide Stage & Live Band (kit pan + guitar strum) */
	SDX_PRESET_ORCHESTRA = 3, /* Concert Hall (wide seating, legato & dynamics) */
	SDX_PRESET_CLARITY   = 4, /* Transparent Mix (stage separation + 220Hz mud carve) */
	SDX_PRESET_CUSTOM    = 5
};

typedef struct {
	uint8_t flags;
	uint8_t scope;          /* SDX_SCOPE_* */
	uint8_t stage_pct;      /* 0..100 musical stereo stage, kit pan, piano pitch pan, chord fan */
	uint8_t fatigue_pct;    /* 0..100 tempo-adaptive anti-machine-gun */
	uint16_t recover_ms;    /* 0 = tempo-adaptive, or 40..5000 fixed */
	uint8_t hand_alt_pct;   /* 0..100 loudness-neutral L/R stick & picking */
	uint8_t groove_pct;     /* 0..100 chord micro-strum, ensemble spread & legato */
	uint8_t dynamics_pct;   /* 0..100 pp silk warmth & ff acoustic presence sparkle */
	uint8_t density_pct;    /* 0..100 EQ-only 220Hz mud carve (zero velocity duck) */
	uint8_t density_thresh; /* 2..64 distinct active notes threshold */
	uint8_t lead_protect;   /* 0 or 1: center-anchor lead & mono-lock bass/kick */
} SdxPatchSpec;

typedef struct {
	uint8_t active;
	/* Bounded high-shelf (~3.8-5.0kHz): sparkle (+) or gentle silk warm (-) */
	int32_t hi_lp_z;
	int32_t hi_alpha_q15;
	int32_t hi_shelf_q15;       /* current Q15 in [-11500, +10500] (~ -3.5dB .. +2.5dB) */
	int32_t hi_target_q15;      /* sustain target Q15 */
	int32_t hi_glide_shift;
	int32_t block_countdown;
	/* Unconditionally stable 1-pole low-shelf mud trim (~220Hz) */
	int32_t mud_lp_z;
	int32_t mud_alpha_q15;
	int32_t mud_cut_q15;        /* 0 = off, up to 13200 (~ -4.4 dB low-mid trim) */
	/* Zero-click micro-attack / legato smoothing ramp */
	int32_t attack_pos;
	int32_t attack_total;
} SdxVoiceState;

/* Config & playback lifecycle */
void sdx_reset_config(void);
void sdx_reset_playback(void);

/* Parse a "#sdx ..." directive body (after "#sdx"). */
int sdx_parse_cfg_line(const char *line, void *cur_bank_ptr, int is_drum);

/* Live UI override (atomic snapshot, safe during playback) */
void sdx_set_live_override(int enabled, int preset_id, int scope,
                           int stage_pct, int fatigue_pct, int hand_alt_pct,
                           int groove_pct, int dynamics_pct,
                           int density_pct, int lead_protect);

/* Fast query */
int sdx_is_any_active(void);

/* Per-note living-CFG setup in start_note().
 * event_id is shared by all layers of one Note On, independent of the MIDI off queue.
 * ch_pan is the MIDI channel CC10 pan (0..127, 64=center), distinct from stereo sample->panning. */
void sdx_on_voice_start(SdxVoiceState *vs,
                        const SdxPatchSpec *patch_spec,
                        uint32_t event_id, int ch, int note, int program,
                        int is_drum, int sustain_pedal, int ch_pan,
                        int output_rate, int32_t current_sample,
                        int active_notes,
                        uint8_t *io_velocity,
                        int32_t *io_orig_freq,
                        int *io_panning,
                        int *io_delay_samples);

/* Per-voice DSP in mix_voice(). Returns 1 if dst was written, 0 if bypassed. */
int sdx_process_voice_samples(SdxVoiceState *vs,
                              int32_t *sp, int32_t *dst,
                              int32_t count, int output_rate,
                              int sample_max);

/* Live telemetry (9 ints):
 * [0] current_fatigue_pct (0..100)
 * [1] fatigue_triggers
 * [2] hand_alt_hits
 * [3] groove_hits
 * [4] mud_carve_hits
 * [5] air_bloom_hits
 * [6] lead_protected_hits
 * [7] detected_lead_ch (0..31, or -1)
 * [8] estimated_bpm (60..220, or 0) */
void sdx_get_telemetry(int out9[9]);

#ifdef __cplusplus
}
#endif

#endif /* TIMIDITY_SDX_ENGINE_H */
