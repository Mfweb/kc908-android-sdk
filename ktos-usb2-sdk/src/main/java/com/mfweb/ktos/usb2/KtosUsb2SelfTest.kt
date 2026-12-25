/*
 * Copyright (c) 2026 Mfweb <h@i2s.io>
 * SPDX-License-Identifier: MIT
 *
 * @file KtosUsb2SelfTest.kt
 * @module host/android/sdk/ktos-usb2-sdk
 * @brief Live-hardware self-test runner for the KTOS USB 2.0 MCP, image, and IQ stack
 * @author Mfweb <h@i2s.io>
 * @date 2026-12-03
 */
package com.mfweb.ktos.usb2

import java.util.concurrent.atomic.AtomicLong

/**
 * Reusable live-hardware self-test runner verifying the complete KTOS USB 2.0 MCP + IQ stack
 * directly from an Android host.
 */
class KtosUsb2SelfTest(private val client: KtosUsb2Client) {

    data class Result(val passed: Int, val failed: Int, val gateClosed: Boolean = false)

    fun run(log: (String) -> Unit): Result {
        var passed = 0
        var failed = 0

        fun pass(msg: String) {
            passed++
            log("[PASS] $msg")
        }

        fun fail(msg: String) {
            failed++
            log("[FAIL] $msg")
        }

        val ep = client.endpointInfo
        log(
            "=== KC908 Android USB2 Live Self-Test (ctrlIn=0x${ep.ctrlInAddress.toString(16)}, " +
                "ctrlOut=0x${ep.ctrlOutAddress.toString(16)}, iqIn=0x${ep.iqInAddress.toString(16)}, " +
                "nativeJNI=${KtosUsb2Codec.isNativeLoaded}) ==="
        )

        // 1. OP_PING + Gate check
        val ping = try {
            client.ping()
        } catch (t: Throwable) {
            fail("OP_PING: ${t.message}")
            return Result(passed, failed)
        }
        pass(
            "OP_PING: engine=${ping.engineVersion} enabled=${ping.enabled} " +
                "screenMirror=${ping.screenMirrorSupported} virtualKeys=${ping.virtualKeysSupported} " +
                "netBridge=${ping.netBridgeSupported} subs=${ping.subscriptionsSupported} " +
                "pureData=${ping.pureDataSupported} mode=${ping.usb2Mode.wireName} " +
                "budget=${ping.wireBudgetBps / 1_000_000} MB/s"
        )
        if (ping.netBridgeSupported) {
            try {
                val nst = client.netStatus()
                pass(
                    "OP_NET_STATUS: online=${nst.hostOnline} state=${nst.state} " +
                        "reqs=${nst.requestsTotal} ok=${nst.requestsOk} fail=${nst.requestsFailed}"
                )
            } catch (t: Throwable) {
                fail("OP_NET_STATUS: ${t.message}")
            }
        }
        if (!ping.enabled) {
            log("[BLOCKED] KC908 USB2 remote link is disabled. Enable it on the device under System -> Remote Mode -> FN3 USB2 Link and retry.")
            return Result(passed, failed, gateClosed = true)
        }

        val v17ModeAware = ping.subscriptionsSupported && ping.pureDataSupported

        // 2. MCP read-only suite (allowed in SCREEN_MIRROR & PURE_DATA)
        if (v17ModeAware && ping.usb2Mode != KtosUsb2Mode.SCREEN_MIRROR) {
            try {
                client.setUsb2Mode(KtosUsb2Mode.SCREEN_MIRROR, keepBgSubs = false)
            } catch (_: Throwable) {
            }
        }
        for (cmd in listOf("capabilities", "status", "menu", "parameters 0", "apps")) {
            try {
                val j = client.agentRaw(cmd)
                if (j.optBoolean("ok", false)) {
                    pass("MCP '$cmd' (${j.toString().length} B JSON)")
                } else {
                    fail("MCP '$cmd': $j")
                }
            } catch (t: Throwable) {
                fail("MCP '$cmd': ${t.message}")
            }
        }

        // 3. Spectrum 800-pt FFT read (read-only allowed in SCREEN_MIRROR)
        try {
            val spec = client.readSpectrum()
            pass("FFT read: mode=${spec.mode} frame=${spec.frame} points=${spec.points}")
        } catch (t: Throwable) {
            fail("FFT read: ${t.message}")
        }

        // 4. OP_IMAGE @sstv probe
        try {
            val openReq = KtosUsb2Protocol.encodeImageRequest(
                op = KtosUsb2Protocol.IMAGE_OP_OPEN,
                count = 5,
                payload = "@sstv".toByteArray(Charsets.UTF_8)
            )
            val rep = client.transport.rpc(KtosUsb2Protocol.OP_IMAGE, openReq)
            val img = KtosUsb2Protocol.decodeImageReply(rep.payload)
            if (img.error == 0 && img.session != 0) {
                client.transport.rpc(
                    KtosUsb2Protocol.OP_IMAGE,
                    KtosUsb2Protocol.encodeImageRequest(KtosUsb2Protocol.IMAGE_OP_CLOSE, img.session)
                )
            }
            pass("OP_IMAGE @sstv responded (rpc=${rep.status} imgCode=${img.error} sid=${img.session})")
        } catch (t: Throwable) {
            fail("OP_IMAGE @sstv: ${t.message}")
        }

        // 4b. V1.7.0 Screen Mirror conflict guard + concurrent KSC1 + KTL1 (BARO/POWER/EVENTS)
        if (v17ModeAware) {
            try {
                val mst = client.getUsb2Mode()
                if (mst.mode == KtosUsb2Mode.SCREEN_MIRROR && !mst.uiLocked) {
                    pass("OP_MODE_GET: mode=screen_mirror allowed=0x${mst.allowedMask.toString(16)} epoch=${mst.modeEpoch}")
                } else {
                    fail("OP_MODE_GET unexpected default: $mst")
                }
            } catch (t: Throwable) {
                fail("OP_MODE_GET: ${t.message}")
            }
            // Verify resource-conflicting calls are rejected with -EPERM in SCREEN_MIRROR
            try {
                val badIq = KtosIqConfig(KtosIqMode.TEST, KtosIqCodec.CS16, 100_000_000L, 2_000_000)
                val rep = client.transport.rpc(
                    KtosUsb2Protocol.OP_IQ_START,
                    KtosUsb2Protocol.encodeIqConfig(badIq)
                )
                if (rep.status == KtosUsb2Protocol.ERR_EPERM) {
                    pass("SCREEN_MIRROR guard: OP_IQ_START rejected -> -EPERM")
                } else {
                    fail("SCREEN_MIRROR guard: OP_IQ_START expected -EPERM, got ${rep.status}")
                }
            } catch (t: Throwable) {
                fail("SCREEN_MIRROR OP_IQ_START guard: ${t.message}")
            }
            try {
                val rep = client.transport.rpc(
                    KtosUsb2Protocol.OP_SUB_SET,
                    KtosUsb2Protocol.encodeSubReq(
                        KtosUsb2SubAction.SUBSCRIBE,
                        KtosUsb2SubConfig(KtosUsb2Stream.SPECTRUM, rateHz = 10)
                    )
                )
                if (rep.status == KtosUsb2Protocol.ERR_EPERM) {
                    pass("SCREEN_MIRROR guard: SUB_SPECTRUM rejected -> -EPERM")
                } else {
                    fail("SCREEN_MIRROR guard: SUB_SPECTRUM expected -EPERM, got ${rep.status}")
                }
            } catch (t: Throwable) {
                fail("SCREEN_MIRROR SUB_SPECTRUM guard: ${t.message}")
            }
            try {
                client.action("run")
                fail("SCREEN_MIRROR guard: mutating 'action run' should have failed -EPERM")
            } catch (_: KtosModeConflictException) {
                pass("SCREEN_MIRROR guard: mutating OP_AGENT rejected -> -EPERM")
            } catch (t: Throwable) {
                fail("SCREEN_MIRROR mutating OP_AGENT guard: ${t.message}")
            }
        }

        // 5. Screen Mirror & Virtual Keyboard (+ concurrent KTL1 telemetry on V1.7.0)
        if (ping.screenMirrorSupported) {
            val telemCount = AtomicLong(0L)
            try {
                if (v17ModeAware) {
                    client.resetTelemStats()
                    client.setTelemetryListener({ telemCount.incrementAndGet() })
                    client.subscribePower(rateHz = 5)
                    client.subscribeBaro(rateHz = 5)
                    client.subscribeEvents(minIntervalMs = 250)
                }
                client.startScreenMirror(
                    config = KtosScreenConfig(codec = KtosScreenCodec.RLE16, maxFps = 15, dirtyRect = true),
                    onFrame = { _ -> }
                )
                Thread.sleep(900)
                client.requestScreenKeyframe()
                Thread.sleep(300)
                val sStats = client.screenStreamStats()
                val sStop = client.stopScreenMirror()
                val ok = sStats.frames > 0L && sStats.keyframes > 0L && sStats.decodeErrors == 0L &&
                    (!v17ModeAware || telemCount.get() > 0L)
                if (ok) {
                    val extra = if (v17ModeAware) " + KTL1=${telemCount.get()}" else ""
                    pass(
                        String.format(
                            "Screen Mirror RLE16: frames=%d kf=%d fps=%.1f wire=%.2f MB/s (%.1fx) dec=%dus%s",
                            sStats.frames, sStats.keyframes, sStats.fps, sStats.wireMbps,
                            sStats.compressionRatio, sStats.lastDecodeUs, extra
                        )
                    )
                } else {
                    fail(
                        "Screen Mirror RLE16: frames=${sStats.frames} kf=${sStats.keyframes} " +
                            "decErr=${sStats.decodeErrors} devFrames=${sStop.framesSent} telem=${telemCount.get()}"
                    )
                }
            } catch (t: Throwable) {
                try {
                    client.stopScreenMirror()
                } catch (_: Throwable) {
                }
                fail("Screen Mirror: ${t.message}")
            } finally {
                if (v17ModeAware) {
                    // Release 5 Hz BG telemetry before high-rate IQ stress cases; keep EVENTS active.
                    try {
                        client.unsubscribe(KtosUsb2Stream.POWER)
                    } catch (_: Throwable) {
                    }
                    try {
                        client.unsubscribe(KtosUsb2Stream.BARO)
                    } catch (_: Throwable) {
                    }
                }
            }
        }
        if (ping.virtualKeysSupported) {
            try {
                val rep = client.transport.rpc(
                    KtosUsb2Protocol.OP_KEY_INPUT,
                    KtosUsb2Protocol.encodeKeyEvent(KtosKeyAction.TAP, 0x8099)
                )
                if (rep.status == KtosUsb2Protocol.ERR_EINVAL) {
                    pass("OP_KEY_INPUT invalid code reject -> -EINVAL")
                } else {
                    fail("OP_KEY_INPUT invalid code expected -EINVAL, got ${rep.status}")
                }
            } catch (t: Throwable) {
                fail("OP_KEY_INPUT probe: ${t.message}")
            }
        }

        // Switch to PURE_DATA for RF/IQ/sub_rf_only/mutating tests, always restoring SCREEN_MIRROR in finally
        try {
            if (v17ModeAware) {
                val pd = client.setUsb2Mode(KtosUsb2Mode.PURE_DATA, keepBgSubs = true)
                if (pd.mode == KtosUsb2Mode.PURE_DATA && pd.uiLocked && pd.fullscreen) {
                    pass("OP_MODE_SET -> PURE_DATA (uiLocked=true fullscreen=true mask=0x${pd.activeMask.toString(16)} epoch=${pd.modeEpoch})")
                } else {
                    fail("OP_MODE_SET -> PURE_DATA unexpected: $pd")
                }

                // Verify Screen Mirror & touch/key are rejected with -EPERM in PURE_DATA
                val scrRep = client.transport.rpc(
                    KtosUsb2Protocol.OP_SCREEN_START,
                    KtosUsb2Protocol.encodeScreenConfig(KtosScreenConfig())
                )
                if (scrRep.status == KtosUsb2Protocol.ERR_EPERM) {
                    pass("PURE_DATA guard: OP_SCREEN_START rejected -> -EPERM")
                } else {
                    fail("PURE_DATA guard: OP_SCREEN_START expected -EPERM, got ${scrRep.status}")
                }

                // Verify sub_rf_only SPECTRUM + RECEIVER streaming WITHOUT STREAM_IQ + OP_SUB_POLL + OP_BW_STATUS
                val specFrames = AtomicLong(0L)
                val rxFrames = AtomicLong(0L)
                client.setTelemetryListener({ f ->
                    when (f.stream) {
                        KtosUsb2Stream.SPECTRUM -> if (f.spectrum != null) specFrames.incrementAndGet()
                        KtosUsb2Stream.RECEIVER -> if (f.receiver != null) rxFrames.incrementAndGet()
                        else -> Unit
                    }
                })
                client.subscribeSpectrum(rateHz = 10, centerFreqHz = 100_000_000L, spanHz = 2_000_000, bins = 256)
                client.subscribeReceiver(rateHz = 10, centerFreqHz = 100_000_000L, spanHz = 2_000_000)
                Thread.sleep(900)
                val pollPwr = client.pollSubscription(KtosUsb2Stream.POWER)
                val bw = client.bandwidthStatus()
                client.unsubscribe(KtosUsb2Stream.SPECTRUM)
                client.unsubscribe(KtosUsb2Stream.RECEIVER)
                if (specFrames.get() > 0L && rxFrames.get() > 0L && pollPwr.valid && pollPwr.power != null) {
                    pass(
                        "PURE_DATA sub_rf_only + poll + bw: spec=${specFrames.get()} rx=${rxFrames.get()} " +
                            "pwr=${pollPwr.power.batteryMv}mV(${pollPwr.power.batteryPct}%) " +
                            "bw=${bw.level.wireName} ${bw.utilPct}%"
                    )
                } else {
                    fail(
                        "PURE_DATA sub_rf_only: spec=${specFrames.get()} rx=${rxFrames.get()} " +
                            "pollPwr.valid=${pollPwr.valid} bw=${bw.level.wireName}"
                    )
                }
            }

            // 6. Device-side safety rate rejections (bypass client check via raw RPC)
            for ((codec, rate, ceiling) in listOf(
                Triple(KtosIqCodec.CS16, 8_000_000, 6_000_000),
                Triple(KtosIqCodec.PACK12, 10_000_000, 8_000_000)
            )) {
                try {
                    val bad = KtosIqConfig(
                        mode = KtosIqMode.WIDEBAND,
                        codec = codec,
                        centerFreqHz = 100_000_000L,
                        sampleRateHz = rate
                    )
                    val rep = client.transport.rpc(
                        KtosUsb2Protocol.OP_IQ_START,
                        KtosUsb2Protocol.encodeIqConfig(bad)
                    )
                    val st = KtosUsb2Protocol.decodeIqStatus(rep.payload)
                    if (rep.status == KtosUsb2Protocol.ERR_ERANGE && st.maxRateHz == ceiling) {
                        pass("Safety reject: ${codec.wireName} @ ${rate / 1_000_000} MSPS -> -ERANGE (ceiling ${ceiling / 1_000_000} MSPS)")
                    } else {
                        fail("Safety reject ${codec.wireName}: status=${rep.status} max=${st.maxRateHz}")
                    }
                } catch (t: Throwable) {
                    fail("Safety reject ${codec.wireName}: ${t.message}")
                }
            }

            // 7. IQ streaming cases (TEST + RF WIDEBAND + live retune + RF TAP)
            fun runIqCase(
                label: String,
                cfg: KtosIqConfig,
                durationMs: Long,
                verifyTestPattern: Boolean = false,
                liveRetune: Boolean = false
            ) {
                val patErrors = AtomicLong(0L)
                var patInitialized = false
                var patPhase = 0
                var firstDroppedTotal = -1L
                var prevDroppedTotal = -1L
                var mcpOk = 0
                var mcpFail = 0
                try {
                    client.startIqStream(
                        config = cfg,
                        onFrame = { f ->
                            if (firstDroppedTotal < 0L) firstDroppedTotal = f.droppedTotal
                            val shmDroppedNow = prevDroppedTotal >= 0L && f.droppedTotal != prevDroppedTotal
                            prevDroppedTotal = f.droppedTotal
                            if (verifyTestPattern && f.isTestPattern) {
                                if (!patInitialized || f.seqGap > 0L || f.isDiscontinuity || shmDroppedNow) {
                                    // Resync phase from sample 0 on start, EP3 gap, discontinuity,
                                    // or producer/consumer SHM drop (which does not advance wire seq).
                                    val triI = (f.iq[0].toInt() shr 4) + 1024
                                    patPhase = triI and 0x7FF
                                    patInitialized = true
                                }
                                var frameBad = false
                                for (i in 0 until f.sampleCount) {
                                    val expI = (((patPhase and 0x7FF) - 1024) shl 4).toShort()
                                    val expQ = ((((patPhase + 512) and 0x7FF) - 1024) shl 4).toShort()
                                    if (f.iq[2 * i] != expI || f.iq[2 * i + 1] != expQ) {
                                        patErrors.incrementAndGet()
                                        frameBad = true
                                        break
                                    }
                                    patPhase = (patPhase + 7) and 0x7FF
                                }
                                if (frameBad) {
                                    patInitialized = false
                                }
                            }
                        }
                    )
                    val endAt = System.currentTimeMillis() + durationMs
                    var retuned = false
                    while (System.currentTimeMillis() < endAt) {
                        Thread.sleep(200)
                        try {
                            val st = client.status()
                            if (st.optBoolean("ok", false)) mcpOk++ else mcpFail++
                        } catch (_: Throwable) {
                            mcpFail++
                        }
                        if (liveRetune && !retuned && System.currentTimeMillis() > endAt - durationMs / 2) {
                            retuned = true
                            client.tuneIq(centerFreqHz = cfg.centerFreqHz + 2_000_000L)
                        }
                    }
                    val stats = client.iqStreamStats()
                    client.stopIqStream()
                    val shmDrops = if (firstDroppedTotal >= 0L && prevDroppedTotal > firstDroppedTotal) {
                        prevDroppedTotal - firstDroppedTotal
                    } else {
                        0L
                    }
                    val ok = stats.frames > 0 && stats.decodeErrors == 0L && patErrors.get() == 0L &&
                        mcpFail == 0 && stats.wireMbps <= 26.5
                    val dropSuffix = if (shmDrops > 0L) " shmDrop=$shmDrops" else ""
                    val msg = String.format(
                        "%-22s frames=%-4d rate=%.2f MSPS wire=%.2f MB/s (%.2fx) gaps=%d patErr=%d%s mcp=%d/%d rms=%.1fdBFS",
                        label, stats.frames, stats.sampleRateMsps, stats.wireMbps, stats.compressionRatio,
                        stats.seqGaps, patErrors.get(), dropSuffix, mcpOk, mcpOk + mcpFail, stats.lastRmsDbfs
                    )
                    if (ok) pass(msg) else fail(msg)
                } catch (t: Throwable) {
                    try {
                        client.stopIqStream()
                    } catch (_: Throwable) {
                    }
                    fail("$label: ${t.message}")
                }
            }

            runIqCase("TEST CS16 4M", KtosIqConfig(KtosIqMode.TEST, KtosIqCodec.CS16, 100_000_000L, 4_000_000), 1800, verifyTestPattern = true)
            runIqCase("TEST BLOCK_BP 6M", KtosIqConfig(KtosIqMode.TEST, KtosIqCodec.BLOCK_BP, 100_000_000L, 6_000_000), 1800, verifyTestPattern = true)
            runIqCase("TEST PACK12 8M", KtosIqConfig(KtosIqMode.TEST, KtosIqCodec.PACK12, 100_000_000L, 8_000_000), 1800, verifyTestPattern = true)

            runIqCase("RF WIDE 2M CS16+Tune", KtosIqConfig(KtosIqMode.WIDEBAND, KtosIqCodec.CS16, 100_000_000L, 2_000_000), 2200, liveRetune = true)
            runIqCase("RF WIDE 5M BP", KtosIqConfig(KtosIqMode.WIDEBAND, KtosIqCodec.BLOCK_BP, 100_000_000L, 5_000_000), 2200)
            runIqCase("RF WIDE 6M BP", KtosIqConfig(KtosIqMode.WIDEBAND, KtosIqCodec.BLOCK_BP, 100_000_000L, 6_000_000), 2200)
            runIqCase("RF WIDE 8M PACK12", KtosIqConfig(KtosIqMode.WIDEBAND, KtosIqCodec.PACK12, 100_000_000L, 8_000_000), 2200)

            // 8. Live Receiver TAP (allow ktos-ui to clear remote.usb2_iq_active after WIDEBAND stop)
            try {
                Thread.sleep(300)
                for (attempt in 1..6) {
                    try {
                        client.setMode(KtosMode.RECEIVER)
                        client.run()
                        break
                    } catch (e: KtosException) {
                        if (e.code == KtosUsb2Protocol.ERR_EBUSY && attempt < 6) {
                            Thread.sleep(150)
                        } else {
                            throw e
                        }
                    }
                }
                Thread.sleep(350)
                runIqCase("RF TAP (Active RX)", KtosIqConfig(KtosIqMode.TAP, KtosIqCodec.BLOCK_BP, 0L, 0), 1800)
            } catch (t: Throwable) {
                fail("RF TAP setup: ${t.message}")
            }

            // 9. MCP text usb2_iq start (clamp 9M -> 6M) & stop
            try {
                val jStart = client.usb2IqMcp("start mode=test freq=433920000 rate=9000000 codec=bp clamp=1")
                val granted = jStart.optJSONObject("iq")?.optInt("sample_rate_hz", 0) ?: 0
                Thread.sleep(250)
                client.usb2IqMcp("stop")
                if (jStart.optBoolean("ok", false) && granted == 6_000_000) {
                    pass("MCP usb2_iq start/stop (clamped 9M -> 6M)")
                } else {
                    fail("MCP usb2_iq start unexpected: $jStart")
                }
            } catch (t: Throwable) {
                fail("MCP usb2_iq: ${t.message}")
            }
        } finally {
            if (v17ModeAware) {
                client.setTelemetryListener(null)
                try {
                    client.clearSubscriptions()
                } catch (_: Throwable) {
                }
                try {
                    val back = client.setUsb2Mode(KtosUsb2Mode.SCREEN_MIRROR, keepBgSubs = false)
                    if (back.mode == KtosUsb2Mode.SCREEN_MIRROR && !back.uiLocked) {
                        pass("Restored SCREEN_MIRROR cleanly (epoch=${back.modeEpoch})")
                    }
                } catch (t: Throwable) {
                    fail("Restore SCREEN_MIRROR: ${t.message}")
                }
            }
        }

        log("=== Self-Test Complete: $passed passed, $failed failed ===")
        return Result(passed, failed)
    }
}
