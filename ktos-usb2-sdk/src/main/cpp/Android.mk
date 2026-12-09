# ----------------------------------------------------------------------------
# Copyright (c) 2026 Mfweb <h@i2s.io>
# SPDX-License-Identifier: MIT
# Module: host/android/sdk/ktos-usb2-sdk
# Brief:  NDK build rules for libktos_usb2_jni.so
# Author: Mfweb <h@i2s.io>
# Date:   2026-12-03
# ----------------------------------------------------------------------------
# Native JNI library wrapping KTOS USB 2.0 IQ codecs (CS16 / BLOCK_BP / PACK12),
# screen mirror RLE16 codec, CRC-32, and fast frame RMS/power telemetry.
#
# All C/H codec and protocol sources under $(LOCAL_PATH)/native are self-contained
# byte-identical copies so this SDK builds standalone outside the firmware tree.
LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := ktos_usb2_jni
LOCAL_C_INCLUDES := \
    $(LOCAL_PATH)/native/protocol \
    $(LOCAL_PATH)/native/codec
LOCAL_SRC_FILES := \
    ktos_usb2_jni.c \
    native/codec/usb2_iq_codec.c \
    native/codec/usb2_screen_codec.c
LOCAL_CFLAGS := -O3 -Wall -Wextra -Werror=implicit-function-declaration
ifeq ($(TARGET_ARCH_ABI),armeabi-v7a)
    LOCAL_ARM_NEON := true
endif
LOCAL_LDLIBS := -lm -llog
include $(BUILD_SHARED_LIBRARY)
