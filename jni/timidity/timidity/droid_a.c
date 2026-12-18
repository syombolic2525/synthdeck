#ifdef HAVE_CONFIG_H
#include "config.h"
#endif /* HAVE_CONFIG_H */
#define _GNU_SOURCE
#include <stdio.h>
#include <unistd.h>
#include <fcntl.h>

#ifndef NO_STRING_H
#include <string.h>
#else
#include <strings.h>
#endif
#include "timidity.h"
#include "common.h"
#include "output.h"
#include "controls.h"
#include "timer.h"
#include "instrum.h"
#include "playmidi.h"
#include "miditrace.h"

#include "helper.h"

static int open_output(void); /* 0=success, 1=warning, -1=fatal error */
static void close_output(void);
static int output_data(char *buf, int32 bytes);
static int acntl(int request, void *arg);
/* 64-bit byte counters: with a 32-bit int these wrapped after ~3.4 hours
 * at 44.1 kHz stereo/16-bit and much sooner at higher rates, which broke
 * the seek position and the ring-buffer fill accounting (audit N10). */
int64_t position = 0;
int64_t samples = 0;
static int64_t samples_flush_base = 0;
//int samples_helper=0;
/* export the playback mode */
#define dpm droid_play_mode

PlayMode dpm = {
	DEFAULT_RATE,
    PE_SIGNED,
    PF_PCM_STREAM|PF_CAN_TRACE|PF_BUFF_FRAGM_OPT,
    -1,
    {0},
    "Android JNI Audio", 'd',
    NULL,
    open_output,
    close_output,
    output_data,
    acntl
};
static int open_output(void)
{
	reset_mix_limiter();
	__atomic_store_n(&position, 0, __ATOMIC_RELAXED);
	__atomic_store_n(&samples, 0, __ATOMIC_RELAXED);
	__atomic_store_n(&samples_flush_base, 0, __ATOMIC_RELAXED);
	   int include_enc, exclude_enc;
	include_enc = 0;
	if(getMono())
	{	
		dpm.encoding |= PE_MONO;
	}
	else
	{
		dpm.encoding &= ~PE_MONO;
	}
	if(getSixteen())
	{
		dpm.encoding |= PE_FLOAT;
	}
    exclude_enc = PE_ULAW|PE_ALAW|PE_BYTESWAP|PE_16BIT|PE_24BIT; /* Use native 32-bit float */
    if(dpm.encoding & (PE_FLOAT|PE_16BIT))
	include_enc |= PE_SIGNED;
    else
	exclude_enc |= PE_SIGNED;
    dpm.encoding = validate_encoding(dpm.encoding, include_enc, exclude_enc);
	dpm.rate=getSampleRate();
	return 0;
}
static int output_data(char* buf, int32 nbytes)
{
	int r;
	if (dpm.encoding & PE_FLOAT) {
		int ch = (dpm.encoding & PE_MONO) ? 1 : 2;
		r = nativePushFloat((const float *)buf, (int)(nbytes / (int32)sizeof(float)), ch);
	} else {
		r = nativePush(buf, nbytes);
	}
	if (r == 0) {
		__atomic_add_fetch(&position, (int64_t)nbytes, __ATOMIC_RELAXED);
		__atomic_add_fetch(&samples, (int64_t)nbytes, __ATOMIC_RELAXED);
	}
	return r;
}
static void close_output(void)
{
	__atomic_store_n(&position, 0, __ATOMIC_RELAXED);
	__atomic_store_n(&samples, 0, __ATOMIC_RELAXED);
	__atomic_store_n(&samples_flush_base, 0, __ATOMIC_RELAXED);
	//finishAE();
}
static int acntl(int request, void *arg)
{
			//char b1[256];
		//char b2[256];
	//int i;
	if(request==PM_REQ_PLAY_END)
		controller(request);
	switch(request)
	{
	case PM_REQ_PLAY_START:
		reset_mix_limiter();
		__atomic_store_n(&samples, 0, __ATOMIC_RELAXED);
		__atomic_store_n(&position, 0, __ATOMIC_RELAXED);
		__atomic_store_n(&samples_flush_base, 0, __ATOMIC_RELAXED);
		break;
	case PM_REQ_GETQSIZ: if (!arg) return -1;
		{
			int bps = ((dpm.encoding & PE_FLOAT) ? 4 : ((dpm.encoding & PE_16BIT) ? 2 : 1)) * ((dpm.encoding & PE_MONO) ? 1 : 2);
			*((int *)arg) = dpm.rate * bps;
		} 
		return 0;
		break;
	case PM_REQ_GETFRAGSIZ: if (!arg) return -1;
		{
			int bps = ((dpm.encoding & PE_FLOAT) ? 4 : ((dpm.encoding & PE_16BIT) ? 2 : 1)) * ((dpm.encoding & PE_MONO) ? 1 : 2);
			int frag = (dpm.rate * bps) / 2;
			if (bps > 0) {
				frag -= frag % bps;
				if (frag < bps) frag = bps;
			}
			*((int *)arg) = frag;
		}
		break;
	case PM_REQ_GETFILLABLE: if (!arg) return -1;
		*((int *)arg) = dpm.rate;
		break;
	case PM_REQ_GETSAMPLES: if (!arg) return -1;
		{
			int64_t bps = (int64_t)(((dpm.encoding & PE_FLOAT) ? 4 : ((dpm.encoding & PE_16BIT) ? 2 : 1)) * ((dpm.encoding & PE_MONO) ? 1 : 2));
			int64_t sampBytes = __atomic_load_n(&samples, __ATOMIC_RELAXED);
			int64_t writtenFrames = (bps > 0) ? (sampBytes / bps) : 0;
			int64_t playedFrames = getPlayedFrames();
			int64_t frames;
			if (playedFrames >= 0) {
				int64_t base = __atomic_load_n(&samples_flush_base, __ATOMIC_RELAXED);
				frames = playedFrames - base;
				if (frames > writtenFrames) frames = writtenFrames;
			} else {
				frames = writtenFrames;
			}
			if (frames > 0x7fffffffLL) frames = 0x7fffffffLL;
			if (frames < 0) frames = 0;
			*((int *)arg) = (int)frames;
		}
		break;
	case PM_REQ_DISCARD:
		reset_mix_limiter();
		__atomic_store_n(&samples, 0, __ATOMIC_RELAXED);
		__atomic_store_n(&position, 0, __ATOMIC_RELAXED);
		__atomic_store_n(&samples_flush_base, 0, __ATOMIC_RELAXED);
		flushIt();
		break;
	case PM_REQ_FLUSH:
		{
			int64_t playedFrames = getPlayedFrames();
			__atomic_store_n(&samples, 0, __ATOMIC_RELAXED);
			__atomic_store_n(&samples_flush_base, playedFrames > 0 ? playedFrames : 0, __ATOMIC_RELAXED);
		}
		break;
	case PM_REQ_GETFILLED: if (!arg) return -1;
		{
			/* aq.c expects PM_REQ_GETFILLED in sample frames, not raw bytes.
			 * getPlayedFrames() returns AudioTrack played frames (compensated
			 * for flush residuals, DEAD_OBJECT recreation, and mono downmix),
			 * or -1 while exporting to WAV so aq_flush() does not stall. */
			int64_t playedFrames = getPlayedFrames();
			int64_t bps = (int64_t)(((dpm.encoding & PE_FLOAT) ? 4 : ((dpm.encoding & PE_16BIT) ? 2 : 1)) * ((dpm.encoding & PE_MONO) ? 1 : 2));
			int64_t pos = __atomic_load_n(&position, __ATOMIC_RELAXED);
			int64_t filledFrames = 0;
			if (playedFrames >= 0 && bps > 0) {
				int64_t writtenFrames = pos / bps;
				filledFrames = writtenFrames - playedFrames;
			}
			if (filledFrames > 0x7fffffffLL) filledFrames = 0x7fffffffLL;
			if (filledFrames < 0) filledFrames = 0;
			*((int *)arg) = (int)filledFrames;
		}
		break;
	case PM_REQ_PLAY_END:
		__atomic_store_n(&position, 0, __ATOMIC_RELAXED);
		__atomic_store_n(&samples, 0, __ATOMIC_RELAXED);
		__atomic_store_n(&samples_flush_base, 0, __ATOMIC_RELAXED);
		finishAE();
		break;
	}
	return 0; // We do nothing
}
