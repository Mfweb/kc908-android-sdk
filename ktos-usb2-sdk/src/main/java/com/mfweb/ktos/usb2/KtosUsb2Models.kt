/*
 * Copyright (c) 2026 Mfweb <h@i2s.io>
 * SPDX-License-Identifier: MIT
 *
 * @file KtosUsb2Models.kt
 * @module host/android/sdk/ktos-usb2-sdk
 * @brief Public data models, enums, keycodes, and exception types for KTOS USB 2.0 SDK
 * @author Mfweb <h@i2s.io>
 * @date 2026-12-03
 */
package com.mfweb.ktos.usb2

import org.json.JSONObject
import java.nio.ByteBuffer

enum class KtosMode(val code: Int, val label: String) {
    RECEIVER(0, "Receiver"),
    SPECTRUM(1, "Spectrum Analyzer"),
    SOURCE(2, "Signal Source"),
    CORRELATOR(3, "Correlator"),
    COMPASS(4, "Compass"),
    SYSTEM(5, "System"),
    VSA(6, "VSA Modulation Analyzer");

    companion object {
        fun fromCode(code: Int): KtosMode = values().firstOrNull { it.code == code } ?: RECEIVER
    }
}

enum class KtosIqMode(val code: Int, val wireName: String) {
    TAP(0, "tap"),
    WIDEBAND(1, "wideband"),
    TEST(2, "test");

    companion object {
        fun fromCode(code: Int): KtosIqMode = values().firstOrNull { it.code == code } ?: TAP
    }
}

enum class KtosIqCodec(val code: Int, val wireName: String) {
    CS16(0, "cs16"),
    BLOCK_BP(1, "block_bp"),
    PACK12(2, "pack12");

    companion object {
        fun fromCode(code: Int): KtosIqCodec = values().firstOrNull { it.code == code } ?: BLOCK_BP
    }
}

enum class KtosIqState(val code: Int, val wireName: String) {
    IDLE(0, "idle"),
    LOCKING(1, "locking"),
    STREAMING(2, "streaming"),
    WAITING_RX(3, "waiting_rx"),
    FAULT(4, "fault");

    companion object {
        fun fromCode(code: Int): KtosIqState = values().firstOrNull { it.code == code } ?: IDLE
    }
}

enum class KtosImageFormat(val code: Int, val extension: String) {
    PNG(1, "png"),
    JPEG(2, "jpeg"),
    BMP(3, "bmp"),
    KCAPP(4, "kcapp");

    companion object {
        fun fromCode(code: Int): KtosImageFormat = values().firstOrNull { it.code == code } ?: PNG
    }
}

enum class KtosScreenPixelFormat(val code: Int, val wireName: String) {
    RGB565(1, "rgb565");

    companion object {
        fun fromCode(code: Int): KtosScreenPixelFormat =
            values().firstOrNull { it.code == code } ?: RGB565
    }
}

enum class KtosScreenCodec(val code: Int, val wireName: String) {
    RAW(0, "raw"),
    RLE16(1, "rle16");

    companion object {
        fun fromCode(code: Int): KtosScreenCodec =
            values().firstOrNull { it.code == code } ?: RLE16
    }
}

enum class KtosTouchAction(val code: Int) {
    CLICK(0),
    DOWN(1),
    MOVE(2),
    UP(3);

    companion object {
        fun fromCode(code: Int): KtosTouchAction =
            values().firstOrNull { it.code == code } ?: CLICK
    }
}

enum class KtosKeyAction(val code: Int) {
    TAP(0),
    LONG(1),
    REPEAT(2),
    KNOB(3),
    PTT(4),
    RAW(5);

    companion object {
        fun fromCode(code: Int): KtosKeyAction =
            values().firstOrNull { it.code == code } ?: TAP
    }
}

/**
 * Complete KC908 front-panel physical keycodes and rotary encoder IDs for KTOS firmware.
 */
object KtosKeyCodes {
    // Softkeys (bottom row F1..F5)
    const val F1 = 0x8001
    const val F2 = 0x8002
    const val F3 = 0x8003
    const val F4 = 0x8004
    const val F5 = 0x8005

    // Function / navigation / control keys
    const val FREQ = 0x8006        // FREQ / CENT (SHIFT: demod BW)
    const val AF = 0x8007          // AF / SPAN (SHIFT: level tone)
    const val HOME = 0x8008        // HOME / MODE (SHIFT: switch RX port)
    const val SYS = 0x8009         // SYS / ESC (System settings; cancels overlays)
    const val ESC = SYS
    const val RUN = 0x800A         // RUN / HOLD (SHIFT: single sweep)
    const val MINUS = 0x800B       // - / LEFT (SHIFT: graph ratio)
    const val PLUS = 0x800C        // + / RIGHT
    const val DEMOD = 0x8011       // DEMOD / TRIG / '-' sign (SHIFT: demod list)
    const val AMPL = 0x8012        // AMPL / LEVEL (SHIFT: PRE AMP)
    const val UPPER_PRESS = 0x8016 // Upper encoder push (confirm)
    const val LOWER_PRESS = 0x8017 // Lower encoder push (VOL/SQL/TONE/PEAK)
    const val POWER = 0x801B       // Power / shutdown
    const val SHIFT = 0x801C       // SHIFT (5s hold emits APP_EXIT)
    const val DOT = 0x801D         // '.' decimal point (SHIFT: VFO segment)
    const val ENTER = 0x801F       // ENTER (SHIFT: keypad lock)

    // Numeric keypad
    const val KEY_0 = 0x801E
    const val KEY_1 = 0x800D
    const val KEY_2 = 0x800E
    const val KEY_3 = 0x800F
    const val KEY_4 = 0x8013
    const val KEY_5 = 0x8014
    const val KEY_6 = 0x8015
    const val KEY_7 = 0x8018
    const val KEY_8 = 0x8019
    const val KEY_9 = 0x801A

    // Side / auxiliary keypad bank
    const val AUX1 = 0x8041
    const val SPAN = 0x8042        // SPAN / BW (SHIFT: RBW / Peak table)
    const val MKR = 0x8043         // MKR (SHIFT: Trigger / MEAS)
    const val AUX4 = 0x8044
    const val AUX5 = 0x8045        // SHIFT: audio standard
    const val AUX6 = 0x8046
    const val MAIN_PRESS = 0x8047  // Main encoder push (confirm)

    // Event prefixes & special codes
    const val EVENT_SHORT = 0x8000
    const val EVENT_LONG = 0x4000
    const val EVENT_REPEAT = 0x2000
    const val APP_EXIT = 0x7F1C    // 5-second SHIFT hold force exit

    // Rotary encoder IDs for KtosKeyAction.KNOB
    const val KNOB_MAIN = 0
    const val KNOB_LOWER = 1
    const val KNOB_UPPER = 2

    fun isValidBase(base: Int): Boolean {
        val b = base and 0xFFFF
        return b in 1..15 || b in 17..31 || b in 65..71 ||
            b in 33..47 || b in 49..63 || b in 97..103
    }

    fun isValidKeyCode(code: Int): Boolean {
        val c = code and 0xFFFF
        if (c == APP_EXIT) return true
        val ev = c and 0xFF00
        if (ev != EVENT_SHORT && ev != EVENT_LONG && ev != EVENT_REPEAT) return false
        return isValidBase(c and 0x00FF)
    }

    fun applyShift(base: Int): Int {
        val b = base and 0xFF
        return if (b in 1..15 || b in 17..31 || b in 65..71) b + 32 else b
    }
}

data class KtosPingInfo(
    val ok: Boolean,
    val protocol: String,
    val version: Int,
    val enabled: Boolean,
    val engineVersion: String,
    val transport: String,
    val wireBudgetBps: Int,
    val maxRateCs16Hz: Int,
    val maxRateBlockBpHz: Int,
    val maxRateBlockBpTapHz: Int,
    val maxRatePack12Hz: Int,
    val keepaliveTimeoutMs: Int,
    val iqStateName: String,
    val iqCenterFreqHz: Long,
    val iqSampleRateHz: Int,
    val rawJson: JSONObject,
    val screenMirrorSupported: Boolean = false,
    val virtualKeysSupported: Boolean = false,
    val screenActive: Boolean = false,
    val screenWidth: Int = KtosUsb2Protocol.SCREEN_WIDTH,
    val screenHeight: Int = KtosUsb2Protocol.SCREEN_HEIGHT,
    val screenFramesSent: Long = 0L,
    val screenFramesDropped: Long = 0L,
    val netBridgeSupported: Boolean = false,
    val netHostOnline: Boolean = false,
    val netActiveReqId: Int = 0
)

enum class KtosHttpMethod(val code: Int, val wireName: String) {
    GET(0, "GET"),
    POST(1, "POST"),
    PUT(2, "PUT"),
    HEAD(3, "HEAD"),
    DELETE(4, "DELETE"),
    PATCH(5, "PATCH");

    companion object {
        fun fromCode(code: Int): KtosHttpMethod =
            values().firstOrNull { it.code == code }
                ?: throw KtosProtocolException("Unsupported HTTP method code=$code")
    }
}

/**
 * Outbound HTTP(S) request originated by KC908 over the USB2 network relay bridge.
 */
data class KtosNetRequest(
    val reqId: Int,
    val method: KtosHttpMethod,
    val url: String,
    val headers: List<Pair<String, String>>,
    val rawHeaders: String,
    val inlineBody: ByteArray,
    val bodyTotal: Long,
    val flags: Int,
    val timeoutMs: Int
) {
    val followRedirects: Boolean get() = (flags and KtosUsb2Protocol.NET_REQ_FOLLOW_REDIRECTS) != 0
    val bodyStreamed: Boolean get() = (flags and KtosUsb2Protocol.NET_REQ_BODY_STREAMED) != 0
    val bodyUnknownLength: Boolean get() = (flags and KtosUsb2Protocol.NET_REQ_BODY_UNKNOWN_LEN) != 0
}

sealed class KtosNetPolicyResult {
    data class Allow(
        val rewrittenUrl: String? = null,
        val extraHeaders: List<Pair<String, String>> = emptyList()
    ) : KtosNetPolicyResult()

    data class Deny(val reason: String = "blocked_by_policy") : KtosNetPolicyResult()
}

data class KtosNetBridgeStatus(
    val version: Int,
    val hostOnline: Boolean,
    val hostFlags: Int,
    val activeReqId: Int,
    val state: Int,
    val lastError: Int,
    val requestsTotal: Long,
    val requestsOk: Long,
    val requestsFailed: Long,
    val txBytesTotal: Long,
    val rxBytesTotal: Long
)

data class KtosNetBridgeStats(
    val running: Boolean,
    val hostOnline: Boolean,
    val activeReqId: Int,
    val activeMethod: String,
    val activeUrl: String,
    val requestsTotal: Long,
    val requestsOk: Long,
    val requestsFailed: Long,
    val txBytesTotal: Long,
    val rxBytesTotal: Long,
    val lastHttpStatus: Int,
    val lastError: Int,
    val lastDetail: String
)

interface KtosNetBridgeListener {
    fun onStateChanged(running: Boolean, hostOnline: Boolean) {}
    fun onRequestStarted(request: KtosNetRequest) {}
    fun onResponseHead(reqId: Int, httpStatus: Int, contentLength: Long) {}
    fun onProgress(reqId: Int, txBytes: Long, rxBytes: Long, contentLength: Long) {}
    fun onRequestFinished(
        reqId: Int,
        httpStatus: Int,
        error: Int,
        txBytes: Long,
        rxBytes: Long,
        detail: String
    ) {}
    fun onBridgeError(error: Throwable) {}
}

/**
 * Configuration for [KtosUsb2NetBridge].
 *
 * By default [allowAnyHost] is `true`, allowing KC908 to reach arbitrary `http://` and `https://`
 * URLs using Android's standard OS DNS resolver and HTTP(S) stack. Apps that need stricter host
 * filtering or custom header/URL rewriting can populate [allowedHosts] or supply
 * [requestInterceptor].
 */
data class KtosNetBridgeConfig(
    val allowAnyHost: Boolean = true,
    val allowedHosts: Set<String> = emptySet(),
    val requestInterceptor: ((KtosNetRequest) -> KtosNetPolicyResult)? = null,
    val maxChunkBytes: Int = KtosUsb2Protocol.NET_DEFAULT_CHUNK_BYTES,
    val connectTimeoutMs: Int = 15_000,
    val readTimeoutMs: Int = 30_000,
    val pollIntervalIdleMs: Long = 200L,
    val heartbeatIntervalMs: Long = 500L,
    val maxRedirects: Int = 5,
    val connectivityProvider: () -> Boolean = { true },
    val httpExecutor: KtosNetHttpExecutor? = null,
    val listener: KtosNetBridgeListener? = null
)

data class KtosScreenConfig(
    val pixelFormat: KtosScreenPixelFormat = KtosScreenPixelFormat.RGB565,
    val codec: KtosScreenCodec = KtosScreenCodec.RLE16,
    val maxFps: Int = 20,
    val dirtyRect: Boolean = true
)

data class KtosScreenStatus(
    val version: Int,
    val active: Boolean,
    val width: Int,
    val height: Int,
    val pixelFormat: KtosScreenPixelFormat,
    val codec: KtosScreenCodec,
    val maxFps: Int,
    val flags: Int,
    val wireBps: Int,
    val lastEncodeUs: Int,
    val lastRawBytes: Int,
    val lastWireBytes: Int,
    val framesSent: Long,
    val framesDropped: Long,
    val bytesSent: Long,
    val touchEvents: Long,
    val keyEvents: Long
) {
    val dirtyRectEnabled: Boolean get() = (flags and KtosUsb2Protocol.SCREEN_FLAG_DIRTY_RECT) != 0
}

/**
 * Decoded 800x480 RGB565 screen mirror frame delivered on the EP3 IN reader thread.
 *
 * [rgb565Buffer] holds the full 800x480x2 little-endian RGB565 framebuffer (updated in-place with
 * the frame's dirty rectangle `[x, y, width, height]`) and is ready for
 * `Bitmap.copyPixelsFromBuffer(...)` after rewinding. Copy inside the callback if retaining across
 * frames because the underlying direct buffer is reused for zero-GC streaming.
 */
data class KtosScreenFrame(
    val frameSeq: Long,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val screenWidth: Int,
    val screenHeight: Int,
    val codec: KtosScreenCodec,
    val isKeyframe: Boolean,
    val chunkCount: Int,
    val wireBytes: Int,
    val rawBytes: Int,
    val decodeUs: Long,
    val seqGap: Long,
    val rgb565Buffer: ByteBuffer
)

data class KtosScreenStreamStats(
    val frames: Long,
    val keyframes: Long,
    val droppedChunks: Long,
    val seqGaps: Long,
    val decodeErrors: Long,
    val wireBytes: Long,
    val rawBytes: Long,
    val fps: Double,
    val wireMbps: Double,
    val compressionRatio: Double,
    val lastDecodeUs: Long
)

data class KtosIqConfig(
    val mode: KtosIqMode = KtosIqMode.WIDEBAND,
    val codec: KtosIqCodec = KtosIqCodec.BLOCK_BP,
    val centerFreqHz: Long = 100_000_000L,
    val sampleRateHz: Int = 2_000_000,
    val port: Int = 0, // 0 = auto, 1 = P1, 2 = P2
    val attenuationDb: Int = 0,
    val amplifier: Boolean = false,
    val ifGainDb: Int = 20,
    val clampRate: Boolean = false,
    val hfFilter: Boolean = false
)

data class KtosIqStatus(
    val version: Int,
    val state: KtosIqState,
    val mode: KtosIqMode,
    val codec: KtosIqCodec,
    val centerFreqHz: Long,
    val sampleRateHz: Int,
    val maxRateHz: Int,
    val wireBudgetBps: Int,
    val wireBps: Int,
    val port: Int,
    val decimation: Int,
    val attenuationDb: Int,
    val amplifier: Boolean,
    val ifGainDb: Int,
    val lastError: Int,
    val framesSent: Long,
    val samplesSent: Long,
    val bytesSent: Long,
    val droppedFrames: Long
)

/**
 * Decoded complex IQ frame delivered to host listeners.
 * Note: [iq] is interleaved int16 (I0, Q0, I1, Q1, ...) with length >= [sampleCount] * 2.
 * To avoid GC pressure at 6-8 MSPS, [iq] may be reused after the callback returns — copy if retaining.
 */
data class KtosIqFrame(
    val seq: Long,
    val centerFreqHz: Long,
    val sampleRateHz: Int,
    val sampleCount: Int,
    val codec: KtosIqCodec,
    val flags: Int,
    val wireBytes: Int,
    val droppedTotal: Long,
    val seqGap: Long,
    val rmsDbfs: Double,
    val iq: ShortArray
) {
    val isDiscontinuity: Boolean get() = (flags and KtosUsb2Protocol.FRAME_FLAG_DISCONTINUITY) != 0
    val isRetuned: Boolean get() = (flags and KtosUsb2Protocol.FRAME_FLAG_RETUNED) != 0
    val isTestPattern: Boolean get() = (flags and KtosUsb2Protocol.FRAME_FLAG_TEST_PATTERN) != 0
    val isOverload: Boolean get() = (flags and KtosUsb2Protocol.FRAME_FLAG_OVERLOAD) != 0
}

data class KtosIqStreamStats(
    val frames: Long,
    val samples: Long,
    val wireBytes: Long,
    val rawBytes: Long,
    val seqGaps: Long,
    val decodeErrors: Long,
    val retuneEvents: Long,
    val sampleRateMsps: Double,
    val wireMbps: Double,
    val compressionRatio: Double,
    val lastRmsDbfs: Double,
    val lastCenterFreqHz: Long
)

data class KtosSpectrumFrame(
    val mode: Int,
    val frame: Long,
    val preview: Boolean,
    val points: Int,
    val unit: String,
    val frequenciesHz: DoubleArray,
    val levelsDbm: FloatArray
)

data class KtosParameterInfo(
    val name: String,
    val value: Double,
    val min: Double,
    val max: Double,
    val integer: Boolean
)

data class KtosImageResult(
    val devicePath: String,
    val width: Int,
    val height: Int,
    val format: KtosImageFormat,
    val size: Int,
    val sha256Hex: String,
    val bytes: ByteArray
)

data class KtosEndpointInfo(
    val interfaceNumber: Int,
    val ctrlInAddress: Int,
    val ctrlOutAddress: Int,
    val iqInAddress: Int
)

open class KtosException(val code: Int, message: String, cause: Throwable? = null) :
    Exception(message, cause)

class KtosGateClosedException(
    message: String = "KC908 USB2 remote link is disabled. Enable it on the device under System -> Remote Mode -> FN3 USB2 Link."
) : KtosException(KtosUsb2Protocol.ERR_EACCES, message)

class KtosRateLimitException(
    val requestedHz: Int,
    val maxHz: Int,
    mode: KtosIqMode,
    codec: KtosIqCodec
) : KtosException(
    KtosUsb2Protocol.ERR_ERANGE,
    "Sample rate $requestedHz Hz exceeds the safe limit of $maxHz Hz for ${mode.wireName}/${codec.wireName} (25 MB/s bandwidth budget)"
)

class KtosProtocolException(message: String, code: Int = KtosUsb2Protocol.ERR_EPROTO) :
    KtosException(code, message)
