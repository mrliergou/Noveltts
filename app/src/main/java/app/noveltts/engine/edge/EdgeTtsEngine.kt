package app.noveltts.engine.edge

import android.media.AudioFormat
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import app.noveltts.data.settings.SettingsStore
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.ElapsedClock
import app.noveltts.engine.EngineAdapter
import app.noveltts.engine.api.AudioBudget
import app.noveltts.engine.api.ResourceLimitException
import app.noveltts.engine.api.Ssml
import app.noveltts.engine.api.SynthesisError
import app.noveltts.engine.api.SynthesisHandle
import app.noveltts.engine.api.SynthesisListener
import app.noveltts.engine.api.SynthesisRequest
import app.noveltts.engine.api.remainingTimeoutMillis
import app.noveltts.engine.api.synthesisTimeoutMillis
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

internal class EdgeFirstFrame(reused: Boolean, private val sentNanos: Long, shortFreshLimit: Boolean = false) {
    val limitMs = if (reused) 3_500L else if (shortFreshLimit) 6_000L else 10_000L
    fun remainingMs(now: Long) = (limitMs - TimeUnit.NANOSECONDS.toMillis(now - sentNanos)).coerceAtLeast(0)
}

internal class EdgeStreamStall(private var lastFrameNanos: Long, val limitMs: Long = LIMIT_MS) {
    fun onFrame(receivedNanos: Long) {
        if (receivedNanos > lastFrameNanos) lastFrameNanos = receivedNanos
    }

    fun remainingMs(now: Long) = (limitMs - TimeUnit.NANOSECONDS.toMillis(now - lastFrameNanos)).coerceAtLeast(0)

    companion object {
        const val LIMIT_MS = 8_000L
    }
}

internal object EdgeConnectionPolicy {
    const val MAX_IDLE_SOCKETS = 2
    const val HANDSHAKE_TIMEOUT_MS = 10_000L
    private const val IDLE_TTL_MS = 15_000L
    private const val MAX_LIFETIME_MS = 240_000L

    fun handshakeWaitMs(remainingBudgetMs: Long): Long =
        minOf(remainingBudgetMs.coerceAtLeast(0L), HANDSHAKE_TIMEOUT_MS)

    fun expired(ageMs: Long, idleMs: Long): String? = when {
        ageMs > MAX_LIFETIME_MS -> "max-age"
        idleMs > IDLE_TTL_MS -> "idle-expired"
        else -> null
    }

    fun retireOnReturn(ageMs: Long) = ageMs > MAX_LIFETIME_MS - 5_000L

    // HTTP 升级响应提供墙钟时间。时钟跳变时只保留单调时钟测得的总时长。
    fun handshake(openMs: Long, startMs: Long, sentMs: Long, receivedMs: Long): String {
        val stages = if (sentMs >= startMs && receivedMs >= sentMs && receivedMs - startMs <= openMs + 1) {
            " preSend=${sentMs - startMs}ms upgrade=${receivedMs - sentMs}ms"
        } else ""
        return "open=${openMs}ms$stages"
    }
}

/** Microsoft Edge Read Aloud 非官方在线引擎（支持 WebSocket 连接复用与 MP3 流式增量解码）。 */
class EdgeTtsEngine(
    private val settings: SettingsStore,
) : EngineAdapter {
    override val engineCode: String = CODE
    private val executor: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "noveltts-edge").apply { isDaemon = true }
    }
    private val client = OkHttpClient.Builder()
        .connectTimeout(EdgeConnectionPolicy.HANDSHAKE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    private val closed = AtomicBoolean(false)
    private val poolLock = Any()
    private val idleSockets = ArrayDeque<PooledSocket>()

    override fun isAvailable(): Boolean = true

    override fun synthesize(
        descriptor: VoiceDescriptor,
        request: SynthesisRequest,
        listener: SynthesisListener,
    ): SynthesisHandle {
        val cancelled = AtomicBoolean(false)
        val activeSocket = AtomicReference<PooledSocket?>(null)
        val activeEvents = AtomicReference<LinkedBlockingQueue<StreamEvent>?>(null)
        val pendingHandshake = AtomicReference<WebSocket?>(null)
        val pendingOpenLatch = AtomicReference<CountDownLatch?>(null)
        val handle = object : SynthesisHandle {
            override fun cancel() {
                cancelled.set(true)
                pendingHandshake.getAndSet(null)?.cancel()
                pendingOpenLatch.getAndSet(null)?.countDown()
                activeSocket.getAndSet(null)?.closeNow()
                activeEvents.get()?.offer(StreamEvent.Cancelled)
            }
        }
        if (request.text.isBlank()) {
            listener.onError(SynthesisError.BAD_REQUEST, "待合成文本为空")
            return handle
        }
        val timedRequest = if (request.deadlineNanos != null) request else request.copy(
            deadlineNanos = ElapsedClock.nanos() + synthesisTimeoutMillis(
                request.text.length,
                (request.options?.timeoutSec ?: settings.requestTimeoutSec) * 1000L,
            ) * 1_000_000L,
        )
        executor.execute {
            try {
                streamSynthesis(descriptor, timedRequest, listener, cancelled, activeSocket, activeEvents, pendingHandshake, pendingOpenLatch)
            } catch (error: OutOfMemoryError) {
                activeSocket.getAndSet(null)?.closeNow()
                if (!cancelled.get()) listener.onError(SynthesisError.RESOURCE_LIMIT, "在线音频内存不足")
            } catch (error: ResourceLimitException) {
                activeSocket.getAndSet(null)?.closeNow()
                if (!cancelled.get()) listener.onError(SynthesisError.RESOURCE_LIMIT, error.message)
            } catch (error: EdgeHttpException) {
                if (!cancelled.get()) {
                    DiagnosticsLog.warn(Category.ENGINE, "Edge 合成失败（HTTP ${error.code}）", error.userMessage().take(200))
                    listener.onError(error.code, error.userMessage())
                }
            } catch (error: NoAudioException) {
                if (!cancelled.get()) listener.onError(SynthesisError.NO_AUDIO, error.message)
            } catch (error: Exception) {
                if (!cancelled.get()) {
                    DiagnosticsLog.error(Category.ENGINE, "Edge 合成异常", error.message?.take(200))
                    Log.w(TAG, "edge synthesis failed", error)
                    listener.onError(SynthesisError.NETWORK_FAILED, error.message ?: "在线语音合成失败")
                }
            }
        }
        return handle
    }

    override fun shutdown() {
        if (!closed.compareAndSet(false, true)) return
        val toClose = synchronized(poolLock) {
            val copy = idleSockets.toList()
            idleSockets.clear()
            copy
        }
        toClose.forEach { it.closeGracefully("shutdown") }
        executor.shutdownNow()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private fun streamSynthesis(
        descriptor: VoiceDescriptor,
        request: SynthesisRequest,
        listener: SynthesisListener,
        cancelled: AtomicBoolean,
        activeSocket: AtomicReference<PooledSocket?>,
        activeEvents: AtomicReference<LinkedBlockingQueue<StreamEvent>?>,
        pendingHandshake: AtomicReference<WebSocket?>,
        pendingOpenLatch: AtomicReference<CountDownLatch?>,
    ) {
        val endpointKey = normalizeEndpoint(request.options?.edgeEndpoint)
        val ssml = buildSsml(descriptor, request)
        var tryReused = !request.preferFreshConnection

        while (true) {
            if (cancelled.get() || closed.get()) return
            if (request.remainingTimeoutMillis() == 0L) throw IOException("在线语音服务响应超时")

            val pooled = if (tryReused) acquireIdleSocket(endpointKey) else null
            val reused = pooled != null
            tryReused = false
            if (!reused) request.timing.enter("edge-opening")
            val socket = pooled ?: openSocketWithClockRetry(endpointKey, request, cancelled, pendingHandshake, pendingOpenLatch)
            if (reused) {
                val now = ElapsedClock.nanos()
                DiagnosticsLog.key(Category.ENGINE, "请求 ${request.requestId} · ${request.segmentId} · edge-connection",
                    "conn=${socket.serial} mode=reused age=${socket.ageMs(now)}ms idle=${socket.idleMs(now)}ms attempt=${request.attemptNumber}")
                request.timing.mark("connected-reused")
                request.timing.mark("connected")
            }

            activeSocket.set(socket)
            if (cancelled.get() || closed.get()) {
                activeSocket.compareAndSet(socket, null)
                socket.closeNow()
                return
            }

            val turnId = UUID.randomUUID().toString().replace("-", "")
            val events = LinkedBlockingQueue<StreamEvent>()
            activeEvents.set(events)
            val turn = ActiveTurn(turnId, request, events)
            if (!socket.attachTurn(turn)) {
                activeSocket.compareAndSet(socket, null)
                activeEvents.compareAndSet(events, null)
                socket.closeNow()
                if (reused) continue
                throw IOException("在线语音连接已关闭")
            }

            var started = false
            var decodeMarked = false
            var healthyForReuse = false
            var returnedToPool = false
            var sentAt: Long? = null
            var firstFrameAt: Long? = null
            var firstPcmAt: Long? = null
            val decoder = Mp3PcmDecoder.Stream(
                gain = request.volume,
                deadlineNanos = request.deadlineNanos,
                cancelled = { cancelled.get() || closed.get() },
            ) { pcm ->
                if (pcm.isEmpty() || cancelled.get() || closed.get()) return@Stream
                if (!started) {
                    started = true
                    firstPcmAt = ElapsedClock.nanos()
                    listener.onStart(24_000, AudioFormat.ENCODING_PCM_16BIT, 1)
                }
                var offset = 0
                while (offset < pcm.size) {
                    if (cancelled.get() || closed.get()) return@Stream
                    val length = minOf(CHUNK_BYTES, pcm.size - offset)
                    listener.onAudio(pcm, offset, length)
                    offset += length
                }
            }

            try {
                if (request.remainingTimeoutMillis() == 0L) throw IOException("在线语音服务响应超时")
                if (!socket.send(ssmlMessage(ssml, turnId))) {
                    throw IOException("在线语音连接写入失败")
                }
                val sent = ElapsedClock.nanos()
                sentAt = sent
                val firstFrame = EdgeFirstFrame(reused, sent, request.shortEdgeFirstFrame)
                var streamStall: EdgeStreamStall? = null
                request.timing.enter(if (reused) "edge-wait-reused" else "edge-wait-new")
                while (true) {
                    if (cancelled.get() || closed.get()) return
                    val remaining = request.remainingTimeoutMillis() ?: error("缺少请求截止时间")
                    if (remaining <= 0L) throw IOException("在线语音服务响应超时")
                    val wait = if (!decodeMarked) {
                        minOf(remaining, firstFrame.remainingMs(ElapsedClock.nanos()))
                    } else {
                        minOf(remaining, requireNotNull(streamStall).remainingMs(ElapsedClock.nanos()))
                    }
                    val event = events.poll(minOf(wait, 250L), TimeUnit.MILLISECONDS)
                    if (cancelled.get() || closed.get()) return
                    if (request.remainingTimeoutMillis() == 0L) throw IOException("在线语音服务响应超时")
                    // Use arrival time so a queued, on-time frame survives a delayed decoder wake-up.
                    if (!decodeMarked && (event == null || event is StreamEvent.Audio) &&
                        firstFrame.remainingMs(event?.receivedNanos ?: ElapsedClock.nanos()) == 0L
                    ) {
                        request.timing.failure("edge-first-frame-timeout · limit=${firstFrame.limitMs}ms")
                        throw IOException(if (reused) "Edge 复用连接首包响应超时" else "Edge 新连接首包响应超时")
                    }
                    val stall = streamStall
                    if (decodeMarked && stall != null && (event == null || event is StreamEvent.Audio) &&
                        stall.remainingMs(event?.receivedNanos ?: ElapsedClock.nanos()) == 0L
                    ) {
                        request.timing.failure("edge-stream-stall · limit=${stall.limitMs}ms")
                        throw IOException("Edge 音频流中途停顿超时")
                    }
                    when (event) {
                        null -> continue
                        StreamEvent.Cancelled -> return
                        is StreamEvent.Audio -> {
                            if (!decodeMarked) {
                                decodeMarked = true
                                firstFrameAt = event.receivedNanos
                                streamStall = EdgeStreamStall(event.receivedNanos)
                                request.timing.enter("decode-start")
                            } else {
                                streamStall?.onFrame(event.receivedNanos)
                            }
                            decoder.feed(event.payload)
                        }
                        StreamEvent.TurnEnd -> {
                            request.timing.mark("compressed-received")
                            decoder.finish()
                            request.timing.mark("decode-finished")
                            if (cancelled.get() || closed.get()) return
                            if (!started || decoder.emittedBytes <= 0L) {
                                throw NoAudioException("在线服务正常结束但没有音频")
                            }
                            healthyForReuse = true
                            break
                        }
                        is StreamEvent.Failure -> throw event.error
                    }
                }
                if (healthyForReuse && !cancelled.get() && !closed.get()) {
                    // Detach from activeSocket BEFORE returning to pool so late cancel() cannot kill another request's socket.
                    activeSocket.compareAndSet(socket, null)
                    returnIdleSocket(socket)
                    returnedToPool = true
                    listener.onComplete()
                    return
                }
            } catch (error: Exception) {
                socket.detachTurn(turn)
                activeSocket.compareAndSet(socket, null)
                socket.closeNow()
                if (reused && !started && !cancelled.get() && !closed.get() &&
                    error !is NoAudioException && error !is ResourceLimitException
                ) {
                    // Reused connection closed or rejected before emitting any PCM: fall back transparently to a fresh socket.
                    continue
                }
                throw error
            } finally {
                decoder.close()
                socket.detachTurn(turn)
                activeEvents.compareAndSet(events, null)
                if (!returnedToPool) {
                    activeSocket.compareAndSet(socket, null)
                    socket.closeNow()
                }
                sentAt?.let { sent ->
                    fun sinceSend(time: Long?) = time?.let { (it - sent) / 1_000_000 } ?: -1L
                    DiagnosticsLog.debug(Category.ENGINE, "请求 ${request.requestId} · ${request.segmentId} · edge-turn",
                        "attempt=${request.attemptNumber} conn=${socket.serial} reused=$reused " +
                            "sent-budget-ms=${request.remainingTimeoutMillis(sent)} frame-ms=${sinceSend(firstFrameAt)} " +
                            "pcm-ms=${sinceSend(firstPcmAt)} remaining-ms=${request.remainingTimeoutMillis()}")
                }
            }
        }
    }

    private fun openSocketWithClockRetry(
        endpointKey: String,
        request: SynthesisRequest,
        cancelled: AtomicBoolean,
        pendingHandshake: AtomicReference<WebSocket?>,
        pendingOpenLatch: AtomicReference<CountDownLatch?>,
    ): PooledSocket {
        var lastError: EdgeHttpException? = null
        repeat(2) { attempt ->
            if (cancelled.get() || closed.get()) throw IOException("已取消")
            if (request.remainingTimeoutMillis() == 0L) throw IOException("在线语音服务响应超时")
            try {
                return openSocket(endpointKey, request, cancelled, pendingHandshake, pendingOpenLatch)
            } catch (error: EdgeHttpException) {
                lastError = error
                if (error.code != 403 || attempt == 1) throw error
                if (!EdgeGec.adjustClockFromServerDate(error.serverDate)) throw error
                DiagnosticsLog.warn(Category.ENGINE, "Edge 握手 403，已按服务端时间校准时钟后重试")
                Log.i(TAG, "edge handshake 403, retrying after clock adjustment")
            }
        }
        throw lastError ?: IOException("在线语音合成失败")
    }

    private fun openSocket(
        endpointKey: String,
        request: SynthesisRequest,
        cancelled: AtomicBoolean,
        pendingHandshake: AtomicReference<WebSocket?>,
        pendingOpenLatch: AtomicReference<CountDownLatch?>,
    ): PooledSocket {
        val opened = CountDownLatch(1)
        val openFailure = AtomicReference<Throwable?>(null)
        val connectionId = UUID.randomUUID().toString().replace("-", "")
        val holder = AtomicReference<PooledSocket?>(null)
        val serial = connectionSerial.incrementAndGet()
        val startMs = System.currentTimeMillis()
        val startNanos = ElapsedClock.nanos()
        val logTitle = "请求 ${request.requestId} · ${request.segmentId} · edge-connection"

        val wsListener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                request.timing.mark("connected")
                if (cancelled.get() || closed.get()) {
                    webSocket.cancel()
                    opened.countDown()
                    return
                }
                val now = ElapsedClock.nanos()
                val socket = PooledSocket(endpointKey, webSocket, now, serial)
                val stages = EdgeConnectionPolicy.handshake((now - startNanos) / 1_000_000, startMs,
                    response.sentRequestAtMillis, response.receivedResponseAtMillis)
                DiagnosticsLog.key(Category.ENGINE, logTitle, "conn=$serial mode=new result=open $stages attempt=${request.attemptNumber}")
                holder.set(socket)
                if (!webSocket.send(speechConfigMessage())) {
                    openFailure.compareAndSet(null, IOException("Edge 初始化配置发送失败"))
                    socket.closeNow()
                }
                opened.countDown()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val turn = holder.get()?.currentTurn() ?: return
                if (!turn.matchesText(text)) return
                when {
                    text.contains("Path:turn.end") -> turn.events.offer(StreamEvent.TurnEnd)
                    text.contains("Path:turn.start") || text.contains("Path:response") || text.contains("Path:audio.metadata") -> Unit
                    text.contains("\"error\"") -> turn.events.offer(StreamEvent.Failure(IOException(text.take(500))))
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
                val turn = holder.get()?.currentTurn() ?: return
                if (bytes.size.toLong() > AudioBudget.COMPRESSED + 65_537L) {
                    turn.events.offer(StreamEvent.Failure(ResourceLimitException("在线音频帧超过资源上限")))
                    holder.get()?.closeNow()
                    return
                }
                val parsed = EdgeFrames.parse(bytes.toByteArray()) ?: return
                if (!parsed.header.contains("Path:audio")) return
                if (parsed.header.contains("Content-Type") && !parsed.header.contains("audio/mpeg")) return
                if (!turn.matchesHeader(parsed.header)) return
                if (parsed.payload.isEmpty()) return
                val receivedNanos = ElapsedClock.nanos()
                turn.request.timing.mark("first-compressed-frame")
                try {
                    val currentBytes = turn.compressedBytes.get()
                    AudioBudget.check(currentBytes, parsed.payload.size.toLong(), AudioBudget.COMPRESSED, "压缩音频")
                    turn.compressedBytes.addAndGet(parsed.payload.size.toLong())
                } catch (error: ResourceLimitException) {
                    turn.events.offer(StreamEvent.Failure(error))
                    holder.get()?.closeNow()
                    return
                }
                turn.events.offer(StreamEvent.Audio(parsed.payload, receivedNanos))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val error: Throwable = if (response != null && !response.isSuccessful) {
                    EdgeHttpException(response.code, response.header("Date"), t.message)
                } else {
                    t
                }
                val socket = holder.get()
                if (socket == null) {
                    openFailure.compareAndSet(null, error)
                    opened.countDown()
                } else {
                    socket.markClosed("failure")
                    removeIdleSocket(socket)
                    socket.currentTurn()?.events?.offer(StreamEvent.Failure(error))
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                val socket = holder.get()
                socket?.markClosed()
                if (socket != null) removeIdleSocket(socket)
                // Always pass RFC 6455 normal closure 1000; forwarding server code 1005 throws IllegalArgumentException.
                webSocket.close(1000, null)
                socket?.currentTurn()?.events?.offer(StreamEvent.Failure(IOException("在线服务在合成完成前关闭连接")))
                if (socket == null) {
                    openFailure.compareAndSet(null, IOException("在线服务在握手期间关闭连接"))
                    opened.countDown()
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                val socket = holder.get()
                socket?.markClosed()
                if (socket != null) removeIdleSocket(socket)
                socket?.currentTurn()?.events?.offer(StreamEvent.Failure(IOException("在线服务提前关闭连接：$reason")))
                if (socket == null) {
                    openFailure.compareAndSet(null, IOException("在线服务提前关闭连接：$reason"))
                    opened.countDown()
                }
            }
        }

        val ws = client.newWebSocket(
            Request.Builder()
                .url(buildUrl(connectionId, endpointKey))
                .header("Pragma", "no-cache")
                .header("Cache-Control", "no-cache")
                .header("Origin", ORIGIN)
                .header("User-Agent", EdgeGec.USER_AGENT)
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Cookie", "MUID=${EdgeGec.muid()}")
                .build(),
            wsListener,
        )
        pendingHandshake.set(ws)
        pendingOpenLatch.set(opened)
        try {
            if (cancelled.get() || closed.get()) {
                ws.cancel()
                throw IOException("已取消")
            }
            val remainingMillis = request.remainingTimeoutMillis() ?: error("缺少请求截止时间")
            val waitMillis = EdgeConnectionPolicy.handshakeWaitMs(remainingMillis)
            if (!opened.await(waitMillis, TimeUnit.MILLISECONDS)) {
                holder.get()?.closeNow() ?: ws.cancel()
                if (waitMillis < remainingMillis) {
                    request.timing.failure("edge-handshake-timeout · limit=${EdgeConnectionPolicy.HANDSHAKE_TIMEOUT_MS}ms")
                    throw IOException("Edge 建立连接超时")
                }
                throw IOException("在线语音服务响应超时")
            }
            if (cancelled.get() || closed.get()) {
                holder.get()?.closeNow() ?: ws.cancel()
                throw IOException("已取消")
            }
            openFailure.get()?.let {
                holder.get()?.closeNow()
                throw it
            }
            return holder.get() ?: throw IOException("在线语音连接未建立")
        } catch (error: Exception) {
            val result = if (cancelled.get() || closed.get()) "cancelled" else error.javaClass.simpleName
            DiagnosticsLog.key(Category.ENGINE, logTitle,
                "conn=$serial mode=new result=$result open=${(ElapsedClock.nanos() - startNanos) / 1_000_000}ms attempt=${request.attemptNumber}")
            throw error
        } finally {
            pendingHandshake.compareAndSet(ws, null)
            pendingOpenLatch.compareAndSet(opened, null)
        }
    }

    private fun acquireIdleSocket(endpointKey: String): PooledSocket? {
        val now = ElapsedClock.nanos()
        val stale = mutableListOf<Pair<PooledSocket, String>>()
        val selected = synchronized(poolLock) {
            var picked: PooledSocket? = null
            val iterator = idleSockets.descendingIterator()
            while (iterator.hasNext()) {
                val candidate = iterator.next()
                val reason = if (candidate.isClosed()) "closed" else
                    EdgeConnectionPolicy.expired(candidate.ageMs(now), candidate.idleMs(now))
                if (reason != null) {
                    iterator.remove()
                    stale += candidate to reason
                } else if (picked == null && candidate.endpointKey == endpointKey) {
                    iterator.remove()
                    picked = candidate
                }
            }
            picked
        }
        stale.forEach { (socket, reason) -> socket.closeGracefully(reason) }
        return selected
    }

    private fun returnIdleSocket(socket: PooledSocket) {
        if (closed.get() || socket.isClosed()) {
            socket.closeNow()
            return
        }
        val now = ElapsedClock.nanos()
        if (EdgeConnectionPolicy.retireOnReturn(socket.ageMs(now))) {
            socket.closeGracefully("return-age")
            return
        }
        socket.touchIdle(now)
        val evicted = mutableListOf<PooledSocket>()
        synchronized(poolLock) {
            if (closed.get() || socket.isClosed()) {
                evicted += socket
            } else {
                idleSockets.addLast(socket)
                while (idleSockets.size > MAX_IDLE_SOCKETS) {
                    idleSockets.removeFirst()?.let { evicted += it }
                }
            }
        }
        evicted.forEach { it.closeGracefully("pool-evict") }
    }

    private fun removeIdleSocket(socket: PooledSocket) {
        synchronized(poolLock) {
            idleSockets.remove(socket)
        }
    }

    private fun normalizeEndpoint(endpoint: String? = null): String {
        val configured = (endpoint ?: settings.edgeEndpoint).trim().ifBlank { SettingsStore.DEFAULT_EDGE_ENDPOINT }
        require(java.net.URI(configured).let { it.scheme == "wss" && !it.host.isNullOrBlank() && it.userInfo == null }) {
            "Edge 端点必须使用有效的 WSS 地址"
        }
        return configured
    }

    private fun buildUrl(connectionId: String, configured: String): String {
        val separator = if ('?' in configured) '&' else '?'
        val auth = if (
            configured.contains("Ocp-Apim-Subscription-Key", ignoreCase = true) ||
            configured.contains("TrustedClientToken", ignoreCase = true)
        ) {
            configured
        } else {
            "$configured${separator}TrustedClientToken=${EdgeGec.TRUSTED_CLIENT_TOKEN}"
        }
        val joiner = if ('?' in auth) '&' else '?'
        return "$auth${joiner}Sec-MS-GEC=${EdgeGec.token()}" +
            "&Sec-MS-GEC-Version=${EdgeGec.SEC_MS_GEC_VERSION}" +
            "&ConnectionId=$connectionId"
    }

    private fun speechConfigMessage(): String =
        "X-Timestamp:${edgeDate()}\r\n" +
            "Content-Type:application/json; charset=utf-8\r\n" +
            "Path:speech.config\r\n\r\n" +
            "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":{" +
            "\"sentenceBoundaryEnabled\":\"false\",\"wordBoundaryEnabled\":\"false\"}," +
            "\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}"

    private fun ssmlMessage(ssml: String, requestId: String): String =
        "X-RequestId:$requestId\r\n" +
            "Content-Type:application/ssml+xml\r\n" +
            "X-Timestamp:${edgeDate()}Z\r\n" +
            "Path:ssml\r\n\r\n$ssml"

    private fun buildSsml(descriptor: VoiceDescriptor, request: SynthesisRequest): String {
        val rate = Ssml.ratePercent(request.rate)
        val pitch = Ssml.signed(((request.pitch - 1f) * 50f).roundToInt()) + "Hz"
        return "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' " +
            "xml:lang='${Ssml.escapeXml(descriptor.localeTag)}'>" +
            "<voice name='${Ssml.escapeXml(descriptor.providerVoiceId)}'>" +
            "<prosody pitch='$pitch' rate='$rate' volume='+0%'>" +
            Ssml.escapeXml(request.text) +
            "</prosody></voice></speak>"
    }

    private fun edgeDate(): String = DATE_FORMAT.format(Instant.now())

    private sealed interface StreamEvent {
        class Audio(val payload: ByteArray, val receivedNanos: Long) : StreamEvent
        data object TurnEnd : StreamEvent
        data object Cancelled : StreamEvent
        class Failure(val error: Throwable) : StreamEvent
    }

    private class ActiveTurn(
        val requestId: String,
        val request: SynthesisRequest,
        val events: LinkedBlockingQueue<StreamEvent>,
    ) {
        val compressedBytes = AtomicLong(0L)

        fun matchesText(text: String): Boolean =
            !text.contains("X-RequestId:") || text.contains("X-RequestId:$requestId")

        fun matchesHeader(header: String): Boolean =
            !header.contains("X-RequestId:") || header.contains("X-RequestId:$requestId")
    }

    private class PooledSocket(
        val endpointKey: String,
        private val webSocket: WebSocket,
        private val createdAtNanos: Long,
        val serial: Long,
    ) {
        @Volatile private var lastUsedAtNanos: Long = createdAtNanos
        private val closed = AtomicBoolean(false)
        private val turn = AtomicReference<ActiveTurn?>(null)

        fun isClosed(): Boolean = closed.get()
        fun markClosed(reason: String = "peer-close"): Boolean {
            if (!closed.compareAndSet(false, true)) return false
            DiagnosticsLog.key(Category.ENGINE, "edge-close",
                "conn=$serial reason=$reason age=${ageMs(ElapsedClock.nanos())}ms")
            return true
        }
        fun ageMs(now: Long): Long = (now - createdAtNanos) / 1_000_000L
        fun idleMs(now: Long): Long = (now - lastUsedAtNanos) / 1_000_000L
        fun touchIdle(now: Long) {
            turn.set(null)
            lastUsedAtNanos = now
        }
        fun currentTurn(): ActiveTurn? = turn.get()
        fun attachTurn(active: ActiveTurn): Boolean = !closed.get() && turn.compareAndSet(null, active)
        fun detachTurn(active: ActiveTurn) { turn.compareAndSet(active, null) }
        fun send(text: String): Boolean = !closed.get() && webSocket.send(text)

        fun closeGracefully(reason: String) {
            if (markClosed(reason)) {
                turn.set(null)
                runCatching { webSocket.close(1000, reason) }
            }
        }

        fun closeNow() {
            if (markClosed("abort")) {
                turn.set(null)
                runCatching { webSocket.cancel() }
            }
        }
    }

    private class NoAudioException(message: String) : IOException(message)

    private class EdgeHttpException(
        val code: Int,
        val serverDate: String?,
        private val detailMessage: String?,
    ) : IOException(detailMessage) {
        fun userMessage(): String = when (code) {
            401, 403 -> "在线语音服务拒绝了请求（HTTP $code），请检查网络、系统时间或端点"
            429 -> "在线语音请求过于频繁（HTTP 429），请稍后重试"
            else -> "在线语音服务返回 HTTP $code${detailMessage?.let { "：$it" }.orEmpty()}"
        }
    }

    companion object {
        const val CODE = "edgetts"
        private const val TAG = "EdgeTtsEngine"

        /** Edge 朗读接口只接受来自该浏览器扩展的 Origin，缺了会 403。 */
        private const val ORIGIN = "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold"
        private const val CHUNK_BYTES = 8 * 1024
        private const val MAX_IDLE_SOCKETS = EdgeConnectionPolicy.MAX_IDLE_SOCKETS
        private val connectionSerial = AtomicLong()
        private val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern(
            "EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'",
            Locale.US,
        ).withZone(ZoneOffset.UTC)
    }
}
