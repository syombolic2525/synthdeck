/* config.h for the Android NDK build of FluidSynth 2.6.3.
 *
 * Upstream generates this file with CMake (src/config.cmake is the template).
 * The Android build uses ndk-build instead, so the result is checked in here
 * and lives in jni/fluidsynth/config, which is placed on the include path
 * ahead of jni/fluidsynth/include. Keep it in sync with src/config.cmake when
 * the vendored FluidSynth version is bumped.
 *
 * Deliberate choices:
 *  - OSAL_cpp11: the only OS abstraction ported to Android here. The
 *    "embedded" one targets FreeRTOS-style kernels.
 *  - No driver macros at all. TiMidity AE owns the audio device (AudioTrack),
 *    so the JNI wrapper only ever calls fluid_synth_write_s16(); the absence
 *    of ALSA/OpenSLES/Oboe/etc. keeps the shared library small and avoids a
 *    second audio path competing for the device.
 *  - No LADSPA, no NETWORK_SUPPORT, no SIGNALSMITH_SUPPORT.
 *  - libsndfile is linked for the SF3 loader only (Ogg Vorbis samples); the
 *    file renderer that could write FLAC/OGG exports stays disabled because
 *    the app owns the WAV writer.
 *  - WITH_FLOAT: single-precision DSP, which is what upstream enables for
 *    ARM/NEON builds and roughly halves the per-voice cost on phones.
 */
#ifndef CONFIG_H
#define CONFIG_H

/* Identity */
#define PACKAGE "fluidsynth"
#define PACKAGE_NAME "FluidSynth"
#define PACKAGE_TARNAME "fluidsynth"
#define PACKAGE_VERSION "2.6.3"
#define PACKAGE_STRING "FluidSynth 2.6.3"
#define PACKAGE_BUGREPORT "https://github.com/FluidSynth/fluidsynth/issues"

/* Headers present in bionic (Android 7.0 / API 24 and newer). */
#define HAVE_ARPA_INET_H 1
#define HAVE_ERRNO_H 1
#define HAVE_FCNTL_H 1
#define HAVE_INTTYPES_H 1
#define HAVE_LIMITS_H 1
#define HAVE_MATH_H 1
#define HAVE_NETINET_IN_H 1
#define HAVE_NETINET_TCP_H 1
#define HAVE_PTHREAD_H 1
#define HAVE_SIGNAL_H 1
#define HAVE_STDARG_H 1
#define HAVE_STDINT_H 1
#define HAVE_STDIO_H 1
#define HAVE_STDLIB_H 1
#define HAVE_STRING_H 1
#define HAVE_STRINGS_H 1
#define HAVE_SYS_MMAN_H 1
#define HAVE_SYS_SOCKET_H 1
#define HAVE_SYS_STAT_H 1
#define HAVE_SYS_TIME_H 1
#define HAVE_SYS_TYPES_H 1
#define HAVE_UNISTD_H 1

/* Functions */
#define HAVE_INETNTOP 1
#define HAVE_SOCKLEN_T 1
#define STDC_HEADERS 1
#define SUPPORTS_VLA 1

/* Float DSP */
#define WITH_FLOAT 1
#define HAVE_SINF 1
#define HAVE_COSF 1
#define HAVE_FABSF 1
#define HAVE_POWF 1
#define HAVE_SQRTF 1
#define HAVE_LOGF 1

/* SF3 (Ogg Vorbis compressed SoundFont) support: sfloader/fluid_sffile.c
 * decompresses each sample through libsndfile's virtual file API. */
#define LIBSNDFILE_SUPPORT 1
#define LIBSNDFILE_HASVORBIS 1

/* OS abstraction: C++11 threads/mutex (std::thread, std::mutex). Requires the
 * module to be compiled as C++17, see LOCAL_CPPFLAGS in Android.mk. */
#define OSAL_cpp11 1

#endif
