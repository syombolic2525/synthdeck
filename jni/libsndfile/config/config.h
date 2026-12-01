/* config.h for the Android NDK build of libsndfile 1.2.2 (LGPL-2.1).
 *
 * Upstream generates this file with CMake/configure; this build uses
 * ndk-build, so the result is checked in here and lives in
 * jni/libsndfile/config, which is placed on the include path ahead of the
 * vendored sources. Only Ogg Vorbis is enabled: FLAC, Opus, MP3, ALSA and
 * SQLite stay out, which keeps the module on the libogg/libvorbis copies the
 * app already ships and avoids pulling a second codec stack into the APK.
 *
 * The only consumer is FluidSynth's SF3 loader (fluid_sffile.c, built with
 * LIBSNDFILE_SUPPORT): it opens a byte range of the SoundFont through
 * sf_open_virtual() and reads float frames, so the format registry still has
 * to be complete. Keep the size macros below in sync with the platform; the
 * NDK builds 32- and 64-bit ABIs from this one file.
 */
#ifndef CONFIG_H
#define CONFIG_H

#define PACKAGE "libsndfile"
#define PACKAGE_NAME "libsndfile"
#define PACKAGE_VERSION "1.2.2"

#define COMPILER_IS_GCC 1
#define CPU_CLIPS_NEGATIVE 0
#define CPU_CLIPS_POSITIVE 0
#define CPU_IS_BIG_ENDIAN 0
#define CPU_IS_LITTLE_ENDIAN 1
#define ENABLE_EXPERIMENTAL_CODE 0
#define OS_IS_WIN32 0

/* Codec set */
#define HAVE_EXTERNAL_XIPH_LIBS 1
#define HAVE_LIBFLAC 0
#define HAVE_LIBOPUS 0
#define HAVE_MPEG 0
#define HAVE_ALSA 0
#define HAVE_SQLITE3 0

/* bionic headers (API 24) */
#define HAVE_BYTESWAP_H 1
#define HAVE_DLFCN_H 1
#define HAVE_ENDIAN_H 1
#define HAVE_FCNTL_H 1
#define HAVE_INTTYPES_H 1
#define HAVE_LIMITS_H 1
#define HAVE_LOCALE_H 1
#define HAVE_MATH_H 1
#define HAVE_MEMORY_H 1
#define HAVE_PTHREAD_H 1
#define HAVE_STDINT_H 1
#define HAVE_STDIO_H 1
#define HAVE_STDLIB_H 1
#define HAVE_STRING_H 1
#define HAVE_STRINGS_H 1
#define HAVE_SYS_MMAN_H 1
#define HAVE_SYS_STAT_H 1
#define HAVE_SYS_TIME_H 1
#define HAVE_SYS_TYPES_H 1
#define HAVE_UNISTD_H 1

/* Functions */
#define HAVE_FSTAT 1
#define HAVE_FTRUNCATE 1
#define HAVE_GETPAGESIZE 1
#define HAVE_GETTIMEOFDAY 1
#define HAVE_LRINT 1
#define HAVE_LRINTF 1
#define HAVE_LROUND 1
#define HAVE_LSEEK 1
#define HAVE_MEMSET 1
#define HAVE_MMAP 0

/* File offset width follows the ABI the NDK is targeting. */
#if defined(__LP64__)
#define SIZEOF_OFF_T 8
#define SIZEOF_LONG 8
#else
#define SIZEOF_OFF_T 4
#define SIZEOF_LONG 4
#endif
#define SIZEOF_INT 4
#define SIZEOF_LONG_LONG 8
#define SIZEOF_WCHAR_T 4

#endif
