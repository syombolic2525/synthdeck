LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)

LOCAL_MODULE := stocktimiditycli
LOCAL_C_INCLUDES := \
 $(LOCAL_PATH)/src \
 $(LOCAL_PATH)/src/timidity \
 $(LOCAL_PATH)/src/utils \
 $(LOCAL_PATH)/src/libarc \
 $(LOCAL_PATH)/src/libunimod \
 $(LOCAL_PATH)/src/interface
LOCAL_CFLAGS := -DHAVE_CONFIG_H -DSYNTHDECK_CFG_CLI -D_FILE_OFFSET_BITS=64 -O3 -ffp-contract=off \
 -fno-strict-aliasing -fno-math-errno -fno-trapping-math \
 -Wno-format-security -Wno-deprecated-non-prototype \
 -Wno-void-pointer-to-int-cast -Wno-implicit-const-int-float-conversion
LOCAL_SRC_FILES := \
 src/utils/bitset.c src/utils/fft4g.c src/utils/mblock.c src/utils/memb.c \
 src/utils/nkflib.c src/utils/strtab.c src/utils/timer.c src/utils/support.c \
 src/libarc/arc.c src/libarc/arc_lzh.c src/libarc/arc_mime.c src/libarc/arc_tar.c \
 src/libarc/arc_zip.c src/libarc/deflate.c src/libarc/explode.c src/libarc/inflate.c \
 src/libarc/unlzh.c src/libarc/url.c src/libarc/url_b64decode.c src/libarc/url_buff.c \
 src/libarc/url_cache.c src/libarc/url_dir.c src/libarc/url_file.c src/libarc/url_hqxdecode.c \
 src/libarc/url_inflate.c src/libarc/url_mem.c src/libarc/url_pipe.c src/libarc/url_qsdecode.c \
 src/libarc/url_uudecode.c \
 src/libunimod/load_669.c src/libunimod/load_amf.c src/libunimod/load_dsm.c src/libunimod/load_far.c \
 src/libunimod/load_gdm.c src/libunimod/load_imf.c src/libunimod/load_it.c src/libunimod/load_m15.c \
 src/libunimod/load_med.c src/libunimod/load_mod.c src/libunimod/load_mtm.c src/libunimod/load_okt.c \
 src/libunimod/load_s3m.c src/libunimod/load_stm.c src/libunimod/load_stx.c src/libunimod/load_ult.c \
 src/libunimod/load_uni.c src/libunimod/load_xm.c src/libunimod/mloader.c src/libunimod/mlutil.c \
 src/libunimod/mmsup.c src/libunimod/munitrk.c \
 src/timidity/aiff_a.c src/timidity/aq.c src/timidity/au_a.c src/timidity/audio_cnv.c \
 src/timidity/common.c src/timidity/controls.c src/timidity/effect.c src/timidity/filter.c \
 src/timidity/freq.c src/timidity/instrum.c src/timidity/list_a.c src/timidity/loadtab.c \
 src/timidity/m2m.c src/timidity/mfi.c src/timidity/midi_a.c src/timidity/miditrace.c src/timidity/mix.c \
 src/timidity/mod.c src/timidity/mod2midi.c src/timidity/modmid_a.c src/timidity/mt19937ar.c \
 src/timidity/optcode.c src/timidity/output.c src/timidity/playmidi.c src/timidity/quantity.c \
 src/timidity/raw_a.c src/timidity/rcp.c src/timidity/readmidi.c src/timidity/recache.c \
 src/timidity/resample.c src/timidity/reverb.c src/timidity/sbkconv.c src/timidity/sffile.c \
 src/timidity/sfitem.c src/timidity/smfconv.c src/timidity/smplfile.c src/timidity/sndfont.c \
 src/timidity/tables.c src/timidity/timidity.c src/timidity/version.c src/timidity/wave_a.c \
 src/timidity/wrd_read.c src/timidity/wrdt.c \
 src/interface/dumb_c.c src/interface/wrdt_dumb.c src/interface/wrdt_tty.c
LOCAL_LDLIBS := -lz -lm
include $(BUILD_EXECUTABLE)
