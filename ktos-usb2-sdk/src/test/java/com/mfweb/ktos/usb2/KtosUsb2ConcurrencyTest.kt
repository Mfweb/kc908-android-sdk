/*
 * Copyright (c) 2026 Mfweb <h@i2s.io>
 * SPDX-License-Identifier: MIT
 *
 * @file KtosUsb2ConcurrencyTest.kt
 * @module host/android/sdk/ktos-usb2-sdk
 * @brief Concurrency and lifecycle regression tests for KtosUsb2Transport, KtosUsb2Client, and KtosUsb2NetBridge
 * @author Mfweb <h@i2s.io>
 * @date 2026-12-17
 */
package com.mfweb.ktos.usb2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class KtosUsb2ConcurrencyTest {

    private inner class FakeUsbBackend(
        private val iqDrainDelayMs: Long = 0L,
        private val requestWaitDelayMs: Long = 25L,
        private val rpcHandler: ((opcode: Int, seq: Int, payload: ByteArray) -> ByteArray)? = null
    ) : UsbBackend {
        val activeUsbOps = AtomicInteger(0)
        val activeAioLoops = AtomicInteger(0)
        val maxConcurrentAioLoops = AtomicInteger(0)
        val nativeClosed = AtomicBoolean(false)
        val nativeCloseCount = AtomicInteger(0)
        val uafDetected = AtomicBoolean(false)
        val drainEnteredLatch = CountDownLatch(1)
        val requestWaitEnteredLatch = CountDownLatch(1)
        val rpcOpcodes: MutableList<Int> = Collections.synchronizedList(mutableListOf())

        private val ep3Buffers = arrayOfNulls<ByteBuffer>(8)
        val ep3PendingPackets = ConcurrentLinkedQueue<ByteArray>()

        @Volatile
        var failNextRequestWait: Exception? = null

        private val ctrlPipeLock = Any()
        private var pendingReply: ByteArray = ByteArray(0)
        private var replyOffset = 0
        private val ctrlOutAccum = mutableListOf<Byte>()

        private fun enterOp() {
            val now = activeUsbOps.incrementAndGet()
            if (nativeClosed.get() || now <= 0) {
                uafDetected.set(true)
            }
        }

        private fun leaveOp() {
            if (nativeClosed.get()) {
                uafDetected.set(true)
            }
            activeUsbOps.decrementAndGet()
        }

        override fun bulkTransferCtrlOut(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int {
            enterOp()
            try {
                synchronized(ctrlPipeLock) {
                    for (i in 0 until length) ctrlOutAccum.add(buffer[offset + i])
                    if (ctrlOutAccum.size >= KtosUsb2Protocol.CTRL_HDR_BYTES) {
                        val hdr = ByteBuffer.wrap(ctrlOutAccum.take(KtosUsb2Protocol.CTRL_HDR_BYTES).toByteArray())
                            .order(ByteOrder.LITTLE_ENDIAN)
                        hdr.int // magic
                        hdr.short // version
                        val opcode = hdr.short.toInt() and 0xFFFF
                        val seq = hdr.int
                        val payloadLen = hdr.int
                        if (ctrlOutAccum.size >= KtosUsb2Protocol.CTRL_HDR_BYTES + payloadLen) {
                            val full = ctrlOutAccum.toByteArray()
                            ctrlOutAccum.clear()
                            val reqPayload = full.copyOfRange(
                                KtosUsb2Protocol.CTRL_HDR_BYTES,
                                KtosUsb2Protocol.CTRL_HDR_BYTES + payloadLen
                            )
                            rpcOpcodes.add(opcode)
                            pendingReply = rpcHandler?.invoke(opcode, seq, reqPayload)
                                ?: buildOkReply(opcode, seq, ByteArray(0))
                            replyOffset = 0
                        }
                    }
                }
                return length
            } finally {
                leaveOp()
            }
        }

        override fun bulkTransferCtrlIn(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int {
            enterOp()
            try {
                synchronized(ctrlPipeLock) {
                    val rem = pendingReply.size - replyOffset
                    if (rem <= 0) return -1
                    val n = minOf(length, rem)
                    System.arraycopy(pendingReply, replyOffset, buffer, offset, n)
                    replyOffset += n
                    return n
                }
            } finally {
                leaveOp()
            }
        }

        override fun bulkTransferIqIn(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int {
            enterOp()
            try {
                drainEnteredLatch.countDown()
                if (iqDrainDelayMs > 0L) {
                    Thread.sleep(iqDrainDelayMs)
                }
                return 0
            } finally {
                leaveOp()
            }
        }

        override fun createIqRequest(): UsbAioRequest = object : UsbAioRequest {
            override var clientData: Any? = null
            private val loopCounted = AtomicBoolean(false)

            override fun initialize(): Boolean {
                enterOp()
                try {
                    return true
                } finally {
                    leaveOp()
                }
            }

            override fun queue(buffer: ByteBuffer): Boolean {
                enterOp()
                try {
                    val slot = clientData as? Int
                    if (slot != null && slot in ep3Buffers.indices) {
                        ep3Buffers[slot] = buffer
                    }
                    if (clientData == 0 && loopCounted.compareAndSet(false, true)) {
                        val cur = activeAioLoops.incrementAndGet()
                        maxConcurrentAioLoops.accumulateAndGet(cur, Math::max)
                    }
                    return true
                } finally {
                    leaveOp()
                }
            }

            override fun cancel(): Boolean {
                enterOp()
                try {
                    return true
                } finally {
                    leaveOp()
                }
            }

            override fun close() {
                enterOp()
                try {
                    if (loopCounted.compareAndSet(true, false)) {
                        activeAioLoops.decrementAndGet()
                    }
                } finally {
                    leaveOp()
                }
            }
        }

        override fun requestWait(timeoutMs: Long): Any? {
            enterOp()
            try {
                requestWaitEnteredLatch.countDown()
                val err = failNextRequestWait
                if (err != null) {
                    failNextRequestWait = null
                    throw err
                }
                val pkt = ep3PendingPackets.poll()
                if (pkt != null) {
                    val buf = ep3Buffers[0]
                    if (buf != null) {
                        buf.clear()
                        buf.put(pkt)
                        return 0
                    }
                }
                if (requestWaitDelayMs > 0L) {
                    Thread.sleep(minOf(requestWaitDelayMs, timeoutMs.coerceAtLeast(1L)))
                }
                throw TimeoutException("idle")
            } finally {
                leaveOp()
            }
        }

        override fun releaseAndClose() {
            if (activeUsbOps.get() > 0) {
                uafDetected.set(true)
            }
            nativeClosed.set(true)
            nativeCloseCount.incrementAndGet()
        }
    }

    private fun buildOkReply(opcode: Int, seq: Int, payload: ByteArray, status: Int = 0): ByteArray {
        val crc = if (payload.isNotEmpty()) KtosUsb2Codec.crc32(payload, 0, payload.size) else 0
        val total = KtosUsb2Protocol.CTRL_HDR_BYTES + payload.size
        val bb = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(KtosUsb2Protocol.CTRL_MAGIC)
        bb.putShort(KtosUsb2Protocol.CTRL_VERSION.toShort())
        bb.putShort(opcode.toShort())
        bb.putInt(seq)
        bb.putInt(payload.size)
        bb.putInt(status)
        bb.putInt(crc)
        bb.put(payload)
        return bb.array()
    }

    private fun buildScreenStatusPayload(active: Int): ByteArray {
        val bb = ByteBuffer.allocate(KtosUsb2Protocol.SCREEN_STATUS_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(KtosUsb2Protocol.CTRL_VERSION)
        bb.putInt(active)
        bb.putInt(KtosUsb2Protocol.SCREEN_WIDTH)
        bb.putInt(KtosUsb2Protocol.SCREEN_HEIGHT)
        bb.putInt(KtosScreenPixelFormat.RGB565.code)
        bb.putInt(KtosScreenCodec.RLE16.code)
        bb.putInt(20)
        return bb.array()
    }

    private fun buildIqStatusPayload(stateCode: Int): ByteArray {
        val bb = ByteBuffer.allocate(KtosUsb2Protocol.IQ_STATUS_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(KtosUsb2Protocol.CTRL_VERSION)
        bb.putInt(stateCode)
        bb.putInt(KtosIqMode.TEST.code)
        bb.putInt(KtosIqCodec.CS16.code)
        return bb.array()
    }

    @Test
    fun drainIqPipeVsCloseNeverRacesNativeClose() {
        val backend = FakeUsbBackend(iqDrainDelayMs = 150L)
        val transport = KtosUsb2Transport(backend)

        val drainThread = Thread { transport.drainIqPipe(maxPasses = 4, timeoutMs = 50) }
        drainThread.start()
        assertTrue("drain did not enter bulkTransferIqIn", backend.drainEnteredLatch.await(2, TimeUnit.SECONDS))

        transport.close()
        drainThread.join(2_000L)

        assertFalse("close() raced active bulkTransferIqIn (native UAF)", backend.uafDetected.get())
        assertEquals(1, backend.nativeCloseCount.get())
        assertFalse(transport.isOpen)
    }

    @Test
    fun concurrentReadersInterruptedStopAndCloseHaveNoDualAioOrUaf() {
        val backend = FakeUsbBackend(requestWaitDelayMs = 20L)
        val transport = KtosUsb2Transport(backend)
        val pool = Executors.newFixedThreadPool(4)
        val stopWorkers = AtomicBoolean(false)
        val unexpectedErr = AtomicReference<Throwable?>(null)

        try {
            val f1 = pool.submit {
                while (!stopWorkers.get() && transport.isOpen) {
                    try {
                        transport.startScreenReader(onFrame = {})
                        Thread.sleep(5L)
                    } catch (_: KtosException) {
                        break
                    } catch (t: Throwable) {
                        unexpectedErr.compareAndSet(null, t)
                        break
                    }
                }
            }
            val f2 = pool.submit {
                while (!stopWorkers.get() && transport.isOpen) {
                    try {
                        transport.startIqReader(onFrame = {})
                        Thread.sleep(5L)
                    } catch (_: KtosException) {
                        break
                    } catch (t: Throwable) {
                        unexpectedErr.compareAndSet(null, t)
                        break
                    }
                }
            }
            val f3 = pool.submit {
                while (!stopWorkers.get() && transport.isOpen) {
                    // Simulate keepaliveExec.shutdownNow() interrupting stopScreenReader mid-join.
                    Thread.currentThread().interrupt()
                    transport.stopScreenReader()
                    Thread.interrupted()
                    Thread.sleep(4L)
                }
            }

            assertTrue(backend.requestWaitEnteredLatch.await(2, TimeUnit.SECONDS))
            Thread.sleep(150L)
            stopWorkers.set(true)
            transport.close()

            f1.get(3, TimeUnit.SECONDS)
            f2.get(3, TimeUnit.SECONDS)
            f3.get(3, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
        }

        assertEquals(null, unexpectedErr.get())
        assertFalse("Native UAF detected during concurrent start/stop/close", backend.uafDetected.get())
        assertTrue(
            "Dual AIO readers coexisted (max=${backend.maxConcurrentAioLoops.get()})",
            backend.maxConcurrentAioLoops.get() <= 1
        )
        assertEquals(1, backend.nativeCloseCount.get())
        assertEquals(0, backend.activeUsbOps.get())
    }

    @Test
    fun closeFromReaderErrorCallbackDefersNativeCloseUntilRequestsClosed() {
        val backend = FakeUsbBackend(requestWaitDelayMs = 10L)
        val transport = KtosUsb2Transport(backend)
        val errorHandled = CountDownLatch(1)

        transport.startScreenReader(
            onFrame = {},
            onError = {
                transport.close()
                errorHandled.countDown()
            }
        )
        assertTrue(backend.requestWaitEnteredLatch.await(2, TimeUnit.SECONDS))
        backend.failNextRequestWait = IllegalStateException("simulated USB disconnect")
        assertTrue(errorHandled.await(2, TimeUnit.SECONDS))

        // Wait for reader thread finally block to finish UsbRequest.close() and trigger deferred native close.
        val deadline = System.currentTimeMillis() + 2_000L
        while (!backend.nativeClosed.get() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L)
        }

        assertTrue("Deferred native close did not run", backend.nativeClosed.get())
        assertFalse("Native close overlapped UsbRequest cleanup", backend.uafDetected.get())
        assertEquals(1, backend.nativeCloseCount.get())
    }

    @Test
    fun keepaliveCannotResurrectStoppedScreenMirror() {
        val statusEntered = CountDownLatch(1)
        val releaseStatus = CountDownLatch(1)

        val backend = FakeUsbBackend(requestWaitDelayMs = 15L) { opcode, seq, _ ->
            when (opcode) {
                KtosUsb2Protocol.OP_SCREEN_START -> buildOkReply(opcode, seq, buildScreenStatusPayload(1))
                KtosUsb2Protocol.OP_SCREEN_STOP -> buildOkReply(opcode, seq, buildScreenStatusPayload(0))
                KtosUsb2Protocol.OP_SCREEN_STATUS -> {
                    statusEntered.countDown()
                    releaseStatus.await(2, TimeUnit.SECONDS)
                    // Report active=0 so keepalive would want to self-heal if not guarded.
                    buildOkReply(opcode, seq, buildScreenStatusPayload(0))
                }
                else -> buildOkReply(opcode, seq, ByteArray(0))
            }
        }
        val client = KtosUsb2Client(KtosUsb2Transport(backend))
        try {
            client.startScreenMirror(onFrame = {})
            val keepaliveThread = Thread { client.runKeepaliveTick() }
            keepaliveThread.start()
            assertTrue(statusEntered.await(2, TimeUnit.SECONDS))

            // Stop mirror while keepalive is mid-probe; wait until stop finishes, then let probe return active=0.
            val stopThread = Thread { client.stopScreenMirror() }
            stopThread.start()
            Thread.sleep(40L)
            releaseStatus.countDown()

            keepaliveThread.join(2_000L)
            stopThread.join(2_000L)

            val lastStopIdx = backend.rpcOpcodes.lastIndexOf(KtosUsb2Protocol.OP_SCREEN_STOP)
            val startAfterStop = backend.rpcOpcodes.drop(lastStopIdx + 1)
                .any { it == KtosUsb2Protocol.OP_SCREEN_START }
            assertTrue("Expected OP_SCREEN_STOP to run", lastStopIdx >= 0)
            assertFalse("Keepalive resurrected screen mirror after stopScreenMirror()", startAfterStop)
            assertFalse(client.isScreenMirrorActive)
        } finally {
            client.close()
        }
    }

    @Test
    fun closeRacingStartScreenMirrorNeverThrowsRejectedExecutionOrLeaksActive() {
        repeat(25) {
            val backend = FakeUsbBackend(requestWaitDelayMs = 10L) { opcode, seq, _ ->
                when (opcode) {
                    KtosUsb2Protocol.OP_SCREEN_START -> {
                        Thread.sleep(5L)
                        buildOkReply(opcode, seq, buildScreenStatusPayload(1))
                    }
                    KtosUsb2Protocol.OP_SCREEN_STOP -> buildOkReply(opcode, seq, buildScreenStatusPayload(0))
                    KtosUsb2Protocol.OP_IQ_START -> buildOkReply(opcode, seq, buildIqStatusPayload(1))
                    KtosUsb2Protocol.OP_IQ_STOP -> buildOkReply(opcode, seq, buildIqStatusPayload(0))
                    else -> buildOkReply(opcode, seq, ByteArray(0))
                }
            }
            val client = KtosUsb2Client(KtosUsb2Transport(backend))
            val errRef = AtomicReference<Throwable?>(null)
            val startGate = CountDownLatch(1)

            val tStart = Thread {
                startGate.await()
                try {
                    client.startScreenMirror(onFrame = {})
                } catch (_: KtosException) {
                    // Expected when closed concurrently.
                } catch (t: Throwable) {
                    errRef.set(t)
                }
            }
            val tClose = Thread {
                startGate.await()
                Thread.sleep(2L)
                client.close()
            }
            tStart.start()
            tClose.start()
            startGate.countDown()
            tStart.join(3_000L)
            tClose.join(3_000L)

            assertEquals("Unexpected exception (e.g. RejectedExecutionException)", null, errRef.get())
            assertFalse("Native UAF detected", backend.uafDetected.get())
            assertFalse("Screen mirror remained active after close()", client.isScreenMirrorActive)
            assertFalse(client.isOpen)
        }
    }

    @Test
    fun netBridgeStartStopRaceNeverLeavesZombieThreadOrPostStopPolls() {
        val postStopPolls = AtomicInteger(0)
        val stopped = AtomicBoolean(false)
        val channel = object : KtosUsb2RpcChannel {
            override val isOpen: Boolean = true
            override fun rpc(opcode: Int, payload: ByteArray?, timeoutMs: Int): KtosUsb2Protocol.CtrlReply {
                if (opcode == KtosUsb2Protocol.OP_NET_POLL && stopped.get()) {
                    postStopPolls.incrementAndGet()
                }
                val rep = ByteBuffer.allocate(KtosUsb2Protocol.NET_POLL_REP_BYTES)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(KtosUsb2Protocol.CTRL_VERSION)
                    .putInt(KtosUsb2Protocol.NET_ACT_NONE)
                    .putInt(0)
                    .putInt(0)
                    .putInt(KtosUsb2Protocol.NET_RING_BYTES)
                    .putInt(0)
                    .putInt(0)
                    .putInt(0)
                    .array()
                return KtosUsb2Protocol.CtrlReply(opcode, 1, 0, rep)
            }
        }

        val cfg = KtosNetBridgeConfig(pollIntervalIdleMs = 5L, heartbeatIntervalMs = 50L)
        repeat(60) {
            stopped.set(false)
            val bridge = KtosUsb2NetBridge(channel, cfg)
            val gate = CountDownLatch(1)
            val t1 = Thread {
                gate.await()
                bridge.start()
            }
            val t2 = Thread {
                gate.await()
                bridge.stop()
            }
            t1.start()
            t2.start()
            gate.countDown()
            t1.join(3_000L)
            t2.join(3_000L)
            bridge.stop()
            assertFalse("Bridge still reports running after stop()", bridge.isRunning)
        }

        stopped.set(true)
        Thread.sleep(60L)
        assertEquals("Zombie net bridge polled channel after stop()", 0, postStopPolls.get())

        val liveNetThreads = Thread.getAllStackTraces().keys.count {
            it.isAlive && (it.name == "ktos-usb2-net-bridge" || it.name == "ktos-usb2-net-http")
        }
        assertEquals("Leaked net bridge threads", 0, liveNetThreads)
    }

    @Test
    fun stopScreenMirrorAndStartIqStreamSerializeCleanly() {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val stopStarted = CountDownLatch(1)
        val backend = FakeUsbBackend(iqDrainDelayMs = 80L, requestWaitDelayMs = 15L) { opcode, seq, _ ->
            when (opcode) {
                KtosUsb2Protocol.OP_SCREEN_START -> {
                    events.add("SCREEN_START")
                    buildOkReply(opcode, seq, buildScreenStatusPayload(1))
                }
                KtosUsb2Protocol.OP_SCREEN_STOP -> {
                    events.add("SCREEN_STOP")
                    stopStarted.countDown()
                    Thread.sleep(60L)
                    buildOkReply(opcode, seq, buildScreenStatusPayload(0))
                }
                KtosUsb2Protocol.OP_IQ_START -> {
                    events.add("IQ_START")
                    buildOkReply(opcode, seq, buildIqStatusPayload(1))
                }
                KtosUsb2Protocol.OP_IQ_STOP -> {
                    events.add("IQ_STOP")
                    buildOkReply(opcode, seq, buildIqStatusPayload(0))
                }
                else -> buildOkReply(opcode, seq, ByteArray(0))
            }
        }
        val client = KtosUsb2Client(KtosUsb2Transport(backend))
        try {
            client.startScreenMirror(onFrame = {})
            val stopThread = Thread { client.stopScreenMirror() }
            stopThread.start()
            assertTrue(stopStarted.await(2, TimeUnit.SECONDS))

            val iqThread = Thread {
                client.startIqStream(
                    config = KtosIqConfig(KtosIqMode.TEST, KtosIqCodec.CS16, 100_000_000L, 2_000_000),
                    onFrame = {}
                )
            }
            iqThread.start()
            stopThread.join(3_000L)
            iqThread.join(3_000L)

            val stopIdx = events.indexOf("SCREEN_STOP")
            val iqIdx = events.indexOf("IQ_START")
            assertTrue("Expected SCREEN_STOP before IQ_START: $events", stopIdx >= 0 && iqIdx > stopIdx)
            assertFalse("Dual AIO readers coexisted", backend.maxConcurrentAioLoops.get() > 1)
            assertFalse("Native UAF detected", backend.uafDetected.get())
        } finally {
            client.close()
        }
    }

    private fun buildModeStatusPayload(
        mode: KtosUsb2Mode,
        flags: Int,
        activeMask: Int,
        epoch: Int
    ): ByteArray {
        val bb = ByteBuffer.allocate(KtosUsb2Protocol.MODE_STATUS_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(KtosUsb2Protocol.CTRL_VERSION)
        bb.putInt(mode.code)
        bb.putInt(flags)
        bb.putInt(activeMask)
        bb.putInt(
            if (mode == KtosUsb2Mode.PURE_DATA) KtosUsb2Protocol.PURE_DATA_ALLOWED_MASK
            else KtosUsb2Protocol.SCREEN_MIRROR_ALLOWED_MASK
        )
        bb.putInt(0)
        bb.putInt(epoch)
        bb.putInt(0)
        return bb.array()
    }

    private fun buildSubStatusPayload(
        mode: KtosUsb2Mode,
        modeFlags: Int,
        activeMask: Int
    ): ByteArray {
        val bb = ByteBuffer.allocate(KtosUsb2Protocol.SUB_STATUS_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(KtosUsb2Protocol.CTRL_VERSION)
        bb.putInt(mode.code)
        bb.putInt(modeFlags)
        bb.putInt(activeMask)
        bb.putInt(
            if (mode == KtosUsb2Mode.PURE_DATA) KtosUsb2Protocol.PURE_DATA_ALLOWED_MASK
            else KtosUsb2Protocol.SCREEN_MIRROR_ALLOWED_MASK
        )
        bb.putInt(KtosUsb2BwLevel.OK.code)
        bb.putInt(0)
        bb.putInt(KtosUsb2Protocol.WIRE_BUDGET_BPS)
        bb.putInt(500_000)
        bb.putInt(500_000)
        bb.putInt(0)
        bb.putInt(0)
        bb.putLong(10L)
        bb.putLong(0L)
        return bb.array()
    }

    private fun buildKtlPacket(seq: Int, stream: KtosUsb2Stream, payload: ByteArray, detail: Int = 0): ByteArray {
        val bb = ByteBuffer.allocate(KtosUsb2Protocol.TELEM_FRAME_HDR_BYTES + payload.size)
            .order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(KtosUsb2Protocol.TELEM_FRAME_MAGIC)
        bb.putInt(seq)
        bb.putLong(1_000_000L + seq * 1000L)
        bb.putShort(stream.id.toShort())
        bb.put(KtosUsb2Protocol.TELEM_FMT_BINARY.toByte())
        bb.put(0)
        bb.putInt(payload.size)
        bb.putInt(0)
        bb.putInt(detail)
        bb.put(payload)
        return bb.array()
    }

    @Test
    fun unifiedEp3DemuxesInterleavedScreenAndTelemetryOnSingleAioLoop() {
        val backend = FakeUsbBackend(requestWaitDelayMs = 10L) { opcode, seq, _ ->
            when (opcode) {
                KtosUsb2Protocol.OP_SCREEN_START -> buildOkReply(opcode, seq, buildScreenStatusPayload(1))
                KtosUsb2Protocol.OP_SCREEN_STOP -> buildOkReply(opcode, seq, buildScreenStatusPayload(0))
                KtosUsb2Protocol.OP_SUB_SET -> buildOkReply(
                    opcode,
                    seq,
                    buildSubStatusPayload(
                        KtosUsb2Mode.SCREEN_MIRROR,
                        0,
                        KtosUsb2Stream.SCREEN.bit or KtosUsb2Stream.POWER.bit
                    )
                )
                else -> buildOkReply(opcode, seq, ByteArray(0))
            }
        }
        val client = KtosUsb2Client(KtosUsb2Transport(backend))
        val screenGot = CountDownLatch(1)
        val powerGot = CountDownLatch(1)
        val rxPowerMv = AtomicInteger(0)

        try {
            client.setTelemetryListener({ f ->
                if (f.stream == KtosUsb2Stream.POWER && f.power != null) {
                    rxPowerMv.set(f.power!!.batteryMv)
                    powerGot.countDown()
                }
            })
            client.subscribePower(rateHz = 5)
            client.startScreenMirror(onFrame = { screenGot.countDown() })

            // Queue 1 KTL1 POWER packet + 1 KSC1 2x2 RAW keyframe packet on the single EP3 pipe.
            val pwrPayload = ByteBuffer.allocate(KtosUsb2Protocol.POWER_SAMPLE_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN).apply {
                    put(1); put(92); put(0); put(3)
                    putShort(8123); putShort(0); putShort(5000); putShort(100)
                    putInt(666666); putInt(2); putInt(0); putLong(0L)
                }.array()
            val scrPkt = ByteBuffer.allocate(KtosUsb2Protocol.SCREEN_CHUNK_HDR_BYTES + 8)
                .order(ByteOrder.LITTLE_ENDIAN).apply {
                    putInt(KtosUsb2Protocol.SCREEN_FRAME_MAGIC)
                    putInt(1)
                    putShort(0); putShort(0); putShort(2); putShort(2)
                    putShort(0); putShort(1)
                    put(KtosScreenPixelFormat.RGB565.code.toByte())
                    put(KtosScreenCodec.RAW.code.toByte())
                    put(KtosUsb2Protocol.SCREEN_CHUNK_KEYFRAME.toByte())
                    put(0)
                    putInt(8); putInt(8)
                    putShort(0x1234); putShort(0x5678); putShort(0x1111); putShort(0x2222)
                }.array()

            backend.ep3PendingPackets.add(buildKtlPacket(1, KtosUsb2Stream.POWER, pwrPayload))
            backend.ep3PendingPackets.add(scrPkt)

            assertTrue("Expected KTL1 power frame", powerGot.await(2, TimeUnit.SECONDS))
            assertTrue("Expected KSC1 screen frame", screenGot.await(2, TimeUnit.SECONDS))
            assertEquals(8123, rxPowerMv.get())
            assertEquals("Must use exactly one unified EP3 AIO loop", 1, backend.maxConcurrentAioLoops.get())
            assertEquals(1L, client.telemStreamStats().frames)
        } finally {
            client.close()
        }
        assertFalse("Native UAF detected", backend.uafDetected.get())
    }

    @Test
    fun pureDataKeepaliveDetectsLocalEscapeAndCloseRestoresScreenMirror() {
        val escapedOnDevice = AtomicBoolean(false)
        val curMode = AtomicReference(KtosUsb2Mode.SCREEN_MIRROR)
        val modeChanges = Collections.synchronizedList(mutableListOf<KtosUsb2ModeStatus>())

        val backend = FakeUsbBackend(requestWaitDelayMs = 10L) { opcode, seq, payload ->
            when (opcode) {
                KtosUsb2Protocol.OP_MODE_SET -> {
                    val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
                    bb.int // version
                    val target = KtosUsb2Mode.fromCode(bb.int)
                    curMode.set(target)
                    escapedOnDevice.set(false)
                    val fl = if (target == KtosUsb2Mode.PURE_DATA) {
                        KtosUsb2Protocol.MODE_FLAG_UI_LOCKED or KtosUsb2Protocol.MODE_FLAG_FULLSCREEN
                    } else 0
                    buildOkReply(opcode, seq, buildModeStatusPayload(target, fl, 0, 2))
                }
                KtosUsb2Protocol.OP_SUB_STATUS -> {
                    val esc = escapedOnDevice.get()
                    val m = if (esc) KtosUsb2Mode.SCREEN_MIRROR else curMode.get()
                    val fl = when {
                        esc -> KtosUsb2Protocol.MODE_FLAG_LOCAL_ESCAPED
                        m == KtosUsb2Mode.PURE_DATA ->
                            KtosUsb2Protocol.MODE_FLAG_UI_LOCKED or KtosUsb2Protocol.MODE_FLAG_FULLSCREEN
                        else -> 0
                    }
                    buildOkReply(opcode, seq, buildSubStatusPayload(m, fl, 0))
                }
                KtosUsb2Protocol.OP_SUB_SET -> buildOkReply(
                    opcode,
                    seq,
                    buildSubStatusPayload(curMode.get(), 0, 0)
                )
                KtosUsb2Protocol.OP_IQ_START -> {
                    if (curMode.get() != KtosUsb2Mode.PURE_DATA) {
                        buildOkReply(opcode, seq, buildIqStatusPayload(0), status = KtosUsb2Protocol.ERR_EPERM)
                    } else {
                        buildOkReply(opcode, seq, buildIqStatusPayload(2))
                    }
                }
                else -> buildOkReply(opcode, seq, ByteArray(0))
            }
        }
        val client = KtosUsb2Client(KtosUsb2Transport(backend))
        client.setModeChangedListener { modeChanges.add(it) }

        try {
            // In SCREEN_MIRROR, OP_IQ_START throws typed KtosModeConflictException (-EPERM).
            var threwConflict = false
            try {
                client.startIqStream(
                    KtosIqConfig(KtosIqMode.TEST, KtosIqCodec.CS16, 100_000_000L, 2_000_000),
                    onFrame = {}
                )
            } catch (e: KtosModeConflictException) {
                threwConflict = (e.code == KtosUsb2Protocol.ERR_EPERM)
            }
            assertTrue("Expected KtosModeConflictException on -EPERM", threwConflict)

            // Switch to PURE_DATA (with no IQ or Screen) -> keepalive MUST still poll OP_SUB_STATUS!
            val pd = client.setUsb2Mode(KtosUsb2Mode.PURE_DATA, keepBgSubs = true)
            assertEquals(KtosUsb2Mode.PURE_DATA, pd.mode)
            assertTrue(pd.uiLocked && pd.fullscreen)

            // Simulate hardware F5 escape on KC908 -> next keepalive tick detects & notifies once.
            escapedOnDevice.set(true)
            client.runKeepaliveTick()
            client.runKeepaliveTick()
            assertEquals(KtosUsb2Mode.SCREEN_MIRROR, client.currentUsb2Mode)
            assertEquals("Escape listener should fire exactly once per escape", 1, modeChanges.size)
            assertTrue(modeChanges[0].localEscaped)

            // Re-enter PURE_DATA, then close() -> close() MUST restore SCREEN_MIRROR automatically.
            client.setUsb2Mode(KtosUsb2Mode.PURE_DATA, keepBgSubs = false)
            assertEquals(KtosUsb2Mode.PURE_DATA, curMode.get())
        } finally {
            client.close()
        }
        assertEquals("close() must restore KC908 back to SCREEN_MIRROR", KtosUsb2Mode.SCREEN_MIRROR, curMode.get())
        assertFalse("Native UAF detected", backend.uafDetected.get())
    }

    @Test
    fun unifiedEp3DemuxesInterleavedIqDemodAndSpectrumReceiverFrames() {
        val backend = FakeUsbBackend(requestWaitDelayMs = 10L) { opcode, seq, _ ->
            when (opcode) {
                KtosUsb2Protocol.OP_MODE_SET -> buildOkReply(
                    opcode,
                    seq,
                    buildModeStatusPayload(
                        KtosUsb2Mode.PURE_DATA,
                        KtosUsb2Protocol.MODE_FLAG_UI_LOCKED or KtosUsb2Protocol.MODE_FLAG_FULLSCREEN,
                        0,
                        1
                    )
                )
                KtosUsb2Protocol.OP_SUB_SET -> buildOkReply(
                    opcode,
                    seq,
                    buildSubStatusPayload(
                        KtosUsb2Mode.PURE_DATA,
                        KtosUsb2Protocol.MODE_FLAG_UI_LOCKED,
                        KtosUsb2Stream.SPECTRUM.bit or KtosUsb2Stream.RECEIVER.bit or KtosUsb2Stream.IQ.bit
                    )
                )
                KtosUsb2Protocol.OP_IQ_START -> buildOkReply(opcode, seq, buildIqStatusPayload(2))
                KtosUsb2Protocol.OP_IQ_STOP -> buildOkReply(opcode, seq, buildIqStatusPayload(0))
                else -> buildOkReply(opcode, seq, ByteArray(0))
            }
        }
        val transport = KtosUsb2Transport(backend)
        val client = KtosUsb2Client(transport)
        val iqGot = CountDownLatch(1)
        val demodGot = CountDownLatch(1)
        val specGot = CountDownLatch(1)
        val rxGot = CountDownLatch(1)

        try {
            client.setUsb2Mode(KtosUsb2Mode.PURE_DATA, keepBgSubs = false)
            client.setTelemetryListener({ f ->
                when (f.stream) {
                    KtosUsb2Stream.SPECTRUM -> if (f.spectrum != null && f.spectrum!!.binCount == 4) specGot.countDown()
                    KtosUsb2Stream.RECEIVER -> if (f.receiver != null && f.receiver!!.centerFreqHz == 433_920_000L) rxGot.countDown()
                    else -> Unit
                }
            })
            client.subscribeSpectrum(rateHz = 10, centerFreqHz = 433_920_000L, spanHz = 2_000_000, bins = 256)
            client.subscribeReceiver(rateHz = 10, centerFreqHz = 433_920_000L, spanHz = 2_000_000)
            transport.startDemodReader(onFrame = { f ->
                if (f.channels == 1 && f.frameCount == 4 && f.pcm16[0] == 1234.toShort()) {
                    demodGot.countDown()
                }
            })
            client.startIqStream(
                KtosIqConfig(KtosIqMode.TEST, KtosIqCodec.CS16, 433_920_000L, 2_000_000),
                onFrame = { f ->
                    if (f.sampleCount == 4 && f.iq[0] == 100.toShort() && f.iq[1] == (-200).toShort()) {
                        iqGot.countDown()
                    }
                }
            )

            // Queue interleaved KIQ1 + KDM1 + KTL1(SPECTRUM) + KTL1(RECEIVER) on single EP3 pipe.
            val iqPkt = ByteBuffer.allocate(KtosUsb2Protocol.IQ_FRAME_HDR_BYTES + 16)
                .order(ByteOrder.LITTLE_ENDIAN).apply {
                    putInt(KtosUsb2Protocol.IQ_FRAME_MAGIC)
                    putInt(0) // seq=0 syncs immediately
                    putLong(433_920_000L); putInt(2_000_000); putShort(4)
                    put(KtosIqCodec.CS16.code.toByte()); put(0)
                    putInt(16); putInt(0)
                    putShort(100); putShort(-200)
                    repeat(3) { putShort(0); putShort(0) }
                }.array()
            val demodPkt = ByteBuffer.allocate(KtosUsb2Protocol.DEMOD_FRAME_HDR_BYTES + 8)
                .order(ByteOrder.LITTLE_ENDIAN).apply {
                    putInt(KtosUsb2Protocol.DEMOD_FRAME_MAGIC)
                    putInt(1); putLong(433_920_000L); putInt(32_000)
                    putShort(4); put(1); put(1); put(0); put(0); putShort(-500); putInt(8)
                    putShort(1234); putShort(0); putShort(0); putShort(0)
                }.array()
            val specPayload = ByteBuffer.allocate(KtosUsb2Protocol.SPECTRUM_SAMPLE_HDR_BYTES + 8)
                .order(ByteOrder.LITTLE_ENDIAN).apply {
                    putLong(432_920_000L); putLong(434_920_000L); putLong(433_920_000L)
                    putInt(2_000_000); putInt(10_000); putInt(1)
                    putShort(4); put(2); put(0x05)
                    putShort(-5000); putShort(-9500); putInt(2)
                    repeat(4) { putShort(-8000) }
                }.array()
            val rxPayload = ByteBuffer.allocate(KtosUsb2Protocol.RECEIVER_SAMPLE_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN).apply {
                    putLong(433_920_000L); putLong(433_920_000L); putInt(2_000_000); putInt(12_500); putInt(2_000_000)
                    put(1); put(2); put(0); put(0); put(20); put(1); put(1); put(0x09)
                    putShort(-6100); putShort(-6100); putInt(1); putInt(0)
                }.array()

            backend.ep3PendingPackets.add(iqPkt)
            backend.ep3PendingPackets.add(demodPkt)
            backend.ep3PendingPackets.add(buildKtlPacket(1, KtosUsb2Stream.SPECTRUM, specPayload))
            backend.ep3PendingPackets.add(buildKtlPacket(2, KtosUsb2Stream.RECEIVER, rxPayload))

            assertTrue("Expected KIQ1 frame", iqGot.await(2, TimeUnit.SECONDS))
            assertTrue("Expected KDM1 frame", demodGot.await(2, TimeUnit.SECONDS))
            assertTrue("Expected KTL1 SPECTRUM frame", specGot.await(2, TimeUnit.SECONDS))
            assertTrue("Expected KTL1 RECEIVER frame", rxGot.await(2, TimeUnit.SECONDS))
            assertEquals("Single unified AIO loop required", 1, backend.maxConcurrentAioLoops.get())
        } finally {
            client.close()
        }
        assertFalse("Native UAF detected", backend.uafDetected.get())
    }

    @Test
    fun stickyLocalEscapedDoesNotDoubleFireOrStarveScreenMirrorRearm() {
        val curMode = AtomicReference(KtosUsb2Mode.SCREEN_MIRROR)
        val stickyEscaped = AtomicBoolean(false)
        val screenSubActive = AtomicBoolean(false)
        val screenStarts = AtomicInteger(0)
        val epoch = AtomicInteger(1)
        val modeChanges = java.util.Collections.synchronizedList(ArrayList<KtosUsb2ModeStatus>())
        val eventSeen = CountDownLatch(1)

        val backend = FakeUsbBackend(requestWaitDelayMs = 10L) { opcode, seq, payload ->
            val mode = curMode.get()
            val flags = when {
                mode == KtosUsb2Mode.PURE_DATA ->
                    KtosUsb2Protocol.MODE_FLAG_UI_LOCKED or KtosUsb2Protocol.MODE_FLAG_FULLSCREEN
                stickyEscaped.get() -> KtosUsb2Protocol.MODE_FLAG_LOCAL_ESCAPED
                else -> 0
            }
            val mask = (if (screenSubActive.get()) KtosUsb2Stream.SCREEN.bit else 0) or
                KtosUsb2Stream.EVENTS.bit
            when (opcode) {
                KtosUsb2Protocol.OP_PING -> {
                    val json = """{"ok":true,"enabled":true,"subscriptions":true,"pure_data":true,""" +
                        """"mode":${mode.code},"mode_flags":$flags,"active_mask":$mask}"""
                    buildOkReply(opcode, seq, json.toByteArray(Charsets.UTF_8))
                }
                KtosUsb2Protocol.OP_MODE_GET ->
                    buildOkReply(opcode, seq, buildModeStatusPayload(mode, flags, mask, epoch.get()))
                KtosUsb2Protocol.OP_MODE_SET -> {
                    val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
                    bb.int // version
                    val target = KtosUsb2Mode.fromCode(bb.int)
                    curMode.set(target)
                    stickyEscaped.set(false) // Only OP_MODE_SET clears LOCAL_ESCAPED in firmware
                    if (target == KtosUsb2Mode.PURE_DATA) screenSubActive.set(false)
                    val ep = epoch.incrementAndGet()
                    val newFlags = if (target == KtosUsb2Mode.PURE_DATA) {
                        KtosUsb2Protocol.MODE_FLAG_UI_LOCKED or KtosUsb2Protocol.MODE_FLAG_FULLSCREEN
                    } else {
                        0
                    }
                    buildOkReply(opcode, seq, buildModeStatusPayload(target, newFlags, mask, ep))
                }
                KtosUsb2Protocol.OP_SUB_STATUS, KtosUsb2Protocol.OP_SUB_SET ->
                    buildOkReply(opcode, seq, buildSubStatusPayload(mode, flags, mask))
                KtosUsb2Protocol.OP_SCREEN_START -> {
                    // Firmware do_screen_start() does NOT clear sticky LOCAL_ESCAPED.
                    screenStarts.incrementAndGet()
                    screenSubActive.set(true)
                    buildOkReply(opcode, seq, buildScreenStatusPayload(1))
                }
                KtosUsb2Protocol.OP_SCREEN_STOP -> {
                    screenSubActive.set(false)
                    buildOkReply(opcode, seq, buildScreenStatusPayload(0))
                }
                else -> buildOkReply(opcode, seq, ByteArray(0))
            }
        }

        val client = KtosUsb2Client(KtosUsb2Transport(backend))
        client.setModeChangedListener { modeChanges.add(it) }
        client.setEventListener { ev ->
            if (ev.eventType == KtosUsb2EventType.MODE_CHANGED && ev.isLocalEscape) {
                eventSeen.countDown()
            }
        }

        try {
            // 1) Enter PURE_DATA and subscribe to EVENTS so EP3 KTL1 reader is attached.
            client.setUsb2Mode(KtosUsb2Mode.PURE_DATA, keepBgSubs = true)
            client.subscribeEvents(500)

            // 2) Simulate hardware F5 escape: mode -> SCREEN_MIRROR, LOCAL_ESCAPED sticky, epoch bumps.
            curMode.set(KtosUsb2Mode.SCREEN_MIRROR)
            stickyEscaped.set(true)
            epoch.incrementAndGet()

            // First keepalive detects F5 escape -> notifies listener once.
            client.runKeepaliveTick()
            assertEquals("First keepalive must notify escape once", 1, modeChanges.size)
            assertTrue(modeChanges[0].localEscaped)

            // Listener/app calls getUsb2Mode(), updating cachedModeEpoch to the bumped value.
            val polledMode = client.getUsb2Mode()
            assertEquals(KtosUsb2Mode.SCREEN_MIRROR, polledMode.mode)
            assertTrue(polledMode.localEscaped)

            // Subsequent keepalive tick AND delayed KTL1 EVT_MODE_CHANGED must NOT double-fire.
            client.runKeepaliveTick()
            val evtPayload = ByteBuffer.allocate(KtosUsb2Protocol.EVENT_PAYLOAD_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN).apply {
                    putInt(KtosUsb2EventType.MODE_CHANGED.code)
                    putInt(KtosUsb2Mode.SCREEN_MIRROR.code)
                    putInt(KtosUsb2BwLevel.OK.code)
                    putInt(0) // warnFlags
                    putInt(0) // totalWireBps
                    putInt(KtosUsb2Protocol.WIRE_BUDGET_BPS)
                    putInt(0) // estimatedBps
                    putInt(KtosUsb2Protocol.MODE_FLAG_LOCAL_ESCAPED) // detailCode = local F5 escape flag
                    putLong(0L) // droppedTotal
                    putLong(1L) // eventSeq
                }.array()
            backend.ep3PendingPackets.add(buildKtlPacket(1, KtosUsb2Stream.EVENTS, evtPayload))
            assertTrue("Expected KTL1 EVT_MODE_CHANGED delivery", eventSeen.await(2, TimeUnit.SECONDS))
            assertEquals("Epoch bump + queued KTL1 event must not double-fire escape", 1, modeChanges.size)

            // 3) Switch directly to Screen Mirror without OP_MODE_SET (LOCAL_ESCAPED stays sticky!).
            client.startScreenMirror(KtosScreenConfig(), onFrame = { _ -> })
            assertEquals(1, screenStarts.get())

            // Simulate Screen stream drop on device -> keepalive MUST still reach auto-rearm!
            screenSubActive.set(false)
            client.runKeepaliveTick()
            assertEquals("Sticky LOCAL_ESCAPED must not starve Screen Mirror auto-rearm", 2, screenStarts.get())
            assertEquals("Screen Mirror keepalive must not fire spurious escape", 1, modeChanges.size)

            // 4) Re-enter PURE_DATA, then F5 escape a second time -> must notify once again.
            client.setUsb2Mode(KtosUsb2Mode.PURE_DATA, keepBgSubs = true)
            curMode.set(KtosUsb2Mode.SCREEN_MIRROR)
            stickyEscaped.set(true)
            epoch.incrementAndGet()
            client.runKeepaliveTick()
            assertEquals("Second F5 escape after re-entering PURE_DATA must fire once", 2, modeChanges.size)
        } finally {
            client.close()
        }

        // 5) Fresh client connecting while LOCAL_ESCAPED is still sticky on device:
        //    getUsb2Mode() observes it without spurious escape and Screen Mirror auto-rearm still works.
        curMode.set(KtosUsb2Mode.SCREEN_MIRROR)
        stickyEscaped.set(true)
        screenSubActive.set(false)
        screenStarts.set(0)
        val freshBackend = FakeUsbBackend(requestWaitDelayMs = 10L) { opcode, seq, _ ->
            val mode = curMode.get()
            val flags = if (stickyEscaped.get()) KtosUsb2Protocol.MODE_FLAG_LOCAL_ESCAPED else 0
            val mask = if (screenSubActive.get()) KtosUsb2Stream.SCREEN.bit else 0
            when (opcode) {
                KtosUsb2Protocol.OP_MODE_GET ->
                    buildOkReply(opcode, seq, buildModeStatusPayload(mode, flags, mask, epoch.get()))
                KtosUsb2Protocol.OP_SUB_STATUS ->
                    buildOkReply(opcode, seq, buildSubStatusPayload(mode, flags, mask))
                KtosUsb2Protocol.OP_SCREEN_START -> {
                    screenStarts.incrementAndGet()
                    screenSubActive.set(true)
                    buildOkReply(opcode, seq, buildScreenStatusPayload(1))
                }
                KtosUsb2Protocol.OP_SCREEN_STOP -> {
                    screenSubActive.set(false)
                    buildOkReply(opcode, seq, buildScreenStatusPayload(0))
                }
                else -> buildOkReply(opcode, seq, ByteArray(0))
            }
        }
        val freshChanges = java.util.Collections.synchronizedList(ArrayList<KtosUsb2ModeStatus>())
        val freshClient = KtosUsb2Client(KtosUsb2Transport(freshBackend))
        freshClient.setModeChangedListener { freshChanges.add(it) }
        try {
            val mst = freshClient.getUsb2Mode()
            assertEquals(KtosUsb2Mode.SCREEN_MIRROR, mst.mode)
            assertTrue(mst.localEscaped)
            freshClient.startScreenMirror(KtosScreenConfig(), onFrame = { _ -> })
            assertEquals(1, screenStarts.get())
            screenSubActive.set(false)
            freshClient.runKeepaliveTick()
            assertEquals("Fresh client with sticky LOCAL_ESCAPED must still re-arm Screen Mirror", 2, screenStarts.get())
            assertEquals("Fresh client must not fire spurious escape for pre-existing sticky flag", 0, freshChanges.size)
        } finally {
            freshClient.close()
        }
        assertFalse("Native UAF detected", freshBackend.uafDetected.get())
        assertFalse("Native UAF detected", backend.uafDetected.get())
    }

    @Test
    fun staleQueuedModeEventsAreIgnoredAfterPureDataEntry() {
        val curMode = AtomicReference(KtosUsb2Mode.SCREEN_MIRROR)
        val lastEventSeq = AtomicInteger(10)
        val modeChanges = Collections.synchronizedList(ArrayList<KtosUsb2ModeStatus>())
        val rawEventsSeen = CountDownLatch(3)

        fun buildEventBytes(mode: KtosUsb2Mode, detail: Int, eventSeq: Long): ByteArray =
            ByteBuffer.allocate(KtosUsb2Protocol.EVENT_PAYLOAD_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN).apply {
                    putInt(KtosUsb2EventType.MODE_CHANGED.code)
                    putInt(mode.code)
                    putInt(KtosUsb2BwLevel.OK.code)
                    putInt(0) // warnFlags
                    putInt(0) // totalWireBps
                    putInt(KtosUsb2Protocol.WIRE_BUDGET_BPS)
                    putInt(0) // estimatedBps
                    putInt(detail)
                    putLong(0L)
                    putLong(eventSeq)
                }.array()

        val backend = FakeUsbBackend(requestWaitDelayMs = 10L) { opcode, seq, payload ->
            when (opcode) {
                KtosUsb2Protocol.OP_MODE_SET -> {
                    val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
                    bb.int // version
                    val target = KtosUsb2Mode.fromCode(bb.int)
                    curMode.set(target)
                    lastEventSeq.incrementAndGet() // Firmware pushes EVT_MODE_CHANGED into last_event
                    val fl = if (target == KtosUsb2Mode.PURE_DATA) {
                        KtosUsb2Protocol.MODE_FLAG_UI_LOCKED or KtosUsb2Protocol.MODE_FLAG_FULLSCREEN
                    } else {
                        0
                    }
                    buildOkReply(opcode, seq, buildModeStatusPayload(target, fl, 0, 2))
                }
                KtosUsb2Protocol.OP_SUB_POLL -> {
                    val evBytes = buildEventBytes(
                        curMode.get(),
                        curMode.get().code,
                        lastEventSeq.get().toLong()
                    )
                    val rep = ByteBuffer.allocate(KtosUsb2Protocol.SUB_POLL_REP_BYTES + evBytes.size)
                        .order(ByteOrder.LITTLE_ENDIAN).apply {
                            putInt(KtosUsb2Protocol.CTRL_VERSION)
                            putInt(KtosUsb2Stream.EVENTS.id)
                            putInt(1) // valid
                            putInt(evBytes.size)
                            putLong(123456L)
                            put(evBytes)
                        }.array()
                    buildOkReply(opcode, seq, rep)
                }
                KtosUsb2Protocol.OP_SUB_SET, KtosUsb2Protocol.OP_SUB_STATUS -> {
                    val m = curMode.get()
                    val fl = if (m == KtosUsb2Mode.PURE_DATA) KtosUsb2Protocol.MODE_FLAG_UI_LOCKED else 0
                    buildOkReply(opcode, seq, buildSubStatusPayload(m, fl, KtosUsb2Stream.EVENTS.bit))
                }
                else -> buildOkReply(opcode, seq, ByteArray(0))
            }
        }

        val client = KtosUsb2Client(KtosUsb2Transport(backend))
        client.setModeChangedListener { modeChanges.add(it) }
        client.setEventListener { ev ->
            if (ev.eventType == KtosUsb2EventType.MODE_CHANGED) {
                rawEventsSeen.countDown()
            }
        }

        try {
            // Enter PURE_DATA (lastEventSeq becomes 11) and subscribe EVENTS (baseline = 11).
            client.setUsb2Mode(KtosUsb2Mode.PURE_DATA, keepBgSubs = true)
            client.subscribeEvents(500)

            // Firmware flushes 2 stale historical events (#10 SCREEN_MIRROR + #11 PURE_DATA echo)
            // followed by 1 real live F5 escape (#12 SCREEN_MIRROR + LOCAL_ESCAPED).
            backend.ep3PendingPackets.add(
                buildKtlPacket(1, KtosUsb2Stream.EVENTS, buildEventBytes(KtosUsb2Mode.SCREEN_MIRROR, 0, 10L))
            )
            backend.ep3PendingPackets.add(
                buildKtlPacket(2, KtosUsb2Stream.EVENTS, buildEventBytes(KtosUsb2Mode.PURE_DATA, 1, 11L))
            )
            backend.ep3PendingPackets.add(
                buildKtlPacket(
                    3,
                    KtosUsb2Stream.EVENTS,
                    buildEventBytes(KtosUsb2Mode.SCREEN_MIRROR, KtosUsb2Protocol.MODE_FLAG_LOCAL_ESCAPED, 12L)
                )
            )

            assertTrue("Expected all 3 raw KTL1 events", rawEventsSeen.await(2, TimeUnit.SECONDS))
            assertEquals("Stale #10/#11 must be ignored; only live #12 escape should fire", 1, modeChanges.size)
            assertTrue("Only callback must be the live F5 escape", modeChanges[0].localEscaped)
            assertEquals(KtosUsb2Mode.SCREEN_MIRROR, client.currentUsb2Mode)
        } finally {
            client.close()
        }
        assertFalse("Native UAF detected", backend.uafDetected.get())
    }
}
