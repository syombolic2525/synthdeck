#ifndef _TIMIDITY_HELPER_H_
#define _TIMIDITY_HELPER_H_
#include <stdint.h>
	extern int getMono();
	extern int getSixteen();
	extern int getSampleRate();
	extern void controller(int aa);
	extern int nativePush(char* buf, int nframes);
	extern int nativePushFloat(const float* buf, int nsamples, int channels);
	extern int getBuffer();
	extern int64_t getPlayedFrames(void);
	extern void flushIt(void);
	extern int droid_ready_to_render_song(void);
	extern void finishAE();
	extern void setMaxTime(int time);
	extern void setCurrTime(int time, int v);
	extern void sendMaxVoice(int mv);
	extern void setCurrLyric(char* lyric);
	extern void setProgram(int ch, int prog);
	extern void setBank(int ch, int bank);
	extern void setDrum(int ch, int isDrum);
	extern void setVol(int ch, int vol);
	extern void sendTempo(int t, int tr);
	extern void sendKey(int k);
	extern int getVerbosity();
	extern void andro_timidity_log_print(const char* tag, const char* fmt, ...);
	extern void andro_timidity_cmsg_print(const char* msg);
	extern void droid_set_channel_mute(int ch, int mute);
	extern void droid_clear_channel_mutes(void);
	extern int droid_channel_voice_count(int ch);
	extern void droid_fill_channel_activity(int *out, int count);
	extern void droid_fill_active_notes(int *out);
	extern long long droid_playback_time_ms(void);
	extern long long droid_playback_time_ms_with_played(long long played_frames);
	extern int droid_playback_epoch(void);
	extern void droid_queue_push(int cmd, int arg);
	extern int droid_queue_empty(void);
	extern void droid_queue_clear(void);
	extern void droid_queue_program_override(int ch, int prog);
	extern void droid_queue_volume_override(int ch, int vol);
	extern void droid_apply_pending_overrides(void);
	extern void droid_clear_pending_overrides(void);
	extern void droid_queue_ext_inst_override(int ch, int kind, const char *path, int is_drum, int sf_bank, int sf_preset, int sf_keynote, int amp, int pan, int note);
	extern void droid_queue_ext_drum_override(int ch, int count, const int *keys, const int *kinds, const char *const *paths, const int *sf_banks, const int *sf_presets, const int *sf_keys, const int *amps, const int *pans, const int *notes);
#endif
