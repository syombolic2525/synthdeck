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
#include <limits.h>
#include <pthread.h>
#ifndef PATH_MAX
#define PATH_MAX 4096
#endif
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
#include "miditrace.h"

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

#define DROID_CMD_QSIZE 32
typedef struct {
	int cmd;
	int arg;
} droid_cmd_t;
static pthread_mutex_t droid_cmd_lock = PTHREAD_MUTEX_INITIALIZER;
static droid_cmd_t droid_cmd_q[DROID_CMD_QSIZE];
static int droid_cmd_head = 0;
static int droid_cmd_tail = 0;
static int droid_cmd_count = 0;

void droid_queue_push(int cmd, int arg)
{
	pthread_mutex_lock(&droid_cmd_lock);
	if (droid_cmd_count < DROID_CMD_QSIZE) {
		droid_cmd_q[droid_cmd_tail].cmd = cmd;
		droid_cmd_q[droid_cmd_tail].arg = arg;
		droid_cmd_tail = (droid_cmd_tail + 1) % DROID_CMD_QSIZE;
		droid_cmd_count++;
	} else {
		/* Queue full: drop oldest pending command rather than silently failing. */
		droid_cmd_head = (droid_cmd_head + 1) % DROID_CMD_QSIZE;
		droid_cmd_q[droid_cmd_tail].cmd = cmd;
		droid_cmd_q[droid_cmd_tail].arg = arg;
		droid_cmd_tail = (droid_cmd_tail + 1) % DROID_CMD_QSIZE;
	}
	pthread_mutex_unlock(&droid_cmd_lock);
}

int droid_queue_empty(void)
{
	int empty;
	pthread_mutex_lock(&droid_cmd_lock);
	empty = (droid_cmd_count == 0);
	pthread_mutex_unlock(&droid_cmd_lock);
	return empty;
}

void droid_queue_clear(void)
{
	pthread_mutex_lock(&droid_cmd_lock);
	droid_cmd_head = 0;
	droid_cmd_tail = 0;
	droid_cmd_count = 0;
	pthread_mutex_unlock(&droid_cmd_lock);
}

static pthread_mutex_t droid_override_lock = PTHREAD_MUTEX_INITIALIZER;
static int droid_pending_prog_valid[MAX_CHANNELS];
static int droid_pending_prog_ch[MAX_CHANNELS];
static int droid_pending_prog_val[MAX_CHANNELS];
static int droid_pending_vol_valid[MAX_CHANNELS];
static int droid_pending_vol_ch[MAX_CHANNELS];
static int droid_pending_vol_val[MAX_CHANNELS];
static int droid_pending_override_any = 0;

extern void midi_program_change(int ch, int prog);
extern void midi_volume_change(int ch, int vol);
extern void midi_ext_inst_override(int ch, int kind, const char *path, int is_drum, int sf_bank, int sf_preset, int sf_keynote, int amp, int pan, int note);
extern void midi_ext_drum_override(int ch, int count, const int *keys, const int *kinds, const char *const *paths, const int *sf_banks, const int *sf_presets, const int *sf_keys, const int *amps, const int *pans, const int *notes);

typedef struct {
	int valid; /* 0=none, 1=single, 2=drum table */
	int kind;
	char path[PATH_MAX];
	int is_drum;
	int sf_bank;
	int sf_preset;
	int sf_keynote;
	int amp;
	int pan;
	int note;
	int drum_count;
	int *drum_keys;
	int *drum_kinds;
	char **drum_paths;
	int *drum_sf_banks;
	int *drum_sf_presets;
	int *drum_sf_keys;
	int *drum_amps;
	int *drum_pans;
	int *drum_notes;
} droid_pending_ext_t;

static droid_pending_ext_t droid_pending_ext[MAX_CHANNELS];

static void free_pending_ext_locked(droid_pending_ext_t *e)
{
	if (e->drum_paths != NULL) {
		for (int i = 0; i < e->drum_count; i++) free(e->drum_paths[i]);
		free(e->drum_paths);
	}
	free(e->drum_keys);
	free(e->drum_kinds);
	free(e->drum_sf_banks);
	free(e->drum_sf_presets);
	free(e->drum_sf_keys);
	free(e->drum_amps);
	free(e->drum_pans);
	free(e->drum_notes);
	memset(e, 0, sizeof(*e));
}

void droid_queue_program_override(int ch, int prog)
{
	int raw = ch & 0x7FF;
	if (raw < 0 || raw >= MAX_CHANNELS) return;
	if (prog < 0) prog = 0;
	if (prog > 127) prog = 127;
	pthread_mutex_lock(&droid_override_lock);
	free_pending_ext_locked(&droid_pending_ext[raw]);
	droid_pending_prog_valid[raw] = 1;
	droid_pending_prog_ch[raw] = ch;
	droid_pending_prog_val[raw] = prog;
	__atomic_store_n(&droid_pending_override_any, 1, __ATOMIC_RELEASE);
	pthread_mutex_unlock(&droid_override_lock);
}

void droid_queue_ext_inst_override(int ch, int kind, const char *path, int is_drum,
		int sf_bank, int sf_preset, int sf_keynote, int amp, int pan, int note)
{
	if (ch < 0 || ch >= MAX_CHANNELS || path == NULL || path[0] == '\0') return;
	pthread_mutex_lock(&droid_override_lock);
	droid_pending_prog_valid[ch] = 0;
	free_pending_ext_locked(&droid_pending_ext[ch]);
	droid_pending_ext[ch].valid = 1;
	droid_pending_ext[ch].kind = kind;
	strncpy(droid_pending_ext[ch].path, path, sizeof(droid_pending_ext[ch].path) - 1);
	droid_pending_ext[ch].path[sizeof(droid_pending_ext[ch].path) - 1] = '\0';
	droid_pending_ext[ch].is_drum = is_drum ? 1 : 0;
	droid_pending_ext[ch].sf_bank = sf_bank;
	droid_pending_ext[ch].sf_preset = sf_preset;
	droid_pending_ext[ch].sf_keynote = sf_keynote;
	droid_pending_ext[ch].amp = amp;
	droid_pending_ext[ch].pan = pan;
	droid_pending_ext[ch].note = note;
	__atomic_store_n(&droid_pending_override_any, 1, __ATOMIC_RELEASE);
	pthread_mutex_unlock(&droid_override_lock);
}

void droid_queue_ext_drum_override(int ch, int count, const int *keys, const int *kinds,
		const char *const *paths, const int *sf_banks, const int *sf_presets,
		const int *sf_keys, const int *amps, const int *pans, const int *notes)
{
	if (ch < 0 || ch >= MAX_CHANNELS || count <= 0 || count > 128 || keys == NULL || kinds == NULL || paths == NULL) return;
	droid_pending_ext_t tmp;
	memset(&tmp, 0, sizeof(tmp));
	tmp.drum_keys = (int *)calloc((size_t)count, sizeof(int));
	tmp.drum_kinds = (int *)calloc((size_t)count, sizeof(int));
	tmp.drum_paths = (char **)calloc((size_t)count, sizeof(char *));
	tmp.drum_sf_banks = (int *)calloc((size_t)count, sizeof(int));
	tmp.drum_sf_presets = (int *)calloc((size_t)count, sizeof(int));
	tmp.drum_sf_keys = (int *)calloc((size_t)count, sizeof(int));
	tmp.drum_amps = (int *)calloc((size_t)count, sizeof(int));
	tmp.drum_pans = (int *)calloc((size_t)count, sizeof(int));
	tmp.drum_notes = (int *)calloc((size_t)count, sizeof(int));
	if (!tmp.drum_keys || !tmp.drum_kinds || !tmp.drum_paths || !tmp.drum_sf_banks ||
		!tmp.drum_sf_presets || !tmp.drum_sf_keys || !tmp.drum_amps || !tmp.drum_pans || !tmp.drum_notes) {
		tmp.drum_count = count;
		free_pending_ext_locked(&tmp);
		return;
	}
	tmp.drum_count = count;
	for (int i = 0; i < count; i++) {
		tmp.drum_keys[i] = keys[i];
		tmp.drum_kinds[i] = kinds[i];
		if (paths[i] != NULL) {
			tmp.drum_paths[i] = strdup(paths[i]);
			if (tmp.drum_paths[i] == NULL) {
				free_pending_ext_locked(&tmp);
				return;
			}
		} else {
			tmp.drum_paths[i] = NULL;
		}
		tmp.drum_sf_banks[i] = sf_banks ? sf_banks[i] : 128;
		tmp.drum_sf_presets[i] = sf_presets ? sf_presets[i] : 0;
		tmp.drum_sf_keys[i] = sf_keys ? sf_keys[i] : keys[i];
		tmp.drum_amps[i] = amps ? amps[i] : -1;
		tmp.drum_pans[i] = pans ? pans[i] : -1;
		tmp.drum_notes[i] = notes ? notes[i] : -1;
	}
	tmp.valid = 2;
	tmp.is_drum = 1;
	pthread_mutex_lock(&droid_override_lock);
	droid_pending_prog_valid[ch] = 0;
	free_pending_ext_locked(&droid_pending_ext[ch]);
	droid_pending_ext[ch] = tmp;
	__atomic_store_n(&droid_pending_override_any, 1, __ATOMIC_RELEASE);
	pthread_mutex_unlock(&droid_override_lock);
}

void droid_queue_volume_override(int ch, int vol)
{
	int raw = ch & 0x7FF;
	if (raw < 0 || raw >= MAX_CHANNELS) return;
	if (vol < 0) vol = 0;
	if (vol > 127) vol = 127;
	pthread_mutex_lock(&droid_override_lock);
	droid_pending_vol_valid[raw] = 1;
	droid_pending_vol_ch[raw] = ch;
	droid_pending_vol_val[raw] = vol;
	__atomic_store_n(&droid_pending_override_any, 1, __ATOMIC_RELEASE);
	pthread_mutex_unlock(&droid_override_lock);
}

void droid_clear_pending_overrides(void)
{
	pthread_mutex_lock(&droid_override_lock);
	memset(droid_pending_prog_valid, 0, sizeof(droid_pending_prog_valid));
	memset(droid_pending_vol_valid, 0, sizeof(droid_pending_vol_valid));
	for (int i = 0; i < MAX_CHANNELS; i++)
		free_pending_ext_locked(&droid_pending_ext[i]);
	__atomic_store_n(&droid_pending_override_any, 0, __ATOMIC_RELEASE);
	pthread_mutex_unlock(&droid_override_lock);
}

void droid_apply_pending_overrides(void)
{
	if (!__atomic_load_n(&droid_pending_override_any, __ATOMIC_ACQUIRE))
		return;
	int p_valid[MAX_CHANNELS], p_ch[MAX_CHANNELS], p_val[MAX_CHANNELS];
	int v_valid[MAX_CHANNELS], v_ch[MAX_CHANNELS], v_val[MAX_CHANNELS];
	static droid_pending_ext_t ext_copy[MAX_CHANNELS];
	pthread_mutex_lock(&droid_override_lock);
	memcpy(p_valid, droid_pending_prog_valid, sizeof(p_valid));
	memcpy(p_ch, droid_pending_prog_ch, sizeof(p_ch));
	memcpy(p_val, droid_pending_prog_val, sizeof(p_val));
	memcpy(v_valid, droid_pending_vol_valid, sizeof(v_valid));
	memcpy(v_ch, droid_pending_vol_ch, sizeof(v_ch));
	memcpy(v_val, droid_pending_vol_val, sizeof(v_val));
	memcpy(ext_copy, droid_pending_ext, sizeof(ext_copy));
	memset(droid_pending_prog_valid, 0, sizeof(droid_pending_prog_valid));
	memset(droid_pending_vol_valid, 0, sizeof(droid_pending_vol_valid));
	memset(droid_pending_ext, 0, sizeof(droid_pending_ext));
	__atomic_store_n(&droid_pending_override_any, 0, __ATOMIC_RELEASE);
	pthread_mutex_unlock(&droid_override_lock);
	for (int i = 0; i < MAX_CHANNELS; i++) {
		if (p_valid[i])
			midi_program_change(p_ch[i], p_val[i]);
		if (ext_copy[i].valid == 1) {
			midi_ext_inst_override(i, ext_copy[i].kind, ext_copy[i].path,
				ext_copy[i].is_drum, ext_copy[i].sf_bank, ext_copy[i].sf_preset,
				ext_copy[i].sf_keynote, ext_copy[i].amp, ext_copy[i].pan, ext_copy[i].note);
		} else if (ext_copy[i].valid == 2) {
			midi_ext_drum_override(i, ext_copy[i].drum_count, ext_copy[i].drum_keys,
				ext_copy[i].drum_kinds, (const char *const *)ext_copy[i].drum_paths,
				ext_copy[i].drum_sf_banks, ext_copy[i].drum_sf_presets,
				ext_copy[i].drum_sf_keys, ext_copy[i].drum_amps,
				ext_copy[i].drum_pans, ext_copy[i].drum_notes);
			free_pending_ext_locked(&ext_copy[i]);
		}
		if (v_valid[i])
			midi_volume_change(v_ch[i], v_val[i]);
	}
}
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
	int mins, secs, sr = (play_mode != NULL && play_mode->rate > 0) ? play_mode->rate : 44100;
	if (ctl.trace_playing)
	{
		secs=(int)(tt/sr);
		mins=secs/60;
		secs-=mins*60;
		cmsg(CMSG_INFO, VERB_NORMAL,
				"Total playing time: %3d min %02d s", mins, secs);
	}
	setMaxTime((int)(tt/sr));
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
	if(lyric != NULL && lyric[0] != '\0')
	{
		if(lyric[0] == ME_KARAOKE_LYRIC)
		{
			if(lyric[1] == '/' || lyric[1] == '\\')
			{
				lyric_buf[0] = 'N';
				lyric_buf[1] = ' ';
				snprintf(lyric_buf + 2, sizeof (lyric_buf) - 2, "%s", lyric + 2);
				setCurrLyric(lyric_buf);
				lyric_col = (int)strlen(lyric_buf);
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
				lyric_col = 2;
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
			if (lyric[0] == ME_CHORUS_TEXT || lyric[0] == ME_INSERT_TEXT)
			{
				lyric_buf[0] = 'N';
				lyric_buf[1] = ' ';
				lyric_col = 2;
			}
			else if (lyric_col <= 2)
			{
				lyric_buf[0] = 'L';
				lyric_buf[1] = ' ';
				lyric_col = 2;
			}
			if (lyric_col < 2 || lyric_col >= (int)sizeof(lyric_buf) - 1)
				lyric_col = 2;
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
static int lasttempo = CTL_STATUS_UPDATE;
static int lastratio = CTL_STATUS_UPDATE;
static void ctl_tempo(int t, int tr)
{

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
	int ret = RC_NONE;
	int arg = 0;
	pthread_mutex_lock(&droid_cmd_lock);
	if (droid_cmd_count > 0) {
		ret = droid_cmd_q[droid_cmd_head].cmd;
		arg = droid_cmd_q[droid_cmd_head].arg;
		droid_cmd_head = (droid_cmd_head + 1) % DROID_CMD_QSIZE;
		droid_cmd_count--;
	}
	pthread_mutex_unlock(&droid_cmd_lock);
	if (ret != RC_NONE) {
		if (ret == RC_JUMP) {
			double ratio = midi_time_ratio > 0.0 ? midi_time_ratio : 1.0;
			int sr = (play_mode != NULL && play_mode->rate > 0) ? play_mode->rate : 44100;
			double samp = (double)arg * ratio * (double)sr;
			if (samp < 0.0) samp = 0.0;
			if (samp > 2147483647.0) samp = 2147483647.0;
			*valp = (int32)(samp + 0.5);
		} else {
			*valp = (int32)arg;
		}
		return ret;
	}
	return RC_NONE;
}

int play_list(int number_of_files, char *list_of_files[])
{
	lyric_col=2;
	memset(&lyric_buf, 0, 300);
	lasttempo = CTL_STATUS_UPDATE;
	lastratio = CTL_STATUS_UPDATE;
	droid_clear_pending_overrides();
	return ctl_pass_playing_list(number_of_files, list_of_files);
}
static int ctl_pass_playing_list(int number_of_files, char *list_of_files[]) {
	if(number_of_files > 0 && list_of_files != NULL && list_of_files[0] != NULL)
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
static pthread_mutex_t droid_voice_lock = PTHREAD_MUTEX_INITIALIZER;
void droid_set_channel_mute(int ch, int mute)
{
	if (ch < 0 || ch >= MAX_CHANNELS)
		return;
	pthread_mutex_lock(&droid_voice_lock);
	if (mute)
		SET_CHANNELMASK(channel_mute, ch);
	else
		UNSET_CHANNELMASK(channel_mute, ch);
	pthread_mutex_unlock(&droid_voice_lock);
}
void droid_lock_voice_table(void)
{
	pthread_mutex_lock(&droid_voice_lock);
}
void droid_unlock_voice_table(void)
{
	pthread_mutex_unlock(&droid_voice_lock);
}
void droid_clear_channel_mutes(void)
{
	pthread_mutex_lock(&droid_voice_lock);
	CLEAR_CHANNELMASK(channel_mute);
	pthread_mutex_unlock(&droid_voice_lock);
}
int droid_channel_voice_count(int ch)
{
	int i, n = 0, uv;
	if (ch < 0 || ch >= MAX_CHANNELS)
		return 0;
	pthread_mutex_lock(&droid_voice_lock);
	if (voice != NULL) {
		uv = upper_voices;
		if (uv > max_voices) uv = max_voices;
		for (i = 0; i < uv; i++)
			if (voice[i].status != VOICE_FREE && voice[i].channel == ch)
				n++;
	}
	pthread_mutex_unlock(&droid_voice_lock);
	return n;
}
void droid_fill_channel_activity(int *out, int count)
{
	int i, uv;
	if (out == NULL || count <= 0)
		return;
	memset(out, 0, sizeof(int) * (size_t)count);
	pthread_mutex_lock(&droid_voice_lock);
	if (voice != NULL) {
		uv = upper_voices;
		if (uv > max_voices) uv = max_voices;
		for (i = 0; i < uv; i++) {
			int ch;
			if (voice[i].status == VOICE_FREE)
				continue;
			ch = voice[i].channel;
			if (ch >= 0 && ch < count)
				out[ch]++;
		}
	}
	pthread_mutex_unlock(&droid_voice_lock);
}
ControlMode *interface_r_loader(void)
{
	return &ctl;
}

/* One 128-bit note mask per channel: out[ch*4 + (note>>5)] bit (note&31).
 * The piano-roll view polls this instead of touching the voice table. */
void droid_fill_active_notes(int *out)
{
	int i, uv;
	if (out == NULL) return;
	memset(out, 0, sizeof(int) * MAX_CHANNELS * 4);
	pthread_mutex_lock(&droid_voice_lock);
	if (voice != NULL) {
		uv = upper_voices;
		if (uv > max_voices) uv = max_voices;
		for (i = 0; i < uv; i++) {
			int ch, note;
			if (voice[i].status == VOICE_FREE) continue;
			ch = voice[i].channel;
			note = voice[i].note;
			if (ch < 0 || ch >= MAX_CHANNELS || note < 0 || note >= 128) continue;
			out[ch * 4 + (note >> 5)] |= (int)(1u << (note & 31));
		}
	}
	pthread_mutex_unlock(&droid_voice_lock);
}

/* Exact speaker-synced MIDI time in original-tempo milliseconds for lookahead
 * piano roll synchronisation: anchors at midi_trace.offset (updated atomically
 * on song start, seek, and speed change) plus hardware AudioTrack played frames. */
long long droid_playback_time_ms_with_played(long long played_frames)
{
	if (play_mode == NULL || play_mode->rate <= 0) return -1LL;
	double ratio = midi_time_ratio > 0.0 ? midi_time_ratio : 1.0;
	long long base = (long long)current_trace_offset_samples();
	if (base < 0) base = 0;
	long long pf = played_frames > 0 ? played_frames : 0;
	return (long long)(((double)base + (double)pf) * 1000.0 / (ratio * (double)play_mode->rate));
}

int droid_playback_epoch(void)
{
	return current_trace_epoch();
}

long long droid_playback_time_ms(void)
{
	return droid_playback_time_ms_with_played(0LL);
}
