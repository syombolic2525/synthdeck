# FluidSynth 2.6.3 (LGPL-2.1) built as a static library plus a thin JNI
# wrapper. Master plan 5B-2.
#
# Only the synthesis core is compiled: no audio driver, no MIDI driver, no
# shell, no LADSPA, no network. TiMidity AE keeps owning the audio device and
# pulls 16-bit interleaved blocks out of fluid_synth_write_s16(), which also
# drives fluid_player for .mid/.kar playback. See config/config.h for the
# feature switches and README.md for the integration rules.

LOCAL_PATH := $(call my-dir)

FS_SRC := \
	gentables/fluid_ct2hz.cpp \
	gentables/fluid_cb2amp.cpp \
	gentables/fluid_concave.cpp \
	gentables/fluid_convex.cpp \
	gentables/fluid_pan.cpp \
	gentables/fluid_interp_coeff.cpp \
	gentables/fluid_interp_coeff_linear.cpp \
	gentables/fluid_interp_coeff_sinc7.cpp \
	utils/fluid_conv.c \
	utils/fluid_hash.c \
	utils/fluid_list.c \
	utils/fluid_ringbuffer.c \
	utils/fluid_settings.c \
	utils/fluid_sys.c \
	utils/fluid_sys_cpp11.cpp \
	utils/fluid_file.cpp \
	sfloader/fluid_defsfont.c \
	sfloader/fluid_sfont.c \
	sfloader/fluid_sffile.c \
	sfloader/fluid_samplecache.c \
	rvoice/fluid_adsr_env.c \
	rvoice/fluid_chorus.c \
	rvoice/fluid_iir_filter.c \
	rvoice/fluid_iir_filter_impl.cpp \
	rvoice/fluid_lfo.c \
	rvoice/fluid_rvoice.c \
	rvoice/fluid_rvoice_dsp.cpp \
	rvoice/fluid_rvoice_event.c \
	rvoice/fluid_rvoice_mixer.cpp \
	rvoice/fluid_rev.cpp \
	rvoice/fluid_rev_dattorro.cpp \
	rvoice/fluid_rev_fdn.cpp \
	rvoice/fluid_rev_freeverb.cpp \
	rvoice/fluid_rev_lexverb.cpp \
	synth/fluid_chan.c \
	synth/fluid_event.c \
	synth/fluid_gen.c \
	synth/fluid_mod.c \
	synth/fluid_synth.c \
	synth/fluid_synth_monopoly.c \
	synth/fluid_synth_write_int.cpp \
	synth/fluid_tuning.c \
	synth/fluid_voice.c \
	midi/fluid_midi.c \
	midi/fluid_midi_router.c \
	midi/fluid_seq.c \
	midi/fluid_seq_queue.cpp \
	midi/fluid_seqbind.c \
	midi/fluid_seqbind_notes.cpp \
	drivers/fluid_adriver.c \
	drivers/fluid_audio_convert.cpp \
	drivers/fluid_mdriver.c \
	bindings/fluid_cmd.c \
	bindings/fluid_filerenderer.c \
	bindings/fluid_ladspa.c

# Private headers are included by bare name from sibling directories
# ("fluid_sys.h", "fluid_rvoice.h", ...), so every source directory has to be
# on the search path exactly like the CMake build does.
FS_INCLUDES := \
	$(LOCAL_PATH)/config \
	$(LOCAL_PATH)/include \
	$(LOCAL_PATH)/../libsndfile/include \
	$(LOCAL_PATH)/gcem/include \
	$(LOCAL_PATH)/src \
	$(LOCAL_PATH)/src/bindings \
	$(LOCAL_PATH)/src/drivers \
	$(LOCAL_PATH)/src/midi \
	$(LOCAL_PATH)/src/rvoice \
	$(LOCAL_PATH)/src/sfloader \
	$(LOCAL_PATH)/src/synth \
	$(LOCAL_PATH)/src/utils

include $(CLEAR_VARS)
LOCAL_MODULE := fluidsynth
# Paths above are relative to src/, which is how upstream's CMakeLists lists
# them; LOCAL_SRC_FILES is relative to this Android.mk.
LOCAL_SRC_FILES := $(addprefix src/,$(FS_SRC))
LOCAL_C_INCLUDES := $(FS_INCLUDES)
LOCAL_CFLAGS := -O2 -fPIC -fno-math-errno -fno-trapping-math -D_FILE_OFFSET_BITS=64 -fvisibility=hidden
LOCAL_CONLYFLAGS := -std=c11
LOCAL_CPPFLAGS := -std=c++17 -fexceptions -frtti
# Suppress warnings that are noise on bionic; upstream's CI uses GCC/Clang on
# desktop where these do not fire.
LOCAL_CFLAGS += -Wno-unused-parameter -Wno-sign-compare
include $(BUILD_STATIC_LIBRARY)

include $(CLEAR_VARS)
LOCAL_MODULE := fluidsynth_jni
LOCAL_SRC_FILES := jni/fluidsynth_jni.c
LOCAL_C_INCLUDES := $(LOCAL_PATH)/include $(LOCAL_PATH)/config
# sndfile and the Vorbis stack are pulled in by fluidsynth's SF3 loader;
# static libraries have to be listed in dependency order on the final link.
LOCAL_STATIC_LIBRARIES := fluidsynth sndfile vorbisfile vorbisenc vorbis ogg
LOCAL_LDLIBS := -llog -lm
LOCAL_LDFLAGS := -Wl,--exclude-libs,ALL
LOCAL_CFLAGS := -O2 -fPIC -D_FILE_OFFSET_BITS=64 -fvisibility=hidden
include $(BUILD_SHARED_LIBRARY)
