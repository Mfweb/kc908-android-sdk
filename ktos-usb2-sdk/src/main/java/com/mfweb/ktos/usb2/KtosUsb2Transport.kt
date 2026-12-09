/*
 * Copyright (c) 2026 Mfweb <h@i2s.io>
 * SPDX-License-Identifier: MIT
 *
 * @file KtosUsb2Transport.kt
 * @module host/android/sdk/ktos-usb2-sdk
 * @brief Android UsbManager FunctionFS endpoint discovery, framed RPC transport, and async EP3 streaming
 * @author Mfweb <h@i2s.io>
 * @date 2026-12-03
 */
package com.mfweb.ktos.usb2

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Minimal framed control RPC channel abstraction implemented by [KtosUsb2Transport].
 * Kept public so bridge components such as [KtosUsb2NetBridge] can be exercised in JVM tests.
 */
interface KtosUsb2RpcChannel {
    val isOpen: Boolean
    fun rpc(
        opcode: Int,
        payload: ByteArray? = null,
        timeoutMs: Int = KtosUsb2Transport.DEFAULT_CTRL_TIMEOUT_MS
    ): KtosUsb2Protocol.CtrlReply
}

/**
 * Low-level Android USB Host (OTG) transport for KTOS USB 2.0 High-Speed FunctionFS.
 *
 * Matches vendor-specific interface (class=0xFF, subclass=0x90, protocol=0x08) and
 * discovers its three Bulk endpoints by descriptor order & direction (never hardcoded
 * endpoint addresses, because composite gadgets dynamically reassign bEndpointAddress).
 */
class KtosUsb2Transport private constructor(
    val device: UsbDevice,
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val epCtrlIn: UsbEndpoint,
    private val epCtrlOut: UsbEndpoint,
    private val epIqIn: UsbEndpoint
) : Closeable, KtosUsb2RpcChannel {

    val endpointInfo: KtosEndpointInfo = KtosEndpointInfo(
        interfaceNumber = usbInterface.id,
        ctrlInAddress = epCtrlIn.address,
        ctrlOutAddress = epCtrlOut.address,
        iqInAddress = epIqIn.address
    )

    private val closed = AtomicBoolean(false)
    private val ctrlLock = Any()
    private val seqGen = AtomicInteger(0)
    private val ctrlRxBuf = ByteArray(KtosUsb2Protocol.CTRL_HDR_BYTES + KtosUsb2Protocol.CTRL_MAX_PAYLOAD + 1024)
    private val ctrlChunkBuf = ByteArray(KtosUsb2Protocol.EP1_IN_CHUNK_BYTES)

    @Volatile
    private var iqThread: Thread? = null
    private val iqStopFlag = AtomicBoolean(false)

    @Volatile
    private var screenThread: Thread? = null
    private val screenStopFlag = AtomicBoolean(false)

    override val isOpen: Boolean get() = !closed.get()

    /**
     * Execute one synchronous framed control RPC over EP2 OUT / EP1 IN.
     * Thread-safe; serialized against keepalive and concurrent MCP calls.
     */
    override fun rpc(
        opcode: Int,
        payload: ByteArray?,
        timeoutMs: Int
    ): KtosUsb2Protocol.CtrlReply {
        if (closed.get()) throw KtosException(KtosUsb2Protocol.ERR_EIO, "USB2 transport closed")
        synchronized(ctrlLock) {
            if (closed.get()) throw KtosException(KtosUsb2Protocol.ERR_EIO, "USB2 transport closed")
            val seq = seqGen.incrementAndGet()
            val frame = KtosUsb2Protocol.encodeCtrlFrame(opcode, seq, payload)
            writeEp2Chunked(frame, timeoutMs)
            val totalRead = readEp1Framed(timeoutMs)
            val reply = KtosUsb2Protocol.decodeCtrlReply(ctrlRxBuf, totalRead)
            if (reply.opcode != opcode || reply.seq != seq) {
                throw KtosProtocolException(
                    "Reply mismatch: expected op=0x${opcode.toString(16)} seq=$seq, " +
                        "got op=0x${reply.opcode.toString(16)} seq=${reply.seq}"
                )
            }
            return reply
        }
    }

    private fun writeEp2Chunked(data: ByteArray, timeoutMs: Int) {
        // Send in exact 512 B wMaxPacketSize chunks to guarantee single-dTD completion on
        // Linux 4.4 ChipIdea ci_hdrc UDC and avoid ZLP ambiguity across Android USB hosts.
        var offset = 0
        while (offset < data.size) {
            val len = minOf(KtosUsb2Protocol.EP2_OUT_CHUNK_BYTES, data.size - offset)
            val n = connection.bulkTransfer(epCtrlOut, data, offset, len, timeoutMs)
            if (n < 0) {
                throw KtosException(
                    KtosUsb2Protocol.ERR_EIO,
                    "EP2 OUT bulkTransfer failed at offset=$offset len=$len (rc=$n)"
                )
            }
            if (n == 0) {
                throw KtosException(KtosUsb2Protocol.ERR_ETIMEDOUT, "EP2 OUT wrote 0 bytes")
            }
            offset += n
        }
    }

    private fun readEp1Framed(timeoutMs: Int): Int {
        var have = 0
        var want = KtosUsb2Protocol.CTRL_HDR_BYTES
        var parsedHeader = false
        var lastTransferLen = -1

        while (have < want) {
            val n = connection.bulkTransfer(epCtrlIn, ctrlChunkBuf, 0, ctrlChunkBuf.size, timeoutMs)
            if (n < 0) {
                throw KtosException(
                    KtosUsb2Protocol.ERR_ETIMEDOUT,
                    "EP1 IN bulkTransfer timeout/error (have=$have want=$want rc=$n)"
                )
            }
            lastTransferLen = n
            if (n == 0) {
                if (have >= want) break
                continue
            }
            if (have + n > ctrlRxBuf.size) {
                throw KtosProtocolException("EP1 IN reply overflow (${have + n} B)")
            }
            System.arraycopy(ctrlChunkBuf, 0, ctrlRxBuf, have, n)
            have += n

            if (!parsedHeader && have >= KtosUsb2Protocol.CTRL_HDR_BYTES) {
                val bb = ByteBuffer.wrap(ctrlRxBuf, 0, KtosUsb2Protocol.CTRL_HDR_BYTES)
                    .order(ByteOrder.LITTLE_ENDIAN)
                val magic = bb.int
                val ver = bb.short.toInt() and 0xFFFF
                bb.short // opcode
                bb.int // seq
                val payloadLen = bb.int
                if (magic != KtosUsb2Protocol.CTRL_MAGIC || ver != KtosUsb2Protocol.CTRL_VERSION ||
                    payloadLen < 0 || payloadLen > KtosUsb2Protocol.CTRL_MAX_PAYLOAD
                ) {
                    throw KtosProtocolException(
                        "Corrupt EP1 IN header magic=0x${magic.toString(16)} ver=$ver len=$payloadLen"
                    )
                }
                want = KtosUsb2Protocol.CTRL_HDR_BYTES + payloadLen
                parsedHeader = true
            }
        }

        // If the reply ended cleanly on an exact EP1_IN_CHUNK_BYTES (16384 B) boundary,
        // usb2_bridge.c writes a trailing ZLP — consume it so it cannot desync the next RPC.
        if (want > 0 && (want % KtosUsb2Protocol.EP1_IN_CHUNK_BYTES) == 0 &&
            lastTransferLen == KtosUsb2Protocol.EP1_IN_CHUNK_BYTES
        ) {
            connection.bulkTransfer(epCtrlIn, ctrlChunkBuf, 0, 512, 40)
        }
        return have
    }

    /**
     * Drain any leftover packets queued in the USB controller / kernel FIFO on EP3 IN.
     */
    fun drainIqPipe(maxPasses: Int = 8, timeoutMs: Int = 50) {
        if (closed.get()) return
        val tmp = ByteArray(KtosUsb2Protocol.IQ_AIO_BUF_BYTES)
        repeat(maxPasses) {
            val n = connection.bulkTransfer(epIqIn, tmp, 0, tmp.size, timeoutMs)
            if (n <= 0) return
        }
    }

    /**
     * Start asynchronous QD=8 USB Bulk IN reader on EP3 IN using Android UsbRequest + DirectByteBuffer.
     * Delivers decoded complex int16 IQ frames to [onFrame] on the high-priority reader thread.
     */
    fun startIqReader(
        onFrame: (KtosIqFrame) -> Unit,
        onError: (Throwable) -> Unit = {}
    ) {
        stopScreenReader()
        stopIqReader()
        iqStopFlag.set(false)
        val t = Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            runIqAioLoop(onFrame, onError)
        }, "ktos-usb2-iq-rx")
        iqThread = t
        t.start()
    }

    fun stopIqReader() {
        iqStopFlag.set(true)
        val t = iqThread
        if (t != null && t !== Thread.currentThread()) {
            try {
                t.join(1500)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        iqThread = null
    }

    /**
     * Start asynchronous QD=8 USB Bulk IN reader on EP3 IN for `KSC1` screen mirror chunks.
     * Reassembles multi-chunk frames and decodes RAW/RLE16 dirty rectangles in-place into a
     * reusable 800x480 RGB565 direct ByteBuffer.
     */
    fun startScreenReader(
        onFrame: (KtosScreenFrame) -> Unit,
        onError: (Throwable) -> Unit = {},
        onDroppedChunk: () -> Unit = {},
        onNeedKeyframe: () -> Unit = {}
    ) {
        stopIqReader()
        stopScreenReader()
        screenStopFlag.set(false)
        val t = Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
            runScreenAioLoop(onFrame, onError, onDroppedChunk, onNeedKeyframe)
        }, "ktos-usb2-screen-rx")
        screenThread = t
        t.start()
    }

    fun stopScreenReader() {
        screenStopFlag.set(true)
        val t = screenThread
        if (t != null && t !== Thread.currentThread()) {
            try {
                t.join(1500)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        screenThread = null
    }

    private fun runIqAioLoop(
        onFrame: (KtosIqFrame) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        val qd = IQ_QUEUE_DEPTH
        val reqs = Array(qd) { UsbRequest() }
        val bufs = Array(qd) {
            ByteBuffer.allocateDirect(KtosUsb2Protocol.IQ_AIO_BUF_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        }
        val inflight = BooleanArray(qd)
        val decodedBuf = ShortArray(KtosUsb2Protocol.IQ_CHUNK_SAMPLES * 2)
        var synced = false
        var expectedSeq = 0L

        try {
            for (i in 0 until qd) {
                if (!reqs[i].initialize(connection, epIqIn)) {
                    throw KtosException(KtosUsb2Protocol.ERR_EIO, "UsbRequest.initialize(epIqIn) failed")
                }
                reqs[i].clientData = i
                bufs[i].clear()
                if (reqs[i].queue(bufs[i])) {
                    inflight[i] = true
                }
            }

            while (!iqStopFlag.get() && !closed.get()) {
                val done: UsbRequest? = try {
                    connection.requestWait(150L)
                } catch (_: TimeoutException) {
                    null
                } catch (e: Exception) {
                    if (!iqStopFlag.get() && !closed.get()) onError(e)
                    break
                }
                if (done == null) continue

                val idx = (done.clientData as? Int) ?: continue
                if (idx !in 0 until qd) continue
                inflight[idx] = false

                val buf = bufs[idx]
                val got = buf.position()
                if (got >= KtosUsb2Protocol.IQ_FRAME_HDR_BYTES && !iqStopFlag.get()) {
                    val hdr = KtosUsb2Protocol.decodeIqFrameHeader(buf, got)
                    if (hdr != null) {
                        // Sync to seq==0 (or accept immediately if stream was already mid-flight)
                        if (!synced) {
                            if (hdr.seq == 0L || hdr.seq > 64L) {
                                synced = true
                                expectedSeq = hdr.seq
                            }
                        }
                        if (synced) {
                            val gap = if (hdr.seq > expectedSeq) hdr.seq - expectedSeq else 0L
                            expectedSeq = hdr.seq + 1L
                            val decRc = KtosUsb2Codec.decodeDirect(
                                codec = hdr.codec,
                                directBuf = buf,
                                srcOffset = KtosUsb2Protocol.IQ_FRAME_HDR_BYTES,
                                srcLen = hdr.payloadBytes,
                                dst = decodedBuf,
                                sampleCount = hdr.sampleCount
                            )
                            if (decRc == 0) {
                                val rms = KtosUsb2Codec.computeRmsDbfs(decodedBuf, hdr.sampleCount)
                                onFrame(
                                    KtosIqFrame(
                                        seq = hdr.seq,
                                        centerFreqHz = hdr.centerFreqHz,
                                        sampleRateHz = hdr.sampleRateHz,
                                        sampleCount = hdr.sampleCount,
                                        codec = hdr.codec,
                                        flags = hdr.flags,
                                        wireBytes = got,
                                        droppedTotal = hdr.droppedTotal,
                                        seqGap = gap,
                                        rmsDbfs = rms,
                                        iq = decodedBuf
                                    )
                                )
                            } else {
                                onError(
                                    KtosProtocolException(
                                        "IQ decode failed rc=$decRc codec=${hdr.codec} samples=${hdr.sampleCount}",
                                        decRc
                                    )
                                )
                            }
                        }
                    }
                }

                // Re-queue URB immediately for continuous zero-gap streaming
                if (!iqStopFlag.get() && !closed.get()) {
                    buf.clear()
                    if (reqs[idx].queue(buf)) {
                        inflight[idx] = true
                    }
                }
            }
        } catch (t: Throwable) {
            if (!iqStopFlag.get() && !closed.get()) onError(t)
        } finally {
            // Cancel and cleanly drain all in-flight UsbRequests before closing them.
            for (i in 0 until qd) {
                if (inflight[i]) {
                    try {
                        reqs[i].cancel()
                    } catch (_: Throwable) {
                    }
                }
            }
            var remaining = inflight.count { it }
            var attempts = 0
            while (remaining > 0 && attempts < qd + 4) {
                attempts++
                try {
                    val done = connection.requestWait(80L) ?: break
                    val idx = (done.clientData as? Int) ?: continue
                    if (idx in 0 until qd && inflight[idx]) {
                        inflight[idx] = false
                        remaining--
                    }
                } catch (_: Throwable) {
                    break
                }
            }
            for (i in 0 until qd) {
                try {
                    reqs[i].close()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun runScreenAioLoop(
        onFrame: (KtosScreenFrame) -> Unit,
        onError: (Throwable) -> Unit,
        onDroppedChunk: () -> Unit,
        onNeedKeyframe: () -> Unit
    ) {
        val qd = IQ_QUEUE_DEPTH
        val reqs = Array(qd) { UsbRequest() }
        val bufs = Array(qd) {
            ByteBuffer.allocateDirect(KtosUsb2Protocol.IQ_AIO_BUF_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        }
        val inflight = BooleanArray(qd)
        val fbDirect = ByteBuffer.allocateDirect(KtosUsb2Protocol.SCREEN_FB_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
        val assemblyBuf = ByteArray(KtosUsb2Protocol.SCREEN_FB_BYTES + 8192)

        var haveKeyframe = false
        var synced = false
        var expectedSeq = 0L

        var curSeq = -1L
        var curExpectedChunk = 0
        var curOffset = 0
        var curWireBytes = 0

        try {
            for (i in 0 until qd) {
                if (!reqs[i].initialize(connection, epIqIn)) {
                    throw KtosException(KtosUsb2Protocol.ERR_EIO, "UsbRequest.initialize(epIqIn) failed")
                }
                reqs[i].clientData = i
                bufs[i].clear()
                if (reqs[i].queue(bufs[i])) {
                    inflight[i] = true
                }
            }

            while (!screenStopFlag.get() && !closed.get()) {
                val done: UsbRequest? = try {
                    connection.requestWait(150L)
                } catch (_: TimeoutException) {
                    null
                } catch (e: Exception) {
                    if (!screenStopFlag.get() && !closed.get()) onError(e)
                    break
                }
                if (done == null) continue

                val idx = (done.clientData as? Int) ?: continue
                if (idx !in 0 until qd) continue
                inflight[idx] = false

                val buf = bufs[idx]
                val got = buf.position()
                var requeued = false
                if (got >= KtosUsb2Protocol.SCREEN_CHUNK_HDR_BYTES && !screenStopFlag.get()) {
                    val hdr = KtosUsb2Protocol.decodeScreenChunkHeader(buf, got)
                    if (hdr != null) {
                        var acceptChunk = false
                        if (hdr.chunkIdx == 0) {
                            if (curExpectedChunk > 0) {
                                onDroppedChunk()
                                if (haveKeyframe) {
                                    haveKeyframe = false
                                    onNeedKeyframe()
                                }
                            }
                            curSeq = hdr.frameSeq
                            curExpectedChunk = 0
                            curOffset = 0
                            curWireBytes = 0
                            acceptChunk = true
                        } else if (hdr.frameSeq == curSeq && hdr.chunkIdx == curExpectedChunk) {
                            acceptChunk = true
                        } else {
                            onDroppedChunk()
                            curExpectedChunk = 0
                            curOffset = 0
                            if (haveKeyframe) {
                                haveKeyframe = false
                                onNeedKeyframe()
                            }
                        }

                        if (acceptChunk) {
                            if (curOffset + hdr.payloadBytes <= assemblyBuf.size) {
                                val dup = buf.duplicate()
                                dup.position(KtosUsb2Protocol.SCREEN_CHUNK_HDR_BYTES)
                                dup.get(assemblyBuf, curOffset, hdr.payloadBytes)
                                curOffset += hdr.payloadBytes
                                curWireBytes += got
                                curExpectedChunk++

                                // Re-arm this URB immediately before decode & presentation so EP3 IN
                                // stays saturated even while the caller renders the completed frame.
                                if (!screenStopFlag.get() && !closed.get()) {
                                    buf.clear()
                                    if (reqs[idx].queue(buf)) {
                                        inflight[idx] = true
                                    }
                                    requeued = true
                                }

                                if (curExpectedChunk == hdr.chunkCount) {
                                    curExpectedChunk = 0
                                    if (curOffset != hdr.frameBytes) {
                                        onDroppedChunk()
                                        haveKeyframe = false
                                        onNeedKeyframe()
                                    } else if (!hdr.isKeyframe && !haveKeyframe) {
                                        onNeedKeyframe()
                                    } else {
                                        val t0 = System.nanoTime()
                                        val decRc = KtosUsb2Codec.applyScreenRectToRgb565(
                                            codec = hdr.codec,
                                            src = assemblyBuf,
                                            srcOffset = 0,
                                            srcLen = curOffset,
                                            x = hdr.x,
                                            y = hdr.y,
                                            w = hdr.width,
                                            h = hdr.height,
                                            fbBuf = fbDirect
                                        )
                                        val decUs = (System.nanoTime() - t0) / 1000L
                                        if (decRc == 0) {
                                            if (hdr.isKeyframe) haveKeyframe = true
                                            val gap = if (synced && hdr.frameSeq > expectedSeq) {
                                                hdr.frameSeq - expectedSeq
                                            } else {
                                                0L
                                            }
                                            synced = true
                                            expectedSeq = hdr.frameSeq + 1L
                                            val viewBuf = fbDirect.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                                            viewBuf.rewind()
                                            onFrame(
                                                KtosScreenFrame(
                                                    frameSeq = hdr.frameSeq,
                                                    x = hdr.x,
                                                    y = hdr.y,
                                                    width = hdr.width,
                                                    height = hdr.height,
                                                    screenWidth = KtosUsb2Protocol.SCREEN_WIDTH,
                                                    screenHeight = KtosUsb2Protocol.SCREEN_HEIGHT,
                                                    codec = hdr.codec,
                                                    isKeyframe = hdr.isKeyframe,
                                                    chunkCount = hdr.chunkCount,
                                                    wireBytes = curWireBytes,
                                                    rawBytes = hdr.width * hdr.height * 2,
                                                    decodeUs = decUs,
                                                    seqGap = gap,
                                                    rgb565Buffer = viewBuf
                                                )
                                            )
                                        } else {
                                            haveKeyframe = false
                                            onError(
                                                KtosProtocolException(
                                                    "Screen decode failed rc=$decRc codec=${hdr.codec} " +
                                                        "rect=${hdr.x},${hdr.y} ${hdr.width}x${hdr.height}",
                                                    decRc
                                                )
                                            )
                                            onNeedKeyframe()
                                        }
                                    }
                                }
                            } else {
                                onDroppedChunk()
                                curExpectedChunk = 0
                                curOffset = 0
                                haveKeyframe = false
                                onNeedKeyframe()
                            }
                        }
                    }
                }

                if (!requeued && !screenStopFlag.get() && !closed.get()) {
                    buf.clear()
                    if (reqs[idx].queue(buf)) {
                        inflight[idx] = true
                    }
                }
            }
        } catch (t: Throwable) {
            if (!screenStopFlag.get() && !closed.get()) onError(t)
        } finally {
            for (i in 0 until qd) {
                if (inflight[i]) {
                    try {
                        reqs[i].cancel()
                    } catch (_: Throwable) {
                    }
                }
            }
            var remaining = inflight.count { it }
            var attempts = 0
            while (remaining > 0 && attempts < qd + 4) {
                attempts++
                try {
                    val done = connection.requestWait(80L) ?: break
                    val idx = (done.clientData as? Int) ?: continue
                    if (idx in 0 until qd && inflight[idx]) {
                        inflight[idx] = false
                        remaining--
                    }
                } catch (_: Throwable) {
                    break
                }
            }
            for (i in 0 until qd) {
                try {
                    reqs[i].close()
                } catch (_: Throwable) {
                }
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        stopIqReader()
        stopScreenReader()
        synchronized(ctrlLock) {
            try {
                connection.releaseInterface(usbInterface)
            } catch (_: Throwable) {
            }
            try {
                connection.close()
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        const val DEFAULT_CTRL_TIMEOUT_MS = 10_000
        private const val IQ_QUEUE_DEPTH = 8

        /**
         * Find the vendor-specific KTOS USB 2.0 FunctionFS interface on a UsbDevice.
         */
        fun findKtosInterface(device: UsbDevice): UsbInterface? {
            for (i in 0 until device.interfaceCount) {
                val intf = device.getInterface(i)
                if (intf.interfaceClass == KtosUsb2Protocol.INTERFACE_CLASS &&
                    intf.interfaceSubclass == KtosUsb2Protocol.INTERFACE_SUBCLASS &&
                    intf.interfaceProtocol == KtosUsb2Protocol.INTERFACE_PROTOCOL
                ) {
                    return intf
                }
            }
            return null
        }

        /**
         * List all currently attached Android USB devices exposing the KTOS USB 2.0 interface.
         */
        fun findDevices(usbManager: UsbManager): List<UsbDevice> =
            usbManager.deviceList.values.filter { findKtosInterface(it) != null }

        /**
         * Open and claim the KTOS USB 2.0 FunctionFS interface. Caller must already hold
         * Android USB permission via [UsbManager.requestPermission].
         */
        fun open(usbManager: UsbManager, device: UsbDevice): KtosUsb2Transport {
            val intf = findKtosInterface(device)
                ?: throw KtosException(
                    KtosUsb2Protocol.ERR_ENOENT,
                    "Device ${device.deviceName} has no KTOS USB2 interface (0xFF/0x90/0x08)"
                )
            var ctrlIn: UsbEndpoint? = null
            var ctrlOut: UsbEndpoint? = null
            var iqIn: UsbEndpoint? = null
            for (i in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(i)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction == UsbConstants.USB_DIR_IN) {
                    if (ctrlIn == null) ctrlIn = ep else if (iqIn == null) iqIn = ep
                } else {
                    if (ctrlOut == null) ctrlOut = ep
                }
            }
            if (ctrlIn == null || ctrlOut == null || iqIn == null) {
                throw KtosProtocolException(
                    "KTOS USB2 interface missing required 3 Bulk endpoints " +
                        "(ctrlIn=$ctrlIn ctrlOut=$ctrlOut iqIn=$iqIn)"
                )
            }
            val conn = usbManager.openDevice(device)
                ?: throw KtosException(
                    KtosUsb2Protocol.ERR_EACCES,
                    "UsbManager.openDevice failed (missing USB permission?)"
                )
            if (!conn.claimInterface(intf, true)) {
                conn.close()
                throw KtosException(
                    KtosUsb2Protocol.ERR_EBUSY,
                    "Failed to claim KTOS USB2 interface #${intf.id}"
                )
            }
            return KtosUsb2Transport(device, conn, intf, ctrlIn, ctrlOut, iqIn)
        }
    }
}
