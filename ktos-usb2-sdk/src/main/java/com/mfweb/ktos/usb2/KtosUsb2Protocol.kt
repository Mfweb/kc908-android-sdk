/*
 * Copyright (c) 2026 Mfweb <h@i2s.io>
 * SPDX-License-Identifier: MIT
 *
 * @file KtosUsb2Protocol.kt
 * @module host/android/sdk/ktos-usb2-sdk
 * @brief Wire constants and little-endian binary frame codecs for KTOS USB 2.0 protocol
 * @author Mfweb <h@i2s.io>
 * @date 2026-12-03
 */
package com.mfweb.ktos.usb2

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Exact wire constants and binary codecs matching the bundled `native/protocol/usb2_link_protocol.h`
 * and the KTOS binary image / KCApp transfer protocol.
 *
 * All multi-byte fields use fixed-width little-endian integers.
 */
object KtosUsb2Protocol {
    // USB Interface matching descriptors (FunctionFS vendor-specific interface)
    const val INTERFACE_CLASS = 0xFF
    const val INTERFACE_SUBCLASS = 0x90
    const val INTERFACE_PROTOCOL = 0x08
    const val INTERFACE_NAME = "KC908 USB2 MCP+IQ"

    // Control framing (EP2 OUT request / EP1 IN reply)
    const val CTRL_MAGIC = 0x3132554B // 'KU21'
    const val CTRL_VERSION = 1
    const val CTRL_HDR_BYTES = 24
    const val CTRL_MAX_PAYLOAD = 65536
    const val EP2_OUT_CHUNK_BYTES = 512 // Linux 4.4 ChipIdea ci_hdrc single-dTD safe chunk
    const val EP1_IN_CHUNK_BYTES = 16384
    const val KEEPALIVE_TIMEOUT_MS = 3000L
    const val KEEPALIVE_INTERVAL_MS = 1000L

    // Dedicated IQ, Demod, Screen & Telemetry Bulk IN framing (EP3 IN)
    const val IQ_FRAME_MAGIC = 0x3151494B // 'KIQ1'
    const val DEMOD_FRAME_MAGIC = 0x314D444B // 'KDM1'
    const val SCREEN_FRAME_MAGIC = 0x3143534B // 'KSC1'
    const val TELEM_FRAME_MAGIC = 0x314C544B // 'KTL1'
    const val IQ_FRAME_HDR_BYTES = 32
    const val DEMOD_FRAME_HDR_BYTES = 32
    const val SCREEN_CHUNK_HDR_BYTES = 32
    const val TELEM_FRAME_HDR_BYTES = 32
    const val TELEM_MAX_PAYLOAD = 4096
    const val SPECTRUM_MAX_BINS = 800
    const val SCREEN_WIDTH = 800
    const val SCREEN_HEIGHT = 480
    const val SCREEN_FB_BYTES = SCREEN_WIDTH * SCREEN_HEIGHT * 2
    const val SCREEN_CHUNK_MAX_PAYLOAD = 32768
    const val SCREEN_DEFAULT_FPS = 30
    const val SCREEN_MAX_FPS = 60
    const val IQ_CHUNK_SAMPLES = 8000
    const val IQ_BP_BLOCK_SAMPLES = 64
    const val IQ_AIO_BUF_BYTES = 40960

    // Struct sizes
    const val IQ_CONFIG_BYTES = 48
    const val IQ_TUNE_BYTES = 32
    const val IQ_STATUS_BYTES = 96
    const val SCREEN_CONFIG_BYTES = 24
    const val SCREEN_STATUS_BYTES = 88
    const val TOUCH_EVENT_BYTES = 16
    const val KEY_EVENT_BYTES = 16
    const val NET_POLL_REQ_BYTES = 16
    const val NET_POLL_REP_BYTES = 32
    const val NET_REQ_META_BYTES = 32
    const val NET_REQ_BODY_REQ_BYTES = 24
    const val NET_REQ_BODY_REP_BYTES = 24
    const val NET_RESP_HEAD_REQ_BYTES = 32
    const val NET_RESP_DATA_REQ_BYTES = 24
    const val NET_FLOW_REP_BYTES = 24
    const val NET_FINISH_REQ_BYTES = 32
    const val NET_STATUS_BYTES = 64
    const val MODE_REQ_BYTES = 16
    const val MODE_STATUS_BYTES = 32
    const val SUB_REQ_BYTES = 64
    const val SUB_STATUS_BYTES = 64
    const val SUB_POLL_REQ_BYTES = 16
    const val SUB_POLL_REP_BYTES = 24
    const val BW_STATUS_BYTES = 88
    const val BARO_SAMPLE_BYTES = 40
    const val ATTITUDE_SAMPLE_BYTES = 64
    const val GPS_SAMPLE_BYTES = 48
    const val POWER_SAMPLE_BYTES = 32
    const val SPECTRUM_SAMPLE_HDR_BYTES = 48
    const val RECEIVER_SAMPLE_BYTES = 48
    const val EVENT_PAYLOAD_BYTES = 48

    // USB2 shared network relay limits
    const val NET_HOST_TIMEOUT_MS = 4000L
    const val NET_MAX_URL_BYTES = 2048
    const val NET_MAX_HEADERS_BYTES = 8192
    const val NET_MAX_INLINE_BODY = 32768
    const val NET_MAX_CHUNK_BYTES = 49152
    const val NET_DEFAULT_CHUNK_BYTES = 16384
    const val NET_MAX_DETAIL_BYTES = 256
    const val NET_RING_BYTES = 65536

    // Safety bandwidth budget (reserving >40% headroom below 42.4 MB/s USB 2.0 HS ceiling)
    const val WIRE_BUDGET_BPS = 25_000_000
    const val BW_WARN_PCT = 80
    const val BW_CRIT_PCT = 95
    const val IQ_MIN_RATE_HZ = 2_500
    const val IQ_MAX_RATE_CS16_HZ = 6_000_000
    const val IQ_MAX_RATE_BP_WIDE_HZ = 6_000_000
    const val IQ_MAX_RATE_BP_TAP_HZ = 5_000_000
    const val IQ_MAX_RATE_PACK12_HZ = 8_000_000

    // Control opcodes
    const val OP_PING = 0x01
    const val OP_AGENT = 0x02
    const val OP_IMAGE = 0x03
    const val OP_IQ_START = 0x10
    const val OP_IQ_STOP = 0x11
    const val OP_IQ_STATUS = 0x12
    const val OP_IQ_TUNE = 0x13
    const val OP_DEMOD_START = 0x20
    const val OP_DEMOD_STOP = 0x21
    const val OP_DEMOD_STATUS = 0x22
    const val OP_DEMOD_PULL = 0x23
    const val OP_SCREEN_START = 0x30
    const val OP_SCREEN_STOP = 0x31
    const val OP_SCREEN_STATUS = 0x32
    const val OP_SCREEN_KEYFRAME = 0x33
    const val OP_TOUCH_INPUT = 0x34
    const val OP_KEY_INPUT = 0x35
    const val OP_NET_POLL = 0x40
    const val OP_NET_REQ_BODY = 0x41
    const val OP_NET_RESP_HEAD = 0x42
    const val OP_NET_RESP_DATA = 0x43
    const val OP_NET_FINISH = 0x44
    const val OP_NET_STATUS = 0x45
    const val OP_MODE_SET = 0x50
    const val OP_MODE_GET = 0x51
    const val OP_SUB_SET = 0x52
    const val OP_SUB_STATUS = 0x53
    const val OP_SUB_POLL = 0x54
    const val OP_BW_STATUS = 0x55

    // USB2 operating mode & subscription masks/flags (Issues #70 & #58)
    const val MODE_REQ_KEEP_BG_SUBS = 1 shl 0

    const val MODE_FLAG_UI_LOCKED = 1 shl 0
    const val MODE_FLAG_FULLSCREEN = 1 shl 1
    const val MODE_FLAG_LOCAL_ESCAPED = 1 shl 2
    const val MODE_FLAG_BW_WARNING = 1 shl 3
    const val MODE_FLAG_BW_CRITICAL = 1 shl 4

    const val STREAM_COUNT = 10
    const val BG_TELEM_MASK =
        (1 shl 1) or (1 shl 2) or (1 shl 3) or (1 shl 4) or (1 shl 9)
    const val SCREEN_MIRROR_ALLOWED_MASK = (1 shl 0) or BG_TELEM_MASK
    const val PURE_DATA_ALLOWED_MASK =
        BG_TELEM_MASK or (1 shl 5) or (1 shl 6) or (1 shl 7) or (1 shl 8)
    const val BACKEND_TELEM_MASK =
        (1 shl 1) or (1 shl 2) or (1 shl 3) or (1 shl 4) or (1 shl 7) or (1 shl 8)

    const val BW_FLAG_HIGH_UTIL = 1 shl 0
    const val BW_FLAG_OVER_BUDGET = 1 shl 1
    const val BW_FLAG_EST_EXCEEDED = 1 shl 2
    const val BW_FLAG_DROPS = 1 shl 3
    const val BW_FLAG_BACKPRESSURE = 1 shl 4

    const val TELEM_FMT_BINARY = 0
    const val TELEM_FMT_JSON = 1

    const val TELEM_FLAG_DISCONTINUITY = 1 shl 0
    const val TELEM_FLAG_PADDED4 = 1 shl 3
    const val TELEM_FLAG_BW_WARNING = 1 shl 4

    // Demod PCM frame flags (kc_usb2_demod_frame_hdr.flags)
    const val DEMOD_FLAG_SQUELCH_OPEN = 1 shl 1
    const val DEMOD_FLAG_STEREO_LOCKED = 1 shl 2
    const val DEMOD_FLAG_MUTED = 1 shl 4
    const val DEMOD_FLAG_STEREO_ACTIVE = 1 shl 5

    // USB2 shared network actions / states / flags
    const val NET_ACT_NONE = 0
    const val NET_ACT_START = 1
    const val NET_ACT_CANCEL = 2
    const val NET_ACT_WINDOW = 3

    const val NET_STATE_IDLE = 0
    const val NET_STATE_PENDING = 1
    const val NET_STATE_ACTIVE = 2
    const val NET_STATE_CANCELING = 3

    const val NET_HOST_ONLINE = 1 shl 0
    const val NET_HOST_ALLOW_ANY = 1 shl 1
    const val NET_HOST_STOPPING = 1 shl 2

    const val NET_POLL_TX_EOF = 1 shl 0

    const val NET_REQ_FOLLOW_REDIRECTS = 1 shl 0
    const val NET_REQ_BODY_STREAMED = 1 shl 1
    const val NET_REQ_BODY_UNKNOWN_LEN = 1 shl 2

    const val NET_BODY_EOF = 1 shl 0
    const val NET_BODY_CANCELED = 1 shl 1

    const val NET_RESP_HAS_LENGTH = 1 shl 0
    const val NET_RESP_NO_BODY = 1 shl 1

    const val NET_DATA_EOF = 1 shl 0
    const val NET_FLOW_CANCELED = 1 shl 0

    // Screen mirror config & chunk flags
    const val SCREEN_FLAG_DIRTY_RECT = 1 shl 0
    const val SCREEN_CHUNK_KEYFRAME = 1 shl 0
    const val SCREEN_CHUNK_PADDED4 = 1 shl 3

    // Virtual keyboard modifiers
    const val KEY_MOD_SHIFT = 1 shl 0

    // IQ config flags
    const val IQ_FLAG_CLAMP_RATE = 1 shl 0
    const val IQ_FLAG_HF_FILTER = 1 shl 1

    // IQ tune flags
    const val TUNE_FLAG_FREQ = 1 shl 0
    const val TUNE_FLAG_GAIN = 1 shl 1

    // Per-frame flags (kc_usb2_iq_frame_hdr.flags)
    const val FRAME_FLAG_DISCONTINUITY = 1 shl 0
    const val FRAME_FLAG_RETUNED = 1 shl 1
    const val FRAME_FLAG_TEST_PATTERN = 1 shl 2
    const val FRAME_FLAG_PADDED4 = 1 shl 3
    const val FRAME_FLAG_OVERLOAD = 1 shl 4

    // Image / KCApp transfer protocol
    const val IMAGE_MAGIC = 0x474D494B // 'KIMG'
    const val IMAGE_HEADER_BYTES = 16
    const val IMAGE_INFO_BYTES = 320
    const val IMAGE_MAX_BYTES = 16 * 1024 * 1024
    const val APP_MAX_BYTES = 4 * 1024 * 1024
    const val IMAGE_WRITE_CHUNK = 4000
    const val IMAGE_READ_CHUNK = 61440

    const val IMAGE_OP_UPLOAD = 1
    const val IMAGE_OP_WRITE = 2
    const val IMAGE_OP_COMMIT = 3
    const val IMAGE_OP_OPEN = 4
    const val IMAGE_OP_READ = 5
    const val IMAGE_OP_CLOSE = 6
    const val IMAGE_OP_REMOVE = 7
    const val IMAGE_OP_APP_UPLOAD = 8
    const val IMAGE_OP_APP_REMOVE = 9

    // Standard Linux errno codes returned negated by firmware (and sent back in OP_NET_FINISH)
    const val ERR_EPERM = -1
    const val ERR_ENOENT = -2
    const val ERR_EIO = -5
    const val ERR_EAGAIN = -11
    const val ERR_ENOMEM = -12
    const val ERR_EACCES = -13
    const val ERR_EBUSY = -16
    const val ERR_EINVAL = -22
    const val ERR_EFBIG = -27
    const val ERR_ENOSPC = -28
    const val ERR_ERANGE = -34
    const val ERR_EPROTO = -71
    const val ERR_EBADMSG = -74
    const val ERR_EOVERFLOW = -75
    const val ERR_ENOTSUP = -95
    const val ERR_ENETDOWN = -100
    const val ERR_ENETUNREACH = -101
    const val ERR_ECONNRESET = -104
    const val ERR_ENOBUFS = -105
    const val ERR_ETIMEDOUT = -110
    const val ERR_ECONNREFUSED = -111
    const val ERR_EHOSTUNREACH = -113
    const val ERR_EREMOTEIO = -121
    const val ERR_ECANCELED = -125
    const val ERR_EKEYREJECTED = -129

    fun maxRateHz(mode: KtosIqMode, codec: KtosIqCodec): Int = when {
        mode == KtosIqMode.TAP -> IQ_MAX_RATE_BP_TAP_HZ
        codec == KtosIqCodec.CS16 -> IQ_MAX_RATE_CS16_HZ
        codec == KtosIqCodec.BLOCK_BP -> IQ_MAX_RATE_BP_WIDE_HZ
        codec == KtosIqCodec.PACK12 -> IQ_MAX_RATE_PACK12_HZ
        else -> 0
    }

    fun encodeCtrlFrame(opcode: Int, seq: Int, payload: ByteArray?): ByteArray {
        val len = payload?.size ?: 0
        require(len <= CTRL_MAX_PAYLOAD) { "Payload exceeds $CTRL_MAX_PAYLOAD bytes" }
        val crc = if (len > 0 && payload != null) KtosUsb2Codec.crc32(payload, 0, len) else 0
        val buf = ByteBuffer.allocate(CTRL_HDR_BYTES + len).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(CTRL_MAGIC)
        buf.putShort(CTRL_VERSION.toShort())
        buf.putShort(opcode.toShort())
        buf.putInt(seq)
        buf.putInt(len)
        buf.putInt(0) // status
        buf.putInt(crc)
        if (len > 0 && payload != null) {
            buf.put(payload)
        }
        return buf.array()
    }

    data class CtrlReply(
        val opcode: Int,
        val seq: Int,
        val status: Int,
        val payload: ByteArray
    )

    fun decodeCtrlReply(data: ByteArray, totalLen: Int): CtrlReply {
        if (totalLen < CTRL_HDR_BYTES) {
            throw KtosProtocolException("Short control reply ($totalLen B)")
        }
        val bb = ByteBuffer.wrap(data, 0, totalLen).order(ByteOrder.LITTLE_ENDIAN)
        val magic = bb.int
        val version = bb.short.toInt() and 0xFFFF
        val opcode = bb.short.toInt() and 0xFFFF
        val seq = bb.int
        val payloadLen = bb.int
        val status = bb.int
        val crc = bb.int
        if (magic != CTRL_MAGIC || version != CTRL_VERSION) {
            throw KtosProtocolException("Bad reply header magic=0x${magic.toString(16)} ver=$version")
        }
        if (payloadLen < 0 || payloadLen > CTRL_MAX_PAYLOAD || totalLen < CTRL_HDR_BYTES + payloadLen) {
            throw KtosProtocolException("Invalid reply payload_len=$payloadLen total=$totalLen")
        }
        val payload = ByteArray(payloadLen)
        if (payloadLen > 0) {
            System.arraycopy(data, CTRL_HDR_BYTES, payload, 0, payloadLen)
            val actualCrc = KtosUsb2Codec.crc32(payload, 0, payloadLen)
            if (actualCrc != crc) {
                throw KtosProtocolException(
                    "Reply CRC mismatch expected=0x${crc.toString(16)} got=0x${actualCrc.toString(16)}"
                )
            }
        }
        return CtrlReply(opcode, seq, status, payload)
    }

    fun encodeIqConfig(cfg: KtosIqConfig): ByteArray {
        val flags = (if (cfg.clampRate) IQ_FLAG_CLAMP_RATE else 0) or
            (if (cfg.hfFilter) IQ_FLAG_HF_FILTER else 0)
        val bb = ByteBuffer.allocate(IQ_CONFIG_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(CTRL_VERSION)
        bb.putInt(cfg.mode.code)
        bb.putLong(cfg.centerFreqHz)
        bb.putInt(cfg.sampleRateHz)
        bb.putInt(cfg.codec.code)
        bb.putInt(cfg.port)
        bb.putInt(cfg.attenuationDb)
        bb.putInt(if (cfg.amplifier) 1 else 0)
        bb.putInt(cfg.ifGainDb)
        bb.putInt(flags)
        bb.putInt(0)
        return bb.array()
    }

    fun encodeIqTune(
        centerFreqHz: Long?,
        attenuationDb: Int?,
        amplifier: Boolean?,
        ifGainDb: Int?
    ): ByteArray {
        var flags = 0
        if (centerFreqHz != null) flags = flags or TUNE_FLAG_FREQ
        if (attenuationDb != null || amplifier != null || ifGainDb != null) {
            flags = flags or TUNE_FLAG_GAIN
        }
        val bb = ByteBuffer.allocate(IQ_TUNE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(CTRL_VERSION)
        bb.putInt(flags)
        bb.putLong(centerFreqHz ?: 0L)
        bb.putInt(attenuationDb ?: 0)
        bb.putInt(if (amplifier == true) 1 else 0)
        bb.putInt(ifGainDb ?: 20)
        bb.putInt(0)
        return bb.array()
    }

    fun decodeIqStatus(payload: ByteArray): KtosIqStatus {
        if (payload.size < IQ_STATUS_BYTES) {
            throw KtosProtocolException("Short IQ status payload (${payload.size} B)")
        }
        val bb = ByteBuffer.wrap(payload, 0, IQ_STATUS_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val version = bb.int
        val state = KtosIqState.fromCode(bb.int)
        val mode = KtosIqMode.fromCode(bb.int)
        val codec = KtosIqCodec.fromCode(bb.int)
        val centerFreqHz = bb.long
        val sampleRateHz = bb.int
        val maxRateHz = bb.int
        val wireBudgetBps = bb.int
        val wireBps = bb.int
        val port = bb.int
        val decimation = bb.int
        val attDb = bb.int
        val amp = bb.int != 0
        val ifGainDb = bb.int
        val lastError = bb.int
        val framesSent = bb.long
        val samplesSent = bb.long
        val bytesSent = bb.long
        val droppedFrames = bb.long
        return KtosIqStatus(
            version = version,
            state = state,
            mode = mode,
            codec = codec,
            centerFreqHz = centerFreqHz,
            sampleRateHz = sampleRateHz,
            maxRateHz = maxRateHz,
            wireBudgetBps = wireBudgetBps,
            wireBps = wireBps,
            port = port,
            decimation = decimation,
            attenuationDb = attDb,
            amplifier = amp,
            ifGainDb = ifGainDb,
            lastError = lastError,
            framesSent = framesSent,
            samplesSent = samplesSent,
            bytesSent = bytesSent,
            droppedFrames = droppedFrames
        )
    }

    data class IqFrameHeader(
        val seq: Long,
        val centerFreqHz: Long,
        val sampleRateHz: Int,
        val sampleCount: Int,
        val codec: KtosIqCodec,
        val flags: Int,
        val payloadBytes: Int,
        val droppedTotal: Long
    )

    fun decodeIqFrameHeader(buf: ByteBuffer, totalBytes: Int): IqFrameHeader? {
        if (totalBytes < IQ_FRAME_HDR_BYTES) return null
        buf.order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.getInt(0)
        if (magic != IQ_FRAME_MAGIC) return null
        val seq = buf.getInt(4).toLong() and 0xFFFFFFFFL
        val centerFreqHz = buf.getLong(8)
        val sampleRateHz = buf.getInt(16)
        val sampleCount = buf.getShort(20).toInt() and 0xFFFF
        val codec = KtosIqCodec.fromCode(buf.get(22).toInt() and 0xFF)
        val flags = buf.get(23).toInt() and 0xFF
        val payloadBytes = buf.getInt(24)
        val droppedTotal = buf.getInt(28).toLong() and 0xFFFFFFFFL
        val pad = if ((flags and FRAME_FLAG_PADDED4) != 0) 4 else 0
        if (sampleCount <= 0 || sampleCount > IQ_CHUNK_SAMPLES ||
            payloadBytes <= 0 || totalBytes < IQ_FRAME_HDR_BYTES + payloadBytes + pad
        ) {
            return null
        }
        return IqFrameHeader(
            seq = seq,
            centerFreqHz = centerFreqHz,
            sampleRateHz = sampleRateHz,
            sampleCount = sampleCount,
            codec = codec,
            flags = flags,
            payloadBytes = payloadBytes,
            droppedTotal = droppedTotal
        )
    }

    fun encodeScreenConfig(cfg: KtosScreenConfig): ByteArray {
        val flags = if (cfg.dirtyRect) SCREEN_FLAG_DIRTY_RECT else 0
        val bb = ByteBuffer.allocate(SCREEN_CONFIG_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(CTRL_VERSION)
        bb.putInt(cfg.pixelFormat.code)
        bb.putInt(cfg.codec.code)
        bb.putInt(cfg.maxFps.coerceIn(0, SCREEN_MAX_FPS))
        bb.putInt(flags)
        bb.putInt(0) // reserved
        return bb.array()
    }

    fun decodeScreenStatus(payload: ByteArray): KtosScreenStatus {
        if (payload.size < SCREEN_STATUS_BYTES) {
            throw KtosProtocolException("Short screen status payload (${payload.size} B)")
        }
        val bb = ByteBuffer.wrap(payload, 0, SCREEN_STATUS_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val version = bb.int
        val active = bb.int != 0
        val width = bb.int
        val height = bb.int
        val pixfmt = KtosScreenPixelFormat.fromCode(bb.int)
        val codec = KtosScreenCodec.fromCode(bb.int)
        val maxFps = bb.int
        val flags = bb.int
        val wireBps = bb.int
        val lastEncodeUs = bb.int
        val lastRawBytes = bb.int
        val lastWireBytes = bb.int
        val framesSent = bb.long
        val framesDropped = bb.long
        val bytesSent = bb.long
        val touchEvents = bb.long
        val keyEvents = bb.long
        return KtosScreenStatus(
            version = version,
            active = active,
            width = width,
            height = height,
            pixelFormat = pixfmt,
            codec = codec,
            maxFps = maxFps,
            flags = flags,
            wireBps = wireBps,
            lastEncodeUs = lastEncodeUs,
            lastRawBytes = lastRawBytes,
            lastWireBytes = lastWireBytes,
            framesSent = framesSent,
            framesDropped = framesDropped,
            bytesSent = bytesSent,
            touchEvents = touchEvents,
            keyEvents = keyEvents
        )
    }

    data class ScreenChunkHeader(
        val frameSeq: Long,
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val chunkIdx: Int,
        val chunkCount: Int,
        val pixelFormat: KtosScreenPixelFormat,
        val codec: KtosScreenCodec,
        val flags: Int,
        val frameBytes: Int,
        val payloadBytes: Int
    ) {
        val isKeyframe: Boolean get() = (flags and SCREEN_CHUNK_KEYFRAME) != 0
    }

    fun decodeScreenChunkHeader(buf: ByteBuffer, totalBytes: Int): ScreenChunkHeader? {
        if (totalBytes < SCREEN_CHUNK_HDR_BYTES) return null
        buf.order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.getInt(0)
        if (magic != SCREEN_FRAME_MAGIC) return null
        val frameSeq = buf.getInt(4).toLong() and 0xFFFFFFFFL
        val x = buf.getShort(8).toInt() and 0xFFFF
        val y = buf.getShort(10).toInt() and 0xFFFF
        val width = buf.getShort(12).toInt() and 0xFFFF
        val height = buf.getShort(14).toInt() and 0xFFFF
        val chunkIdx = buf.getShort(16).toInt() and 0xFFFF
        val chunkCount = buf.getShort(18).toInt() and 0xFFFF
        val pixfmtCode = buf.get(20).toInt() and 0xFF
        val codecCode = buf.get(21).toInt() and 0xFF
        val flags = buf.get(22).toInt() and 0xFF
        val frameBytes = buf.getInt(24)
        val payloadBytes = buf.getInt(28)
        val pad = if ((flags and SCREEN_CHUNK_PADDED4) != 0) 4 else 0
        if (width <= 0 || height <= 0 || x + width > SCREEN_WIDTH || y + height > SCREEN_HEIGHT) {
            return null
        }
        if (chunkCount <= 0 || chunkIdx >= chunkCount ||
            pixfmtCode != KtosScreenPixelFormat.RGB565.code ||
            codecCode > KtosScreenCodec.RLE16.code
        ) {
            return null
        }
        if (payloadBytes <= 0 || payloadBytes > SCREEN_CHUNK_MAX_PAYLOAD ||
            frameBytes <= 0 || frameBytes > SCREEN_FB_BYTES + 8192 ||
            totalBytes < SCREEN_CHUNK_HDR_BYTES + payloadBytes + pad
        ) {
            return null
        }
        return ScreenChunkHeader(
            frameSeq = frameSeq,
            x = x,
            y = y,
            width = width,
            height = height,
            chunkIdx = chunkIdx,
            chunkCount = chunkCount,
            pixelFormat = KtosScreenPixelFormat.fromCode(pixfmtCode),
            codec = KtosScreenCodec.fromCode(codecCode),
            flags = flags,
            frameBytes = frameBytes,
            payloadBytes = payloadBytes
        )
    }

    fun encodeTouchEvent(x: Int, y: Int, action: KtosTouchAction): ByteArray {
        val bb = ByteBuffer.allocate(TOUCH_EVENT_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(CTRL_VERSION)
        bb.putShort(x.coerceIn(0, SCREEN_WIDTH - 1).toShort())
        bb.putShort(y.coerceIn(0, SCREEN_HEIGHT - 1).toShort())
        bb.put(action.code.toByte())
        // 7 reserved zero bytes already initialized by allocate()
        return bb.array()
    }

    fun encodeKeyEvent(
        action: KtosKeyAction,
        code: Int,
        delta: Int = 0,
        shift: Boolean = false
    ): ByteArray {
        val bb = ByteBuffer.allocate(KEY_EVENT_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(CTRL_VERSION)
        bb.putShort((code and 0xFFFF).toShort())
        bb.putShort(delta.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
        bb.put(action.code.toByte())
        bb.put((if (shift) KEY_MOD_SHIFT else 0).toByte())
        bb.putShort(0) // reserved0
        bb.putInt(0) // reserved1
        return bb.array()
    }

    fun encodeImageRequest(
        op: Int,
        session: Int = 0,
        offset: Int = 0,
        count: Int = 0,
        payload: ByteArray? = null,
        payloadOffset: Int = 0,
        payloadLen: Int = payload?.size ?: 0
    ): ByteArray {
        val bb = ByteBuffer.allocate(IMAGE_HEADER_BYTES + payloadLen).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(op)
        bb.putInt(session)
        bb.putInt(offset)
        bb.putInt(count)
        if (payload != null && payloadLen > 0) {
            bb.put(payload, payloadOffset, payloadLen)
        }
        return bb.array()
    }

    data class ImageReply(
        val error: Int,
        val session: Int,
        val size: Int,
        val offset: Int,
        val width: Int,
        val height: Int,
        val format: KtosImageFormat,
        val sha256Hex: String,
        val devicePath: String,
        val data: ByteArray
    )

    fun decodeImageReply(payload: ByteArray): ImageReply {
        if (payload.size < IMAGE_INFO_BYTES) {
            throw KtosProtocolException("Short image reply (${payload.size} B)")
        }
        val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val magic = bb.int
        if (magic != IMAGE_MAGIC) {
            throw KtosProtocolException("Bad image reply magic=0x${magic.toString(16)}")
        }
        val error = bb.int
        val session = bb.int
        val size = bb.int
        val offset = bb.int
        val width = bb.int
        val height = bb.int
        val format = KtosImageFormat.fromCode(bb.int)
        val shaBytes = ByteArray(32)
        bb.get(shaBytes)
        val shaHex = shaBytes.joinToString("") { "%02x".format(it) }
        val pathBytes = ByteArray(256)
        bb.get(pathBytes)
        val nulIdx = pathBytes.indexOf(0.toByte()).let { if (it < 0) pathBytes.size else it }
        val devicePath = String(pathBytes, 0, nulIdx, Charsets.UTF_8)
        val dataLen = payload.size - IMAGE_INFO_BYTES
        val data = if (dataLen > 0) payload.copyOfRange(IMAGE_INFO_BYTES, payload.size) else ByteArray(0)
        return ImageReply(
            error = error,
            session = session,
            size = size,
            offset = offset,
            width = width,
            height = height,
            format = format,
            sha256Hex = shaHex,
            devicePath = devicePath,
            data = data
        )
    }

    fun encodeNetPollReq(
        hostFlags: Int,
        maxChunkBytes: Int = NET_DEFAULT_CHUNK_BYTES,
        activeReqId: Int = 0
    ): ByteArray {
        val bb = ByteBuffer.allocate(NET_POLL_REQ_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(CTRL_VERSION)
        bb.putInt(hostFlags)
        bb.putInt(maxChunkBytes.coerceIn(512, NET_MAX_CHUNK_BYTES))
        bb.putInt(activeReqId)
        return bb.array()
    }

    data class NetPollReply(
        val version: Int,
        val action: Int,
        val reqId: Int,
        val flags: Int,
        val rxWindow: Int,
        val txAvail: Int,
        val request: KtosNetRequest? = null
    ) {
        val txEof: Boolean get() = (flags and NET_POLL_TX_EOF) != 0
    }

    fun decodeNetPollReply(payload: ByteArray): NetPollReply {
        if (payload.size < NET_POLL_REP_BYTES) {
            throw KtosProtocolException("Short OP_NET_POLL reply (${payload.size} B)")
        }
        val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val version = bb.int
        val action = bb.int
        val reqId = bb.int
        val flags = bb.int
        val rxWindow = bb.int
        val txAvail = bb.int
        bb.int // reserved0
        bb.int // reserved1
        if (version != CTRL_VERSION) {
            throw KtosProtocolException("Bad OP_NET_POLL version=$version")
        }
        var request: KtosNetRequest? = null
        if (action == NET_ACT_START) {
            if (payload.size < NET_POLL_REP_BYTES + NET_REQ_META_BYTES) {
                throw KtosProtocolException("Short OP_NET_POLL ACT_START payload (${payload.size} B)")
            }
            val methodCode = bb.int
            val reqFlags = bb.int
            val timeoutMs = bb.int
            val urlLen = bb.int
            val headersLen = bb.int
            val inlineBodyLen = bb.int
            val bodyTotal = bb.long
            if (urlLen <= 0 || urlLen > NET_MAX_URL_BYTES ||
                headersLen < 0 || headersLen > NET_MAX_HEADERS_BYTES ||
                inlineBodyLen < 0 || inlineBodyLen > NET_MAX_INLINE_BODY
            ) {
                throw KtosProtocolException(
                    "Invalid OP_NET_POLL req_meta lens url=$urlLen hdr=$headersLen body=$inlineBodyLen"
                )
            }
            val need = NET_POLL_REP_BYTES + NET_REQ_META_BYTES + urlLen + headersLen + inlineBodyLen
            if (payload.size != need) {
                throw KtosProtocolException("OP_NET_POLL ACT_START length mismatch got=${payload.size} want=$need")
            }
            var off = NET_POLL_REP_BYTES + NET_REQ_META_BYTES
            val url = String(payload, off, urlLen, Charsets.UTF_8)
            off += urlLen
            val rawHeaders = if (headersLen > 0) String(payload, off, headersLen, Charsets.UTF_8) else ""
            off += headersLen
            val inlineBody = if (inlineBodyLen > 0) payload.copyOfRange(off, off + inlineBodyLen) else ByteArray(0)
            request = KtosNetRequest(
                reqId = reqId,
                method = KtosHttpMethod.fromCode(methodCode),
                url = url,
                headers = parseRawHeaders(rawHeaders),
                rawHeaders = rawHeaders,
                inlineBody = inlineBody,
                bodyTotal = bodyTotal,
                flags = reqFlags,
                timeoutMs = timeoutMs
            )
        }
        return NetPollReply(
            version = version,
            action = action,
            reqId = reqId,
            flags = flags,
            rxWindow = rxWindow,
            txAvail = txAvail,
            request = request
        )
    }

    fun encodeNetReqBodyReq(reqId: Int, offset: Long, maxBytes: Int): ByteArray {
        val bb = ByteBuffer.allocate(NET_REQ_BODY_REQ_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(CTRL_VERSION)
        bb.putInt(reqId)
        bb.putLong(offset)
        bb.putInt(maxBytes.coerceIn(1, NET_MAX_CHUNK_BYTES))
        bb.putInt(0)
        return bb.array()
    }

    data class NetReqBodyReply(
        val version: Int,
        val reqId: Int,
        val offset: Long,
        val flags: Int,
        val data: ByteArray
    ) {
        val eof: Boolean get() = (flags and NET_BODY_EOF) != 0
        val canceled: Boolean get() = (flags and NET_BODY_CANCELED) != 0
    }

    fun decodeNetReqBodyReply(payload: ByteArray): NetReqBodyReply {
        if (payload.size < NET_REQ_BODY_REP_BYTES) {
            throw KtosProtocolException("Short OP_NET_REQ_BODY reply (${payload.size} B)")
        }
        val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val version = bb.int
        val reqId = bb.int
        val offset = bb.long
        val dataLen = bb.int
        val flags = bb.int
        if (version != CTRL_VERSION || dataLen < 0 || payload.size != NET_REQ_BODY_REP_BYTES + dataLen) {
            throw KtosProtocolException("Bad OP_NET_REQ_BODY reply ver=$version dataLen=$dataLen total=${payload.size}")
        }
        val data = if (dataLen > 0) {
            payload.copyOfRange(NET_REQ_BODY_REP_BYTES, NET_REQ_BODY_REP_BYTES + dataLen)
        } else {
            ByteArray(0)
        }
        return NetReqBodyReply(version, reqId, offset, flags, data)
    }

    fun encodeNetRespHeadReq(
        reqId: Int,
        httpStatus: Int,
        flags: Int,
        contentLength: Long,
        headersUtf8: ByteArray
    ): ByteArray {
        val hlen = headersUtf8.size.coerceAtMost(NET_MAX_HEADERS_BYTES)
        val bb = ByteBuffer.allocate(NET_RESP_HEAD_REQ_BYTES + hlen).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(CTRL_VERSION)
        bb.putInt(reqId)
        bb.putInt(httpStatus)
        bb.putInt(flags)
        bb.putLong(contentLength)
        bb.putInt(hlen)
        bb.putInt(0)
        if (hlen > 0) {
            bb.put(headersUtf8, 0, hlen)
        }
        return bb.array()
    }

    fun encodeNetRespDataReq(
        reqId: Int,
        offset: Long,
        data: ByteArray,
        dataOffset: Int = 0,
        dataLen: Int = data.size,
        flags: Int = 0
    ): ByteArray {
        require(dataLen in 0..NET_MAX_CHUNK_BYTES) { "OP_NET_RESP_DATA chunk too large: $dataLen" }
        val bb = ByteBuffer.allocate(NET_RESP_DATA_REQ_BYTES + dataLen).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(CTRL_VERSION)
        bb.putInt(reqId)
        bb.putLong(offset)
        bb.putInt(dataLen)
        bb.putInt(flags)
        if (dataLen > 0) {
            bb.put(data, dataOffset, dataLen)
        }
        return bb.array()
    }

    data class NetFlowReply(
        val version: Int,
        val reqId: Int,
        val rxWindow: Int,
        val flags: Int,
        val rxReceived: Long
    ) {
        val canceled: Boolean get() = (flags and NET_FLOW_CANCELED) != 0
    }

    fun decodeNetFlowReply(payload: ByteArray): NetFlowReply {
        if (payload.size < NET_FLOW_REP_BYTES) {
            throw KtosProtocolException("Short net flow reply (${payload.size} B)")
        }
        val bb = ByteBuffer.wrap(payload, 0, NET_FLOW_REP_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val version = bb.int
        val reqId = bb.int
        val rxWindow = bb.int
        val flags = bb.int
        val rxReceived = bb.long
        if (version != CTRL_VERSION) {
            throw KtosProtocolException("Bad net flow reply version=$version")
        }
        return NetFlowReply(version, reqId, rxWindow, flags, rxReceived)
    }

    fun encodeNetFinishReq(
        reqId: Int,
        error: Int,
        totalRx: Long,
        totalTx: Long,
        detail: String = ""
    ): ByteArray {
        val rawDetail = detail.toByteArray(Charsets.UTF_8)
        val dlen = rawDetail.size.coerceAtMost(NET_MAX_DETAIL_BYTES)
        val bb = ByteBuffer.allocate(NET_FINISH_REQ_BYTES + dlen).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(CTRL_VERSION)
        bb.putInt(reqId)
        bb.putInt(error)
        bb.putInt(dlen)
        bb.putLong(totalRx)
        bb.putLong(totalTx)
        if (dlen > 0) {
            bb.put(rawDetail, 0, dlen)
        }
        return bb.array()
    }

    fun decodeNetStatus(payload: ByteArray): KtosNetBridgeStatus {
        if (payload.size < NET_STATUS_BYTES) {
            throw KtosProtocolException("Short OP_NET_STATUS payload (${payload.size} B)")
        }
        val bb = ByteBuffer.wrap(payload, 0, NET_STATUS_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val version = bb.int
        val hostOnline = bb.int != 0
        val hostFlags = bb.int
        val activeReqId = bb.int
        val state = bb.int
        val lastError = bb.int
        val requestsTotal = bb.long
        val requestsOk = bb.long
        val requestsFailed = bb.long
        val txBytesTotal = bb.long
        val rxBytesTotal = bb.long
        return KtosNetBridgeStatus(
            version = version,
            hostOnline = hostOnline,
            hostFlags = hostFlags,
            activeReqId = activeReqId,
            state = state,
            lastError = lastError,
            requestsTotal = requestsTotal,
            requestsOk = requestsOk,
            requestsFailed = requestsFailed,
            txBytesTotal = txBytesTotal,
            rxBytesTotal = rxBytesTotal
        )
    }

    fun parseRawHeaders(raw: String): List<Pair<String, String>> {
        if (raw.isEmpty()) return emptyList()
        val out = ArrayList<Pair<String, String>>()
        for (line in raw.split("\n")) {
            val trimmed = line.trimEnd('\r')
            if (trimmed.isEmpty()) continue
            val colon = trimmed.indexOf(':')
            if (colon <= 0) continue
            val name = trimmed.substring(0, colon).trim()
            val value = trimmed.substring(colon + 1).trim()
            if (name.isNotEmpty()) {
                out.add(name to value)
            }
        }
        return out
    }

    fun toHexUtf8(text: String): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append("%02x".format(b))
        }
        return sb.toString()
    }

    fun encodeModeReq(mode: KtosUsb2Mode, keepBgSubs: Boolean = false): ByteArray {
        val bb = ByteBuffer.allocate(MODE_REQ_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(CTRL_VERSION)
        bb.putInt(mode.code)
        bb.putInt(if (keepBgSubs) MODE_REQ_KEEP_BG_SUBS else 0)
        bb.putInt(0) // reserved
        return bb.array()
    }

    fun decodeModeStatus(payload: ByteArray): KtosUsb2ModeStatus {
        if (payload.size < MODE_STATUS_BYTES) {
            throw KtosProtocolException("Short mode status payload (${payload.size} B)")
        }
        val bb = ByteBuffer.wrap(payload, 0, MODE_STATUS_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val version = bb.int
        val mode = KtosUsb2Mode.fromCode(bb.int)
        val flags = bb.int
        val activeMask = bb.int
        val allowedMask = bb.int
        val conflictRejects = bb.int
        val modeEpoch = bb.int.toLong() and 0xFFFFFFFFL
        val lastError = bb.int
        return KtosUsb2ModeStatus(
            version = version,
            mode = mode,
            flags = flags,
            activeMask = activeMask,
            allowedMask = allowedMask,
            conflictRejects = conflictRejects,
            modeEpoch = modeEpoch,
            lastError = lastError
        )
    }

    fun encodeSubReq(
        action: KtosUsb2SubAction,
        stream: KtosUsb2Stream = KtosUsb2Stream.SCREEN,
        rateHz: Int = 0,
        freqHz: Long = 0L,
        param0: Int = 0,
        param1: Int = 0,
        param2: Int = 0,
        param3: Int = 0,
        flags: Int = 0
    ): ByteArray {
        val bb = ByteBuffer.allocate(SUB_REQ_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(CTRL_VERSION) // 0
        bb.putInt(action.code)  // 4
        bb.putInt(stream.id)    // 8
        bb.putInt(rateHz)       // 12
        bb.putLong(freqHz)      // 16
        bb.putInt(param0)       // 24
        bb.putInt(param1)       // 28
        bb.putInt(param2)       // 32
        bb.putInt(param3)       // 36
        bb.putInt(flags)        // 40
        bb.putInt(0)            // 44 reserved0
        bb.putLong(0L)          // 48 reserved1
        bb.putLong(0L)          // 56 reserved2
        return bb.array()
    }

    fun encodeSubReq(action: KtosUsb2SubAction, cfg: KtosUsb2SubConfig): ByteArray = encodeSubReq(
        action = action,
        stream = cfg.stream,
        rateHz = cfg.rateHz,
        freqHz = cfg.freqHz,
        param0 = cfg.param0,
        param1 = cfg.param1,
        param2 = cfg.param2,
        param3 = cfg.param3,
        flags = cfg.flags
    )

    fun decodeSubStatus(payload: ByteArray): KtosUsb2SubStatus {
        if (payload.size < SUB_STATUS_BYTES) {
            throw KtosProtocolException("Short sub status payload (${payload.size} B)")
        }
        val bb = ByteBuffer.wrap(payload, 0, SUB_STATUS_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val version = bb.int
        val mode = KtosUsb2Mode.fromCode(bb.int)
        val modeFlags = bb.int
        val activeMask = bb.int
        val allowedMask = bb.int
        val bwLevel = KtosUsb2BwLevel.fromCode(bb.int)
        val bwFlags = bb.int
        val wireBudgetBps = bb.int
        val totalWireBps = bb.int
        val estimatedBps = bb.int
        val conflictRejects = bb.int
        val lastError = bb.int
        val telemFramesSent = bb.long
        val telemDropped = bb.long
        return KtosUsb2SubStatus(
            version = version,
            mode = mode,
            modeFlags = modeFlags,
            activeMask = activeMask,
            allowedMask = allowedMask,
            bwLevel = bwLevel,
            bwFlags = bwFlags,
            wireBudgetBps = wireBudgetBps,
            totalWireBps = totalWireBps,
            estimatedBps = estimatedBps,
            conflictRejects = conflictRejects,
            lastError = lastError,
            telemFramesSent = telemFramesSent,
            telemDropped = telemDropped
        )
    }

    fun encodeSubPollReq(stream: KtosUsb2Stream, flags: Int = 0): ByteArray {
        val bb = ByteBuffer.allocate(SUB_POLL_REQ_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(CTRL_VERSION)
        bb.putInt(stream.id)
        bb.putInt(flags)
        bb.putInt(0) // reserved
        return bb.array()
    }

    fun decodeSubPollReply(payload: ByteArray): KtosUsb2SubPollResult {
        if (payload.size < SUB_POLL_REP_BYTES) {
            throw KtosProtocolException("Short OP_SUB_POLL reply (${payload.size} B)")
        }
        val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val version = bb.int
        val streamId = bb.int
        val valid = bb.int != 0
        val payloadBytes = bb.int
        val timestampUs = bb.long
        val stream = KtosUsb2Stream.fromId(streamId)
            ?: throw KtosProtocolException("Unknown stream_id=$streamId in OP_SUB_POLL reply")
        if (payloadBytes < 0 || payload.size < SUB_POLL_REP_BYTES + payloadBytes) {
            throw KtosProtocolException(
                "Invalid OP_SUB_POLL payload_bytes=$payloadBytes total=${payload.size}"
            )
        }
        val raw = if (valid && payloadBytes > 0) {
            payload.copyOfRange(SUB_POLL_REP_BYTES, SUB_POLL_REP_BYTES + payloadBytes)
        } else {
            ByteArray(0)
        }
        return if (!valid || raw.isEmpty()) {
            KtosUsb2SubPollResult(version, stream, valid, timestampUs, payloadBytes, raw)
        } else {
            KtosUsb2SubPollResult(
                version = version,
                stream = stream,
                valid = true,
                timestampUs = timestampUs,
                payloadBytes = payloadBytes,
                rawPayload = raw,
                baro = if (stream == KtosUsb2Stream.BARO) decodeBaroSample(raw) else null,
                attitude = if (stream == KtosUsb2Stream.ATTITUDE) decodeAttitudeSample(raw) else null,
                gps = if (stream == KtosUsb2Stream.GPS) decodeGpsSample(raw) else null,
                power = if (stream == KtosUsb2Stream.POWER) decodePowerSample(raw) else null,
                spectrum = if (stream == KtosUsb2Stream.SPECTRUM) decodeSpectrumSample(raw) else null,
                receiver = if (stream == KtosUsb2Stream.RECEIVER) decodeReceiverSample(raw) else null,
                event = if (stream == KtosUsb2Stream.EVENTS) decodeUsb2Event(raw) else null
            )
        }
    }

    fun decodeBwStatus(payload: ByteArray): KtosUsb2BwStatus {
        if (payload.size < BW_STATUS_BYTES) {
            throw KtosProtocolException("Short OP_BW_STATUS payload (${payload.size} B)")
        }
        val bb = ByteBuffer.wrap(payload, 0, BW_STATUS_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val version = bb.int
        val level = KtosUsb2BwLevel.fromCode(bb.int)
        val warnFlags = bb.int
        val utilPct = bb.int
        val wireBudgetBps = bb.int
        val totalWireBps = bb.int
        val estimatedBps = bb.int
        val iqWireBps = bb.int
        val screenWireBps = bb.int
        val telemWireBps = bb.int
        val warnSeq = bb.int.toLong() and 0xFFFFFFFFL
        val activeMask = bb.int
        val iqDropped = bb.long
        val screenDropped = bb.long
        val telemDropped = bb.long
        val backpressureEvents = bb.long
        val warnEventsEmitted = bb.long
        return KtosUsb2BwStatus(
            version = version,
            level = level,
            warnFlags = warnFlags,
            utilPct = utilPct,
            wireBudgetBps = wireBudgetBps,
            totalWireBps = totalWireBps,
            estimatedBps = estimatedBps,
            iqWireBps = iqWireBps,
            screenWireBps = screenWireBps,
            telemWireBps = telemWireBps,
            warnSeq = warnSeq,
            activeMask = activeMask,
            iqDropped = iqDropped,
            screenDropped = screenDropped,
            telemDropped = telemDropped,
            backpressureEvents = backpressureEvents,
            warnEventsEmitted = warnEventsEmitted
        )
    }

    data class TelemFrameHeader(
        val seq: Long,
        val timestampUs: Long,
        val stream: KtosUsb2Stream,
        val format: Int,
        val flags: Int,
        val payloadBytes: Int,
        val droppedTotal: Long,
        val detail: Int
    )

    fun decodeTelemFrameHeader(buf: ByteBuffer, totalBytes: Int): TelemFrameHeader? {
        if (totalBytes < TELEM_FRAME_HDR_BYTES) return null
        buf.order(ByteOrder.LITTLE_ENDIAN)
        if (buf.getInt(0) != TELEM_FRAME_MAGIC) return null
        val seq = buf.getInt(4).toLong() and 0xFFFFFFFFL
        val timestampUs = buf.getLong(8)
        val streamId = buf.getShort(16).toInt() and 0xFFFF
        val stream = KtosUsb2Stream.fromId(streamId) ?: return null
        val format = buf.get(18).toInt() and 0xFF
        val flags = buf.get(19).toInt() and 0xFF
        val payloadBytes = buf.getInt(20)
        val droppedTotal = buf.getInt(24).toLong() and 0xFFFFFFFFL
        val detail = buf.getInt(28)
        val pad = if ((flags and TELEM_FLAG_PADDED4) != 0) 4 else 0
        if (payloadBytes < 0 || payloadBytes > TELEM_MAX_PAYLOAD ||
            totalBytes < TELEM_FRAME_HDR_BYTES + payloadBytes + pad
        ) {
            return null
        }
        return TelemFrameHeader(
            seq = seq,
            timestampUs = timestampUs,
            stream = stream,
            format = format,
            flags = flags,
            payloadBytes = payloadBytes,
            droppedTotal = droppedTotal,
            detail = detail
        )
    }

    data class DemodFrameHeader(
        val seq: Long,
        val centerFreqHz: Long,
        val sampleRateHz: Int,
        val frameCount: Int,
        val demodMode: Int,
        val channels: Int,
        val flags: Int,
        val stereoBlendPct: Int,
        val fieldDbmX10: Int,
        val payloadBytes: Int
    )

    fun decodeDemodFrameHeader(buf: ByteBuffer, totalBytes: Int): DemodFrameHeader? {
        if (totalBytes < DEMOD_FRAME_HDR_BYTES) return null
        buf.order(ByteOrder.LITTLE_ENDIAN)
        if (buf.getInt(0) != DEMOD_FRAME_MAGIC) return null
        val seq = buf.getInt(4).toLong() and 0xFFFFFFFFL
        val centerFreqHz = buf.getLong(8)
        val sampleRateHz = buf.getInt(16)
        val frameCount = buf.getShort(20).toInt() and 0xFFFF
        val demodMode = buf.get(22).toInt() and 0xFF
        val channels = buf.get(23).toInt() and 0xFF
        val flags = buf.get(24).toInt() and 0xFF
        val stereoBlendPct = buf.get(25).toInt() and 0xFF
        val fieldDbmX10 = buf.getShort(26).toInt()
        val payloadBytes = buf.getInt(28)
        val pad = if ((flags and FRAME_FLAG_PADDED4) != 0) 4 else 0
        if (frameCount <= 0 || (channels != 1 && channels != 2) ||
            payloadBytes != frameCount * channels * 2 ||
            totalBytes < DEMOD_FRAME_HDR_BYTES + payloadBytes + pad
        ) {
            return null
        }
        return DemodFrameHeader(
            seq = seq,
            centerFreqHz = centerFreqHz,
            sampleRateHz = sampleRateHz,
            frameCount = frameCount,
            demodMode = demodMode,
            channels = channels,
            flags = flags,
            stereoBlendPct = stereoBlendPct,
            fieldDbmX10 = fieldDbmX10,
            payloadBytes = payloadBytes
        )
    }

    fun decodeBaroSample(payload: ByteArray, offset: Int = 0, len: Int = payload.size - offset): KtosBaroSample? {
        if (offset < 0 || len < BARO_SAMPLE_BYTES || offset + len > payload.size) return null
        val bb = ByteBuffer.wrap(payload, offset, BARO_SAMPLE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        return KtosBaroSample(
            validMask = bb.int,
            pressurePa = bb.int,
            altitudeCm = bb.int,
            envTempMc = bb.int,
            cpuTempMc = bb.int,
            rficTempMc = bb.int,
            rfBoardMc = bb.int,
            ageMs = bb.int.toLong() and 0xFFFFFFFFL,
            sampledUs = bb.long
        )
    }

    fun decodeAttitudeSample(payload: ByteArray, offset: Int = 0, len: Int = payload.size - offset): KtosAttitudeSample? {
        if (offset < 0 || len < ATTITUDE_SAMPLE_BYTES || offset + len > payload.size) return null
        val bb = ByteBuffer.wrap(payload, offset, ATTITUDE_SAMPLE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val flags = bb.int
        val imuAgeMs = bb.int.toLong() and 0xFFFFFFFFL
        val magAgeMs = bb.int.toLong() and 0xFFFFFFFFL
        val pitchMdeg = bb.int
        val rollMdeg = bb.int
        val yawMdeg = bb.int
        val headingMdeg = bb.int
        val accel = IntArray(3) { bb.int }
        val gyro = IntArray(3) { bb.int }
        val mag = IntArray(3) { bb.int }
        return KtosAttitudeSample(
            flags = flags,
            imuAgeMs = imuAgeMs,
            magAgeMs = magAgeMs,
            pitchMdeg = pitchMdeg,
            rollMdeg = rollMdeg,
            yawMdeg = yawMdeg,
            headingMdeg = headingMdeg,
            accelMg = accel,
            gyroMdps = gyro,
            magNut = mag
        )
    }

    fun decodeGpsSample(payload: ByteArray, offset: Int = 0, len: Int = payload.size - offset): KtosGpsSample? {
        if (offset < 0 || len < GPS_SAMPLE_BYTES || offset + len > payload.size) return null
        val bb = ByteBuffer.wrap(payload, offset, GPS_SAMPLE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val supported = bb.get().toInt() != 0
        val enabled = bb.get().toInt() != 0
        val active = bb.get().toInt() != 0
        val pausedReason = bb.get().toInt() and 0xFF
        val fixMode = bb.get().toInt() and 0xFF
        val satellites = bb.get().toInt() and 0xFF
        val flags = bb.get().toInt() and 0xFF
        val rawStatus = bb.get().toInt() and 0xFF
        val latE7 = bb.int
        val lonE7 = bb.int
        val altCm = bb.int
        val speedCms = bb.int.toLong() and 0xFFFFFFFFL
        val utcSeconds = bb.int.toLong() and 0xFFFFFFFFL
        val updates = bb.int.toLong() and 0xFFFFFFFFL
        val year = bb.short.toInt() and 0xFFFF
        val month = bb.get().toInt() and 0xFF
        val day = bb.get().toInt() and 0xFF
        val hour = bb.get().toInt() and 0xFF
        val minute = bb.get().toInt() and 0xFF
        val second = bb.get().toInt() and 0xFF
        return KtosGpsSample(
            supported = supported,
            enabled = enabled,
            active = active,
            pausedReason = pausedReason,
            fixMode = fixMode,
            satellites = satellites,
            flags = flags,
            rawStatus = rawStatus,
            latE7 = latE7,
            lonE7 = lonE7,
            altCm = altCm,
            speedCms = speedCms,
            utcSeconds = utcSeconds,
            updates = updates,
            year = year,
            month = month,
            day = day,
            hour = hour,
            minute = minute,
            second = second
        )
    }

    fun decodePowerSample(payload: ByteArray, offset: Int = 0, len: Int = payload.size - offset): KtosPowerSample? {
        if (offset < 0 || len < POWER_SAMPLE_BYTES || offset + len > payload.size) return null
        val bb = ByteBuffer.wrap(payload, offset, POWER_SAMPLE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val batteryValid = bb.get().toInt() != 0
        val batteryPct = bb.get().toInt() and 0xFF
        val externalPower = bb.get().toInt() != 0
        val powerLevel = bb.get().toInt() and 0xFF
        val batteryMv = bb.short.toInt() and 0xFFFF
        val dcMv = bb.short.toInt() and 0xFFFF
        val usbMv = bb.short.toInt() and 0xFFFF
        val cpuUtilPctX10 = bb.short.toInt() and 0xFFFF
        val cpuFreqKhz = bb.int.toLong() and 0xFFFFFFFFL
        val onlineCores = bb.int
        val statusFlags = bb.int
        return KtosPowerSample(
            batteryValid = batteryValid,
            batteryPct = batteryPct,
            externalPower = externalPower,
            powerLevel = powerLevel,
            batteryMv = batteryMv,
            dcMv = dcMv,
            usbMv = usbMv,
            cpuUtilPctX10 = cpuUtilPctX10,
            cpuFreqKhz = cpuFreqKhz,
            onlineCores = onlineCores,
            statusFlags = statusFlags
        )
    }

    fun decodeSpectrumSample(payload: ByteArray, offset: Int = 0, len: Int = payload.size - offset): KtosSpectrumSample? {
        if (offset < 0 || len < SPECTRUM_SAMPLE_HDR_BYTES || offset + len > payload.size) return null
        val bb = ByteBuffer.wrap(payload, offset, len).order(ByteOrder.LITTLE_ENDIAN)
        val startFreqHz = bb.long
        val stopFreqHz = bb.long
        val centerFreqHz = bb.long
        val spanHz = bb.int.toLong() and 0xFFFFFFFFL
        val rbwHz = bb.int.toLong() and 0xFFFFFFFFL
        val sweepSeq = bb.int.toLong() and 0xFFFFFFFFL
        val binCount = bb.short.toInt() and 0xFFFF
        val rxPort = bb.get().toInt() and 0xFF
        val flags = bb.get().toInt() and 0xFF
        val peakDbmX100 = bb.short.toInt()
        val noiseDbmX100 = bb.short.toInt()
        val peakBin = bb.int
        if (binCount > SPECTRUM_MAX_BINS || len < SPECTRUM_SAMPLE_HDR_BYTES + binCount * 2) return null
        val bins = ShortArray(binCount) { bb.short }
        return KtosSpectrumSample(
            startFreqHz = startFreqHz,
            stopFreqHz = stopFreqHz,
            centerFreqHz = centerFreqHz,
            spanHz = spanHz,
            rbwHz = rbwHz,
            sweepSeq = sweepSeq,
            binCount = binCount,
            rxPort = rxPort,
            flags = flags,
            peakDbmX100 = peakDbmX100,
            noiseDbmX100 = noiseDbmX100,
            peakBin = peakBin,
            levelsDbmX100 = bins
        )
    }

    fun decodeReceiverSample(payload: ByteArray, offset: Int = 0, len: Int = payload.size - offset): KtosReceiverSample? {
        if (offset < 0 || len < RECEIVER_SAMPLE_BYTES || offset + len > payload.size) return null
        val bb = ByteBuffer.wrap(payload, offset, RECEIVER_SAMPLE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val centerFreqHz = bb.long
        val demodFreqHz = bb.long
        val spanHz = bb.int.toLong() and 0xFFFFFFFFL
        val demodBwHz = bb.int.toLong() and 0xFFFFFFFFL
        val sampleRateHz = bb.int.toLong() and 0xFFFFFFFFL
        val demodMode = bb.get().toInt() and 0xFF
        val rxPort = bb.get().toInt() and 0xFF
        val attDb = bb.get().toInt() and 0xFF
        val ampOn = bb.get().toInt() != 0
        val ifGainDb = bb.get().toInt() and 0xFF
        val squelchOpen = bb.get().toInt() != 0
        val fieldValid = bb.get().toInt() != 0
        val flags = bb.get().toInt() and 0xFF
        val fieldDbmX100 = bb.short.toInt()
        val rssiDbmX100 = bb.short.toInt()
        val frameCount = bb.int.toLong() and 0xFFFFFFFFL
        return KtosReceiverSample(
            centerFreqHz = centerFreqHz,
            demodFreqHz = demodFreqHz,
            spanHz = spanHz,
            demodBwHz = demodBwHz,
            sampleRateHz = sampleRateHz,
            demodMode = demodMode,
            rxPort = rxPort,
            attDb = attDb,
            ampOn = ampOn,
            ifGainDb = ifGainDb,
            squelchOpen = squelchOpen,
            fieldValid = fieldValid,
            flags = flags,
            fieldDbmX100 = fieldDbmX100,
            rssiDbmX100 = rssiDbmX100,
            frameCount = frameCount
        )
    }

    fun decodeUsb2Event(payload: ByteArray, offset: Int = 0, len: Int = payload.size - offset): KtosUsb2Event? {
        if (offset < 0 || len < EVENT_PAYLOAD_BYTES || offset + len > payload.size) return null
        val bb = ByteBuffer.wrap(payload, offset, EVENT_PAYLOAD_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        return KtosUsb2Event(
            eventType = KtosUsb2EventType.fromCode(bb.int),
            mode = KtosUsb2Mode.fromCode(bb.int),
            bwLevel = KtosUsb2BwLevel.fromCode(bb.int),
            warnFlags = bb.int,
            totalWireBps = bb.int,
            wireBudgetBps = bb.int,
            estimatedBps = bb.int,
            detailCode = bb.int,
            droppedTotal = bb.long,
            eventSeq = bb.long
        )
    }

    fun errnoName(code: Int): String = when (code) {
        0 -> "OK"
        ERR_EPERM -> "EPERM"
        ERR_ENOENT -> "ENOENT"
        ERR_EIO -> "EIO"
        ERR_EAGAIN -> "EAGAIN"
        ERR_ENOMEM -> "ENOMEM"
        ERR_EACCES -> "EACCES"
        ERR_EBUSY -> "EBUSY"
        ERR_EINVAL -> "EINVAL"
        ERR_EFBIG -> "EFBIG"
        ERR_ENOSPC -> "ENOSPC"
        ERR_ERANGE -> "ERANGE"
        ERR_EPROTO -> "EPROTO"
        ERR_EBADMSG -> "EBADMSG"
        ERR_EOVERFLOW -> "EOVERFLOW"
        ERR_ENOTSUP -> "ENOTSUP"
        ERR_ENETDOWN -> "ENETDOWN"
        ERR_ENETUNREACH -> "ENETUNREACH"
        ERR_ECONNRESET -> "ECONNRESET"
        ERR_ENOBUFS -> "ENOBUFS"
        ERR_ETIMEDOUT -> "ETIMEDOUT"
        ERR_ECONNREFUSED -> "ECONNREFUSED"
        ERR_EHOSTUNREACH -> "EHOSTUNREACH"
        ERR_EREMOTEIO -> "EREMOTEIO"
        ERR_ECANCELED -> "ECANCELED"
        ERR_EKEYREJECTED -> "EKEYREJECTED"
        else -> "ERR($code)"
    }
}
