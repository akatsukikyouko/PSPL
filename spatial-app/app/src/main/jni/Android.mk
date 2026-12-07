LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE    := psplface
LOCAL_SRC_FILES := face_bridge.c
LOCAL_LDLIBS    := -ldl -llog
LOCAL_CFLAGS    := -O2 -Wall
include $(BUILD_SHARED_LIBRARY)
