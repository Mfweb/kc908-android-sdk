/*
 * Copyright (c) 2026 Mfweb <h@i2s.io>
 * SPDX-License-Identifier: MIT
 *
 * @file KtosUsb2ProtocolTest.kt
 * @module host/android/sdk/ktos-usb2-sdk
 * @brief JVM unit tests for KTOS USB 2.0 wire protocol, codecs, and fast spectrum parser
 * @author Mfweb <h@i2s.io>
 * @date 2026-12-03
 */
package com.mfweb.ktos.usb2

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class KtosUsb2ProtocolTest {

    @Test
    fun crc32MatchesStandardVector() {
        val bytes = "123456789".toByteArray(Charsets.US_ASCII)
        assertEquals(0xCBF43926.toInt(), KtosUsb2Codec.crc32(bytes))
        assertEquals(0, KtosUsb2Codec.crc32(ByteArray(0)))
    }

    @Test
    fun ctrlFrameRoundTripAndCrcValidation() {
        val payload = "agent capabilities".toByteArray(Charsets.UTF_8)
        val wire = KtosUsb2Protocol.encodeCtrlFrame(KtosUsb2Protocol.OP_AGENT, 42, payload)
        assertEquals(KtosUsb2Protocol.CTRL_HDR_BYTES + payload.size, wire.size)
        val decoded = KtosUsb2Protocol.decodeCtrlReply(wire, wire.size)
        assertEquals(KtosUsb2Protocol.OP_AGENT, decoded.opcode)
        assertEquals(42, decoded.seq)
        assertEquals(0, decoded.status)
        assertArrayEquals(payload, decoded.payload)
    }

    @Test(expected = KtosProtocolException::class)
    fun ctrlFrameRejectsCorruptedCrc() {
        val payload = "agent status".toByteArray(Charsets.UTF_8)
        val wire = KtosUsb2Protocol.encodeCtrlFrame(KtosUsb2Protocol.OP_AGENT, 7, payload)
        wire[KtosUsb2Protocol.CTRL_HDR_BYTES] = (wire[KtosUsb2Protocol.CTRL_HDR_BYTES].toInt() xor 0xFF).toByte()
        KtosUsb2Protocol.decodeCtrlReply(wire, wire.size)
    }

    @Test
    fun safetyRateCeilingsMatchFirmwareBudget() {
        assertEquals(6_000_000, KtosUsb2Protocol.maxRateHz(KtosIqMode.WIDEBAND, KtosIqCodec.CS16))
        assertEquals(6_000_000, KtosUsb2Protocol.maxRateHz(KtosIqMode.WIDEBAND, KtosIqCodec.BLOCK_BP))
        assertEquals(5_000_000, KtosUsb2Protocol.maxRateHz(KtosIqMode.TAP, KtosIqCodec.BLOCK_BP))
        assertEquals(8_000_000, KtosUsb2Protocol.maxRateHz(KtosIqMode.WIDEBAND, KtosIqCodec.PACK12))
    }

    @Test
    fun iqConfigAndStatusStructSizesAndOffsets() {
        val cfg = KtosIqConfig(
            mode = KtosIqMode.WIDEBAND,
            codec = KtosIqCodec.PACK12,
            centerFreqHz = 433_920_000L,
            sampleRateHz = 8_000_000,
            port = 2,
            attenuationDb = 10,
            amplifier = true,
            ifGainDb = 25,
            clampRate = true,
            hfFilter = true
        )
        val wire = KtosUsb2Protocol.encodeIqConfig(cfg)
        assertEquals(48, wire.size)
        val bb = ByteBuffer.wrap(wire).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, bb.getInt(0))
        assertEquals(1, bb.getInt(4))
        assertEquals(433_920_000L, bb.getLong(8))
        assertEquals(8_000_000, bb.getInt(16))
        assertEquals(2, bb.getInt(20))
        assertEquals(2, bb.getInt(24))
        assertEquals(10, bb.getInt(28))
        assertEquals(1, bb.getInt(32))
        assertEquals(25, bb.getInt(36))
        assertEquals(3, bb.getInt(40))
    }

    @Test
    fun cs16AndPack12AndBlockBpDecodeBitExact() {
        val n = 64
        val orig = ShortArray(n * 2)
        var ph = 0
        for (i in 0 until n) {
            orig[2 * i] = (((ph and 0x7FF) - 1024) shl 4).toShort()
            orig[2 * i + 1] = ((((ph + 512) and 0x7FF) - 1024) shl 4).toShort()
            ph += 7
        }

        // CS16
        val cs16 = ByteBuffer.allocate(n * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in orig) cs16.putShort(v)
        val outCs16 = ShortArray(n * 2)
        assertEquals(0, KtosUsb2Codec.decodeArray(KtosIqCodec.CS16, cs16.array(), 0, cs16.capacity(), outCs16, n))
        assertArrayEquals(orig, outCs16)

        // PACK12
        val p12 = ByteArray(n * 3)
        var o = 0
        for (i in 0 until n) {
            val a = (orig[2 * i].toInt() shr 4) and 0xFFF
            val b = (orig[2 * i + 1].toInt() shr 4) and 0xFFF
            p12[o++] = (a and 0xFF).toByte()
            p12[o++] = ((a shr 8) or ((b and 0x0F) shl 4)).toByte()
            p12[o++] = (b shr 4).toByte()
        }
        val outP12 = ShortArray(n * 2)
        assertEquals(0, KtosUsb2Codec.decodeArray(KtosIqCodec.PACK12, p12, 0, p12.size, outP12, n))
        assertArrayEquals(orig, outP12)

        // BLOCK_BP: tz=4, k=12 -> header = (4 << 5) | 12 = 0x8C, packed 12-bit values match p12!
        val bp = ByteArray(1 + p12.size)
        bp[0] = ((4 shl 5) or 12).toByte()
        System.arraycopy(p12, 0, bp, 1, p12.size)
        val outBp = ShortArray(n * 2)
        assertEquals(0, KtosUsb2Codec.decodeArray(KtosIqCodec.BLOCK_BP, bp, 0, bp.size, outBp, n))
        assertArrayEquals(orig, outBp)
    }

    @Test
    fun iqFrameHeaderValidationRejectsBadMagic() {
        val bb = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(0, KtosUsb2Protocol.IQ_FRAME_MAGIC)
        bb.putInt(4, 123)
        bb.putLong(8, 145_500_000L)
        bb.putInt(16, 2_000_000)
        bb.putShort(20, 8)
        bb.put(22, KtosIqCodec.CS16.code.toByte())
        bb.put(23, KtosUsb2Protocol.FRAME_FLAG_RETUNED.toByte())
        bb.putInt(24, 32)
        bb.putInt(28, 0)
        val hdr = KtosUsb2Protocol.decodeIqFrameHeader(bb, 64)
        assertNotNull(hdr)
        assertEquals(123L, hdr!!.seq)
        assertEquals(145_500_000L, hdr.centerFreqHz)
        assertEquals(8, hdr.sampleCount)
        assertEquals(KtosIqCodec.CS16, hdr.codec)

        bb.putInt(0, 0xDEADBEEF.toInt())
        assertNull(KtosUsb2Protocol.decodeIqFrameHeader(bb, 64))
    }

    @Test
    fun hexUtf8EncodingForMultiByteAndAscii() {
        assertEquals("4247344b4651", KtosUsb2Protocol.toHexUtf8("BG4KFQ"))
        assertEquals("e4b8ade69687", KtosUsb2Protocol.toHexUtf8("\u4E2D\u6587"))
    }

    @Test
    fun screenConfigAndStatusWireLayoutMatchFirmware() {
        val cfgWire = KtosUsb2Protocol.encodeScreenConfig(
            KtosScreenConfig(
                pixelFormat = KtosScreenPixelFormat.RGB565,
                codec = KtosScreenCodec.RLE16,
                maxFps = 20,
                dirtyRect = true
            )
        )
        assertEquals(KtosUsb2Protocol.SCREEN_CONFIG_BYTES, cfgWire.size)
        val cbb = ByteBuffer.wrap(cfgWire).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, cbb.getInt(0))
        assertEquals(1, cbb.getInt(4))
        assertEquals(1, cbb.getInt(8))
        assertEquals(20, cbb.getInt(12))
        assertEquals(KtosUsb2Protocol.SCREEN_FLAG_DIRTY_RECT, cbb.getInt(16))
        assertEquals(0, cbb.getInt(20))

        // 88-byte kc_usb2_screen_status
        val stBuf = ByteBuffer.allocate(KtosUsb2Protocol.SCREEN_STATUS_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        stBuf.putInt(1)          // version
        stBuf.putInt(1)          // active
        stBuf.putInt(800)        // width
        stBuf.putInt(480)        // height
        stBuf.putInt(1)          // pixfmt RGB565
        stBuf.putInt(1)          // codec RLE16
        stBuf.putInt(25)         // max_fps
        stBuf.putInt(1)          // flags DIRTY_RECT
        stBuf.putInt(1_234_567)  // wire_bps
        stBuf.putInt(350)        // last_encode_us
        stBuf.putInt(768_000)    // last_raw_bytes
        stBuf.putInt(48_000)     // last_wire_bytes
        stBuf.putLong(1234L)     // frames_sent
        stBuf.putLong(5L)        // frames_dropped
        stBuf.putLong(98765432L) // bytes_sent
        stBuf.putLong(77L)       // touch_events
        stBuf.putLong(99L)       // key_events
        val st = KtosUsb2Protocol.decodeScreenStatus(stBuf.array())
        assertTrue(st.active)
        assertEquals(800, st.width)
        assertEquals(480, st.height)
        assertEquals(KtosScreenCodec.RLE16, st.codec)
        assertEquals(25, st.maxFps)
        assertTrue(st.dirtyRectEnabled)
        assertEquals(1_234_567, st.wireBps)
        assertEquals(350, st.lastEncodeUs)
        assertEquals(1234L, st.framesSent)
        assertEquals(5L, st.framesDropped)
        assertEquals(98765432L, st.bytesSent)
        assertEquals(77L, st.touchEvents)
        assertEquals(99L, st.keyEvents)
    }

    @Test
    fun screenChunkHeaderValidationAndBounds() {
        val bb = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(0, KtosUsb2Protocol.SCREEN_FRAME_MAGIC)
        bb.putInt(4, 42)
        bb.putShort(8, 10)   // x
        bb.putShort(10, 20)  // y
        bb.putShort(12, 100) // w
        bb.putShort(14, 50)  // h
        bb.putShort(16, 0)   // chunk_idx
        bb.putShort(18, 2)   // chunk_count
        bb.put(20, KtosScreenPixelFormat.RGB565.code.toByte())
        bb.put(21, KtosScreenCodec.RLE16.code.toByte())
        bb.put(22, (KtosUsb2Protocol.SCREEN_CHUNK_KEYFRAME or KtosUsb2Protocol.SCREEN_CHUNK_PADDED4).toByte())
        bb.put(23, 0)
        bb.putInt(24, 120)   // frame_bytes
        bb.putInt(28, 60)    // payload_bytes
        val hdr = KtosUsb2Protocol.decodeScreenChunkHeader(bb, 32 + 60 + 4)
        assertNotNull(hdr)
        assertEquals(42L, hdr!!.frameSeq)
        assertEquals(10, hdr.x)
        assertEquals(20, hdr.y)
        assertEquals(100, hdr.width)
        assertEquals(50, hdr.height)
        assertEquals(0, hdr.chunkIdx)
        assertEquals(2, hdr.chunkCount)
        assertTrue(hdr.isKeyframe)

        // Missing PADDED4 bytes rejected
        assertNull(KtosUsb2Protocol.decodeScreenChunkHeader(bb, 32 + 60))
        // Out-of-bounds rectangle rejected
        bb.putShort(8, 750)
        assertNull(KtosUsb2Protocol.decodeScreenChunkHeader(bb, 32 + 60 + 4))
        // Bad magic rejected
        bb.putShort(8, 10)
        bb.putInt(0, KtosUsb2Protocol.IQ_FRAME_MAGIC)
        assertNull(KtosUsb2Protocol.decodeScreenChunkHeader(bb, 32 + 60 + 4))
    }

    @Test
    fun touchAndKeyEventWireEncodingAndKeyValidation() {
        val touch = KtosUsb2Protocol.encodeTouchEvent(999, -5, KtosTouchAction.MOVE)
        assertEquals(KtosUsb2Protocol.TOUCH_EVENT_BYTES, touch.size)
        val tbb = ByteBuffer.wrap(touch).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, tbb.getInt(0))
        assertEquals(799, tbb.getShort(4).toInt() and 0xFFFF)
        assertEquals(0, tbb.getShort(6).toInt() and 0xFFFF)
        assertEquals(KtosTouchAction.MOVE.code, tbb.get(8).toInt() and 0xFF)

        val key = KtosUsb2Protocol.encodeKeyEvent(
            action = KtosKeyAction.REPEAT,
            code = KtosKeyCodes.PLUS,
            delta = 12,
            shift = true
        )
        assertEquals(KtosUsb2Protocol.KEY_EVENT_BYTES, key.size)
        val kbb = ByteBuffer.wrap(key).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, kbb.getInt(0))
        assertEquals(KtosKeyCodes.PLUS, kbb.getShort(4).toInt() and 0xFFFF)
        assertEquals(12, kbb.getShort(6).toInt())
        assertEquals(KtosKeyAction.REPEAT.code, kbb.get(8).toInt() and 0xFF)
        assertEquals(KtosUsb2Protocol.KEY_MOD_SHIFT, kbb.get(9).toInt() and 0xFF)
        assertEquals(0, kbb.getShort(10).toInt())
        assertEquals(0, kbb.getInt(12))

        assertTrue(KtosKeyCodes.isValidKeyCode(KtosKeyCodes.F1))
        assertTrue(KtosKeyCodes.isValidKeyCode(KtosKeyCodes.MAIN_PRESS))
        assertTrue(KtosKeyCodes.isValidKeyCode(KtosKeyCodes.APP_EXIT))
        assertTrue(KtosKeyCodes.isValidKeyCode(KtosKeyCodes.EVENT_LONG or (KtosKeyCodes.ENTER and 0xFF)))
        assertTrue(KtosKeyCodes.isValidKeyCode(KtosKeyCodes.EVENT_SHORT or KtosKeyCodes.applyShift(KtosKeyCodes.AUX6)))
        assertFalse(KtosKeyCodes.isValidKeyCode(0x8099))
        assertFalse(KtosKeyCodes.isValidKeyCode(0x8010))
        assertFalse(KtosKeyCodes.isValidKeyCode(0x1001))
    }

    @Test
    fun screenRle16DecodeAndDirtyRectBlit() {
        // Construct RLE16 stream with:
        // 1) literal run of 3 pixels: 0x1111, 0x2222, 0x3333 (ctrl = 0x02)
        // 2) short repeat of 5 pixels: 0xAAAA (ctrl = 0x80 + 5 - 2 = 0x83)
        // 3) long repeat of 200 pixels: 0x5555 (ctrl = 0xFF, u16 LE = 200)
        // Total = 208 pixels -> 16 x 13 dirty rectangle
        val rle = ByteArrayOutputStream()
        fun putU16(v: Int) {
            rle.write(v and 0xFF)
            rle.write((v ushr 8) and 0xFF)
        }
        rle.write(0x02)
        putU16(0x1111); putU16(0x2222); putU16(0x3333)
        rle.write(0x80 + (5 - 2))
        putU16(0xAAAA)
        rle.write(0xFF)
        putU16(200)
        putU16(0x5555)
        val encoded = rle.toByteArray()

        val decoded = ShortArray(208)
        assertEquals(0, KtosUsb2Codec.decodeScreenRle16(encoded, 0, encoded.size, decoded, 208))
        assertEquals(0x1111.toShort(), decoded[0])
        assertEquals(0x2222.toShort(), decoded[1])
        assertEquals(0x3333.toShort(), decoded[2])
        for (i in 3 until 8) assertEquals(0xAAAA.toShort(), decoded[i])
        for (i in 8 until 208) assertEquals(0x5555.toShort(), decoded[i])

        // Overflow & truncated streams must fail
        assertEquals(
            KtosUsb2Protocol.ERR_EOVERFLOW,
            KtosUsb2Codec.decodeScreenRle16(encoded, 0, encoded.size, ShortArray(100), 100)
        )
        assertEquals(
            KtosUsb2Protocol.ERR_EBADMSG,
            KtosUsb2Codec.decodeScreenRle16(encoded, 0, encoded.size - 1, ShortArray(208), 208)
        )

        // Sub-rectangle blit into 800x480 RGB565 framebuffer at (x=20, y=10, w=16, h=13)
        val fb = ByteBuffer.allocateDirect(KtosUsb2Protocol.SCREEN_FB_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(
            0,
            KtosUsb2Codec.applyScreenRectToRgb565(
                codec = KtosScreenCodec.RLE16,
                src = encoded,
                srcOffset = 0,
                srcLen = encoded.size,
                x = 20,
                y = 10,
                w = 16,
                h = 13,
                fbBuf = fb
            )
        )
        // Pixel (20, 10) = index 0 -> 0x1111; (21, 10) -> 0x2222; (23, 10) -> 0xAAAA; (19, 10) untouched 0
        assertEquals(0.toShort(), fb.getShort((10 * 800 + 19) * 2))
        assertEquals(0x1111.toShort(), fb.getShort((10 * 800 + 20) * 2))
        assertEquals(0x2222.toShort(), fb.getShort((10 * 800 + 21) * 2))
        assertEquals(0xAAAA.toShort(), fb.getShort((10 * 800 + 23) * 2))
        assertEquals(0x5555.toShort(), fb.getShort((22 * 800 + 35) * 2))
        assertEquals(0.toShort(), fb.getShort((22 * 800 + 36) * 2))
    }

    @Test
    fun netBridgeWireLayoutsMatchFirmwareProtocol() {
        val pollReq = KtosUsb2Protocol.encodeNetPollReq(
            hostFlags = KtosUsb2Protocol.NET_HOST_ONLINE or KtosUsb2Protocol.NET_HOST_ALLOW_ANY,
            maxChunkBytes = 16384,
            activeReqId = 7
        )
        assertEquals(KtosUsb2Protocol.NET_POLL_REQ_BYTES, pollReq.size)
        val pbb = ByteBuffer.wrap(pollReq).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, pbb.getInt(0))
        assertEquals(3, pbb.getInt(4))
        assertEquals(16384, pbb.getInt(8))
        assertEquals(7, pbb.getInt(12))

        // Build synthetic OP_NET_POLL ACT_START reply matching kc_usb2_net_poll_rep + req_meta + payload
        val url = "https://example.org/test?k=1".toByteArray(Charsets.UTF_8)
        val hdrs = "Content-Type: text/plain\r\nX-A: 42\r\n".toByteArray(Charsets.UTF_8)
        val body = "hello".toByteArray(Charsets.UTF_8)
        val repBuf = ByteBuffer.allocate(
            KtosUsb2Protocol.NET_POLL_REP_BYTES + KtosUsb2Protocol.NET_REQ_META_BYTES +
                url.size + hdrs.size + body.size
        ).order(ByteOrder.LITTLE_ENDIAN)
        repBuf.putInt(1) // version
        repBuf.putInt(KtosUsb2Protocol.NET_ACT_START)
        repBuf.putInt(99) // req_id
        repBuf.putInt(KtosUsb2Protocol.NET_POLL_TX_EOF)
        repBuf.putInt(65536) // rx_window
        repBuf.putInt(0) // tx_avail
        repBuf.putInt(0)
        repBuf.putInt(0)
        // req_meta (32 B)
        repBuf.putInt(KtosHttpMethod.POST.code)
        repBuf.putInt(KtosUsb2Protocol.NET_REQ_FOLLOW_REDIRECTS)
        repBuf.putInt(15_000)
        repBuf.putInt(url.size)
        repBuf.putInt(hdrs.size)
        repBuf.putInt(body.size)
        repBuf.putLong(body.size.toLong())
        repBuf.put(url)
        repBuf.put(hdrs)
        repBuf.put(body)

        val pollRep = KtosUsb2Protocol.decodeNetPollReply(repBuf.array())
        assertEquals(KtosUsb2Protocol.NET_ACT_START, pollRep.action)
        assertEquals(99, pollRep.reqId)
        assertEquals(65536, pollRep.rxWindow)
        assertTrue(pollRep.txEof)
        val req = pollRep.request
        assertNotNull(req)
        assertEquals(KtosHttpMethod.POST, req!!.method)
        assertEquals("https://example.org/test?k=1", req.url)
        assertTrue(req.followRedirects)
        assertFalse(req.bodyStreamed)
        assertEquals(listOf("Content-Type" to "text/plain", "X-A" to "42"), req.headers)
        assertArrayEquals(body, req.inlineBody)

        val bodyReq = KtosUsb2Protocol.encodeNetReqBodyReq(99, 16384L, 8192)
        assertEquals(KtosUsb2Protocol.NET_REQ_BODY_REQ_BYTES, bodyReq.size)
        val bbb = ByteBuffer.wrap(bodyReq).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, bbb.getInt(0))
        assertEquals(99, bbb.getInt(4))
        assertEquals(16384L, bbb.getLong(8))
        assertEquals(8192, bbb.getInt(16))

        val headReq = KtosUsb2Protocol.encodeNetRespHeadReq(
            reqId = 99,
            httpStatus = 200,
            flags = KtosUsb2Protocol.NET_RESP_HAS_LENGTH,
            contentLength = 123456L,
            headersUtf8 = hdrs
        )
        assertEquals(KtosUsb2Protocol.NET_RESP_HEAD_REQ_BYTES + hdrs.size, headReq.size)
        val hbb = ByteBuffer.wrap(headReq).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(200, hbb.getInt(8))
        assertEquals(123456L, hbb.getLong(16))
        assertEquals(hdrs.size, hbb.getInt(24))

        val dataReq = KtosUsb2Protocol.encodeNetRespDataReq(
            reqId = 99,
            offset = 4096L,
            data = body,
            flags = KtosUsb2Protocol.NET_DATA_EOF
        )
        assertEquals(KtosUsb2Protocol.NET_RESP_DATA_REQ_BYTES + body.size, dataReq.size)
        val dbb = ByteBuffer.wrap(dataReq).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(4096L, dbb.getLong(8))
        assertEquals(body.size, dbb.getInt(16))
        assertEquals(KtosUsb2Protocol.NET_DATA_EOF, dbb.getInt(20))

        val finReq = KtosUsb2Protocol.encodeNetFinishReq(
            reqId = 99,
            error = KtosUsb2Protocol.ERR_EACCES,
            totalRx = 100L,
            totalTx = 200L,
            detail = "blocked"
        )
        assertEquals(KtosUsb2Protocol.NET_FINISH_REQ_BYTES + 7, finReq.size)
        val fbb = ByteBuffer.wrap(finReq).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(KtosUsb2Protocol.ERR_EACCES, fbb.getInt(8))
        assertEquals(7, fbb.getInt(12))
        assertEquals(100L, fbb.getLong(16))
        assertEquals(200L, fbb.getLong(24))

        // 64-byte kc_usb2_net_status
        val stBuf = ByteBuffer.allocate(KtosUsb2Protocol.NET_STATUS_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        stBuf.putInt(1)   // version
        stBuf.putInt(1)   // host_online
        stBuf.putInt(3)   // host_flags
        stBuf.putInt(42)  // active_req_id
        stBuf.putInt(2)   // state ACTIVE
        stBuf.putInt(-13) // last_error
        stBuf.putLong(10L)
        stBuf.putLong(8L)
        stBuf.putLong(2L)
        stBuf.putLong(4096L)
        stBuf.putLong(8192L)
        val st = KtosUsb2Protocol.decodeNetStatus(stBuf.array())
        assertTrue(st.hostOnline)
        assertEquals(42, st.activeReqId)
        assertEquals(KtosUsb2Protocol.NET_STATE_ACTIVE, st.state)
        assertEquals(-13, st.lastError)
        assertEquals(10L, st.requestsTotal)
        assertEquals(4096L, st.txBytesTotal)
        assertEquals(8192L, st.rxBytesTotal)
    }

    @Test
    fun fastSpectrumJsonParserHandlesSciNotationAndNulls() {
        val json = """{"ok":true,"mode":1,"frame":98765,"preview":true,"points":4,"unit":"dBm","frequency":[9.5e+07,100000000,1.043215e8,105000000.5],"level":[-118.25,null,-72.5,0]}"""
        val frame = KtosUsb2Client.parseSpectrumJsonFast(json)
        assertNotNull(frame)
        assertEquals(1, frame!!.mode)
        assertEquals(98765L, frame.frame)
        assertTrue(frame.preview)
        assertEquals(4, frame.points)
        assertEquals("dBm", frame.unit)
        assertEquals(95_000_000.0, frame.frequenciesHz[0], 0.1)
        assertEquals(100_000_000.0, frame.frequenciesHz[1], 0.1)
        assertEquals(104_321_500.0, frame.frequenciesHz[2], 0.1)
        assertEquals(105_000_000.5, frame.frequenciesHz[3], 0.01)
        assertEquals(-118.25f, frame.levelsDbm[0], 1e-4f)
        assertTrue(frame.levelsDbm[1].isNaN())
        assertEquals(-72.5f, frame.levelsDbm[2], 1e-4f)
        assertEquals(0f, frame.levelsDbm[3], 1e-4f)

        // Error response returns null so caller routes through checkAgentOk
        assertNull(KtosUsb2Client.parseSpectrumJsonFast("""{"ok":false,"code":-11}"""))
    }

    @Test
    fun modeSubBwAndPollControlWireLayoutsMatchFirmware() {
        assertEquals("EPERM", KtosUsb2Protocol.errnoName(KtosUsb2Protocol.ERR_EPERM))

        // 16-byte kc_usb2_mode_req
        val mreq = KtosUsb2Protocol.encodeModeReq(KtosUsb2Mode.PURE_DATA, keepBgSubs = true)
        assertEquals(KtosUsb2Protocol.MODE_REQ_BYTES, mreq.size)
        val mbb = ByteBuffer.wrap(mreq).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, mbb.getInt(0))
        assertEquals(1, mbb.getInt(4))
        assertEquals(KtosUsb2Protocol.MODE_REQ_KEEP_BG_SUBS, mbb.getInt(8))
        assertEquals(0, mbb.getInt(12))

        // 32-byte kc_usb2_mode_status
        val mstBuf = ByteBuffer.allocate(KtosUsb2Protocol.MODE_STATUS_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        mstBuf.putInt(1)
        mstBuf.putInt(KtosUsb2Mode.PURE_DATA.code)
        mstBuf.putInt(
            KtosUsb2Protocol.MODE_FLAG_UI_LOCKED or
                KtosUsb2Protocol.MODE_FLAG_FULLSCREEN or
                KtosUsb2Protocol.MODE_FLAG_BW_WARNING
        )
        mstBuf.putInt(KtosUsb2Stream.SPECTRUM.bit or KtosUsb2Stream.POWER.bit)
        mstBuf.putInt(KtosUsb2Protocol.PURE_DATA_ALLOWED_MASK)
        mstBuf.putInt(3)
        mstBuf.putInt(7)
        mstBuf.putInt(0)
        val mst = KtosUsb2Protocol.decodeModeStatus(mstBuf.array())
        assertEquals(KtosUsb2Mode.PURE_DATA, mst.mode)
        assertTrue(mst.uiLocked && mst.fullscreen && mst.bwWarning)
        assertFalse(mst.localEscaped || mst.bwCritical)
        assertEquals(7L, mst.modeEpoch)
        assertEquals(3, mst.conflictRejects)

        // 64-byte kc_usb2_sub_req
        val gain = KtosUsb2SubConfig.packRfGain(attenuationDb = 12, amplifier = true, ifGainDb = 24)
        val sreq = KtosUsb2Protocol.encodeSubReq(
            KtosUsb2SubAction.SUBSCRIBE,
            KtosUsb2SubConfig(
                stream = KtosUsb2Stream.SPECTRUM,
                rateHz = 15,
                freqHz = 433_920_000L,
                param0 = 2_000_000,
                param1 = 400,
                param2 = 2,
                param3 = gain,
                flags = 0
            )
        )
        assertEquals(KtosUsb2Protocol.SUB_REQ_BYTES, sreq.size)
        val sbb = ByteBuffer.wrap(sreq).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, sbb.getInt(0))
        assertEquals(KtosUsb2SubAction.SUBSCRIBE.code, sbb.getInt(4))
        assertEquals(KtosUsb2Stream.SPECTRUM.id, sbb.getInt(8))
        assertEquals(15, sbb.getInt(12))
        assertEquals(433_920_000L, sbb.getLong(16))
        assertEquals(2_000_000, sbb.getInt(24))
        assertEquals(400, sbb.getInt(28))
        assertEquals(2, sbb.getInt(32))
        assertEquals(gain, sbb.getInt(36))
        assertEquals(0, sbb.getInt(44))
        assertEquals(0L, sbb.getLong(48))
        assertEquals(0L, sbb.getLong(56))

        // 64-byte kc_usb2_sub_status
        val sstBuf = ByteBuffer.allocate(KtosUsb2Protocol.SUB_STATUS_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        sstBuf.putInt(1)
        sstBuf.putInt(KtosUsb2Mode.SCREEN_MIRROR.code)
        sstBuf.putInt(KtosUsb2Protocol.MODE_FLAG_LOCAL_ESCAPED)
        sstBuf.putInt(KtosUsb2Stream.POWER.bit or KtosUsb2Stream.EVENTS.bit)
        sstBuf.putInt(KtosUsb2Protocol.SCREEN_MIRROR_ALLOWED_MASK)
        sstBuf.putInt(KtosUsb2BwLevel.WARN.code)
        sstBuf.putInt(KtosUsb2Protocol.BW_FLAG_HIGH_UTIL)
        sstBuf.putInt(25_000_000)
        sstBuf.putInt(21_000_000)
        sstBuf.putInt(22_000_000)
        sstBuf.putInt(4)
        sstBuf.putInt(0)
        sstBuf.putLong(555L)
        sstBuf.putLong(2L)
        val sst = KtosUsb2Protocol.decodeSubStatus(sstBuf.array())
        assertEquals(KtosUsb2Mode.SCREEN_MIRROR, sst.mode)
        assertTrue(sst.localEscaped)
        assertTrue(sst.isSubscribed(KtosUsb2Stream.POWER))
        assertFalse(sst.isSubscribed(KtosUsb2Stream.SPECTRUM))
        assertTrue(sst.isAllowed(KtosUsb2Stream.SCREEN))
        assertEquals(KtosUsb2BwLevel.WARN, sst.bwLevel)
        assertEquals(555L, sst.telemFramesSent)
        assertEquals(2L, sst.telemDropped)

        // 88-byte kc_usb2_bw_status
        val bwBuf = ByteBuffer.allocate(KtosUsb2Protocol.BW_STATUS_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        bwBuf.putInt(1)
        bwBuf.putInt(KtosUsb2BwLevel.CRITICAL.code)
        bwBuf.putInt(KtosUsb2Protocol.BW_FLAG_OVER_BUDGET or KtosUsb2Protocol.BW_FLAG_DROPS)
        bwBuf.putInt(97)
        bwBuf.putInt(25_000_000)
        bwBuf.putInt(24_300_000)
        bwBuf.putInt(26_000_000)
        bwBuf.putInt(24_000_000)
        bwBuf.putInt(0)
        bwBuf.putInt(300_000)
        bwBuf.putInt(12)
        bwBuf.putInt(KtosUsb2Stream.IQ.bit or KtosUsb2Stream.SPECTRUM.bit)
        bwBuf.putLong(10L)
        bwBuf.putLong(0L)
        bwBuf.putLong(3L)
        bwBuf.putLong(5L)
        bwBuf.putLong(9L)
        val bw = KtosUsb2Protocol.decodeBwStatus(bwBuf.array())
        assertEquals(KtosUsb2BwLevel.CRITICAL, bw.level)
        assertTrue(bw.isWarning && bw.isCritical)
        assertEquals(97, bw.utilPct)
        assertEquals(24_000_000, bw.iqWireBps)
        assertEquals(300_000, bw.telemWireBps)
        assertEquals(10L, bw.iqDropped)
        assertEquals(3L, bw.telemDropped)
        assertEquals(5L, bw.backpressureEvents)
        assertEquals(9L, bw.warnEventsEmitted)

        // 16-byte kc_usb2_sub_poll_req + 24-byte reply + 32-byte POWER payload
        val pollReq = KtosUsb2Protocol.encodeSubPollReq(KtosUsb2Stream.POWER)
        assertEquals(KtosUsb2Protocol.SUB_POLL_REQ_BYTES, pollReq.size)
        val pwrPayload = ByteBuffer.allocate(KtosUsb2Protocol.POWER_SAMPLE_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(1); put(88); put(1); put(3)
            putShort(8382); putShort(12000); putShort(5050); putShort(245)
            putInt(666666); putInt(2); putInt(0x05); putLong(0L)
        }.array()
        val pollRepBytes = ByteBuffer.allocate(KtosUsb2Protocol.SUB_POLL_REP_BYTES + pwrPayload.size)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply {
                putInt(1); putInt(KtosUsb2Stream.POWER.id); putInt(1); putInt(pwrPayload.size)
                putLong(9_876_543L); put(pwrPayload)
            }.array()
        val pollRep = KtosUsb2Protocol.decodeSubPollReply(pollRepBytes)
        assertTrue(pollRep.valid)
        assertEquals(KtosUsb2Stream.POWER, pollRep.stream)
        assertEquals(9_876_543L, pollRep.timestampUs)
        assertNotNull(pollRep.power)
        assertEquals(88, pollRep.power!!.batteryPct)
        assertEquals(8382, pollRep.power!!.batteryMv)
        assertEquals(24.5, pollRep.power!!.cpuUtilPct, 0.01)
    }

    @Test
    fun allTelemetryPayloadsAndTelemDemodFrameHeadersDecodeExact() {
        // BARO (40 B)
        val baroBytes = ByteBuffer.allocate(KtosUsb2Protocol.BARO_SAMPLE_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x0F); putInt(101788); putInt(12345); putInt(26500); putInt(56700); putInt(43900); putInt(38100)
            putInt(50); putLong(123456789L)
        }.array()
        val baro = KtosUsb2Protocol.decodeBaroSample(baroBytes)!!
        assertTrue(baro.hasBaro && baro.hasCpuTemp && baro.hasRficTemp && baro.hasRfBoardTemp)
        assertEquals(1017.88, baro.pressureHpa, 1e-3)
        assertEquals(56.7, baro.cpuTempC, 1e-3)
        assertEquals(43.9, baro.rficTempC, 1e-3)

        // ATTITUDE (64 B)
        val attBytes = ByteBuffer.allocate(KtosUsb2Protocol.ATTITUDE_SAMPLE_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt((1 shl 0) or (1 shl 1) or (1 shl 5) or (1 shl 6))
            putInt(10); putInt(20)
            putInt(-12500); putInt(4300); putInt(180000); putInt(271500)
            putInt(10); putInt(-20); putInt(1000)
            putInt(5); putInt(-5); putInt(0)
            putInt(100); putInt(200); putInt(300)
        }.array()
        val att = KtosUsb2Protocol.decodeAttitudeSample(attBytes)!!
        assertTrue(att.imuPresent && att.magPresent && att.tiltValid && att.headingValid)
        assertEquals(-12.5, att.pitchDeg, 1e-3)
        assertEquals(271.5, att.headingDeg, 1e-3)
        assertEquals(1000, att.accelMg[2])
        assertEquals(300, att.magNut[2])

        // GPS (48 B)
        val gpsBytes = ByteBuffer.allocate(KtosUsb2Protocol.GPS_SAMPLE_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(1); put(1); put(1); put(0); put(3); put(11); put(0x0F); put(1)
            putInt(366793200); putInt(1171819900); putInt(5200); putInt(125); putInt(1700000000); putInt(42)
            putShort(2026); put(12); put(26); put(3); put(45); put(12); put(0); putLong(0L)
        }.array()
        val gps = KtosUsb2Protocol.decodeGpsSample(gpsBytes)!!
        assertTrue(gps.supported && gps.enabled && gps.active && gps.hasPosition && gps.hasTime)
        assertEquals(11, gps.satellites)
        assertEquals(36.67932, gps.latitudeDeg, 1e-5)
        assertEquals(117.18199, gps.longitudeDeg, 1e-5)
        assertEquals(2026, gps.year)

        // SPECTRUM (48 B hdr + 4 bins * 2 B)
        val specBytes = ByteBuffer.allocate(KtosUsb2Protocol.SPECTRUM_SAMPLE_HDR_BYTES + 8)
            .order(ByteOrder.LITTLE_ENDIAN).apply {
                putLong(99_000_000L); putLong(101_000_000L); putLong(100_000_000L)
                putInt(2_000_000); putInt(10_000); putInt(64)
                putShort(4); put(2); put(0x05)
                putShort(-4250); putShort(-9800); putInt(2)
                putShort(-9800); putShort(-9500); putShort(-4250); putShort(-9600)
            }.array()
        val spec = KtosUsb2Protocol.decodeSpectrumSample(specBytes)!!
        assertTrue(spec.validRf && spec.iqDerived && !spec.overload)
        assertEquals(4, spec.binCount)
        assertEquals(2, spec.rxPort)
        assertEquals(-42.5, spec.peakDbm, 1e-3)
        val sf = spec.toSpectrumFrame()
        assertEquals(4, sf.points)
        assertEquals(99_000_000.0, sf.frequenciesHz[0], 1.0)
        assertEquals(101_000_000.0, sf.frequenciesHz[3], 1.0)
        assertEquals(-42.5f, sf.levelsDbm[2], 1e-3f)

        // RECEIVER (48 B)
        val rxBytes = ByteBuffer.allocate(KtosUsb2Protocol.RECEIVER_SAMPLE_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            putLong(433_920_000L); putLong(433_920_000L); putInt(2_000_000); putInt(12_500); putInt(2_000_000)
            put(1); put(2); put(10); put(1); put(20); put(1); put(1); put(0x09)
            putShort(-6650); putShort(-6700); putInt(99); putInt(0)
        }.array()
        val rx = KtosUsb2Protocol.decodeReceiverSample(rxBytes)!!
        assertTrue(rx.rxRunning && rx.iqDerived && rx.squelchOpen && rx.fieldValid)
        assertEquals(433_920_000L, rx.centerFreqHz)
        assertEquals(-66.5, rx.fieldDbm, 1e-3)

        // EVENTS (48 B)
        val evBytes = ByteBuffer.allocate(KtosUsb2Protocol.EVENT_PAYLOAD_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(KtosUsb2EventType.MODE_CHANGED.code)
            putInt(KtosUsb2Mode.SCREEN_MIRROR.code)
            putInt(KtosUsb2BwLevel.OK.code)
            putInt(0); putInt(0); putInt(25_000_000); putInt(0)
            putInt(KtosUsb2Protocol.MODE_FLAG_LOCAL_ESCAPED)
            putLong(0L); putLong(17L)
        }.array()
        val ev = KtosUsb2Protocol.decodeUsb2Event(evBytes)!!
        assertEquals(KtosUsb2EventType.MODE_CHANGED, ev.eventType)
        assertTrue(ev.isLocalEscape)
        assertEquals(17L, ev.eventSeq)

        // KTL1 header + PADDED4 check
        val ktl = ByteBuffer.allocate(32 + 48 + 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0, KtosUsb2Protocol.TELEM_FRAME_MAGIC)
            putInt(4, 19)
            putLong(8, 555555L)
            putShort(16, KtosUsb2Stream.EVENTS.id.toShort())
            put(18, KtosUsb2Protocol.TELEM_FMT_BINARY.toByte())
            put(19, (KtosUsb2Protocol.TELEM_FLAG_PADDED4 or KtosUsb2Protocol.TELEM_FLAG_BW_WARNING).toByte())
            putInt(20, 48)
            putInt(24, 1)
            putInt(28, KtosUsb2EventType.MODE_CHANGED.code)
        }
        val th = KtosUsb2Protocol.decodeTelemFrameHeader(ktl, 32 + 48 + 4)!!
        assertEquals(19L, th.seq)
        assertEquals(KtosUsb2Stream.EVENTS, th.stream)
        assertNull(KtosUsb2Protocol.decodeTelemFrameHeader(ktl, 32 + 48)) // missing PADDED4

        // KDM1 header + PADDED4 check
        val kdm = ByteBuffer.allocate(32 + 64 + 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0, KtosUsb2Protocol.DEMOD_FRAME_MAGIC)
            putInt(4, 5)
            putLong(8, 101_700_000L)
            putInt(16, 32_000)
            putShort(20, 16)
            put(22, 1)
            put(23, 2)
            put(24, (KtosUsb2Protocol.DEMOD_FLAG_SQUELCH_OPEN or KtosUsb2Protocol.FRAME_FLAG_PADDED4).toByte())
            put(25, 85)
            putShort(26, -540)
            putInt(28, 64)
        }
        val dh = KtosUsb2Protocol.decodeDemodFrameHeader(kdm, 32 + 64 + 4)!!
        assertEquals(5L, dh.seq)
        assertEquals(32_000, dh.sampleRateHz)
        assertEquals(2, dh.channels)
        assertEquals(-540, dh.fieldDbmX10)
        assertNull(KtosUsb2Protocol.decodeDemodFrameHeader(kdm, 32 + 64))
    }
}
