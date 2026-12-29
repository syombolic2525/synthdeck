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

/* Direct linkage: the TiMidity++ engine, its droid output driver and this
 * JNI bridge are now built into a single shared library. The previous
 * dlopen()/dlsym() indirection (audit items N5/N6/N8) was removed: there is
 * no partially initialised handle, no absolute-path dlopen that breaks when
 * extractNativeLibs=false, and every missing symbol is a link error instead
 * of a silent NULL at runtime. */
extern void timidity_start_initialize(void);
extern void timidity_reset_options(void);
extern int timidity_pre_load_configuration(void);
extern int timidity_post_load_configuration(void);
extern void timidity_init_player(void);
extern void restore_voices(int save_voices);
extern int timidity_play_main(int nfiles, char **files);
extern int play_list(int number_of_files, char *list_of_files[]);
extern void droid_queue_clear(void);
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
extern void set_freeverb_return_percent(int percent);
extern int opt_chorus_control;
extern int opt_surround_chorus;
extern int effect_lr_mode;
extern int opt_delay_control;
extern int opt_eq_control;
extern int opt_insertion_effect;
extern int opt_drum_effect;
extern int opt_tva_attack;
extern int opt_tva_decay;
extern int opt_tva_release;
extern void sdx_set_live_override(int enabled, int preset_id, int scope,
                                  int stage_pct, int fatigue_pct, int hand_alt_pct,
                                  int groove_pct, int dynamics_pct,
                                  int density_pct, int lead_protect);
extern void sdx_get_telemetry(int out9[9]);

#define EXT_DSP_DELAY     (1 << 0)
#define EXT_DSP_EQ        (1 << 1)
#define EXT_DSP_INSERTION (1 << 2)
#define EXT_DSP_TVA       (1 << 3)
#define EXT_DSP_ALL       (EXT_DSP_DELAY | EXT_DSP_EQ | EXT_DSP_INSERTION | EXT_DSP_TVA)

static int sExtendedDspMask = 0;

static void apply_extended_dsp(int mask)
{
	opt_delay_control = (mask & EXT_DSP_DELAY) ? 1 : 0;
	opt_eq_control = (mask & EXT_DSP_EQ) ? 1 : 0;
	opt_insertion_effect = (mask & EXT_DSP_INSERTION) ? 1 : 0;
	opt_drum_effect = (mask & EXT_DSP_INSERTION) ? 1 : 0;
	opt_tva_attack = (mask & EXT_DSP_TVA) ? 1 : 0;
	opt_tva_decay = (mask & EXT_DSP_TVA) ? 1 : 0;
	opt_tva_release = (mask & EXT_DSP_TVA) ? 1 : 0;
}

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
static jmethodID pushOutputFloat;
static jmethodID flushId;
static jmethodID readyToRenderId;
static jmethodID buffId;
static jmethodID playedFramesId;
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
static jbyteArray sPushBuf = NULL;
static int sPushBufCap = 0;
static jfloatArray sPushFloatBuf = NULL;
static int sPushFloatBufCap = 0;

#define HELPER_LOG_TAG "TIMIDITY"

enum { TIMIDITY_NOT_PREPARED = -201 };
static int prepare_result = TIMIDITY_NOT_PREPARED;

static int set_prepare_result(int result)
{
	__atomic_store_n(&prepare_result, result, __ATOMIC_RELEASE);
	return result;
}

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
	(void) reserved;
	JNIEnv* env = NULL;
	if (vm != NULL && (*vm)->GetEnv(vm, (void**) &env, JNI_VERSION_1_4) == JNI_OK)
	if (env != NULL) {
		if (sPushBuf != NULL) {
			(*env)->DeleteGlobalRef(env, sPushBuf);
			sPushBuf = NULL;
			sPushBufCap = 0;
		}
		if (sPushFloatBuf != NULL) {
			(*env)->DeleteGlobalRef(env, sPushFloatBuf);
			sPushFloatBuf = NULL;
			sPushFloatBufCap = 0;
		}
		if (pushClazz != NULL) {
			(*env)->DeleteGlobalRef(env, pushClazz);
			pushClazz = NULL;
		}
	}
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
	set_prepare_result(TIMIDITY_NOT_PREPARED);
	return 0;
}

	JNIEXPORT int JNICALL
Java_com_xperia64_timidityae_JNIHandler_prepareTimidity(JNIEnv * env, jobject  obj, jstring config, jstring config2, jint jmono, jint jcustResamp, jint jPresSil, jint jreloading, jint jfreeInsts, jint jverbosity, jint volume, jint polyphony)
{
	set_prepare_result(TIMIDITY_NOT_PREPARED);
	outputOpen = 0;
	if(!jreloading || pushClazz == NULL)
	{
		Android_JNI_SetupThread();
		if (pushClazz == NULL)
		{
			jclass localClazz = (*env)->FindClass(env, "com/xperia64/timidityae/JNIHandler");
			if (localClazz == NULL) {
				if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
				return set_prepare_result(-200);
			}
			pushClazz = (*env)->NewGlobalRef(env, localClazz);
			(*env)->DeleteLocalRef(env, localClazz);
			if (pushClazz == NULL) {
				if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
				return set_prepare_result(-200);
			}
		}
#define RESOLVE_TIM_METHOD(var, name, sig) do { \
			var = (*env)->GetStaticMethodID(env, pushClazz, name, sig); \
			if (var == NULL || (*env)->ExceptionCheck(env)) { \
				(*env)->ExceptionClear(env); \
				(*env)->DeleteGlobalRef(env, pushClazz); \
				pushClazz = NULL; \
				return set_prepare_result(-200); \
			} \
		} while (0)
		RESOLVE_TIM_METHOD(pushBuffit, "buffit", "([BI)V");
		RESOLVE_TIM_METHOD(pushOutputFloat, "outputFloat", "([FII)V");
		RESOLVE_TIM_METHOD(flushId, "flushTrack", "()V");
		RESOLVE_TIM_METHOD(readyToRenderId, "readyToRenderSong", "()Z");
		RESOLVE_TIM_METHOD(buffId, "bufferSize", "()I");
		RESOLVE_TIM_METHOD(playedFramesId, "getPlayedFramesForTimidity", "()J");
		RESOLVE_TIM_METHOD(controlId, "controlCallback", "(I)V");
		RESOLVE_TIM_METHOD(rateId, "getRate", "()I");
		RESOLVE_TIM_METHOD(finishId, "finishCallback", "()V");
		RESOLVE_TIM_METHOD(seekInitId, "initSeekBar", "(I)V");
		RESOLVE_TIM_METHOD(updateSeekId, "updateSeekBar", "(II)V");
		RESOLVE_TIM_METHOD(pushLyricId, "updateLyrics", "([B)V");
		RESOLVE_TIM_METHOD(updateMaxChanId, "updateMaxChannels", "(I)V");
		RESOLVE_TIM_METHOD(updateProgId, "updateProgramInfo", "(II)V");
		RESOLVE_TIM_METHOD(updateBankId, "updateBankInfo", "(II)V");
		RESOLVE_TIM_METHOD(updateVolId, "updateVolInfo", "(II)V");
		RESOLVE_TIM_METHOD(updateDrumId, "updateDrumInfo", "(II)V");
		RESOLVE_TIM_METHOD(updateTempoId, "updateTempo", "(II)V");
		RESOLVE_TIM_METHOD(updateMaxVoiceId, "updateMaxVoice", "(I)V");
		RESOLVE_TIM_METHOD(updateKeyId, "updateKey", "(I)V");
		RESOLVE_TIM_METHOD(pushCmsgId, "updateCmsg", "([B)V");
#undef RESOLVE_TIM_METHOD
	}

	mono = (int)jmono;
	sixteen = 1;
	shouldFreeInsts = (int)jfreeInsts;

	/* Keep our own copy of both paths and release the JNI strings right
	 * away. The engine reads these paths for the whole playback session,
	 * so referencing the JNI buffer (as the original code did) left a
	 * dangling pointer as soon as the strings were released (audit N6). */
	sConfigFile[0] = '\0'; sConfigFile2[0] = '\0'; if (config != NULL) {
		const char* cfg = (*env)->GetStringUTFChars(env, config, NULL);
		if (cfg == NULL) {
			if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
			return set_prepare_result(-1);
		}
		helper_copy_path(sConfigFile, sizeof(sConfigFile), cfg);
		(*env)->ReleaseStringUTFChars(env, config, cfg);
	}
	if (config2 != NULL) {
		const char* cfg2 = (*env)->GetStringUTFChars(env, config2, NULL);
		if (cfg2 == NULL) {
			if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
			return set_prepare_result(-1);
		}
		helper_copy_path(sConfigFile2, sizeof(sConfigFile2), cfg2);
		(*env)->ReleaseStringUTFChars(env, config2, cfg2);
	}
	configFile = sConfigFile;
	configFile2 = sConfigFile2;
	verbosity = (int)jverbosity;
	{
		int err = 0;
		/* timidity_start_initialize() clears prior SoundFonts/banks/maps,
		 * resets configurable options to compile-time defaults, and resets
		 * got_a_configuration = 0 on reload before loading the new cfg. */
		timidity_start_initialize();
		timidity_reset_options();
		apply_extended_dsp(__atomic_load_n(&sExtendedDspMask, __ATOMIC_ACQUIRE));
		/* Apply UI amplification after reset so resetting a setting back to
		 * default takes effect on reload while manual timidity.cfg
		 * #extension opt -A still wins if present. */
		amplification = (int32_t)volume;
		if ((err = timidity_pre_load_configuration()) != 0) {
			got_a_configuration = 0;
			andro_timidity_log_print(HELPER_LOG_TAG, "TiMidity++ configuration pre-load failed (%d): %s", err, configFile2);
			return set_prepare_result(err);
		}
		if ((err = timidity_post_load_configuration()) != 0) {
			got_a_configuration = 0;
			andro_timidity_log_print(HELPER_LOG_TAG, "TiMidity++ configuration post-load failed (%d): %s", err, configFile2);
			return set_prepare_result(-121);
		}
	}
	opt_preserve_silence = (int)jPresSil;
	/* Zero follows the loaded cfg (or engine default). A positive UI limit
	 * also works with a hand-written cfg, without changing that file. */
	if (polyphony > 0)
		voices = max_voices = polyphony < 8 ? 8 : (polyphony > 1024 ? 1024 : polyphony);
	timidity_init_player();
	/* The adaptive voice reducer remembers its baseline across reloads. */
	restore_voices(1);
	sendMaxVoice(voices);
	set_current_resampler((int)jcustResamp);

	return set_prepare_result(0);
}
void setMaxChannels(int ca)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL || updateMaxChanId == NULL) return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, updateMaxChanId, ca);
	if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) (*theGoodEnv)->ExceptionClear(theGoodEnv);
}
void finishAE()
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL || finishId == NULL) return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, finishId);
	if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) (*theGoodEnv)->ExceptionClear(theGoodEnv);
}
	JNIEXPORT int JNICALL
Java_com_xperia64_timidityae_JNIHandler_loadSongTimidity(JNIEnv * env, jobject  obj, jstring song)
{
	if (song == NULL)
		return -1;
	int result = __atomic_load_n(&prepare_result, __ATOMIC_ACQUIRE);
	if (result != 0) {
		andro_timidity_log_print(HELPER_LOG_TAG, "TiMidity++ playback requires successful preparation (%d)", result);
		return result;
	}

	/* An empty playlist initializes the output before the first song. */
	if (!outputOpen) {
		setMaxChannels((int)MAX_CHANNELS);
		result = timidity_play_main(0, NULL);
		if (result != 0) {
			andro_timidity_log_print(HELPER_LOG_TAG, "TiMidity++ output initialization failed (%d)", result);
			return result;
		}
		outputOpen = 1;
	}
	char *filez[1];
	jboolean isCopy;
	filez[0]=(char*)(*env)->GetStringUTFChars(env, song, &isCopy);
	if (filez[0] == NULL) {
		if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
		return -1;
	}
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

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_setFreeverbReturnNative(JNIEnv *env, jclass cls, jint percent)
{
	set_freeverb_return_percent(percent);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_setExtendedDspNative(JNIEnv *env, jclass cls, jint enabled)
{
	(void)env;
	(void)cls;
	int mask = enabled ? EXT_DSP_ALL : 0;
	__atomic_store_n(&sExtendedDspMask, mask, __ATOMIC_RELEASE);
	/* Applied atomically on the next prepareTimidity() reload to avoid
	 * mid-block torn reads of opt_* on the synthesis thread. */
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_setExtendedDspMaskNative(JNIEnv *env, jclass cls, jint mask)
{
	(void)env;
	(void)cls;
	int clamped = ((int)mask) & EXT_DSP_ALL;
	__atomic_store_n(&sExtendedDspMask, clamped, __ATOMIC_RELEASE);
	/* Applied atomically on the next prepareTimidity() reload to avoid
	 * mid-block torn reads of opt_* on the synthesis thread. */
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_setSdxLiveNative(JNIEnv *env, jclass cls,
	jint enabled, jint presetId, jint scope,
	jint stagePct, jint fatiguePct, jint handAltPct,
	jint groovePct, jint dynamicsPct,
	jint densityPct, jint leadProtect)
{
	(void)env;
	(void)cls;
	sdx_set_live_override((int)enabled, (int)presetId, (int)scope,
		(int)stagePct, (int)fatiguePct, (int)handAltPct,
		(int)groovePct, (int)dynamicsPct,
		(int)densityPct, (int)leadProtect);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_getSdxTelemetryNative(JNIEnv *env, jclass cls, jintArray outArr)
{
	(void)cls;
	if (outArr == NULL) return;
	jsize len = (*env)->GetArrayLength(env, outArr);
	if (len < 9) return;
	int tmp[9];
	sdx_get_telemetry(tmp);
	jint jtmp[9];
	for (int i = 0; i < 9; i++) jtmp[i] = (jint)tmp[i];
	(*env)->SetIntArrayRegion(env, outArr, 0, 9, jtmp);
}


	JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_setChannelTimidityNative(JNIEnv * env, jobject  obj, jint jchan, jint jprog)
{
	(void)env;
	(void)obj;
	droid_queue_program_override((int)jchan, (int)jprog);
}
	JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_setChannelExternalTimidityNative(JNIEnv *env, jobject obj,
		jint jchan, jint jkind, jstring jpath, jint jisDrum, jint jsfBank, jint jsfPreset,
		jint jsfKey, jint jamp, jint jpan, jint jnote)
{
	(void)obj;
	if (jpath == NULL) return;
	const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
	if (path == NULL) {
		if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
		return;
	}
	droid_queue_ext_inst_override((int)jchan, (int)jkind, path, (int)jisDrum,
		(int)jsfBank, (int)jsfPreset, (int)jsfKey, (int)jamp, (int)jpan, (int)jnote);
	(*env)->ReleaseStringUTFChars(env, jpath, path);
}
	JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_setChannelExternalDrumTimidityNative(JNIEnv *env, jobject obj,
		jint jchan, jintArray jkeys, jintArray jkinds, jobjectArray jpaths,
		jintArray jsfBanks, jintArray jsfPresets, jintArray jsfKeys,
		jintArray jamps, jintArray jpans, jintArray jnotes)
{
	(void)obj;
	if (jkeys == NULL || jkinds == NULL || jpaths == NULL) return;
	jsize n = (*env)->GetArrayLength(env, jkeys);
	if (n <= 0 || n > 128) return;
	if ((*env)->GetArrayLength(env, jkinds) < n || (*env)->GetArrayLength(env, jpaths) < n) return;
	int keys[128], kinds[128], sf_banks[128], sf_presets[128], sf_keys[128], amps[128], pans[128], notes[128];
	const char *paths[128];
	jstring jstrs[128];
	memset(paths, 0, sizeof(paths));
	memset(jstrs, 0, sizeof(jstrs));
	(*env)->GetIntArrayRegion(env, jkeys, 0, n, (jint *)keys);
	(*env)->GetIntArrayRegion(env, jkinds, 0, n, (jint *)kinds);
	if (jsfBanks && (*env)->GetArrayLength(env, jsfBanks) >= n) (*env)->GetIntArrayRegion(env, jsfBanks, 0, n, (jint *)sf_banks);
	else for (int i = 0; i < n; i++) sf_banks[i] = 128;
	if (jsfPresets && (*env)->GetArrayLength(env, jsfPresets) >= n) (*env)->GetIntArrayRegion(env, jsfPresets, 0, n, (jint *)sf_presets);
	else for (int i = 0; i < n; i++) sf_presets[i] = 0;
	if (jsfKeys && (*env)->GetArrayLength(env, jsfKeys) >= n) (*env)->GetIntArrayRegion(env, jsfKeys, 0, n, (jint *)sf_keys);
	else for (int i = 0; i < n; i++) sf_keys[i] = keys[i];
	if (jamps && (*env)->GetArrayLength(env, jamps) >= n) (*env)->GetIntArrayRegion(env, jamps, 0, n, (jint *)amps);
	else for (int i = 0; i < n; i++) amps[i] = -1;
	if (jpans && (*env)->GetArrayLength(env, jpans) >= n) (*env)->GetIntArrayRegion(env, jpans, 0, n, (jint *)pans);
	else for (int i = 0; i < n; i++) pans[i] = -1;
	if (jnotes && (*env)->GetArrayLength(env, jnotes) >= n) (*env)->GetIntArrayRegion(env, jnotes, 0, n, (jint *)notes);
	else for (int i = 0; i < n; i++) notes[i] = -1;
	if ((*env)->EnsureLocalCapacity(env, n + 4) < 0) {
		if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
		return;
	}
	int failed = 0;
	for (int i = 0; i < n; i++) {
		jstrs[i] = (jstring)(*env)->GetObjectArrayElement(env, jpaths, i);
		if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); failed = 1; break; }
		if (jstrs[i] != NULL) {
			paths[i] = (*env)->GetStringUTFChars(env, jstrs[i], NULL);
			if ((*env)->ExceptionCheck(env) || paths[i] == NULL) {
				if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
				paths[i] = NULL;
				failed = 1;
				break;
			}
		}
	}
	if (!failed) {
		droid_queue_ext_drum_override((int)jchan, (int)n, keys, kinds, paths,
			sf_banks, sf_presets, sf_keys, amps, pans, notes);
	}
	for (int i = 0; i < n; i++) {
		if (jstrs[i] != NULL) {
			if (paths[i] != NULL) (*env)->ReleaseStringUTFChars(env, jstrs[i], paths[i]);
			(*env)->DeleteLocalRef(env, jstrs[i]);
		}
	}
}
	JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_setChannelVolumeTimidityNative(JNIEnv * env, jobject  obj, jint jchan, jint jvol)
{
	(void)env;
	(void)obj;
	droid_queue_volume_override((int)jchan, (int)jvol);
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
	(void)obj;
	if (out == NULL || (*env)->GetArrayLength(env, out) < MAX_CHANNELS)
		return;
	droid_fill_channel_activity((int *)buf, MAX_CHANNELS);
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
	JNIEXPORT jlong JNICALL
Java_com_xperia64_timidityae_JNIHandler_getPlaybackTimeMsTimidityWithPlayedNative(JNIEnv * env, jobject obj, jlong playedFrames)
{
	(void)env;
	(void)obj;
	return (jlong)droid_playback_time_ms_with_played((long long)playedFrames);
}
	JNIEXPORT jint JNICALL
Java_com_xperia64_timidityae_JNIHandler_getPlaybackEpochTimidityNative(JNIEnv * env, jobject obj)
{
	(void)env;
	(void)obj;
	return (jint)droid_playback_epoch();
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
int nativePushFloat(const float* buf, int nsamples, int channels)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL || pushOutputFloat == NULL || buf == NULL || nsamples <= 0 || channels <= 0) {
		return -1;
	}
	int frames = nsamples / channels;
	if (frames <= 0) {
		return 0;
	}
	int count = frames * channels;
	if (sPushFloatBuf == NULL || sPushFloatBufCap < count) {
		jfloatArray local = (*theGoodEnv)->NewFloatArray(theGoodEnv, count);
		if (local == NULL) {
			if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) (*theGoodEnv)->ExceptionClear(theGoodEnv);
			return -1;
		}
		jfloatArray global = (jfloatArray)(*theGoodEnv)->NewGlobalRef(theGoodEnv, local);
		(*theGoodEnv)->DeleteLocalRef(theGoodEnv, local);
		if (global == NULL) {
			if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) (*theGoodEnv)->ExceptionClear(theGoodEnv);
			return -1;
		}
		if (sPushFloatBuf != NULL) {
			(*theGoodEnv)->DeleteGlobalRef(theGoodEnv, sPushFloatBuf);
		}
		sPushFloatBuf = global;
		sPushFloatBufCap = count;
	}
	(*theGoodEnv)->SetFloatArrayRegion(theGoodEnv, sPushFloatBuf, 0, count, (const jfloat *)buf);
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, pushOutputFloat, sPushFloatBuf, frames, channels);
	if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) {
		(*theGoodEnv)->ExceptionClear(theGoodEnv);
		return -1;
	}
	return 0;
}

int nativePush(char* buf, int nframes)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL || pushBuffit == NULL || buf == NULL || nframes <= 0)	{
		return -1;
	}
	if (sPushBuf == NULL || sPushBufCap < nframes) {
		jbyteArray local = (*theGoodEnv)->NewByteArray(theGoodEnv, nframes);
		if (local == NULL) {
			if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) (*theGoodEnv)->ExceptionClear(theGoodEnv);
			return -1;
		}
		jbyteArray global = (jbyteArray)(*theGoodEnv)->NewGlobalRef(theGoodEnv, local);
		(*theGoodEnv)->DeleteLocalRef(theGoodEnv, local);
		if (global == NULL) {
			if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) (*theGoodEnv)->ExceptionClear(theGoodEnv);
			return -1;
		}
		if (sPushBuf != NULL) {
			(*theGoodEnv)->DeleteGlobalRef(theGoodEnv, sPushBuf);
		}
		sPushBuf = global;
		sPushBufCap = nframes;
	}
	(*theGoodEnv)->SetByteArrayRegion(theGoodEnv, sPushBuf, 0, nframes, (jbyte *)buf);
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, pushBuffit, sPushBuf, nframes);
	if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) {
		(*theGoodEnv)->ExceptionClear(theGoodEnv);
		return -1;
	}
	return 0;
}
	JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_timidityClearQueue(JNIEnv* env, jclass clazz)
{
	(void)env;
	(void)clazz;
	droid_queue_clear();
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_controlTimidityNative(JNIEnv*env, jobject obj, jint jcmd, jint jcmdArg)
{
	(void)env;
	(void)obj;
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
	/* Enqueue command + raw arg atomically; RC_JUMP (cmd==6) scales seconds
	 * to sample frames on the engine thread inside ctl_read() so midi_time_ratio
	 * is always read without data race and after any preceding speed command. */
	droid_queue_push(cmd, arg);
}
	JNIEXPORT jboolean JNICALL
Java_com_xperia64_timidityae_JNIHandler_timidityReady(JNIEnv*env, jobject obj)
{
	(void)env;
	(void)obj;
	return droid_queue_empty() ? JNI_TRUE : JNI_FALSE;
}
int droid_ready_to_render_song(void)
{
	JNIEnv *env = Android_JNI_GetEnv();
	if (!env || !pushClazz || !readyToRenderId) return 1;
	jboolean r = (*env)->CallStaticBooleanMethod(env, pushClazz, readyToRenderId);
	if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); return 1; }
	return r ? 1 : 0;
}

void flushIt()
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL || flushId == NULL) return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, flushId);
	if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) (*theGoodEnv)->ExceptionClear(theGoodEnv);
}
int getBuffer()
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL || buffId == NULL) return 0;
	int r = (int)(*theGoodEnv)->CallStaticIntMethod(theGoodEnv, pushClazz, buffId);
	if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) { (*theGoodEnv)->ExceptionClear(theGoodEnv); return 0; }
	return r;
}
int64_t getPlayedFrames(void)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL || playedFramesId == NULL) return -1;
	int64_t r = (int64_t)(*theGoodEnv)->CallStaticLongMethod(theGoodEnv, pushClazz, playedFramesId);
	if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) { (*theGoodEnv)->ExceptionClear(theGoodEnv); return -1; }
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
	if (theGoodEnv == NULL || pushClazz == NULL || seekInitId == NULL) return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, seekInitId, time);
	if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) (*theGoodEnv)->ExceptionClear(theGoodEnv);
}

void setCurrTime(int time, int v)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL || updateSeekId == NULL) return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, updateSeekId, time, v);
	if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) (*theGoodEnv)->ExceptionClear(theGoodEnv);
}
void controller(int aa)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL || controlId == NULL) return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, controlId, aa);
	if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) (*theGoodEnv)->ExceptionClear(theGoodEnv);
}
int getSampleRate()
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL || rateId == NULL) return 44100;
	int r = (*theGoodEnv)->CallStaticIntMethod(theGoodEnv, pushClazz, rateId);
	if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) { (*theGoodEnv)->ExceptionClear(theGoodEnv); return 44100; }
	return r;
}

void setCurrLyric(char* lyric)
{
	if (lyric == NULL) return;
	int len = (int)strlen(lyric);
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL || pushLyricId == NULL)	return;
	jbyteArray byteArr = (*theGoodEnv)->NewByteArray(theGoodEnv, len);
	if (byteArr == NULL) { if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) (*theGoodEnv)->ExceptionClear(theGoodEnv); return; }
	(*theGoodEnv)->SetByteArrayRegion(theGoodEnv, byteArr , 0, len, (jbyte *)lyric);
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, pushLyricId, byteArr);
	if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) {
		(*theGoodEnv)->ExceptionClear(theGoodEnv);
	}
	(*theGoodEnv)->DeleteLocalRef(theGoodEnv, byteArr);
}

void setProgram(int ch, int prog)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL || updateProgId == NULL) return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, updateProgId, ch, prog);
	if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) (*theGoodEnv)->ExceptionClear(theGoodEnv);
}
void setBank(int ch, int bank)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL || updateBankId == NULL) return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, updateBankId, ch, bank);
	if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) (*theGoodEnv)->ExceptionClear(theGoodEnv);
}
void setVol(int ch, int vol)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL || updateVolId == NULL) return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, updateVolId, ch, vol);
	if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) (*theGoodEnv)->ExceptionClear(theGoodEnv);
}
void setDrum(int ch, int isDrum)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL || updateDrumId == NULL) return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, updateDrumId, ch, isDrum);
	if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) (*theGoodEnv)->ExceptionClear(theGoodEnv);
}
void sendTempo(int t, int tr)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL || updateTempoId == NULL) return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, updateTempoId, t, tr);
	if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) (*theGoodEnv)->ExceptionClear(theGoodEnv);
}
void sendKey(int k)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL || updateKeyId == NULL) return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, updateKeyId, k);
	if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) (*theGoodEnv)->ExceptionClear(theGoodEnv);
}
void sendMaxVoice(int mv)
{
	JNIEnv* theGoodEnv = Android_JNI_GetEnv();
	if (theGoodEnv == NULL || pushClazz == NULL || updateMaxVoiceId == NULL) return;
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, updateMaxVoiceId, mv);
	if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) (*theGoodEnv)->ExceptionClear(theGoodEnv);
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
	if (theGoodEnv == NULL || pushClazz == NULL || pushCmsgId == NULL)	return;
	jbyteArray byteArr = (*theGoodEnv)->NewByteArray(theGoodEnv, len);
	if (byteArr == NULL) { if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) (*theGoodEnv)->ExceptionClear(theGoodEnv); return; }
	(*theGoodEnv)->SetByteArrayRegion(theGoodEnv, byteArr , 0, len, (const jbyte *)msg);
	(*theGoodEnv)->CallStaticVoidMethod(theGoodEnv, pushClazz, pushCmsgId, byteArr);
	if ((*theGoodEnv)->ExceptionCheck(theGoodEnv)) {
		(*theGoodEnv)->ExceptionClear(theGoodEnv);
	}
	(*theGoodEnv)->DeleteLocalRef(theGoodEnv, byteArr);
}
