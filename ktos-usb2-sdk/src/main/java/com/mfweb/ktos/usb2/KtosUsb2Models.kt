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
    TEST(2, "test"),
    DEMOD(3, "demod");

    companion object {
        fun fromCode(code: Int): KtosIqMode = values().firstOrNull { it.code == code } ?: TAP
    }
}

enum class KtosIqCodec(val code: Int, val wireName: String) {
    CS16(0, "cs16"),
    BLOCK_BP(1, "block_bp"),
    PACK12(2, "pack12"),
    PCM16(3, "pcm16");

    companion object {
        fun fromCode(code: Int): KtosIqCodec = values().firstOrNull { it.code == code } ?: BLOCK_BP
    }
}

enum class KtosUsb2Mode(val code: Int, val wireName: String) {
    SCREEN_MIRROR(0, "screen_mirror"),
    PURE_DATA(1, "pure_data");

    companion object {
        fun fromCode(code: Int): KtosUsb2Mode =
            values().firstOrNull { it.code == code } ?: SCREEN_MIRROR
    }
}

enum class KtosUsb2Stream(val id: Int, val wireName: String) {
    SCREEN(0, "screen"),
    BARO(1, "baro"),
    ATTITUDE(2, "attitude"),
    GPS(3, "gps"),
    POWER(4, "power"),
    IQ(5, "iq"),
    DEMOD(6, "demod"),
    SPECTRUM(7, "spectrum"),
    RECEIVER(8, "receiver"),
    EVENTS(9, "events");

    val bit: Int get() = 1 shl id

    companion object {
        fun fromId(id: Int): KtosUsb2Stream? = values().firstOrNull { it.id == id }
    }
}

enum class KtosUsb2SubAction(val code: Int) {
    UNSUBSCRIBE(0),
    SUBSCRIBE(1),
    CLEAR_ALL(2);

    companion object {
        fun fromCode(code: Int): KtosUsb2SubAction =
            values().firstOrNull { it.code == code } ?: UNSUBSCRIBE
    }
}

enum class KtosUsb2BwLevel(val code: Int, val wireName: String) {
    OK(0, "ok"),
    WARN(1, "warn"),
    CRITICAL(2, "critical");

    companion object {
        fun fromCode(code: Int): KtosUsb2BwLevel =
            values().firstOrNull { it.code == code } ?: OK
    }
}

enum class KtosUsb2EventType(val code: Int, val wireName: String) {
    NONE(0, "none"),
    BW_WARNING(1, "bw_warning"),
    BW_CLEARED(2, "bw_cleared"),
    MODE_CHANGED(3, "mode_changed"),
    SUB_CONFLICT(4, "sub_conflict"),
    BACKPRESSURE(5, "backpressure");

    companion object {
        fun fromCode(code: Int): KtosUsb2EventType =
            values().firstOrNull { it.code == code } ?: NONE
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
    val netActiveReqId: Int = 0,
    val demodOutputSupported: Boolean = false,
    val subscriptionsSupported: Boolean = false,
    val pureDataSupported: Boolean = false,
    val usb2Mode: KtosUsb2Mode = KtosUsb2Mode.SCREEN_MIRROR,
    val usb2ModeFlags: Int = 0,
    val activeSubMask: Int = 0,
    val allowedSubMask: Int = KtosUsb2Protocol.SCREEN_MIRROR_ALLOWED_MASK,
    val conflictRejects: Int = 0,
    val bwLevel: KtosUsb2BwLevel = KtosUsb2BwLevel.OK,
    val bwWarnFlags: Int = 0,
    val bwUtilPct: Int = 0,
    val bwTotalWireBps: Int = 0,
    val bwEstimatedBps: Int = 0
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

data class KtosUsb2ModeStatus(
    val version: Int,
    val mode: KtosUsb2Mode,
    val flags: Int,
    val activeMask: Int,
    val allowedMask: Int,
    val conflictRejects: Int,
    val modeEpoch: Long,
    val lastError: Int
) {
    val uiLocked: Boolean get() = (flags and KtosUsb2Protocol.MODE_FLAG_UI_LOCKED) != 0
    val fullscreen: Boolean get() = (flags and KtosUsb2Protocol.MODE_FLAG_FULLSCREEN) != 0
    val localEscaped: Boolean get() = (flags and KtosUsb2Protocol.MODE_FLAG_LOCAL_ESCAPED) != 0
    val bwWarning: Boolean get() = (flags and KtosUsb2Protocol.MODE_FLAG_BW_WARNING) != 0
    val bwCritical: Boolean get() = (flags and KtosUsb2Protocol.MODE_FLAG_BW_CRITICAL) != 0
}

data class KtosUsb2SubConfig(
    val stream: KtosUsb2Stream,
    val rateHz: Int = 0,
    val freqHz: Long = 0L,
    val param0: Int = 0,
    val param1: Int = 0,
    val param2: Int = 0,
    val param3: Int = 0,
    val flags: Int = 0
) {
    companion object {
        fun packRfGain(attenuationDb: Int, amplifier: Boolean, ifGainDb: Int): Int =
            (attenuationDb.coerceIn(0, 30) and 0xFF) or
                ((if (amplifier) 1 else 0) shl 8) or
                ((ifGainDb.coerceIn(0, 30) and 0xFF) shl 16)
    }
}

data class KtosUsb2SubStatus(
    val version: Int,
    val mode: KtosUsb2Mode,
    val modeFlags: Int,
    val activeMask: Int,
    val allowedMask: Int,
    val bwLevel: KtosUsb2BwLevel,
    val bwFlags: Int,
    val wireBudgetBps: Int,
    val totalWireBps: Int,
    val estimatedBps: Int,
    val conflictRejects: Int,
    val lastError: Int,
    val telemFramesSent: Long,
    val telemDropped: Long
) {
    val uiLocked: Boolean get() = (modeFlags and KtosUsb2Protocol.MODE_FLAG_UI_LOCKED) != 0
    val fullscreen: Boolean get() = (modeFlags and KtosUsb2Protocol.MODE_FLAG_FULLSCREEN) != 0
    val localEscaped: Boolean get() = (modeFlags and KtosUsb2Protocol.MODE_FLAG_LOCAL_ESCAPED) != 0
    val bwWarning: Boolean get() = (modeFlags and KtosUsb2Protocol.MODE_FLAG_BW_WARNING) != 0
    val bwCritical: Boolean get() = (modeFlags and KtosUsb2Protocol.MODE_FLAG_BW_CRITICAL) != 0

    fun isSubscribed(stream: KtosUsb2Stream): Boolean = (activeMask and stream.bit) != 0
    fun isAllowed(stream: KtosUsb2Stream): Boolean = (allowedMask and stream.bit) != 0
}

data class KtosUsb2BwStatus(
    val version: Int,
    val level: KtosUsb2BwLevel,
    val warnFlags: Int,
    val utilPct: Int,
    val wireBudgetBps: Int,
    val totalWireBps: Int,
    val estimatedBps: Int,
    val iqWireBps: Int,
    val screenWireBps: Int,
    val telemWireBps: Int,
    val warnSeq: Long,
    val activeMask: Int,
    val iqDropped: Long,
    val screenDropped: Long,
    val telemDropped: Long,
    val backpressureEvents: Long,
    val warnEventsEmitted: Long
) {
    val isWarning: Boolean get() = level == KtosUsb2BwLevel.WARN || level == KtosUsb2BwLevel.CRITICAL
    val isCritical: Boolean get() = level == KtosUsb2BwLevel.CRITICAL
}

data class KtosBaroSample(
    val validMask: Int,
    val pressurePa: Int,
    val altitudeCm: Int,
    val envTempMc: Int,
    val cpuTempMc: Int,
    val rficTempMc: Int,
    val rfBoardMc: Int,
    val ageMs: Long,
    val sampledUs: Long
) {
    val hasBaro: Boolean get() = (validMask and (1 shl 0)) != 0
    val hasCpuTemp: Boolean get() = (validMask and (1 shl 1)) != 0
    val hasRficTemp: Boolean get() = (validMask and (1 shl 2)) != 0
    val hasRfBoardTemp: Boolean get() = (validMask and (1 shl 3)) != 0
    val pressureHpa: Double get() = pressurePa / 100.0
    val altitudeM: Double get() = altitudeCm / 100.0
    val envTempC: Double get() = envTempMc / 1000.0
    val cpuTempC: Double get() = cpuTempMc / 1000.0
    val rficTempC: Double get() = rficTempMc / 1000.0
    val rfBoardTempC: Double get() = rfBoardMc / 1000.0
}

data class KtosAttitudeSample(
    val flags: Int,
    val imuAgeMs: Long,
    val magAgeMs: Long,
    val pitchMdeg: Int,
    val rollMdeg: Int,
    val yawMdeg: Int,
    val headingMdeg: Int,
    val accelMg: IntArray,
    val gyroMdps: IntArray,
    val magNut: IntArray
) {
    val imuPresent: Boolean get() = (flags and (1 shl 0)) != 0
    val magPresent: Boolean get() = (flags and (1 shl 1)) != 0
    val tiltValid: Boolean get() = (flags and (1 shl 5)) != 0
    val headingValid: Boolean get() = (flags and (1 shl 6)) != 0
    val magWarning: Boolean get() = (flags and (1 shl 7)) != 0
    val pitchDeg: Double get() = pitchMdeg / 1000.0
    val rollDeg: Double get() = rollMdeg / 1000.0
    val yawDeg: Double get() = yawMdeg / 1000.0
    val headingDeg: Double get() = headingMdeg / 1000.0
}

data class KtosGpsSample(
    val supported: Boolean,
    val enabled: Boolean,
    val active: Boolean,
    val pausedReason: Int,
    val fixMode: Int,
    val satellites: Int,
    val flags: Int,
    val rawStatus: Int,
    val latE7: Int,
    val lonE7: Int,
    val altCm: Int,
    val speedCms: Long,
    val utcSeconds: Long,
    val updates: Long,
    val year: Int,
    val month: Int,
    val day: Int,
    val hour: Int,
    val minute: Int,
    val second: Int
) {
    val hasPosition: Boolean get() = (flags and (1 shl 0)) != 0
    val hasTime: Boolean get() = (flags and (1 shl 1)) != 0
    val hasAltitude: Boolean get() = (flags and (1 shl 2)) != 0
    val hasSpeed: Boolean get() = (flags and (1 shl 3)) != 0
    val latitudeDeg: Double get() = latE7 / 1e7
    val longitudeDeg: Double get() = lonE7 / 1e7
    val altitudeM: Double get() = altCm / 100.0
    val speedMps: Double get() = speedCms / 100.0
}

data class KtosPowerSample(
    val batteryValid: Boolean,
    val batteryPct: Int,
    val externalPower: Boolean,
    val powerLevel: Int,
    val batteryMv: Int,
    val dcMv: Int,
    val usbMv: Int,
    val cpuUtilPctX10: Int,
    val cpuFreqKhz: Long,
    val onlineCores: Int,
    val statusFlags: Int
) {
    val cpuUtilPct: Double get() = cpuUtilPctX10 / 10.0
}

data class KtosSpectrumSample(
    val startFreqHz: Long,
    val stopFreqHz: Long,
    val centerFreqHz: Long,
    val spanHz: Long,
    val rbwHz: Long,
    val sweepSeq: Long,
    val binCount: Int,
    val rxPort: Int,
    val flags: Int,
    val peakDbmX100: Int,
    val noiseDbmX100: Int,
    val peakBin: Int,
    val levelsDbmX100: ShortArray
) {
    val validRf: Boolean get() = (flags and (1 shl 0)) != 0
    val overload: Boolean get() = (flags and (1 shl 1)) != 0
    val iqDerived: Boolean get() = (flags and (1 shl 2)) != 0
    val peakDbm: Double get() = peakDbmX100 / 100.0
    val noiseDbm: Double get() = noiseDbmX100 / 100.0

    fun toSpectrumFrame(mode: Int = KtosMode.SPECTRUM.code): KtosSpectrumFrame {
        val n = binCount.coerceAtMost(levelsDbmX100.size)
        val freqs = DoubleArray(n)
        val levels = FloatArray(n)
        val span = (stopFreqHz - startFreqHz).toDouble()
        val denom = if (n > 1) (n - 1).toDouble() else 1.0
        for (i in 0 until n) {
            freqs[i] = startFreqHz.toDouble() + span * (i / denom)
            levels[i] = levelsDbmX100[i] / 100.0f
        }
        return KtosSpectrumFrame(
            mode = mode,
            frame = sweepSeq,
            preview = false,
            points = n,
            unit = if (iqDerived) "dBFS" else "dBm",
            frequenciesHz = freqs,
            levelsDbm = levels
        )
    }
}

data class KtosReceiverSample(
    val centerFreqHz: Long,
    val demodFreqHz: Long,
    val spanHz: Long,
    val demodBwHz: Long,
    val sampleRateHz: Long,
    val demodMode: Int,
    val rxPort: Int,
    val attDb: Int,
    val ampOn: Boolean,
    val ifGainDb: Int,
    val squelchOpen: Boolean,
    val fieldValid: Boolean,
    val flags: Int,
    val fieldDbmX100: Int,
    val rssiDbmX100: Int,
    val frameCount: Long
) {
    val rxRunning: Boolean get() = (flags and (1 shl 0)) != 0
    val stereoLocked: Boolean get() = (flags and (1 shl 1)) != 0
    val overload: Boolean get() = (flags and (1 shl 2)) != 0
    val iqDerived: Boolean get() = (flags and (1 shl 3)) != 0
    val fieldDbm: Double get() = fieldDbmX100 / 100.0
    val rssiDbm: Double get() = rssiDbmX100 / 100.0
}

data class KtosUsb2Event(
    val eventType: KtosUsb2EventType,
    val mode: KtosUsb2Mode,
    val bwLevel: KtosUsb2BwLevel,
    val warnFlags: Int,
    val totalWireBps: Int,
    val wireBudgetBps: Int,
    val estimatedBps: Int,
    val detailCode: Int,
    val droppedTotal: Long,
    val eventSeq: Long
) {
    val isLocalEscape: Boolean
        get() = eventType == KtosUsb2EventType.MODE_CHANGED &&
            (detailCode and KtosUsb2Protocol.MODE_FLAG_LOCAL_ESCAPED) != 0
}

data class KtosUsb2TelemFrame(
    val seq: Long,
    val timestampUs: Long,
    val stream: KtosUsb2Stream,
    val format: Int,
    val flags: Int,
    val payloadBytes: Int,
    val droppedTotal: Long,
    val detail: Int,
    val seqGap: Long,
    val wireBytes: Int,
    val rawPayload: ByteArray,
    val baro: KtosBaroSample? = null,
    val attitude: KtosAttitudeSample? = null,
    val gps: KtosGpsSample? = null,
    val power: KtosPowerSample? = null,
    val spectrum: KtosSpectrumSample? = null,
    val receiver: KtosReceiverSample? = null,
    val event: KtosUsb2Event? = null
) {
    val isDiscontinuity: Boolean get() = (flags and KtosUsb2Protocol.TELEM_FLAG_DISCONTINUITY) != 0
    val isBwWarning: Boolean get() = (flags and KtosUsb2Protocol.TELEM_FLAG_BW_WARNING) != 0
}

data class KtosUsb2SubPollResult(
    val version: Int,
    val stream: KtosUsb2Stream,
    val valid: Boolean,
    val timestampUs: Long,
    val payloadBytes: Int,
    val rawPayload: ByteArray,
    val baro: KtosBaroSample? = null,
    val attitude: KtosAttitudeSample? = null,
    val gps: KtosGpsSample? = null,
    val power: KtosPowerSample? = null,
    val spectrum: KtosSpectrumSample? = null,
    val receiver: KtosReceiverSample? = null,
    val event: KtosUsb2Event? = null
)

data class KtosDemodFrame(
    val seq: Long,
    val centerFreqHz: Long,
    val sampleRateHz: Int,
    val frameCount: Int,
    val demodMode: Int,
    val channels: Int,
    val flags: Int,
    val stereoBlendPct: Int,
    val fieldDbmX10: Int,
    val wireBytes: Int,
    val seqGap: Long,
    val pcm16: ShortArray
) {
    val isDiscontinuity: Boolean get() = (flags and KtosUsb2Protocol.FRAME_FLAG_DISCONTINUITY) != 0
    val isSquelchOpen: Boolean get() = (flags and KtosUsb2Protocol.DEMOD_FLAG_SQUELCH_OPEN) != 0
    val isStereoLocked: Boolean get() = (flags and KtosUsb2Protocol.DEMOD_FLAG_STEREO_LOCKED) != 0
    val isMuted: Boolean get() = (flags and KtosUsb2Protocol.DEMOD_FLAG_MUTED) != 0
    val isStereoActive: Boolean get() = (flags and KtosUsb2Protocol.DEMOD_FLAG_STEREO_ACTIVE) != 0
}

data class KtosUsb2TelemStats(
    val frames: Long,
    val seqGaps: Long,
    val decodeErrors: Long,
    val wireBytes: Long,
    val lastTimestampUs: Long,
    val perStreamCounts: LongArray
)

open class KtosException(val code: Int, message: String, cause: Throwable? = null) :
    Exception(message, cause)

class KtosGateClosedException(
    message: String = "KC908 USB2 remote link is disabled. Enable it on the device under System -> Remote Mode -> FN3 USB2 Link."
) : KtosException(KtosUsb2Protocol.ERR_EACCES, message)

class KtosModeConflictException(
    message: String = "Operation not permitted in the current KC908 USB2 mode (-EPERM). Switch between Screen Mirror and Pure Data mode."
) : KtosException(KtosUsb2Protocol.ERR_EPERM, message)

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
