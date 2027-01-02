/*
 * SynthDeck Extended CFG (#sdx) — Living Stateful CFG Engine v3.2
 *
 * Musical Stage Seating + Vivid, Balance-Preserving Articulation:
 *   - Dedicated Musical Stage & Panning engine (stage_pct):
 *       * Real drummer's-perspective drum kit stereo map (tom fill sweep L->R,
 *         hi-hat vs ride separation, crash L/R, percussion spread; kick centered!)
 *       * Concert grand piano / harp pitch-to-pan stereo imaging
 *       * Stable ensemble seating for accompaniment channels + 3D chord fan-out
 *       * Respects intentional hard-panned MIDI tracks; keeps kick, bass & lead anchored
 *   - Stereo/multi-layer Note On coherence (zero self-fatigue on stereo SF2s!)
 *   - Bounded high-shelf (-3.5 dB .. +2.5 dB) — highs stay open & sparkling!
 *   - Zero accompaniment velocity ducking & loudness-neutral L/R stick groove
 *   - Clean 220 Hz low-shelf mud trim (max -4.4 dB) on dense chord pads only
 */
#ifdef HAVE_CONFIG_H
#include "config.h"
#endif

#include <ctype.h>
#include <stdatomic.h>
#include <math.h>
#include <stdlib.h>
#include <string.h>

#ifdef SDX_HOST_STANDALONE
#include "sdx_host_stubs.h"
#else
#include "timidity.h"
#include "common.h"
#include "instrum.h"
#endif
#include "sdx_engine.h"

#define SDX_MAX_CH 32
#define SDX_MAX_NOTE 128

enum {
	SDX_DRUM_KICK   = 0,
	SDX_DRUM_SNARE  = 1,
	SDX_DRUM_CYMBAL = 2,
	SDX_DRUM_TOM    = 3,
	SDX_DRUM_OTHER  = 4
};

enum {
	SDX_INST_BASS     = 0,
	SDX_INST_PIANO    = 1,
	SDX_INST_GUITAR   = 2,
	SDX_INST_BOW_WIND = 3,
	SDX_INST_PAD      = 4
};

typedef struct {
	uint8_t enabled:1, scope:2, lead_protect:1;
	uint8_t preset_id;
	uint8_t stage_pct;
	uint8_t fatigue_pct;
	uint8_t hand_alt_pct;
	uint8_t groove_pct;
	uint8_t dynamics_pct;
	uint8_t density_pct;
} SdxLiveOverride;

typedef struct {
	float vesicle;
	int32_t last_sample;
	uint32_t hit_count;
	uint8_t hand_phase;
	uint8_t seen;
} SdxSynapseSlot;

typedef struct {
	float activity;
	float avg_note;
	float avg_vel;
	float chord_ema;
	int32_t last_sample;
	int32_t chord_start_sample;
	int last_note;
	int last_vel;
	int last_program;
	int chord_count;
	int seat_order;         /* stable seat index assigned on first appearance */
	uint8_t strum_dir;
	uint8_t seen;
} SdxChannelTracker;

typedef struct {
	int valid;
	uint32_t event_id;
	int ch;
	int note;
	int32_t sample_time;
	float vel_scale;
	double freq_mult;
	int pan_delta;
	int delay_add;
	SdxVoiceState voice_template;
} SdxCachedNoteDecision;

static SdxPatchSpec s_cfg_default;
static int s_cfg_has_any = 0;

/* One lock-free snapshot per note. Never mix fields from two UI updates. */
_Static_assert(sizeof(SdxLiveOverride) == 8, "SDX live settings must fit one atomic word");
static _Atomic(SdxLiveOverride) s_live;

static SdxSynapseSlot s_synapse[SDX_MAX_CH][SDX_MAX_NOTE];
static SdxChannelTracker s_ch_track[SDX_MAX_CH];
static SdxCachedNoteDecision s_last_note;
static int s_next_seat_order = 0;
static int s_lead_ch = -1;
static float s_lead_score = 0.0f;

static int32_t s_pulse_last_sample = 0;
static uint8_t s_pulse_seen = 0;
static float s_beat_ms = 500.0f;
static int s_pulse_lock_count = 0;

static _Atomic int s_tel_fatigue_pct = 0;
static _Atomic int s_tel_fatigue_triggers = 0;
static _Atomic int s_tel_hand_alt_hits = 0;
static _Atomic int s_tel_groove_hits = 0;
static _Atomic int s_tel_mud_carve_hits = 0;
static _Atomic int s_tel_air_bloom_hits = 0;
static _Atomic int s_tel_lead_protected_hits = 0;
static _Atomic int s_tel_detected_lead_ch = -1;
static _Atomic int s_tel_estimated_bpm = 0;

static uint32_t sdx_hash32(uint32_t x)
{
	x ^= x << 13;
	x ^= x >> 17;
	x ^= x << 5;
	return x;
}

static int sdx_clampi(int v, int lo, int hi)
{
	if (v < lo) return lo;
	if (v > hi) return hi;
	return v;
}

static float sdx_clampf(float v, float lo, float hi)
{
	if (v < lo) return lo;
	if (v > hi) return hi;
	return v;
}

static int32_t sdx_hz_to_alpha_q15(float fc_hz, int output_rate)
{
	float fs = (output_rate >= 8000) ? (float)output_rate : 44100.0f;
	if (fc_hz <= 0.0f || fc_hz >= fs * 0.44f)
		return 32768;
	{
		float w = 6.2831853f * fc_hz / fs;
		float a = 1.0f - expf(-w);
		int q = (int)(a * 32768.0f + 0.5f);
		return (int32_t)sdx_clampi(q, 256, 32768);
	}
}

static int sdx_classify_drum(int note)
{
	switch (note) {
	case 35: case 36:
		return SDX_DRUM_KICK;
	case 37: case 38: case 39: case 40:
		return SDX_DRUM_SNARE;
	case 42: case 44: case 46:
	case 51: case 53: case 54: case 59:
	case 69: case 70: case 82:
		return SDX_DRUM_CYMBAL;
	case 41: case 43: case 45: case 47: case 48: case 50:
	case 60: case 61: case 62: case 63: case 64: case 65:
	case 66: case 67: case 68:
		return SDX_DRUM_TOM;
	default:
		return SDX_DRUM_OTHER;
	}
}

/* Real drummer's-perspective kit pan offset (-30 .. +30 at stage=100%) */
static float sdx_drum_kit_pan_offset(int note)
{
	switch (note) {
	case 35: case 36: return 0.0f;    /* Kick: rock-solid center */
	case 37: case 38: case 39: case 40: return -3.0f; /* Snare: subtle near-center */
	case 42: case 44: case 46: return -19.0f; /* Hi-Hat: left-of-center */
	case 51: case 53: case 59: return +21.0f; /* Ride: right-of-center */
	case 50: return -22.0f; /* High Tom */
	case 48: return -14.0f; /* Hi-Mid Tom */
	case 47: return -4.0f;  /* Low-Mid Tom */
	case 45: return +8.0f;  /* Low Tom */
	case 43: return +18.0f; /* High Floor Tom */
	case 41: return +25.0f; /* Low Floor Tom */
	case 49: case 55: return -26.0f; /* Crash 1 / Splash: Left */
	case 57: case 52: return +26.0f; /* Crash 2 / China: Right */
	case 54: case 70: case 82: return +17.0f; /* Tambourine / Maracas / Shaker */
	case 56: case 69: return -16.0f; /* Cowbell / Cabasa */
	default:
		if (note >= 60 && note <= 81) {
			/* Hand drums & Latin percussion spread organically L/R */
			return ((note & 1) ? 1.0f : -1.0f) * (14.0f + (float)((note * 5) % 12));
		}
		return 0.0f;
	}
}

static int sdx_classify_inst(int program, int note)
{
	(void)note;
	if ((program >= 32 && program <= 39) || program == 43 || program == 58)
		return SDX_INST_BASS;
	if ((program >= 24 && program <= 31) || program == 45 || program == 46
	    || (program >= 104 && program <= 107))
		return SDX_INST_GUITAR;
	if (program >= 0 && program <= 15)
		return SDX_INST_PIANO;
	if ((program >= 40 && program <= 43) || (program >= 56 && program <= 79))
		return SDX_INST_BOW_WIND;
	return SDX_INST_PAD;
}

static int sdx_is_lead_program(int program)
{
	if (program >= 80 && program <= 87) return 1;
	if (program >= 64 && program <= 79) return 1;
	if (program >= 56 && program <= 59) return 1;
	if (program == 40 || program == 41 || program == 52 || program == 53 || program == 54)
		return 1;
	return 0;
}

static void sdx_apply_preset_to_spec(int preset_id, SdxPatchSpec *spec)
{
	memset(spec, 0, sizeof(*spec));
	spec->lead_protect = 1;
	spec->density_thresh = 9;

	switch (preset_id) {
	case SDX_PRESET_NATURAL:
		spec->flags = SDX_FLAG_LIVING;
		spec->scope = SDX_SCOPE_SMART;
		spec->stage_pct = 65;
		spec->fatigue_pct = 60;
		spec->hand_alt_pct = 70;
		spec->groove_pct = 60;
		spec->dynamics_pct = 65;
		spec->density_pct = 60;
		spec->density_thresh = 9;
		spec->lead_protect = 1;
		break;
	case SDX_PRESET_BAND:
		spec->flags = SDX_FLAG_LIVING;
		spec->scope = SDX_SCOPE_SMART;
		spec->stage_pct = 85;
		spec->fatigue_pct = 75;
		spec->hand_alt_pct = 85;
		spec->groove_pct = 75;
		spec->dynamics_pct = 65;
		spec->density_pct = 50;
		spec->density_thresh = 10;
		spec->lead_protect = 1;
		break;
	case SDX_PRESET_ORCHESTRA:
		spec->flags = SDX_FLAG_LIVING;
		spec->scope = SDX_SCOPE_SMART;
		spec->stage_pct = 90;
		spec->fatigue_pct = 40;
		spec->hand_alt_pct = 45;
		spec->groove_pct = 80;
		spec->dynamics_pct = 80;
		spec->density_pct = 75;
		spec->density_thresh = 8;
		spec->lead_protect = 1;
		break;
	case SDX_PRESET_CLARITY:
		spec->flags = SDX_FLAG_LIVING;
		spec->scope = SDX_SCOPE_DRUMS;
		spec->stage_pct = 75;
		spec->fatigue_pct = 30;
		spec->hand_alt_pct = 40;
		spec->groove_pct = 35;
		spec->dynamics_pct = 55;
		spec->density_pct = 80;
		spec->density_thresh = 8;
		spec->lead_protect = 1;
		break;
	default:
		break;
	}
}

void sdx_reset_config(void)
{
	memset(&s_cfg_default, 0, sizeof(s_cfg_default));
	s_cfg_default.lead_protect = 1;
	s_cfg_has_any = 0;
}

void sdx_reset_playback(void)
{
	int c, n;
	for (c = 0; c < SDX_MAX_CH; c++) {
		for (n = 0; n < SDX_MAX_NOTE; n++) {
			s_synapse[c][n].vesicle = 1.0f;
			s_synapse[c][n].last_sample = 0;
			s_synapse[c][n].hit_count = 0;
			s_synapse[c][n].hand_phase = 0;
			s_synapse[c][n].seen = 0;
		}
		memset(&s_ch_track[c], 0, sizeof(s_ch_track[c]));
		s_ch_track[c].last_note = -1;
		s_ch_track[c].seat_order = -1;
	}
	memset(&s_last_note, 0, sizeof(s_last_note));
	s_next_seat_order = 0;
	s_lead_ch = -1;
	s_lead_score = 0.0f;
	s_pulse_last_sample = 0;
	s_pulse_seen = 0;
	s_beat_ms = 500.0f;
	s_pulse_lock_count = 0;
	s_tel_fatigue_pct = 0;
	s_tel_fatigue_triggers = 0;
	s_tel_hand_alt_hits = 0;
	s_tel_groove_hits = 0;
	s_tel_mud_carve_hits = 0;
	s_tel_air_bloom_hits = 0;
	s_tel_lead_protected_hits = 0;
	s_tel_detected_lead_ch = -1;
	s_tel_estimated_bpm = 0;
}

static int sdx_strcasecmp(const char *a, const char *b)
{
	while (*a && *b) {
		int ca = tolower((unsigned char)*a);
		int cb = tolower((unsigned char)*b);
		if (ca != cb) return ca - cb;
		a++;
		b++;
	}
	return tolower((unsigned char)*a) - tolower((unsigned char)*b);
}

static int sdx_parse_scope(const char *val)
{
	if (!val) return SDX_SCOPE_SMART;
	if (!sdx_strcasecmp(val, "drums") || !sdx_strcasecmp(val, "drum")) return SDX_SCOPE_DRUMS;
	if (!sdx_strcasecmp(val, "all")) return SDX_SCOPE_ALL;
	return SDX_SCOPE_SMART;
}

static int sdx_parse_preset_name(const char *val)
{
	if (!val) return SDX_PRESET_OFF;
	if (!sdx_strcasecmp(val, "natural") || !sdx_strcasecmp(val, "living") || !sdx_strcasecmp(val, "human"))
		return SDX_PRESET_NATURAL;
	if (!sdx_strcasecmp(val, "band") || !sdx_strcasecmp(val, "drums") || !sdx_strcasecmp(val, "drum"))
		return SDX_PRESET_BAND;
	if (!sdx_strcasecmp(val, "orchestra") || !sdx_strcasecmp(val, "orch"))
		return SDX_PRESET_ORCHESTRA;
	if (!sdx_strcasecmp(val, "clarity") || !sdx_strcasecmp(val, "clear") || !sdx_strcasecmp(val, "mix"))
		return SDX_PRESET_CLARITY;
	return SDX_PRESET_OFF;
}

static void sdx_apply_kv(SdxPatchSpec *spec, const char *tok)
{
	const char *eq = strchr(tok, '=');
	char key[32];
	size_t klen;
	const char *val;
	if (!eq || eq == tok)
		return;
	klen = (size_t)(eq - tok);
	if (klen >= sizeof(key)) klen = sizeof(key) - 1;
	memcpy(key, tok, klen);
	key[klen] = '\0';
	val = eq + 1;

	if (!sdx_strcasecmp(key, "scope")) {
		spec->scope = (uint8_t)sdx_parse_scope(val);
		spec->flags |= SDX_FLAG_LIVING;
	} else if (!sdx_strcasecmp(key, "stage") || !sdx_strcasecmp(key, "pan") || !sdx_strcasecmp(key, "width")) {
		spec->stage_pct = (uint8_t)sdx_clampi(atoi(val), 0, 100);
		if (spec->stage_pct > 0) spec->flags |= SDX_FLAG_LIVING;
	} else if (!sdx_strcasecmp(key, "fatigue")) {
		spec->fatigue_pct = (uint8_t)sdx_clampi(atoi(val), 0, 100);
		if (spec->fatigue_pct > 0) spec->flags |= SDX_FLAG_LIVING;
	} else if (!sdx_strcasecmp(key, "recover_ms")) {
		int r = atoi(val);
		spec->recover_ms = (r <= 0) ? 0 : (uint16_t)sdx_clampi(r, 40, 5000);
		spec->flags |= SDX_FLAG_LIVING;
	} else if (!sdx_strcasecmp(key, "hand") || !sdx_strcasecmp(key, "hand_alt")) {
		spec->hand_alt_pct = (uint8_t)sdx_clampi(atoi(val), 0, 100);
		if (spec->hand_alt_pct > 0) spec->flags |= SDX_FLAG_LIVING;
	} else if (!sdx_strcasecmp(key, "groove") || !sdx_strcasecmp(key, "strum")) {
		spec->groove_pct = (uint8_t)sdx_clampi(atoi(val), 0, 100);
		if (spec->groove_pct > 0) spec->flags |= SDX_FLAG_LIVING;
	} else if (!sdx_strcasecmp(key, "dynamics") || !sdx_strcasecmp(key, "vel_tone") || !sdx_strcasecmp(key, "tone")) {
		spec->dynamics_pct = (uint8_t)sdx_clampi(atoi(val), 0, 100);
		if (spec->dynamics_pct > 0) spec->flags |= SDX_FLAG_LIVING;
	} else if (!sdx_strcasecmp(key, "density")) {
		spec->density_pct = (uint8_t)sdx_clampi(atoi(val), 0, 100);
		if (spec->density_pct > 0) spec->flags |= SDX_FLAG_LIVING;
	} else if (!sdx_strcasecmp(key, "density_thresh")) {
		spec->density_thresh = (uint8_t)sdx_clampi(atoi(val), 2, 64);
		spec->flags |= SDX_FLAG_LIVING;
	} else if (!sdx_strcasecmp(key, "lead_protect")) {
		spec->lead_protect = (uint8_t)(atoi(val) != 0 ? 1 : 0);
		spec->flags |= SDX_FLAG_LIVING;
	}
}

int sdx_parse_cfg_line(const char *line, void *cur_bank_ptr, int is_drum)
{
	char buf[512];
	char *toks[32];
	int ntok = 0;
	char *p;
	int i;
	(void)is_drum;

	if (!line)
		return 0;
	strncpy(buf, line, sizeof(buf) - 1);
	buf[sizeof(buf) - 1] = '\0';

	for (p = buf; *p; p++) {
		if (*p == '#' || *p == '\r' || *p == '\n') {
			*p = '\0';
			break;
		}
	}

	p = buf;
	while (*p && ntok < 32) {
		while (*p && isspace((unsigned char)*p)) p++;
		if (!*p) break;
		toks[ntok++] = p;
		while (*p && !isspace((unsigned char)*p)) p++;
		if (*p) *p++ = '\0';
	}
	if (ntok < 2)
		return 0;

	if (!sdx_strcasecmp(toks[0], "preset")) {
		int pid = sdx_parse_preset_name(toks[1]);
		sdx_apply_preset_to_spec(pid, &s_cfg_default);
		if (pid != SDX_PRESET_OFF)
			s_cfg_has_any = 1;
		return 1;
	}

	if (!sdx_strcasecmp(toks[0], "default")) {
		for (i = 1; i < ntok; i++)
			sdx_apply_kv(&s_cfg_default, toks[i]);
		if (s_cfg_default.flags)
			s_cfg_has_any = 1;
		return 1;
	}

	if (!sdx_strcasecmp(toks[0], "patch") && cur_bank_ptr != NULL && ntok >= 3) {
		ToneBank *bank = (ToneBank *)cur_bank_ptr;
		if (!sdx_strcasecmp(toks[1], "all")) {
			SdxPatchSpec tmp;
			memset(&tmp, 0, sizeof(tmp));
			tmp.lead_protect = 1;
			for (i = 2; i < ntok; i++)
				sdx_apply_kv(&tmp, toks[i]);
			if (tmp.flags) {
				int prog;
				for (prog = 0; prog < 128; prog++)
					bank->tone[prog].sdx = tmp;
				s_cfg_has_any = 1;
			}
			return 1;
		} else {
			int prog = atoi(toks[1]);
			if (prog >= 0 && prog < 128) {
				if (!(bank->tone[prog].sdx.flags & SDX_FLAG_LIVING))
					bank->tone[prog].sdx.lead_protect = 1;
				for (i = 2; i < ntok; i++)
					sdx_apply_kv(&bank->tone[prog].sdx, toks[i]);
				if (bank->tone[prog].sdx.flags)
					s_cfg_has_any = 1;
				return 1;
			}
		}
	}

	return 0;
}

void sdx_set_live_override(int enabled, int preset_id, int scope,
                           int stage_pct, int fatigue_pct, int hand_alt_pct,
                           int groove_pct, int dynamics_pct,
                           int density_pct, int lead_protect)
{
	SdxLiveOverride next = {0};
	next.enabled = enabled != 0;
	next.preset_id = sdx_clampi(preset_id, SDX_PRESET_OFF, SDX_PRESET_CUSTOM);
	next.scope = sdx_clampi(scope, SDX_SCOPE_SMART, SDX_SCOPE_ALL);
	next.stage_pct = sdx_clampi(stage_pct, 0, 100);
	next.fatigue_pct = sdx_clampi(fatigue_pct, 0, 100);
	next.hand_alt_pct = sdx_clampi(hand_alt_pct, 0, 100);
	next.groove_pct = sdx_clampi(groove_pct, 0, 100);
	next.dynamics_pct = sdx_clampi(dynamics_pct, 0, 100);
	next.density_pct = sdx_clampi(density_pct, 0, 100);
	next.lead_protect = lead_protect ? 1 : 0;
	atomic_store_explicit(&s_live, next, memory_order_relaxed);
}

int sdx_is_any_active(void)
{
	SdxLiveOverride live = atomic_load_explicit(&s_live, memory_order_relaxed);
	return live.enabled || s_cfg_has_any;
}

static void sdx_merge_spec(SdxPatchSpec *out, const SdxPatchSpec *patch_spec, SdxLiveOverride live)
{
	memset(out, 0, sizeof(*out));
	out->lead_protect = 1;
	out->density_thresh = 9;

	if (live.enabled) {
		out->scope = (uint8_t)live.scope;
		out->stage_pct = (uint8_t)live.stage_pct;
		out->fatigue_pct = (uint8_t)live.fatigue_pct;
		out->hand_alt_pct = (uint8_t)live.hand_alt_pct;
		out->groove_pct = (uint8_t)live.groove_pct;
		out->dynamics_pct = (uint8_t)live.dynamics_pct;
		out->density_pct = (uint8_t)live.density_pct;
		out->lead_protect = (uint8_t)live.lead_protect;
		if (live.preset_id == SDX_PRESET_BAND) {
			out->density_thresh = 10;
		} else if (live.preset_id == SDX_PRESET_ORCHESTRA || live.preset_id == SDX_PRESET_CLARITY) {
			out->density_thresh = 8;
		}
		if (out->stage_pct > 0 || out->fatigue_pct > 0 || out->hand_alt_pct > 0
		    || out->groove_pct > 0 || out->dynamics_pct > 0 || out->density_pct > 0)
			out->flags |= SDX_FLAG_LIVING;
		return;
	}

	if (s_cfg_default.flags)
		*out = s_cfg_default;

	if (patch_spec && (patch_spec->flags & SDX_FLAG_LIVING)) {
		out->scope = patch_spec->scope;
		if (patch_spec->stage_pct > 0) out->stage_pct = patch_spec->stage_pct;
		if (patch_spec->fatigue_pct > 0) out->fatigue_pct = patch_spec->fatigue_pct;
		if (patch_spec->recover_ms > 0) out->recover_ms = patch_spec->recover_ms;
		if (patch_spec->hand_alt_pct > 0) out->hand_alt_pct = patch_spec->hand_alt_pct;
		if (patch_spec->groove_pct > 0) out->groove_pct = patch_spec->groove_pct;
		if (patch_spec->dynamics_pct > 0) out->dynamics_pct = patch_spec->dynamics_pct;
		if (patch_spec->density_pct > 0) out->density_pct = patch_spec->density_pct;
		if (patch_spec->density_thresh > 0) out->density_thresh = patch_spec->density_thresh;
		out->lead_protect = patch_spec->lead_protect;
		out->flags |= SDX_FLAG_LIVING;
	}
}

static void sdx_update_tempo_pulse(int output_rate, int32_t current_sample)
{
	if (s_pulse_seen) {
		int64_t ds = (int64_t)current_sample - s_pulse_last_sample;
		if (ds > 0 && ds < output_rate * 3) {
			float dt_ms = (float)ds * 1000.0f / (float)output_rate;
			while (dt_ms > 0.0f && dt_ms < 280.0f) dt_ms *= 2.0f;
			while (dt_ms > 780.0f) dt_ms *= 0.5f;
			if (dt_ms >= 280.0f && dt_ms <= 780.0f) {
				s_beat_ms = s_beat_ms * 0.86f + dt_ms * 0.14f;
				if (s_pulse_lock_count < 64) s_pulse_lock_count++;
				if (s_pulse_lock_count >= 3) {
					int bpm = (int)(60000.0f / s_beat_ms + 0.5f);
					s_tel_estimated_bpm = sdx_clampi(bpm, 60, 220);
				}
			}
		} else if (ds < 0 || ds > output_rate * 8) {
			s_pulse_lock_count = 0;
		}
	}
	s_pulse_last_sample = current_sample;
	s_pulse_seen = 1;
}

static void sdx_update_channel_context(int ch, int note, int program, int velocity,
                                       int output_rate, int32_t current_sample,
                                       int *out_chord_rank, int *out_is_legato,
                                       float *out_chord_ema, int *out_seat_order)
{
	SdxChannelTracker *ct;
	float dt_s = 10.0f;
	float score;
	int chord_rank = 0;
	int is_legato = 0;

	if (out_chord_rank) *out_chord_rank = 0;
	if (out_is_legato) *out_is_legato = 0;
	if (out_chord_ema) *out_chord_ema = 0.0f;
	if (out_seat_order) *out_seat_order = 0;

	if (ch < 0 || ch >= SDX_MAX_CH) return;
	ct = &s_ch_track[ch];

	if (ct->seat_order < 0) {
		ct->seat_order = s_next_seat_order++;
	}

	if (ct->seen) {
		int64_t ds = (int64_t)current_sample - ct->last_sample;
		if (ds < 0 || ds > output_rate * 20) {
			ct->activity = 1.0f;
			ct->avg_note = (float)note;
			ct->avg_vel = (float)velocity;
			ct->chord_ema = 0.0f;
			ct->chord_count = 0;
			ct->chord_start_sample = current_sample;
		} else {
			dt_s = (float)ds / (float)output_rate;
			ct->activity = ct->activity * expf(-dt_s / 2.6f) + 1.0f;
			if (ct->activity > 16.0f) ct->activity = 16.0f;
			ct->avg_note = ct->avg_note * 0.80f + (float)note * 0.20f;
			ct->avg_vel = ct->avg_vel * 0.80f + (float)velocity * 0.20f;

			{
				int64_t dchord = (int64_t)current_sample - ct->chord_start_sample;
				float dchord_ms = (float)dchord * 1000.0f / (float)output_rate;
				if (dchord >= 0 && dchord_ms <= 14.0f && note != ct->last_note) {
					ct->chord_count++;
					if (ct->chord_count > 6) ct->chord_count = 6;
					chord_rank = ct->chord_count;
					ct->chord_ema = ct->chord_ema * 0.72f + 0.28f;
				} else {
					if (ct->chord_count >= 1 && dchord_ms > 14.0f && dchord_ms < s_beat_ms * 1.15f) {
						ct->strum_dir ^= 1u;
					} else if (dchord_ms >= s_beat_ms * 1.15f) {
						ct->strum_dir = 0;
					}
					ct->chord_count = 0;
					ct->chord_start_sample = current_sample;
					if (dt_s >= 0.045f) {
						ct->chord_ema = ct->chord_ema * 0.86f;
					}
					if (dt_s >= 0.045f && dt_s <= 0.42f && note != ct->last_note) {
						int interval = abs(note - ct->last_note);
						if (interval >= 1 && interval <= 5 && velocity <= ct->last_vel + 16) {
							is_legato = 1;
						}
					}
				}
			}
		}
	} else {
		ct->activity = 1.0f;
		ct->avg_note = (float)note;
		ct->avg_vel = (float)velocity;
		ct->chord_ema = 0.0f;
		ct->chord_count = 0;
		ct->chord_start_sample = current_sample;
		ct->seen = 1;
	}
	ct->last_sample = current_sample;
	ct->last_note = note;
	ct->last_vel = velocity;
	ct->last_program = program;

	if (out_chord_rank) *out_chord_rank = chord_rank;
	if (out_is_legato) *out_is_legato = is_legato;
	if (out_chord_ema) *out_chord_ema = ct->chord_ema;
	if (out_seat_order) *out_seat_order = ct->seat_order;

	if (sdx_classify_inst(program, (int)(ct->avg_note + 0.5f)) == SDX_INST_BASS)
		return;
	if (ct->avg_note < 52.0f)
		return;

	{
		float act = sdx_clampf(ct->activity / 5.0f, 0.15f, 1.4f);
		float mono = 1.0f - 0.65f * sdx_clampf(ct->chord_ema, 0.0f, 1.0f);
		float reg_dist = fabsf(ct->avg_note - 70.0f) / 22.0f;
		float reg = sdx_clampf(1.0f - 0.45f * reg_dist, 0.35f, 1.0f);
		float vel_w = 0.55f + 0.45f * (ct->avg_vel / 127.0f);
		float prog_bonus = sdx_is_lead_program(program) ? 1.25f : 1.0f;
		score = act * mono * reg * vel_w * prog_bonus;
	}

	if (s_lead_ch >= 0 && s_lead_ch < SDX_MAX_CH && s_lead_ch != ch) {
		int64_t ids = (int64_t)current_sample - s_ch_track[s_lead_ch].last_sample;
		if (ids < 0 || ids > output_rate * 4) {
			s_lead_score *= 0.4f;
		} else if (ids > output_rate) {
			float idle_s = (float)ids / (float)output_rate;
			s_lead_score *= expf(-idle_s * 0.45f);
		}
	}

	if (s_lead_ch == ch) {
		s_lead_score = score;
		s_tel_detected_lead_ch = ch;
	} else if (s_lead_ch < 0 || score > s_lead_score * 1.18f) {
		s_lead_ch = ch;
		s_lead_score = score;
		s_tel_detected_lead_ch = ch;
	}
}

static void sdx_apply_cached_decision(SdxVoiceState *vs,
                                      const SdxCachedNoteDecision *dec,
                                      uint8_t *io_velocity,
                                      int32_t *io_orig_freq,
                                      int *io_panning,
                                      int *io_delay_samples)
{
	*vs = dec->voice_template;
	vs->hi_lp_z = 0;
	vs->mud_lp_z = 0;
	vs->attack_pos = 0;
	if (io_velocity && *io_velocity > 1 && fabsf(dec->vel_scale - 1.0f) > 0.002f) {
		int nv = (int)((float)(*io_velocity) * dec->vel_scale + 0.5f);
		*io_velocity = (uint8_t)sdx_clampi(nv, 1, 127);
	}
	if (io_orig_freq && *io_orig_freq > 1000 && fabs(dec->freq_mult - 1.0) > 1e-6) {
		int32_t nf = (int32_t)((double)(*io_orig_freq) * dec->freq_mult + 0.5);
		if (nf > 1000) *io_orig_freq = nf;
	}
	if (io_panning && *io_panning >= 0 && *io_panning <= 127 && dec->pan_delta != 0) {
		*io_panning = sdx_clampi(*io_panning + dec->pan_delta, 0, 127);
	}
	if (io_delay_samples && dec->delay_add > 0) {
		*io_delay_samples += dec->delay_add;
	}
}

void sdx_on_voice_start(SdxVoiceState *vs,
                        const SdxPatchSpec *patch_spec,
                        uint32_t event_id, int ch, int note, int program,
                        int is_drum, int sustain_pedal, int ch_pan,
                        int output_rate, int32_t current_sample,
                        int active_notes,
                        uint8_t *io_velocity,
                        int32_t *io_orig_freq,
                        int *io_panning,
                        int *io_delay_samples)
{
	SdxPatchSpec eff;
	float hi_shelf = 0.0f;       /* [-0.34 .. +0.32] -> ~[-3.5 dB .. +2.5 dB] */
	float hi_target = 0.0f;
	float hi_fc_hz = 4600.0f;
	float mud_cut = 0.0f;        /* [0 .. 0.40] -> up to ~-4.4 dB at 220Hz */
	float attack_ms = 0.0f;
	float vel_scale = 1.0f;
	double freq_mult = 1.0;
	int pan_delta = 0;
	int delay_add = 0;
	int glide_shift = 0;
	int vel_in = io_velocity ? (int)(*io_velocity) : 100;
	int drum_cls = is_drum ? sdx_classify_drum(note) : -1;
	int inst_cls = is_drum ? -1 : sdx_classify_inst(program, note);
	int chord_rank = 0;
	int is_legato = 0;
	float chord_ema = 0.0f;
	int seat_order = 0;
	int is_lead = 0;
	int eff_ch_pan = (ch_pan >= 0 && ch_pan <= 127) ? ch_pan : 64;

	memset(vs, 0, sizeof(*vs));

	/* All layers of one Note On use its original decision, even across a UI update. */
	if (s_last_note.valid && s_last_note.event_id == event_id
	    && s_last_note.ch == ch && s_last_note.note == note
	    && s_last_note.sample_time == current_sample) {
		sdx_apply_cached_decision(vs, &s_last_note, io_velocity, io_orig_freq,
		                          io_panning, io_delay_samples);
		return;
	}

	SdxLiveOverride live = atomic_load_explicit(&s_live, memory_order_relaxed);
	if (!live.enabled && !s_cfg_has_any) return;
	sdx_merge_spec(&eff, patch_spec, live);
	if (!(eff.flags & SDX_FLAG_LIVING)) return;
	if (output_rate < 8000) output_rate = 44100;

	if ((is_drum && (drum_cls == SDX_DRUM_KICK || drum_cls == SDX_DRUM_SNARE) && vel_in >= 60)
	    || (!is_drum && inst_cls == SDX_INST_BASS && vel_in >= 75)) {
		sdx_update_tempo_pulse(output_rate, current_sample);
	}

	if (!is_drum) {
		sdx_update_channel_context(ch, note, program, vel_in, output_rate, current_sample,
		                           &chord_rank, &is_legato, &chord_ema, &seat_order);
		is_lead = (eff.lead_protect && ch == s_lead_ch) ? 1 : 0;
	}

	/* --- (0) Musical Stage & Stereo Seating (stage_pct) --- */
	if (eff.stage_pct > 0) {
		float stg = (float)eff.stage_pct * 0.01f;
		/* Taper stage pan cleanly if the MIDI arranger ALREADY hard-panned this channel */
		float dist_from_center = fabsf((float)(eff_ch_pan - 64)) / 64.0f;
		float center_weight = sdx_clampf(1.0f - dist_from_center * 1.15f, 0.15f, 1.0f);

		if (is_drum) {
			/* Real drummer's-perspective kit geometry (Kick stays 0, Toms sweep L->R, Hat vs Ride!) */
			float kit_off = sdx_drum_kit_pan_offset(note) * stg * center_weight;
			pan_delta += (int)(kit_off + (kit_off >= 0.0f ? 0.5f : -0.5f));
		} else if (inst_cls == SDX_INST_BASS) {
			/* Bass stays rock-solid center-anchored (0 shift) */
		} else if (is_lead) {
			/* Gently focus lead slightly toward center if it was only modestly off-center */
			if (eff_ch_pan >= 44 && eff_ch_pan <= 84 && eff_ch_pan != 64) {
				float pull = (float)(64 - eff_ch_pan) * 0.35f * stg;
				pan_delta += (int)(pull + (pull >= 0.0f ? 0.5f : -0.5f));
			}
		} else {
			/* Musical seating + pitch/chord stereo imaging for non-lead accompaniment */
			if (inst_cls == SDX_INST_PIANO) {
				/* Grand piano / mallet stereo keyboard imaging (low=L, high=R) */
				float key_pan = sdx_clampf((float)(note - 60) * 0.75f, -24.0f, 24.0f) * stg * center_weight;
				pan_delta += (int)(key_pan + (key_pan >= 0.0f ? 0.5f : -0.5f));
			} else {
				/* Stable alternating stage seat per accompaniment channel */
				int side = (seat_order & 1) ? 1 : -1;
				float base_seat = (inst_cls == SDX_INST_GUITAR) ? 24.0f
				                : (inst_cls == SDX_INST_BOW_WIND ? 20.0f : 22.0f);
				float seat_off = (float)side * base_seat * stg * center_weight;
				/* Slight inner-tier variation by seat_order so 3+ instruments form a semicircle */
				if ((seat_order / 2) & 1) seat_off *= 0.68f;
				pan_delta += (int)(seat_off + (seat_off >= 0.0f ? 0.5f : -0.5f));
			}

			/* 3D Chord Fan-Out on simultaneous chord notes (blooms wide around centered lead!) */
			if (chord_rank > 0) {
				int fan_dir = (chord_rank & 1) ? 1 : -1;
				float fan_mag = ((inst_cls == SDX_INST_PAD) ? 16.0f : 11.0f)
				                * stg * sdx_clampf((float)chord_rank * 0.45f, 0.45f, 1.0f);
				pan_delta += (int)((float)fan_dir * fan_mag + (fan_dir > 0 ? 0.5f : -0.5f));
			}
		}
	}

	/* --- (1) Vivid, High-Safe Acoustic Velocity Curve --- */
	if (eff.dynamics_pct > 0) {
		float dyn = (float)eff.dynamics_pct * 0.01f;

		/* 1a. Soft passages ONLY (pp: vel < 62): gentle silk warmth above 5kHz */
		if (vel_in < 62) {
			float softness = (float)(62 - vel_in) / 62.0f;
			float cut = -0.26f * dyn * softness * softness;
			hi_shelf += cut;
			hi_target += cut;
		}

		/* 1b. Expressive accents (f..ff: vel >= 96): crisp 3.5kHz+ acoustic brilliance lift! */
		if (vel_in >= 96 && !(is_drum && drum_cls == SDX_DRUM_KICK) && inst_cls != SDX_INST_BASS) {
			float accent = (float)(vel_in - 95) / 32.0f; /* 0..1 */
			float boost = 0.27f * dyn * accent; /* up to ~ +2.1 dB crisp sparkle */
			hi_fc_hz = 3600.0f;
			hi_shelf += boost;
			hi_target += boost * 0.40f; /* transient gleams, sustain settles cleanly */
			if (glide_shift == 0) glide_shift = 7;
			s_tel_air_bloom_hits++;
		}

		/* 1c. Subtle Piano / Guitar tail warmth (onset stays 100% crisp) */
		if (!is_drum && (inst_cls == SDX_INST_PIANO || inst_cls == SDX_INST_GUITAR)) {
			float tail_warm = ((inst_cls == SDX_INST_GUITAR) ? -0.14f : -0.10f) * dyn;
			if (sustain_pedal >= 64) tail_warm *= 0.70f;
			hi_target += tail_warm;
			if (glide_shift == 0) glide_shift = (sustain_pedal >= 64) ? 8 : 7;
		}
	}

	/* --- (2) Chord Micro-Strum, Ensemble Spread & Legato Breath --- */
	if (eff.groove_pct > 0 && !is_drum) {
		float grv = (float)eff.groove_pct * 0.01f;

		if (chord_rank > 0 && io_delay_samples && inst_cls != SDX_INST_BASS) {
			float stagger_ms = 0.0f;
			if (inst_cls == SDX_INST_GUITAR) {
				stagger_ms = (float)chord_rank * (5.0f + 5.0f * grv);
				if (stagger_ms > 28.0f) stagger_ms = 28.0f;
			} else if (inst_cls == SDX_INST_PIANO) {
				stagger_ms = (float)chord_rank * (1.8f + 2.0f * grv);
				if (stagger_ms > 13.0f) stagger_ms = 13.0f;
			} else {
				stagger_ms = (float)chord_rank * (2.4f + 2.4f * grv);
				if (stagger_ms > 16.0f) stagger_ms = 16.0f;
			}
			if (stagger_ms >= 0.8f) {
				delay_add += (int)(stagger_ms * (float)output_rate * 0.001f + 0.5f);
				s_tel_groove_hits++;
			}
		}

		if (is_legato && (inst_cls == SDX_INST_BOW_WIND || is_lead)
		    && inst_cls != SDX_INST_PIANO && inst_cls != SDX_INST_GUITAR) {
			float leg_atk = 2.5f + 4.0f * grv; /* 2.5 - 6.5ms silky legato join */
			if (leg_atk > attack_ms) attack_ms = leg_atk;
			s_tel_groove_hits++;
		}
	}

	/* --- (3) Tempo-Adaptive Synaptic Fatigue & Vivid Loudness-Neutral L/R Groove --- */
	if ((eff.fatigue_pct > 0 || eff.hand_alt_pct > 0)
	    && ch >= 0 && ch < SDX_MAX_CH && note >= 0 && note < SDX_MAX_NOTE) {
		float role_fatigue = 1.0f;
		float role_hand = 1.0f;
		float max_cents = 0.0f;
		float max_pan = 0.0f;
		float rapid_window_ms = sdx_clampf(s_beat_ms * 0.48f, 150.0f, 300.0f);
		int allow_attack_soften = 1;

		if (eff.scope == SDX_SCOPE_DRUMS && !is_drum) {
			role_fatigue = 0.0f;
			role_hand = 0.0f;
		} else if (is_drum) {
			switch (drum_cls) {
			case SDX_DRUM_KICK:
				role_fatigue = 0.65f;
				role_hand = 0.40f;
				max_cents = 1.5f;
				max_pan = 0.0f;
				allow_attack_soften = 0;
				break;
			case SDX_DRUM_SNARE:
				role_fatigue = 1.00f;
				role_hand = 1.00f;
				max_cents = 4.5f;
				max_pan = 5.0f;
				rapid_window_ms = sdx_clampf(s_beat_ms * 0.56f, 170.0f, 320.0f);
				break;
			case SDX_DRUM_CYMBAL:
				role_fatigue = 0.85f;
				role_hand = 1.00f;
				max_cents = 0.0f;
				max_pan = 5.5f;
				rapid_window_ms = sdx_clampf(s_beat_ms * 0.54f, 170.0f, 310.0f);
				break;
			case SDX_DRUM_TOM:
				role_fatigue = 0.80f;
				role_hand = 0.80f;
				max_cents = 3.0f;
				max_pan = 4.0f;
				break;
			default:
				role_fatigue = 0.40f;
				role_hand = 0.35f;
				max_cents = 0.0f;
				max_pan = 2.5f;
				break;
			}
		} else if (eff.scope == SDX_SCOPE_SMART) {
			switch (inst_cls) {
			case SDX_INST_BASS:
				role_fatigue = 0.25f;
				role_hand = 0.25f;
				max_cents = 0.0f;
				max_pan = 0.0f;
				rapid_window_ms = sdx_clampf(s_beat_ms * 0.34f, 100.0f, 180.0f);
				allow_attack_soften = 0;
				break;
			case SDX_INST_GUITAR:
			case SDX_INST_PIANO:
				role_fatigue = 0.55f;
				role_hand = 0.65f;
				max_cents = 2.0f;
				max_pan = 3.0f;
				break;
			default:
				role_fatigue = 0.25f;
				role_hand = 0.20f;
				max_cents = 0.0f;
				max_pan = 2.0f;
				break;
			}
		} else {
			role_fatigue = 0.90f;
			role_hand = 0.80f;
			max_cents = (inst_cls == SDX_INST_BASS) ? 0.0f : 4.0f;
			max_pan = (inst_cls == SDX_INST_BASS) ? 0.0f : 4.0f;
		}

		if (role_fatigue > 0.0f || role_hand > 0.0f) {
			SdxSynapseSlot *slot = &s_synapse[ch][note];
			float f_strength = (float)eff.fatigue_pct * 0.01f * role_fatigue;
			float h_strength = (float)eff.hand_alt_pct * 0.01f * role_hand;
			float recover_ms = (eff.recover_ms > 0)
			                   ? (float)eff.recover_ms
			                   : sdx_clampf(s_beat_ms * 0.65f, 200.0f, 460.0f);
			float drain = 0.14f + 0.22f * f_strength;
			float dt_ms = 9999.0f;
			float fatigue_amt = 0.0f;
			int is_rapid = 0;

			if (slot->seen) {
				int64_t ds = (int64_t)current_sample - slot->last_sample;
				if (ds < 0 || ds > output_rate * 12) {
					slot->vesicle = 1.0f;
					slot->hand_phase = 0;
				} else {
					dt_ms = (float)ds * 1000.0f / (float)output_rate;
					{
						float rec = 1.0f - expf(-dt_ms / recover_ms);
						slot->vesicle += (1.0f - slot->vesicle) * rec;
						if (slot->vesicle > 1.0f) slot->vesicle = 1.0f;
					}
					if (dt_ms <= rapid_window_ms) {
						is_rapid = 1;
						slot->hand_phase ^= 1u;
					} else {
						slot->hand_phase = 0;
					}
				}
			} else {
				slot->vesicle = 1.0f;
				slot->hand_phase = 0;
				slot->seen = 1;
			}

			fatigue_amt = sdx_clampf(1.0f - slot->vesicle, 0.0f, 1.0f);

			if (f_strength > 0.0f) {
				slot->vesicle -= drain;
				if (slot->vesicle < 0.16f) slot->vesicle = 0.16f;
			}
			slot->last_sample = current_sample;
			slot->hit_count++;

			if (f_strength > 0.0f) {
				int fpct = (int)(fatigue_amt * 100.0f + 0.5f);
				int prev = s_tel_fatigue_pct;
				s_tel_fatigue_pct = (fpct > prev) ? fpct : (prev * 7 + fpct) / 8;
				if (fatigue_amt >= 0.12f)
					s_tel_fatigue_triggers++;
			}

			/* Balance-preserving loudness-neutral groove (+4% dominant / -6% weak hand) */
			{
				float v_delta = 0.0f;
				if (f_strength > 0.0f && fatigue_amt > 0.04f) {
					v_delta -= 0.07f * f_strength * fatigue_amt;
				}
				if (is_rapid && h_strength > 0.0f) {
					if (slot->hand_phase == 1) {
						v_delta -= 0.06f * h_strength;
						s_tel_hand_alt_hits++;
						if (is_drum && (drum_cls == SDX_DRUM_SNARE || drum_cls == SDX_DRUM_CYMBAL)
						    && eff.groove_pct > 0) {
							float pocket_ms = 0.7f + 1.3f * ((float)eff.groove_pct * 0.01f) * h_strength;
							delay_add += (int)(pocket_ms * (float)output_rate * 0.001f + 0.5f);
						}
					} else {
						v_delta += 0.04f * h_strength;
					}
				}
				vel_scale = sdx_clampf(1.0f + v_delta, 0.87f, 1.05f);
			}

			/* Crisp L/R tonal contrast (dominant +1.2 dB crisp, weak -2.2 dB silk — never blankets!) */
			{
				float hi_tame = 0.0f;
				if (f_strength > 0.0f && fatigue_amt > 0.04f)
					hi_tame -= 0.18f * f_strength * fatigue_amt;
				if (is_rapid && slot->hand_phase == 1 && h_strength > 0.0f)
					hi_tame -= 0.16f * h_strength;
				else if (is_rapid && slot->hand_phase == 0 && h_strength > 0.0f)
					hi_tame += 0.13f * h_strength;
				hi_shelf += hi_tame;
				hi_target += hi_tame;
			}

			if (allow_attack_soften && f_strength > 0.0f && fatigue_amt > 0.32f) {
				float atk = (fatigue_amt - 0.32f) * 1.8f * f_strength;
				if (is_rapid && slot->hand_phase == 1) atk += 0.40f * h_strength;
				if (atk > 1.8f) atk = 1.8f;
				if (atk > attack_ms) attack_ms = atk;
			}

			if (max_cents > 0.0f || max_pan > 0.0f) {
				uint32_t h = sdx_hash32(((uint32_t)(ch + 1) << 16) ^ ((uint32_t)(note + 1) << 8) ^ slot->hit_count);
				float r_pitch = ((float)((int)(h & 0x3FF) - 512) / 512.0f);
				float r_pan   = ((float)((int)((h >> 10) & 0x3FF) - 512) / 512.0f);
				float var_scale = (f_strength > h_strength ? f_strength : h_strength)
				                  * (0.25f + 0.75f * fatigue_amt);

				if (max_cents > 0.0f && var_scale > 0.01f) {
					double cents = (double)r_pitch * (double)max_cents * (double)var_scale;
					freq_mult = 1.0 + cents * 0.00057762265;
				}
				if (max_pan > 0.0f && eff.stage_pct > 0) {
					float hand_bias = (is_rapid && h_strength > 0.0f)
					                  ? ((slot->hand_phase ? 1.0f : -1.0f) * 4.5f * h_strength)
					                  : 0.0f;
					float offset = (r_pan * max_pan * var_scale + hand_bias) * ((float)eff.stage_pct * 0.01f);
					pan_delta += (int)roundf(offset);
				}
			}
		}
	}

	/* --- (4) Balance-Preserving Quorum Density (220 Hz Mud Carve + Lead Sheen, 0% Level Duck) --- */
	if (eff.density_pct > 0 && !is_drum) {
		int thresh = (eff.density_thresh > 0) ? (int)eff.density_thresh : 9;
		if (active_notes > thresh) {
			float excess = sdx_clampf((float)(active_notes - thresh) / 12.0f, 0.0f, 1.0f);
			float d_strength = (float)eff.density_pct * 0.01f;

			if (is_lead) {
				/* Lead stays full volume & gets crisp presence lift (+1.6 dB max) */
				s_tel_lead_protected_hits++;
				hi_fc_hz = 3500.0f;
				hi_shelf += 0.20f * d_strength * excess;
				hi_target += 0.14f * d_strength * excess;
				s_tel_air_bloom_hits++;
			} else if (eff.lead_protect && inst_cls == SDX_INST_BASS) {
				/* Bass stays untouched & mono-locked */
			} else {
				/* Clean 220 Hz low-shelf mud relief (up to ~-4.2 dB) — highs & volume untouched! */
				float pad_weight = (inst_cls == SDX_INST_PAD) ? 1.0f
				                 : sdx_clampf(0.45f + 0.55f * chord_ema, 0.45f, 1.0f);
				float q_amt = d_strength * excess * pad_weight;
				s_tel_mud_carve_hits++;

				if (note >= 48) {
					mud_cut = sdx_clampf(0.39f * q_amt, 0.0f, 0.40f);
				}
				/* Extra stereo breath when dense if stage_pct is active */
				if (eff.stage_pct > 0) {
					int dir = ((ch + note) & 1) ? 1 : -1;
					pan_delta += (int)(6.0f * q_amt * ((float)eff.stage_pct * 0.01f) + 0.5f) * dir;
				}
			}
		}
	}

	/* --- Commit strictly bounded, balance-safe DSP parameters --- */
	hi_shelf = sdx_clampf(hi_shelf, -0.34f, 0.32f);
	hi_target = sdx_clampf(hi_target, -0.34f, 0.32f);
	if (fabsf(hi_shelf) >= 0.015f || fabsf(hi_target) >= 0.015f) {
		vs->hi_alpha_q15 = sdx_hz_to_alpha_q15(hi_fc_hz, output_rate);
		vs->hi_shelf_q15 = (int32_t)(hi_shelf * 32768.0f);
		vs->hi_target_q15 = (int32_t)(hi_target * 32768.0f);
		if (vs->hi_shelf_q15 != vs->hi_target_q15 && glide_shift > 0) {
			vs->hi_glide_shift = glide_shift;
			vs->block_countdown = 32;
		}
	}

	if (mud_cut >= 0.02f) {
		vs->mud_alpha_q15 = sdx_hz_to_alpha_q15(220.0f, output_rate);
		vs->mud_cut_q15 = (int32_t)sdx_clampi((int)(mud_cut * 32768.0f + 0.5f), 0, 13200);
	}

	if (attack_ms >= 0.35f) {
		int32_t samples = (int32_t)(attack_ms * (float)output_rate * 0.001f + 0.5f);
		int32_t max_attack = (output_rate * 8) / 1000;
		if (max_attack < 64) max_attack = 64;
		if (samples > max_attack) samples = max_attack;
		vs->attack_total = samples;
		vs->attack_pos = 0;
	}

	if (vs->hi_shelf_q15 != 0 || vs->hi_target_q15 != 0
	    || vs->mud_cut_q15 > 0 || vs->attack_total > 0) {
		vs->active = 1;
	}

	s_last_note.valid = 1;
	s_last_note.event_id = event_id;
	s_last_note.ch = ch;
	s_last_note.note = note;
	s_last_note.sample_time = current_sample;
	s_last_note.vel_scale = vel_scale;
	s_last_note.freq_mult = freq_mult;
	s_last_note.pan_delta = pan_delta;
	s_last_note.delay_add = delay_add;
	s_last_note.voice_template = *vs;

	sdx_apply_cached_decision(vs, &s_last_note, io_velocity, io_orig_freq,
	                          io_panning, io_delay_samples);
}

int sdx_process_voice_samples(SdxVoiceState *vs,
                              int32_t *sp, int32_t *dst,
                              int32_t count, int output_rate,
                              int sample_max)
{
	int32_t hi_shelf;
	int32_t hi_target;
	int32_t hi_alpha;
	int32_t glide_shift;
	int32_t mud_cut;
	int32_t mud_alpha;
	int32_t atk_tot;
	int32_t i;
	(void)output_rate;

	if (count <= 0 || !vs || !sp || !dst)
		return 0;

	if (!vs->active)
		return 0;

	hi_shelf = vs->hi_shelf_q15;
	hi_target = vs->hi_target_q15;
	hi_alpha = vs->hi_alpha_q15;
	glide_shift = vs->hi_glide_shift;
	mud_cut = vs->mud_cut_q15;
	mud_alpha = vs->mud_alpha_q15;
	atk_tot = vs->attack_total;

	if (hi_shelf == 0 && hi_target == 0 && mud_cut <= 0 && vs->attack_pos >= atk_tot)
		return 0;

	for (i = 0; i < count; i++) {
		int32_t x = sp[i];

		if (glide_shift > 0 && hi_shelf != hi_target) {
			if (--vs->block_countdown <= 0) {
				int32_t diff = hi_target - hi_shelf;
				int32_t step = diff >> glide_shift;
				if (step == 0) step = (diff > 0) ? 1 : -1;
				hi_shelf += step;
				vs->block_countdown = 32;
			}
		}

		/* 1. Unconditionally stable 220 Hz low-shelf mud trim */
		if (mud_cut > 0) {
			vs->mud_lp_z += (int32_t)(((int64_t)(x - vs->mud_lp_z) * (int64_t)mud_alpha) >> 15);
			x -= (int32_t)(((int64_t)vs->mud_lp_z * (int64_t)mud_cut) >> 15);
		}

		/* 2. Bounded high-shelf (crisp sparkle or gentle silk warm) */
		if (hi_shelf != 0 || hi_target != 0) {
			vs->hi_lp_z += (int32_t)(((int64_t)(x - vs->hi_lp_z) * (int64_t)hi_alpha) >> 15);
			if (hi_shelf != 0) {
				int32_t hi = x - vs->hi_lp_z;
				x += (int32_t)(((int64_t)hi * (int64_t)hi_shelf) >> 15);
			}
		}

		/* 3. Zero-click micro-attack / legato smoothing ramp */
		if (vs->attack_pos < atk_tot) {
			vs->attack_pos++;
			x = (int32_t)(((int64_t)x * (int64_t)vs->attack_pos) / (int64_t)atk_tot);
		}

		if (x > sample_max) x = sample_max;
		if (x < -sample_max) x = -sample_max;
		dst[i] = x;
	}

	vs->hi_shelf_q15 = hi_shelf;
	return 1;
}

void sdx_get_telemetry(int out9[9])
{
	if (!out9) return;
	out9[0] = s_tel_fatigue_pct;
	out9[1] = s_tel_fatigue_triggers;
	out9[2] = s_tel_hand_alt_hits;
	out9[3] = s_tel_groove_hits;
	out9[4] = s_tel_mud_carve_hits;
	out9[5] = s_tel_air_bloom_hits;
	out9[6] = s_tel_lead_protected_hits;
	out9[7] = s_tel_detected_lead_ch;
	out9[8] = s_tel_estimated_bpm;
}
