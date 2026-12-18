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
            private val initDone = AtomicBoolean(false)

            override fun initialize(): Boolean {
                enterOp()
                try {
                    if (clientData == null && initDone.compareAndSet(false, true)) {
                        // Count live reader only once per 8-req batch via slot 0? Track in close() below.
                    }
                    return true
                } finally {
                    leaveOp()
                }
            }

            override fun queue(buffer: ByteBuffer): Boolean {
                enterOp()
                try {
                    if (clientData == 0) {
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
                    if (clientData == 0) {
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
}
