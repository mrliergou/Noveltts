package app.noveltts.forward

import android.content.Context
import app.noveltts.data.settings.SettingsStore
import app.noveltts.data.settings.SynthesisSettings
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.data.voicepack.VoicePackEvents
import app.noveltts.domain.DialogueSessionMemory
import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.RuleSet
import app.noveltts.domain.SynthesisPlanBuilder
import app.noveltts.domain.UnattributedPolicy
import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.ElapsedClock
import app.noveltts.runtime.EntryDependencies
import app.noveltts.service.SynthesisWakeGuard
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/** Validated as one unit before a service applies and commits it. */
data class ForwardConfig(
    val enabled: Boolean = false,
    val bindAddress: String = SettingsStore.FORWARD_BIND_LOOPBACK,
    val port: Int = SettingsStore.DEFAULT_FORWARD_PORT,
    val token: String = "",
) {
    val host: String get() = if (bindAddress == SettingsStore.FORWARD_BIND_ALL)
        SettingsStore.FORWARD_BIND_ALL else SettingsStore.FORWARD_BIND_LOOPBACK
    val blockedByMissingToken: Boolean get() = enabled && host == SettingsStore.FORWARD_BIND_ALL && token.isBlank()
    fun validationError(): String? = when {
        bindAddress !in setOf(SettingsStore.FORWARD_BIND_LOOPBACK, SettingsStore.FORWARD_BIND_ALL) -> "监听地址无效"
        port !in SettingsStore.FORWARD_PORT_RANGE -> "端口需在 1024–65535 之间"
        token.length > 512 || token.any { it == '\r' || it == '\n' } -> "访问令牌格式无效"
        blockedByMissingToken -> "监听所有网卡时需要访问令牌"
        else -> null
    }
}

/** HTTP 转发当前/最近合成活动快照，供前台服务动态更新通知。 */
internal data class ForwardActivitySnapshot(
    val speaker: String = "",
    val voiceName: String = "",
    val sentence: String = "",
    val lastActiveAtMs: Long = 0L,
)

/** The foreground service owns this listener; activity destruction does not stop it. */
class ForwardServer(
    context: Context,
    private val onActivityChanged: (() -> Unit)? = null,
    private val onSynthesisActivity: (() -> Unit)? = null,
    private val onServerStopped: (() -> Unit)? = null,
) {
    private val app = context.applicationContext
    private val settings = SettingsStore(app)
    private val timeoutSeconds = settings.forwardTimeoutSeconds()
    private val lock = Any()
    @Volatile private var socket: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null
    @Volatile private var queue: ForwardRequestQueue? = null
    private var requestDeadlines: ScheduledThreadPoolExecutor? = null
    private val clients = ConcurrentHashMap<Socket, ForwardRequestContext>()
    private var engineBackend: EngineForwardBackend? = null
    @Volatile private var lastSpeaker: String = ""
    @Volatile private var lastVoiceName: String = ""
    @Volatile private var lastSentence: String = ""
    @Volatile private var lastActiveAtMs: Long = 0L
    @Volatile var runningConfig: ForwardConfig? = null
        private set
    @Volatile var lastError: String? = null
        private set
    val isRunning: Boolean get() = socket?.let { it.isBound && !it.isClosed } == true && acceptThread?.isAlive == true
    val activeRequests: Int get() = queue?.activeCount ?: 0
    val queuedRequests: Int get() = queue?.pendingCount ?: 0
    internal fun activitySnapshot(): ForwardActivitySnapshot = ForwardActivitySnapshot(
        speaker = lastSpeaker,
        voiceName = lastVoiceName,
        sentence = lastSentence,
        lastActiveAtMs = lastActiveAtMs,
    )
    private fun reportSynthesisStarted() {
        lastActiveAtMs = System.currentTimeMillis()
        onSynthesisActivity?.invoke()
    }
    private fun reportSynthesisProgress(speaker: String, voiceName: String, sentence: String) {
        lastSpeaker = speaker
        lastVoiceName = voiceName
        lastSentence = sentence
        lastActiveAtMs = System.currentTimeMillis()
        onSynthesisActivity?.invoke()
        onActivityChanged?.invoke()
    }
    private fun reportSynthesisFinished() {
        lastActiveAtMs = System.currentTimeMillis()
        onSynthesisActivity?.invoke()
        onActivityChanged?.invoke()
    }

    fun start(config: ForwardConfig): Boolean = synchronized(lock) {
        lastError = config.validationError()
        if (lastError != null) return@synchronized false
        if (!config.enabled) { stopLocked("配置已关闭"); return@synchronized false }
        if (isRunning && runningConfig?.host == config.host && runningConfig?.port == config.port) {
            if (config != runningConfig) ForwardController.legadoImports.invalidate()
            runningConfig = config
            return@synchronized true
        }
        stopLocked("重新配置监听")
        var prepared: ServerSocket? = null
        try {
            prepared = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(config.host, config.port)) }
            val pool = ForwardRequestQueue()
            val deadlines = ScheduledThreadPoolExecutor(1) { runnable ->
                Thread(runnable, "noveltts-http-deadlines").apply { isDaemon = true }
            }.apply { removeOnCancelPolicy = true }
            requestDeadlines = deadlines
            val bound = prepared
            val backend = engineBackend ?: EngineForwardBackend(
                context = app,
                settings = settings,
                onRequestStarted = ::reportSynthesisStarted,
                onSegmentActive = ::reportSynthesisProgress,
                onRequestFinished = ::reportSynthesisFinished,
            ).also { engineBackend = it }
            val handler = TtsHttpHandler(backend, ForwardController.legadoImports) { runningConfig ?: config }
            socket = bound
            queue = pool
            runningConfig = config
            acceptThread = Thread({ acceptLoop(bound, pool, handler, deadlines, config) }, "noveltts-http-accept").apply { isDaemon = true; start() }
            DiagnosticsLog.key(Category.ENGINE, "HTTP 转发已启动：${config.host}:${config.port}")
            true
        } catch (error: Exception) {
            prepared?.close()
            lastError = if (error is java.net.BindException) "启动失败：端口 ${config.port} 已被占用"
            else "监听启动失败：${error.message ?: "请检查监听地址与端口"}"
            stopLocked("启动失败")
            DiagnosticsLog.error(Category.ENGINE, lastError.orEmpty())
            false
        }
    }
    fun stop() = synchronized(lock) { stopLocked("服务停止") }
    fun shutdown() {
        synchronized(lock) { stopLocked("服务销毁") }
        val backend = synchronized(lock) { engineBackend.also { engineBackend = null } }
        backend?.shutdown()
    }
    private fun stopLocked(reason: String) {
        val activeSocket = socket
        val stoppedConfig = runningConfig
        val wasListening = activeSocket != null && !activeSocket.isClosed
        ForwardController.legadoImports.invalidate()
        socket = null
        activeSocket?.close()
        acceptThread = null
        runningConfig = null
        clients.forEach { (client, context) ->
            context.cancel("HTTP 转发已停止", 503, "service_stopped")
            runCatching { client.close() }
        }
        clients.clear()
        queue?.shutdown()
        queue = null
        requestDeadlines?.shutdownNow()
        requestDeadlines = null
        if (wasListening && stoppedConfig != null) {
            DiagnosticsLog.key(Category.ENGINE, "HTTP 转发停止监听",
                "host=${stoppedConfig.host} · port=${stoppedConfig.port} · reason=$reason")
        }
    }
    private fun acceptLoop(bound: ServerSocket, pool: ForwardRequestQueue, handler: TtsHttpHandler,
        deadlines: ScheduledThreadPoolExecutor, config: ForwardConfig) {
        var failures = 0
        var selfStopReason: String? = null
        try {
            while (!bound.isClosed) {
                val client = try { bound.accept().also { failures = 0 } } catch (error: IOException) {
                    if (bound.isClosed) return
                    lastError = "HTTP 接收连接失败：${error.message ?: "网络连接中断"}"
                    DiagnosticsLog.warn(Category.ENGINE, lastError.orEmpty())
                    if (++failures >= 3) {
                        selfStopReason = "接收连接失败"
                        runCatching { bound.close() }
                        return
                    }
                    try { Thread.sleep(100L * failures) } catch (_: InterruptedException) {
                        selfStopReason = "监听线程中断"
                        Thread.currentThread().interrupt()
                        return
                    }
                    continue
                }
                val loopbackPort = client.port.takeIf { client.inetAddress.isLoopbackAddress }
                val context = ForwardRequestContext.accepted(config.port, loopbackPort, timeoutSeconds.value * 1000L)
                synchronized(lock) {
                    if (socket !== bound) {
                        context.cancel("HTTP 转发已停止", 503, "service_stopped")
                        client.close()
                        return
                    }
                    clients[client] = context
                }
                val remainingMs = context.remainingMs()
                if (remainingMs == 0L) {
                    context.cancel("请求等待或合成超时", 504, "request_timeout")
                    clients.remove(client)
                    client.close()
                    continue
                }
                // A socket close also interrupts a blocked read/write; SO_TIMEOUT only limits idle reads.
                val deadline = try { deadlines.schedule({
                    context.cancel("请求读取、等待或合成超时", 504, "request_timeout")
                    runCatching { client.close() }
                }, remainingMs, TimeUnit.MILLISECONDS) } catch (_: RejectedExecutionException) {
                    clients.remove(client)
                    context.finish()
                    client.close()
                    selfStopReason = "请求调度已停止"
                    return
                }
                if (!pool.execute { try { serve(client, handler, context) } finally { deadline.cancel(false) } }) {
                    val failure = context.fail(ForwardHttpException(503, "queue_full", "转发请求队列已满"))
                    if (failure.code == "queue_full" && !client.isClosed) {
                        try {
                            client.getOutputStream().write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nRetry-After: 1\r\nConnection: close\r\n\r\n".toByteArray())
                        } catch (error: IOException) {
                            DiagnosticsLog.key(Category.ENGINE, "HTTP 请求 ${context.id} 错误响应写回", "flushed=false")
                        }
                    }
                    clients.remove(client)
                    client.close()
                    deadline.cancel(false)
                }
            }
        } finally {
            if (socket === bound) {
                runCatching { bound.close() }
                DiagnosticsLog.key(Category.ENGINE, "HTTP 转发停止监听",
                    "host=${config.host} · port=${config.port} · reason=${selfStopReason ?: "监听循环结束"}")
                onServerStopped?.invoke()
            }
        }
    }
    private fun serve(client: Socket, handler: TtsHttpHandler, context: ForwardRequestContext) {
        val start = ElapsedClock.nanos()
        val wake = SynthesisWakeGuard.acquire(app)
        onActivityChanged?.invoke()
        try {
            DiagnosticsLog.key(Category.ENGINE, "HTTP 请求 ${context.id} 开始处理", "queue-ms=${context.elapsedMs()}")
            client.soTimeout = 15_000
            client.tcpNoDelay = true
            val input = BufferedInputStream(client.getInputStream())
            context.onSynthesisStart = {
                client.soTimeout = 250
                Thread({
                    watchForwardConnection(input, context) { client.isClosed }
                }, "noveltts-http-disconnect").apply { isDaemon = true; start() }
            }
            handler.handle(input, BufferedOutputStream(client.getOutputStream()), context,
                loopbackPeer = client.inetAddress.isLoopbackAddress, canRespond = { !client.isClosed })
        } catch (error: Exception) {
            if (error !is SocketTimeoutException) DiagnosticsLog.warn(Category.ENGINE,
                "HTTP 请求 ${context.id} 连接结束", error.javaClass.simpleName)
        } finally {
            context.finish()
            clients.remove(client)
            runCatching { client.close() }
            runCatching { wake.close() }
            DiagnosticsLog.key(Category.ENGINE, "HTTP 请求 ${context.id} 连接结束", "处理耗时 ${(ElapsedClock.nanos() - start) / 1_000_000} ms")
            onActivityChanged?.invoke()
        }
    }
}

/** A TCP FIN ends request input; the peer can still read the response after a half-close. */
internal fun watchForwardConnection(input: InputStream, context: ForwardRequestContext, closed: () -> Boolean) {
    while (!context.isFinished && !closed()) {
        try {
            if (input.read() < 0) return
        } catch (_: SocketTimeoutException) {
            if (runCatching { context.ensureActive() }.isFailure) return
        } catch (_: IOException) {
            context.cancel()
            return
        }
    }
}

/** 缓存可以先返回，继承状态按计划提交顺序生效。每个在途请求只保留其后最近一次成功的完整状态。 */
internal class ForwardDialogueOrder<S : Any> {
    class Ticket<S>(val scope: S?, val allowBypass: Boolean) {
        var onDelivered: (() -> Unit)? = null
        var following: (() -> Unit)? = null
    }
    private val pending = mutableListOf<Ticket<S>>()

    @Synchronized fun begin(scope: S?, context: ForwardRequestContext): Ticket<S> {
        val allow = scope != null && pending.isNotEmpty() && pending.all { it.scope == scope }
        val ticket = Ticket(scope, allow)
        pending.add(ticket)
        context.onAudioResponse = { delivered -> complete(ticket, if (delivered) ticket.onDelivered else null) }
        return ticket
    }

    @Synchronized private fun complete(ticket: Ticket<S>, commit: (() -> Unit)?) {
        val index = pending.indexOf(ticket)
        pending.removeAt(index)
        val latest = ticket.following ?: commit ?: return
        if (index == 0) latest() else pending[index - 1].following = latest
    }
}

private data class ForwardPlanScope(
    val settings: SynthesisSettings, val bookId: String?, val bookRevision: String?,
    val rolesDigest: String, val replacements: RuleSet<ReplacementRule>, val voiceRevision: Long,
)

/** Same rules, segmentation, retries and cache as system/app synthesis, without local playback. */
internal class EngineForwardBackend(
    context: Context,
    private val settings: SettingsStore,
    private val onRequestStarted: () -> Unit = {},
    private val onSegmentActive: (speaker: String, voiceName: String, sentence: String) -> Unit = { _, _, _ -> },
    private val onRequestFinished: () -> Unit = {},
) : ForwardSynthesisBackend {
    private val dependencies = EntryDependencies.create(context.applicationContext, settings)
    private val rules get() = dependencies.rules
    private val books get() = dependencies.books
    private val synth get() = dependencies.synthesizer
    private val dialogue = ForwardDialogueOrder<ForwardPlanScope>()

    override fun voices(): List<VoiceDescriptor> = dependencies.voices()

    override fun synthesize(
        voiceId: String?,
        text: String,
        rate: Float,
        pitch: Float,
        volume: Float,
        context: ForwardRequestContext,
    ): ForwardAudio {
        context.ensureActive()
        onRequestStarted()
        val prepareStarted = ElapsedClock.nanos()
        val (snapshot, config, rolesDigest) = rules.withConfigurationLock {
            context.ensureActive()
            val config = settings.synthesisSnapshot()
            val available = voices()
            val requested = voiceId?.takeIf { it.isNotBlank() }
            if (requested != null && available.none { it.systemName == requested && it.usable })
                throw ForwardHttpException(400, "unknown_voice", "请求音色不存在或不可用")
            val (loadedRoles, activeBook, snapshot) = try {
                val rolesSet = rules.loadRoles()
                val library = books.prepare(available.filter { it.usable }.mapTo(HashSet()) { it.systemName },
                    available.associate { it.systemName to it.gender }, rules.loadGenderHints())
                val book = library.activeBook
                val cues = library.cues?.active
                val digest = DialogueSessionMemory.rolesDigest(rolesSet, cues)
                val carryover = if (config.unattributedPolicy == UnattributedPolicy.INHERIT) {
                    DialogueSessionMemory.peek(
                        scope = "http",
                        bookId = book?.id.orEmpty(),
                        bookRevision = book?.revision.orEmpty(),
                        rolesDigest = digest,
                    )
                } else null
                Triple(digest, book, SynthesisPlanBuilder.Snapshot(text,
                    config.builtInRoles.withVoices(requested ?: config.narratorVoice, config.dialogueVoice), rolesSet, rules.loadReplacements(), config.punctuationFilter,
                    available, config.maxSegmentChars, config.unattributedPolicy, book, carryover, cues))
            }
            catch (error: app.noveltts.domain.PipelineLimitException) { throw error }
            catch (_: Exception) { throw ForwardHttpException(503, "rules_unavailable", "规则无法读取，请在应用内恢复配置") }
            Triple(snapshot, config, loadedRoles)
        }
        context.ensureActive()
        val plan = snapshot.build()
        context.ensureActive()
        if (plan.segments.isEmpty()) throw ForwardHttpException(400, "no_audio", "没有可朗读片段或可用音色")
        val collector = ForwardPcmCollector(context = context)
        DiagnosticsLog.key(Category.SPEECH, "HTTP 请求 ${context.id} 开始合成",
            "${plan.segments.size} 段 · ${DiagnosticsLog.textHint(text)} · prepare=${(ElapsedClock.nanos() - prepareStarted) / 1_000_000}ms · rate=$rate pitch=$pitch volume=$volume")
        fun segmentSpeaker(planned: app.noveltts.engine.PlannedSegment): String =
            planned.segment.roleName?.takeIf { it.isNotBlank() }
                ?: if (planned.segment.isDialogue) "默认对话" else "旁白"
        val scope = if (snapshot.book?.discoverCharacters == true || !config.cacheEnabled) null else
            ForwardPlanScope(config, snapshot.book?.id, snapshot.book?.revision, rolesDigest,
                snapshot.replacements, VoicePackEvents.revision)
        fun submit(allowBypass: Boolean) =
            synth.synthesize(
                plan.segments,
                rate,
                pitch,
                volume,
                collector,
                options = config.options,
                requestId = context.id,
                requestDeadlineNanos = context.deadlineNanos,
                onProgress = { index, _, _ ->
                    plan.segments.getOrNull(index)?.let {
                        onSegmentActive(segmentSpeaker(it), it.voice.displayName, it.segment.text)
                    }
                },
                onPlayback = object : app.noveltts.engine.SegmentPlaybackListener {
                    override fun onVoiceSelected(index: Int, voice: VoiceDescriptor, fallbackReason: String?) {
                        plan.segments.getOrNull(index)?.let {
                            onSegmentActive(segmentSpeaker(it), voice.displayName, it.segment.text)
                        }
                    }
                    override fun onPlaybackStart(index: Int) = Unit
                    override fun onPlaybackComplete(index: Int) = Unit
                },
                maxBatchChars = config.maxSegmentChars,
                incrementalDelivery = false,
                allowHttpCacheBypass = allowBypass,
            )
        val ticket: ForwardDialogueOrder.Ticket<ForwardPlanScope>
        val handle = synchronized(synth) {
            dependencies.configureSynthesizer(config)
            context.ensureActive()
            ticket = dialogue.begin(scope, context)
            submit(ticket.allowBypass)
        }
        context.attach(handle)
        val audio = collector.await(context)
        context.detach()
        context.ensureActive()
        onRequestFinished()
        val updatedBook = if (snapshot.book?.discoverCharacters == true) {
            val usable = voices().filter { it.usable }.associate { it.systemName to it.gender }
            val hints = runCatching { rules.loadGenderHints() }.getOrDefault(app.noveltts.domain.GenderHintSet())
            val globalNames = runCatching { app.noveltts.domain.RoleAliases.activeGlobalNames(rules.loadRoles()) }.getOrDefault(emptySet())
            books.recordCompletedCandidates(snapshot.book, snapshot.text, usable.keys, usable, hints, globalNames, snapshot.cues)?.activeBook
        } else null
        val effectiveBook = updatedBook?.takeIf { it.id == snapshot.book?.id } ?: snapshot.book
        val bookId = effectiveBook?.id.orEmpty()
        val revision = effectiveBook?.revision.orEmpty()
        val carryover = if (config.unattributedPolicy == UnattributedPolicy.INHERIT) plan.pipeline.nextCarryover else null
        context.ensureActive()
        ticket.onDelivered = { DialogueSessionMemory.commit("http", bookId, revision, rolesDigest, carryover) }
        return audio
    }
    fun shutdown() { dependencies.close() }
}
