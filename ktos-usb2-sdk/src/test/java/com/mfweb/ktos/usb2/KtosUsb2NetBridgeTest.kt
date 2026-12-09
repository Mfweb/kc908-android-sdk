/*
 * Copyright (c) 2026 Mfweb <h@i2s.io>
 * SPDX-License-Identifier: MIT
 *
 * @file KtosUsb2NetBridgeTest.kt
 * @module host/android/sdk/ktos-usb2-sdk
 * @brief End-to-end JVM integration tests for KtosUsb2NetBridge with real loopback HTTP server
 * @author Mfweb <h@i2s.io>
 * @date 2026-12-06
 */
package com.mfweb.ktos.usb2

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class KtosUsb2NetBridgeTest {

    private lateinit var serverSocket: ServerSocket
    private lateinit var serverExec: ExecutorService
    private val serverStop = AtomicBoolean(false)
    private var port: Int = 0

    // Deterministic 1.5 MiB firmware-like test payload
    private lateinit var largeDownloadBytes: ByteArray
    private lateinit var largeDownloadSha256: String

    // Captured server-side details for assertions
    private val lastServerMethod = AtomicReference<String>("")
    private val lastServerHeader = AtomicReference<String>("")
    private val lastServerContentLength = AtomicReference<String>("")
    private val lastServerUploadSha256 = AtomicReference<String>("")
    private val lastServerUploadSize = AtomicInteger(0)

    @Before
    fun setUp() {
        largeDownloadBytes = ByteArray(1536 * 1024 + 513) { i -> ((i * 73 + 29) and 0xFF).toByte() }
        largeDownloadSha256 = sha256Hex(largeDownloadBytes)

        serverStop.set(false)
        serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        port = serverSocket.localPort
        serverExec = Executors.newCachedThreadPool()
        serverExec.execute {
            while (!serverStop.get()) {
                val sock = try {
                    serverSocket.accept()
                } catch (_: Throwable) {
                    break
                }
                serverExec.execute { handleHttpConnection(sock) }
            }
        }
    }

    @After
    fun tearDown() {
        serverStop.set(true)
        try {
            serverSocket.close()
        } catch (_: Throwable) {
        }
        serverExec.shutdownNow()
    }

    private fun readHttpLine(inp: InputStream): String? {
        val out = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = inp.read()
            if (b < 0) {
                return if (out.size() == 0) null else String(out.toByteArray(), Charsets.ISO_8859_1)
            }
            if (b == '\n'.code) {
                val arr = out.toByteArray()
                val len = if (prev == '\r'.code && arr.isNotEmpty()) arr.size - 1 else arr.size
                return String(arr, 0, len, Charsets.ISO_8859_1)
            }
            out.write(b)
            prev = b
        }
    }

    private fun readExact(inp: InputStream, count: Long): ByteArray {
        val out = ByteArrayOutputStream(count.toInt().coerceAtLeast(0))
        val buf = ByteArray(16384)
        var rem = count
        while (rem > 0L) {
            val n = inp.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
            rem -= n.toLong()
        }
        return out.toByteArray()
    }

    private fun handleHttpConnection(sock: Socket) {
        sock.use { s ->
            s.soTimeout = 10_000
            val inp = BufferedInputStream(s.getInputStream())
            val out = s.getOutputStream()
            val reqLine = readHttpLine(inp) ?: return
            val parts = reqLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            val target = parts[1]
            val qIdx = target.indexOf('?')
            val path = if (qIdx >= 0) target.substring(0, qIdx) else target
            val query = if (qIdx >= 0) target.substring(qIdx + 1) else ""

            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readHttpLine(inp) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                        line.substring(colon + 1).trim()
                }
            }
            val contentLen = headers["content-length"]?.toLongOrNull() ?: 0L

            when (path) {
                "/echo" -> {
                    lastServerMethod.set(method)
                    lastServerHeader.set(headers["x-custom-hdr"] ?: "")
                    val body = if (contentLen > 0L) readExact(inp, contentLen) else ByteArray(0)
                    if (method == "HEAD") {
                        out.write(
                            ("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n" +
                                "X-Echo-Method: HEAD\r\nContent-Length: 12345\r\n" +
                                "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
                        )
                    } else {
                        val resp = "$method:$query:${String(body, Charsets.UTF_8)}".toByteArray(Charsets.UTF_8)
                        out.write(
                            ("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n" +
                                "X-Echo-Method: $method\r\nContent-Length: ${resp.size}\r\n" +
                                "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
                        )
                        out.write(resp)
                    }
                    out.flush()
                }

                "/large" -> {
                    out.write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n" +
                            "Content-Length: ${largeDownloadBytes.size}\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
                    )
                    var off = 0
                    while (off < largeDownloadBytes.size) {
                        val n = minOf(32768, largeDownloadBytes.size - off)
                        out.write(largeDownloadBytes, off, n)
                        off += n
                    }
                    out.flush()
                }

                "/upload" -> {
                    lastServerMethod.set(method)
                    lastServerContentLength.set(headers["content-length"] ?: "")
                    val md = MessageDigest.getInstance("SHA-256")
                    val buf = ByteArray(16384)
                    var total = 0L
                    var rem = contentLen
                    while (rem > 0L) {
                        val n = inp.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                        if (n < 0) break
                        md.update(buf, 0, n)
                        total += n.toLong()
                        rem -= n.toLong()
                    }
                    val hex = md.digest().joinToString("") { "%02x".format(it) }
                    lastServerUploadSha256.set(hex)
                    lastServerUploadSize.set(total.toInt())
                    val receipt = "KTOSLOG1\nid=log-908\nsha256=$hex\n".toByteArray(Charsets.UTF_8)
                    out.write(
                        ("HTTP/1.1 201 Created\r\nContent-Type: text/plain\r\n" +
                            "Content-Length: ${receipt.size}\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
                    )
                    out.write(receipt)
                    out.flush()
                }

                "/status204" -> {
                    if (contentLen > 0L) readExact(inp, contentLen)
                    out.write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                    out.flush()
                }

                "/error404" -> {
                    val msg = "not_found_body".toByteArray(Charsets.UTF_8)
                    out.write(
                        ("HTTP/1.1 404 Not Found\r\nContent-Type: text/plain\r\n" +
                            "Content-Length: ${msg.size}\r\nConnection: close\r\n\r\n")
                            .toByteArray(Charsets.ISO_8859_1)
                    )
                    out.write(msg)
                    out.flush()
                }

                "/redirect" -> {
                    out.write(
                        ("HTTP/1.1 302 Found\r\nLocation: /echo?from=redir\r\n" +
                            "Content-Length: 0\r\nConnection: close\r\n\r\n")
                            .toByteArray(Charsets.ISO_8859_1)
                    )
                    out.flush()
                }

                else -> {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    out.flush()
                }
            }
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /**
     * In-memory fake KC908 implementing the exact OP_NET_* device-side state machine, including
     * strict rx_window credit accounting (returning -ENOBUFS on violation), optional slow drain
     * for backpressure testing, streamed upload body pulling, and mid-transfer cancellation.
     */
    private class FakeKc908Channel(
        private val ringCapacity: Int = KtosUsb2Protocol.NET_RING_BYTES,
        private val drainDelayMs: Long = 0L
    ) : KtosUsb2RpcChannel {

        data class DeviceResult(
            val reqId: Int,
            val httpStatus: Int,
            val respFlags: Int,
            val contentLength: Long,
            val respHeaders: String,
            val body: ByteArray,
            val finishError: Int,
            val finishDetail: String,
            val totalRx: Long,
            val totalTx: Long
        )

        private val lock = Any()
        private val open = AtomicBoolean(true)
        private var nextReqId = 1

        var sawStoppingFlag = false
        var enobufsCount = 0
        var zeroWindowCount = 0

        private var activeReqId = 0
        private var state = KtosUsb2Protocol.NET_STATE_IDLE
        private var pendingStartPayload: ByteArray? = null
        private var uploadStream: ByteArray = ByteArray(0)
        private var uploadOffset = 0L

        private var rxRingUsed = 0
        private var rxOffset = 0L
        private var respStatus = 0
        private var respFlags = 0
        private var respContentLen = 0L
        private var respHeaders = ""
        private val rxAccum = ByteArrayOutputStream()
        private var cancelAfterRxBytes = -1L

        private var doneLatch = CountDownLatch(1)
        private var lastResult: DeviceResult? = null

        override val isOpen: Boolean get() = open.get()

        fun submitRequest(
            method: KtosHttpMethod,
            url: String,
            headers: String = "",
            inlineBody: ByteArray = ByteArray(0),
            streamedBody: ByteArray? = null,
            flags: Int = 0,
            timeoutMs: Int = 15_000,
            cancelAfterRx: Long = -1L
        ): CountDownLatch {
            synchronized(lock) {
                val id = nextReqId++
                activeReqId = id
                state = KtosUsb2Protocol.NET_STATE_PENDING
                rxRingUsed = 0
                rxOffset = 0L
                respStatus = 0
                respFlags = 0
                respContentLen = 0L
                respHeaders = ""
                rxAccum.reset()
                cancelAfterRxBytes = cancelAfterRx
                doneLatch = CountDownLatch(1)
                lastResult = null

                var effFlags = flags
                val totalBody: Long
                if (streamedBody != null) {
                    effFlags = effFlags or KtosUsb2Protocol.NET_REQ_BODY_STREAMED
                    uploadStream = streamedBody
                    uploadOffset = inlineBody.size.toLong()
                    totalBody = inlineBody.size.toLong() + streamedBody.size.toLong()
                } else {
                    uploadStream = ByteArray(0)
                    uploadOffset = inlineBody.size.toLong()
                    totalBody = inlineBody.size.toLong()
                }

                val urlBytes = url.toByteArray(Charsets.UTF_8)
                val hdrBytes = headers.toByteArray(Charsets.UTF_8)
                val meta = ByteBuffer.allocate(
                    KtosUsb2Protocol.NET_REQ_META_BYTES + urlBytes.size + hdrBytes.size + inlineBody.size
                ).order(ByteOrder.LITTLE_ENDIAN)
                meta.putInt(method.code)
                meta.putInt(effFlags)
                meta.putInt(timeoutMs)
                meta.putInt(urlBytes.size)
                meta.putInt(hdrBytes.size)
                meta.putInt(inlineBody.size)
                meta.putLong(totalBody)
                meta.put(urlBytes)
                meta.put(hdrBytes)
                meta.put(inlineBody)
                pendingStartPayload = meta.array()
                return doneLatch
            }
        }

        fun awaitResult(timeoutSec: Long = 15L): DeviceResult {
            assertTrue("Timed out waiting for KC908 request finish", doneLatch.await(timeoutSec, TimeUnit.SECONDS))
            return synchronized(lock) { lastResult!! }
        }

        private fun scheduleDrain() {
            if (drainDelayMs <= 0L) {
                rxRingUsed = 0
                return
            }
            val t = Thread {
                try {
                    Thread.sleep(drainDelayMs)
                } catch (_: InterruptedException) {
                }
                synchronized(lock) {
                    rxRingUsed = (rxRingUsed - minOf(rxRingUsed, 16384)).coerceAtLeast(0)
                }
            }
            t.isDaemon = true
            t.start()
        }

        override fun rpc(opcode: Int, payload: ByteArray?, timeoutMs: Int): KtosUsb2Protocol.CtrlReply {
            val data = payload ?: ByteArray(0)
            return synchronized(lock) {
                when (opcode) {
                    KtosUsb2Protocol.OP_NET_POLL -> handlePoll(data)
                    KtosUsb2Protocol.OP_NET_REQ_BODY -> handleReqBody(data)
                    KtosUsb2Protocol.OP_NET_RESP_HEAD -> handleRespHead(data)
                    KtosUsb2Protocol.OP_NET_RESP_DATA -> handleRespData(data)
                    KtosUsb2Protocol.OP_NET_FINISH -> handleFinish(data)
                    else -> KtosUsb2Protocol.CtrlReply(opcode, 1, KtosUsb2Protocol.ERR_ENOTSUP, ByteArray(0))
                }
            }
        }

        private fun handlePoll(data: ByteArray): KtosUsb2Protocol.CtrlReply {
            val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            bb.int // version
            val hostFlags = bb.int
            bb.int // max_chunk
            val reqActive = bb.int
            if ((hostFlags and KtosUsb2Protocol.NET_HOST_STOPPING) != 0) {
                sawStoppingFlag = true
            }
            val online = (hostFlags and KtosUsb2Protocol.NET_HOST_ONLINE) != 0 && !sawStoppingFlag
            val rxWin = (ringCapacity - rxRingUsed).coerceAtLeast(0)

            if (state == KtosUsb2Protocol.NET_STATE_CANCELING) {
                val out = ByteBuffer.allocate(KtosUsb2Protocol.NET_POLL_REP_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                out.putInt(1)
                out.putInt(KtosUsb2Protocol.NET_ACT_CANCEL)
                out.putInt(activeReqId)
                out.putInt(0); out.putInt(0); out.putInt(0); out.putInt(0); out.putInt(0)
                return KtosUsb2Protocol.CtrlReply(KtosUsb2Protocol.OP_NET_POLL, 1, 0, out.array())
            }

            if (state == KtosUsb2Protocol.NET_STATE_PENDING && online && reqActive == 0) {
                val startBlob = pendingStartPayload!!
                val out = ByteBuffer.allocate(KtosUsb2Protocol.NET_POLL_REP_BYTES + startBlob.size)
                    .order(ByteOrder.LITTLE_ENDIAN)
                out.putInt(1)
                out.putInt(KtosUsb2Protocol.NET_ACT_START)
                out.putInt(activeReqId)
                out.putInt(if (uploadStream.isEmpty()) KtosUsb2Protocol.NET_POLL_TX_EOF else 0)
                out.putInt(rxWin)
                out.putInt(uploadStream.size)
                out.putInt(0); out.putInt(0)
                out.put(startBlob)
                return KtosUsb2Protocol.CtrlReply(KtosUsb2Protocol.OP_NET_POLL, 1, 0, out.array())
            }

            val out = ByteBuffer.allocate(KtosUsb2Protocol.NET_POLL_REP_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            out.putInt(1)
            if ((state == KtosUsb2Protocol.NET_STATE_ACTIVE || state == KtosUsb2Protocol.NET_STATE_PENDING) &&
                reqActive == activeReqId
            ) {
                state = KtosUsb2Protocol.NET_STATE_ACTIVE
                out.putInt(KtosUsb2Protocol.NET_ACT_WINDOW)
                out.putInt(activeReqId)
                out.putInt(0)
                out.putInt(rxWin)
                out.putInt(0)
            } else {
                out.putInt(KtosUsb2Protocol.NET_ACT_NONE)
                out.putInt(0); out.putInt(0); out.putInt(0); out.putInt(0)
            }
            out.putInt(0); out.putInt(0)
            return KtosUsb2Protocol.CtrlReply(KtosUsb2Protocol.OP_NET_POLL, 1, 0, out.array())
        }

        private fun handleReqBody(data: ByteArray): KtosUsb2Protocol.CtrlReply {
            val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            bb.int // version
            val reqId = bb.int
            val offset = bb.long
            val maxBytes = bb.int
            if (reqId != activeReqId) {
                return KtosUsb2Protocol.CtrlReply(KtosUsb2Protocol.OP_NET_REQ_BODY, 1, KtosUsb2Protocol.ERR_ENOENT, ByteArray(0))
            }
            state = KtosUsb2Protocol.NET_STATE_ACTIVE
            val idx = offset.toInt()
            val rem = (uploadStream.size - idx).coerceAtLeast(0)
            val take = minOf(rem, minOf(maxBytes, 12288))
            val eof = (idx + take) >= uploadStream.size
            val out = ByteBuffer.allocate(KtosUsb2Protocol.NET_REQ_BODY_REP_BYTES + take)
                .order(ByteOrder.LITTLE_ENDIAN)
            out.putInt(1)
            out.putInt(reqId)
            out.putLong(offset)
            out.putInt(take)
            out.putInt(if (eof) KtosUsb2Protocol.NET_BODY_EOF else 0)
            if (take > 0) out.put(uploadStream, idx, take)
            return KtosUsb2Protocol.CtrlReply(KtosUsb2Protocol.OP_NET_REQ_BODY, 1, 0, out.array())
        }

        private fun handleRespHead(data: ByteArray): KtosUsb2Protocol.CtrlReply {
            val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            bb.int // version
            val reqId = bb.int
            respStatus = bb.int
            respFlags = bb.int
            respContentLen = bb.long
            val hlen = bb.int
            if (reqId != activeReqId) {
                return KtosUsb2Protocol.CtrlReply(KtosUsb2Protocol.OP_NET_RESP_HEAD, 1, KtosUsb2Protocol.ERR_ENOENT, ByteArray(0))
            }
            state = KtosUsb2Protocol.NET_STATE_ACTIVE
            respHeaders = if (hlen > 0) String(data, KtosUsb2Protocol.NET_RESP_HEAD_REQ_BYTES, hlen, Charsets.UTF_8) else ""
            return KtosUsb2Protocol.CtrlReply(KtosUsb2Protocol.OP_NET_RESP_HEAD, 1, 0, makeFlowReply(reqId, false))
        }

        private fun handleRespData(data: ByteArray): KtosUsb2Protocol.CtrlReply {
            val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            bb.int // version
            val reqId = bb.int
            val offset = bb.long
            val dataLen = bb.int
            bb.int // flags
            if (reqId != activeReqId) {
                return KtosUsb2Protocol.CtrlReply(KtosUsb2Protocol.OP_NET_RESP_DATA, 1, KtosUsb2Protocol.ERR_ENOENT, ByteArray(0))
            }
            if (state == KtosUsb2Protocol.NET_STATE_CANCELING) {
                return KtosUsb2Protocol.CtrlReply(KtosUsb2Protocol.OP_NET_RESP_DATA, 1, 0, makeFlowReply(reqId, true))
            }
            if (offset != rxOffset) {
                return KtosUsb2Protocol.CtrlReply(KtosUsb2Protocol.OP_NET_RESP_DATA, 1, KtosUsb2Protocol.ERR_EPROTO, ByteArray(0))
            }
            val avail = ringCapacity - rxRingUsed
            if (dataLen > avail) {
                enobufsCount++
                return KtosUsb2Protocol.CtrlReply(KtosUsb2Protocol.OP_NET_RESP_DATA, 1, KtosUsb2Protocol.ERR_ENOBUFS, ByteArray(0))
            }
            if (dataLen > 0) {
                rxAccum.write(data, KtosUsb2Protocol.NET_RESP_DATA_REQ_BYTES, dataLen)
                rxOffset += dataLen.toLong()
                rxRingUsed += dataLen
                if (ringCapacity - rxRingUsed == 0) {
                    zeroWindowCount++
                }
                scheduleDrain()
            }
            val cancelNow = cancelAfterRxBytes in 1..rxOffset
            if (cancelNow) {
                state = KtosUsb2Protocol.NET_STATE_CANCELING
            }
            return KtosUsb2Protocol.CtrlReply(KtosUsb2Protocol.OP_NET_RESP_DATA, 1, 0, makeFlowReply(reqId, cancelNow))
        }

        private fun handleFinish(data: ByteArray): KtosUsb2Protocol.CtrlReply {
            val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            bb.int // version
            val reqId = bb.int
            val err = bb.int
            val dlen = bb.int
            val totalRx = bb.long
            val totalTx = bb.long
            val detail = if (dlen > 0) String(data, KtosUsb2Protocol.NET_FINISH_REQ_BYTES, dlen, Charsets.UTF_8) else ""
            lastResult = DeviceResult(
                reqId = reqId,
                httpStatus = respStatus,
                respFlags = respFlags,
                contentLength = respContentLen,
                respHeaders = respHeaders,
                body = rxAccum.toByteArray(),
                finishError = err,
                finishDetail = detail,
                totalRx = totalRx,
                totalTx = totalTx
            )
            activeReqId = 0
            state = KtosUsb2Protocol.NET_STATE_IDLE
            doneLatch.countDown()
            return KtosUsb2Protocol.CtrlReply(KtosUsb2Protocol.OP_NET_FINISH, 1, 0, makeFlowReply(reqId, false))
        }

        private fun makeFlowReply(reqId: Int, canceled: Boolean): ByteArray {
            val out = ByteBuffer.allocate(KtosUsb2Protocol.NET_FLOW_REP_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            out.putInt(1)
            out.putInt(reqId)
            out.putInt((ringCapacity - rxRingUsed).coerceAtLeast(0))
            out.putInt(if (canceled) KtosUsb2Protocol.NET_FLOW_CANCELED else 0)
            out.putLong(rxOffset)
            return out.array()
        }
    }

    @Test
    fun arbitraryMethodsHeadersAndRedirects() {
        val ch = FakeKc908Channel()
        val bridge = KtosUsb2NetBridge(
            ch,
            KtosNetBridgeConfig(allowAnyHost = true, pollIntervalIdleMs = 10L)
        )
        bridge.start()
        try {
            // GET with query & custom header
            ch.submitRequest(KtosHttpMethod.GET, "http://127.0.0.1:$port/echo?a=1&b=2", "X-Custom-Hdr: alpha\r\n")
            var res = ch.awaitResult()
            assertEquals(0, res.finishError)
            assertEquals(200, res.httpStatus)
            assertEquals("GET:a=1&b=2:", String(res.body, Charsets.UTF_8))
            assertEquals("alpha", lastServerHeader.get())

            // POST inline body
            ch.submitRequest(
                KtosHttpMethod.POST,
                "http://127.0.0.1:$port/echo?p=1",
                "Content-Type: text/plain\r\n",
                inlineBody = "payload-xyz".toByteArray(Charsets.UTF_8)
            )
            res = ch.awaitResult()
            assertEquals(0, res.finishError)
            assertEquals("POST:p=1:payload-xyz", String(res.body, Charsets.UTF_8))

            // PUT & DELETE & HEAD
            ch.submitRequest(KtosHttpMethod.PUT, "http://127.0.0.1:$port/echo", inlineBody = "put-body".toByteArray())
            res = ch.awaitResult()
            assertEquals("PUT::put-body", String(res.body, Charsets.UTF_8))

            ch.submitRequest(KtosHttpMethod.DELETE, "http://127.0.0.1:$port/echo?id=9")
            res = ch.awaitResult()
            assertEquals("DELETE:id=9:", String(res.body, Charsets.UTF_8))

            ch.submitRequest(KtosHttpMethod.HEAD, "http://127.0.0.1:$port/echo")
            res = ch.awaitResult()
            assertEquals(200, res.httpStatus)
            assertEquals(0, res.body.size)
            assertTrue((res.respFlags and KtosUsb2Protocol.NET_RESP_NO_BODY) != 0)

            // 204 No Content & 404 errorStream
            ch.submitRequest(KtosHttpMethod.GET, "http://127.0.0.1:$port/status204")
            res = ch.awaitResult()
            assertEquals(0, res.finishError)
            assertEquals(204, res.httpStatus)
            assertEquals(0, res.body.size)

            ch.submitRequest(KtosHttpMethod.GET, "http://127.0.0.1:$port/error404")
            res = ch.awaitResult()
            assertEquals(0, res.finishError)
            assertEquals(404, res.httpStatus)
            assertEquals("not_found_body", String(res.body, Charsets.UTF_8))

            // 302 Redirect followed when NET_REQ_FOLLOW_REDIRECTS is set
            ch.submitRequest(
                KtosHttpMethod.GET,
                "http://127.0.0.1:$port/redirect",
                flags = KtosUsb2Protocol.NET_REQ_FOLLOW_REDIRECTS
            )
            res = ch.awaitResult()
            assertEquals(0, res.finishError)
            assertEquals(200, res.httpStatus)
            assertEquals("GET:from=redir:", String(res.body, Charsets.UTF_8))
        } finally {
            bridge.stop()
        }
        assertTrue("stop() must signal NET_HOST_STOPPING", ch.sawStoppingFlag)
    }

    @Test
    fun largeStreamingDownloadWithTightBackpressure() {
        // Tiny 24 KiB device ring with 3ms background drain forces frequent rx_window==0 pauses!
        val ch = FakeKc908Channel(ringCapacity = 24 * 1024, drainDelayMs = 3L)
        val bridge = KtosUsb2NetBridge(
            ch,
            KtosNetBridgeConfig(
                allowAnyHost = true,
                maxChunkBytes = 16 * 1024,
                pollIntervalIdleMs = 10L
            )
        )
        bridge.start()
        try {
            ch.submitRequest(KtosHttpMethod.GET, "http://127.0.0.1:$port/large")
            val res = ch.awaitResult(timeoutSec = 25L)
            assertEquals(0, res.finishError)
            assertEquals(200, res.httpStatus)
            assertEquals(largeDownloadBytes.size.toLong(), res.contentLength)
            assertEquals(largeDownloadBytes.size, res.body.size)
            assertEquals(largeDownloadSha256, sha256Hex(res.body))
            assertEquals("Bridge must never violate advertised rx_window", 0, ch.enobufsCount)
            assertTrue("Backpressure window should have hit zero at least once", ch.zeroWindowCount > 0)
        } finally {
            bridge.stop()
        }
    }

    @Test
    fun largeStreamingUploadWithFixedContentLength() {
        val uploadData = ByteArray(256 * 1024 + 99) { i -> ((i * 31 + 7) and 0xFF).toByte() }
        val expectedSha = sha256Hex(uploadData)
        val ch = FakeKc908Channel()
        val bridge = KtosUsb2NetBridge(
            ch,
            KtosNetBridgeConfig(allowAnyHost = true, pollIntervalIdleMs = 10L)
        )
        bridge.start()
        try {
            ch.submitRequest(
                method = KtosHttpMethod.POST,
                url = "http://127.0.0.1:$port/upload",
                headers = "Content-Type: text/plain\r\n",
                streamedBody = uploadData
            )
            val res = ch.awaitResult()
            assertEquals(0, res.finishError)
            assertEquals(201, res.httpStatus)
            assertEquals(uploadData.size.toString(), lastServerContentLength.get())
            assertEquals(uploadData.size, lastServerUploadSize.get())
            assertEquals(expectedSha, lastServerUploadSha256.get())
            assertTrue(String(res.body, Charsets.UTF_8).contains("id=log-908"))
        } finally {
            bridge.stop()
        }
    }

    @Test
    fun deviceMidDownloadCancellationRecoversCleanly() {
        val ch = FakeKc908Channel()
        val bridge = KtosUsb2NetBridge(
            ch,
            KtosNetBridgeConfig(allowAnyHost = true, pollIntervalIdleMs = 10L)
        )
        bridge.start()
        try {
            ch.submitRequest(
                KtosHttpMethod.GET,
                "http://127.0.0.1:$port/large",
                cancelAfterRx = 48 * 1024L
            )
            val canceledRes = ch.awaitResult()
            assertEquals(KtosUsb2Protocol.ERR_ECANCELED, canceledRes.finishError)
            assertTrue(canceledRes.body.size < largeDownloadBytes.size)

            // Immediately follow up with a normal request to verify bridge recovered cleanly!
            ch.submitRequest(KtosHttpMethod.GET, "http://127.0.0.1:$port/echo?ok=after_cancel")
            val okRes = ch.awaitResult()
            assertEquals(0, okRes.finishError)
            assertEquals("GET:ok=after_cancel:", String(okRes.body, Charsets.UTF_8))
        } finally {
            bridge.stop()
        }
    }

    @Test
    fun policyAllowlistAndInterceptorAndConnectionRefusedMapping() {
        val ch = FakeKc908Channel()
        val bridge = KtosUsb2NetBridge(
            ch,
            KtosNetBridgeConfig(
                allowAnyHost = false,
                allowedHosts = setOf("127.0.0.1"),
                requestInterceptor = { req ->
                    if (req.url.contains("/forbidden")) {
                        KtosNetPolicyResult.Deny("custom_deny")
                    } else {
                        KtosNetPolicyResult.Allow(extraHeaders = listOf("X-Custom-Hdr" to "injected"))
                    }
                },
                pollIntervalIdleMs = 10L
            )
        )
        bridge.start()
        try {
            // Host not in allowlist -> -EACCES
            ch.submitRequest(KtosHttpMethod.GET, "https://blocked.example.com/path")
            var res = ch.awaitResult()
            assertEquals(KtosUsb2Protocol.ERR_EACCES, res.finishError)
            assertTrue(res.finishDetail.contains("host_not_allowed"))

            // Interceptor deny -> -EACCES
            ch.submitRequest(KtosHttpMethod.GET, "http://127.0.0.1:$port/forbidden")
            res = ch.awaitResult()
            assertEquals(KtosUsb2Protocol.ERR_EACCES, res.finishError)
            assertEquals("custom_deny", res.finishDetail)

            // Interceptor allow + injected header
            ch.submitRequest(KtosHttpMethod.GET, "http://127.0.0.1:$port/echo")
            res = ch.awaitResult()
            assertEquals(0, res.finishError)
            assertEquals("injected", lastServerHeader.get())

            // Connection refused -> -ECONNREFUSED
            val deadSock = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
            val deadPort = deadSock.localPort
            deadSock.close()
            ch.submitRequest(KtosHttpMethod.GET, "http://127.0.0.1:$deadPort/dead")
            res = ch.awaitResult()
            assertEquals(KtosUsb2Protocol.ERR_ECONNREFUSED, res.finishError)
        } finally {
            bridge.stop()
        }
    }
}
