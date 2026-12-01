#ifndef _TIMIDITY_HELPER_H_
#define _TIMIDITY_HELPER_H_
	extern int getMono();
	extern int getSixteen();
	extern int getSampleRate();
	extern void controller(int aa);
	extern int nativePush(char* buf, int nframes);
	extern int getBuffer();
	extern void flushIt(void);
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
	extern void droid_fill_active_notes(int *out);
	extern long long droid_playback_time_ms(void);
#endif
