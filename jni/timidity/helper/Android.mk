LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)

# Built as a static library and linked into libtimidityplusplus.so. The
# separate shared object and its dlopen()/dlsym() bridge are gone (audit
# items N5/N6/N8): one library means no absolute-path dlopen that breaks
# when extractNativeLibs=false, no half-initialised handles and no way for
# a missing symbol to turn into a silent NULL at runtime.
LOCAL_MODULE := timidityhelperstatic

#LOCAL_C_INCLUDES := $(LOCAL_PATH)/..
#LOCAL_C_INCLUDES += $(LOCAL_PATH)/../timidity
#LOCAL_C_INCLUDES += $(LOCAL_PATH)/../utils

LOCAL_CPP_EXTENSION := .cpp

LOCAL_SRC_FILES:= helper.c
LOCAL_CFLAGS += -DHAVE_CONFIG_H -O3 -fno-strict-aliasing -fno-math-errno -fno-trapping-math
LOCAL_EXPORT_LDLIBS := -llog -lz
#LOCAL_SHARED_LIBRARIES := timidityplusplus
LOCAL_LDLIBS = -llog -lz
include $(BUILD_STATIC_LIBRARY)
