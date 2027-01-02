#include <assert.h>
#include <math.h>
#include <stdio.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "../timidity/timidity/sdx_engine.h"

static double rms_of(const int32_t *buf, int n)
{
	double acc = 0.0;
	for (int i = 0; i < n; i++) acc += (double)buf[i] * (double)buf[i];
	return sqrt(acc / (double)n);
}

int main(void)
{
	/* 1. Bypass check */
	sdx_reset_config();
	sdx_reset_playback();
	sdx_set_live_override(0, SDX_PRESET_OFF, SDX_SCOPE_SMART, 0, 0, 0, 0, 0, 0, 1);
	assert(sdx_is_any_active() == 0);

	/* 2. Stereo vid coherence (L and R samples of same note stay 100% synced) */
	sdx_set_live_override(1, SDX_PRESET_NATURAL, SDX_SCOPE_SMART, 80, 65, 75, 65, 65, 65, 1);
	SdxVoiceState vL, vR;
	uint8_t velL = 96, velR = 96;
	int32_t frqL = 440000, frqR = 440000;
	int panL = 0, panR = 127; /* real stereo SF2 L/R sample panning */
	int delL = 0, delR = 0;
	sdx_on_voice_start(&vL, NULL, 1001, 9, 42, 0, 1, 0, 64, 48000, 10000, 4, &velL, &frqL, &panL, &delL);
	sdx_on_voice_start(&vR, NULL, 1001, 9, 42, 0, 1, 0, 64, 48000, 10000, 4, &velR, &frqR, &panR, &delR);
	assert(velL == velR && frqL == frqR && delL == delR);
	assert(vL.hi_shelf_q15 == vR.hi_shelf_q15);
	/* Hi-hat (42) shifts left of center: panR=127 pulled left (<127), panL clamped at 0 */
	assert(panR < 120);

	/* 3. Drum kit stereo geometry: Kick=center, Hi-Hat=left, Ride=right, High Tom < Low Tom! */
	uint8_t vd = 90; int32_t fd = 440000; int dd = 0; SdxVoiceState td;
	int p_kick = 64, p_hat = 64, p_ride = 64, p_htom = 64, p_ltom = 64;
	sdx_on_voice_start(&td, NULL, 2001, 9, 36, 0, 1, 0, 64, 48000, 20000, 4, &vd, &fd, &p_kick, &dd);
	sdx_on_voice_start(&td, NULL, 2002, 9, 42, 0, 1, 0, 64, 48000, 25000, 4, &vd, &fd, &p_hat,  &dd);
	sdx_on_voice_start(&td, NULL, 2003, 9, 51, 0, 1, 0, 64, 48000, 30000, 4, &vd, &fd, &p_ride, &dd);
	sdx_on_voice_start(&td, NULL, 2004, 9, 50, 0, 1, 0, 64, 48000, 35000, 4, &vd, &fd, &p_htom, &dd);
	sdx_on_voice_start(&td, NULL, 2005, 9, 41, 0, 1, 0, 64, 48000, 40000, 4, &vd, &fd, &p_ltom, &dd);
	assert(p_kick == 64);
	assert(p_hat < 56 && p_ride > 72);
	assert(p_htom < 54 && p_ltom > 74); /* Tom fill sweeps Left -> Right! */

	/* 4. Grand piano pitch-to-pan imaging (low key left, high key right) & Bass center-locked */
	int p_plo = 64, p_phi = 64, p_bass = 64;
	sdx_reset_playback();
	/* Establish Ch 3 as lead so Ch 0 piano is imaged as accompaniment grand piano */
	for (int k = 0; k < 5; k++) {
		uint8_t vl = 105; int32_t fl = 440000; int pl = 64; int dl = 0;
		sdx_on_voice_start(&td, NULL, 2500 + k, 3, 74 + (k % 4), 73, 0, 0, 64, 48000, k * 10000, 4, &vl, &fl, &pl, &dl);
	}
	sdx_on_voice_start(&td, NULL, 2601, 0, 48, 0, 0, 0, 64, 48000, 60000, 5, &vd, &fd, &p_plo,  &dd);
	sdx_on_voice_start(&td, NULL, 2602, 0, 84, 0, 0, 0, 64, 48000, 65000, 5, &vd, &fd, &p_phi,  &dd);
	sdx_on_voice_start(&td, NULL, 2603, 1, 38, 33, 0, 0, 64, 48000, 65000, 5, &vd, &fd, &p_bass, &dd);
	assert(p_plo < 60 && p_phi > 68);
	assert(p_bass == 64);

	/* Low-note piano stays imaged left of center instead of snapping to center at note < 45 */
	int p_p44 = 64, p_p45 = 64;
	sdx_on_voice_start(&td, NULL, 2604, 0, 44, 0, 0, 0, 64, 48000, 67000, 5, &vd, &fd, &p_p44, &dd);
	sdx_on_voice_start(&td, NULL, 2605, 0, 45, 0, 0, 0, 64, 48000, 68000, 5, &vd, &fd, &p_p45, &dd);
	assert(p_p44 < 60 && p_p45 < 60 && abs(p_p44 - p_p45) <= 2);

	/* 5. Balance & treble preservation under dense quorum (0% velocity duck, 10kHz open!) */
	SdxVoiceState v_pad;
	uint8_t vp = 90; int32_t fp = 440000; int pp = 64; int dp = 0;
	sdx_on_voice_start(&v_pad, NULL, 3001, 4, 60, 48, 0, 0, 64, 48000, 70000, 22, &vp, &fp, &pp, &dp);
	assert(vp == 90); /* 0% velocity duck! */
	assert(pp != 64); /* Stage seat placed cleanly off-center! */

	int32_t s120[1024], o120[1024], s10k[1024], o10k[1024];
	for (int i = 0; i < 1024; i++) {
		s120[i] = (int32_t)(sin(2.0 * 3.14159265 * 120.0   * i / 48000.0) * 16000.0);
		s10k[i] = (int32_t)(sin(2.0 * 3.14159265 * 10000.0 * i / 48000.0) * 16000.0);
	}
	SdxVoiceState vp1 = v_pad, vp2 = v_pad;
	sdx_process_voice_samples(&vp1, s120, o120, 1024, 48000, 32767);
	sdx_process_voice_samples(&vp2, s10k, o10k, 1024, 48000, 32767);
	double r120 = rms_of(o120 + 256, 768) / rms_of(s120 + 256, 768);
	double r10k = rms_of(o10k + 256, 768) / rms_of(s10k + 256, 768);
	assert(r120 >= 0.68 && r120 <= 0.88); /* audible clean 220Hz mud trim */
	assert(r10k >= 0.96 && r10k <= 1.04); /* highs stay completely open! */

	/* A real TiMidity vid starts at zero. A stereo pair is one hit. */
	sdx_reset_playback();
	sdx_set_live_override(1, SDX_PRESET_CUSTOM, SDX_SCOPE_SMART, 0, 100, 100, 100, 100, 100, 1);
	for (int hit = 0; hit < 16; ++hit) {
		velL = velR = 100;
		frqL = frqR = 440000;
		panL = panR = 64;
		delL = delR = 0;
		sdx_on_voice_start(&vL, NULL, hit, 9, 38, 0, 1, 0, 64, 48000, hit * 2400, 2, &velL, &frqL, &panL, &delL);
		sdx_on_voice_start(&vR, NULL, hit, 9, 38, 0, 1, 0, 64, 48000, hit * 2400, 2, &velR, &frqR, &panR, &delR);
		assert(velL == velR && frqL == frqR && delL == delR);
		assert(panL == 64 && panR == 64);
		assert(vL.hi_shelf_q15 == vR.hi_shelf_q15);
		if (hit == 0) assert(velL == 100 && delL == 0);
		if (hit == 1) assert(velL < 100 && delL > 0);
	}
	int stats[9];
	sdx_get_telemetry(stats);
	assert(stats[2] == 8);
	sdx_reset_playback();
	sdx_get_telemetry(stats);
	assert(stats[1] == 0 && stats[2] == 0);

	/* 6. Stage slider = 0% leaves all pan untouched (user has full control) */
	sdx_set_live_override(1, SDX_PRESET_CUSTOM, SDX_SCOPE_SMART, 0, 0, 0, 0, 0, 0, 1);
	int p_zero = 64;
	sdx_on_voice_start(&td, NULL, 4001, 9, 42, 0, 1, 0, 64, 48000, 90000, 4, &vd, &fd, &p_zero, &dd);
	assert(p_zero == 64);

	printf("SDX_V32_C_TESTS_ALL_PASSED (kit hat=%d ride=%d toms=%d->%d, piano=%d..%d, pad 120Hz=%.2f 10kHz=%.2f)\n",
		p_hat, p_ride, p_htom, p_ltom, p_plo, p_phi, r120, r10k);
	return 0;
}
