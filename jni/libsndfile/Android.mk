# libsndfile 1.2.2 (LGPL-2.1) for the FluidSynth SF3 loader.
#
# FluidSynth 2.6.3 decompresses SF3 samples with libsndfile's virtual-file
# API (sf_open_virtual over the sample byte range). Only the Ogg Vorbis codec
# is enabled - see config/config.h - and the codec itself is the libogg /
# libvorbis / libvorbisenc copy that jni/ already builds for TiMidity++.
#
# The source list mirrors the CMake target "sndfile" (Windows-only
# src/windows.c excluded). Format readers are all compiled because
# src/sndfile.c registers them unconditionally; the external codecs collapse
# to stubs through the config macros.

LOCAL_PATH := $(call my-dir)

SND_SRC := \
	src/common.c \
	src/file_io.c \
	src/command.c \
	src/pcm.c \
	src/ulaw.c \
	src/alaw.c \
	src/float32.c \
	src/double64.c \
	src/ima_adpcm.c \
	src/ms_adpcm.c \
	src/gsm610.c \
	src/dwvw.c \
	src/vox_adpcm.c \
	src/interleave.c \
	src/strings.c \
	src/dither.c \
	src/cart.c \
	src/broadcast.c \
	src/audio_detect.c \
	src/ima_oki_adpcm.c \
	src/alac.c \
	src/chunk.c \
	src/ogg.c \
	src/chanmap.c \
	src/id3.c \
	src/sndfile.c \
	src/aiff.c \
	src/au.c \
	src/avr.c \
	src/caf.c \
	src/dwd.c \
	src/flac.c \
	src/g72x.c \
	src/htk.c \
	src/ircam.c \
	src/macos.c \
	src/mat4.c \
	src/mat5.c \
	src/nist.c \
	src/paf.c \
	src/pvf.c \
	src/raw.c \
	src/rx2.c \
	src/sd2.c \
	src/sds.c \
	src/svx.c \
	src/txw.c \
	src/voc.c \
	src/wve.c \
	src/w64.c \
	src/wavlike.c \
	src/wav.c \
	src/xi.c \
	src/mpc2k.c \
	src/rf64.c \
	src/ogg_vorbis.c \
	src/ogg_speex.c \
	src/ogg_pcm.c \
	src/ogg_opus.c \
	src/ogg_vcomment.c \
	src/nms_adpcm.c \
	src/mpeg.c \
	src/mpeg_decode.c \
	src/mpeg_l3_encode.c \
	src/GSM610/add.c \
	src/GSM610/code.c \
	src/GSM610/decode.c \
	src/GSM610/gsm_create.c \
	src/GSM610/gsm_decode.c \
	src/GSM610/gsm_destroy.c \
	src/GSM610/gsm_encode.c \
	src/GSM610/gsm_option.c \
	src/GSM610/long_term.c \
	src/GSM610/lpc.c \
	src/GSM610/preprocess.c \
	src/GSM610/rpe.c \
	src/GSM610/short_term.c \
	src/GSM610/table.c \
	src/G72x/g721.c \
	src/G72x/g723_16.c \
	src/G72x/g723_24.c \
	src/G72x/g723_40.c \
	src/G72x/g72x.c \
	src/ALAC/ALACBitUtilities.c \
	src/ALAC/ag_dec.c \
	src/ALAC/ag_enc.c \
	src/ALAC/dp_dec.c \
	src/ALAC/dp_enc.c \
	src/ALAC/matrix_dec.c \
	src/ALAC/matrix_enc.c \
	src/ALAC/alac_decoder.c \
	src/ALAC/alac_encoder.c

include $(CLEAR_VARS)
LOCAL_MODULE := sndfile
LOCAL_SRC_FILES := $(SND_SRC)
LOCAL_C_INCLUDES := \
	$(LOCAL_PATH)/config \
	$(LOCAL_PATH)/include \
	$(LOCAL_PATH)/src \
	$(LOCAL_PATH)/src/GSM610 \
	$(LOCAL_PATH)/../vorbis/include \
	$(LOCAL_PATH)/../libogg/include
LOCAL_CFLAGS := -O2 -fPIC -Wno-unused-parameter -Wno-sign-compare -Wno-pointer-sign
LOCAL_CONLYFLAGS := -std=gnu11
include $(BUILD_STATIC_LIBRARY)
