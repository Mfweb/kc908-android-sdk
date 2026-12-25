/*
 * Copyright (c) 2026 Mfweb <h@i2s.io>
 * SPDX-License-Identifier: MIT
 *
 * @file KtosUsb2Client.kt
 * @module host/android/sdk/ktos-usb2-sdk
 * @brief High-level Kotlin client for KC908 / KTOS over USB 2.0 High-Speed FunctionFS
 * @author Mfweb <h@i2s.io>
 * @date 2026-12-03
 */
package com.mfweb.ktos.usb2

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * High-level Kotlin SDK for KC908 / KTOS over USB 2.0 High-Speed FunctionFS.
 *
 * Exports ALL KTOS MCP controls, spectrum/receiver/source/VSA/GPS/DRM/decoder/telemetry APIs,
 * binary image / @sstv / .kcapp transfers, AND dedicated safe-rate raw IQ streaming (EP3 IN)
 * with automatic 1-second keepalive and concurrency with MCP RPCs.
 */
class KtosUsb2Client(val transport: KtosUsb2Transport) : Closeable {

    val endpointInfo: KtosEndpointInfo get() = transport.endpointInfo
    val isOpen: Boolean get() = !clientClosed.get() && transport.isOpen

    private val clientClosed = AtomicBoolean(false)
    private val streamLock = Any()
    private val netBridgeLock = Any()
    private val keepaliveLock = Any()
    private val streamGen = AtomicLong(0L)
    private val iqActive = AtomicBoolean(false)
    private val screenActive = AtomicBoolean(false)
    @Volatile
    private var keepaliveThread: Thread? = null
    private val keepaliveExec: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "ktos-usb2-keepalive").apply {
                isDaemon = true
                keepaliveThread = this
            }
        }

    @Volatile
    private var keepaliveTask: ScheduledFuture<*>? = null

    @Volatile
    private var lastScreenConfig: KtosScreenConfig = KtosScreenConfig()

    @Volatile
    private var netBridge: KtosUsb2NetBridge? = null

    @Volatile
    private var subscriptionsSupportedCached = false

    @Volatile
    private var pureDataSupportedCached = false

    @Volatile
    private var cachedUsb2Mode: KtosUsb2Mode = KtosUsb2Mode.SCREEN_MIRROR

    @Volatile
    private var cachedModeFlags: Int = 0

    @Volatile
    private var cachedModeEpoch: Long = 0L

    @Volatile
    private var cachedSubMask: Int = 0

    private val escapeNotified = AtomicBoolean(false)

    @Volatile
    private var minLiveModeEventSeq: Long = 0L

    @Volatile
    private var telemListener: ((KtosUsb2TelemFrame) -> Unit)? = null

    @Volatile
    private var telemErrorListener: ((Throwable) -> Unit)? = null

    @Volatile
    private var eventListener: ((KtosUsb2Event) -> Unit)? = null

    @Volatile
    private var modeChangedListener: ((KtosUsb2ModeStatus) -> Unit)? = null

    val isScreenMirrorActive: Boolean get() = screenActive.get()
    val isIqStreamActive: Boolean get() = iqActive.get()
    val isNetworkBridgeActive: Boolean get() = netBridge?.isRunning == true
    val isSubscriptionsSupported: Boolean get() = subscriptionsSupportedCached
    val isPureDataSupported: Boolean get() = pureDataSupportedCached
    val currentUsb2Mode: KtosUsb2Mode get() = cachedUsb2Mode
    val activeSubscriptionMask: Int get() = cachedSubMask

    // Live Telemetry stream accumulators ('KTL1')
    private val telemFrames = AtomicLong(0L)
    private val telemSeqGaps = AtomicLong(0L)
    private val telemDecodeErrors = AtomicLong(0L)
    private val telemWireBytes = AtomicLong(0L)
    private val telemLastTimestampUs = AtomicLong(0L)
    private val telemPerStreamCounts = Array(KtosUsb2Protocol.STREAM_COUNT) { AtomicLong(0L) }

    // Live IQ stream telemetry accumulators
    private val iqStartNs = AtomicLong(0L)
    private val iqFrames = AtomicLong(0L)
    private val iqSamples = AtomicLong(0L)
    private val iqWireBytes = AtomicLong(0L)
    private val iqRawBytes = AtomicLong(0L)
    private val iqSeqGaps = AtomicLong(0L)
    private val iqDecodeErrors = AtomicLong(0L)
    private val iqRetunes = AtomicLong(0L)

    @Volatile
    private var iqLastRmsDbfs = -120.0

    @Volatile
    private var iqLastCenterFreqHz = 0L

    // Live Screen Mirror telemetry accumulators
    private val screenStartNs = AtomicLong(0L)
    private val screenFrames = AtomicLong(0L)
    private val screenKeyframes = AtomicLong(0L)
    private val screenDroppedChunks = AtomicLong(0L)
    private val screenSeqGaps = AtomicLong(0L)
    private val screenDecodeErrors = AtomicLong(0L)
    private val screenWireBytes = AtomicLong(0L)
    private val screenRawBytes = AtomicLong(0L)
    private val screenLastKeyframeReqMs = AtomicLong(0L)

    @Volatile
    private var screenLastDecodeUs = 0L
    @Volatile
    private var screenWinStartNs = 0L
    @Volatile
    private var screenWinFrames = 0L
    @Volatile
    private var screenWinBytes = 0L
    @Volatile
    private var screenInstFps = 0.0
    @Volatile
    private var screenInstWireMbps = 0.0
    @Volatile
    private var screenLastFrameNs = 0L

    // =========================================================================
    // 1. Link Liveness, Gate Status & Capabilities
    // =========================================================================

    /**
     * Always succeeds even when KC908 Remote Mode FN3 (USB2 Link) is disabled.
     * Check [KtosPingInfo.enabled] to know whether the user has opened the USB2 gate on KC908.
     */
    fun ping(timeoutMs: Int = KtosUsb2Transport.DEFAULT_CTRL_TIMEOUT_MS): KtosPingInfo {
        val rep = transport.rpc(KtosUsb2Protocol.OP_PING, timeoutMs = timeoutMs)
        checkRpcStatus(rep.status, "OP_PING")
        val json = JSONObject(String(rep.payload, Charsets.UTF_8))
        val maxRates = json.optJSONObject("max_rate_hz") ?: JSONObject()
        val iq = json.optJSONObject("iq") ?: JSONObject()
        val scr = json.optJSONObject("screen") ?: JSONObject()
        val net = json.optJSONObject("net") ?: JSONObject()
        val bw = json.optJSONObject("bw") ?: JSONObject()
        val subsSupported = json.optBoolean("subscriptions", false)
        val pureSupported = json.optBoolean("pure_data", false)
        val usb2Mode = KtosUsb2Mode.fromCode(json.optInt("mode", KtosUsb2Mode.SCREEN_MIRROR.code))
        val usb2ModeFlags = json.optInt("mode_flags", 0)
        val activeMask = json.optInt("active_mask", 0)
        val allowedMask = json.optInt(
            "allowed_mask",
            if (usb2Mode == KtosUsb2Mode.PURE_DATA) KtosUsb2Protocol.PURE_DATA_ALLOWED_MASK
            else KtosUsb2Protocol.SCREEN_MIRROR_ALLOWED_MASK
        )
        val prevMode = cachedUsb2Mode
        subscriptionsSupportedCached = subsSupported
        pureDataSupportedCached = pureSupported
        cachedUsb2Mode = usb2Mode
        cachedModeFlags = usb2ModeFlags
        cachedSubMask = activeMask
        if (usb2Mode == KtosUsb2Mode.PURE_DATA) {
            escapeNotified.set(false)
        } else if ((usb2ModeFlags and KtosUsb2Protocol.MODE_FLAG_LOCAL_ESCAPED) != 0 &&
            prevMode != KtosUsb2Mode.PURE_DATA
        ) {
            escapeNotified.set(true)
        }
        return KtosPingInfo(
            ok = json.optBoolean("ok", false),
            protocol = json.optString("protocol", "KTOS-USB2"),
            version = json.optInt("version", 1),
            enabled = json.optBoolean("enabled", true),
            engineVersion = json.optString("engine", ""),
            transport = json.optString("transport", "functionfs"),
            wireBudgetBps = json.optInt("wire_budget_bps", KtosUsb2Protocol.WIRE_BUDGET_BPS),
            maxRateCs16Hz = maxRates.optInt("cs16", KtosUsb2Protocol.IQ_MAX_RATE_CS16_HZ),
            maxRateBlockBpHz = maxRates.optInt("block_bp", KtosUsb2Protocol.IQ_MAX_RATE_BP_WIDE_HZ),
            maxRateBlockBpTapHz = maxRates.optInt("block_bp_tap", KtosUsb2Protocol.IQ_MAX_RATE_BP_TAP_HZ),
            maxRatePack12Hz = maxRates.optInt("pack12", KtosUsb2Protocol.IQ_MAX_RATE_PACK12_HZ),
            keepaliveTimeoutMs = json.optInt("keepalive_timeout_ms", KtosUsb2Protocol.KEEPALIVE_TIMEOUT_MS.toInt()),
            iqStateName = iq.optString("state_name", "idle"),
            iqCenterFreqHz = iq.optLong("center_freq_hz", 0L),
            iqSampleRateHz = iq.optInt("sample_rate_hz", 0),
            rawJson = json,
            screenMirrorSupported = json.optBoolean("screen_mirror", false),
            virtualKeysSupported = json.optBoolean("virtual_keys", false),
            screenActive = scr.optInt("active", 0) != 0,
            screenWidth = scr.optInt("width", KtosUsb2Protocol.SCREEN_WIDTH),
            screenHeight = scr.optInt("height", KtosUsb2Protocol.SCREEN_HEIGHT),
            screenFramesSent = scr.optLong("frames_sent", 0L),
            screenFramesDropped = scr.optLong("frames_dropped", 0L),
            netBridgeSupported = json.optBoolean("net_bridge", false),
            netHostOnline = net.optInt("host_online", 0) != 0,
            netActiveReqId = net.optInt("active_req_id", 0),
            demodOutputSupported = json.optBoolean("demod_output", false),
            subscriptionsSupported = subsSupported,
            pureDataSupported = pureSupported,
            usb2Mode = usb2Mode,
            usb2ModeFlags = usb2ModeFlags,
            activeSubMask = activeMask,
            allowedSubMask = allowedMask,
            conflictRejects = json.optInt("conflict_rejects", 0),
            bwLevel = KtosUsb2BwLevel.fromCode(bw.optInt("level", 0)),
            bwWarnFlags = bw.optInt("warn_flags", 0),
            bwUtilPct = bw.optInt("util_pct", 0),
            bwTotalWireBps = bw.optInt("total_wire_bps", 0),
            bwEstimatedBps = bw.optInt("estimated_bps", 0)
        )
    }

    fun isGateEnabled(): Boolean = ping().enabled

    /**
     * Send any raw MCP command (with or without leading "agent ") and parse its JSON response.
     */
    fun agentRaw(command: String): JSONObject {
        val trimmed = command.trim()
        val wire = if (trimmed.startsWith("agent ")) trimmed else "agent $trimmed"
        val rep = transport.rpc(KtosUsb2Protocol.OP_AGENT, wire.toByteArray(Charsets.UTF_8))
        checkRpcStatus(rep.status, wire)
        val text = String(rep.payload, Charsets.UTF_8).trim()
        if (text.isEmpty()) return JSONObject().put("ok", true)
        return JSONObject(text)
    }

    fun capabilities(): JSONObject = agentRaw("capabilities")
    fun status(): JSONObject = agentRaw("status")
    fun menu(): JSONObject = agentRaw("menu")

    // =========================================================================
    // 2. Modes, Parameters, Actions & All 38 Telemetry Topics
    // =========================================================================

    fun setMode(mode: KtosMode): JSONObject = checkAgentOk(agentRaw("mode ${mode.code}"), "mode")

    fun run(): JSONObject = action("run")
    fun stop(): JSONObject = action("stop")
    fun autoset(): JSONObject = action("autoset")
    fun selectVfo(vfo: Int): JSONObject = action("vfo", vfo)

    fun action(name: String, arg: Int? = null): JSONObject {
        val cmd = if (arg == null) "action $name" else "action $name $arg"
        return checkAgentOk(agentRaw(cmd), cmd)
    }

    fun parameters(offset: Int = 0): Pair<List<KtosParameterInfo>, Boolean> {
        val j = checkAgentOk(agentRaw("parameters $offset"), "parameters")
        val arr = j.optJSONArray("parameters")
        val list = ArrayList<KtosParameterInfo>(arr?.length() ?: 0)
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    KtosParameterInfo(
                        name = o.getString("name"),
                        value = o.getDouble("value"),
                        min = o.getDouble("min"),
                        max = o.getDouble("max"),
                        integer = o.optBoolean("integer", false)
                    )
                )
            }
        }
        return list to j.optBoolean("done", true)
    }

    fun getAllParameters(): List<KtosParameterInfo> {
        val all = ArrayList<KtosParameterInfo>()
        var offset = 0
        while (true) {
            val (page, done) = parameters(offset)
            all.addAll(page)
            if (done || page.isEmpty()) break
            offset += page.size
        }
        return all
    }

    fun getParameter(name: String): Double {
        val j = checkAgentOk(agentRaw("get $name"), "get $name")
        return j.getDouble("value")
    }

    fun setParameter(name: String, value: Double): JSONObject {
        val formatted = if (value % 1.0 == 0.0 && value >= Long.MIN_VALUE && value <= Long.MAX_VALUE) {
            value.toLong().toString()
        } else {
            value.toString()
        }
        return checkAgentOk(agentRaw("set $name $formatted"), "set $name")
    }

    fun setParameters(values: Map<String, Double>) {
        for ((k, v) in values) {
            setParameter(k, v)
        }
    }

    /** Query any of the 38 telemetry endpoints (e.g. "receiver", "spectrum", "rxdigital", "adsb", "dtmb", "drm", "vsa", "gps", "environment", "attitude", "remote", "ptt", "audio"). */
    fun telemetry(topic: String): JSONObject = agentRaw(topic)

    fun receiverStatus(): JSONObject = telemetry("receiver")
    fun spectrumStatus(): JSONObject = telemetry("spectrum")
    fun rxDigitalStatus(): JSONObject = telemetry("rxdigital")
    fun rxDecodersStatus(): JSONObject = telemetry("rxdecoders")
    fun rxRecordStatus(): JSONObject = telemetry("rxrecord")
    fun rxGainStatus(): JSONObject = telemetry("rxgain")
    fun rxPeakListStatus(): JSONObject = telemetry("rxpeaklist")
    fun sourceStatus(): JSONObject = telemetry("source")
    fun transmitStatus(): JSONObject = telemetry("transmit")
    fun pttStatus(): JSONObject = telemetry("ptt")
    fun audioStatus(): JSONObject = telemetry("audio")
    fun adsbStatus(): JSONObject = telemetry("adsb")
    fun dtmbStatus(): JSONObject = telemetry("dtmb")
    fun attitudeStatus(): JSONObject = telemetry("attitude")
    fun environmentStatus(): JSONObject = telemetry("environment")
    fun remoteStatus(): JSONObject = telemetry("remote")
    fun systemSettingsStatus(): JSONObject = telemetry("system-settings")

    // =========================================================================
    // 3. Spectrum Analyzer & Receiver / Source Convenience Controls
    // =========================================================================

    /** Read calibrated 800-point FFT spectrum snapshot (works in Spectrum or Receiver mode). */
    fun readSpectrum(): KtosSpectrumFrame {
        val rep = transport.rpc(KtosUsb2Protocol.OP_AGENT, "agent fft".toByteArray(Charsets.UTF_8))
        checkRpcStatus(rep.status, "agent fft")
        val raw = String(rep.payload, Charsets.UTF_8)
        parseSpectrumJsonFast(raw)?.let { return it }

        val j = checkAgentOk(JSONObject(raw.trim()), "fft")
        val fArr = j.getJSONArray("frequency")
        val lArr = j.getJSONArray("level")
        val n = minOf(fArr.length(), lArr.length())
        val freqs = DoubleArray(n) { i -> fArr.getDouble(i) }
        val levels = FloatArray(n) { i ->
            if (lArr.isNull(i)) Float.NaN else lArr.getDouble(i).toFloat()
        }
        return KtosSpectrumFrame(
            mode = j.optInt("mode", 0),
            frame = j.optLong("frame", 0L),
            preview = j.optBoolean("preview", false),
            points = j.optInt("points", n),
            unit = j.optString("unit", "dBm"),
            frequenciesHz = freqs,
            levelsDbm = levels
        )
    }

    fun configureSpectrum(
        centerFreqHz: Double? = null,
        spanHz: Double? = null,
        rbwHz: Double? = null,
        port: Int? = null,
        refDbm: Double? = null
    ) {
        if (port != null) setParameter("port[1]", port.toDouble())
        if (centerFreqHz != null) setParameter("FREQ", centerFreqHz)
        if (spanHz != null) setParameter("SPAN", spanHz)
        if (rbwHz != null) setParameter("RBW", rbwHz)
        if (refDbm != null) setParameter("REF", refDbm)
    }

    fun configureReceiver(
        freqHz: Double? = null,
        demodMode: Int? = null,
        port: Int? = null,
        volume: Double? = null,
        squelchDbm: Double? = null,
        spanHz: Double? = null
    ) {
        if (port != null) setParameter("port[0]", port.toDouble())
        if (freqHz != null) setParameter("RX_FREQ", freqHz)
        if (spanHz != null) setParameter("RX_SPAN", spanHz)
        if (demodMode != null) setParameter("rx_demod", demodMode.toDouble())
        if (volume != null) setParameter("RX_VOLUME", volume)
        if (squelchDbm != null) setParameter("RX_RX_SQL", squelchDbm)
    }

    fun configureSource(
        freqHz: Double? = null,
        port: Int? = null,
        modulation: Int? = null,
        txSource: Int? = null,
        amplitudeDbm: Double? = null
    ) {
        if (port != null) setParameter("source.port", port.toDouble())
        if (freqHz != null) setParameter("source.frequency", freqHz)
        if (amplitudeDbm != null) setParameter("source.amplitude", amplitudeDbm)
        if (modulation != null) setParameter("source.modulation", modulation.toDouble())
        if (txSource != null) setParameter("tx.source", txSource.toDouble())
    }

    fun pttHold(durationMs: Int): JSONObject = action("ptt", durationMs.coerceIn(0, 10_000))
    fun pttRelease(): JSONObject = action("ptt", 0)
    fun toggleSourcePtt(): JSONObject = action("source_ptt")

    fun startRecordIq(): JSONObject = action("record_iq")
    fun startRecordAudio(): JSONObject = action("record_audio")
    fun stopRecord(): JSONObject = action("record_stop")

    // =========================================================================
    // 4. VSA, GPS, DRM, APRS/SSTV Decoders, Channels, Text & UI Panel Input
    // =========================================================================

    fun vsaStatus(): JSONObject = agentRaw("vsa")
    fun vsaFrame(section: String = "all"): JSONObject = agentRaw("vsa_frame $section")
    fun vsaSingle(): JSONObject = action("vsa_single")
    fun vsaPreset(presetIndex: Int): JSONObject = action("vsa_preset", presetIndex)
    fun vsaClearPersist(): JSONObject = action("vsa_clear_persist")
    fun vsaView(viewIndex: Int): JSONObject = action("vsa_view", viewIndex)

    fun gpsStart(mode: Int = 0): JSONObject = action("gps_start", mode)
    fun gpsStop(): JSONObject = action("gps_stop")
    fun gpsStatus(): JSONObject = agentRaw("gps")
    fun gpsTrack(offset: Int = 0, limit: Int = 64): JSONObject = agentRaw("gps_track $offset $limit")
    fun gpsSyncLocation(): JSONObject = action("gps_sync_location")
    fun gpsSyncClock(timezoneQuarters: Int? = null): JSONObject = action("gps_sync_clock", timezoneQuarters)
    fun gpsTrackSave(): JSONObject = action("gps_track_save")
    fun gpsTrackReset(): JSONObject = action("gps_track_reset")

    fun drmStart(mode: Int = 0): JSONObject = action("drm_start", mode)
    fun drmStop(): JSONObject = action("drm_stop")
    fun drmStatus(): JSONObject = agentRaw("drm")
    fun drmSelectService(index: Int): JSONObject = action("drm_service", index)
    fun drmSetProfile(profile: Int): JSONObject = action("drm_profile", profile)
    fun drmSetStereo(enabled: Boolean): JSONObject = action("drm_stereo", if (enabled) 1 else 0)
    fun drmSetIqInvert(mode: Int): JSONObject = action("drm_iq_invert", mode)
    fun drmReset(): JSONObject = action("drm_reset")

    fun setAprsEnabled(enabled: Boolean): JSONObject = action("aprs", if (enabled) 1 else 0)
    fun setSstvEnabled(enabled: Boolean): JSONObject = action("sstv", if (enabled) 1 else 0)
    fun setAprsBitrate(bps: Int): JSONObject = action("aprs_bitrate", bps)

    fun loadChannel(slot: Int, bank: Int = 0): JSONObject =
        checkAgentOk(agentRaw("channel load $slot $bank"), "channel load")

    fun deleteChannel(slot: Int): JSONObject =
        checkAgentOk(agentRaw("channel delete $slot"), "channel delete")

    fun setText(field: String, utf8Text: String): JSONObject {
        val hex = KtosUsb2Protocol.toHexUtf8(utf8Text)
        return checkAgentOk(agentRaw("text $field $hex"), "text $field")
    }

    fun openPage(pageId: Long): JSONObject =
        checkAgentOk(agentRaw("page 0x${pageId.toString(16)}"), "page")

    fun pressSoftKey(index1to5: Int): JSONObject =
        checkAgentOk(agentRaw("soft $index1to5"), "soft")

    fun pressKey(keyCodeHex: Int): JSONObject =
        checkAgentOk(agentRaw("key ${keyCodeHex.toString(16)}"), "key")

    fun turnKnob(knobIndex: Int, delta: Int): JSONObject =
        checkAgentOk(agentRaw("knob $knobIndex $delta"), "knob")

    fun tapScreen(x: Int, y: Int): JSONObject =
        checkAgentOk(agentRaw("click $x $y"), "click")

    // =========================================================================
    // 5. Image / @sstv Download & Upload, and KCApp Management (OP_IMAGE + MCP)
    // =========================================================================

    fun listApps(): JSONObject = agentRaw("apps")
    fun scanApps(): JSONObject = checkAgentOk(agentRaw("app_scan"), "app_scan")
    fun launchApp(name: String): JSONObject = checkAgentOk(agentRaw("app_launch $name"), "app_launch")
    fun stopApp(): JSONObject = checkAgentOk(agentRaw("app_stop"), "app_stop")
    fun readAppConsole(sinceCursor: Long = 0L): JSONObject = agentRaw("app_console $sinceCursor")

    /**
     * Download an image from KC908 SD card or live SSTV snapshot (`"@sstv"`).
     */
    fun downloadImage(
        devicePath: String = "@sstv",
        onProgress: ((bytesRead: Int, totalBytes: Int) -> Unit)? = null
    ): KtosImageResult {
        val pathBytes = devicePath.toByteArray(Charsets.UTF_8)
        val openReq = KtosUsb2Protocol.encodeImageRequest(
            op = KtosUsb2Protocol.IMAGE_OP_OPEN,
            count = pathBytes.size,
            payload = pathBytes
        )
        val openRep = imageRpc(openReq)
        if (openRep.error != 0) {
            throw KtosException(
                openRep.error,
                "image open '$devicePath' failed: ${KtosUsb2Protocol.errnoName(openRep.error)}"
            )
        }
        val sid = openRep.session
        val totalSize = openRep.size
        val out = ByteArrayOutputStream(totalSize.coerceAtLeast(0))
        try {
            var offset = 0
            while (offset < totalSize) {
                val want = minOf(KtosUsb2Protocol.IMAGE_READ_CHUNK, totalSize - offset)
                val readReq = KtosUsb2Protocol.encodeImageRequest(
                    op = KtosUsb2Protocol.IMAGE_OP_READ,
                    session = sid,
                    offset = offset,
                    count = want
                )
                val chunk = imageRpc(readReq)
                if (chunk.error != 0) {
                    throw KtosException(
                        chunk.error,
                        "image read failed at offset=$offset: ${KtosUsb2Protocol.errnoName(chunk.error)}"
                    )
                }
                if (chunk.data.isEmpty()) break
                out.write(chunk.data)
                offset += chunk.data.size
                onProgress?.invoke(offset, totalSize)
            }
        } finally {
            try {
                val closeReq = KtosUsb2Protocol.encodeImageRequest(
                    op = KtosUsb2Protocol.IMAGE_OP_CLOSE,
                    session = sid
                )
                imageRpc(closeReq)
            } catch (_: Throwable) {
            }
        }
        return KtosImageResult(
            devicePath = openRep.devicePath.ifEmpty { devicePath },
            width = openRep.width,
            height = openRep.height,
            format = openRep.format,
            size = totalSize,
            sha256Hex = openRep.sha256Hex,
            bytes = out.toByteArray()
        )
    }

    /**
     * Upload a PNG/JPEG/BMP image (<= 16 MiB) or `.kcapp` package (<= 4 MiB) to KC908.
     */
    fun uploadImageOrApp(
        bytes: ByteArray,
        format: KtosImageFormat,
        fileName: String? = null,
        onProgress: ((bytesWritten: Int, totalBytes: Int) -> Unit)? = null
    ): KtosImageResult {
        val isApp = format == KtosImageFormat.KCAPP
        val maxLen = if (isApp) KtosUsb2Protocol.APP_MAX_BYTES else KtosUsb2Protocol.IMAGE_MAX_BYTES
        if (bytes.isEmpty() || bytes.size > maxLen) {
            throw KtosException(KtosUsb2Protocol.ERR_ERANGE, "File size ${bytes.size} out of range (1..$maxLen)")
        }
        val nameBytes = fileName?.toByteArray(Charsets.UTF_8)
        val beginReq = KtosUsb2Protocol.encodeImageRequest(
            op = if (isApp) KtosUsb2Protocol.IMAGE_OP_APP_UPLOAD else KtosUsb2Protocol.IMAGE_OP_UPLOAD,
            session = format.code,
            offset = bytes.size,
            count = nameBytes?.size ?: 0,
            payload = nameBytes
        )
        val beginRep = imageRpc(beginReq)
        if (beginRep.error != 0) {
            throw KtosException(beginRep.error, "Upload begin failed: ${KtosUsb2Protocol.errnoName(beginRep.error)}")
        }
        val sid = beginRep.session
        var offset = 0
        while (offset < bytes.size) {
            val chunk = minOf(KtosUsb2Protocol.IMAGE_WRITE_CHUNK, bytes.size - offset)
            val writeReq = KtosUsb2Protocol.encodeImageRequest(
                op = KtosUsb2Protocol.IMAGE_OP_WRITE,
                session = sid,
                offset = offset,
                count = chunk,
                payload = bytes,
                payloadOffset = offset,
                payloadLen = chunk
            )
            val wr = imageRpc(writeReq)
            if (wr.error != 0) {
                throw KtosException(wr.error, "Upload write failed at $offset: ${KtosUsb2Protocol.errnoName(wr.error)}")
            }
            offset += chunk
            onProgress?.invoke(offset, bytes.size)
        }
        val commitReq = KtosUsb2Protocol.encodeImageRequest(
            op = KtosUsb2Protocol.IMAGE_OP_COMMIT,
            session = sid
        )
        val committed = imageRpc(commitReq)
        if (committed.error != 0) {
            throw KtosException(committed.error, "Upload commit failed: ${KtosUsb2Protocol.errnoName(committed.error)}")
        }
        return KtosImageResult(
            devicePath = committed.devicePath,
            width = committed.width,
            height = committed.height,
            format = committed.format,
            size = committed.size,
            sha256Hex = committed.sha256Hex,
            bytes = ByteArray(0)
        )
    }

    fun removeImage(devicePath: String) {
        val pb = devicePath.toByteArray(Charsets.UTF_8)
        val rep = imageRpc(
            KtosUsb2Protocol.encodeImageRequest(
                op = KtosUsb2Protocol.IMAGE_OP_REMOVE,
                count = pb.size,
                payload = pb
            )
        )
        if (rep.error != 0) {
            throw KtosException(rep.error, "removeImage failed: ${KtosUsb2Protocol.errnoName(rep.error)}")
        }
    }

    fun removeApp(fileName: String) {
        val pb = fileName.toByteArray(Charsets.UTF_8)
        val rep = imageRpc(
            KtosUsb2Protocol.encodeImageRequest(
                op = KtosUsb2Protocol.IMAGE_OP_APP_REMOVE,
                count = pb.size,
                payload = pb
            )
        )
        if (rep.error != 0) {
            throw KtosException(rep.error, "removeApp failed: ${KtosUsb2Protocol.errnoName(rep.error)}")
        }
    }

    private fun imageRpc(req: ByteArray): KtosUsb2Protocol.ImageReply {
        val rep = transport.rpc(KtosUsb2Protocol.OP_IMAGE, req, timeoutMs = 30_000)
        checkRpcStatus(rep.status, "OP_IMAGE")
        return KtosUsb2Protocol.decodeImageReply(rep.payload)
    }

    // =========================================================================
    // 6. Dedicated Safe-Rate Raw IQ Streaming (EP3 Bulk IN, Concurrent w/ MCP!)
    // =========================================================================

    fun maxIqRateHz(mode: KtosIqMode, codec: KtosIqCodec): Int = KtosUsb2Codec.maxRateHz(mode, codec)

    fun iqStatus(): KtosIqStatus {
        val rep = transport.rpc(KtosUsb2Protocol.OP_IQ_STATUS)
        checkRpcStatus(rep.status, "OP_IQ_STATUS")
        return KtosUsb2Protocol.decodeIqStatus(rep.payload)
    }

    /**
     * MCP text command shortcut (`agent usb2_iq start/stop/tune/status ...`).
     */
    fun usb2IqMcp(subCommand: String): JSONObject = agentRaw("usb2_iq $subCommand")

    /**
     * Start continuous IQ streaming on EP3 IN with bandwidth safety enforcement and
     * automatic 1-second keepalive.
     */
    fun startIqStream(
        config: KtosIqConfig,
        onFrame: (KtosIqFrame) -> Unit,
        onError: (Throwable) -> Unit = {}
    ): KtosIqStatus {
        val maxRate = maxIqRateHz(config.mode, config.codec)
        if (config.mode != KtosIqMode.TAP || config.sampleRateHz > 0) {
            if (config.sampleRateHz < KtosUsb2Protocol.IQ_MIN_RATE_HZ ||
                (!config.clampRate && config.sampleRateHz > maxRate)
            ) {
                throw KtosRateLimitException(config.sampleRateHz, maxRate, config.mode, config.codec)
            }
        }
        synchronized(streamLock) {
            if (clientClosed.get() || !transport.isOpen) {
                throw KtosException(KtosUsb2Protocol.ERR_EIO, "USB2 client closed")
            }
            streamGen.incrementAndGet()
            stopScreenMirrorQuietlyLocked()
            stopIqStreamQuietlyLocked()
            resetIqStats()

            // Start EP3 async URB reader BEFORE OP_IQ_START so zero initial frames are lost.
            transport.startIqReader(
                onFrame = { frame ->
                    iqFrames.incrementAndGet()
                    iqSamples.addAndGet(frame.sampleCount.toLong())
                    iqWireBytes.addAndGet(frame.wireBytes.toLong())
                    iqRawBytes.addAndGet(frame.sampleCount.toLong() * 4L)
                    if (frame.seqGap > 0) iqSeqGaps.addAndGet(frame.seqGap)
                    if (frame.isRetuned) iqRetunes.incrementAndGet()
                    iqLastRmsDbfs = frame.rmsDbfs
                    iqLastCenterFreqHz = frame.centerFreqHz
                    onFrame(frame)
                },
                onError = { err ->
                    iqDecodeErrors.incrementAndGet()
                    onError(err)
                }
            )

            val payload = KtosUsb2Protocol.encodeIqConfig(config)
            val rep = try {
                transport.rpc(KtosUsb2Protocol.OP_IQ_START, payload)
            } catch (t: Throwable) {
                transport.stopIqReader()
                throw t
            }
            if (rep.status != 0) {
                transport.stopIqReader()
                val st = if (rep.payload.size >= KtosUsb2Protocol.IQ_STATUS_BYTES) {
                    KtosUsb2Protocol.decodeIqStatus(rep.payload)
                } else {
                    null
                }
                if (rep.status == KtosUsb2Protocol.ERR_ERANGE && st != null) {
                    throw KtosRateLimitException(config.sampleRateHz, st.maxRateHz, config.mode, config.codec)
                }
                checkRpcStatus(rep.status, "OP_IQ_START")
            }

            if (clientClosed.get() || !transport.isOpen) {
                transport.stopIqReader()
                try {
                    if (transport.isOpen) transport.rpc(KtosUsb2Protocol.OP_IQ_STOP)
                } catch (_: Throwable) {
                }
                throw KtosException(KtosUsb2Protocol.ERR_EIO, "USB2 client closed")
            }

            iqStartNs.set(System.nanoTime())
            iqActive.set(true)
            cachedSubMask = cachedSubMask or KtosUsb2Stream.IQ.bit
            try {
                startKeepalive()
            } catch (t: Throwable) {
                iqActive.set(false)
                cachedSubMask = cachedSubMask and KtosUsb2Stream.IQ.bit.inv()
                streamGen.incrementAndGet()
                transport.stopIqReader()
                try {
                    if (transport.isOpen) transport.rpc(KtosUsb2Protocol.OP_IQ_STOP)
                } catch (_: Throwable) {
                }
                throw t
            }
            return KtosUsb2Protocol.decodeIqStatus(rep.payload)
        }
    }

    /**
     * Live retune center frequency and/or RF gain while WIDEBAND or TEST IQ is streaming.
     * Gain-only updates do not even stop FPGA DMA!
     */
    fun tuneIq(
        centerFreqHz: Long? = null,
        attenuationDb: Int? = null,
        amplifier: Boolean? = null,
        ifGainDb: Int? = null
    ): KtosIqStatus {
        val payload = KtosUsb2Protocol.encodeIqTune(centerFreqHz, attenuationDb, amplifier, ifGainDb)
        val rep = transport.rpc(KtosUsb2Protocol.OP_IQ_TUNE, payload)
        checkRpcStatus(rep.status, "OP_IQ_TUNE")
        return KtosUsb2Protocol.decodeIqStatus(rep.payload)
    }

    /**
     * Cleanly stop IQ streaming, stop keepalive, send OP_IQ_STOP, and drain trailing EP3 packets.
     */
    fun stopIqStream(): KtosIqStatus {
        synchronized(streamLock) {
            streamGen.incrementAndGet()
            iqActive.set(false)
            cachedSubMask = cachedSubMask and KtosUsb2Stream.IQ.bit.inv()
            stopKeepaliveIfIdle()
            transport.stopIqReader()
            val rep = transport.rpc(KtosUsb2Protocol.OP_IQ_STOP)
            transport.drainIqPipe()
            checkRpcStatus(rep.status, "OP_IQ_STOP")
            return KtosUsb2Protocol.decodeIqStatus(rep.payload)
        }
    }

    // =========================================================================
    // 7. Live Screen Mirroring (EP3 Bulk IN) + Binary Touch & Virtual Keyboard
    // =========================================================================

    fun screenStatus(timeoutMs: Int = FAST_CTRL_TIMEOUT_MS): KtosScreenStatus {
        val rep = transport.rpc(KtosUsb2Protocol.OP_SCREEN_STATUS, timeoutMs = timeoutMs)
        checkRpcStatus(rep.status, "OP_SCREEN_STATUS")
        return KtosUsb2Protocol.decodeScreenStatus(rep.payload)
    }

    /**
     * Start continuous USB2 RGB565/RLE16 screen mirroring on EP3 IN with automatic 500ms
     * keepalive (via non-blocking OP_SCREEN_STATUS), automatic stream re-arm if the device
     * pauses mirroring across transient pauses, and automatic keyframe recovery if a chunk drops.
     *
     * Note: EP3 IN is shared with raw IQ streaming; any active IQ stream is cleanly stopped first.
     */
    fun startScreenMirror(
        config: KtosScreenConfig = KtosScreenConfig(),
        onFrame: (KtosScreenFrame) -> Unit,
        onError: (Throwable) -> Unit = {}
    ): KtosScreenStatus {
        synchronized(streamLock) {
            if (clientClosed.get() || !transport.isOpen) {
                throw KtosException(KtosUsb2Protocol.ERR_EIO, "USB2 client closed")
            }
            streamGen.incrementAndGet()
            stopIqStreamQuietlyLocked()
            stopScreenMirrorQuietlyLocked()
            resetScreenStats()
            lastScreenConfig = config

            // Start EP3 async reader BEFORE OP_SCREEN_START so the initial keyframe is never missed.
            transport.startScreenReader(
                onFrame = { frame ->
                    screenFrames.incrementAndGet()
                    if (frame.isKeyframe) screenKeyframes.incrementAndGet()
                    screenWireBytes.addAndGet(frame.wireBytes.toLong())
                    screenRawBytes.addAndGet(frame.rawBytes.toLong())
                    if (frame.seqGap > 0L) screenSeqGaps.addAndGet(frame.seqGap)
                    screenLastDecodeUs = frame.decodeUs
                    val nowNs = System.nanoTime()
                    screenLastFrameNs = nowNs
                    if (screenWinStartNs == 0L) {
                        screenWinStartNs = nowNs
                        screenWinFrames = 1L
                        screenWinBytes = frame.wireBytes.toLong()
                    } else {
                        screenWinFrames++
                        screenWinBytes += frame.wireBytes.toLong()
                        val dtNs = nowNs - screenWinStartNs
                        if (dtNs >= 500_000_000L) {
                            val dtSec = dtNs / 1e9
                            screenInstFps = screenWinFrames / dtSec
                            screenInstWireMbps = screenWinBytes / dtSec / 1e6
                            screenWinStartNs = nowNs
                            screenWinFrames = 0L
                            screenWinBytes = 0L
                        }
                    }
                    onFrame(frame)
                },
                onError = { err ->
                    screenDecodeErrors.incrementAndGet()
                    onError(err)
                },
                onDroppedChunk = {
                    screenDroppedChunks.incrementAndGet()
                },
                onNeedKeyframe = {
                    scheduleKeyframeRequest()
                }
            )

            val payload = KtosUsb2Protocol.encodeScreenConfig(config)
            val rep = try {
                transport.rpc(KtosUsb2Protocol.OP_SCREEN_START, payload)
            } catch (t: Throwable) {
                transport.stopScreenReader()
                throw t
            }
            if (rep.status != 0) {
                transport.stopScreenReader()
                checkRpcStatus(rep.status, "OP_SCREEN_START")
            }

            if (clientClosed.get() || !transport.isOpen) {
                transport.stopScreenReader()
                try {
                    if (transport.isOpen) transport.rpc(KtosUsb2Protocol.OP_SCREEN_STOP)
                } catch (_: Throwable) {
                }
                throw KtosException(KtosUsb2Protocol.ERR_EIO, "USB2 client closed")
            }

            screenStartNs.set(System.nanoTime())
            screenActive.set(true)
            cachedSubMask = cachedSubMask or KtosUsb2Stream.SCREEN.bit
            try {
                startKeepalive()
            } catch (t: Throwable) {
                screenActive.set(false)
                cachedSubMask = cachedSubMask and KtosUsb2Stream.SCREEN.bit.inv()
                streamGen.incrementAndGet()
                transport.stopScreenReader()
                try {
                    if (transport.isOpen) transport.rpc(KtosUsb2Protocol.OP_SCREEN_STOP)
                } catch (_: Throwable) {
                }
                throw t
            }
            return KtosUsb2Protocol.decodeScreenStatus(rep.payload)
        }
    }

    /**
     * Force KC908 to immediately publish a full-screen keyframe.
     */
    fun requestScreenKeyframe(): KtosScreenStatus {
        val rep = transport.rpc(KtosUsb2Protocol.OP_SCREEN_KEYFRAME, timeoutMs = FAST_CTRL_TIMEOUT_MS)
        checkRpcStatus(rep.status, "OP_SCREEN_KEYFRAME")
        return KtosUsb2Protocol.decodeScreenStatus(rep.payload)
    }

    /**
     * Cleanly stop screen mirroring, release any stuck touch/PTT on device, and drain EP3.
     */
    fun stopScreenMirror(): KtosScreenStatus {
        synchronized(streamLock) {
            streamGen.incrementAndGet()
            screenActive.set(false)
            cachedSubMask = cachedSubMask and KtosUsb2Stream.SCREEN.bit.inv()
            stopKeepaliveIfIdle()
            transport.stopScreenReader()
            val rep = transport.rpc(KtosUsb2Protocol.OP_SCREEN_STOP)
            transport.drainIqPipe()
            checkRpcStatus(rep.status, "OP_SCREEN_STOP")
            return KtosUsb2Protocol.decodeScreenStatus(rep.payload)
        }
    }

    fun screenStreamStats(): KtosScreenStreamStats {
        val nowNs = System.nanoTime()
        val start = screenStartNs.get()
        val elapsedSec = if (start > 0L) ((nowNs - start) / 1e9).coerceAtLeast(1e-6) else 1e-6
        val frames = screenFrames.get()
        val wire = screenWireBytes.get()
        val raw = screenRawBytes.get()
        val lastNs = screenLastFrameNs
        val recentFps = when {
            lastNs > 0L && nowNs - lastNs > 1_500_000_000L -> 0.0
            screenInstFps > 0.0 -> screenInstFps
            else -> frames / elapsedSec
        }
        val recentMbps = when {
            lastNs > 0L && nowNs - lastNs > 1_500_000_000L -> 0.0
            screenInstFps > 0.0 -> screenInstWireMbps
            else -> wire / elapsedSec / 1e6
        }
        return KtosScreenStreamStats(
            frames = frames,
            keyframes = screenKeyframes.get(),
            droppedChunks = screenDroppedChunks.get(),
            seqGaps = screenSeqGaps.get(),
            decodeErrors = screenDecodeErrors.get(),
            wireBytes = wire,
            rawBytes = raw,
            fps = recentFps,
            wireMbps = recentMbps,
            compressionRatio = if (wire > 0L) raw.toDouble() / wire.toDouble() else 1.0,
            lastDecodeUs = screenLastDecodeUs
        )
    }

    /**
     * Inject a fast binary LVGL pointer/touch event via `OP_TOUCH_INPUT (0x34)`.
     * Returns `true` if handled by an interactive widget, `false` if coordinates hit an empty area
     * (`-EAGAIN`), and throws on gate-closed or I/O errors.
     */
    fun sendTouch(x: Int, y: Int, action: KtosTouchAction = KtosTouchAction.CLICK): Boolean {
        val payload = KtosUsb2Protocol.encodeTouchEvent(x, y, action)
        val rep = transport.rpc(KtosUsb2Protocol.OP_TOUCH_INPUT, payload, timeoutMs = FAST_CTRL_TIMEOUT_MS)
        if (rep.status == 0) return true
        if (rep.status == KtosUsb2Protocol.ERR_EAGAIN) return false
        checkRpcStatus(rep.status, "OP_TOUCH_INPUT")
        return false
    }

    fun sendTouchClick(x: Int, y: Int): Boolean = sendTouch(x, y, KtosTouchAction.CLICK)
    fun sendTouchDown(x: Int, y: Int): Boolean = sendTouch(x, y, KtosTouchAction.DOWN)
    fun sendTouchMove(x: Int, y: Int): Boolean = sendTouch(x, y, KtosTouchAction.MOVE)
    fun sendTouchUp(x: Int, y: Int): Boolean = sendTouch(x, y, KtosTouchAction.UP)

    /**
     * Inject any physical front-panel key, SHIFT combo, long press, accelerated repeat,
     * rotary encoder turn, or PTT edge via `OP_KEY_INPUT (0x35)`.
     */
    fun sendKey(
        action: KtosKeyAction,
        code: Int,
        delta: Int = 0,
        shift: Boolean = false
    ) {
        val payload = KtosUsb2Protocol.encodeKeyEvent(action, code, delta, shift)
        val rep = transport.rpc(KtosUsb2Protocol.OP_KEY_INPUT, payload, timeoutMs = FAST_CTRL_TIMEOUT_MS)
        checkRpcStatus(rep.status, "OP_KEY_INPUT")
    }

    fun sendKeyTap(code: Int, shift: Boolean = false) =
        sendKey(KtosKeyAction.TAP, code, 0, shift)

    fun sendKeyLong(code: Int, shift: Boolean = false) =
        sendKey(KtosKeyAction.LONG, code, 0, shift)

    fun sendKeyRepeat(code: Int, repeatCount: Int, shift: Boolean = false) =
        sendKey(KtosKeyAction.REPEAT, code, repeatCount.coerceIn(0, 30), shift)

    fun sendKeyRaw(rawCode: Int, repeatCount: Int = 0) =
        sendKey(KtosKeyAction.RAW, rawCode, repeatCount.coerceIn(0, 30), false)

    fun sendKnob(knobId: Int, delta: Int) {
        val clamped = delta.coerceIn(-1000, 1000)
        if (clamped == 0) return
        sendKey(KtosKeyAction.KNOB, knobId, clamped, false)
    }

    fun sendPtt(pressed: Boolean) =
        sendKey(KtosKeyAction.PTT, 0, if (pressed) 1 else 0, false)

    // =========================================================================
    // 9. USB2 Operating Mode, Unified Subscriptions & Bandwidth Monitoring
    //    (KTOS V1.7.0+ — Issues #70 & #58)
    // =========================================================================

    /** Register a callback for incoming EP3 `'KTL1'` telemetry / spectrum / receiver / event frames. */
    fun setTelemetryListener(
        onFrame: ((KtosUsb2TelemFrame) -> Unit)?,
        onError: ((Throwable) -> Unit)? = null
    ) {
        telemListener = onFrame
        telemErrorListener = onError
        synchronized(streamLock) {
            if (onFrame != null && (cachedSubMask and TELEM_EP3_MASK) != 0 &&
                !clientClosed.get() && transport.isOpen
            ) {
                ensureTelemReaderAttachedLocked()
            }
        }
    }

    /** Register a callback for asynchronous `'KTL1'` `STREAM_EVENTS` alerts (BW warning / mode change / escape). */
    fun setEventListener(onEvent: ((KtosUsb2Event) -> Unit)?) {
        eventListener = onEvent
    }

    /** Register a callback invoked when KC908 switches USB2 operating mode asynchronously (e.g. hardware F5 escape). */
    fun setModeChangedListener(onChanged: ((KtosUsb2ModeStatus) -> Unit)?) {
        modeChangedListener = onChanged
    }

    fun usb2ModeMcp(subCommand: String): JSONObject = agentRaw("usb2_mode $subCommand")
    fun usb2SubMcp(subCommand: String): JSONObject = agentRaw("usb2_sub $subCommand")
    fun usb2BwMcp(): JSONObject = agentRaw("usb2_bw")

    fun getUsb2Mode(timeoutMs: Int = FAST_CTRL_TIMEOUT_MS): KtosUsb2ModeStatus {
        val rep = transport.rpc(KtosUsb2Protocol.OP_MODE_GET, timeoutMs = timeoutMs)
        checkRpcStatus(rep.status, "OP_MODE_GET")
        val st = KtosUsb2Protocol.decodeModeStatus(rep.payload)
        val prevMode = cachedUsb2Mode
        subscriptionsSupportedCached = true
        pureDataSupportedCached = true
        cachedUsb2Mode = st.mode
        cachedModeFlags = st.flags
        cachedModeEpoch = st.modeEpoch
        cachedSubMask = st.activeMask
        if (st.mode == KtosUsb2Mode.PURE_DATA) {
            escapeNotified.set(false)
        } else if (st.localEscaped && prevMode != KtosUsb2Mode.PURE_DATA) {
            escapeNotified.set(true)
        }
        return st
    }

    /**
     * Switch KC908 between [KtosUsb2Mode.SCREEN_MIRROR] (default, local UI interactive) and
     * [KtosUsb2Mode.PURE_DATA] (fullscreen Pure Data lock on KC908 LCD, full RF/IQ/MCP access).
     */
    fun setUsb2Mode(
        mode: KtosUsb2Mode,
        keepBgSubs: Boolean = true,
        timeoutMs: Int = KtosUsb2Transport.DEFAULT_CTRL_TIMEOUT_MS
    ): KtosUsb2ModeStatus {
        synchronized(streamLock) {
            if (clientClosed.get() || !transport.isOpen) {
                throw KtosException(KtosUsb2Protocol.ERR_EIO, "USB2 client closed")
            }
            streamGen.incrementAndGet()
            if (mode == KtosUsb2Mode.PURE_DATA) {
                if (screenActive.getAndSet(false)) {
                    transport.stopScreenReader()
                }
            } else {
                if (iqActive.getAndSet(false)) {
                    transport.stopIqReader()
                }
                transport.stopDemodReader()
            }
            val payload = KtosUsb2Protocol.encodeModeReq(mode, keepBgSubs)
            val rep = transport.rpc(KtosUsb2Protocol.OP_MODE_SET, payload, timeoutMs = timeoutMs)
            checkRpcStatus(rep.status, "OP_MODE_SET")
            val st = KtosUsb2Protocol.decodeModeStatus(rep.payload)
            subscriptionsSupportedCached = true
            pureDataSupportedCached = true
            cachedUsb2Mode = st.mode
            cachedModeFlags = st.flags
            cachedModeEpoch = st.modeEpoch
            cachedSubMask = st.activeMask
            if (st.mode == KtosUsb2Mode.PURE_DATA || !st.localEscaped) {
                escapeNotified.set(false)
            }
            snapshotLiveModeEventBaselineLocked()
            if ((st.activeMask and TELEM_EP3_MASK) == 0) {
                transport.stopTelemReader()
            } else {
                ensureTelemReaderAttachedLocked()
            }
            if (needsKeepalive()) {
                startKeepalive()
            } else {
                stopKeepaliveIfIdle()
            }
            return st
        }
    }

    /**
     * Ensure KC908 is in [mode] if the connected firmware advertises Pure Data support;
     * returns `null` as a clean no-op on pre-V1.7.0 firmware.
     */
    fun ensureUsb2Mode(
        mode: KtosUsb2Mode,
        keepBgSubs: Boolean = true
    ): KtosUsb2ModeStatus? {
        if (!pureDataSupportedCached) return null
        val cur = getUsb2Mode()
        if (cur.mode == mode && !cur.localEscaped) {
            if (needsKeepalive()) startKeepalive()
            return cur
        }
        return setUsb2Mode(mode, keepBgSubs)
    }

    /**
     * Subscribe to any KC908 USB2 stream via `OP_SUB_SET (0x52)`.
     * Automatically attaches the unified EP3 `'KTL1'` reader and 500ms keepalive for telemetry streams.
     */
    fun subscribe(
        config: KtosUsb2SubConfig,
        timeoutMs: Int = KtosUsb2Transport.DEFAULT_CTRL_TIMEOUT_MS
    ): KtosUsb2SubStatus {
        synchronized(streamLock) {
            if (clientClosed.get() || !transport.isOpen) {
                throw KtosException(KtosUsb2Protocol.ERR_EIO, "USB2 client closed")
            }
            val isTelem = (config.stream.bit and TELEM_EP3_MASK) != 0
            val hadTelem = (cachedSubMask and TELEM_EP3_MASK) != 0
            if (config.stream == KtosUsb2Stream.EVENTS) {
                // Capture current device last_event.event_seq BEFORE enabling EVENTS drain so
                // historical EVT_MODE_CHANGED entries still sitting in firmware's FIFO queue
                // cannot corrupt cachedUsb2Mode or fire spurious escape callbacks.
                snapshotLiveModeEventBaselineLocked()
            }
            if (isTelem) {
                ensureTelemReaderAttachedLocked()
            }
            val req = KtosUsb2Protocol.encodeSubReq(KtosUsb2SubAction.SUBSCRIBE, config)
            val rep = try {
                transport.rpc(KtosUsb2Protocol.OP_SUB_SET, req, timeoutMs = timeoutMs)
            } catch (t: Throwable) {
                if (isTelem && !hadTelem) transport.stopTelemReader()
                throw t
            }
            if (rep.status != 0) {
                if (isTelem && !hadTelem) transport.stopTelemReader()
                checkRpcStatus(rep.status, "OP_SUB_SET(${config.stream.wireName})")
            }
            val st = KtosUsb2Protocol.decodeSubStatus(rep.payload)
            subscriptionsSupportedCached = true
            cachedUsb2Mode = st.mode
            cachedModeFlags = st.modeFlags
            cachedSubMask = st.activeMask
            if (st.mode == KtosUsb2Mode.PURE_DATA) {
                escapeNotified.set(false)
            }
            if (needsKeepalive()) {
                startKeepalive()
            }
            return st
        }
    }

    fun subscribeBaro(rateHz: Int = 1): KtosUsb2SubStatus =
        subscribe(KtosUsb2SubConfig(KtosUsb2Stream.BARO, rateHz = rateHz))

    fun subscribeAttitude(rateHz: Int = 10): KtosUsb2SubStatus =
        subscribe(KtosUsb2SubConfig(KtosUsb2Stream.ATTITUDE, rateHz = rateHz))

    fun subscribeGps(rateHz: Int = 1): KtosUsb2SubStatus =
        subscribe(KtosUsb2SubConfig(KtosUsb2Stream.GPS, rateHz = rateHz))

    fun subscribePower(rateHz: Int = 1): KtosUsb2SubStatus =
        subscribe(KtosUsb2SubConfig(KtosUsb2Stream.POWER, rateHz = rateHz))

    fun subscribeEvents(minIntervalMs: Int = 500): KtosUsb2SubStatus =
        subscribe(KtosUsb2SubConfig(KtosUsb2Stream.EVENTS, rateHz = minIntervalMs))

    fun subscribeSpectrum(
        rateHz: Int = 10,
        centerFreqHz: Long = 0L,
        spanHz: Int = 0,
        bins: Int = 256,
        port: Int = 0,
        attenuationDb: Int = 0,
        amplifier: Boolean = false,
        ifGainDb: Int = 20
    ): KtosUsb2SubStatus = subscribe(
        KtosUsb2SubConfig(
            stream = KtosUsb2Stream.SPECTRUM,
            rateHz = rateHz,
            freqHz = centerFreqHz,
            param0 = spanHz,
            param1 = bins,
            param2 = port,
            param3 = KtosUsb2SubConfig.packRfGain(attenuationDb, amplifier, ifGainDb)
        )
    )

    fun subscribeReceiver(
        rateHz: Int = 10,
        centerFreqHz: Long = 0L,
        spanHz: Int = 0,
        port: Int = 0,
        attenuationDb: Int = 0,
        amplifier: Boolean = false,
        ifGainDb: Int = 20
    ): KtosUsb2SubStatus = subscribe(
        KtosUsb2SubConfig(
            stream = KtosUsb2Stream.RECEIVER,
            rateHz = rateHz,
            freqHz = centerFreqHz,
            param0 = spanHz,
            param2 = port,
            param3 = KtosUsb2SubConfig.packRfGain(attenuationDb, amplifier, ifGainDb)
        )
    )

    fun unsubscribe(
        stream: KtosUsb2Stream,
        timeoutMs: Int = FAST_CTRL_TIMEOUT_MS
    ): KtosUsb2SubStatus {
        synchronized(streamLock) {
            if (stream == KtosUsb2Stream.SCREEN) {
                streamGen.incrementAndGet()
                screenActive.set(false)
                transport.stopScreenReader()
            } else if (stream == KtosUsb2Stream.IQ) {
                streamGen.incrementAndGet()
                iqActive.set(false)
                transport.stopIqReader()
            } else if (stream == KtosUsb2Stream.DEMOD) {
                transport.stopDemodReader()
            }
            val req = KtosUsb2Protocol.encodeSubReq(KtosUsb2SubAction.UNSUBSCRIBE, stream)
            val rep = transport.rpc(KtosUsb2Protocol.OP_SUB_SET, req, timeoutMs = timeoutMs)
            checkRpcStatus(rep.status, "OP_SUB_SET(unsub ${stream.wireName})")
            val st = KtosUsb2Protocol.decodeSubStatus(rep.payload)
            subscriptionsSupportedCached = true
            cachedUsb2Mode = st.mode
            cachedModeFlags = st.modeFlags
            cachedSubMask = st.activeMask
            if ((st.activeMask and TELEM_EP3_MASK) == 0) {
                transport.stopTelemReader()
            }
            if (!needsKeepalive()) {
                stopKeepaliveIfIdle()
            }
            return st
        }
    }

    fun clearSubscriptions(timeoutMs: Int = FAST_CTRL_TIMEOUT_MS): KtosUsb2SubStatus {
        synchronized(streamLock) {
            streamGen.incrementAndGet()
            iqActive.set(false)
            screenActive.set(false)
            cachedSubMask = 0
            transport.stopAllEp3Readers()
            val req = KtosUsb2Protocol.encodeSubReq(KtosUsb2SubAction.CLEAR_ALL)
            val rep = transport.rpc(KtosUsb2Protocol.OP_SUB_SET, req, timeoutMs = timeoutMs)
            transport.drainIqPipe()
            checkRpcStatus(rep.status, "OP_SUB_SET(clear_all)")
            val st = KtosUsb2Protocol.decodeSubStatus(rep.payload)
            subscriptionsSupportedCached = true
            cachedUsb2Mode = st.mode
            cachedModeFlags = st.modeFlags
            cachedSubMask = st.activeMask
            if (!needsKeepalive()) {
                stopKeepaliveIfIdle()
            }
            return st
        }
    }

    fun subscriptionStatus(timeoutMs: Int = FAST_CTRL_TIMEOUT_MS): KtosUsb2SubStatus {
        val rep = transport.rpc(KtosUsb2Protocol.OP_SUB_STATUS, timeoutMs = timeoutMs)
        checkRpcStatus(rep.status, "OP_SUB_STATUS")
        val st = KtosUsb2Protocol.decodeSubStatus(rep.payload)
        subscriptionsSupportedCached = true
        cachedUsb2Mode = st.mode
        cachedModeFlags = st.modeFlags
        cachedSubMask = st.activeMask
        if (st.mode == KtosUsb2Mode.PURE_DATA) {
            escapeNotified.set(false)
        }
        return st
    }

    fun pollSubscription(
        stream: KtosUsb2Stream,
        timeoutMs: Int = FAST_CTRL_TIMEOUT_MS
    ): KtosUsb2SubPollResult {
        val req = KtosUsb2Protocol.encodeSubPollReq(stream)
        val rep = transport.rpc(KtosUsb2Protocol.OP_SUB_POLL, req, timeoutMs = timeoutMs)
        checkRpcStatus(rep.status, "OP_SUB_POLL(${stream.wireName})")
        return KtosUsb2Protocol.decodeSubPollReply(rep.payload)
    }

    fun bandwidthStatus(timeoutMs: Int = FAST_CTRL_TIMEOUT_MS): KtosUsb2BwStatus {
        val rep = transport.rpc(KtosUsb2Protocol.OP_BW_STATUS, timeoutMs = timeoutMs)
        checkRpcStatus(rep.status, "OP_BW_STATUS")
        return KtosUsb2Protocol.decodeBwStatus(rep.payload)
    }

    fun telemStreamStats(): KtosUsb2TelemStats = KtosUsb2TelemStats(
        frames = telemFrames.get(),
        seqGaps = telemSeqGaps.get(),
        decodeErrors = telemDecodeErrors.get(),
        wireBytes = telemWireBytes.get(),
        lastTimestampUs = telemLastTimestampUs.get(),
        perStreamCounts = LongArray(KtosUsb2Protocol.STREAM_COUNT) { i -> telemPerStreamCounts[i].get() }
    )

    fun resetTelemStats() {
        telemFrames.set(0L)
        telemSeqGaps.set(0L)
        telemDecodeErrors.set(0L)
        telemWireBytes.set(0L)
        telemLastTimestampUs.set(0L)
        for (c in telemPerStreamCounts) c.set(0L)
    }

    private fun ensureTelemReaderAttachedLocked() {
        transport.startTelemReader(
            onFrame = { frame -> handleTelemFrame(frame) },
            onError = { err ->
                telemDecodeErrors.incrementAndGet()
                telemErrorListener?.invoke(err)
            }
        )
    }

    private fun snapshotLiveModeEventBaselineLocked() {
        try {
            val polled = pollSubscription(KtosUsb2Stream.EVENTS, timeoutMs = FAST_CTRL_TIMEOUT_MS)
            val ev = polled.event
            if (polled.valid && ev != null && ev.eventSeq > minLiveModeEventSeq &&
                !(ev.eventType == KtosUsb2EventType.MODE_CHANGED && ev.isLocalEscape &&
                    cachedUsb2Mode == KtosUsb2Mode.PURE_DATA)
            ) {
                minLiveModeEventSeq = ev.eventSeq
            }
        } catch (_: Throwable) {
            // Older firmware or test stub without OP_SUB_POLL(EVENTS): leave baseline unchanged.
        }
    }

    private fun handleTelemFrame(frame: KtosUsb2TelemFrame) {
        telemFrames.incrementAndGet()
        telemWireBytes.addAndGet(frame.wireBytes.toLong())
        if (frame.seqGap > 0L) telemSeqGaps.addAndGet(frame.seqGap)
        telemLastTimestampUs.set(frame.timestampUs)
        val sid = frame.stream.id
        if (sid in telemPerStreamCounts.indices) {
            telemPerStreamCounts[sid].incrementAndGet()
        }
        val ev = frame.event
        if (ev != null) {
            if (ev.eventType == KtosUsb2EventType.MODE_CHANGED) {
                val isStaleReplay = ev.eventSeq > 0L && ev.eventSeq <= minLiveModeEventSeq
                if (!isStaleReplay) {
                    val prevMode = cachedUsb2Mode
                    cachedUsb2Mode = ev.mode
                    if (ev.mode == KtosUsb2Mode.PURE_DATA) {
                        escapeNotified.set(false)
                    } else if (ev.isLocalEscape) {
                        cachedModeFlags = KtosUsb2Protocol.MODE_FLAG_LOCAL_ESCAPED
                        cachedSubMask = cachedSubMask and KtosUsb2Protocol.SCREEN_MIRROR_ALLOWED_MASK
                        iqActive.set(false)
                        transport.stopIqReader()
                        transport.stopDemodReader()
                    }
                    if (prevMode != ev.mode || ev.isLocalEscape) {
                        notifyModeChangedDedup(
                            KtosUsb2ModeStatus(
                                version = KtosUsb2Protocol.CTRL_VERSION,
                                mode = ev.mode,
                                flags = if (ev.isLocalEscape) KtosUsb2Protocol.MODE_FLAG_LOCAL_ESCAPED else cachedModeFlags,
                                activeMask = cachedSubMask,
                                allowedMask = if (ev.mode == KtosUsb2Mode.PURE_DATA) {
                                    KtosUsb2Protocol.PURE_DATA_ALLOWED_MASK
                                } else {
                                    KtosUsb2Protocol.SCREEN_MIRROR_ALLOWED_MASK
                                },
                                conflictRejects = 0,
                                modeEpoch = cachedModeEpoch,
                                lastError = 0
                            ),
                            isEscape = ev.isLocalEscape
                        )
                    }
                }
            }
            eventListener?.invoke(ev)
        }
        telemListener?.invoke(frame)
    }

    private fun notifyModeChangedDedup(status: KtosUsb2ModeStatus, isEscape: Boolean) {
        if (isEscape && !escapeNotified.compareAndSet(false, true)) return
        modeChangedListener?.invoke(status)
    }

    private fun needsKeepalive(): Boolean =
        screenActive.get() ||
            iqActive.get() ||
            cachedUsb2Mode == KtosUsb2Mode.PURE_DATA ||
            (cachedSubMask and TELEM_EP3_MASK) != 0

    // =========================================================================
    // 8. USB2 Shared Network Relay Bridge (Works Without FN3 Remote Gate!)
    // =========================================================================

    /**
     * Query KC908's USB2 shared-network relay status (`OP_NET_STATUS`, 0x45).
     * Works even when KC908 Remote Mode FN3 is closed.
     */
    fun netStatus(timeoutMs: Int = FAST_CTRL_TIMEOUT_MS): KtosNetBridgeStatus {
        val rep = transport.rpc(KtosUsb2Protocol.OP_NET_STATUS, timeoutMs = timeoutMs)
        checkRpcStatus(rep.status, "OP_NET_STATUS")
        return KtosUsb2Protocol.decodeNetStatus(rep.payload)
    }

    /**
     * Start sharing Android's internet connection with KC908 over USB 2.0 (`OP_NET_*`).
     *
     * By default [KtosNetBridgeConfig.allowAnyHost] is `true`, letting KC908 perform firmware
     * updates, diagnostic log uploads, or arbitrary HTTP(S) requests via Android's normal DNS and
     * network stack with full streaming flow control. Works independently of FN3 remote mode and
     * concurrently with Screen Mirror / IQ / MCP.
     */
    fun startNetworkBridge(config: KtosNetBridgeConfig = KtosNetBridgeConfig()): KtosUsb2NetBridge {
        synchronized(netBridgeLock) {
            if (clientClosed.get() || !transport.isOpen) {
                throw KtosException(KtosUsb2Protocol.ERR_EIO, "USB2 client closed")
            }
            stopNetworkBridgeLocked()
            val bridge = KtosUsb2NetBridge(transport, config)
            bridge.start()
            netBridge = bridge
            return bridge
        }
    }

    fun stopNetworkBridge() {
        val current = netBridge
        if (current != null && current.isOnInternalThread()) {
            current.requestStopAsync()
            return
        }
        synchronized(netBridgeLock) {
            stopNetworkBridgeLocked()
        }
    }

    private fun stopNetworkBridgeLocked() {
        val bridge = netBridge
        netBridge = null
        bridge?.stop()
    }

    fun netBridgeStats(): KtosNetBridgeStats? = netBridge?.stats()

    private fun resetScreenStats() {
        screenStartNs.set(0L)
        screenFrames.set(0L)
        screenKeyframes.set(0L)
        screenDroppedChunks.set(0L)
        screenSeqGaps.set(0L)
        screenDecodeErrors.set(0L)
        screenWireBytes.set(0L)
        screenRawBytes.set(0L)
        screenLastKeyframeReqMs.set(0L)
        screenLastDecodeUs = 0L
        screenWinStartNs = 0L
        screenWinFrames = 0L
        screenWinBytes = 0L
        screenInstFps = 0.0
        screenInstWireMbps = 0.0
        screenLastFrameNs = 0L
    }

    private fun scheduleKeyframeRequest() {
        val now = System.currentTimeMillis()
        val prev = screenLastKeyframeReqMs.get()
        if (now - prev < 400L) return
        if (!screenLastKeyframeReqMs.compareAndSet(prev, now)) return
        if (clientClosed.get() || !screenActive.get() || !transport.isOpen) return
        try {
            keepaliveExec.execute {
                if (!clientClosed.get() && screenActive.get() && transport.isOpen) {
                    try {
                        transport.rpc(KtosUsb2Protocol.OP_SCREEN_KEYFRAME, timeoutMs = FAST_CTRL_TIMEOUT_MS)
                    } catch (_: Throwable) {
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    fun iqStreamStats(): KtosIqStreamStats {
        val start = iqStartNs.get()
        val elapsedSec = if (start > 0L) ((System.nanoTime() - start) / 1e9).coerceAtLeast(1e-6) else 1e-6
        val samples = iqSamples.get()
        val wire = iqWireBytes.get()
        val raw = iqRawBytes.get()
        return KtosIqStreamStats(
            frames = iqFrames.get(),
            samples = samples,
            wireBytes = wire,
            rawBytes = raw,
            seqGaps = iqSeqGaps.get(),
            decodeErrors = iqDecodeErrors.get(),
            retuneEvents = iqRetunes.get(),
            sampleRateMsps = samples / elapsedSec / 1e6,
            wireMbps = wire / elapsedSec / 1e6,
            compressionRatio = if (wire > 0L) raw.toDouble() / wire.toDouble() else 1.0,
            lastRmsDbfs = iqLastRmsDbfs,
            lastCenterFreqHz = iqLastCenterFreqHz
        )
    }

    private fun resetIqStats() {
        iqStartNs.set(0L)
        iqFrames.set(0L)
        iqSamples.set(0L)
        iqWireBytes.set(0L)
        iqRawBytes.set(0L)
        iqSeqGaps.set(0L)
        iqDecodeErrors.set(0L)
        iqRetunes.set(0L)
        iqLastRmsDbfs = -120.0
        iqLastCenterFreqHz = 0L
    }

    private fun startKeepalive() {
        synchronized(keepaliveLock) {
            if (clientClosed.get() || keepaliveExec.isShutdown) {
                throw KtosException(KtosUsb2Protocol.ERR_EIO, "USB2 client closed")
            }
            if (keepaliveTask != null && !keepaliveTask!!.isCancelled) return
            keepaliveTask = keepaliveExec.scheduleAtFixedRate({
                runKeepaliveTick()
            }, SCREEN_KEEPALIVE_INTERVAL_MS, SCREEN_KEEPALIVE_INTERVAL_MS, TimeUnit.MILLISECONDS)
        }
    }

    internal fun runKeepaliveTick() {
        if (clientClosed.get() || !transport.isOpen) return
        val gen = streamGen.get()
        val wantScreen = screenActive.get()
        val wantIq = iqActive.get()
        if (!needsKeepalive()) return
        try {
            if (subscriptionsSupportedCached) {
                // Non-blocking 64-byte SHM/state read: refreshes the 3s device watchdog for
                // PURE_DATA, telemetry subscriptions, IQ, and Screen Mirror simultaneously.
                val prevMode = cachedUsb2Mode
                val prevFlags = cachedModeFlags
                val sub = subscriptionStatus(timeoutMs = FAST_CTRL_TIMEOUT_MS)
                val escapedNow = (prevMode == KtosUsb2Mode.PURE_DATA && sub.mode == KtosUsb2Mode.SCREEN_MIRROR) ||
                    (sub.localEscaped && (prevFlags and KtosUsb2Protocol.MODE_FLAG_LOCAL_ESCAPED) == 0 && !escapeNotified.get())
                if (escapedNow) {
                    synchronized(streamLock) {
                        if (iqActive.getAndSet(false)) {
                            transport.stopIqReader()
                        }
                        transport.stopDemodReader()
                        if ((sub.activeMask and TELEM_EP3_MASK) == 0) {
                            transport.stopTelemReader()
                        }
                        stopKeepaliveIfIdle()
                    }
                    notifyModeChangedDedup(
                        KtosUsb2ModeStatus(
                            version = sub.version,
                            mode = sub.mode,
                            flags = sub.modeFlags,
                            activeMask = sub.activeMask,
                            allowedMask = sub.allowedMask,
                            conflictRejects = sub.conflictRejects,
                            modeEpoch = cachedModeEpoch,
                            lastError = sub.lastError
                        ),
                        isEscape = sub.localEscaped
                    )
                    return
                }
                if (wantScreen && !wantIq &&
                    sub.mode == KtosUsb2Mode.SCREEN_MIRROR &&
                    !sub.isSubscribed(KtosUsb2Stream.SCREEN) &&
                    screenActive.get() && streamGen.get() == gen
                ) {
                    synchronized(streamLock) {
                        if (!clientClosed.get() && transport.isOpen &&
                            screenActive.get() && !iqActive.get() &&
                            cachedUsb2Mode == KtosUsb2Mode.SCREEN_MIRROR &&
                            streamGen.get() == gen
                        ) {
                            val cfg = KtosUsb2Protocol.encodeScreenConfig(lastScreenConfig)
                            transport.rpc(KtosUsb2Protocol.OP_SCREEN_START, cfg, timeoutMs = FAST_CTRL_TIMEOUT_MS)
                            cachedSubMask = cachedSubMask or KtosUsb2Stream.SCREEN.bit
                        }
                    }
                }
                if (!needsKeepalive()) {
                    stopKeepaliveIfIdle()
                }
            } else if (wantScreen && !wantIq) {
                // Pre-V1.7.0 firmware fallback: non-blocking OP_SCREEN_STATUS.
                val st = screenStatus(timeoutMs = FAST_CTRL_TIMEOUT_MS)
                if (!st.active && screenActive.get() && streamGen.get() == gen) {
                    synchronized(streamLock) {
                        if (!clientClosed.get() && transport.isOpen &&
                            screenActive.get() && !iqActive.get() && streamGen.get() == gen
                        ) {
                            val cfg = KtosUsb2Protocol.encodeScreenConfig(lastScreenConfig)
                            transport.rpc(KtosUsb2Protocol.OP_SCREEN_START, cfg, timeoutMs = FAST_CTRL_TIMEOUT_MS)
                        }
                    }
                }
            } else {
                val info = ping(timeoutMs = FAST_CTRL_TIMEOUT_MS)
                if (!info.enabled) {
                    // Remote FN3 USB2 gate was closed on the instrument panel.
                    abortStreamsFromKeepalive(gen)
                }
            }
        } catch (_: KtosGateClosedException) {
            abortStreamsFromKeepalive(gen)
        } catch (_: Throwable) {
        }
    }

    private fun abortStreamsFromKeepalive(expectedGen: Long) {
        synchronized(streamLock) {
            if (streamGen.get() != expectedGen) return
            streamGen.incrementAndGet()
            iqActive.set(false)
            screenActive.set(false)
            cachedSubMask = 0
            cachedUsb2Mode = KtosUsb2Mode.SCREEN_MIRROR
            transport.stopAllEp3Readers()
            stopKeepaliveIfIdle()
        }
    }

    private fun stopKeepaliveIfIdle() {
        synchronized(keepaliveLock) {
            if (!needsKeepalive()) {
                keepaliveTask?.cancel(false)
                keepaliveTask = null
            }
        }
    }

    private fun stopIqStreamQuietlyLocked() {
        if (iqActive.getAndSet(false)) {
            cachedSubMask = cachedSubMask and KtosUsb2Stream.IQ.bit.inv()
            stopKeepaliveIfIdle()
            transport.stopIqReader()
            try {
                if (transport.isOpen) transport.rpc(KtosUsb2Protocol.OP_IQ_STOP)
            } catch (_: Throwable) {
            }
            transport.drainIqPipe()
        }
    }

    private fun stopScreenMirrorQuietlyLocked() {
        if (screenActive.getAndSet(false)) {
            cachedSubMask = cachedSubMask and KtosUsb2Stream.SCREEN.bit.inv()
            stopKeepaliveIfIdle()
            transport.stopScreenReader()
            try {
                if (transport.isOpen) transport.rpc(KtosUsb2Protocol.OP_SCREEN_STOP)
            } catch (_: Throwable) {
            }
            transport.drainIqPipe()
        }
    }

    private fun checkRpcStatus(status: Int, opName: String) {
        if (status == 0) return
        if (status == KtosUsb2Protocol.ERR_EACCES) {
            throw KtosGateClosedException()
        }
        if (status == KtosUsb2Protocol.ERR_EPERM) {
            throw KtosModeConflictException("$opName failed: EPERM (-1) — mode conflict")
        }
        throw KtosException(status, "$opName failed: ${KtosUsb2Protocol.errnoName(status)} ($status)")
    }

    private fun checkAgentOk(json: JSONObject, opName: String): JSONObject {
        if (!json.optBoolean("ok", true)) {
            val code = json.optInt("code", KtosUsb2Protocol.ERR_EIO)
            val err = json.optString("error", KtosUsb2Protocol.errnoName(code))
            if (code == KtosUsb2Protocol.ERR_EPERM) {
                throw KtosModeConflictException("$opName failed: $err ($code)")
            }
            throw KtosException(code, "$opName failed: $err ($code)")
        }
        return json
    }

    override fun close() {
        clientClosed.set(true)
        stopNetworkBridge()
        synchronized(streamLock) {
            streamGen.incrementAndGet()
            stopScreenMirrorQuietlyLocked()
            stopIqStreamQuietlyLocked()
            val hadSubs = cachedSubMask != 0
            val wasPure = cachedUsb2Mode == KtosUsb2Mode.PURE_DATA
            cachedSubMask = 0
            cachedUsb2Mode = KtosUsb2Mode.SCREEN_MIRROR
            transport.stopAllEp3Readers()
            if (subscriptionsSupportedCached && transport.isOpen) {
                if (hadSubs) {
                    try {
                        transport.rpc(
                            KtosUsb2Protocol.OP_SUB_SET,
                            KtosUsb2Protocol.encodeSubReq(KtosUsb2SubAction.CLEAR_ALL),
                            timeoutMs = CLOSE_CTRL_TIMEOUT_MS
                        )
                    } catch (_: Throwable) {
                    }
                }
                if (wasPure) {
                    try {
                        transport.rpc(
                            KtosUsb2Protocol.OP_MODE_SET,
                            KtosUsb2Protocol.encodeModeReq(KtosUsb2Mode.SCREEN_MIRROR, keepBgSubs = false),
                            timeoutMs = CLOSE_CTRL_TIMEOUT_MS
                        )
                    } catch (_: Throwable) {
                    }
                }
            }
            synchronized(keepaliveLock) {
                keepaliveTask?.cancel(false)
                keepaliveTask = null
                keepaliveExec.shutdownNow()
            }
        }
        if (Thread.currentThread() !== keepaliveThread) {
            var interrupted = false
            try {
                if (!keepaliveExec.isTerminated) {
                    try {
                        keepaliveExec.awaitTermination(1_500L, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        interrupted = true
                    }
                }
            } finally {
                if (interrupted) Thread.currentThread().interrupt()
            }
        }
        transport.close()
    }

    companion object {
        private const val FAST_CTRL_TIMEOUT_MS = 2_000
        private const val CLOSE_CTRL_TIMEOUT_MS = 500
        private const val SCREEN_KEEPALIVE_INTERVAL_MS = 500L
        private const val TELEM_EP3_MASK =
            KtosUsb2Protocol.BG_TELEM_MASK or
                (1 shl 7) or // SPECTRUM
                (1 shl 8)    // RECEIVER

        private val POW10 = doubleArrayOf(
            1e0, 1e1, 1e2, 1e3, 1e4, 1e5, 1e6, 1e7, 1e8, 1e9,
            1e10, 1e11, 1e12, 1e13, 1e14, 1e15, 1e16, 1e17, 1e18
        )

        /**
         * Zero-allocation fast parser for `agent fft` 800-point spectrum JSON.
         * Avoids org.json boxing 1600 Doubles on every sweep frame (~25x faster than JSONObject).
         * Returns null on error payloads or unexpected shapes so caller falls back to JSONObject.
         */
        internal fun parseSpectrumJsonFast(raw: String): KtosSpectrumFrame? {
            val freqKeyIdx = raw.indexOf("\"frequency\":[")
            if (freqKeyIdx < 0) return null
            val levelKeyIdx = raw.indexOf("\"level\":[", freqKeyIdx + 13)
            if (levelKeyIdx < 0) return null

            val okIdx = raw.indexOf("\"ok\":")
            if (okIdx < 0 || okIdx >= freqKeyIdx) return null
            var p = skipWs(raw, okIdx + 5)
            if (!raw.startsWith("true", p)) return null

            val mode = scanHeaderLong(raw, freqKeyIdx, "\"mode\":", 0L).toInt()
            val frame = scanHeaderLong(raw, freqKeyIdx, "\"frame\":", 0L)
            val preview = scanHeaderBool(raw, freqKeyIdx, "\"preview\":", false)
            val pointsHint = scanHeaderLong(raw, freqKeyIdx, "\"points\":", 800L).toInt().coerceIn(1, 16384)
            val unit = scanHeaderString(raw, freqKeyIdx, "\"unit\":", "dBm")

            val freqs = DoubleArray(pointsHint)
            val fCount = scanDoubleArray(raw, freqKeyIdx + 13, freqs)
            if (fCount <= 0) return null

            val levels = FloatArray(fCount)
            val lCount = scanFloatArray(raw, levelKeyIdx + 9, levels)
            if (lCount <= 0) return null

            val n = minOf(fCount, lCount)
            val finalFreqs = if (n == freqs.size) freqs else freqs.copyOf(n)
            val finalLevels = if (n == levels.size) levels else levels.copyOf(n)
            return KtosSpectrumFrame(
                mode = mode,
                frame = frame,
                preview = preview,
                points = n,
                unit = unit,
                frequenciesHz = finalFreqs,
                levelsDbm = finalLevels
            )
        }

        private fun skipWs(s: String, start: Int): Int {
            var i = start
            val n = s.length
            while (i < n && s[i] <= ' ') i++
            return i
        }

        private fun scanHeaderLong(s: String, limit: Int, key: String, fallback: Long): Long {
            val k = s.indexOf(key)
            if (k < 0 || k >= limit) return fallback
            var i = skipWs(s, k + key.length)
            if (i >= limit) return fallback
            var neg = false
            if (s[i] == '-') {
                neg = true
                i++
            }
            var v = 0L
            var digits = 0
            while (i < limit) {
                val c = s[i]
                if (c in '0'..'9') {
                    v = v * 10L + (c - '0')
                    digits++
                    i++
                } else {
                    break
                }
            }
            if (digits == 0) return fallback
            return if (neg) -v else v
        }

        private fun scanHeaderBool(s: String, limit: Int, key: String, fallback: Boolean): Boolean {
            val k = s.indexOf(key)
            if (k < 0 || k >= limit) return fallback
            val i = skipWs(s, k + key.length)
            return when {
                s.startsWith("true", i) -> true
                s.startsWith("false", i) -> false
                else -> fallback
            }
        }

        private fun scanHeaderString(s: String, limit: Int, key: String, fallback: String): String {
            val k = s.indexOf(key)
            if (k < 0 || k >= limit) return fallback
            val q1 = skipWs(s, k + key.length)
            if (q1 >= limit || s[q1] != '"') return fallback
            val q2 = s.indexOf('"', q1 + 1)
            if (q2 < 0 || q2 >= limit) return fallback
            return s.substring(q1 + 1, q2)
        }

        private fun scanDoubleArray(s: String, start: Int, out: DoubleArray): Int {
            val len = s.length
            var i = start
            var count = 0
            while (i < len) {
                while (i < len && (s[i] <= ' ' || s[i] == ',')) i++
                if (i >= len) return -1
                if (s[i] == ']') return count
                if (count >= out.size) return -1
                val next = parseAsciiDouble(s, i)
                if (next < 0) return -1
                out[count++] = lastParsedDouble
                i = next
            }
            return -1
        }

        private fun scanFloatArray(s: String, start: Int, out: FloatArray): Int {
            val len = s.length
            var i = start
            var count = 0
            while (i < len) {
                while (i < len && (s[i] <= ' ' || s[i] == ',')) i++
                if (i >= len) return -1
                if (s[i] == ']') return count
                if (count >= out.size) return -1
                if (s[i] == 'n' && s.startsWith("null", i)) {
                    out[count++] = Float.NaN
                    i += 4
                } else {
                    val next = parseAsciiDouble(s, i)
                    if (next < 0) return -1
                    out[count++] = lastParsedDouble.toFloat()
                    i = next
                }
            }
            return -1
        }

        // ThreadLocal avoids contention if multiple clients ever parse simultaneously
        private val parsedDoubleSlot = ThreadLocal<DoubleArray>()
        private var lastParsedDouble: Double
            get() = (parsedDoubleSlot.get() ?: DoubleArray(1).also { parsedDoubleSlot.set(it) })[0]
            set(value) {
                (parsedDoubleSlot.get() ?: DoubleArray(1).also { parsedDoubleSlot.set(it) })[0] = value
            }

        private fun parseAsciiDouble(s: String, start: Int): Int {
            val len = s.length
            var i = start
            var neg = false
            if (i < len && (s[i] == '-' || s[i] == '+')) {
                neg = s[i] == '-'
                i++
            }
            var mant = 0L
            var fracScale = 0
            var digits = 0
            var seenDot = false
            while (i < len) {
                val c = s[i]
                if (c in '0'..'9') {
                    if (digits < 17) {
                        mant = mant * 10L + (c - '0')
                        if (seenDot) fracScale++
                    } else if (!seenDot) {
                        fracScale--
                    }
                    digits++
                    i++
                } else if (c == '.' && !seenDot) {
                    seenDot = true
                    i++
                } else {
                    break
                }
            }
            if (digits == 0) return -1
            var exp = -fracScale
            if (i < len && (s[i] == 'e' || s[i] == 'E')) {
                i++
                var expNeg = false
                if (i < len && (s[i] == '-' || s[i] == '+')) {
                    expNeg = s[i] == '-'
                    i++
                }
                var expVal = 0
                var expDigits = 0
                while (i < len && s[i] in '0'..'9') {
                    if (expVal < 1000) expVal = expVal * 10 + (s[i] - '0')
                    expDigits++
                    i++
                }
                if (expDigits == 0) return -1
                exp += if (expNeg) -expVal else expVal
            }
            var v = mant.toDouble()
            if (exp != 0) {
                v = when {
                    exp > 0 && exp < POW10.size -> v * POW10[exp]
                    exp < 0 && -exp < POW10.size -> v / POW10[-exp]
                    else -> v * Math.pow(10.0, exp.toDouble())
                }
            }
            lastParsedDouble = if (neg) -v else v
            return i
        }

        fun findDevices(usbManager: UsbManager): List<UsbDevice> =
            KtosUsb2Transport.findDevices(usbManager)

        fun open(usbManager: UsbManager, device: UsbDevice): KtosUsb2Client =
            KtosUsb2Client(KtosUsb2Transport.open(usbManager, device))
    }
}
