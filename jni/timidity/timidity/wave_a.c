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

    wave_audio.c

    Functions to output RIFF WAVE format data to a file or stdout.

*/
#ifdef HAVE_CONFIG_H
#include "config.h"
#endif /* HAVE_CONFIG_H */
#ifdef __POCC__
#include <sys/types.h>
#endif // for off_t
#include <stdio.h>

#ifdef __W32__
#include <io.h>
#endif

#ifdef HAVE_UNISTD_H
#include <unistd.h>
#endif /* HAVE_UNISTD_H */

#ifdef STDC_HEADERS
#include <string.h>
#include <stdlib.h>
#elif HAVE_STRINGS_H
#include <strings.h>
#endif
#include <fcntl.h>

#ifdef __FreeBSD__
#include <stdio.h>
#endif
#include <ctype.h>
#ifdef SYNTHDECK_CFG_CLI
#include <math.h>
#include <stdint.h>
#endif

#include "timidity.h"
#include "common.h"
#include "output.h"
#include "controls.h"
#include "instrum.h"
#include "playmidi.h"
#include "readmidi.h"

static int open_output(void); /* 0=success, 1=warning, -1=fatal error */
static void close_output(void);
static int output_data(char *buf, int32 bytes);
static int acntl(int request, void *arg);

/* export the playback mode */

#define dpm wave_play_mode

PlayMode dpm = {
    DEFAULT_RATE,
#ifdef LITTLE_ENDIAN
    PE_16BIT|PE_SIGNED,
#else
    PE_16BIT|PE_SIGNED|PE_BYTESWAP,
#endif
    PF_PCM_STREAM|PF_FILE_OUTPUT,
    -1,
    {0,0,0,0,0},
    "RIFF WAVE file", 'w',
    NULL,
    open_output,
    close_output,
    output_data,
    acntl
};

#define UPDATE_HEADER_STEP (128*1024) /* 128KB */
#define MAX_RIFF_DATA_BYTES ((uint32)0xffffffffu - 36u)
static uint32 bytes_output, next_bytes;
static int already_warning_lseek;

static int write_all(int fd, const void *buf, int size)
{
    const char *p = (const char *)buf;
    int sent = 0;
    if (size <= 0)
	return 0;
    while (sent < size) {
	int n = std_write(fd, (char *)(p + sent), size - sent);
	if (n == -1 && errno == EINTR)
	    continue;
	if (n <= 0)
	    return -1;
	sent += n;
    }
    return sent;
}

static void add_bytes_output(uint32 count)
{
    if (count >= MAX_RIFF_DATA_BYTES - bytes_output)
	bytes_output = MAX_RIFF_DATA_BYTES;
    else
	bytes_output += count;
}

#ifdef SYNTHDECK_CFG_CLI
/* The CFG CLI follows the live Android pipeline (float limiter and Gaussian
 * resampling) and then writes 16-bit PCM with the same TPDF dither as WAV
 * export in JNIHandler.  Keep the Java Math.round(float) semantics so the
 * measurements are deterministic across Windows and Android. */
static uint32_t cfg_cli_dither_rng = 0x2468ACE1u;

static void cfg_cli_reset_dither(void)
{
    cfg_cli_dither_rng = 0x2468ACE1u;
}

static int32_t cfg_cli_round_float(float value)
{
    double shifted;

    if (isnan(value))
        return 0;
    if (isinf(value))
        return value < 0.0f ? INT32_MIN : INT32_MAX;
    shifted = floor((double)value + 0.5);
    if (shifted <= (double)INT32_MIN)
        return INT32_MIN;
    if (shifted >= (double)INT32_MAX)
        return INT32_MAX;
    return (int32_t)shifted;
}

static int cfg_cli_write_s16(const float *samples, uint32_t count)
{
    enum { SCRATCH_SAMPLES = 4096 };
    int16_t scratch[SCRATCH_SAMPLES];
    uint32_t pos = 0;

    while (pos < count) {
        uint32_t i, chunk = count - pos;
        int wanted, sent;

        if (chunk > SCRATCH_SAMPLES)
            chunk = SCRATCH_SAMPLES;
        for (i = 0; i < chunk; ++i) {
            uint32_t rng = cfg_cli_dither_rng;
            float r1, r2, x;
            int32_t v;

            rng ^= rng << 13;
            rng ^= rng >> 17;
            rng ^= rng << 5;
            r1 = (float)(rng >> 8) * (1.0f / 16777216.0f);
            rng ^= rng << 13;
            rng ^= rng >> 17;
            rng ^= rng << 5;
            r2 = (float)(rng >> 8) * (1.0f / 16777216.0f);
            cfg_cli_dither_rng = rng;

            x = samples[pos + i];
            if (x > 1.0f)
                x = 1.0f;
            else if (x < -1.0f)
                x = -1.0f;
            v = cfg_cli_round_float(x * 32767.0f + (r1 - r2));
            if (v > 32767)
                v = 32767;
            else if (v < -32768)
                v = -32768;
            scratch[i] = (int16_t)v;
        }

        wanted = (int)(chunk * sizeof(int16_t));
        sent = 0;
        while (sent < wanted) {
            int n = std_write(dpm.fd, (char *)scratch + sent, wanted - sent);
            if (n == -1 && errno == EINTR)
                continue;
            if (n <= 0) {
                ctl->cmsg(CMSG_ERROR, VERB_NORMAL, "%s: %s",
                          dpm.name, strerror(errno));
                return -1;
            }
            sent += n;
        }
        pos += chunk;
    }
    return (int)(count * sizeof(int16_t));
}
#endif

#ifdef __W32G__
extern char *w32g_output_dir;
extern int w32g_auto_output_mode;
#endif

/*************************************************************************/

static char *orig_RIFFheader=
  "RIFF" "\377\377\377\377"
  "WAVE" "fmt " "\020\000\000\000" "\001\000"
  /* 22: channels */ "\001\000"
  /* 24: frequency */ "xxxx"
  /* 28: bytes/second */ "xxxx"
  /* 32: bytes/sample */ "\004\000"
  /* 34: bits/sample */ "\020\000"
  "data" "\377\377\377\377"
;


/* We support follows WAVE format:
 * 8 bit unsigned pcm
 * 16 bit signed pcm (little endian)
 * A-law
 * U-law
 */

/* Windows WAVE File Encoding Tags */
#define WAVE_FORMAT_PCM       0x01
#define WAVE_FORMAT_ALAW      0x06
#define WAVE_FORMAT_MULAW     0x07


static int wav_output_open(const char *fname)
{
  int t;
  char RIFFheader[44];
  int fd;

  if(strcmp(fname, "-") == 0)
    fd = 1; /* data to stdout */
  else {
    /* Open the audio file */
    fd = open(fname, FILE_OUTPUT_MODE);
    if(fd < 0) {
      ctl->cmsg(CMSG_ERROR, VERB_NORMAL, "%s: %s",
		fname, strerror(errno));
      return -1;
    }
  }

  /* Generate a (rather non-standard) RIFF header. We don't know yet
     what the block lengths will be. We'll fix that at close if this
     is a seekable file. */

  memcpy(RIFFheader, orig_RIFFheader, 44);

  if(dpm.encoding & PE_ALAW)
    RIFFheader[20] = WAVE_FORMAT_ALAW;
  else if(dpm.encoding & PE_ULAW)
    RIFFheader[20] = WAVE_FORMAT_MULAW;
  else
    RIFFheader[20] = WAVE_FORMAT_PCM;

  if(dpm.encoding & PE_MONO)
    RIFFheader[22] = 1;
  else
    RIFFheader[22] = 2;

  *((int *)(RIFFheader+24)) = LE_LONG(dpm.rate);

  t = dpm.rate;
#ifdef SYNTHDECK_CFG_CLI
  if(!(dpm.encoding & PE_MONO)) t *= 2;
  t *= 2;
  *((int *)(RIFFheader+28)) = LE_LONG(t);

  t = 2;
  RIFFheader[34] = 16;
  if(!(dpm.encoding & PE_MONO))
    t *= 2;
  RIFFheader[32] = t;
#else
  if(!(dpm.encoding & PE_MONO)) t *= 2;
  if(dpm.encoding & PE_24BIT)   t *= 3;
  else if(dpm.encoding & PE_16BIT)   t *= 2;
  *((int *)(RIFFheader+28)) = LE_LONG(t);

  if(dpm.encoding & PE_16BIT)
    t = 2;
  else if(dpm.encoding & PE_24BIT)
    t = 3;
  else
    t = 1;
  RIFFheader[34] = t * 8;
  if(!(dpm.encoding & PE_MONO))
    t *= 2;
  RIFFheader[32] = t;
#endif

  if(write_all(fd, RIFFheader, 44) == -1) {
    ctl->cmsg(CMSG_ERROR, VERB_NORMAL, "%s: write: %s",
	      fname, strerror(errno));
    if (fd != 1)
      close(fd);
    return -1;
  }

  /* Reset the length counter */
  bytes_output = 0;
  next_bytes = bytes_output + UPDATE_HEADER_STEP;
  already_warning_lseek = 0;

  return fd;
}

static int auto_wav_output_open(const char *input_filename)
{
  char *output_filename;

#ifndef __W32G__
  output_filename = create_auto_output_name(
#if defined(__ANDROID_API__) && !defined(SYNTHDECK_CFG_CLI)
	  "/sdcard/pitato.wav"
#else
	  input_filename
#endif
	  ,"wav",NULL,0);
#else
  output_filename = create_auto_output_name(input_filename,"wav",w32g_output_dir,w32g_auto_output_mode);
#endif
  if(output_filename==NULL){
	  return -1;
  }
  if((dpm.fd = wav_output_open(output_filename)) == -1) {
    free(output_filename);
    return -1;
  }
  if(dpm.name != NULL)
    free(dpm.name);
  dpm.name = output_filename;
  ctl->cmsg(CMSG_INFO, VERB_NORMAL, "Output %s", dpm.name);
  return 0;
}

static int open_output(void)
{
    int include_enc, exclude_enc;

    include_enc = exclude_enc = 0;
    if(dpm.encoding & (PE_16BIT | PE_24BIT))
    {
#ifdef LITTLE_ENDIAN
	exclude_enc = PE_BYTESWAP;
#else
	include_enc = PE_BYTESWAP;
#endif /* LITTLE_ENDIAN */
	include_enc |= PE_SIGNED;
    }
	else if(!(dpm.encoding & (PE_ULAW|PE_ALAW)))
    {
	exclude_enc = PE_SIGNED;
    }

    dpm.encoding = validate_encoding(dpm.encoding, include_enc, exclude_enc);

#ifdef SYNTHDECK_CFG_CLI
    /* Match droid_a.c/live Android: render in float through the shared
     * limiter, then quantize to the PCM16 WAV container below. */
    dpm.encoding &= ~(PE_16BIT | PE_24BIT | PE_ULAW | PE_ALAW | PE_BYTESWAP);
    dpm.encoding |= PE_FLOAT;
    reset_mix_limiter();
    cfg_cli_reset_dither();
#endif

#ifndef __W32G__
    if(dpm.name == NULL) {
      dpm.flag |= PF_AUTO_SPLIT_FILE;
    } else {
      dpm.flag &= ~PF_AUTO_SPLIT_FILE;
      if((dpm.fd = wav_output_open(dpm.name)) == -1)
	return -1;
    }
#else
	if(w32g_auto_output_mode>0){
      dpm.flag |= PF_AUTO_SPLIT_FILE;
      dpm.name = NULL;
    } else {
      dpm.flag &= ~PF_AUTO_SPLIT_FILE;
      if((dpm.fd = wav_output_open(dpm.name)) == -1)
		return -1;
    }
#endif

    return 0;
}

static int update_header(void)
{
    off_t save_point;
    int32 tmp;

    if(already_warning_lseek)
	return 0;

    save_point = lseek(dpm.fd, 0, SEEK_CUR);
    if(save_point == -1 || lseek(dpm.fd, 4, SEEK_SET) == -1)
    {
	ctl->cmsg(CMSG_WARNING, VERB_VERBOSE,
		  "Warning: %s: %s: Can't make valid header",
		  dpm.name, strerror(errno));
	already_warning_lseek = 1;
	return 0;
    }

    tmp = LE_LONG(bytes_output + 44 - 8);
    if(write_all(dpm.fd, (char *)&tmp, 4) == -1)
    {
	lseek(dpm.fd, save_point, SEEK_SET);
	return -1;
    }
    if(lseek(dpm.fd, 40, SEEK_SET) == -1)
    {
	lseek(dpm.fd, save_point, SEEK_SET);
	return -1;
    }
    tmp = LE_LONG(bytes_output);
    if(write_all(dpm.fd, (char *)&tmp, 4) == -1)
    {
	lseek(dpm.fd, save_point, SEEK_SET);
	return -1;
    }

    if(lseek(dpm.fd, save_point, SEEK_SET) == -1)
	return -1;
    ctl->cmsg(CMSG_INFO, VERB_DEBUG,
	      "%s: Update RIFF WAVE header (size=%d)", dpm.name, bytes_output);

    return 0;
}

static int output_data(char *buf, int32 bytes)
{

#ifdef SYNTHDECK_CFG_CLI
    int n;

    if(dpm.fd == -1)
      return -1;
    if(bytes <= 0)
      return 0;
    n = cfg_cli_write_s16((const float *)buf,
                          (uint32_t)bytes / (uint32_t)sizeof(float));
    if(n == -1)
      return -1;
    add_bytes_output((uint32)n);
#else
    int n;

    if(dpm.fd == -1)
      return -1;
    if(bytes <= 0)
      return 0;

    n = write_all(dpm.fd, buf, bytes);
    if(n == -1)
    {
	ctl->cmsg(CMSG_ERROR, VERB_NORMAL, "%s: %s",
		  dpm.name, strerror(errno));
	return -1;
    }

    add_bytes_output((uint32)n);
#endif

#if UPDATE_HEADER_STEP > 0
    if(next_bytes != 0 && bytes_output >= next_bytes)
    {
	if(update_header() == -1)
	    return -1;
	if(bytes_output >= MAX_RIFF_DATA_BYTES - UPDATE_HEADER_STEP)
	    next_bytes = 0;
	else
	    next_bytes = bytes_output + UPDATE_HEADER_STEP;
    }
#endif /* UPDATE_HEADER_STEP */
    return n;
}

static void close_output(void)
{
    if(dpm.fd != 1 && /* We don't close stdout */
       dpm.fd != -1)
    {
	update_header();
	close(dpm.fd);
	dpm.fd = -1;
    }
}

static int acntl(int request, void *arg)
{
  switch(request) {
  case PM_REQ_PLAY_START:
#ifdef SYNTHDECK_CFG_CLI
    reset_mix_limiter();
    cfg_cli_reset_dither();
#endif
    if(dpm.flag & PF_AUTO_SPLIT_FILE){
      if(  ( NULL == current_file_info ) || (NULL == current_file_info->filename ) )
        return auto_wav_output_open("Output.mid");
      return auto_wav_output_open(current_file_info->filename);
   }
    return 0;
  case PM_REQ_PLAY_END:
    if(dpm.flag & PF_AUTO_SPLIT_FILE)
      close_output();
    return 0;
  case PM_REQ_DISCARD:
#ifdef SYNTHDECK_CFG_CLI
    reset_mix_limiter();
#endif
    return 0;
  }
  return -1;
}
