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
	position = 0;
	samples=0;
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
		dpm.encoding |= PE_16BIT;
	}
    exclude_enc = PE_ULAW|PE_ALAW|PE_BYTESWAP; /* They can't mean these */
    if(dpm.encoding & PE_16BIT)
	include_enc |= PE_SIGNED;
    else
	exclude_enc |= PE_SIGNED;
    dpm.encoding = validate_encoding(dpm.encoding, include_enc, exclude_enc);
	dpm.rate=getSampleRate();
	return 0;
}
static int output_data(char* buf, int32 nbytes)
{
	//__android_log_print(ANDROID_LOG_DEBUG, "TIMIDITY", "Pushing");
	position += (int64_t)nbytes;
	samples += (int64_t)nbytes;
	int r = nativePush(buf, nbytes);
	return r;
}
static void close_output(void)
{
	position = 0;
	samples=0;
	//finishAE();
}
static int acntl(int request, void *arg)
{
			//char b1[256];
		//char b2[256];
	//int i;
	if(request!=PM_REQ_GETFILLABLE&&request!=PM_REQ_GETFILLED)
		controller(request);
	switch(request)
	{
	case PM_REQ_PLAY_START:
		samples=0;
		position=0;
		break;
	case PM_REQ_GETQSIZ:
		*((int *)arg) = dpm.rate*4; 
		return 0;
		break;
	case PM_REQ_GETFRAGSIZ:
		*((int *)arg) = dpm.rate*2;
		break;
	case PM_REQ_GETFILLABLE:
		*((int *)arg) = dpm.rate*4;
		break;
	case PM_REQ_GETSAMPLES:
		//*((int *)arg) = getNumber();
		{
			int64_t frames = samples / (int64_t)(((dpm.encoding&PE_16BIT)?2:1)*((dpm.encoding&PE_MONO)?1:2));
			if (frames > 0x7fffffffLL) frames = 0x7fffffffLL;
			if (frames < 0) frames = 0;
			*((int *)arg) = (int)frames;
		}
		break;
	case PM_REQ_DISCARD:
		samples=0;
		position=0;
		flushIt();
		break;
	case PM_REQ_FLUSH:
		samples=0;
		break;
	case PM_REQ_GETFILLED:
		{
			/* aq.c expects PM_REQ_GETFILLED in sample frames, not raw bytes.
			 * getBuffer() returns -1 while exporting to WAV so aq_flush() does
			 * not stall waiting for a hardware AudioTrack drain. */
			int64_t playedBytes = (int64_t)getBuffer();
			int64_t bps = (int64_t)(((dpm.encoding&PE_16BIT)?2:1)*((dpm.encoding&PE_MONO)?1:2));
			int64_t filledFrames = 0;
			if (playedBytes >= 0 && bps > 0) {
				int64_t filledBytes = position - playedBytes;
				if (filledBytes > 0)
					filledFrames = filledBytes / bps;
			}
			if (filledFrames > 0x7fffffffLL) filledFrames = 0x7fffffffLL;
			if (filledFrames < 0) filledFrames = 0;
			*((int *)arg) = (int)filledFrames;
		}
		break;
	case PM_REQ_PLAY_END:
		position=0;
		samples=0;
		finishAE();
		break;
	}
	return 0; // We do nothing
}
