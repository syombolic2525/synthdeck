#include <stdio.h>
#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <string.h>
#include <stdint.h>
#include <stdlib.h>
#include <stdarg.h>
#include <pthread.h>
#include "helper.h"

typedef double FLOAT_T;

#define MAX_CHANNELS 32
// So libtimidityplusplus doesn't have to have any android libs
void andro_timidity_log_print(const char* tag, const char* fmt, ...)
{ 
	va_list listPointer;
	va_start(listPointer, fmt);
	__android_log_vprint(ANDROID_LOG_ERROR, tag, fmt, listPointer);
	va_end (listPointer);
}

extern int sfkl_Decode(const char *InFileName, const char *ReqOutFileName);

/* Direct linkage: the TiMidity++ engine, its droid output driver and this
 * JNI bridge are now built into a single shared library. The previous
 * dlopen()/dlsym() indirection (audit items N5/N6/N8) was removed: there is
 * no partially initialised handle, no absolute-path dlopen that breaks when
 * extractNativeLibs=false, and every missing symbol is a link error instead
 * of a silent NULL at runtime. */
extern void timidity_start_initialize(void);
extern int timidity_pre_load_configuration(void);
extern int timidity_post_load_configuration(void);
extern void timidity_init_player(void);
extern int timidity_play_main(int nfiles, char **files);
extern int play_list(int number_of_files, char *list_of_files[]);
extern int set_current_resampler(int type);
extern void midi_program_change(int ch, int prog);
extern void midi_volume_change(int ch, int prog);

extern int droid_rc;
extern int droid_arg;
extern int got_a_configuration;
extern FLOAT_T midi_time_ratio;
extern int opt_preserve_silence;
extern int32_t amplification;
extern int voices;
extern int max_voices;
extern int opt_reverb_control;
extern int opt_chorus_control;
extern int opt_surround_chorus;
extern int effect_lr_mode;

char* configFile;
char* configFile2;
int sixteen;
int mono;
int outputOpen = 0;
int shouldFreeInsts = 1;
int verbosity = -1;
int droid_desired_pause = 0;

static jclass pushClazz;
static jmethodID pushBuffit;
static jmethodID flushId;
static jmethodID buffId;
static jmethodID controlId;
static jmethodID rateId;
static jmethodID finishId;
static jmethodID seekInitId;
static jmethodID updateSeekId;
static jmethodID pushLyricId;
static jmethodID updateMaxChanId;
static jmethodID updateProgId;
static jmethodID updateBankId;
static jmethodID updateVolId;
static jmethodID updateDrumId;
static jmethodID updateTempoId;
static jmethodID updateMaxVoiceId;
static jmethodID updateKeyId;
static JavaVM* mJavaVM;

static int libsLoaded = 0;
static void* libHandle;
static int badState = 0;

static jmethodID pushCmsgId;

#define HELPER_LOG_TAG "TIMIDITY"

/* Fixed-size path storage: the JNI strings handed to prepareTimidity are
 * released before the engine uses the paths, so we must keep our own copies
 * (audit item N6: dangling configFile/configFile2 pointers). */
static char sConfigFile[4096];
static char sConfigFile2[4096];

/* Bounded copy helper so we never overflow the static buffers. */
static void helper_copy_path(char *dst, size_t dstSize, const char *src)
{
	if (dst == NULL || dstSize == 0) return;
	dst[0] = '\0';
	if (src == NULL) return;
	strncpy(dst, src, dstSize - 1);
	dst[dstSize - 1] = '\0';
}

/* pthread_key-based detach (audit item N7): every thread that gets attached
 * through Android_JNI_GetEnv registers itself here so that ART detaches it
 * before the thread exits. Without this, native worker threads that exit
 * while attached abort the process inside pthread key destructors. */
static pthread_key_t sThreadKey;
static pthread_once_t sThreadKeyOnce = PTHREAD_ONCE_INIT;
static void android_jni_thread_destroyed(void *value)
{
	JNIEnv *env = (JNIEnv *) value;
	if (env != NULL && mJavaVM != NULL)
	{
		(*mJavaVM)->DetachCurrentThread(mJavaVM);
	}
}
static int sThreadKeyCreated = 0;
static void android_jni_thread_key_init(void)
{
	if (pthread_key_create(&sThreadKey, android_jni_thread_destroyed) == 0)
	{
		sThreadKeyCreated = 1;
	}
	else
	{
		__android_log_print(ANDROID_LOG_ERROR, HELPER_LOG_TAG, "pthread_key_create failed");
	}
}
static void android_jni_attach_thread_once(void)
{
	pthread_once(&sThreadKeyOnce, android_jni_thread_key_init);
}

static void Android_JNI_ThreadDestroyed(void* value)
{
	/* The thread is being destroyed, detach it from the Java VM and set the mThreadKey value to NULL as required */
	JNIEnv *env = (JNIEnv*) value;
	if (env != NULL)
	{
		(*mJavaVM)->DetachCurrentThread(mJavaVM);
	}
}


// Note: It appears that TiMidity++ is multithreaded, at least enough that we have to get the env this way
static JNIEnv* Android_JNI_GetEnv(void)
{
	/* From http://developer.android.com/guide/practices/jni.html
	 * All threads are Linux threads, scheduled by the kernel.
	 * They're usually started from managed code (using Thread.start), but they can also be created elsewhere and then
	 * attached to the JavaVM. For example, a thread started with pthread_create can be attached with the
	 * JNI AttachCurrentThread or AttachCurrentThreadAsDaemon functions. Until a thread is attached, it has no JNIEnv,
	 * and cannot make JNI calls.
	 * Attaching a natively-created thread causes a java.lang.Thread object to be constructed and added to the "main"
	 * ThreadGroup, making it visible to the debugger. Calling AttachCurrentThread on an already-attached thread
	 * is a no-op.
	 * Note: You can call this function any number of times for the same thread, there's no harm in it
	 */


	JNIEnv *env = NULL;
	int status;
	if (mJavaVM == NULL)
		return NULL;
	status = (*mJavaVM)->GetEnv(mJavaVM, (void**) &env, JNI_VERSION_1_4);
	if (status == JNI_EDETACHED) {
		if ((*mJavaVM)->AttachCurrentThread(mJavaVM, &env, NULL) != 0) {
			__android_log_print(ANDROID_LOG_ERROR, HELPER_LOG_TAG, "Failed to attach thread");
			return NULL;
		}
		/* Only register pthread detach on threads that native code attached.
		 * Registering on JNI_OK (ART-managed Java threads) detaches a thread
		 * ART still owns and can abort at thread exit. */
		android_jni_attach_thread_once();
		if (sThreadKeyCreated && pthread_getspecific(sThreadKey) == NULL)
			pthread_setspecific(sThreadKey, (void*) env);
	} else if (status != JNI_OK) {
		return NULL;
	}
	return env;
}
static int Android_JNI_SetupThread(void)
{
	JNIEnv *env = Android_JNI_GetEnv();
	return env != NULL ? 1 : 0;
}
extern jint JNI_OnLoad(JavaVM* vm, void* reserved)
{
	JNIEnv *env;
	mJavaVM = vm;
	if ((*mJavaVM)->GetEnv(mJavaVM, (void**) &env, JNI_VERSION_1_4) != JNI_OK)
	{
		return -1;
	}
	android_jni_attach_thread_once();
	return JNI_VERSION_1_4;
}
extern void JNI_OnUnload(JavaVM *vm, void *reserved)
{
	JNIEnv* env = Android_JNI_GetEnv();
	(*env)->DeleteGlobalRef(env, pushClazz);
}


/* Compatibility shims. The TiMidity++ engine is linked directly into this
 * shared library now, so there is no handle to open or close. These entry
 * points are kept because JNIHandler/MusicService call them; they report
 * success so existing call sites keep their original control flow.
 *
 * Audit items N5 (dlclose(NULL) on the unloaded path) and N6 (every loadLib
 * error path leaked its jstring) are gone together with the dlopen code. */
JNIEXPORT int JNICALL
Java_com_xperia64_timidityae_JNIHandler_loadLib(JNIEnv * env, jobject  obj, jstring path)
{
	(void) env;
	(void) obj;
	(void) path;
	libsLoaded = 1;
	return 0;
}

JNIEXPORT int JNICALL
Java_com_xperia64_timidityae_JNIHandler_unloadLib(JNIEnv * env, jobject  obj)
{
	(void) env;
	(void) obj;
	return 0;
}

	JNIEXPORT int JNICALL
Java_com_xperia64_timidityae_JNIHandler_prepareTimidity(JNIEnv * env, jobject  obj, jstring config, jstring config2, jint jmono, jint jcustResamp, jint jPresSil, jint jreloading, jint jfreeInsts, jint jverbosity, jint volume)
{
	outputOpen = 0;
	if(!jreloading)
	{
		Android_JNI_SetupThread();
		if (pushClazz == NULL)
		{
			jclass localClazz = (*env)->FindClass(env, "com/xperia64/timidityae/JNIHandler");
			if (localClazz == NULL)
				return -200;
			pushClazz = (*env)->NewGlobalRef(env, localClazz);
			(*env)->DeleteLocalRef(env, localClazz);
			if (pushClazz == NULL)
				return -200;
		}
		pushBuffit=(*env)->GetStaticMethodID(env, pushClazz, "buffit", "([BI)V");
		flushId=(*env)->GetStaticMethodID(env, pushClazz, "flushTrack", "()V");
		buffId=(*env)->GetStaticMethodID(env, pushClazz, "bufferSize", "()I");
		controlId=(*env)->GetStaticMethodID(env, pushClazz, "controlCallback", "(I)V");
		buffId=(*env)->GetStaticMethodID(env, pushClazz, "bufferSize", "()I");
		rateId=(*env)->GetStaticMethodID(env, pushClazz, "getRate", "()I");
		finishId=(*env)->GetStaticMethodID(env, pushClazz, "finishCallback", "()V");
		seekInitId=(*env)->GetStaticMethodID(env, pushClazz, "initSeekBar", "(I)V");
		updateSeekId=(*env)->GetStaticMethodID(env, pushClazz, "updateSeekBar", "(II)V");
		pushLyricId=(*env)->GetStaticMethodID(env, pushClazz, "updateLyrics", "([B)V");
		updateMaxChanId=(*env)->GetStaticMethodID(env, pushClazz, "updateMaxChannels", "(I)V");
		updateProgId=(*env)->GetStaticMethodID(env, pushClazz, "updateProgramInfo", "(II)V");
		updateBankId=(*env)->GetStaticMethodID(env, pushClazz, "updateBankInfo", "(II)V");
		updateVolId=(*env)->GetStaticMethodID(env, pushClazz, "updateVolInfo", "(II)V");
		updateDrumId=(*env)->GetStaticMethodID(env, pushClazz, "updateDrumInfo", "(II)V");
		updateTempoId=(*env)->GetStaticMethodID(env, pushClazz, "updateTempo", "(II)V");
		updateMaxVoiceId=(*env)->GetStaticMethodID(env, pushClazz, "updateMaxVoice", "(I)V");
		updateKeyId=(*env)->GetStaticMethodID(env, pushClazz, "updateKey", "(I)V");
		pushCmsgId=(*env)->GetStaticMethodID(env, pushClazz, "updateCmsg", "([B)V");
	}

	mono = (int)jmono;
	sixteen = 1;
	shouldFreeInsts = (int)jfreeInsts;

	/* Keep our own copy of both paths and release the JNI strings right
	 * away. The engine reads these paths for the whole playback session,
	 * so referencing the JNI buffer (as the original code did) left a
	 * dangling pointer as soon as the strings were released (audit N6). */
	if (config != NULL) {
		const char* cfg = (*env)->GetStringUTFChars(env, config, NULL);
		helper_copy_path(sConfigFile, sizeof(sConfigFile), cfg);
		if (cfg != NULL)
			(*env)->ReleaseStringUTFChars(env, config, cfg);
	}
	if (config2 != NULL) {
		const char* cfg2 = (*env)->GetStringUTFChars(env, config2, NULL);
		helper_copy_path(sConfigFile2, sizeof(sConfigFile2), cfg2);
		if (cfg2 != NULL)
			(*env)->ReleaseStringUTFChars(env, config2, cfg2);
	}
	configFile = sConfigFile;
	configFile2 = sConfigFile2;
	verbosity = (int)jverbosity;
	{
		int err = 0;
		/* Reset polyphony/DSP globals and apply UI amplification before config
		 * loading so resetting a setting back to default takes effect on reload
		 * while manual timidity.cfg #extension opt -A still wins if present. */
		voices = 256;
		max_voices = 256;
		opt_reverb_control = 3;
		opt_chorus_control = 1;
		opt_surround_chorus = 0;
		effect_lr_mode = -1;
		amplification = (int32_t)volume;
		timidity_start_initialize();
		if ((err = timidity_pre_load_configuration()) != 0)
			return err;
		if ((err = timidity_post_load_configuration()) != 0)
			return -121;
	}
	opt_preserve_silence = (int)jPresSil;
	timidity_init_player();
	set_current_resampler((int)jcustResamp);

	return 0;
}
void setMaxChannels(int ca)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL)	return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, updateMaxChanId, ca);
}
void finishAE()
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL)	return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, finishId);
}
	JNIEXPORT int JNICALL
Java_com_xperia64_timidityae_JNIHandler_loadSongTimidity(JNIEnv * env, jobject  obj, jstring song)
{
	if (song == NULL)
		return -1;
	// Must be called once to open output. Thank you mac_main for the NULL file list thing	
	if(!outputOpen)
	{	
		setMaxChannels((int)MAX_CHANNELS);
		timidity_play_main(0, NULL);
		outputOpen=1;
	}
	char *filez[1];
	jboolean isCopy;
	filez[0]=(char*)(*env)->GetStringUTFChars(env, song, &isCopy);
	if (filez[0] == NULL)
		return -1;
	__atomic_store_n(&droid_desired_pause, 0, __ATOMIC_RELEASE);
	play_list(1,filez);
	(*env)->ReleaseStringUTFChars(env, song, filez[0]);
	finishAE();

	return 0;
}
	JNIEXPORT int JNICALL
Java_com_xperia64_timidityae_JNIHandler_setResampleTimidityNative(JNIEnv * env, jobject  obj, jint jcustResamp)
{
	return set_current_resampler(jcustResamp);
}

	JNIEXPORT int JNICALL
Java_com_xperia64_timidityae_JNIHandler_decompressSFArk(JNIEnv * env, jobject  obj, jstring jfrom, jstring jto)
{
	if (jfrom == NULL || jto == NULL)
		return -1;
	jboolean isCopy;
	const char* from = (*env)->GetStringUTFChars(env, jfrom, &isCopy); 
	const char* to = (*env)->GetStringUTFChars(env, jto, &isCopy); 
	if (from == NULL || to == NULL) {
		if (from != NULL) (*env)->ReleaseStringUTFChars(env, jfrom, from);
		if (to != NULL) (*env)->ReleaseStringUTFChars(env, jto, to);
		return -1;
	}
	int x = sfkl_Decode(from, to);
	(*env)->ReleaseStringUTFChars(env, jfrom, from);
	(*env)->ReleaseStringUTFChars(env, jto, to);
	return x;
}

	JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_setChannelTimidityNative(JNIEnv * env, jobject  obj, jint jchan, jint jprog)
{
	midi_program_change((int)jchan, (int)jprog);
}
	JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_setChannelVolumeTimidityNative(JNIEnv * env, jobject  obj, jint jchan, jint jvol)
{
	midi_volume_change((int)jchan, (int)jvol);
}
	JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_setChannelMuteTimidityNative(JNIEnv * env, jobject  obj, jint jchan, jint jmute)
{
	droid_set_channel_mute((int)jchan, (int)jmute);
}
	JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_clearChannelMutesTimidityNative(JNIEnv * env, jobject  obj)
{
	(void)env;
	(void)obj;
	droid_clear_channel_mutes();
}
	JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_getChannelActivity(JNIEnv * env, jobject  obj, jintArray out)
{
	jint buf[MAX_CHANNELS];
	int i;
	(void)obj;
	if (out == NULL || (*env)->GetArrayLength(env, out) < MAX_CHANNELS)
		return;
	for (i = 0; i < MAX_CHANNELS; i++)
		buf[i] = (jint)droid_channel_voice_count(i);
	(*env)->SetIntArrayRegion(env, out, 0, MAX_CHANNELS, buf);
}

	JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_getActiveNotes(JNIEnv * env, jobject  obj, jintArray out)
{
	jint buf[MAX_CHANNELS * 4];
	(void)obj;
	if (out == NULL || (*env)->GetArrayLength(env, out) < MAX_CHANNELS * 4)
		return;
	droid_fill_active_notes((int *)buf);
	(*env)->SetIntArrayRegion(env, out, 0, MAX_CHANNELS * 4, buf);
}
	JNIEXPORT jlong JNICALL
Java_com_xperia64_timidityae_JNIHandler_getPlaybackTimeMsTimidityNative(JNIEnv * env, jobject obj)
{
	return (jlong)droid_playback_time_ms();
}
char* getConfig()
{
	return configFile;
}
char* getConfig2()
{
	return configFile2;
}
int getFreeInsts()
{
	return shouldFreeInsts;
}
int nativePush(char* buf, int nframes)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL || buf == NULL || nframes <= 0)	{
		return -1;
	}
	jbyteArray byteArr = (*theGoodEnv)->NewByteArray(theGoodEnv, nframes);
	if (byteArr == NULL) {
		return -1;
	}
	(*theGoodEnv)->SetByteArrayRegion(theGoodEnv, byteArr , 0, nframes, (jbyte *)buf);
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, pushBuffit, byteArr, nframes);
	(*theGoodEnv)->DeleteLocalRef(theGoodEnv, byteArr);
	return 0;
}
	JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_controlTimidityNative(JNIEnv*env, jobject obj, jint jcmd, jint jcmdArg)
{
	int cmd = (int)jcmd;
	int arg = (int)jcmdArg;
	/* Dedicated idempotent pause/resume channel so AudioTrack blocking or
	 * concurrent seeks can never drop or invert pause polarity. */
	if (cmd == 9) {
		__atomic_store_n(&droid_desired_pause, 1, __ATOMIC_RELEASE);
		return;
	}
	if (cmd == 10) {
		__atomic_store_n(&droid_desired_pause, 0, __ATOMIC_RELEASE);
		return;
	}
	if (cmd == 1 || cmd == 2 || cmd == 11 || cmd == 14 || cmd == 30) {
		__atomic_store_n(&droid_desired_pause, 0, __ATOMIC_RELEASE);
	}
	if(cmd==6) // When else are samples even used w/JNI?
	{
		arg *= (int)(midi_time_ratio*getSampleRate()); // I'm not syncing that nasty float to the java side.
	}
	/* Publish the argument first, then the command word with release
	 * ordering: the engine thread reads the command word first and would
	 * otherwise be able to observe a fresh command with a stale argument
	 * (audit N4). */
	__atomic_store_n(&droid_arg, arg, __ATOMIC_RELAXED);
	__atomic_store_n(&droid_rc, cmd, __ATOMIC_RELEASE);
}
	JNIEXPORT jboolean JNICALL
Java_com_xperia64_timidityae_JNIHandler_timidityReady(JNIEnv*env, jobject obj)
{
	return ((__atomic_load_n(&droid_rc, __ATOMIC_ACQUIRE))?JNI_FALSE:JNI_TRUE);
}
void flushIt()
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL)	return;
	/* flushTrack() is declared "()V" on the Java side. The original code
	 * called CallStaticIntMethod here, which aborts under CheckJNI and has
	 * undefined behaviour on a void JNI method on 64-bit ABIs (audit N1). */
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, flushId);
}
int getBuffer()
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL)	return 0;
	int r = (int)(*theGoodEnv)->CallStaticIntMethod(theGoodEnv, pushClazz, buffId);
	return r;
}
int getMono()
{
	return mono;
}
int getSixteen()
{
	return sixteen;
}

void setMaxTime(int time)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL)	return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, seekInitId, time);
}

void setCurrTime(int time, int v)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL)	return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, updateSeekId, time, v);
}
void controller(int aa)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL)	return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, controlId, aa);
}
int getSampleRate()
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL)	return 44100;
	return (*theGoodEnv)->CallStaticIntMethod(theGoodEnv, pushClazz, rateId);
}

void setCurrLyric(char* lyric)
{
	if (lyric == NULL) return;
	int len = (int)strlen(lyric);
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL)	return;
	jbyteArray byteArr = (*theGoodEnv)->NewByteArray(theGoodEnv, len);
	if (byteArr == NULL) return;
	(*theGoodEnv)->SetByteArrayRegion(theGoodEnv, byteArr , 0, len, (jbyte *)lyric);
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, pushLyricId, byteArr);
	(*theGoodEnv)->DeleteLocalRef(theGoodEnv, byteArr);
}

void setProgram(int ch, int prog)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL)	return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, updateProgId, ch, prog);
}
void setBank(int ch, int bank)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL)	return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, updateBankId, ch, bank);
}
void setVol(int ch, int vol)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL)	return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, updateVolId, ch, vol);
}
void setDrum(int ch, int isDrum)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL)	return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, updateDrumId, ch, isDrum);
}
void sendTempo(int t, int tr)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL)	return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, updateTempoId, t, tr);
}
void sendKey(int k)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL)	return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, updateKeyId, k);
}
void sendMaxVoice(int mv)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL)	return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, updateMaxVoiceId, mv);
}

int getVerbosity()
{
	return verbosity;
}

void andro_timidity_cmsg_print(const char* msg)
{
	if (msg == NULL) return;
	int len = (int)strlen(msg);
	/* Also surface TiMidity's own diagnostics in logcat: before this they
	 * only went into the lyric buffer, which made engine problems invisible. */
	__android_log_print(ANDROID_LOG_INFO, "TiMidity", "%s", msg);
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL)	return;
	jbyteArray byteArr = (*theGoodEnv)->NewByteArray(theGoodEnv, len);
	if (byteArr == NULL) return;
	(*theGoodEnv)->SetByteArrayRegion(theGoodEnv, byteArr , 0, len, (const jbyte *)msg);
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, pushCmsgId, byteArr);
	(*theGoodEnv)->DeleteLocalRef(theGoodEnv, byteArr);
}
