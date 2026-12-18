/*
 * Copyright (c) 2026 Mfweb <h@i2s.io>
 * SPDX-License-Identifier: MIT
 *
 * @file KtosUsb2NetBridge.kt
 * @module host/android/sdk/ktos-usb2-sdk
 * @brief Streaming USB 2.0 HTTP(S) network relay bridge for KC908 / KTOS
 * @author Mfweb <h@i2s.io>
 * @date 2026-12-06
 */
package com.mfweb.ktos.usb2

import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException

/**
 * Thrown inside a [KtosNetHttpExecutor] to report a specific negative Linux errno and short
 * diagnostic string back to KC908 via `OP_NET_FINISH`.
 */
class KtosNetBridgeError(
    val errno: Int,
    val detail: String,
    cause: Throwable? = null
) : IOException(detail, cause)

/**
 * Pulls streamed request body bytes from KC908 on demand (`OP_NET_REQ_BODY`), avoiding full-file
 * buffering on large uploads such as diagnostic logs.
 */
interface KtosNetBodySupplier {
    /**
     * Pull the next upload chunk at [offset] (at most [maxBytes]).
     * Returns an empty [ByteArray] when EOF is reached; throws [KtosNetBridgeError] on cancel/error.
     */
    fun readNext(offset: Long, maxBytes: Int): ByteArray
}

/**
 * Pushes streamed response headers and body chunks to KC908 (`OP_NET_RESP_HEAD` / `OP_NET_RESP_DATA`)
 * while respecting KC908's advertised `rx_window` credit.
 */
interface KtosNetResponseSink {
    fun onHead(
        httpStatus: Int,
        hasLength: Boolean,
        noBody: Boolean,
        contentLength: Long,
        headersUtf8: ByteArray
    )

    /**
     * Block until KC908 advertises `rx_window > 0` (or the request is canceled/timed out).
     * Returns the maximum byte count safe to read next (`1..maxChunkBytes`), or `0` if canceled.
     */
    fun waitWindow(maxBytes: Int): Int

    /**
     * Deliver one response body chunk (`len <= last waitWindow()`).
     * Returns `false` if KC908 canceled the transfer.
     */
    fun onBodyChunk(buf: ByteArray, offset: Int, len: Int): Boolean

    /**
     * Mark explicit EOF after the final response body byte has been delivered.
     */
    fun onBodyEof()

    /**
     * Register a callback invoked immediately if KC908 or the host cancels this request
     * (e.g., `conn.disconnect()` to unblock a stalled socket or DNS/TLS wait).
     */
    fun setAbortHandle(abort: (() -> Unit)?)

    fun isCanceled(): Boolean
}

/**
 * Pluggable HTTP(S) execution backend for [KtosUsb2NetBridge].
 * Defaults to [KtosHttpUrlConnectionExecutor], which uses Android's standard DNS resolver and
 * `HttpURLConnection` without extra library dependencies. Callers needing HTTP/2 or custom
 * connection pools (e.g. OkHttp) can provide their own implementation.
 */
interface KtosNetHttpExecutor {
    fun execute(
        request: KtosNetRequest,
        effectiveUrl: String,
        effectiveHeaders: List<Pair<String, String>>,
        config: KtosNetBridgeConfig,
        validateRedirectTarget: (String) -> String,
        bodySupplier: KtosNetBodySupplier,
        responseSink: KtosNetResponseSink
    ): ExecutionSummary

    data class ExecutionSummary(
        val httpStatus: Int,
        val txBytes: Long,
        val rxBytes: Long
    )
}

/**
 * Default streaming HTTP(S) executor backed by `java.net.HttpURLConnection`.
 *
 * Uses normal OS DNS resolution and system TLS trust store, supports arbitrary `http://` and
 * `https://` URLs, streams uploads via `setFixedLengthStreamingMode` / `setChunkedStreamingMode`,
 * and streams downloads in bounded `rx_window`-sized chunks with zero full-file buffering.
 */
class KtosHttpUrlConnectionExecutor : KtosNetHttpExecutor {

    override fun execute(
        request: KtosNetRequest,
        effectiveUrl: String,
        effectiveHeaders: List<Pair<String, String>>,
        config: KtosNetBridgeConfig,
        validateRedirectTarget: (String) -> String,
        bodySupplier: KtosNetBodySupplier,
        responseSink: KtosNetResponseSink
    ): KtosNetHttpExecutor.ExecutionSummary {
        var currentUrl = effectiveUrl
        var currentMethod = request.method
        var sendBody = request.bodyStreamed || request.inlineBody.isNotEmpty() || request.bodyTotal > 0L
        var bodyConsumed = false
        var totalTx = 0L
        var totalRx = 0L
        var hops = 0
        val maxRedirects = config.maxRedirects.coerceIn(0, 10)
        val chunkCap = config.maxChunkBytes.coerceIn(512, KtosUsb2Protocol.NET_MAX_CHUNK_BYTES)

        val connectTimeout = if (request.timeoutMs > 0) {
            minOf(config.connectTimeoutMs, request.timeoutMs).coerceAtLeast(1_000)
        } else {
            config.connectTimeoutMs.coerceAtLeast(1_000)
        }
        val readTimeout = if (request.timeoutMs > 0) {
            request.timeoutMs.coerceAtLeast(1_000)
        } else {
            config.readTimeoutMs.coerceAtLeast(1_000)
        }

        while (true) {
            if (responseSink.isCanceled()) {
                throw KtosNetBridgeError(KtosUsb2Protocol.ERR_ECANCELED, "canceled")
            }
            val parsedUrl = try {
                URL(currentUrl)
            } catch (e: MalformedURLException) {
                throw KtosNetBridgeError(KtosUsb2Protocol.ERR_EINVAL, "url:${e.message}", e)
            }

            val conn = (parsedUrl.openConnection() as? HttpURLConnection)
                ?: throw KtosNetBridgeError(KtosUsb2Protocol.ERR_EINVAL, "non_http_url")
            responseSink.setAbortHandle {
                try {
                    conn.disconnect()
                } catch (_: Throwable) {
                }
            }

            try {
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.connectTimeout = connectTimeout
                conn.readTimeout = readTimeout
                try {
                    conn.requestMethod = currentMethod.wireName
                } catch (e: ProtocolException) {
                    // Android/JDK HttpURLConnection hardcodes its METHODS whitelist and rejects PATCH.
                    throw KtosNetBridgeError(
                        KtosUsb2Protocol.ERR_ENOTSUP,
                        "method_${currentMethod.wireName}_unsupported_by_huc",
                        e
                    )
                }

                var hasAcceptEncoding = false
                var hasUserAgent = false
                for ((name, value) in effectiveHeaders) {
                    val lower = name.lowercase(Locale.ROOT)
                    if (lower in STRIPPED_REQUEST_HEADERS) continue
                    if (lower == "accept-encoding") hasAcceptEncoding = true
                    if (lower == "user-agent") hasUserAgent = true
                    conn.addRequestProperty(name, value)
                }
                if (!hasAcceptEncoding) {
                    // Prevent HttpURLConnection from injecting gzip and stripping Content-Length.
                    conn.setRequestProperty("Accept-Encoding", "identity")
                }
                if (!hasUserAgent) {
                    conn.setRequestProperty("User-Agent", DEFAULT_USER_AGENT)
                }

                if (sendBody) {
                    conn.doOutput = true
                    if (!request.bodyUnknownLength && request.bodyTotal >= 0L) {
                        conn.setFixedLengthStreamingMode(request.bodyTotal)
                    } else {
                        conn.setChunkedStreamingMode(chunkCap.coerceAtMost(16384))
                    }
                    bodyConsumed = true
                    conn.outputStream.use { out ->
                        var uploadOffset = 0L
                        if (request.inlineBody.isNotEmpty()) {
                            out.write(request.inlineBody)
                            uploadOffset += request.inlineBody.size.toLong()
                            totalTx += request.inlineBody.size.toLong()
                        }
                        if (request.bodyStreamed) {
                            while (true) {
                                if (responseSink.isCanceled()) {
                                    throw KtosNetBridgeError(KtosUsb2Protocol.ERR_ECANCELED, "canceled")
                                }
                                val chunk = bodySupplier.readNext(uploadOffset, chunkCap)
                                if (chunk.isEmpty()) break
                                out.write(chunk)
                                uploadOffset += chunk.size.toLong()
                                totalTx += chunk.size.toLong()
                            }
                        }
                        out.flush()
                    }
                } else if (currentMethod == KtosHttpMethod.POST ||
                    currentMethod == KtosHttpMethod.PUT ||
                    currentMethod == KtosHttpMethod.PATCH
                ) {
                    conn.doOutput = true
                    conn.setFixedLengthStreamingMode(0L)
                    conn.outputStream.use { /* empty body with explicit Content-Length: 0 */ }
                }

                val statusCode = conn.responseCode
                if (statusCode < 100 || statusCode > 599) {
                    throw KtosNetBridgeError(KtosUsb2Protocol.ERR_EPROTO, "bad_http_status:$statusCode")
                }

                if (request.followRedirects && isRedirectStatus(statusCode) && hops < maxRedirects) {
                    val location = conn.getHeaderField("Location")
                    if (!location.isNullOrBlank()) {
                        val nextUrl = try {
                            URL(parsedUrl, location).toExternalForm()
                        } catch (e: MalformedURLException) {
                            throw KtosNetBridgeError(KtosUsb2Protocol.ERR_EPROTO, "bad_redirect:$location", e)
                        }
                        val nextMethod = when (statusCode) {
                            303 -> KtosHttpMethod.GET
                            301, 302 -> if (currentMethod == KtosHttpMethod.POST) KtosHttpMethod.GET else currentMethod
                            else -> currentMethod
                        }
                        val canFollow = (nextMethod == KtosHttpMethod.GET || nextMethod == KtosHttpMethod.HEAD) ||
                            !bodyConsumed || !request.bodyStreamed
                        if (canFollow) {
                            // Re-validate redirect target against host allowlist & interceptor.
                            currentUrl = validateRedirectTarget(nextUrl)
                            currentMethod = nextMethod
                            if (nextMethod == KtosHttpMethod.GET || nextMethod == KtosHttpMethod.HEAD) {
                                sendBody = false
                            }
                            hops++
                            drainQuietly(conn)
                            continue
                        }
                    }
                }

                val contentLength = conn.contentLengthLong
                val hasLength = contentLength >= 0L
                val noBody = currentMethod == KtosHttpMethod.HEAD ||
                    statusCode == 204 || statusCode == 304 ||
                    (statusCode in 100..199) ||
                    (hasLength && contentLength == 0L)

                val headersRaw = serializeResponseHeaders(conn.headerFields)
                responseSink.onHead(
                    httpStatus = statusCode,
                    hasLength = hasLength,
                    noBody = noBody,
                    contentLength = if (hasLength) contentLength else 0L,
                    headersUtf8 = headersRaw
                )

                if (noBody) {
                    drainQuietly(conn)
                    return KtosNetHttpExecutor.ExecutionSummary(statusCode, totalTx, totalRx)
                }

                val stream = try {
                    if (statusCode >= 400) conn.errorStream else conn.inputStream
                } catch (_: IOException) {
                    conn.errorStream
                }

                if (stream != null) {
                    val buf = ByteArray(chunkCap)
                    stream.use { input ->
                        while (true) {
                            val budget = responseSink.waitWindow(chunkCap)
                            if (budget <= 0) {
                                throw KtosNetBridgeError(KtosUsb2Protocol.ERR_ECANCELED, "canceled")
                            }
                            val n = input.read(buf, 0, budget)
                            if (n < 0) break
                            if (n == 0) continue
                            if (!responseSink.onBodyChunk(buf, 0, n)) {
                                throw KtosNetBridgeError(KtosUsb2Protocol.ERR_ECANCELED, "canceled")
                            }
                            totalRx += n.toLong()
                        }
                    }
                }
                responseSink.onBodyEof()
                return KtosNetHttpExecutor.ExecutionSummary(statusCode, totalTx, totalRx)
            } finally {
                responseSink.setAbortHandle(null)
                try {
                    conn.disconnect()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun drainQuietly(conn: HttpURLConnection) {
        try {
            conn.inputStream?.close()
        } catch (_: Throwable) {
            try {
                conn.errorStream?.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun isRedirectStatus(code: Int): Boolean =
        code == 301 || code == 302 || code == 303 || code == 307 || code == 308

    private fun serializeResponseHeaders(fields: Map<String?, List<String>>?): ByteArray {
        if (fields.isNullOrEmpty()) return ByteArray(0)
        val sb = StringBuilder()
        var totalBytes = 0
        for ((key, values) in fields) {
            if (key.isNullOrBlank()) continue
            val lower = key.lowercase(Locale.ROOT)
            if (lower == "transfer-encoding" || lower == "connection" || lower == "keep-alive") continue
            for (v in values) {
                val line = "$key: $v\r\n"
                val lineBytes = line.toByteArray(Charsets.UTF_8).size
                if (totalBytes + lineBytes > KtosUsb2Protocol.NET_MAX_HEADERS_BYTES) {
                    continue
                }
                sb.append(line)
                totalBytes += lineBytes
            }
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    companion object {
        private const val DEFAULT_USER_AGENT = "KTOS-USB2-Bridge/1.0"
        private val STRIPPED_REQUEST_HEADERS = setOf(
            "connection",
            "keep-alive",
            "proxy-connection",
            "proxy-authenticate",
            "proxy-authorization",
            "te",
            "trailer",
            "transfer-encoding",
            "upgrade",
            "host",
            "content-length"
        )
    }
}

/**
 * Host-side USB 2.0 shared network relay bridge.
 *
 * Polls KC908 via `OP_NET_POLL (0x40)` without requiring the FN3 remote-control gate. When KC908
 * initiates an outbound HTTP(S) request (for firmware updates, diagnostic log uploads, or any
 * future capability), this bridge resolves DNS and executes the HTTP(S) transaction on Android,
 * streaming upload bodies on demand (`OP_NET_REQ_BODY`) and streaming response bodies back under
 * KC908's `rx_window` credit (`OP_NET_RESP_HEAD` / `OP_NET_RESP_DATA` / `OP_NET_FINISH`).
 *
 * A separate HTTP worker thread runs blocking network I/O while the coordinator thread keeps
 * heartbeating `OP_NET_POLL(activeReqId)` well inside KC908's 4-second host watchdog so slow DNS,
 * TLS handshakes, or device-side cancellations never deadlock or trip false timeouts.
 */
class KtosUsb2NetBridge(
    private val channel: KtosUsb2RpcChannel,
    val config: KtosNetBridgeConfig = KtosNetBridgeConfig()
) : AutoCloseable {

    private val running = AtomicBoolean(false)
    private val stopFlag = AtomicBoolean(false)
    private val lastHostOnline = AtomicBoolean(false)
    private val lastUsbRpcMs = AtomicLong(0L)

    private val lifecycleLock = Any()
    private val activeSession = AtomicReference<TransferSession?>(null)
    private val wakeLock = Object()
    private val finishSync = Any()

    // Live telemetry counters
    private val requestsTotal = AtomicLong(0L)
    private val requestsOk = AtomicLong(0L)
    private val requestsFailed = AtomicLong(0L)
    private val txBytesTotal = AtomicLong(0L)
    private val rxBytesTotal = AtomicLong(0L)
    private val lastHttpStatus = AtomicInteger(0)
    private val lastError = AtomicInteger(0)

    @Volatile
    private var lastDetail: String = ""

    @Volatile
    private var bridgeThread: Thread? = null

    @Volatile
    private var httpExec: ExecutorService? = null

    @Volatile
    private var httpWorkerThread: Thread? = null

    val isRunning: Boolean get() = running.get()

    internal fun isOnInternalThread(): Boolean {
        val cur = Thread.currentThread()
        return cur === bridgeThread || cur === httpWorkerThread
    }

    internal fun requestStopAsync() {
        stopFlag.set(true)
        activeSession.get()?.cancel()
        synchronized(wakeLock) {
            wakeLock.notifyAll()
        }
    }

    private class TransferSession(
        val reqId: Int,
        val method: String,
        val url: String,
        initialRxWindow: Int
    ) {
        val canceled = AtomicBoolean(false)
        val finishing = AtomicBoolean(false)
        val rxWindow = AtomicInteger(initialRxWindow.coerceAtLeast(0))
        val txBytes = AtomicLong(0L)
        val rxBytes = AtomicLong(0L)
        val contentLength = AtomicLong(-1L)
        private val abortHandle = AtomicReference<(() -> Unit)?>(null)

        fun setAbortHandle(abort: (() -> Unit)?) {
            abortHandle.set(abort)
            if (canceled.get() && abort != null) {
                try {
                    abort.invoke()
                } catch (_: Throwable) {
                }
            }
        }

        fun cancel() {
            if (canceled.compareAndSet(false, true)) {
                val fn = abortHandle.getAndSet(null)
                if (fn != null) {
                    try {
                        fn.invoke()
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }

    fun start() {
        synchronized(lifecycleLock) {
            if (running.get() || bridgeThread?.isAlive == true) return
            stopFlag.set(false)
            lastHostOnline.set(false)
            lastUsbRpcMs.set(0L)
            val exec = Executors.newSingleThreadExecutor { r ->
                Thread(r, "ktos-usb2-net-http").apply {
                    isDaemon = true
                    httpWorkerThread = this
                }
            }
            val t = Thread({ runBridgeLoop(exec) }, "ktos-usb2-net-bridge").apply { isDaemon = true }
            httpExec = exec
            bridgeThread = t
            running.set(true)
            try {
                t.start()
            } catch (e: Throwable) {
                running.set(false)
                bridgeThread = null
                httpExec = null
                exec.shutdownNow()
                throw e
            }
        }
    }

    fun stop() {
        requestStopAsync()
        if (isOnInternalThread()) return
        var notifyStopped = false
        synchronized(lifecycleLock) {
            if (!running.get() && bridgeThread == null && httpExec == null) return
            stopFlag.set(true)
            activeSession.get()?.cancel()
            synchronized(wakeLock) {
                wakeLock.notifyAll()
            }

            val t = bridgeThread
            if (t != null && t !== Thread.currentThread()) {
                val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(STOP_JOIN_TIMEOUT_MS)
                var interrupted = false
                try {
                    while (t.isAlive) {
                        val remNs = deadline - System.nanoTime()
                        if (remNs <= 0L) break
                        val remMs = (remNs / 1_000_000L).coerceAtLeast(1L)
                        try {
                            t.join(remMs)
                        } catch (_: InterruptedException) {
                            interrupted = true
                        }
                    }
                } finally {
                    if (interrupted) Thread.currentThread().interrupt()
                }
                if (!t.isAlive) {
                    bridgeThread = null
                }
            } else if (t == null) {
                bridgeThread = null
            }

            val exec = httpExec
            httpExec = null
            if (exec != null) {
                exec.shutdownNow()
                var interrupted = false
                try {
                    if (!exec.isTerminated) {
                        try {
                            exec.awaitTermination(HTTP_SHUTDOWN_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                        } catch (_: InterruptedException) {
                            interrupted = true
                        }
                    }
                } finally {
                    if (interrupted) Thread.currentThread().interrupt()
                }
            }

            if (channel.isOpen) {
                try {
                    val req = KtosUsb2Protocol.encodeNetPollReq(
                        hostFlags = KtosUsb2Protocol.NET_HOST_STOPPING,
                        maxChunkBytes = effectiveChunkCap(),
                        activeReqId = 0
                    )
                    channel.rpc(KtosUsb2Protocol.OP_NET_POLL, req, timeoutMs = STOP_RPC_TIMEOUT_MS)
                } catch (_: Throwable) {
                }
            }

            val wasOnline = lastHostOnline.getAndSet(false)
            val wasRunning = running.getAndSet(false)
            notifyStopped = wasRunning || wasOnline
        }
        if (notifyStopped) {
            notifyStateChanged(false, false)
        }
    }

    override fun close() {
        stop()
    }

    fun stats(): KtosNetBridgeStats {
        val sess = activeSession.get()
        return KtosNetBridgeStats(
            running = running.get(),
            hostOnline = lastHostOnline.get(),
            activeReqId = sess?.reqId ?: 0,
            activeMethod = sess?.method ?: "",
            activeUrl = sess?.url ?: "",
            requestsTotal = requestsTotal.get(),
            requestsOk = requestsOk.get(),
            requestsFailed = requestsFailed.get(),
            txBytesTotal = txBytesTotal.get(),
            rxBytesTotal = rxBytesTotal.get(),
            lastHttpStatus = lastHttpStatus.get(),
            lastError = lastError.get(),
            lastDetail = lastDetail
        )
    }

    private fun effectiveChunkCap(): Int =
        config.maxChunkBytes.coerceIn(512, KtosUsb2Protocol.NET_MAX_CHUNK_BYTES)

    private fun currentHostFlags(): Pair<Boolean, Int> {
        val online = try {
            config.connectivityProvider()
        } catch (_: Throwable) {
            false
        }
        var flags = 0
        if (online) flags = flags or KtosUsb2Protocol.NET_HOST_ONLINE
        if (config.allowAnyHost && config.allowedHosts.isEmpty()) {
            flags = flags or KtosUsb2Protocol.NET_HOST_ALLOW_ANY
        }
        return online to flags
    }

    private fun runBridgeLoop(exec: ExecutorService) {
        val idlePollMs = config.pollIntervalIdleMs.coerceIn(5L, 1_500L)
        val heartbeatMs = config.heartbeatIntervalMs.coerceIn(50L, 1_500L)
        var consecutiveErrors = 0

        try {
            while (!stopFlag.get() && channel.isOpen) {
                val (online, hostFlags) = currentHostFlags()
                if (lastHostOnline.getAndSet(online) != online) {
                    notifyStateChanged(true, online)
                }

                val sess = activeSession.get()
                if (sess != null) {
                    val now = System.currentTimeMillis()
                    val sinceRpc = now - lastUsbRpcMs.get()
                    if (!sess.finishing.get() && (sinceRpc >= heartbeatMs || !online)) {
                        try {
                            val rep = synchronized(finishSync) {
                                if (sess.finishing.get() || activeSession.get() !== sess) {
                                    null
                                } else {
                                    sendPoll(hostFlags, sess.reqId)
                                }
                            }
                            if (rep != null) {
                                consecutiveErrors = 0
                                if (rep.action == KtosUsb2Protocol.NET_ACT_CANCEL ||
                                    rep.action == KtosUsb2Protocol.NET_ACT_NONE ||
                                    rep.reqId != sess.reqId
                                ) {
                                    sess.cancel()
                                } else if (rep.action == KtosUsb2Protocol.NET_ACT_WINDOW) {
                                    sess.rxWindow.set(rep.rxWindow.coerceAtLeast(0))
                                }
                            }
                        } catch (t: Throwable) {
                            if (handleLoopError(t, ++consecutiveErrors)) break
                        }
                    }
                    waitOnWakeLock(minOf(100L, heartbeatMs))
                    continue
                }

                // Idle poll looking for a device-initiated outbound HTTP request.
                try {
                    val rep = sendPoll(hostFlags, 0)
                    consecutiveErrors = 0
                    if (rep.action == KtosUsb2Protocol.NET_ACT_START && rep.request != null) {
                        val req = rep.request
                        val newSession = TransferSession(
                            reqId = req.reqId,
                            method = req.method.wireName,
                            url = req.url,
                            initialRxWindow = rep.rxWindow
                        )
                        activeSession.set(newSession)
                        requestsTotal.incrementAndGet()
                        try {
                            config.listener?.onRequestStarted(req)
                        } catch (_: Throwable) {
                        }
                        val submitted = if (!stopFlag.get() && !exec.isShutdown) {
                            try {
                                exec.execute { runTransfer(newSession, req) }
                                true
                            } catch (_: Throwable) {
                                false
                            }
                        } else {
                            false
                        }
                        if (!submitted) {
                            newSession.cancel()
                            activeSession.compareAndSet(newSession, null)
                        }
                        continue
                    }
                } catch (t: Throwable) {
                    if (handleLoopError(t, ++consecutiveErrors)) break
                }

                waitOnWakeLock(idlePollMs)
            }
        } finally {
            activeSession.get()?.cancel()
            exec.shutdownNow()
            val wasRunning = running.getAndSet(false)
            val wasOnline = lastHostOnline.getAndSet(false)
            if (wasRunning || wasOnline) {
                notifyStateChanged(false, false)
            }
        }
    }

    private fun handleLoopError(t: Throwable, consecutiveErrors: Int): Boolean {
        if (stopFlag.get() || !channel.isOpen) return true
        if (t is KtosException && t.code == KtosUsb2Protocol.ERR_ENOTSUP) {
            try {
                config.listener?.onBridgeError(t)
            } catch (_: Throwable) {
            }
            return true
        }
        if (consecutiveErrors >= MAX_CONSECUTIVE_USB_ERRORS) {
            try {
                config.listener?.onBridgeError(t)
            } catch (_: Throwable) {
            }
            return true
        }
        waitOnWakeLock(150L)
        return false
    }

    private fun waitOnWakeLock(timeoutMs: Long) {
        if (stopFlag.get()) return
        synchronized(wakeLock) {
            if (!stopFlag.get()) {
                try {
                    wakeLock.wait(timeoutMs.coerceAtLeast(1L))
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        }
    }

    private fun sendPoll(hostFlags: Int, activeReqId: Int): KtosUsb2Protocol.NetPollReply {
        val payload = KtosUsb2Protocol.encodeNetPollReq(
            hostFlags = hostFlags,
            maxChunkBytes = effectiveChunkCap(),
            activeReqId = activeReqId
        )
        val rep = channel.rpc(KtosUsb2Protocol.OP_NET_POLL, payload, timeoutMs = RPC_TIMEOUT_MS)
        if (rep.status != 0) {
            throw KtosException(
                rep.status,
                "OP_NET_POLL failed: ${KtosUsb2Protocol.errnoName(rep.status)} (${rep.status})"
            )
        }
        lastUsbRpcMs.set(System.currentTimeMillis())
        return KtosUsb2Protocol.decodeNetPollReply(rep.payload)
    }

    private fun runTransfer(session: TransferSession, request: KtosNetRequest) {
        var httpStatusCodeRef = 0
        var errorCode = 0
        var detail = ""
        val chunkCap = effectiveChunkCap()
        val stallLimitMs = (if (request.timeoutMs > 0) request.timeoutMs else config.readTimeoutMs)
            .coerceAtLeast(5_000).toLong()

        try {
            val (effectiveUrl, effectiveHeaders) = evaluatePolicy(request)
            val executor = config.httpExecutor ?: KtosHttpUrlConnectionExecutor()

            val bodySupplier = object : KtosNetBodySupplier {
                override fun readNext(offset: Long, maxBytes: Int): ByteArray {
                    var stallStart = 0L
                    while (true) {
                        if (session.canceled.get() || stopFlag.get() || !channel.isOpen) {
                            throw KtosNetBridgeError(KtosUsb2Protocol.ERR_ECANCELED, "canceled")
                        }
                        val reqBytes = KtosUsb2Protocol.encodeNetReqBodyReq(
                            reqId = session.reqId,
                            offset = offset,
                            maxBytes = minOf(maxBytes, chunkCap)
                        )
                        val rep = channel.rpc(
                            KtosUsb2Protocol.OP_NET_REQ_BODY,
                            reqBytes,
                            timeoutMs = RPC_TIMEOUT_MS
                        )
                        lastUsbRpcMs.set(System.currentTimeMillis())
                        if (rep.status == KtosUsb2Protocol.ERR_ENOENT) {
                            session.cancel()
                            throw KtosNetBridgeError(KtosUsb2Protocol.ERR_ECANCELED, "device_canceled")
                        }
                        if (rep.status != 0) {
                            throw KtosNetBridgeError(
                                rep.status,
                                "req_body_${KtosUsb2Protocol.errnoName(rep.status)}"
                            )
                        }
                        val bodyRep = KtosUsb2Protocol.decodeNetReqBodyReply(rep.payload)
                        if (bodyRep.canceled) {
                            session.cancel()
                            throw KtosNetBridgeError(KtosUsb2Protocol.ERR_ECANCELED, "device_canceled")
                        }
                        if (bodyRep.data.isNotEmpty()) {
                            val tx = session.txBytes.addAndGet(bodyRep.data.size.toLong())
                            txBytesTotal.addAndGet(bodyRep.data.size.toLong())
                            notifyProgress(session, tx, session.rxBytes.get())
                            return bodyRep.data
                        }
                        if (bodyRep.eof) {
                            return ByteArray(0)
                        }
                        val now = System.currentTimeMillis()
                        if (stallStart == 0L) stallStart = now
                        if (now - stallStart >= stallLimitMs) {
                            throw KtosNetBridgeError(KtosUsb2Protocol.ERR_ETIMEDOUT, "upload_body_timeout")
                        }
                        sleepQuietly(10L)
                    }
                }
            }

            if (request.inlineBody.isNotEmpty()) {
                session.txBytes.addAndGet(request.inlineBody.size.toLong())
                txBytesTotal.addAndGet(request.inlineBody.size.toLong())
            }

            var rxOffset = 0L
            val responseSink = object : KtosNetResponseSink {
                override fun onHead(
                    httpStatus: Int,
                    hasLength: Boolean,
                    noBody: Boolean,
                    contentLength: Long,
                    headersUtf8: ByteArray
                ) {
                    val statusCode = httpStatus
                    httpStatusCodeRef = statusCode
                    session.contentLength.set(if (hasLength) contentLength else -1L)
                    var flags = 0
                    if (hasLength) flags = flags or KtosUsb2Protocol.NET_RESP_HAS_LENGTH
                    if (noBody) flags = flags or KtosUsb2Protocol.NET_RESP_NO_BODY
                    val reqBytes = KtosUsb2Protocol.encodeNetRespHeadReq(
                        reqId = session.reqId,
                        httpStatus = statusCode,
                        flags = flags,
                        contentLength = contentLength,
                        headersUtf8 = headersUtf8
                    )
                    val rep = channel.rpc(
                        KtosUsb2Protocol.OP_NET_RESP_HEAD,
                        reqBytes,
                        timeoutMs = RPC_TIMEOUT_MS
                    )
                    lastUsbRpcMs.set(System.currentTimeMillis())
                    if (rep.status == KtosUsb2Protocol.ERR_ENOENT) {
                        session.cancel()
                        throw KtosNetBridgeError(KtosUsb2Protocol.ERR_ECANCELED, "device_canceled")
                    }
                    if (rep.status != 0) {
                        throw KtosNetBridgeError(
                            rep.status,
                            "resp_head_${KtosUsb2Protocol.errnoName(rep.status)}"
                        )
                    }
                    val flow = KtosUsb2Protocol.decodeNetFlowReply(rep.payload)
                    session.rxWindow.set(flow.rxWindow.coerceAtLeast(0))
                    if (flow.canceled) {
                        session.cancel()
                        throw KtosNetBridgeError(KtosUsb2Protocol.ERR_ECANCELED, "device_canceled")
                    }
                    try {
                        config.listener?.onResponseHead(
                            session.reqId,
                            statusCode,
                            if (hasLength) contentLength else -1L
                        )
                    } catch (_: Throwable) {
                    }
                }

                override fun waitWindow(maxBytes: Int): Int {
                    val limit = maxBytes.coerceIn(1, chunkCap)
                    var stallStart = 0L
                    while (true) {
                        if (session.canceled.get() || stopFlag.get() || !channel.isOpen) {
                            return 0
                        }
                        val w = session.rxWindow.get()
                        if (w > 0) {
                            return minOf(limit, w)
                        }
                        val now = System.currentTimeMillis()
                        if (stallStart == 0L) stallStart = now
                        if (now - stallStart >= stallLimitMs) {
                            throw KtosNetBridgeError(
                                KtosUsb2Protocol.ERR_ETIMEDOUT,
                                "rx_window_backpressure_timeout"
                            )
                        }
                        sleepQuietly(10L)
                        val (_, hostFlags) = currentHostFlags()
                        val poll = sendPoll(hostFlags, session.reqId)
                        if (poll.action == KtosUsb2Protocol.NET_ACT_CANCEL ||
                            poll.action == KtosUsb2Protocol.NET_ACT_NONE ||
                            poll.reqId != session.reqId
                        ) {
                            session.cancel()
                            return 0
                        }
                        if (poll.action == KtosUsb2Protocol.NET_ACT_WINDOW) {
                            session.rxWindow.set(poll.rxWindow.coerceAtLeast(0))
                        }
                    }
                }

                override fun onBodyChunk(buf: ByteArray, offset: Int, len: Int): Boolean {
                    var pos = 0
                    while (pos < len) {
                        if (session.canceled.get() || stopFlag.get() || !channel.isOpen) {
                            return false
                        }
                        val avail = waitWindow(len - pos)
                        if (avail <= 0) return false
                        val slice = minOf(len - pos, avail)
                        val reqBytes = KtosUsb2Protocol.encodeNetRespDataReq(
                            reqId = session.reqId,
                            offset = rxOffset,
                            data = buf,
                            dataOffset = offset + pos,
                            dataLen = slice,
                            flags = 0
                        )
                        val rep = channel.rpc(
                            KtosUsb2Protocol.OP_NET_RESP_DATA,
                            reqBytes,
                            timeoutMs = RPC_TIMEOUT_MS
                        )
                        lastUsbRpcMs.set(System.currentTimeMillis())
                        if (rep.status == KtosUsb2Protocol.ERR_ENOBUFS) {
                            // Defensive retry if device rx_ring tightened between poll and send.
                            session.rxWindow.set(0)
                            continue
                        }
                        if (rep.status == KtosUsb2Protocol.ERR_ENOENT) {
                            session.cancel()
                            return false
                        }
                        if (rep.status != 0) {
                            throw KtosNetBridgeError(
                                rep.status,
                                "resp_data_${KtosUsb2Protocol.errnoName(rep.status)}"
                            )
                        }
                        val flow = KtosUsb2Protocol.decodeNetFlowReply(rep.payload)
                        session.rxWindow.set(flow.rxWindow.coerceAtLeast(0))
                        if (flow.canceled) {
                            session.cancel()
                            return false
                        }
                        pos += slice
                        rxOffset += slice.toLong()
                        val totalRxNow = session.rxBytes.addAndGet(slice.toLong())
                        rxBytesTotal.addAndGet(slice.toLong())
                        notifyProgress(session, session.txBytes.get(), totalRxNow)
                    }
                    return true
                }

                override fun onBodyEof() {
                    if (session.canceled.get() || stopFlag.get() || !channel.isOpen) return
                    val reqBytes = KtosUsb2Protocol.encodeNetRespDataReq(
                        reqId = session.reqId,
                        offset = rxOffset,
                        data = EMPTY_BYTES,
                        flags = KtosUsb2Protocol.NET_DATA_EOF
                    )
                    val rep = channel.rpc(
                        KtosUsb2Protocol.OP_NET_RESP_DATA,
                        reqBytes,
                        timeoutMs = RPC_TIMEOUT_MS
                    )
                    lastUsbRpcMs.set(System.currentTimeMillis())
                    if (rep.status == 0) {
                        val flow = KtosUsb2Protocol.decodeNetFlowReply(rep.payload)
                        session.rxWindow.set(flow.rxWindow.coerceAtLeast(0))
                    }
                }

                override fun setAbortHandle(abort: (() -> Unit)?) {
                    session.setAbortHandle(abort)
                }

                override fun isCanceled(): Boolean =
                    session.canceled.get() || stopFlag.get() || !channel.isOpen
            }

            val summary = executor.execute(
                request = request,
                effectiveUrl = effectiveUrl,
                effectiveHeaders = effectiveHeaders,
                config = config,
                validateRedirectTarget = { targetUrl ->
                    evaluatePolicy(request.copy(url = targetUrl)).first
                },
                bodySupplier = bodySupplier,
                responseSink = responseSink
            )
            httpStatusCodeRef = summary.httpStatus
            errorCode = 0
            detail = ""
        } catch (t: Throwable) {
            val mapped = mapExceptionToErrno(t, session.canceled.get() || stopFlag.get())
            errorCode = mapped.first
            detail = mapped.second
        } finally {
            val finalTx = session.txBytes.get()
            val finalRx = session.rxBytes.get()
            synchronized(finishSync) {
                session.finishing.set(true)
                if (channel.isOpen) {
                    try {
                        val finBytes = KtosUsb2Protocol.encodeNetFinishReq(
                            reqId = session.reqId,
                            error = errorCode,
                            totalRx = finalRx,
                            totalTx = finalTx,
                            detail = detail
                        )
                        channel.rpc(KtosUsb2Protocol.OP_NET_FINISH, finBytes, timeoutMs = RPC_TIMEOUT_MS)
                        lastUsbRpcMs.set(System.currentTimeMillis())
                    } catch (_: Throwable) {
                    }
                }
                activeSession.compareAndSet(session, null)
            }

            lastHttpStatus.set(httpStatusCodeRef)
            lastError.set(errorCode)
            lastDetail = detail
            if (errorCode == 0) {
                requestsOk.incrementAndGet()
            } else {
                requestsFailed.incrementAndGet()
            }
            try {
                config.listener?.onRequestFinished(
                    session.reqId,
                    httpStatusCodeRef,
                    errorCode,
                    finalTx,
                    finalRx,
                    detail
                )
            } catch (_: Throwable) {
            }
            synchronized(wakeLock) {
                wakeLock.notifyAll()
            }
        }
    }

    private fun evaluatePolicy(request: KtosNetRequest): Pair<String, List<Pair<String, String>>> {
        val parsed = validateHttpUrl(request.url)
        checkAllowedHost(parsed.host)

        val interceptor = config.requestInterceptor
        if (interceptor == null) {
            return request.url to request.headers
        }
        return when (val decision = interceptor.invoke(request)) {
            is KtosNetPolicyResult.Allow -> {
                val finalUrl = decision.rewrittenUrl ?: request.url
                if (decision.rewrittenUrl != null) {
                    validateHttpUrl(finalUrl)
                }
                val mergedHeaders = if (decision.extraHeaders.isEmpty()) {
                    request.headers
                } else {
                    request.headers + decision.extraHeaders
                }
                finalUrl to mergedHeaders
            }
            is KtosNetPolicyResult.Deny -> {
                throw KtosNetBridgeError(
                    KtosUsb2Protocol.ERR_EACCES,
                    decision.reason.ifBlank { "blocked_by_policy" }
                )
            }
        }
    }

    private fun validateHttpUrl(url: String): URL {
        val parsed = try {
            URL(url)
        } catch (e: MalformedURLException) {
            throw KtosNetBridgeError(KtosUsb2Protocol.ERR_EINVAL, "invalid_url", e)
        }
        val scheme = parsed.protocol.lowercase(Locale.ROOT)
        if ((scheme != "http" && scheme != "https") || parsed.host.isNullOrBlank()) {
            throw KtosNetBridgeError(KtosUsb2Protocol.ERR_EINVAL, "unsupported_scheme:$scheme")
        }
        return parsed
    }

    private fun checkAllowedHost(rawHost: String) {
        if (config.allowAnyHost && config.allowedHosts.isEmpty()) return
        val host = rawHost.lowercase(Locale.ROOT)
        val matched = config.allowedHosts.any { entry ->
            val rule = entry.trim().lowercase(Locale.ROOT)
            if (rule.isEmpty()) {
                false
            } else if (rule.startsWith(".")) {
                host.endsWith(rule) && host.length > rule.length
            } else {
                host == rule
            }
        }
        if (!matched) {
            throw KtosNetBridgeError(KtosUsb2Protocol.ERR_EACCES, "host_not_allowed:$host")
        }
    }

    private fun mapExceptionToErrno(t: Throwable, wasCanceled: Boolean): Pair<Int, String> {
        if (t is KtosNetBridgeError) {
            return t.errno to sanitizeDetail(t.detail)
        }
        if (wasCanceled || t is CancellationException) {
            return KtosUsb2Protocol.ERR_ECANCELED to "canceled"
        }
        val root = unwrapCause(t)
        return when (root) {
            is UnknownHostException -> KtosUsb2Protocol.ERR_EHOSTUNREACH to sanitizeDetail("dns:${root.message}")
            is NoRouteToHostException -> KtosUsb2Protocol.ERR_EHOSTUNREACH to sanitizeDetail("route:${root.message}")
            is ConnectException -> KtosUsb2Protocol.ERR_ECONNREFUSED to sanitizeDetail("connect:${root.message}")
            is SSLException, is CertificateException ->
                KtosUsb2Protocol.ERR_EKEYREJECTED to sanitizeDetail("tls:${root.message}")
            is SocketTimeoutException -> KtosUsb2Protocol.ERR_ETIMEDOUT to sanitizeDetail("timeout:${root.message}")
            is MalformedURLException, is IllegalArgumentException ->
                KtosUsb2Protocol.ERR_EINVAL to sanitizeDetail("url:${root.message}")
            is ProtocolException -> KtosUsb2Protocol.ERR_EPROTO to sanitizeDetail("proto:${root.message}")
            is EOFException, is SocketException ->
                KtosUsb2Protocol.ERR_ECONNRESET to sanitizeDetail("reset:${root.message}")
            is KtosException -> root.code to sanitizeDetail(root.message ?: "usb_err")
            else -> KtosUsb2Protocol.ERR_EIO to sanitizeDetail("io:${root.message ?: root.javaClass.simpleName}")
        }
    }

    private fun unwrapCause(t: Throwable): Throwable {
        var cur = t
        while (cur.cause != null && cur.cause !== cur &&
            cur !is UnknownHostException &&
            cur !is ConnectException &&
            cur !is SSLException &&
            cur !is CertificateException &&
            cur !is SocketTimeoutException &&
            cur !is KtosException
        ) {
            cur = cur.cause!!
        }
        return cur
    }

    private fun sanitizeDetail(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val clean = raw.replace('\r', ' ').replace('\n', ' ').trim()
        return if (clean.length <= 240) clean else clean.substring(0, 240)
    }

    private fun notifyStateChanged(isRunningNow: Boolean, isOnlineNow: Boolean) {
        try {
            config.listener?.onStateChanged(isRunningNow, isOnlineNow)
        } catch (_: Throwable) {
        }
    }

    private fun notifyProgress(session: TransferSession, tx: Long, rx: Long) {
        try {
            config.listener?.onProgress(session.reqId, tx, rx, session.contentLength.get())
        } catch (_: Throwable) {
        }
    }

    private fun sleepQuietly(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    companion object {
        private const val RPC_TIMEOUT_MS = 5_000
        private const val STOP_RPC_TIMEOUT_MS = 500
        private const val STOP_JOIN_TIMEOUT_MS = 6_000L
        private const val HTTP_SHUTDOWN_TIMEOUT_MS = 2_000L
        private const val MAX_CONSECUTIVE_USB_ERRORS = 6
        private val EMPTY_BYTES = ByteArray(0)
    }
}
