/*
   TiMidity++ -- MIDI to WAVE converter and player
   Copyright (C) 1999-2004 Masanao Izumo <iz@onicos.co.jp>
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
   Foundation, Inc., 59 Temple Place, Suite 330, Boston, MA 02111-1307 USA

   dumb_c.c
   Minimal control mode -- no interaction, just prints out messages.
 */
#ifdef HAVE_CONFIG_H
#include "config.h"
#endif /* HAVE_CONFIG_H */
#include <stdio.h>
#include <stdlib.h>
#include <stdarg.h>
#ifndef NO_STRING_H
#include <string.h>
#else
#include <strings.h>
#endif
//#include <android/log.h>
#include "timidity.h"
#include "common.h"
#include "output.h"
#include "controls.h"
#include "instrum.h"
#include "playmidi.h"
#include "readmidi.h"
#include "aq.h"

#include "helper.h"

#define CTL_STATUS_UPDATE -98
#define CTL_STATUS_INIT -99

static int ctl_open(int using_stdin, int using_stdout);
static void ctl_close(void);
static int ctl_read(int32 *valp);
static int cmsg(int type, int verbosity_level, char *fmt, ...);
static void ctl_total_time(long tt);
static void ctl_file_name(char *name);
static void ctl_current_time(int ct, int v);
static void ctl_lyric(int lyricid);
static void ctl_max_voices(int mv);
static void ctl_key_offset(int offset);
static void ctl_event(CtlEvent *e);
static void ctl_program(int ch, int prog, char *comm, unsigned int banks);
static int ctl_pass_playing_list(int number_of_files, char *list_of_files[]);
static char lyric_buf[300]={0};
static int lyric_col = 2;
char *curr_list_of_files[1];
int curr_number_of_files;
int droid_rc=0;
int droid_arg=0;
/**********************************/
/* export the interface functions */

#define ctl droid_control_mode

ControlMode ctl=
{
	"droid interface", 'r',
	"droid",
	1,0,0,
	0,
	ctl_open,
	ctl_close,
	ctl_pass_playing_list,
	ctl_read,
	NULL,
	cmsg,
	ctl_event
};

/*
 * interface_<id>_loader();
 */
/*ARGSUSED*/
static int ctl_open(int using_stdin, int using_stdout)
{
	ctl.opened=1;
	return 0;
}
static void ctl_close(void)
{
	ctl.opened=0;
}
static void ctl_total_time(long tt)
{
	int mins, secs;
	if (ctl.trace_playing)
	{
		secs=(int)(tt/play_mode->rate);
		mins=secs/60;
		secs-=mins*60;
		cmsg(CMSG_INFO, VERB_NORMAL,
				"Total playing time: %3d min %02d s", mins, secs);
	}
	setMaxTime((int)(tt/play_mode->rate));
}

static void ctl_file_name(char *name)
{
	if (ctl.verbosity>=0 || ctl.trace_playing)
		cmsg(CMSG_INFO, VERB_NORMAL, "Playing %s", name);
}

static void ctl_current_time(int secs, int v)
{
	setCurrTime(secs, v);
}
static void ctl_max_voices(int voices) {
	sendMaxVoice(voices);
}
static void ctl_lyric(int lyricid)
{
	char *lyric;

	lyric = event2string(lyricid);
	if(lyric != NULL)
	{
		if(lyric[0] == ME_KARAOKE_LYRIC)
		{
			if(lyric[1] == '/' || lyric[1] == '\\')
			{
				lyric_buf[0] = 'N';
				lyric_buf[1] = ' ';
				snprintf(lyric_buf + 2, sizeof (lyric_buf) - 2, "%s", lyric + 2);
				setCurrLyric(lyric_buf);
				lyric_col = strlen(lyric + 2) + 2;
			}
			else if(lyric[1] == '@')
			{
				lyric_buf[0] = 'Q';
				lyric_buf[1] = ' ';
				if(lyric[2] == 'L')
					snprintf(lyric_buf + 2, sizeof (lyric_buf) - 2, "Language: %s", lyric + 3);
				else if(lyric[2] == 'T')
					snprintf(lyric_buf + 2, sizeof (lyric_buf) - 2, "Title: %s", lyric + 3);
				else
					snprintf(lyric_buf + 2, sizeof (lyric_buf) - 2, "%s", lyric + 1);
				setCurrLyric(lyric_buf);
			}
			else
			{
				lyric_buf[0] = 'L';
				lyric_buf[1] = ' ';
				/* Bounds check before using lyric_col as an offset: the old
				 * code passed (sizeof(lyric_buf) - lyric_col) straight to
				 * snprintf, so a lyric_col past the end of the buffer turned
				 * the size into a huge size_t and wrote past the 300-byte
				 * BSS buffer (audit N2). */
				if (lyric_col < 2 || lyric_col >= (int)sizeof(lyric_buf) - 1)
					lyric_col = 2;
				snprintf(lyric_buf + lyric_col, sizeof (lyric_buf) - (size_t)lyric_col, "%s", lyric + 1);
				lyric_col = (int)strlen(lyric_buf);
				setCurrLyric(lyric_buf);
			}
		}
		else
		{
			if(lyric[0] == ME_CHORUS_TEXT || lyric[0] == ME_INSERT_TEXT)
				lyric_col = 0;
			if (lyric_col < 0 || lyric_col >= (int)sizeof(lyric_buf) - 1)
				lyric_col = 0;
			snprintf(lyric_buf + lyric_col, sizeof (lyric_buf) - (size_t)lyric_col, "%s", lyric + 1);
			lyric_col = (int)strlen(lyric_buf);
			setCurrLyric(lyric_buf);
		}
	}
}
static void ctl_program(int ch, int prog, char *comm, unsigned int banks)
{
	setProgram(ch, prog);
	/* 'banks' packs bank | bank_lsb << 8 | bank_msb << 16; the mixer only
	 * shows the effective bank, which is what TiMidity actually plays. */
	setBank(ch, (int)(banks & 0xff));
}
static void ctl_drumpart(int ch, int isdrum)
{
	setDrum(ch, isdrum);
}
static void ctl_volume(int ch, int vol)
{
	setVol(ch, vol);
}
static void ctl_tempo(int t, int tr)
{
	static int lasttempo = CTL_STATUS_UPDATE;
	static int lastratio = CTL_STATUS_UPDATE;

	if (t == CTL_STATUS_UPDATE)
		t = lasttempo;
	else
		lasttempo = t;
	if (tr == CTL_STATUS_UPDATE)
		tr = lastratio;
	else
		lastratio = tr;

	sendTempo(t, tr);
}
static void ctl_key_offset(int offset) {
	sendKey(offset);
	return;
}
static void ctl_event(CtlEvent *e)
{
	switch(e->type)
	{
		case CTLE_NOW_LOADING:
			ctl_file_name((char *)e->v1);
			break;
		case CTLE_PLAY_START:
			ctl_total_time(e->v1);
			break;
		case CTLE_DRUMPART:
			ctl_drumpart((int)e->v1, (int)e->v2);
			break;
		case CTLE_CURRENT_TIME:
			ctl_current_time((int)e->v1, (int)e->v2);
			break;
		case CTLE_MAXVOICES:
			ctl_max_voices((int)e->v1);
			break;
		case CTLE_TEMPO:
			ctl_tempo((int) e->v1, CTL_STATUS_UPDATE);
			break;
		case CTLE_TIME_RATIO:
			ctl_tempo(CTL_STATUS_UPDATE, (int) e->v1);
			break;
		case CTLE_VOLUME:
			ctl_volume((int)e->v1, (int)e->v2);
			break;
		case CTLE_PROGRAM:
			ctl_program((int)e->v1, (int)e->v2, (char *)e->v3, (unsigned int)e->v4);
			break;
		case CTLE_KEY_OFFSET:
			ctl_key_offset((int)e->v1);
			break;
#ifndef CFG_FOR_SF
		case CTLE_LYRIC:
			ctl_lyric((int)e->v1);
			break;
#endif
	}
}
/*ARGSUSED*/
static int ctl_read(int32 *valp)
{
	int ret;
	/* Acquire-load the command word, read its argument, then clear with
	 * release ordering. The producer (controlTimidity) publishes the
	 * argument before the command word, so this can never observe a new
	 * command paired with a stale argument (audit N4). */
	ret = __atomic_load_n(&droid_rc, __ATOMIC_ACQUIRE);
	if (ret != RC_NONE) {
		*valp = (int32)droid_arg;
		__atomic_store_n(&droid_arg, 0, __ATOMIC_RELAXED);
		__atomic_store_n(&droid_rc, RC_NONE, __ATOMIC_RELEASE);
		return ret;
	}
	return RC_NONE;
}

int play_list(int number_of_files, char *list_of_files[])
{
	lyric_col=2;
	memset(&lyric_buf, 0, 300);
	return ctl_pass_playing_list(number_of_files, list_of_files);
}
static int ctl_pass_playing_list(int number_of_files, char *list_of_files[]) {
	if(number_of_files)
		return play_midi_file(list_of_files[0]);
	return 0;

}
static int cmsg(int type, int verbosity_level, char *fmt, ...)
{
	if(getVerbosity() < verbosity_level)
	{
		return 0;
	}
	va_list ap;
	va_start(ap, fmt);
	char *buffer = NULL;
	int printed = vasprintf(&buffer, fmt, ap);
	va_end(ap);
	if (printed >= 0 && buffer != NULL)
	{
		andro_timidity_cmsg_print(buffer);
		free(buffer);
	}
	return 0;
}
/* Mixer/monitoring helpers used by the JNI bridge. They live here because
 * this file already pulls in playmidi.h, which owns the channel bitmask and
 * the live voice table. */
void droid_set_channel_mute(int ch, int mute)
{
	if (ch < 0 || ch >= MAX_CHANNELS)
		return;
	if (mute)
		SET_CHANNELMASK(channel_mute, ch);
	else
		UNSET_CHANNELMASK(channel_mute, ch);
}
void droid_clear_channel_mutes(void)
{
	CLEAR_CHANNELMASK(channel_mute);
}
int droid_channel_voice_count(int ch)
{
	int i, n = 0;
	if (ch < 0 || ch >= MAX_CHANNELS || voice == NULL)
		return 0;
	for (i = 0; i < upper_voices; i++)
		if (voice[i].status != VOICE_FREE && voice[i].channel == ch)
			n++;
	return n;
}
ControlMode *interface_r_loader(void)
{
	return &ctl;
}

/* One 128-bit note mask per channel: out[ch*4 + (note>>5)] bit (note&31).
 * The piano-roll view polls this instead of touching the voice table. */
void droid_fill_active_notes(int *out)
{
	int i;
	if (out == NULL) return;
	memset(out, 0, sizeof(int) * MAX_CHANNELS * 4);
	if (voice == NULL) return;
	for (i = 0; i < upper_voices; i++) {
		int ch, note;
		if (voice[i].status == VOICE_FREE) continue;
		ch = voice[i].channel;
		note = voice[i].note;
		if (ch < 0 || ch >= MAX_CHANNELS || note < 0 || note >= 128) continue;
		out[ch * 4 + (note >> 5)] |= 1 << (note & 31);
	}
}

/* Exact speaker-synced MIDI time in original-tempo milliseconds for lookahead
 * piano roll synchronisation: subtracts buffered AudioTrack latency so notes
 * strike the keyboard at the exact instant the sound is heard. */
extern int32 current_sample;

long long droid_playback_time_ms(void)
{
	if (play_mode == NULL || play_mode->rate <= 0) return -1LL;
	double ratio = midi_time_ratio > 0.0 ? midi_time_ratio : 1.0;
	int32 filled = aq_filled();
	if (filled < 0) filled = 0;
	int32 max_clamp = play_mode->rate * 2;
	if (filled > max_clamp) filled = max_clamp;
	double audible = (double)current_sample - (double)filled;
	if (audible < 0.0) audible = 0.0;
	return (long long)(audible * 1000.0 / (ratio * (double)play_mode->rate));
}
