package app.noveltts.engine.edge

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EdgeFramesTest {

    @Test fun connectionRotationPreservesAgeAndIdleThresholds() {
        assertEquals(2, EdgeConnectionPolicy.MAX_IDLE_SOCKETS)
        assertEquals(10_000L, EdgeConnectionPolicy.HANDSHAKE_TIMEOUT_MS)
        assertEquals(10_000L, EdgeConnectionPolicy.handshakeWaitMs(60_000L))
        assertEquals(10_000L, EdgeConnectionPolicy.handshakeWaitMs(10_000L))
        assertEquals(4_500L, EdgeConnectionPolicy.handshakeWaitMs(4_500L))
        assertEquals(0L, EdgeConnectionPolicy.handshakeWaitMs(0L))
        assertEquals(0L, EdgeConnectionPolicy.handshakeWaitMs(-500L))
        assertNull(EdgeConnectionPolicy.expired(240_000, 15_000))
        assertEquals("max-age", EdgeConnectionPolicy.expired(240_001, 4_000))
        assertEquals("idle-expired", EdgeConnectionPolicy.expired(90_000, 15_001))
        assertTrue(!EdgeConnectionPolicy.retireOnReturn(235_000))
        assertTrue(EdgeConnectionPolicy.retireOnReturn(235_001))
    }

    @Test fun streamStallDeadlineResetsOnNewFramesAndExpiresAtEightSeconds() {
        val t0 = 5_000_000_000L
        val stall = EdgeStreamStall(t0)
        assertEquals(8_000L, stall.limitMs)
        assertEquals(1L, stall.remainingMs(t0 + 7_999_999_999L))
        assertEquals(0L, stall.remainingMs(t0 + 8_000_000_000L))
        // 收到新帧后重新计 8 秒，乱序旧时间戳不回退。
        stall.onFrame(t0 + 4_000_000_000L)
        stall.onFrame(t0 + 2_000_000_000L)
        assertEquals(4_000L, stall.remainingMs(t0 + 8_000_000_000L))
        assertEquals(0L, stall.remainingMs(t0 + 12_000_000_000L))
    }

    @Test fun handshakeRejectsInconsistentWallClockStages() {
        assertEquals("open=1000ms preSend=650ms upgrade=300ms", EdgeConnectionPolicy.handshake(1000, 500, 1150, 1450))
        assertEquals("open=1000ms", EdgeConnectionPolicy.handshake(1000, 500, 200, 1450))
        assertEquals("open=1000ms", EdgeConnectionPolicy.handshake(1000, 500, 1150, 4000))
    }

    @Test fun firstFrameDeadlineUsesTimeSinceSendAndConnectionType() {
        val sent = 2_000_000_000L
        val fresh = EdgeFirstFrame(false, sent)
        val shortFresh = EdgeFirstFrame(false, sent, shortFreshLimit = true)
        val reused = EdgeFirstFrame(true, sent)
        assertEquals(1L, reused.remainingMs(sent + 3_499_999_999L))
        assertEquals(0L, reused.remainingMs(sent + 3_500_000_000L))
        assertEquals(6_500L, fresh.remainingMs(sent + 3_500_000_000L))
        assertEquals(2_500L, shortFresh.remainingMs(sent + 3_500_000_000L))
        assertEquals(0L, shortFresh.remainingMs(sent + 6_000_000_000L))
        assertEquals(10_000L, fresh.limitMs)
        assertEquals(6_000L, shortFresh.limitMs)
        assertEquals(3_500L, reused.limitMs)
        assertEquals(0L, fresh.remainingMs(sent + 10_000_000_000L))
        assertEquals(0L, fresh.remainingMs(sent + 300_000_000_000L))
    }

    @Test fun shortFreshWindowKeepsSlowSuccessesAndOnlySavesTimeOnSilentAttempts() {
        // 时间从发出 SSML 算起，连接重置先于时限时不计任何节省。
        fun replay(short: Boolean, firstMs: Long?, resetMs: Long?): Pair<Long, Int> {
            val limit = EdgeFirstFrame(false, 0, short)
            val elapsed = minOf(firstMs ?: Long.MAX_VALUE, resetMs ?: Long.MAX_VALUE, limit.limitMs)
            if (firstMs == elapsed && limit.remainingMs(elapsed * 1_000_000) > 0) return elapsed to 1
            // 相同的退避及末次重试序列，最后一次允许慢首帧。
            val last = EdgeFirstFrame(false, 0)
            assertTrue(last.remainingMs(9_999_000_000) > 0)
            return (elapsed + 250 + 9_999) to 2
        }
        for (normal in listOf(3_658L, 4_879L, 5_999L)) {
            assertEquals(normal to 1, replay(true, normal, null))
            assertEquals(replay(false, normal, null), replay(true, normal, null))
        }
        for (reset in listOf(1L, 2_670L, 5_999L)) {
            assertEquals(replay(false, null, reset), replay(true, null, reset))
        }
        assertEquals(16_249L to 2, replay(true, null, null))
        assertEquals(20_249L to 2, replay(false, null, null))
        // 超过候选上限的成功样本存在重发风险，不能把 4 秒当作实测加速。
        assertEquals(1, replay(false, 6_001, null).second)
        assertEquals(2, replay(true, 6_001, null).second)
        for (policy in listOf(EdgeFirstFrame(true, 0), EdgeFirstFrame(false, 0, true), EdgeFirstFrame(false, 0))) {
            val cutoff = policy.limitMs * 1_000_000
            assertEquals(1L, policy.remainingMs(cutoff - 1))
            assertEquals(0L, policy.remainingMs(cutoff))
            assertEquals(0L, policy.remainingMs(cutoff + 1))
        }
    }

    private fun frame(header: String, payload: ByteArray): ByteArray {
        val headerBytes = header.toByteArray(Charsets.ISO_8859_1)
        val length = headerBytes.size
        val out = ByteArray(2 + headerBytes.size + payload.size)
        out[0] = ((length shr 8) and 0xFF).toByte()
        out[1] = (length and 0xFF).toByte()
        headerBytes.copyInto(out, 2)
        payload.copyInto(out, 2 + headerBytes.size)
        return out
    }

    private val audioHeader =
        "X-RequestId:ABC\r\nContent-Type:audio/mpeg\r\nX-StreamId:DEF\r\nPath:audio\r\n"

    @Test
    fun `payload starts right after declared header length`() {
        val payload = byteArrayOf(0xFF.toByte(), 0xF3.toByte(), 0x64, 0xC4.toByte(), 0x00, 0x00, 0x00, 0x03)
        val parsed = EdgeFrames.parse(frame(audioHeader, payload))!!
        assertTrue(parsed.header.contains("Path:audio"))
        // 不能丢掉 MP3 帧同步头，否则解码出来是电音
        assertArrayEquals(payload, parsed.payload)
    }

    @Test
    fun `header length is big endian`() {
        val payload = ByteArray(700) { it.toByte() }
        val parsed = EdgeFrames.parse(frame("Path:audio\r\n", payload))!!
        assertEquals(700, parsed.payload.size)
        assertArrayEquals(payload, parsed.payload)
    }

    @Test
    fun `payload may contain crlf sequences`() {
        val payload = byteArrayOf(0x0D, 0x0A, 0x0D, 0x0A, 0x41)
        val parsed = EdgeFrames.parse(frame(audioHeader, payload))!!
        assertArrayEquals(payload, parsed.payload)
    }

    @Test
    fun `truncated frame is rejected`() {
        val header = "Path:audio\r\n"
        val bytes = frame(header, byteArrayOf(1, 2, 3))
        assertNull(EdgeFrames.parse(bytes.copyOfRange(0, 5)))
    }

    @Test
    fun `empty payload yields empty bytes`() {
        val parsed = EdgeFrames.parse(frame("Path:turn.start\r\n", ByteArray(0)))!!
        assertTrue(parsed.payload.isEmpty())
    }

    @Test
    fun `mp3 frame framer splits edge 24khz mono frames across arbitrary chunk boundaries and skips id3`() {
        // MPEG-2 Layer III, 24 kHz, 48 kbps, mono -> 72 * 48000 / 24000 = 144 bytes, 24000 us
        fun mpeg2Frame(marker: Byte): ByteArray = ByteArray(144).apply {
            this[0] = 0xFF.toByte()
            this[1] = 0xF3.toByte()
            this[2] = 0x64.toByte()
            this[3] = 0xC4.toByte()
            this[4] = marker
        }
        val id3 = ByteArray(14).apply {
            this[0] = 'I'.code.toByte(); this[1] = 'D'.code.toByte(); this[2] = '3'.code.toByte()
            this[3] = 3; this[9] = 4 // 10-byte header + 4-byte payload
        }
        val stream = id3 + byteArrayOf(0x00, 0x12) + mpeg2Frame(1) + mpeg2Frame(2) + mpeg2Frame(3)
        val framer = Mp3FrameFramer()
        val frames = mutableListOf<Pair<Mp3FrameFramer.FrameInfo, Byte>>()
        // Feed 17-byte misaligned slices to simulate fragmented WebSocket payloads
        var offset = 0
        while (offset < stream.size) {
            val len = minOf(17, stream.size - offset)
            framer.feed(stream, offset, len) { info, data, fOff, fLen ->
                assertEquals(144, fLen)
                frames += info to data[fOff + 4]
            }
            offset += len
        }
        assertEquals(3, frames.size)
        assertEquals(listOf<Byte>(1, 2, 3), frames.map { it.second })
        frames.forEach { (info, _) ->
            assertEquals(24_000, info.sampleRate)
            assertEquals(1, info.channels)
            assertEquals(144, info.frameSize)
            assertEquals(24_000L, info.durationUs)
        }
    }
}
