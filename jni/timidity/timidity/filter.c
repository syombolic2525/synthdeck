/*
    TiMidity++ -- MIDI to WAVE converter and player
    Copyright (C) 1999-2002 Masanao Izumo <mo@goice.co.jp>
    Copyright (C) 1995 Tuukka Toivonen <tt@cgs.fi>

    This program is free software; you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation; either version 2 of the License, or
    (at your option) any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program; if not, write to the Free Software
    Foundation, Inc., 59 Temple Place, Suite 330, Boston, MA  02111-1307  USA

   filter.c: written by Vincent Pagel ( pagel@loria.fr )

   implements fir antialiasing filter : should help when setting sample
   rates as low as 8Khz.

   April 95
      - first draft

   22/5/95
      - modify "filter" so that it simulate leading and trailing 0 in the buffer
   */

#ifdef HAVE_CONFIG_H
#include "config.h"
#endif /* HAVE_CONFIG_H */
#include <stdio.h>
#ifndef NO_STRING_H
#include <string.h>
#else
#include <strings.h>
#endif
#include <math.h>
#include <stdlib.h>
#include "timidity.h"
#include "common.h"
#include "controls.h"
#include "instrum.h"
#include "playmidi.h"
#include "output.h"
#include "tables.h"
#include "filter.h"

/*  bessel  function   */
static FLOAT_T ino(FLOAT_T x)
{
    FLOAT_T y, de, e, sde;
    int i;

    y = x / 2;
    e = 1.0;
    de = 1.0;
    i = 1;
    do {
	de = de * y / (FLOAT_T) i;
	sde = de * de;
	e += sde;
    } while (!( (e * 1.0e-08 - sde > 0) || (i++ > 25) ));
    return(e);
}

/* Kaiser Window (symetric) */
static void kaiser(FLOAT_T *w,int n,FLOAT_T beta)
{
    FLOAT_T xind, xi;
    int i;

    xind = (2*n - 1) * (2*n - 1);
    for (i =0; i<n ; i++)
	{
	    xi = i + 0.5;
	    w[i] = ino((FLOAT_T)(beta * sqrt((double)(1. - 4 * xi * xi / xind))))
		/ ino((FLOAT_T)beta);
	}
}

/*
 * fir coef in g, cuttoff frequency in fc
 */
static void designfir(FLOAT_T *g , FLOAT_T fc)
{
    int i;
    FLOAT_T xi, omega, att, beta ;
    FLOAT_T w[ORDER2];

    for (i =0; i < ORDER2 ;i++)
	{
	    xi = (FLOAT_T) i + 0.5;
	    omega = M_PI * xi;
	    g[i] = sin( (double) omega * fc) / omega;
	}

    att = 40.; /* attenuation  in  db */
    beta = (FLOAT_T) exp(log((double)0.58417 * (att - 20.96)) * 0.4) + 0.07886
	* (att - 20.96);
    kaiser( w, ORDER2, beta);

    /* Matrix product */
    for (i =0; i < ORDER2 ; i++)
	g[i] = g[i] * w[i];
}

/*
 * FIR filtering -> apply the filter given by coef[] to the data buffer
 * Note that we simulate leading and trailing 0 at the border of the
 * data buffer
 */
static void filter(int16 *result,int16 *data, int32 length,FLOAT_T coef[])
{
    int32 sample,i,sample_window,lead_end;
    int16 peak = 0;
    FLOAT_T sum;

    if (length <= 0) return;
    lead_end = (length < ORDER2) ? length : ORDER2;

    /* Simulate leading 0 at the begining of the buffer */
     for (sample = 0; sample < lead_end ; sample++ )
	{
	    sum = 0.0;
	    sample_window= sample - ORDER2;

	    for (i = 0; i < ORDER ;i++, sample_window++)
		sum += coef[i] *
		    ((sample_window < 0 || sample_window >= length)? 0.0 : data[sample_window]) ;

	    /* Saturation ??? */
	    if (sum> 32767.) { sum=32767.; peak++; }
	    if (sum< -32768.) { sum=-32768; peak++; }
	    result[sample] = (int16) sum;
	}

    /* The core of the buffer  */
    for (sample = ORDER2; sample < length - ORDER + ORDER2 ; sample++ )
	{
	    sum = 0.0;
	    sample_window= sample - ORDER2;

	    for (i = 0; i < ORDER ;i++)
		sum += data[sample_window++] * coef[i];

	    /* Saturation ??? */
	    if (sum> 32767.) { sum=32767.; peak++; }
	    if (sum< -32768.) { sum=-32768; peak++; }
	    result[sample] = (int16) sum;
	}

    /* Simulate 0 at the end of the buffer */
    for (sample = (length - ORDER + ORDER2 > lead_end ? length - ORDER + ORDER2 : lead_end); sample < length ; sample++ )
	{
	    sum = 0.0;
	    sample_window= sample - ORDER2;

	    for (i = 0; i < ORDER ;i++, sample_window++)
		sum += coef[i] *
		    ((sample_window < 0 || sample_window >= length)? 0.0 : data[sample_window]) ;

	    /* Saturation ??? */
	    if (sum> 32767.) { sum=32767.; peak++; }
	    if (sum< -32768.) { sum=-32768; peak++; }
	    result[sample] = (int16) sum;
	}

    if (peak)
	ctl->cmsg(CMSG_INFO, VERB_NOISY,
		  "Saturation %2.3f %%.", 100.0*peak/ (FLOAT_T) length);
}

/***********************************************************************/
/* Prevent aliasing by filtering any freq above the output_rate        */
/*                                                                     */
/* I don't worry about looping point -> they will remain soft if they  */
/* were already                                                        */
/***********************************************************************/
void antialiasing(int16 *data, int32 data_length,
		  int32 sample_rate, int32 output_rate)
{
    int16 *temp;
    int i;
    FLOAT_T fir_symetric[ORDER];
    FLOAT_T fir_coef[ORDER2];
    FLOAT_T freq_cut;  /* cutoff frequency [0..1.0] FREQ_CUT/SAMP_FREQ*/


    ctl->cmsg(CMSG_INFO, VERB_NOISY, "Antialiasing: Fsample=%iKHz",
	      sample_rate);

    /* No oversampling or invalid parameters */
    if (data_length <= 0 || data_length > 0x3fffffff || sample_rate <= 0 || output_rate >= sample_rate)
	return;

    freq_cut= (FLOAT_T)output_rate / (FLOAT_T)sample_rate;
    ctl->cmsg(CMSG_INFO, VERB_NOISY, "Antialiasing: cutoff=%f%%",
	      freq_cut*100.);

    designfir(fir_coef,freq_cut);

    /* Make the filter symetric */
    for (i = 0 ; i<ORDER2 ;i++)
	fir_symetric[ORDER-1 - i] = fir_symetric[i] = fir_coef[ORDER2-1 - i];

    /* We apply the filter we have designed on a copy of the patch */
    temp = (int16 *)safe_malloc((size_t)data_length * sizeof(int16));
    memcpy(temp, data, (size_t)data_length * sizeof(int16));

    filter(data, temp, data_length, fir_symetric);

    free(temp);
}

/***********************************************************************/
/* Voice LPF (Chamberlin 12dB/oct with 2x/3x oversampling & Moog VCF) */
/***********************************************************************/
#define MOOG_RESONANCE_MAX 0.88f
#define VOICE_LPF_BYPASS_HZ 19900
#define VOICE_LPF_MAX_OUT 65535.0 /* Keep headroom below INT32_MAX when scaled by MAX_AMP_VALUE */
#define VOICE_LPF_BYPASS_RAMP 64

static inline int32 clamp_voice_lpf_out(double v)
{
    if (!(v == v)) { return 0; } /* NaN guard */
    if (v > VOICE_LPF_MAX_OUT) { return (int32)VOICE_LPF_MAX_OUT; }
    if (v < -VOICE_LPF_MAX_OUT) { return -(int32)VOICE_LPF_MAX_OUT; }
    return (int32)llround(v);
}

static inline void reset_voice_filter_state(FilterCoefficients *fc)
{
    fc->b0 = fc->b1 = fc->b2 = fc->b3 = fc->b4 = 0.0;
    fc->last_freq = -1;
    fc->last_reso_dB = -1.0;
    fc->bypass_ramp = 0;
}

static inline void recalc_voice_resonance_dsp(FilterCoefficients *fc)
{
    double reso_dB = fc->reso_dB;

    if (reso_dB < 0.0) { reso_dB = 0.0; }
    if (reso_dB != fc->last_reso_dB || fc->q <= 0.0) {
        fc->last_reso_dB = reso_dB;
        if (fc->type == 1) {
            int idx;
            if (reso_dB > 24.0) { reso_dB = 24.0; }
            idx = (int)(reso_dB * 4.0 + 0.5);
            if (idx < 0) { idx = 0; }
            else if (idx > 96) { idx = 96; }
            fc->q = 1.0 / (double)chamberlin_filter_db_to_q_table[idx];
            if (fc->q <= 0.0) { fc->q = 1.0; }
        } else if (fc->type == 2) {
            fc->reso_lin = reso_dB * MOOG_RESONANCE_MAX / 20.0;
            if (fc->reso_lin > MOOG_RESONANCE_MAX) { fc->reso_lin = MOOG_RESONANCE_MAX; }
            else if (fc->reso_lin < 0.0) { fc->reso_lin = 0.0; }
        }
        fc->last_freq = -1;
    }
}

static inline int recalc_voice_fc_dsp(FilterCoefficients *fc, int32 rate)
{
    double f, p, q, fr;
    int ov = 1;

    if (fc->type == 1) {
        int32 lim1 = rate / 6;
        int32 lim2 = rate / 3;
        double eff_rate;

        if (fc->freq <= lim1) {
            ov = 1;
            eff_rate = (double)rate;
        } else if (fc->freq <= lim2) {
            ov = 2;
            eff_rate = (double)rate * 2.0;
        } else {
            ov = 3;
            eff_rate = (double)rate * 3.0;
        }

        if (fc->freq != fc->last_freq || fc->f <= 0.0) {
            double fc_hz = (double)fc->freq;
            double max_hz = (double)rate * 0.499;
            if (fc_hz > max_hz) { fc_hz = max_hz; }
            else if (fc_hz < 5.0) { fc_hz = 5.0; }
            f = 2.0 * sin(M_PI * fc_hz / eff_rate);
            fc->f = f;
            fc->last_freq = fc->freq;
        }
    } else if (fc->type == 2) {
        if (fc->freq != fc->last_freq || fc->p <= 0.0) {
            double fc_hz = (double)fc->freq;
            double max_hz = (double)rate * 0.499;
            if (fc_hz > max_hz) { fc_hz = max_hz; }
            else if (fc_hz < 5.0) { fc_hz = 5.0; }
            fr = 2.0 * fc_hz / (double)rate;
            if (fr > 0.999) { fr = 0.999; }
            else if (fr < 0.0001) { fr = 0.0001; }
            q = 1.0 - fr;
            p = fr + 0.8 * fr * q;
            f = p + p - 1.0;
            q = fc->reso_lin * (1.0 + 0.5 * q * (1.0 - q + 5.6 * q * q));
            fc->f = f;
            fc->p = p;
            fc->q = q;
            fc->last_freq = fc->freq;
        }
    }
    return ov;
}

int do_voice_filter_dsp(int v, int32 *sp, int32 *lp, int32 count)
{
    FilterCoefficients *fc = &(voice[v].fc);
    int32 rate, i, nyquist_bypass;
    double f, q, p, b0, b1, b2, b3, b4, t1, t2, x;
    int ov;

    if (count <= 0) {
        return 0;
    }

    if (fc->type != 1 && fc->type != 2) {
        if (fc->start_flag != 0) {
            reset_voice_filter_state(fc);
            fc->start_flag = 0;
        }
        return 0;
    }

    rate = (play_mode->rate > 0) ? play_mode->rate : 44100;
    nyquist_bypass = rate / 2 - 200;
    if (fc->freq >= nyquist_bypass || (fc->freq >= VOICE_LPF_BYPASS_HZ && fc->reso_dB <= 0.01)) {
        if (fc->start_flag == 1 || fc->start_flag == 2) {
            /* Smoothly crossfade out to dry input to prevent audible clicks when crossing bypass */
            int32 ramp_n = (count < VOICE_LPF_BYPASS_RAMP) ? count : VOICE_LPF_BYPASS_RAMP;
            recalc_voice_resonance_dsp(fc);
            ov = recalc_voice_fc_dsp(fc, rate);
            f = fc->f; q = fc->q; p = fc->p;
            b0 = fc->b0; b1 = fc->b1; b2 = fc->b2; b3 = fc->b3; b4 = fc->b4;
            for (i = 0; i < ramp_n; i++) {
                double wet, dry = (double)sp[i];
                double alpha = (double)(i + 1) / (double)ramp_n;
                if (fc->start_flag == 1) {
                    int s;
                    for (s = 0; s < ov; s++) {
                        b0 = b0 + b2 * f;
                        b1 = dry - b0 - b2 * q;
                        b2 = b1 * f + b2;
                    }
                    wet = b0;
                } else {
                    x = dry - q * b4;
                    t1 = b1; b1 = (x + b0) * p - b1 * f;
                    t2 = b2; b2 = (b1 + t1) * p - b2 * f;
                    t1 = b3; b3 = (b2 + t2) * p - b3 * f;
                    b4 = (b3 + t1) * p - b4 * f;
                    b0 = x;
                    wet = b4;
                }
                lp[i] = clamp_voice_lpf_out(wet + (dry - wet) * alpha);
            }
            for (; i < count; i++) {
                lp[i] = sp[i];
            }
            reset_voice_filter_state(fc);
            fc->start_flag = -1;
            return 1;
        }
        if (fc->start_flag != -1) {
            reset_voice_filter_state(fc);
            fc->start_flag = -1;
        }
        return 0;
    }

    if (fc->start_flag != fc->type) {
        int8 prev_flag = fc->start_flag;
        reset_voice_filter_state(fc);
        recalc_voice_resonance_dsp(fc);
        ov = recalc_voice_fc_dsp(fc, rate);
        if (prev_flag == -1) {
            if (fc->type == 1) {
                fc->b0 = (double)sp[0];
            } else if (fc->type == 2) {
                double ss = (double)sp[0] / (1.0 + fc->q);
                fc->b0 = fc->b1 = fc->b2 = fc->b3 = fc->b4 = ss;
            }
            fc->bypass_ramp = VOICE_LPF_BYPASS_RAMP;
        }
        fc->start_flag = fc->type;
    } else {
        recalc_voice_resonance_dsp(fc);
        ov = recalc_voice_fc_dsp(fc, rate);
    }

    if (fc->type == 1) {
        f = fc->f;
        q = fc->q;
        b0 = fc->b0;
        b1 = fc->b1;
        b2 = fc->b2;
        if (ov == 1) {
            for (i = 0; i < count; i++) {
                x = (double)sp[i];
                b0 = b0 + b2 * f;
                b1 = x - b0 - b2 * q;
                b2 = b1 * f + b2;
                if (fc->bypass_ramp > 0) {
                    double alpha = (double)fc->bypass_ramp / (double)VOICE_LPF_BYPASS_RAMP;
                    fc->bypass_ramp--;
                    lp[i] = clamp_voice_lpf_out(b0 + (x - b0) * alpha);
                } else {
                    lp[i] = clamp_voice_lpf_out(b0);
                }
            }
        } else if (ov == 2) {
            for (i = 0; i < count; i++) {
                x = (double)sp[i];
                b0 = b0 + b2 * f;
                b1 = x - b0 - b2 * q;
                b2 = b1 * f + b2;
                b0 = b0 + b2 * f;
                b1 = x - b0 - b2 * q;
                b2 = b1 * f + b2;
                if (fc->bypass_ramp > 0) {
                    double alpha = (double)fc->bypass_ramp / (double)VOICE_LPF_BYPASS_RAMP;
                    fc->bypass_ramp--;
                    lp[i] = clamp_voice_lpf_out(b0 + (x - b0) * alpha);
                } else {
                    lp[i] = clamp_voice_lpf_out(b0);
                }
            }
        } else {
            for (i = 0; i < count; i++) {
                x = (double)sp[i];
                b0 = b0 + b2 * f;
                b1 = x - b0 - b2 * q;
                b2 = b1 * f + b2;
                b0 = b0 + b2 * f;
                b1 = x - b0 - b2 * q;
                b2 = b1 * f + b2;
                b0 = b0 + b2 * f;
                b1 = x - b0 - b2 * q;
                b2 = b1 * f + b2;
                if (fc->bypass_ramp > 0) {
                    double alpha = (double)fc->bypass_ramp / (double)VOICE_LPF_BYPASS_RAMP;
                    fc->bypass_ramp--;
                    lp[i] = clamp_voice_lpf_out(b0 + (x - b0) * alpha);
                } else {
                    lp[i] = clamp_voice_lpf_out(b0);
                }
            }
        }
        if (!isfinite(b0) || !isfinite(b1) || !isfinite(b2)) { b0 = b1 = b2 = 0.0; }
        if (fabs(b0) < 1e-20) b0 = 0.0;
        if (fabs(b1) < 1e-20) b1 = 0.0;
        if (fabs(b2) < 1e-20) b2 = 0.0;
        fc->b0 = b0;
        fc->b1 = b1;
        fc->b2 = b2;
        return 1;
    }

    f = fc->f;
    q = fc->q;
    p = fc->p;
    b0 = fc->b0;
    b1 = fc->b1;
    b2 = fc->b2;
    b3 = fc->b3;
    b4 = fc->b4;
    for (i = 0; i < count; i++) {
        double dry = (double)sp[i];
        x = dry - q * b4; /* feedback */
        t1 = b1; b1 = (x + b0) * p - b1 * f;
        t2 = b2; b2 = (b1 + t1) * p - b2 * f;
        t1 = b3; b3 = (b2 + t2) * p - b3 * f;
        b4 = (b3 + t1) * p - b4 * f;
        if (b4 > 65535.0) b4 = 65535.0; else if (b4 < -65535.0) b4 = -65535.0;
        b0 = x;
        if (fc->bypass_ramp > 0) {
            double alpha = (double)fc->bypass_ramp / (double)VOICE_LPF_BYPASS_RAMP;
            fc->bypass_ramp--;
            lp[i] = clamp_voice_lpf_out(b4 + (dry - b4) * alpha);
        } else {
            lp[i] = clamp_voice_lpf_out(b4);
        }
    }
    if (!isfinite(b0) || !isfinite(b1) || !isfinite(b2) || !isfinite(b3) || !isfinite(b4)) { b0 = b1 = b2 = b3 = b4 = 0.0; }
    if (fabs(b0) < 1e-20) b0 = 0.0;
    if (fabs(b1) < 1e-20) b1 = 0.0;
    if (fabs(b2) < 1e-20) b2 = 0.0;
    if (fabs(b3) < 1e-20) b3 = 0.0;
    if (fabs(b4) < 1e-20) b4 = 0.0;
    fc->b0 = b0;
    fc->b1 = b1;
    fc->b2 = b2;
    fc->b3 = b3;
    fc->b4 = b4;
    return 1;
}
