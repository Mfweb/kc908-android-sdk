/*
 * Copyright (c) 2026 Mfweb <h@i2s.io>
 * SPDX-License-Identifier: MIT
 *
 * @file KtosUsb2Codec.kt
 * @module host/android/sdk/ktos-usb2-sdk
 * @brief Native NEON JNI codec bridge and pure-Kotlin fallback for IQ/screen streams and CRC-32
 * @author Mfweb <h@i2s.io>
 * @date 2026-12-03
 */
package com.mfweb.ktos.usb2

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10

/**
 * Native NEON-accelerated IQ/screen codec & CRC-32 bridge (libktos_usb2_jni.so)
 * with bit-exact pure-Kotlin fallback for JVM host unit testing.
 */
object KtosUsb2Codec {
    val isNativeLoaded: Boolean = try {
        System.loadLibrary("ktos_usb2_jni")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    private val crcTable: IntArray by lazy {
        IntArray(256) { i ->
            var c = i
            repeat(8) {
                c = if ((c and 1) != 0) (0xEDB88320.toInt() xor (c ushr 1)) else (c ushr 1)
            }
            c
        }
    }

    @JvmStatic
    private external fun nativeCrc32(data: ByteArray, offset: Int, length: Int): Int

    @JvmStatic
    private external fun nativeDecodeArray(
        codec: Int,
        src: ByteArray,
        srcOffset: Int,
        srcLen: Int,
        dst: ShortArray,
        sampleCount: Int
    ): Int

    @JvmStatic
    private external fun nativeDecodeDirect(
        codec: Int,
        directBuf: ByteBuffer,
        srcOffset: Int,
        srcLen: Int,
        dst: ShortArray,
        sampleCount: Int
    ): Int

    @JvmStatic
    private external fun nativeComputeRmsDbfs(iq: ShortArray, sampleCount: Int): Double

    @JvmStatic
    private external fun nativeMaxRateHz(mode: Int, codec: Int): Int

    @JvmStatic
    private external fun nativeDecodeScreenRle16(
        src: ByteArray,
        srcOffset: Int,
        srcLen: Int,
        dst: ShortArray,
        pixelCount: Int
    ): Int

    @JvmStatic
    private external fun nativeApplyScreenRectDirect(
        codec: Int,
        src: ByteArray,
        srcOffset: Int,
        srcLen: Int,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        fbDirectBuf: ByteBuffer,
        fbW: Int,
        fbH: Int
    ): Int

    fun crc32(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        if (length <= 0) return 0
        if (isNativeLoaded) {
            return nativeCrc32(data, offset, length)
        }
        var crc = 0xFFFFFFFF.toInt()
        val tbl = crcTable
        for (i in offset until offset + length) {
            val b = data[i].toInt() and 0xFF
            crc = tbl[(crc xor b) and 0xFF] xor (crc ushr 8)
        }
        return crc xor 0xFFFFFFFF.toInt()
    }

    fun decodeDirect(
        codec: KtosIqCodec,
        directBuf: ByteBuffer,
        srcOffset: Int,
        srcLen: Int,
        dst: ShortArray,
        sampleCount: Int
    ): Int {
        if (isNativeLoaded && directBuf.isDirect) {
            return nativeDecodeDirect(codec.code, directBuf, srcOffset, srcLen, dst, sampleCount)
        }
        val tmp = ByteArray(srcLen)
        val dup = directBuf.duplicate()
        dup.position(srcOffset)
        dup.get(tmp, 0, srcLen)
        return decodeArray(codec, tmp, 0, srcLen, dst, sampleCount)
    }

    fun decodeArray(
        codec: KtosIqCodec,
        src: ByteArray,
        srcOffset: Int,
        srcLen: Int,
        dst: ShortArray,
        sampleCount: Int
    ): Int {
        if (isNativeLoaded) {
            return nativeDecodeArray(codec.code, src, srcOffset, srcLen, dst, sampleCount)
        }
        return decodeKotlin(codec, src, srcOffset, srcLen, dst, sampleCount)
    }

    fun computeRmsDbfs(iq: ShortArray, sampleCount: Int): Double {
        if (sampleCount <= 0) return -120.0
        if (isNativeLoaded) {
            return nativeComputeRmsDbfs(iq, sampleCount)
        }
        var sum = 0.0
        val inv = 1.0 / 32768.0
        for (i in 0 until sampleCount) {
            val re = iq[2 * i] * inv
            val im = iq[2 * i + 1] * inv
            sum += re * re + im * im
        }
        return 10.0 * log10(sum / sampleCount + 1e-12)
    }

    fun maxRateHz(mode: KtosIqMode, codec: KtosIqCodec): Int {
        if (isNativeLoaded) {
            return nativeMaxRateHz(mode.code, codec.code)
        }
        return KtosUsb2Protocol.maxRateHz(mode, codec)
    }

    /**
     * Decode an extended PackBits RLE16 stream into [dst] expecting exactly [pixelCount] RGB565
     * pixels. Uses NEON/C JNI when loaded, with bit-exact pure-Kotlin fallback on JVM tests.
     */
    fun decodeScreenRle16(
        src: ByteArray,
        srcOffset: Int,
        srcLen: Int,
        dst: ShortArray,
        pixelCount: Int
    ): Int {
        if (pixelCount <= 0 || srcOffset < 0 || srcLen < 0 ||
            srcOffset > src.size || srcLen > src.size - srcOffset || dst.size < pixelCount
        ) {
            return KtosUsb2Protocol.ERR_EINVAL
        }
        if (isNativeLoaded) {
            return nativeDecodeScreenRle16(src, srcOffset, srcLen, dst, pixelCount)
        }
        return decodeScreenRle16Kotlin(src, srcOffset, srcLen, dst, pixelCount)
    }

    /**
     * Decode a RAW or RLE16 dirty rectangle `(x, y, w, h)` directly into an 800x480 RGB565
     * little-endian framebuffer [fbBuf] (direct ByteBuffer preferred for zero-copy JNI blit).
     */
    fun applyScreenRectToRgb565(
        codec: KtosScreenCodec,
        src: ByteArray,
        srcOffset: Int,
        srcLen: Int,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        fbBuf: ByteBuffer,
        fbW: Int = KtosUsb2Protocol.SCREEN_WIDTH,
        fbH: Int = KtosUsb2Protocol.SCREEN_HEIGHT
    ): Int {
        if (fbW <= 0 || fbH <= 0 || x < 0 || y < 0 || w <= 0 || h <= 0 ||
            x > fbW - w || y > fbH - h || srcOffset < 0 || srcLen < 0 ||
            srcOffset > src.size || srcLen > src.size - srcOffset ||
            fbW.toLong() * fbH.toLong() * 2L > fbBuf.capacity().toLong()
        ) {
            return KtosUsb2Protocol.ERR_EINVAL
        }
        if (isNativeLoaded && fbBuf.isDirect) {
            return nativeApplyScreenRectDirect(
                codec.code, src, srcOffset, srcLen, x, y, w, h, fbBuf, fbW, fbH
            )
        }
        val pixelCount = w * h
        return when (codec) {
            KtosScreenCodec.RAW -> {
                if (srcLen != pixelCount * 2) return KtosUsb2Protocol.ERR_EBADMSG
                val rowBytes = w * 2
                val dup = fbBuf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                if (x == 0 && w == fbW) {
                    dup.position(y * fbW * 2)
                    dup.put(src, srcOffset, srcLen)
                } else {
                    for (row in 0 until h) {
                        dup.position(((y + row) * fbW + x) * 2)
                        dup.put(src, srcOffset + row * rowBytes, rowBytes)
                    }
                }
                0
            }
            KtosScreenCodec.RLE16 -> {
                val pixels = ShortArray(pixelCount)
                val rc = decodeScreenRle16Kotlin(src, srcOffset, srcLen, pixels, pixelCount)
                if (rc != 0) return rc
                val dup = fbBuf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                if (x == 0 && w == fbW) {
                    dup.position(y * fbW * 2)
                    for (i in 0 until pixelCount) dup.putShort(pixels[i])
                } else {
                    for (row in 0 until h) {
                        dup.position(((y + row) * fbW + x) * 2)
                        val rowOff = row * w
                        for (col in 0 until w) dup.putShort(pixels[rowOff + col])
                    }
                }
                0
            }
        }
    }

    // Pure-Kotlin exact fallback mirroring native/codec/usb2_screen_codec.c
    private fun decodeScreenRle16Kotlin(
        src: ByteArray,
        srcOffset: Int,
        srcLen: Int,
        dst: ShortArray,
        pixelCount: Int
    ): Int {
        var pos = srcOffset
        val end = srcOffset + srcLen
        var out = 0
        while (pos < end) {
            val ctrl = src[pos++].toInt() and 0xFF
            if (ctrl < 0x80) {
                val count = ctrl + 1
                val need = count * 2
                if (need > end - pos) return KtosUsb2Protocol.ERR_EBADMSG
                if (count > pixelCount - out) return KtosUsb2Protocol.ERR_EOVERFLOW
                for (k in 0 until count) {
                    val lo = src[pos++].toInt() and 0xFF
                    val hi = src[pos++].toInt() and 0xFF
                    dst[out++] = (lo or (hi shl 8)).toShort()
                }
            } else if (ctrl < 0xFF) {
                val count = (ctrl - 0x80) + 2
                if (2 > end - pos) return KtosUsb2Protocol.ERR_EBADMSG
                if (count > pixelCount - out) return KtosUsb2Protocol.ERR_EOVERFLOW
                val lo = src[pos++].toInt() and 0xFF
                val hi = src[pos++].toInt() and 0xFF
                val px = (lo or (hi shl 8)).toShort()
                for (k in 0 until count) dst[out++] = px
            } else {
                if (4 > end - pos) return KtosUsb2Protocol.ERR_EBADMSG
                val cntLo = src[pos++].toInt() and 0xFF
                val cntHi = src[pos++].toInt() and 0xFF
                val count = cntLo or (cntHi shl 8)
                val lo = src[pos++].toInt() and 0xFF
                val hi = src[pos++].toInt() and 0xFF
                val px = (lo or (hi shl 8)).toShort()
                if (count == 0) return KtosUsb2Protocol.ERR_EBADMSG
                if (count > pixelCount - out) return KtosUsb2Protocol.ERR_EOVERFLOW
                for (k in 0 until count) dst[out++] = px
            }
        }
        return if (out == pixelCount) 0 else KtosUsb2Protocol.ERR_EBADMSG
    }

    // Pure-Kotlin exact fallback mirroring native/codec/usb2_iq_codec.c
    private fun decodeKotlin(
        codec: KtosIqCodec,
        src: ByteArray,
        srcOffset: Int,
        srcLen: Int,
        dst: ShortArray,
        sampleCount: Int
    ): Int {
        if (sampleCount <= 0 || dst.size < sampleCount * 2) return KtosUsb2Protocol.ERR_EINVAL
        return when (codec) {
            KtosIqCodec.CS16 -> {
                if (srcLen != sampleCount * 4) return KtosUsb2Protocol.ERR_EBADMSG
                val bb = ByteBuffer.wrap(src, srcOffset, srcLen).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until sampleCount * 2) {
                    dst[i] = bb.short
                }
                0
            }
            KtosIqCodec.PACK12 -> {
                if (srcLen != sampleCount * 3) return KtosUsb2Protocol.ERR_EBADMSG
                var o = srcOffset
                for (i in 0 until sampleCount) {
                    val b0 = src[o++].toInt() and 0xFF
                    val b1 = src[o++].toInt() and 0xFF
                    val b2 = src[o++].toInt() and 0xFF
                    val a = b0 or ((b1 and 0x0F) shl 8)
                    val b = (b1 ushr 4) or (b2 shl 4)
                    dst[2 * i] = (a shl 4).toShort()
                    dst[2 * i + 1] = (b shl 4).toShort()
                }
                0
            }
            KtosIqCodec.BLOCK_BP -> decodeBlockBpKotlin(src, srcOffset, srcLen, dst, sampleCount)
            KtosIqCodec.PCM16 -> KtosUsb2Protocol.ERR_ENOTSUP
        }
    }

    private fun decodeBlockBpKotlin(
        src: ByteArray,
        srcOffset: Int,
        srcLen: Int,
        dst: ShortArray,
        sampleCount: Int
    ): Int {
        var pos = srcOffset
        val end = srcOffset + srcLen
        var sampleIdx = 0
        while (sampleIdx < sampleCount) {
            if (pos >= end) return KtosUsb2Protocol.ERR_EBADMSG
            val hdr = src[pos++].toInt() and 0xFF
            val tz = (hdr ushr 5) and 0x07
            val k = hdr and 0x1F
            if (k > 16) return KtosUsb2Protocol.ERR_EBADMSG
            val blkSamples = minOf(KtosUsb2Protocol.IQ_BP_BLOCK_SAMPLES, sampleCount - sampleIdx)
            val n = blkSamples * 2
            val outBase = sampleIdx * 2
            val needBytes = (n * k + 7) / 8
            if (pos + needBytes > end) return KtosUsb2Protocol.ERR_EBADMSG
            when {
                k == 0 -> {
                    for (i in 0 until n) dst[outBase + i] = 0
                }
                k == 16 && tz == 0 -> {
                    val bb = ByteBuffer.wrap(src, pos, needBytes).order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until n) dst[outBase + i] = bb.short
                }
                else -> {
                    val mask = (1L shl k) - 1L
                    val signBit = 1L shl (k - 1)
                    val signExt = (-1L) xor mask
                    var acc = 0L
                    var bits = 0
                    var p = pos
                    val pEnd = pos + needBytes
                    for (i in 0 until n) {
                        while (bits < k && p < pEnd) {
                            acc = acc or ((src[p++].toLong() and 0xFFL) shl bits)
                            bits += 8
                        }
                        var v = acc and mask
                        acc = acc ushr k
                        bits -= k
                        if ((v and signBit) != 0L) {
                            v = v or signExt
                        }
                        dst[outBase + i] = (v.toInt() shl tz).toShort()
                    }
                }
            }
            pos += needBytes
            sampleIdx += blkSamples
        }
        return if (pos == end) 0 else KtosUsb2Protocol.ERR_EBADMSG
    }
}
