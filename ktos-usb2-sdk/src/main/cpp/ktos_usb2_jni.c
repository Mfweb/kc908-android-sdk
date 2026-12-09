/*
 * Copyright (c) 2026 Mfweb <h@i2s.io>
 * SPDX-License-Identifier: MIT
 *
 * @file ktos_usb2_jni.c
 * @module host/android/sdk/ktos-usb2-sdk
 * @brief JNI glue wrapping native NEON IQ/screen codecs, CRC-32, and frame RMS/power telemetry
 * @author Mfweb <h@i2s.io>
 * @date 2026-12-03
 */

#include "kc908/usb/usb2/usb2_iq_codec.h"
#include "kc908/usb/usb2/usb2_screen_codec.h"
#include "usb2_link_protocol.h"
#include <jni.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)vm;
    (void)reserved;
    /* Eagerly initialize the static CRC-32 lookup table single-threaded. */
    (void)kc_usb2_crc32("", 0u);
    return JNI_VERSION_1_6;
}

JNIEXPORT jint JNICALL Java_com_mfweb_ktos_usb2_KtosUsb2Codec_nativeCrc32(JNIEnv *env, jclass cls,
                                                                          jbyteArray data,
                                                                          jint offset,
                                                                          jint length) {
    (void)cls;
    if (!data || offset < 0 || length < 0)
        return 0;
    if (length == 0)
        return 0;
    jsize total = (*env)->GetArrayLength(env, data);
    if (offset > total || length > total - offset)
        return 0;
    jbyte *bytes = (*env)->GetByteArrayElements(env, data, NULL);
    if (!bytes)
        return 0;
    uint32_t crc = kc_usb2_crc32((const uint8_t *)bytes + offset, (size_t)length);
    (*env)->ReleaseByteArrayElements(env, data, bytes, JNI_ABORT);
    return (jint)crc;
}

JNIEXPORT jint JNICALL Java_com_mfweb_ktos_usb2_KtosUsb2Codec_nativeDecodeArray(
    JNIEnv *env, jclass cls, jint codec, jbyteArray src, jint srcOffset, jint srcLen,
    jshortArray dst, jint sampleCount) {
    (void)cls;
    if (!src || !dst || srcOffset < 0 || srcLen < 0 || sampleCount <= 0)
        return -22; /* -EINVAL */
    jsize srcTotal = (*env)->GetArrayLength(env, src);
    jsize dstTotal = (*env)->GetArrayLength(env, dst);
    if (srcOffset > srcTotal || srcLen > srcTotal - srcOffset || sampleCount > dstTotal / 2)
        return -22;

    jbyte *srcBytes = (*env)->GetByteArrayElements(env, src, NULL);
    if (!srcBytes)
        return -12;
    jshort *dstShorts = (*env)->GetShortArrayElements(env, dst, NULL);
    if (!dstShorts) {
        (*env)->ReleaseByteArrayElements(env, src, srcBytes, JNI_ABORT);
        return -12;
    }

    int rc = kc_usb2_iq_decode((uint32_t)codec, (const uint8_t *)srcBytes + srcOffset,
                               (size_t)srcLen, (int16_t *)dstShorts, (size_t)sampleCount);

    (*env)->ReleaseShortArrayElements(env, dst, dstShorts, rc == 0 ? 0 : JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, src, srcBytes, JNI_ABORT);
    return (jint)rc;
}

JNIEXPORT jint JNICALL Java_com_mfweb_ktos_usb2_KtosUsb2Codec_nativeDecodeDirect(
    JNIEnv *env, jclass cls, jint codec, jobject directBuf, jint srcOffset, jint srcLen,
    jshortArray dst, jint sampleCount) {
    (void)cls;
    if (!directBuf || !dst || srcOffset < 0 || srcLen < 0 || sampleCount <= 0)
        return -22;
    const uint8_t *base = (const uint8_t *)(*env)->GetDirectBufferAddress(env, directBuf);
    jlong cap = (*env)->GetDirectBufferCapacity(env, directBuf);
    jsize dstTotal = (*env)->GetArrayLength(env, dst);
    if (!base || cap < 0 || (jlong)srcOffset + (jlong)srcLen > cap || sampleCount > dstTotal / 2)
        return -22;

    jshort *dstShorts = (*env)->GetShortArrayElements(env, dst, NULL);
    if (!dstShorts)
        return -12;

    int rc = kc_usb2_iq_decode((uint32_t)codec, base + srcOffset, (size_t)srcLen,
                               (int16_t *)dstShorts, (size_t)sampleCount);

    (*env)->ReleaseShortArrayElements(env, dst, dstShorts, rc == 0 ? 0 : JNI_ABORT);
    return (jint)rc;
}

JNIEXPORT jdouble JNICALL Java_com_mfweb_ktos_usb2_KtosUsb2Codec_nativeComputeRmsDbfs(
    JNIEnv *env, jclass cls, jshortArray iq, jint sampleCount) {
    (void)cls;
    if (!iq || sampleCount <= 0)
        return -120.0;
    jsize total = (*env)->GetArrayLength(env, iq);
    if (sampleCount > total / 2)
        return -120.0;
    jshort *p = (*env)->GetShortArrayElements(env, iq, NULL);
    if (!p)
        return -120.0;

    double sum = 0.0;
    const double inv = 1.0 / 32768.0;
    for (int i = 0; i < sampleCount; i++) {
        double re = (double)p[2 * i] * inv;
        double im = (double)p[2 * i + 1] * inv;
        sum += re * re + im * im;
    }
    (*env)->ReleaseShortArrayElements(env, iq, p, JNI_ABORT);
    double mean = sum / (double)sampleCount;
    return 10.0 * log10(mean + 1e-12);
}

JNIEXPORT jint JNICALL Java_com_mfweb_ktos_usb2_KtosUsb2Codec_nativeMaxRateHz(JNIEnv *env,
                                                                              jclass cls, jint mode,
                                                                              jint codec) {
    (void)env;
    (void)cls;
    return (jint)kc_usb2_iq_max_rate_hz((uint32_t)mode, (uint32_t)codec);
}

JNIEXPORT jint JNICALL Java_com_mfweb_ktos_usb2_KtosUsb2Codec_nativeDecodeScreenRle16(
    JNIEnv *env, jclass cls, jbyteArray src, jint srcOffset, jint srcLen, jshortArray dst,
    jint pixelCount) {
    (void)cls;
    if (!src || !dst || srcOffset < 0 || srcLen < 0 || pixelCount <= 0)
        return -22; /* -EINVAL */
    jsize srcTotal = (*env)->GetArrayLength(env, src);
    jsize dstTotal = (*env)->GetArrayLength(env, dst);
    if (srcOffset > srcTotal || srcLen > srcTotal - srcOffset || dstTotal < pixelCount)
        return -22;

    jbyte *srcBytes = (*env)->GetByteArrayElements(env, src, NULL);
    if (!srcBytes)
        return -12;
    jshort *dstPixels = (*env)->GetShortArrayElements(env, dst, NULL);
    if (!dstPixels) {
        (*env)->ReleaseByteArrayElements(env, src, srcBytes, JNI_ABORT);
        return -12;
    }

    int rc = kc_usb2_screen_rle16_decode((const uint8_t *)srcBytes + srcOffset, (size_t)srcLen,
                                         (uint16_t *)dstPixels, (size_t)pixelCount);

    (*env)->ReleaseShortArrayElements(env, dst, dstPixels, rc == 0 ? 0 : JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, src, srcBytes, JNI_ABORT);
    return (jint)rc;
}

JNIEXPORT jint JNICALL Java_com_mfweb_ktos_usb2_KtosUsb2Codec_nativeApplyScreenRectDirect(
    JNIEnv *env, jclass cls, jint codec, jbyteArray src, jint srcOffset, jint srcLen, jint x,
    jint y, jint w, jint h, jobject fbDirectBuf, jint fbW, jint fbH) {
    (void)cls;
    if (!src || !fbDirectBuf || srcOffset < 0 || srcLen < 0 || fbW <= 0 || fbH <= 0 || x < 0 ||
        y < 0 || w <= 0 || h <= 0 || x > fbW - w || y > fbH - h)
        return -22;

    jsize srcTotal = (*env)->GetArrayLength(env, src);
    if (srcOffset > srcTotal || srcLen > srcTotal - srcOffset)
        return -22;

    uint16_t *fb = (uint16_t *)(*env)->GetDirectBufferAddress(env, fbDirectBuf);
    jlong fbCap = (*env)->GetDirectBufferCapacity(env, fbDirectBuf);
    jlong fbBytes = (jlong)fbW * (jlong)fbH * 2LL;
    if (!fb || fbCap < 0 || fbBytes <= 0 || fbCap < fbBytes)
        return -22;

    jbyte *srcBytes = (*env)->GetByteArrayElements(env, src, NULL);
    if (!srcBytes)
        return -12;

    const uint8_t *in = (const uint8_t *)srcBytes + srcOffset;
    size_t pixelCount = (size_t)w * (size_t)h;
    int rc = 0;

    if (codec == (jint)KC_USB2_SCREEN_CODEC_RAW) {
        if ((size_t)srcLen != pixelCount * 2u) {
            rc = -74; /* -EBADMSG */
        } else if (x == 0 && w == fbW) {
            memcpy(fb + (size_t)y * (size_t)fbW, in, (size_t)srcLen);
        } else {
            size_t rowBytes = (size_t)w * 2u;
            for (jint row = 0; row < h; row++) {
                memcpy(fb + ((size_t)(y + row) * (size_t)fbW + (size_t)x),
                       in + (size_t)row * rowBytes, rowBytes);
            }
        }
    } else if (codec == (jint)KC_USB2_SCREEN_CODEC_RLE16) {
        if (x == 0 && w == fbW) {
            rc = kc_usb2_screen_rle16_decode(in, (size_t)srcLen, fb + (size_t)y * (size_t)fbW,
                                             pixelCount);
        } else {
            uint16_t stackBuf[4096];
            uint16_t *tmp = pixelCount <= 4096u ? stackBuf : (uint16_t *)malloc(pixelCount * 2u);
            if (!tmp) {
                rc = -12;
            } else {
                rc = kc_usb2_screen_rle16_decode(in, (size_t)srcLen, tmp, pixelCount);
                if (rc == 0) {
                    size_t rowBytes = (size_t)w * 2u;
                    for (jint row = 0; row < h; row++) {
                        memcpy(fb + ((size_t)(y + row) * (size_t)fbW + (size_t)x),
                               tmp + (size_t)row * (size_t)w, rowBytes);
                    }
                }
                if (tmp != stackBuf)
                    free(tmp);
            }
        }
    } else {
        rc = -95; /* -ENOTSUP */
    }

    (*env)->ReleaseByteArrayElements(env, src, srcBytes, JNI_ABORT);
    return (jint)rc;
}
