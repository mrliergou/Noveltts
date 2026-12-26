package app.noveltts.forward

import app.noveltts.data.backup.BackupManager
import app.noveltts.data.config.RulesImport
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.data.voicepack.VoicePackCatalog
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.api.PcmAudio
import app.noveltts.engine.api.SynthesisError
import app.noveltts.engine.api.SynthesisHandle
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ForwardProtocolTest {
    private fun input(text: String) = text.toByteArray(Charsets.UTF_8).inputStream()
    private fun error(action: () -> Unit): ForwardHttpException = assertThrows(ForwardHttpException::class.java, action)
    private val backend = object : ForwardSynthesisBackend {
        override fun voices(): List<VoiceDescriptor> = emptyList()
        override fun synthesize(voiceId: String?, text: String, rate: Float, pitch: Float, volume: Float, context: ForwardRequestContext): ForwardAudio =
            throw AssertionError("Unexpected synthesis")
    }

    @Test
    fun framingHeadersChunkedBodiesHostRebindingAndDeadlinesEnforceLimits() {
        fun response(headers: String): String {
            val out = ByteArrayOutputStream()
            TtsHttpHandler(backend) { ForwardConfig() }.handle(input("GET /health HTTP/1.1\r\n$headers\r\n"), out)
            return out.toString("UTF-8")
        }
        assertTrue(response("Host: 127.0.0.1:1233\r\n").startsWith("HTTP/1.1 200"))
        assertTrue(response("Host: attacker.invalid\r\n").contains("host_denied"))
        assertTrue(response("Host: localhost\r\nOrigin: https://attacker.invalid\r\n").contains("browser_origin_denied"))
        assertTrue(response("Host: user@localhost\r\n").contains("invalid_host"))

        assertEquals("1234", ForwardProtocol.readLine(input("1234\r\n"), 4))
        assertEquals("request_too_long", error { ForwardProtocol.readLine(input("12345\n"), 4) }.code)
        assertEquals("headers_truncated", error { ForwardProtocol.readHeaders(input("X-Test: value\r\n")) }.code)
        assertEquals("ambiguous_framing", error { ForwardProtocol.readHeaders(input("Content-Length: 1\r\nContent-Length: 1\r\n\r\n")) }.code)
        assertEquals("ambiguous_framing", error { ForwardProtocol.readBody(input(""), mapOf("transfer-encoding" to "chunked", "content-length" to "0")) }.code)
        assertEquals("unsupported_encoding", error { ForwardProtocol.readBody(input("0\r\n\r\n"), mapOf("transfer-encoding" to "gzip, chunked")) }.code)
        assertEquals("invalid_length", error { ForwardProtocol.readBody(input(""), mapOf("content-length" to "-1")) }.code)
        assertEquals("invalid_trailer", error { ForwardProtocol.readChunkedBody(input("0\r\nContent-Length: 4\r\n\r\n")) }.code)
        assertArrayEquals("a".toByteArray(), ForwardProtocol.readChunkedBody(input("1\r\na\r\n0\r\nX-Test: a\r\n\r\n")))
        assertEquals(413, error { ForwardProtocol.readChunkedBody(input("1\r\na\r\n7fffffffffffffff\r\n")) }.status)

        var now = 0L
        val guarded = ForwardRequestContext(100) { now }.guardInput(object : ByteArrayInputStream(ByteArray(8)) {
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int { now += 60; return super.read(bytes, offset, length) }
        })
        assertEquals(4, guarded.read(ByteArray(4)))
        assertEquals(504, error { guarded.read(ByteArray(4)) }.status)
    }

    @Test
    fun ttsDiagnosticsDistinguishFirstPcmFromFlushedResponse() {
        var now = 100L
        val ctx = ForwardRequestContext(clockMs = { now })
        val fake = object : ForwardSynthesisBackend {
            override fun voices() = emptyList<VoiceDescriptor>()
            override fun synthesize(voiceId: String?, text: String, rate: Float, pitch: Float, volume: Float,
                context: ForwardRequestContext): ForwardAudio {
                val collector = ForwardPcmCollector(context = context)
                now += 50
                collector.onAudio(byteArrayOf(1, 0), 0, 2)
                now += 20
                collector.onAudio(byteArrayOf(2, 0), 0, 2)
                collector.onComplete()
                return collector.await(context)
            }
        }
        val handler = TtsHttpHandler(fake) { ForwardConfig() }
        val request = "GET /tts?text=private-body HTTP/1.1\r\nHost: 127.0.0.1:1233\r\n\r\n"
        val output = ByteArrayOutputStream()
        handler.handle(input(request), output, ctx)
        assertTrue(output.toString("UTF-8").startsWith("HTTP/1.1 200"))
        assertEquals("write-audio-response", ctx.currentStage)
        val entries = DiagnosticsLog.entries().filter { it.message.contains(ctx.id) }
        assertEquals(3, entries.size)
        assertTrue(entries.none { it.toString().contains("private-body") })
        assertEquals("elapsed=50ms", entries[1].detail)
        assertEquals("status=200 bytes=4 elapsed=70ms", entries.last().detail)
        val invalid = ForwardRequestContext()
        handler.handle(input(request.replace("private-body", "")), ByteArrayOutputStream(), invalid)
        val errors = DiagnosticsLog.entries().filter { it.message.contains(invalid.id) }
        assertTrue(errors.any { it.message.endsWith("处理失败") })
        assertFalse(errors.any { it.message.endsWith("已写出音频响应") })
    }

    @Test
    fun responseWriteFailureKeepsRequestIdStageAndWrittenBytes() {
        val pcm = byteArrayOf(1, 0)
        val fake = object : ForwardSynthesisBackend {
            override fun voices() = emptyList<VoiceDescriptor>()
            override fun synthesize(voiceId: String?, text: String, rate: Float, pitch: Float, volume: Float,
                context: ForwardRequestContext) = ForwardAudio(24_000, pcm)
        }
        val request = "GET /tts?text=hello HTTP/1.1\r\nHost: 127.0.0.1:1233\r\n\r\n"
        val responseHeader = "HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\n" +
            "Content-Length: ${PcmAudio.wavTotalBytes(pcm.size)}\r\nCache-Control: no-store\r\n" +
            "Content-Disposition: inline; filename=\"tts.wav\"\r\nConnection: close\r\n\r\n"
        val headerBytes = responseHeader.toByteArray(Charsets.US_ASCII)
        val wavHeader = PcmAudio.wavHeader(pcm.size, 24_000)
        val expectedTotal = headerBytes.size + wavHeader.size + pcm.size
        for (failAtWrite in 1..3) {
            val ctx = ForwardRequestContext()
            val underlying = object : ByteArrayOutputStream() {
                private var writes = 0
                private var broken = false
                var writtenBeforeFailure = 0L
                    private set
                override fun write(bytes: ByteArray, offset: Int, length: Int) {
                    if (broken || ++writes == failAtWrite) {
                        broken = true
                        throw java.io.IOException("Broken pipe")
                    }
                    super.write(bytes, offset, length)
                    writtenBeforeFailure += length
                }
            }
            val output = BufferedOutputStream(underlying)
            TtsHttpHandler(fake) { ForwardConfig() }.handle(input(request), output, ctx)
            val expectedWritten = when (failAtWrite) {
                1 -> 0L
                2 -> headerBytes.size.toLong()
                else -> (headerBytes.size + wavHeader.size).toLong()
            }
            assertEquals(expectedWritten, underlying.writtenBeforeFailure)
            val failure = DiagnosticsLog.entries().last { it.message == "HTTP 请求 ${ctx.id} 处理失败" }
            assertEquals(
                "stage=write-audio-response response-bytes-written=$expectedWritten " +
                    "response-bytes-total=$expectedTotal error=IOException · Broken pipe",
                failure.detail,
            )
            assertEquals("write-audio-response", ctx.currentStage)
        }
    }

    @Test
    fun bufferedFlushFailureDoesNotCountUnflushedShortResponse() {
        val pcm = byteArrayOf(1, 0)
        val fake = object : ForwardSynthesisBackend {
            override fun voices() = emptyList<VoiceDescriptor>()
            override fun synthesize(voiceId: String?, text: String, rate: Float, pitch: Float, volume: Float,
                context: ForwardRequestContext) = ForwardAudio(24_000, pcm)
        }
        val request = "GET /tts?text=hello HTTP/1.1\r\nHost: 127.0.0.1:1233\r\n\r\n"
        val responseHeader = "HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\n" +
            "Content-Length: ${PcmAudio.wavTotalBytes(pcm.size)}\r\nCache-Control: no-store\r\n" +
            "Content-Disposition: inline; filename=\"tts.wav\"\r\nConnection: close\r\n\r\n"
        val headerBytes = responseHeader.toByteArray(Charsets.US_ASCII)
        val wavHeader = PcmAudio.wavHeader(pcm.size, 24_000)
        val expectedTotal = headerBytes.size + wavHeader.size + pcm.size
        for (failAtFlush in 1..2) {
            val ctx = ForwardRequestContext()
            val underlying = object : ByteArrayOutputStream() {
                private var flushes = 0
                override fun flush() {
                    if (++flushes == failAtFlush) throw java.io.IOException("Broken pipe")
                }
            }
            val output = BufferedOutputStream(underlying)
            TtsHttpHandler(fake) { ForwardConfig() }.handle(input(request), output, ctx)
            // The component whose flush failed is not counted; only previously flushed components are included.
            val expectedWritten = if (failAtFlush == 1) 0L else headerBytes.size.toLong()
            val failure = DiagnosticsLog.entries().last { it.message == "HTTP 请求 ${ctx.id} 处理失败" }
            assertEquals(
                "stage=write-audio-response response-bytes-written=$expectedWritten " +
                    "response-bytes-total=$expectedTotal error=IOException · Broken pipe",
                failure.detail,
            )
            assertEquals("write-audio-response", ctx.currentStage)
        }
    }

    @Test
    fun httpDeadlineStartsAtAcceptAndLateHandleIsCancelledOnce() {
        var now = 500L
        val ctx = ForwardRequestContext(120L) { now }
        now += 100L
        ctx.beginSynthesis()
        assertEquals(620_000_000L, ctx.deadlineNanos)
        now += 20L
        assertEquals(504, error { ctx.ensureActive() }.status)
        val cancels = AtomicInteger()
        ctx.attach(object : SynthesisHandle { override fun cancel() { cancels.incrementAndGet() } })
        ctx.cancel()
        assertEquals(1, cancels.get())
        assertEquals("request_timeout", error { ctx.ensureActive() }.code)
    }

    @Test
    fun collectorConnectionWatcherRequestQueueAndLegadoExport() {
        val emptyCollector = ForwardPcmCollector().apply { onComplete() }
        assertEquals("no_audio", error { emptyCollector.await(ForwardRequestContext()) }.code)

        val limitedBuf = ByteArrayOutputStream()
        val limitedCollector = ForwardPcmCollector(maximumBytes = 8, pcm = limitedBuf).apply {
            onStart(24_000, 2, 1)
            onAudio(ByteArray(8), 0, 8)
            onAudio(ByteArray(2), 0, 2)
            onComplete()
        }
        assertEquals(413, error { limitedCollector.await(ForwardRequestContext()) }.status)
        assertEquals(8, limitedBuf.size())

        val doneCollector = ForwardPcmCollector().apply {
            onStart(24_000, 2, 1)
            onAudio(byteArrayOf(1, 0), 0, 2)
            onComplete()
            onAudio(byteArrayOf(2, 0), 0, 2)
            onError(SynthesisError.SYNTHESIS_FAILED, "late")
        }
        assertArrayEquals(byteArrayOf(1, 0), doneCollector.await(ForwardRequestContext()).pcm)

        // TCP FIN keeps response open, RST cancels synthesis
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { listener ->
            Socket("127.0.0.1", listener.localPort).use { client ->
                listener.accept().use { server ->
                    server.soTimeout = 50
                    val ctx = ForwardRequestContext()
                    val exec = Executors.newSingleThreadExecutor()
                    try {
                        val watching = exec.submit { watchForwardConnection(server.getInputStream(), ctx) { server.isClosed } }
                        client.shutdownOutput()
                        watching.get(2, TimeUnit.SECONDS)
                        ctx.ensureActive()
                    } finally {
                        ctx.finish(); exec.shutdownNow()
                    }
                }
            }
            Socket("127.0.0.1", listener.localPort).use { client ->
                listener.accept().use { server ->
                    server.soTimeout = 50
                    val ctx = ForwardRequestContext()
                    ctx.setStage("synthesize")
                    val cancellations = AtomicInteger()
                    ctx.attach(object : SynthesisHandle { override fun cancel() { cancellations.incrementAndGet() } })
                    val exec = Executors.newSingleThreadExecutor()
                    try {
                        val watching = exec.submit { watchForwardConnection(server.getInputStream(), ctx) { server.isClosed } }
                        client.setSoLinger(true, 0)
                        client.close()
                        watching.get(2, TimeUnit.SECONDS)
                        assertEquals(1, cancellations.get())
                        assertEquals(499, error { ctx.ensureActive() }.status)
                        val terminated = DiagnosticsLog.entries().last { it.message == "HTTP 请求 ${ctx.id} 终止" }
                        assertTrue(terminated.detail.orEmpty().contains("stage=synthesize"))
                    } finally {
                        ctx.finish(); exec.shutdownNow()
                    }
                }
            }
        }

        val queue = ForwardRequestQueue(1, 1)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            assertTrue(queue.execute { started.countDown(); release.await() })
            assertTrue(started.await(1, TimeUnit.SECONDS))
            assertTrue(queue.execute {})
            assertFalse(queue.execute {})
        } finally {
            release.countDown(); queue.shutdown()
        }

        val config = ForwardConfig(true, port = 8088, token = "private-token")
        val source = JSONArray(LegadoIntegration.configJson(config)).getJSONObject(0)
        assertTrue(source.getString("url").contains("speakText"))
        assertFalse(source.getString("url").contains(config.token))
        assertEquals(config.token, JSONObject(source.getString("header")).getString("X-Token"))

        fun nested(depth: Int) = "[".repeat(depth) + "0" + "]".repeat(depth)
        assertEquals(400, error { ForwardProtocol.parseTtsJson("""{"text":"hello","unused":${nested(32)}}""") }.status)
        assertThrows(IllegalArgumentException::class.java) {
            VoicePackCatalog.parse("""[{"id":"pack","url":"https://example.test/pack.zip","unused":${nested(32)}}]""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            BackupManager.parse("""{"schema":2,"roles":[],"replacements":[],"settings":{},"padding":'"',"unused":${nested(8)}}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            RulesImport.previewRoles("""{"schema":2,"kind":"roles","groups":[],"items":[],"padding":'"',"unused":${nested(8)}}""", emptyList(), emptyList())
        }
    }
}
