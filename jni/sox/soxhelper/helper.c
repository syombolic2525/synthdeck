#include <jni.h>
#include <math.h>
#include <stdlib.h>
#include <stdint.h>
#include "sox.h"

int outputOpen = 0;
int rate = 44100;
static int soxInitialized;
static jclass pushClazz;
static jmethodID pushBuffit;
static jmethodID flushId;
static jmethodID seekInitId;
static jmethodID updateSeekId;
static jmethodID soxOverId;
static JavaVM* mJavaVM;

size_t buffer_size;
char* buffer;

static int jumps = -1;
static float timescale = 1.0f;
static int irate;
static int ichan;
static int stopSox = 0;
static int soxchannels = 2;
static sox_format_t *in;
static sox_format_t *out;

static JNIEnv *playEnv;
static int fail_flag = 0;
static int outputFailed;
static uint64_t currPos = 0;

static int is_valid_sox_length(sox_uint64_t len)
{
	return len != SOX_UNSPEC && len != SOX_UNKNOWN_LEN && len != SOX_IGNORE_LENGTH;
}

static int update_status(sox_bool all_done, void * client_data)
{
	(void)all_done;
	int target = __atomic_exchange_n(&jumps, -1, __ATOMIC_ACQ_REL);
	if (target >= 0 && in != NULL)
	{
		int64_t jump = (int64_t)irate * (int64_t)target * (int64_t)ichan;
		if (jump >= 0 && sox_seek(in, (sox_uint64_t)jump, SOX_SEEK_SET) == SOX_SUCCESS)
		{
			currPos = (uint64_t)((double)rate * (double)target * (double)timescale * (double)soxchannels);
			sox_effects_chain_t *chain = (sox_effects_chain_t *)client_data;
			if (chain != NULL)
			{
				for (size_t i = 0; i < chain->length; i++)
				{
					if (chain->effects[i] != NULL)
					{
						chain->effects[i]->obeg = 0;
						chain->effects[i]->oend = 0;
					}
				}
			}
			if (playEnv != NULL && pushClazz != NULL && flushId != NULL) {
				(*playEnv)->CallStaticVoidMethod(playEnv, pushClazz, flushId);
				if ((*playEnv)->ExceptionCheck(playEnv)) (*playEnv)->ExceptionClear(playEnv);
			}
		}
	}
	{
		double denom = (double)rate * (double)timescale * (double)soxchannels;
		int read_time = (denom > 0.0) ? (int)((double)currPos / denom) : 0;
		if (playEnv != NULL && pushClazz != NULL && updateSeekId != NULL) {
			(*playEnv)->CallStaticVoidMethod(playEnv, pushClazz, updateSeekId, read_time, -1);
			if ((*playEnv)->ExceptionCheck(playEnv)) (*playEnv)->ExceptionClear(playEnv);
		}
	}
	return (__atomic_load_n(&stopSox, __ATOMIC_ACQUIRE) ? SOX_EOF : SOX_SUCCESS);
}

void droid_fail()
{
	fail_flag = 1;
}

/* Local reference owned by the current soxPlay JNI call, reused across blocks. */
static jfloatArray outputBlock;
static int outputCapacity;

int pushSoxFloat(const float *buf, int samples)
{
	JNIEnv *env = playEnv;
	if (!env || !pushClazz || !pushBuffit || !buf || samples <= 0) return 0;
	if (!outputBlock || samples > outputCapacity) {
		if (outputBlock) {
			(*env)->DeleteLocalRef(env, outputBlock);
			outputBlock = NULL;
			outputCapacity = 0;
		}
		outputBlock = (*env)->NewFloatArray(env, samples);
		if (!outputBlock) goto failed;
		outputCapacity = samples;
	}
	(*env)->SetFloatArrayRegion(env, outputBlock, 0, samples, buf);
	if ((*env)->ExceptionCheck(env)) goto failed;
	(*env)->CallStaticVoidMethod(env, pushClazz, pushBuffit, outputBlock, samples);
	if ((*env)->ExceptionCheck(env)) goto failed;
	currPos += (uint64_t)samples;
	return 1;
failed:
	if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
	outputFailed = 1;
	return 0;
}

void soxOverDone()
{
	if (playEnv != NULL && pushClazz != NULL && soxOverId != NULL) {
		(*playEnv)->CallStaticVoidMethod(playEnv, pushClazz, soxOverId);
		if ((*playEnv)->ExceptionCheck(playEnv)) (*playEnv)->ExceptionClear(playEnv);
	}
}

JNIEXPORT int JNICALL
Java_com_xperia64_timidityae_JNIHandler_soxInit(JNIEnv * env, jobject this, jint jreloading, jint jrate)
{
	(void)this;
	(void)jreloading;
	// The helper remains loaded when TiMidity++ is reloaded. Its FFT cache
	// must be initialized exactly once for this shared library's lifetime.
	// JNIHandler.soxInit serializes initialization and callback registration.
	if (!soxInitialized) {
		int rc = sox_init();
		if (rc != SOX_SUCCESS) return rc;
		soxInitialized = 1;
	}
	if (pushClazz == NULL)
	{
		jclass localClazz = (*env)->FindClass(env, "com/xperia64/timidityae/JNIHandler");
		if (localClazz != NULL) {
			pushClazz = (*env)->NewGlobalRef(env, localClazz);
			(*env)->DeleteLocalRef(env, localClazz);
			if (pushClazz == NULL) return SOX_EOF;
#define RESOLVE_SOX_METHOD(var, name, sig) do { \
				var = (*env)->GetStaticMethodID(env, pushClazz, name, sig); \
				if (var == NULL || (*env)->ExceptionCheck(env)) { \
					(*env)->ExceptionClear(env); \
					(*env)->DeleteGlobalRef(env, pushClazz); \
					pushClazz = NULL; \
					return SOX_EOF; \
				} \
			} while (0)
			RESOLVE_SOX_METHOD(pushBuffit, "buffsox", "([FI)V");
			RESOLVE_SOX_METHOD(flushId, "flushTrack", "()V");
			RESOLVE_SOX_METHOD(seekInitId, "initSeekBar", "(I)V");
			RESOLVE_SOX_METHOD(updateSeekId, "updateSeekBar", "(II)V");
			RESOLVE_SOX_METHOD(soxOverId, "soxOverDone", "()V");
#undef RESOLVE_SOX_METHOD
		} else if ((*env)->ExceptionCheck(env)) {
			(*env)->ExceptionClear(env);
		}
	}
	rate = jrate > 0 ? jrate : 44100;
	return pushClazz != NULL ? SOX_SUCCESS : SOX_EOF;
}

JNIEXPORT int JNICALL
Java_com_xperia64_timidityae_JNIHandler_soxChannels(JNIEnv * env, jobject this, jstring jfilename)
{
	(void)this;
	if (jfilename == NULL) return 0;
	const char *filename = (*env)->GetStringUTFChars(env, jfilename, NULL);
	if (filename == NULL) return 0;
	sox_format_t *temp = sox_open_read(filename, NULL, NULL, NULL);
	(*env)->ReleaseStringUTFChars(env, jfilename, filename);
	if (temp == NULL)
	{
		return 0;
	}
	int ch = (int)temp->signal.channels;
	sox_close(temp);
	/* Output is always normalized to stereo (2) for >=2ch sources, or mono (1) for 1ch. */
	soxchannels = (ch >= 2) ? 2 : (ch == 1 ? 1 : 2);
	return soxchannels;
}

JNIEXPORT int JNICALL
Java_com_xperia64_timidityae_JNIHandler_soxPlay(JNIEnv * env, jobject this, jstring jfilename, jobjectArray jeffects, jint jignoreSafety)
{
	(void)this;
	playEnv = env;
	__atomic_store_n(&jumps, -1, __ATOMIC_RELEASE);
	currPos = 0;
	outputFailed = 0;
	fail_flag = 0;
	char *sargs[2];
	sox_effect_t *e = NULL;
	sox_effects_chain_t *chain = NULL;
	int ret = 1;
	in = NULL;
	out = NULL;

	if (jfilename == NULL) {
		playEnv = NULL;
		return -100;
	}
	const char *filename = (*env)->GetStringUTFChars(env, jfilename, NULL);
	if (filename == NULL) {
		playEnv = NULL;
		return -100;
	}

	in = sox_open_read(filename, NULL, NULL, NULL);
	if (in == NULL)
	{
		ret = -101;
		goto done;
	}
	if (!(in->signal.rate > 0.0) || !isfinite(in->signal.rate) || in->signal.rate > 1000000.0
			|| in->signal.channels == 0 || in->signal.channels > 64)
	{
		ret = -102;
		goto done;
	}
	irate = (int)(in->signal.rate + 0.5);
	ichan = (int)in->signal.channels;
	if (irate <= 0 || ichan <= 0)
	{
		ret = -102;
		goto done;
	}
	int outCh = (ichan >= 2) ? 2 : 1;
	soxchannels = outCh;

	double origDuration = 0.0;
	int64_t total = 0;
	if (is_valid_sox_length(in->signal.length))
	{
		sox_uint64_t ilength = in->signal.length;
		origDuration = (double)ilength / ((double)irate * (double)ichan);
		sox_uint64_t totalU = ilength / ((sox_uint64_t)irate * (sox_uint64_t)ichan);
		total = (totalU > (sox_uint64_t)0x7fffffffLL) ? 0x7fffffffLL : (int64_t)totalU;
	}
	if (pushClazz != NULL && seekInitId != NULL) {
		(*env)->CallStaticVoidMethod(env, pushClazz, seekInitId, (jint)total);
		if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
	}

	sox_signalinfo_t outSig = in->signal;
	outSig.rate = rate;
	outSig.channels = (unsigned)outCh;
	outSig.length = SOX_UNSPEC;
	out = sox_open_write("default", &outSig, NULL, "droid", NULL, NULL);
	if (out == NULL)
	{
		ret = -103;
		goto done;
	}
	out->signal.rate = rate;
	out->signal.channels = (unsigned)outCh;
	out->signal.length = SOX_UNSPEC;

	chain = sox_create_effects_chain(&in->encoding, &out->encoding);
	if (chain == NULL)
	{
		ret = -103;
		goto done;
	}

	sox_signalinfo_t interm = in->signal;
	e = sox_create_effect(sox_find_effect("input"));
	sargs[0] = (char *)in;
	if (e == NULL || sox_effect_options(e, 1, sargs) != SOX_SUCCESS
			|| sox_add_effect(chain, e, &interm, &in->signal) != SOX_SUCCESS) {
		free(e);
		e = NULL;
		ret = -103;
		goto done;
	}
	free(e);
	e = NULL;

	int numEffects = (jeffects != NULL) ? (*env)->GetArrayLength(env, jeffects) : 0;
	for (int o = 0; o < numEffects; o++)
	{
		jobjectArray effectArray = (jobjectArray)(*env)->GetObjectArrayElement(env, jeffects, o);
		if (effectArray == NULL) continue;
		int strcnt = (*env)->GetArrayLength(env, effectArray);
		if (strcnt <= 0) {
			(*env)->DeleteLocalRef(env, effectArray);
			continue;
		}
		int argcnt = strcnt - 1;
		const char *effName = NULL;
		jstring *jstrs = (jstring *)calloc((size_t)strcnt, sizeof(jstring));
		char **args = (argcnt > 0) ? (char **)calloc((size_t)argcnt, sizeof(char *)) : NULL;
		int badEffect = (jstrs == NULL || (argcnt > 0 && args == NULL)) ? 1 : 0;

		for (int i = 0; !badEffect && i < strcnt; i++) {
			jstrs[i] = (jstring)(*env)->GetObjectArrayElement(env, effectArray, i);
			if ((*env)->ExceptionCheck(env)) {
				(*env)->ExceptionClear(env);
				jstrs[i] = NULL;
				badEffect = 1;
				break;
			}
			const char *raw = (jstrs[i] != NULL) ? (*env)->GetStringUTFChars(env, jstrs[i], NULL) : NULL;
			if ((*env)->ExceptionCheck(env)) {
				(*env)->ExceptionClear(env);
				raw = NULL;
				badEffect = 1;
				break;
			}
			if (i == 0) {
				effName = raw;
				if (effName == NULL || !sox_find_effect(effName)) {
					badEffect = 1;
					break;
				}
			} else {
				if (raw == NULL) {
					badEffect = 1;
					break;
				}
				args[i - 1] = (char *)raw;
			}
		}

		if (!badEffect) {
			fail_flag = 0;
			e = sox_create_effect(sox_find_effect(effName));
			if (e != NULL) {
				int optRc = sox_effect_options(e, argcnt, args);
				if (optRc != SOX_SUCCESS || (fail_flag && !jignoreSafety)) {
					badEffect = 1;
				} else if (sox_add_effect(chain, e, &interm, &out->signal) != SOX_SUCCESS
						|| (fail_flag && !jignoreSafety)) {
					badEffect = 1;
				}
				free(e);
				e = NULL;
			} else {
				badEffect = 1;
			}
		}

		if (jstrs != NULL) {
			if (jstrs[0] != NULL && effName != NULL)
				(*env)->ReleaseStringUTFChars(env, jstrs[0], effName);
			if (jstrs[0] != NULL)
				(*env)->DeleteLocalRef(env, jstrs[0]);
			for (int i = 0; i < argcnt; i++) {
				if (jstrs[i + 1] != NULL && args != NULL && args[i] != NULL)
					(*env)->ReleaseStringUTFChars(env, jstrs[i + 1], args[i]);
				if (jstrs[i + 1] != NULL)
					(*env)->DeleteLocalRef(env, jstrs[i + 1]);
			}
			free(jstrs);
		}
		free(args);
		(*env)->DeleteLocalRef(env, effectArray);

		if (badEffect) {
			ret = -(o + 1);
			goto done;
		}
	}

	if (interm.rate != out->signal.rate) {
		char *quality[] = { "-v" };
		e = sox_create_effect(sox_find_effect("rate"));
		if (e == NULL || sox_effect_options(e, 1, quality) != SOX_SUCCESS
				|| sox_add_effect(chain, e, &interm, &out->signal) != SOX_SUCCESS) {
			free(e);
			e = NULL;
			ret = -103;
			goto done;
		}
		free(e);
		e = NULL;
	}

	/* Normalize channel count (e.g., 5.1 -> stereo, or user-effect changed channels)
	 * so AudioTrack always matches the actual output stream. */
	if (interm.channels != out->signal.channels) {
		e = sox_create_effect(sox_find_effect("channels"));
		if (e == NULL || sox_effect_options(e, 0, NULL) != SOX_SUCCESS
				|| sox_add_effect(chain, e, &interm, &out->signal) != SOX_SUCCESS) {
			free(e);
			e = NULL;
			ret = -103;
			goto done;
		}
		free(e);
		e = NULL;
	}

	{
		double newDuration = (is_valid_sox_length(interm.length) && interm.rate > 0 && interm.channels > 0)
				? (double)interm.length / ((double)interm.rate * (double)interm.channels)
				: 0.0;
		timescale = (origDuration > 0.0 && newDuration > 0.0 && isfinite(newDuration / origDuration))
				? (float)(newDuration / origDuration) : 1.0f;
		if (!isfinite(timescale) || timescale <= 0.0f) timescale = 1.0f;
	}

	e = sox_create_effect(sox_find_effect("output"));
	sargs[0] = (char *)out;
	if (e == NULL || sox_effect_options(e, 1, sargs) != SOX_SUCCESS
			|| sox_add_effect(chain, e, &interm, &out->signal) != SOX_SUCCESS) {
		free(e);
		e = NULL;
		ret = -103;
		goto done;
	}
	free(e);
	e = NULL;

	sox_flow_effects(chain, update_status, chain);
	if (outputFailed) ret = -104;

done:
	if (chain != NULL) sox_delete_effects_chain(chain);
	if (out != NULL) { sox_close(out); out = NULL; }
	if (in != NULL) { sox_close(in); in = NULL; }
	if (outputBlock) (*env)->DeleteLocalRef(env, outputBlock);
	outputBlock = NULL;
	outputCapacity = 0;
	(*env)->ReleaseStringUTFChars(env, jfilename, filename);
	playEnv = NULL;
	return ret;
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_soxSeek(JNIEnv * env, jobject this, jint jtime)
{
	(void)env;
	(void)this;
	int safeTime = jtime < 0 ? 0 : (int)jtime;
	__atomic_store_n(&jumps, safeTime, __ATOMIC_RELEASE);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_soxClearStop(JNIEnv * env, jclass clazz)
{
	(void)env;
	(void)clazz;
	__atomic_store_n(&stopSox, 0, __ATOMIC_RELEASE);
}

JNIEXPORT void JNICALL
Java_com_xperia64_timidityae_JNIHandler_soxStop(JNIEnv * env, jobject this)
{
	(void)env;
	(void)this;
	__atomic_store_n(&stopSox, 1, __ATOMIC_RELEASE);
}
