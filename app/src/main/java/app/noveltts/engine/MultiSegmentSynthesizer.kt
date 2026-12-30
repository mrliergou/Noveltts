package app.noveltts.engine

import android.media.AudioFormat
import app.noveltts.data.cache.ActiveAudioFiles
import app.noveltts.data.cache.AudioCache
import app.noveltts.data.cache.CacheReadLease
import app.noveltts.data.cache.cacheKey
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.domain.PipelineSegment
import app.noveltts.engine.api.SynthesisError
import app.noveltts.engine.api.SynthesisHandle
import app.noveltts.engine.api.SynthesisListener
import app.noveltts.engine.api.SynthesisRequest
import app.noveltts.engine.api.synthesisTimeoutMillis
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/** 每批开始准备时触发；index 是原片段起点，total 是原片段总数，text 是本批正文。 */
fun interface SegmentProgressListener {
    fun onSegmentStart(index: Int, total: Int, text: String)
}

interface SegmentPlaybackListener {
    fun onVoiceSelected(index: Int, voice: VoiceDescriptor, fallbackReason: String?) {}
    fun onPlaybackStart(index: Int)
    /** A batch has no sentence timestamps; report its actual range instead of invented progress. */
    fun onPlaybackRangeStart(firstIndex: Int, lastIndex: Int) { onPlaybackStart(firstIndex) }
    /** Output may wait for its audio device to drain before the next segment. */
    fun onPlaybackComplete(index: Int)
}

/** Clean only known orphan files, once per process and directory, before its first writer. */
internal object SpoolFiles {
    private val prepared = HashSet<String>()
    fun prepare(directory: File) = synchronized(prepared) {
        val root = directory.canonicalFile
        if (!prepared.add(root.path)) return@synchronized
        root.listFiles()?.filter {
            it.isFile && it.name.startsWith("segment-") && it.name.endsWith(".pcm") &&
                it.canonicalFile.parentFile == root
        }?.forEach { ActiveAudioFiles.deleteIfIdle(it) }
    }
}

data class PlannedSegment(
    val segment: PipelineSegment,
    val voice: VoiceDescriptor,
    val standbyVoice: VoiceDescriptor? = null,
    val useDefaultStandby: Boolean = false,
)

/**
 * 串行合成多角色片段，统一输出 24 kHz / 16-bit / 单声道 PCM。
 * 片段之间插入 80 ms 静音，取消会立即中断当前引擎并丢弃后续片段。
 *
 * 每段落到有上限的临时 PCM 文件（[spoolDir]）：支持流式增量交付的在线后端（Edge、官方 MiMo 及通用在线语音包）
 * 边写边读，其他后端整段回放。未交付的失败按 [retryPolicy] 重试或换声；增量交付后不整段重放，
 * 仅 Edge 兼容音色可在首批 PCM 已交付后按已交付字节偏移同音色续传。spool 文件在 finally 中删除。
 *
 * 音频缓存（[cacheDir] 非 null 且 [cacheEnabled]）：每段合成前先查缓存，命中就直接回放
 * 缓存 PCM、不调用引擎；合成成功且本次未被取消才写回缓存。缓存只是旁路，不改变既有的
 * 超时、重试与取消逻辑。
 *
 * 预取（synthesize 的 lookahead）：当前段回放期间提前备好下一段，消除「播完才开始合成」造成的段间等待；
 * 默认关闭，行为与原来逐段串行一致。
 */
class MultiSegmentSynthesizer(
    private val engines: EngineManager? = null,
    private val spoolDir: File,
    retryPolicy: RetryPolicy = RetryPolicy(),
    silenceBetweenSegmentsMs: Int = DEFAULT_SILENCE_MS,
    cacheDir: File? = null,
    cacheMaxMb: Int = 100,
    cacheEnabled: Boolean = true,
    private val timeoutMillis: (Int, Long) -> Long = ::synthesisTimeoutMillis,
    private val wakeLease: (() -> AutoCloseable)? = null,
    private val engineCall: (VoiceDescriptor, SynthesisRequest, SynthesisListener) -> SynthesisHandle =
        { voice, request, listener -> requireNotNull(engines).speak(voice, request, listener) },
    private val accountCheck: (VoiceDescriptor) -> Boolean = { voice -> engines?.accountCurrent(voice) != false },
) {
    @Volatile
    private var retryPolicy: RetryPolicy = retryPolicy

    /** 音频缓存；[cacheDir] 为 null 时不命中也不写入。 */
    @Volatile
    private var cache: AudioCache? =
        cacheDir?.let { AudioCache(it, cacheMaxMb.coerceAtLeast(0).toLong() * MB, cacheEnabled) }

    @Volatile
    private var silenceMs: Int = silenceBetweenSegmentsMs.coerceIn(0, MAX_SILENCE_MS)

    /** 单段合成的等待上限；超时就当失败（可重试），避免计划线程被卡死的引擎永久挂住。 */
    @Volatile
    private var spoolTimeoutMs: Long = DEFAULT_REQUEST_TIMEOUT_SEC * 1000L

    @Volatile
    private var chapterSfxEnabled: Boolean = false

    @Volatile
    private var chapterSfxPreset: app.noveltts.audio.ChapterSfxPreset = app.noveltts.audio.ChapterSfxPreset.DEFAULT

    @Volatile
    private var chapterSfxVolume: Int = 60

    @Volatile
    private var chapterSfxCustomFile: File? = null

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "noveltts-plan").apply { isDaemon = true }
    }

    /** 入口独享。应用内与系统 TTS 预取下一段，HTTP 仅在请求重叠时检查完整缓存。 */
    private val prefetchExecutor = lazy {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "noveltts-prefetch").apply { isDaemon = true }
        }
    }

    private val deadlines = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "noveltts-spool-deadline").apply { isDaemon = true }
    }

    /** 运行期调整重试策略、段间静音与单段超时：设置页改完对下一次朗读立即生效，不需要重建合成器。 */
    fun configure(
        retryPolicy: RetryPolicy,
        silenceBetweenSegmentsMs: Int,
        requestTimeoutSec: Int = DEFAULT_REQUEST_TIMEOUT_SEC,
    ) {
        this.retryPolicy = retryPolicy
        this.silenceMs = silenceBetweenSegmentsMs.coerceIn(0, MAX_SILENCE_MS)
        this.spoolTimeoutMs = requestTimeoutSec.coerceIn(10, 180) * 1000L
    }

    /**
     * 运行期调整音频缓存开关与上限：设置页改完对下一次朗读立即生效，不需要重建合成器。
     * 上限变小或重新启用时顺手驱逐一次，避免旧文件继续占空间。
     */
    fun configureCache(enabled: Boolean, maxMb: Int, evictNow: Boolean = true) {
        val current = cache ?: return
        val bytes = maxMb.coerceAtLeast(0).toLong() * MB
        val changed = current.enabled != enabled || current.maxBytes != bytes
        current.enabled = enabled
        current.maxBytes = bytes
        if (evictNow && changed && enabled) current.evictIfNeeded()
    }

    fun evictCacheIfNeeded() {
        val current = cache ?: return
        if (current.enabled) current.evictIfNeeded()
    }

    fun configureChapterSfx(
        enabled: Boolean,
        preset: app.noveltts.audio.ChapterSfxPreset,
        volumePercent: Int,
        customFile: File? = null,
    ) {
        this.chapterSfxEnabled = enabled
        this.chapterSfxPreset = preset
        this.chapterSfxVolume = volumePercent.coerceIn(0, 200)
        this.chapterSfxCustomFile = customFile
    }

    init { SpoolFiles.prepare(spoolDir) }

    private val closed = AtomicBoolean(false)
    private val jobs = java.util.concurrent.ConcurrentHashMap.newKeySet<Job>()

    fun synthesize(
        segments: List<PlannedSegment>,
        rate: Float,
        pitch: Float,
        volume: Float,
        listener: SynthesisListener,
        onProgress: SegmentProgressListener? = null,
        onPlayback: SegmentPlaybackListener? = null,
        options: app.noveltts.engine.api.EngineRequestOptions? = null,
        requestId: String = java.util.UUID.randomUUID().toString().take(8),
        /** 当前段回放期间提前备好下一段（只对 spool 模式的多段任务生效）。 */
        lookahead: Boolean = false,
        /** Online short sentences only; zero keeps individual requests for controlled comparisons. */
        maxBatchChars: Int = OnlineSynthesisBatches.MAX_CHARS,
        requestDeadlineNanos: Long? = null,
        /** 是否对支持流式的后端启用首块即交付；整句缓冲型调用方（如 HTTP 转发）关闭后可在中途断流时自动重试。 */
        incrementalDelivery: Boolean = true,
        systemTts: Boolean = false,
        allowHttpCacheBypass: Boolean = false,
    ): SynthesisHandle {
        val capturedOptions = options ?: engines?.requestOptions()
        val originalSegments = segments.toList()
        val batches = OnlineSynthesisBatches.build(originalSegments, maxBatchChars)
        val progress = onProgress?.let { delegate -> SegmentProgressListener { index, _, text ->
            delegate.onSegmentStart(batches[index].sourceIndices.first, originalSegments.size, text)
        } }
        val playback = onPlayback?.let { delegate -> object : SegmentPlaybackListener {
            override fun onVoiceSelected(index: Int, voice: VoiceDescriptor, fallbackReason: String?) {
                delegate.onVoiceSelected(batches[index].sourceIndices.first, voice, fallbackReason)
            }
            override fun onPlaybackStart(index: Int) {
                val range = batches[index].sourceIndices
                delegate.onPlaybackRangeStart(range.first, range.last)
            }
            override fun onPlaybackComplete(index: Int) {
                delegate.onPlaybackComplete(batches[index].sourceIndices.last)
            }
        } }
        val job = Job(batches.map { it.planned }, rate, pitch, volume, listener, progress, spoolDir,
            playback, retryPolicy, silenceMs, spoolTimeoutMs, capturedOptions, cache?.enabled == true,
            segments.flatMap { listOfNotNull(it.voice, it.standbyVoice) }.distinctBy { it.systemName }.associate { voice -> voice.systemName to
                if (engines != null && capturedOptions != null) engines.cacheRevision(voice, capturedOptions) else EngineManager.cacheRevisionFor(voice, capturedOptions) }, requestId,
            lookahead && batches.size > 1, requestDeadlineNanos, incrementalDelivery, systemTts)
        DiagnosticsLog.debug(Category.SPEECH, "请求 $requestId 批次规划",
            "${segments.size} 原片段 → ${batches.size} 合成批次 · lookahead=${job.lookahead}")
        jobs.add(job)
        val handle = object : SynthesisHandle {
            override fun cancel() {
                if (!job.cancelled.compareAndSet(false, true)) return
                DiagnosticsLog.key(Category.SPEECH, "请求 ${job.requestId} 已取消", "耗时 ${job.elapsedMs()} ms")
                job.attempts.forEach { it.cancel() }
                jobs.remove(job)
            }
        }
        if (segments.isEmpty()) {
            listener.onStart(SAMPLE_RATE_HZ, AudioFormat.ENCODING_PCM_16BIT, 1)
            listener.onComplete()
            job.completed.set(true)
            jobs.remove(job)
            return handle
        }
        val overlappingHttp = !incrementalDelivery && requestDeadlineNanos != null && !job.lookahead && jobs.size > 1
        enqueue(job, overlappingHttp, allowHttpCacheBypass)
        return handle
    }

    private fun emitChapterSfxIfNeeded(job: Job) {
        if (!chapterSfxEnabled || job.cancelled.get()) return
        val first = job.segments.firstOrNull()?.segment ?: return
        if (!app.noveltts.domain.ChapterTitleDetector.isChapterTitle(first.text, first.isDialogue)) return
        if (!app.noveltts.audio.ChapterSfx.tryAcquireCooldown()) return
        val pcm = app.noveltts.audio.ChapterSfx.loadPcm(chapterSfxPreset, chapterSfxVolume, chapterSfxCustomFile)
        if (pcm.isEmpty() || job.cancelled.get()) return
        if (job.started.compareAndSet(false, true)) {
            job.listener.onStart(SAMPLE_RATE_HZ, AudioFormat.ENCODING_PCM_16BIT, 1)
        }
        var offset = 0
        while (offset < pcm.size && !job.cancelled.get()) {
            val count = minOf(8192, pcm.size - offset)
            job.listener.onNonSpeechAudio(pcm, offset, count)
            offset += count
        }
        DiagnosticsLog.key(Category.SPEECH, "请求 ${job.requestId} 已插入切章音效", "preset=${chapterSfxPreset.name} · bytes=${pcm.size}")
    }

    /**
     * 计划线程的统一入口：执行器可能已经 shutdown（onDestroy 之后仍有请求在路上），
     * 而且任何一段的回调异常都不允许把进程带崩。
     */
    private fun enqueue(job: Job, dispatchHttp: Boolean = false, allowBypass: Boolean = false) {
        val task = Runnable {
            val wake = runCatching { wakeLease?.invoke() }.getOrNull()
            var ready: List<Prepared.Cached>? = null
            try { runCatching {
                if (stopped(job)) return@Runnable
                if (job.expired()) {
                    failJob(job, 0, SynthesisError.SYNTHESIS_FAILED, "排队时请求已超时")
                    return@Runnable
                }
                if (dispatchHttp) {
                    // 所有重叠请求按提交顺序分流。只允许读取现有文件，未命中仍在计划线程串行复查。
                    if (allowBypass) ready = readyHttpCache(job)
                    if (ready == null) {
                        if (!stopped(job)) enqueue(job)
                        return@Runnable
                    }
                }
                DiagnosticsLog.key(Category.SPEECH, "请求 ${job.requestId} 开始",
                    "${job.segments.size} 段 · 队列等待 ${job.elapsedMs()} ms" + if (ready != null) " · http-cache-ready" else "")
                if (ready == null) {
                    spoolDir.mkdirs()
                    emitChapterSfxIfNeeded(job)
                }
                spoolAt(job, ready)
            }.onFailure { error ->
                if (error is InterruptedException && stopped(job)) {
                    Thread.currentThread().interrupt()
                    return@onFailure
                }
                DiagnosticsLog.error(Category.SPEECH, "合成计划线程异常", error.message?.take(200))
                failJob(job, 0, SynthesisError.SYNTHESIS_FAILED, error.message ?: "合成线程异常")
            } } finally {
                ready?.forEach { it.release() }
                runCatching { wake?.close() }
                if (job.cancelled.get() || job.failed.get() || job.completed.get()) jobs.remove(job)
            }
        }
        runCatching { (if (dispatchHttp) prefetchExecutor.value else executor).execute(task) }.onFailure {
            DiagnosticsLog.warn(Category.SPEECH, "合成执行器已关闭，放弃本次朗读")
            if (!job.cancelled.get()) job.listener.onError(SynthesisError.NOT_READY, "合成线程已关闭")
            jobs.remove(job)
        }
    }

    fun shutdown() {
        if (!closed.compareAndSet(false, true)) return
        jobs.forEach { job ->
            job.cancelled.set(true)
            job.attempts.forEach { it.cancel() }
        }
        executor.shutdownNow()
        deadlines.shutdownNow()
        if (prefetchExecutor.isInitialized()) prefetchExecutor.value.shutdownNow()
        jobs.clear()
        engines?.shutdown()
    }

    // ---- spool + 重试模式 ----------------------------------------------------

    /** 一段已经备好的音频：缓存文件、刚合成的 spool，或一个要等轮到它时才报告的失败。 */
    private sealed interface Prepared {
        fun release() {}

        class Cached(val lease: CacheReadLease, val voice: VoiceDescriptor) : Prepared {
            override fun release() { runCatching { lease.close() } }
        }

        class Spooled(
            val file: File,
            val request: SynthesisRequest,
            val voice: VoiceDescriptor,
            val fallbackReason: String?,
        ) : Prepared {
            override fun release() { file.delete() }
        }

        class Failed(val code: Int, val message: String?) : Prepared
        class Growing(
            val attempt: SpoolAttempt,
            val request: SynthesisRequest,
            val voice: VoiceDescriptor,
            val fallbackReason: String?,
            val attemptNumber: Int,
        ) : Prepared {
            override fun release() { attempt.release() }
        }
        data object Empty : Prepared

        object Stopped : Prepared
    }

    private fun stopped(job: Job): Boolean = job.cancelled.get() || job.failed.get() || closed.get()

    /**
     * 计划线程：逐段「备好 → 回放」。
     *
     * 回放会阻塞到这一段真正播完（调用方的 onAudio 往往是阻塞写声卡），所以默认模式下
     * 下一段要等上一段播完才开始合成。[Job.lookahead] 打开时，当前段一到手就让预取线程
     * 去准备下一段：最多一段在播、一段在备，不会一口气合成整章。
     */
    private fun spoolAt(job: Job, readyCache: List<Prepared.Cached>?) {
        var ahead: Prefetch? = null
        try {
            for (position in job.segments.indices) {
                if (stopped(job)) return
                val startedAt = ElapsedClock.nanos()
                val prepared = if (readyCache != null) {
                    if (job.expired()) {
                        failJob(job, position, SynthesisError.SYNTHESIS_FAILED, "请求已超时")
                        return
                    }
                    job.progress?.onSegmentStart(position, job.segments.size, job.segments[position].segment.text)
                    if (stopped(job)) return
                    readyCache[position]
                } else if (job.lookahead) {
                    val current = ahead ?: prefetch(job, position)
                    // Keep ownership until await transfers the artifact; interruption must discard it.
                    ahead = current
                    val ready = current.await()
                    ahead = null
                    val playable = ready !is Prepared.Failed && ready != Prepared.Stopped
                    if (playable && position < job.segments.lastIndex) ahead = prefetch(job, position + 1)
                    ready
                } else {
                    prepare(job, position)
                }
                val waitedMs = (ElapsedClock.nanos() - startedAt) / 1_000_000
                val cached = prepared is Prepared.Cached
                if (!play(job, position, prepared)) return
                DiagnosticsLog.key(Category.SPEECH, "请求 ${job.requestId} · ${job.segments[position].segment.id} 已输出",
                    "${if (cached) "缓存" else "合成"} · 等待 $waitedMs ms · 耗时 ${(ElapsedClock.nanos() - startedAt) / 1_000_000} ms")
                if (prepared != Prepared.Empty && position < job.segments.lastIndex) {
                    val silence = ByteArray(SAMPLE_RATE_HZ * 2 * job.silenceMs / 1000)
                    if (silence.isNotEmpty()) job.listener.onNonSpeechAudio(silence, 0, silence.size)
                }
            }
        } finally {
            ahead?.discard()
        }
        if (!job.cancelled.get() && !job.failed.get()) {
            job.completed.set(true)
            job.listener.onComplete()
            DiagnosticsLog.key(Category.SPEECH, "请求 ${job.requestId} 合成完成", "耗时 ${job.elapsedMs()} ms")
        }
    }

    /** 预取线程上的一次「备好某一段」；结果只交给计划线程一次，没人要时自己清理。 */
    private inner class Prefetch(private val job: Job, private val index: Int) : Runnable {
        private val done = CountDownLatch(1)
        private var result: Prepared? = null
        private var discarded = false

        override fun run() {
            val prepared = try {
                prepare(job, index)
            } catch (error: Throwable) {
                DiagnosticsLog.error(Category.SPEECH, "预取线程异常", error.message?.take(200))
                Prepared.Failed(SynthesisError.SYNTHESIS_FAILED, error.message ?: "合成线程异常")
            }
            synchronized(this) { if (discarded) prepared.release() else result = prepared }
            done.countDown()
        }

        fun await(): Prepared {
            try {
                done.await()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return Prepared.Stopped
            }
            return synchronized(this) { result.also { result = null } } ?: Prepared.Stopped
        }

        fun discard() {
            synchronized(this) {
                discarded = true
                result?.release()
                result = null
            }
            done.countDown()
        }
    }

    private fun prefetch(job: Job, index: Int): Prefetch {
        val task = Prefetch(job, index)
        if (closed.get() || runCatching { prefetchExecutor.value.execute(task) }.isFailure) task.discard()
        return task
    }

    /** 备好一段：先查缓存，没有就合成（含重试与备用音色）。不碰 listener 的音频回调。 */
    private fun prepare(job: Job, index: Int): Prepared {
        if (stopped(job)) return Prepared.Stopped
        if (job.expired()) return Prepared.Failed(SynthesisError.SYNTHESIS_FAILED, "请求已超时")
        val planned = job.segments[index]
        job.progress?.onSegmentStart(index, job.segments.size, planned.segment.text)
        return cachedFor(job, planned) ?: synthesizeWithRetry(job, index)
    }

    /** 回放一段并释放它占用的文件；返回 false 表示任务已经结束（取消或失败），不要再继续。 */
    private fun play(job: Job, index: Int, prepared: Prepared): Boolean {
        try {
            when (prepared) {
                Prepared.Stopped -> return false
                Prepared.Empty -> {
                    announce(job, index, job.segments[index].voice, null)
                    if (stopped(job)) return false
                    job.playback?.onPlaybackComplete(index)
                }
                is Prepared.Failed -> {
                    // 预取到的失败拖到这里才报：上一段此时已经完整播完，不会被截断。
                    failJob(job, index, prepared.code, prepared.message)
                    return false
                }
                is Prepared.Cached -> {
                    announce(job, index, prepared.voice, job.segments[index].segment.fallbackReason)
                    if (!streamCached(job, index, prepared)) return false
                    if (stopped(job)) return false
                    job.playback?.onPlaybackComplete(index)
                }
                is Prepared.Spooled -> {
                    if (prepared.voice.requiresAccount && !accountCheck(prepared.voice)) {
                        failJob(job, index, 401, "账号已变更，请重新开始朗读")
                        return false
                    }
                    announce(job, index, prepared.voice, prepared.fallbackReason)
                    streamSpool(job, index, prepared)
                    if (stopped(job)) return false
                    job.playback?.onPlaybackComplete(index)
                    // 默认模式沿用旧时机：播放结束且未取消才写缓存。预取模式在合成完就写过了。
                    if (!job.lookahead && isCacheable(prepared.voice)) storeInCache(job, prepared.request, prepared.file)
                }
                is Prepared.Growing -> {
                    val growing = streamGrowing(job, index, prepared)
                    if (!growing.ok) return false
                    job.playback?.onPlaybackComplete(index)
                    // 续传段由多次尝试拼接而成，保守跳过缓存，避免把不完整或混合音频写入长期缓存。
                    if (!growing.resumed && isCacheable(prepared.voice)) {
                        storeInCache(job, prepared.request, prepared.attempt.file)
                    }
                }
            }
        } finally {
            prepared.release()
        }
        return !stopped(job)
    }

    private fun announce(job: Job, index: Int, voice: VoiceDescriptor, fallbackReason: String?) {
        if (job.started.compareAndSet(false, true)) {
            job.listener.onStart(SAMPLE_RATE_HZ, AudioFormat.ENCODING_PCM_16BIT, 1)
        }
        job.playback?.onVoiceSelected(index, voice, fallbackReason)
        job.playback?.onPlaybackStart(index)
    }

    private fun synthesizeWithRetry(job: Job, index: Int): Prepared {
        val planned = job.segments[index]

        DiagnosticsLog.info(Category.SPEECH, "请求 ${job.requestId} · ${planned.segment.id} 合成 · ${planned.voice.displayName}", DiagnosticsLog.textHint(planned.segment.text))

        val candidates = candidatesFor(job, planned)
        var lastCode = SynthesisError.SYNTHESIS_FAILED
        var lastMessage: String? = null

        for ((candidateIndex, voice) in candidates.withIndex()) {
            var attempt = 1
            while (true) {
                if (stopped(job)) return Prepared.Stopped
                if (job.expired()) return Prepared.Failed(SynthesisError.SYNTHESIS_FAILED, "请求已超时")
                val request = buildRequest(job, planned, voice).copy(
                    prefetch = job.lookahead && index > 0,
                    preferFreshConnection = attempt > 1,
                    attemptNumber = attempt,
                    shortEdgeFirstFrame = job.shouldUseShortEdgeFirstFrame(voice, attempt),
                )
                val attemptStarted = ElapsedClock.nanos()
                val growing = job.incrementalDelivery && supportsIncrementalDelivery(voice)
                val running = startSpool(job, request, voice)
                val outcome = try {
                    if (growing && running.awaitReady()) {
                        return Prepared.Growing(
                            running,
                            request,
                            voice,
                            if (voice.systemName == planned.voice.systemName) planned.segment.fallbackReason
                            else "主音色合成失败，使用备用音色 ${voice.displayName}",
                            attempt,
                        )
                    }
                    running.await()
                } catch (interrupted: InterruptedException) {
                    running.release()
                    Thread.currentThread().interrupt()
                    return Prepared.Stopped
                }
                job.attempts.remove(running)
                DiagnosticsLog.debug(Category.SPEECH, "请求 ${job.requestId} · ${planned.segment.id} 引擎尝试 $attempt",
                    "${voice.engineCode} · ${(ElapsedClock.nanos() - attemptStarted) / 1_000_000} ms · ${outcome.bytes} 字节 · code ${outcome.code}")
                if (outcome.ok) {
                    // 预取模式下合成完就写缓存：暂停、跳段后回来能直接命中，也不占用段间的时间。
                    // 写失败只是少一次命中，不影响本次朗读。
                    if (job.lookahead && isCacheable(voice)) storeInCache(job, request, outcome.file)
                    DiagnosticsLog.info(
                        Category.SPEECH,
                        "请求 ${job.requestId} · ${planned.segment.id} 就绪（候选 ${candidateIndex + 1}/${candidates.size}，第 ${attempt} 次尝试，${outcome.bytes} 字节）",
                    )
                    return Prepared.Spooled(
                        outcome.file,
                        request,
                        voice,
                        if (voice.systemName == planned.voice.systemName) planned.segment.fallbackReason
                        else "主音色合成失败，使用备用音色 ${voice.displayName}",
                    )
                }

                outcome.file.delete()
                if (job.cancelled.get() || closed.get()) return Prepared.Stopped
                if (outcome.code == SynthesisError.NO_AUDIO) {
                    DiagnosticsLog.warn(Category.SPEECH, "请求 ${job.requestId} · ${planned.segment.id} 空音频片段已跳过")
                    return Prepared.Empty
                }
                lastCode = outcome.code
                lastMessage = outcome.message
                DiagnosticsLog.warn(
                    Category.SPEECH,
                    "请求 ${job.requestId} · ${planned.segment.id} 音色失败 [${outcome.code}] · ${voice.displayName}",
                    outcome.message?.take(200),
                )
                // 失败只返回、不在这里 failJob：预取时上一段可能还在播，由 play() 在轮到本段时再报。
                if (isFatal(outcome.code)) return Prepared.Failed(lastCode, lastMessage)
                val retry = !voice.requiresAccount && job.retryPolicy.shouldRetry(outcome.code, attempt)
                if (!retry && (candidateIndex == candidates.lastIndex || !job.retryPolicy.allowsStandby(outcome.code))) {
                    return Prepared.Failed(lastCode, lastMessage)
                }
                val delayMs = job.retryPolicy.retryDelayMillis(attempt)
                if (!job.canWaitForRetry(delayMs)) {
                    return Prepared.Failed(SynthesisError.RETRY_BUDGET_EXHAUSTED, "请求剩余时间不足以再次尝试")
                }
                if (!pauseBeforeRetry(job, delayMs)) return Prepared.Stopped
                if (!retry) break
                attempt += 1
            }
        }

        return Prepared.Failed(lastCode, lastMessage)
    }

    private fun supportsIncrementalDelivery(voice: VoiceDescriptor): Boolean =
        app.noveltts.data.voicepack.SupportedOriginalEngines.isEdgeCompatible(voice.engineCode) ||
            app.noveltts.engine.online.OnlineEngineAdapter.supportsStreaming(voice.connection)

    private fun pauseBeforeRetry(job: Job, millis: Long): Boolean {
        val deadline = job.limitDeadline(ElapsedClock.nanos() + millis * 1_000_000L)
        while (!stopped(job)) {
            val remaining = deadline - ElapsedClock.nanos()
            if (remaining <= 0) return true
            try {
                Thread.sleep(minOf(25L, (remaining / 1_000_000L).coerceAtLeast(1L)))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return false
    }

    /**
     * 候选音色 = 主音色 + 同段备用。
     *
     * 书籍人物仅使用快照中的默认对话音色作为备用。其它片段从本次计划里挑：同样的 [PipelineSegment.isDialogue] 分类、可用、
     * 且与主音色不同，最多 [MAX_STANDBY_VOICES] 个。计划里没有其它音色时自然只有主音色。
     */
    private fun candidatesFor(job: Job, planned: PlannedSegment): List<VoiceDescriptor> {
        val primary = planned.voice
        if (!job.retryPolicy.allowStandbyVoice) return listOf(primary)
        if (planned.useDefaultStandby) return listOfNotNull(primary, planned.standbyVoice?.takeIf {
            it.usable && it.systemName != primary.systemName
        })
        val standby = job.segments.asSequence()
            .filter { it.segment.isDialogue == planned.segment.isDialogue }
            .map { it.voice }
            .filter { it.usable && it.systemName != primary.systemName }
            .distinctBy { it.systemName }
            .take(MAX_STANDBY_VOICES)
            .toList()
        return listOf(primary) + standby
    }

    private fun startSpool(
        job: Job,
        request: SynthesisRequest,
        voice: VoiceDescriptor,
    ): SpoolAttempt {
        val file = File.createTempFile("segment-", ".pcm", job.spoolDir)
        val attempt = SpoolAttempt(file, job, request)
        job.attempts.add(attempt)
        val handle = try {
            if (stopped(job)) { attempt.abort(); return attempt }
            if (!attempt.armDeadline()) return attempt
            engineCall(voice, request, attempt)
        } catch (error: OutOfMemoryError) {
            attempt.onError(SynthesisError.RESOURCE_LIMIT, "引擎音频内存不足")
            return attempt
        } catch (error: Exception) {
            DiagnosticsLog.error(Category.SPEECH, "调用引擎失败：${voice.engineCode}", error.message?.take(200))
            attempt.onError(SynthesisError.SYNTHESIS_FAILED, error.message ?: "引擎调用失败")
            return attempt
        }
        attempt.attach(handle)
        return attempt
    }

    private data class GrowingResult(val ok: Boolean, val resumed: Boolean)

    private fun logEdgeResume(job: Job, index: Int, event: String, detail: String) {
        DiagnosticsLog.key(
            Category.ENGINE,
            "请求 ${job.requestId} · ${job.segments[index].segment.id} · $event",
            detail,
        )
    }

    private fun resumeReason(code: Int, timedOut: Boolean = false): String = when {
        timedOut -> "timeout"
        code == SynthesisError.NETWORK_FAILED -> "network-failed"
        code == SynthesisError.CANCELLED -> "cancelled"
        code == SynthesisError.SYNTHESIS_FAILED -> "synthesis-failed"
        code == 401 -> "unauthorized"
        code == 403 -> "forbidden"
        else -> "code-$code"
    }

    private fun streamGrowing(job: Job, index: Int, prepared: Prepared.Growing): GrowingResult {
        var attempt = prepared.attempt
        var request = prepared.request
        var attemptNumber = prepared.attemptNumber
        var deliveredBytes = 0L
        var resumed = false
        var resumeFailureLogged = false
        var resumeSuccessLogged = false
        var resumeCacheSkipLogged = false
        val resumedAttempts = mutableListOf<SpoolAttempt>()
        var accountRevision = -1L

        fun logResumeFailure(code: Int, reason: String) {
            if (!resumed || resumeFailureLogged || job.cancelled.get() || job.failed.get()) return
            resumeFailureLogged = true
            logEdgeResume(
                job,
                index,
                "edge-resume-fail",
                "attempt=$attemptNumber delivered-bytes=$deliveredBytes code=$code reason=$reason",
            )
        }

        fun fail(code: Int, message: String?, reason: String = resumeReason(code)): GrowingResult {
            logResumeFailure(code, reason)
            failJob(job, index, code, message)
            return GrowingResult(ok = false, resumed = resumed)
        }

        try {
            while (!stopped(job)) {
                // 每次续传都从新合成文件开头读取，只跳过已经交付给消费者的字节数。
                val attemptResumeFrom = deliveredBytes
                var sourceOffset = 0L
                if (attempt !== prepared.attempt) {
                    attempt.available(0, waitIfEmpty = true)
                    if (stopped(job)) return GrowingResult(ok = false, resumed = resumed)
                }
                FileInputStream(attempt.file).use { input ->
                    val buffer = ByteArray(SPOOL_CHUNK_BYTES)
                    while (!stopped(job)) {
                        if (prepared.voice.requiresAccount && accountRevision != app.noveltts.data.voicepack.VoicePackEvents.revision) {
                            accountRevision = app.noveltts.data.voicepack.VoicePackEvents.revision
                            if (!accountCheck(prepared.voice)) {
                                return fail(401, "账号已变更", "account-changed")
                            }
                        }
                        // Read outcome BEFORE available(offset) so final bytes written before onComplete() are never skipped.
                        val outcome = attempt.result()
                        val outcomeCode = outcome?.code
                        if (outcomeCode == 401 || outcomeCode == 403 || outcomeCode == SynthesisError.CANCELLED) {
                            return fail(outcomeCode, outcome.message ?: "账号已变更", resumeReason(outcomeCode))
                        }
                        val available = attempt.available(sourceOffset, waitIfEmpty = outcome == null)
                        if (available > 0) {
                            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), available).toInt())
                            if (read <= 0) {
                                return fail(SynthesisError.SYNTHESIS_FAILED, "增量音频文件不完整", "incomplete-audio")
                            }
                            val chunkStart = sourceOffset
                            sourceOffset += read
                            val skip = (attemptResumeFrom - chunkStart).coerceIn(0L, read.toLong()).toInt()
                            val length = read - skip
                            if (length > 0) {
                                if (deliveredBytes == 0L) announce(job, index, prepared.voice, prepared.fallbackReason)
                                if (stopped(job)) return GrowingResult(ok = false, resumed = resumed)
                                if (deliveredBytes == 0L) request.timing.mark("spool-output-first")
                                job.listener.onAudio(buffer, skip, length)
                                deliveredBytes += length.toLong()
                            }
                        } else if (outcome != null) {
                            break
                        }
                    }
                }
                if (stopped(job)) return GrowingResult(ok = false, resumed = resumed)
                val outcome = attempt.result() ?: return fail(SynthesisError.SYNTHESIS_FAILED, "合成未完成", "incomplete-audio")
                if (outcome.ok) {
                    if (sourceOffset < attemptResumeFrom) {
                        return fail(SynthesisError.SYNTHESIS_FAILED, "续传音频短于已交付内容", "short-audio")
                    }
                    if (resumed && !resumeSuccessLogged) {
                        resumeSuccessLogged = true
                        val appendedBytes = (deliveredBytes - attemptResumeFrom).coerceAtLeast(0L)
                        logEdgeResume(
                            job,
                            index,
                            "edge-resume-success",
                            "attempt=$attemptNumber skipped-bytes=$attemptResumeFrom appended-bytes=$appendedBytes",
                        )
                        val wouldCache = cache != null && job.cacheEnabled && !request.voiceCheck && isCacheable(prepared.voice)
                        if (wouldCache && !resumeCacheSkipLogged) {
                            resumeCacheSkipLogged = true
                            logEdgeResume(
                                job,
                                index,
                                "edge-resume-cache-skip",
                                "attempt=$attemptNumber delivered-bytes=$deliveredBytes reason=resumed",
                            )
                        }
                    }
                    return GrowingResult(ok = true, resumed = resumed)
                }
                if (sourceOffset < attemptResumeFrom) {
                    return fail(outcome.code, outcome.message, resumeReason(outcome.code, outcome.timedOut))
                }
                if (deliveredBytes <= 0L || outcome.timedOut ||
                    !job.canResumeEdgeStream(prepared.voice, attemptNumber, outcome.code)
                ) {
                    return fail(outcome.code, outcome.message, resumeReason(outcome.code, outcome.timedOut))
                }

                val triggerReason = resumeReason(outcome.code, outcome.timedOut)
                val leaving = attempt
                if (leaving !== prepared.attempt) resumedAttempts.remove(leaving)
                leaving.release()
                if (!pauseBeforeRetry(job, job.retryPolicy.retryDelayMillis(attemptNumber))) {
                    return GrowingResult(ok = false, resumed = resumed)
                }
                if (job.expired() || request.deadlineNanos?.let { ElapsedClock.nanos() >= it } == true) {
                    return fail(SynthesisError.SYNTHESIS_FAILED, "合成超时", "timeout")
                }
                resumed = true
                attemptNumber += 1
                request = prepared.request.copy(preferFreshConnection = true, shortEdgeFirstFrame = false,
                    attemptNumber = attemptNumber)
                val nextResumeFrom = deliveredBytes
                attempt = startSpool(job, request, prepared.voice)
                resumedAttempts += attempt
                if (!stopped(job)) {
                    logEdgeResume(
                        job,
                        index,
                        "edge-resume-start",
                        "attempt=$attemptNumber resume-from-bytes=$nextResumeFrom delivered-bytes=$deliveredBytes code=${outcome.code} reason=$triggerReason",
                    )
                }
            }
            return GrowingResult(ok = false, resumed = resumed)
        } finally {
            resumedAttempts.forEach { it.release() }
        }
    }

    private fun streamSpool(job: Job, index: Int, prepared: Prepared.Spooled) {
        var accountRevision = -1L
        FileInputStream(prepared.file).use { input ->
            val buffer = ByteArray(SPOOL_CHUNK_BYTES)
            while (!job.cancelled.get() && !job.failed.get() && !closed.get()) {
                if (prepared.voice.requiresAccount && accountRevision != app.noveltts.data.voicepack.VoicePackEvents.revision) {
                    accountRevision = app.noveltts.data.voicepack.VoicePackEvents.revision
                    if (!accountCheck(prepared.voice)) {
                        failJob(job, index, 401, "账号已变更")
                        return
                    }
                }
                val read = input.read(buffer)
                if (read <= 0) break
                job.listener.onAudio(buffer, 0, read)
            }
        }
    }

    /**
     * 查缓存：命中就拿住读 lease（回放结束才释放，期间不会被淘汰）。
     * 文件被系统清理或截断时删掉这条缓存并返回 null，调用方照常走合成/重试路径。
     */
    private fun isCacheable(voice: VoiceDescriptor): Boolean = !voice.draftPreview

    private fun readyHttpCache(job: Job): List<Prepared.Cached>? {
        val cache = cache ?: return null
        if (!job.cacheEnabled || !cache.enabled || job.segments.size > MAX_READY_BATCHES) return null
        val first = job.segments.first().segment
        if (app.noveltts.domain.ChapterTitleDetector.isChapterTitle(first.text, first.isDialogue)) return null
        val keys = job.segments.mapIndexed { index, planned ->
            val key = readKey(job, planned) ?: return null
            if (!cache.hasEntry(key)) {
                DiagnosticsLog.debug(Category.SPEECH, "请求 ${job.requestId} · http-cache-queued",
                    "first-miss=$index batches=${job.segments.size}")
                return null
            }
            key
        }
        val held = ArrayList<Prepared.Cached>(keys.size)
        try {
            for ((index, key) in keys.withIndex()) {
                if (stopped(job) || job.expired()) return null
                held += acquireCached(job, job.segments[index], key) ?: return null
            }
            return held
        } finally {
            if (held.size != keys.size) held.forEach { it.release() }
        }
    }

    private fun cachedFor(job: Job, planned: PlannedSegment): Prepared.Cached? {
        val key = readKey(job, planned) ?: return null
        return acquireCached(job, planned, key)
    }

    private fun readKey(job: Job, planned: PlannedSegment): String? {
        val voice = planned.voice
        if (!job.cacheEnabled || !isCacheable(voice)) return null
        if (voice.requiresAccount && (!voice.usable || !accountCheck(voice))) return null
        val request = buildRequest(job, planned, voice)
        if (request.voiceCheck) return null
        return cacheKeyOf(request, job)
    }

    private fun acquireCached(job: Job, planned: PlannedSegment, key: String): Prepared.Cached? {
        val cache = this.cache ?: return null
        val voice = planned.voice
        val lease = cache.acquireRead(key) ?: return null
        val length = lease.file.length()
        if (!lease.file.isFile || length <= 0L || length > app.noveltts.engine.api.AudioBudget.SPOOL || length % BYTES_PER_FRAME != 0L) {
            runCatching { lease.close() }
            cache.invalidate(key)
            return null
        }
        DiagnosticsLog.debug(Category.SPEECH, "请求 ${job.requestId} · ${planned.segment.id} 缓存命中")
        return Prepared.Cached(lease, voice)
    }

    /** 回放缓存文件；读取出错或认证账号变更时按失败结束任务并返回 false。 */
    private fun streamCached(job: Job, index: Int, prepared: Prepared.Cached): Boolean {
        val stream = prepared.lease.input
        val buffer = ByteArray(SPOOL_CHUNK_BYTES)
        var accountRevision = -1L
        while (!stopped(job)) {
            if (job.expired()) {
                failJob(job, index, SynthesisError.SYNTHESIS_FAILED, "读取缓存时请求已超时")
                return false
            }
            if (prepared.voice.requiresAccount && accountRevision != app.noveltts.data.voicepack.VoicePackEvents.revision) {
                accountRevision = app.noveltts.data.voicepack.VoicePackEvents.revision
                if (!accountCheck(prepared.voice)) {
                    failJob(job, index, 401, "账号已变更")
                    return false
                }
            }
            val read = try {
                stream.read(buffer)
            } catch (error: Exception) {
                // 缓存被系统清理或截断：按失败结束本段，绝不让异常冲出计划线程。
                DiagnosticsLog.error(Category.SPEECH, "读取缓存音频失败", error.message?.take(200))
                failJob(job, index, SynthesisError.SYNTHESIS_FAILED, error.message ?: "缓存音频读取失败")
                return false
            }
            if (read <= 0) break
            job.listener.onAudio(buffer, 0, read)
        }
        return true
    }

    /** 合成成功且未取消时把 spool 音频复制进缓存；任何异常都只当这次没缓存。 */
    private fun storeInCache(job: Job, request: SynthesisRequest, spool: File) {
        val cache = this.cache ?: return
        if (!job.cacheEnabled || request.voiceCheck || job.cancelled.get() || job.failed.get() || closed.get()) return
        if (spool.length() <= 0L) return
        val key = cacheKeyOf(request, job)
        val tmp = runCatching { cache.beginWrite(key) }.getOrNull() ?: return
        val copied = runCatching { spool.copyTo(tmp, overwrite = true) }.isSuccess
        if (copied) {
            cache.commitWrite(tmp, key)
            runCatching { cache.evictIfNeeded(force = false) }
        } else {
            cache.abortWrite(tmp)
        }
    }

    /** 把合成参数按 0.01 精度量化后算缓存 key（Float 直接比会因末位差异反复 miss）。 */
    private fun cacheKeyOf(request: SynthesisRequest, job: Job): String = cacheKey(
        voice = request.voiceId.orEmpty(),
        rate = (request.rate * 100f).roundToInt(),
        pitch = (request.pitch * 100f).roundToInt(),
        volume = (request.volume * 100f).roundToInt(),
        text = request.text,
        revision = job.revisions[request.voiceId].orEmpty(),
    )

    /** Owns its producer, deadline and file independently of the optional next batch. */
    private inner class SpoolAttempt(
        val file: File,
        private val job: Job,
        private val request: SynthesisRequest,
    ) : SynthesisListener {
        private val done = CountDownLatch(1)
        private val ready = CountDownLatch(1)
        private val finished = AtomicBoolean(false)
        private val handle = AtomicReference<SynthesisHandle?>()
        private var timer: java.util.concurrent.ScheduledFuture<*>? = null
        private var stream: FileOutputStream? = null
        private var lastGrowthNanos: Long? = null
        private var maxGrowthGapNanos = 0L

        @Volatile
        private var bytes: Long = 0L

        @Volatile
        private var outcome: SpoolOutcome? = null

        private val deadline = requireNotNull(request.deadlineNanos)
        private fun remainingNanos() = deadline - ElapsedClock.nanos()

        @Synchronized
        fun armDeadline(): Boolean {
            if (finished.get()) return false
            val remaining = remainingNanos()
            if (remaining <= 0) {
                timeout("dispatch")
                return false
            }
            timer = deadlines.schedule({ timeout("timer") }, remaining, TimeUnit.NANOSECONDS)
            return true
        }

        fun attach(value: SynthesisHandle) {
            val terminal = synchronized(this) {
                if (!stopped(job) && outcome == null) {
                    handle.set(value)
                    return
                }
                outcome
            }
            if (terminal?.timedOut == true) BackendScheduler.cancelAfterTimeout(value)
            else if (terminal?.ok != true) value.cancel()
        }

        fun cancel() {
            abort()
            val producer = handle.getAndSet(null)
            if (outcome?.ok != true) producer?.cancel()
        }
        fun release() { cancel(); job.attempts.remove(this); file.delete() }
        fun result(): SpoolOutcome? = outcome
        fun awaitReady(): Boolean {
            if (!ready.await(remainingNanos(), TimeUnit.NANOSECONDS)) timeout("first-pcm")
            return !stopped(job) && bytes > 0 && outcome?.ok != false
        }

        private val growthLock = java.util.concurrent.locks.ReentrantLock()
        private val growthSignal = growthLock.newCondition()

        fun available(offset: Long, waitIfEmpty: Boolean = true): Long {
            // Wake immediately on onAudio() or finish() instead of sleeping 10 ms per catch-up.
            if (waitIfEmpty && bytes <= offset && outcome == null && !stopped(job)) {
                // Never acquire the attempt monitor while holding growthLock (finish takes both).
                if (remainingNanos() <= 0) {
                    timeout("stream-gap")
                    return 0
                }
                growthLock.lock()
                try {
                    if (bytes <= offset && outcome == null && !stopped(job)) {
                        try {
                            growthSignal.await(minOf(remainingNanos(), 50_000_000L), TimeUnit.NANOSECONDS)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                        }
                    }
                } finally {
                    growthLock.unlock()
                }
            }
            return (bytes - offset).coerceAtLeast(0)
        }

        private fun signalGrowth() {
            growthLock.lock()
            try {
                growthSignal.signalAll()
            } finally {
                growthLock.unlock()
            }
        }

        private fun timeout(source: String) {
            val entered = ElapsedClock.nanos()
            val locked: Long
            val upstream = synchronized(this) {
                if (finished.get()) return
                locked = ElapsedClock.nanos()
                val producer = handle.getAndSet(null)
                finish(SpoolOutcome(false, file, SynthesisError.SYNTHESIS_FAILED, "合成超时", bytes, timedOut = true))
                producer
            }
            val finishedAt = ElapsedClock.nanos()
            upstream?.let { BackendScheduler.cancelAfterTimeout(it) }
            request.timing.add("late-ms", TimeUnit.NANOSECONDS.toMillis(entered - deadline))
            request.timing.add("lock-ms", TimeUnit.NANOSECONDS.toMillis(locked - entered))
            request.timing.add("finish-ms", TimeUnit.NANOSECONDS.toMillis(finishedAt - locked))
            request.timing.failure("spool-deadline · $source")
        }

        /** 取消时由 cancel() 调用：立即结束等待，绝不重试。 */
        @Synchronized
        fun abort() {
            finish(SpoolOutcome(false, file, SynthesisError.CANCELLED, "已取消", bytes))
        }

        fun await(): SpoolOutcome {
            try {
                if (!done.await(remainingNanos(), TimeUnit.NANOSECONDS)) {
                    timeout("completion")
                }
            } catch (interrupted: InterruptedException) {
                cancel()
                Thread.currentThread().interrupt()
            }
            return outcome ?: SpoolOutcome(false, file, SynthesisError.SYNTHESIS_FAILED, "合成未完成", bytes)
        }

        override fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int) {
            var cancelProducer = false
            synchronized(this) {
                if (finished.get() || job.cancelled.get() || closed.get() || stream != null) return
                if (sampleRateHz != SAMPLE_RATE_HZ || audioFormat != AudioFormat.ENCODING_PCM_16BIT || channelCount != 1) {
                    finish(
                        SpoolOutcome(
                            false,
                            file,
                            SynthesisError.UNSUPPORTED_AUDIO,
                            "引擎返回了不支持的音频格式：${sampleRateHz}Hz/${audioFormat}/${channelCount}",
                            0L,
                        ),
                    )
                    cancelProducer = true
                    return@synchronized
                }
                val opened = runCatching { FileOutputStream(file) }.getOrNull()
                if (opened == null) {
                    finish(SpoolOutcome(false, file, SynthesisError.SYNTHESIS_FAILED, "无法创建音频暂存文件", 0L))
                    cancelProducer = true
                    return@synchronized
                }
                stream = opened
            }
            if (cancelProducer) handle.getAndSet(null)?.cancel()
        }

        override fun onAudio(pcm: ByteArray, offset: Int, length: Int) {
            if (remainingNanos() <= 0) { timeout("late-pcm"); return }
            var cancelProducer = false
            var grew = false
            synchronized(this) {
                if (finished.get() || length <= 0) return
                try {
                    app.noveltts.engine.api.AudioBudget.check(bytes, length.toLong(), app.noveltts.engine.api.AudioBudget.SPOOL, "单段音频")
                } catch (error: app.noveltts.engine.api.ResourceLimitException) {
                    finish(SpoolOutcome(false, file, SynthesisError.RESOURCE_LIMIT, error.message, bytes))
                    cancelProducer = true
                    return@synchronized
                }
                val output = stream ?: return
                runCatching { output.write(pcm, offset, length) }
                    .onSuccess {
                        val now = ElapsedClock.nanos()
                        lastGrowthNanos?.let { maxGrowthGapNanos = maxOf(maxGrowthGapNanos, now - it) }
                        lastGrowthNanos = now
                        bytes += length
                        ready.countDown()
                        grew = true
                    }
                    .onFailure {
                        finish(SpoolOutcome(false, file, SynthesisError.SYNTHESIS_FAILED, it.message ?: "写入音频暂存文件失败", bytes))
                        cancelProducer = true
                    }
            }
            if (grew) signalGrowth()
            if (cancelProducer) handle.getAndSet(null)?.cancel()
        }

        override fun onComplete() {
            if (remainingNanos() <= 0) { timeout("late-complete"); return }
            synchronized(this) {
                if (job.cancelled.get() || closed.get()) {
                    finish(SpoolOutcome(false, file, SynthesisError.CANCELLED, "已取消", bytes))
                    return
                }
                if (bytes <= 0L) {
                    finish(SpoolOutcome(false, file, SynthesisError.NO_AUDIO, "引擎没有返回音频", 0L))
                    return
                }
                finish(SpoolOutcome(true, file, 0, null, bytes))
            }
        }

        @Synchronized
        override fun onError(code: Int, message: String?) {
            finish(SpoolOutcome(false, file, code, message, bytes))
        }

        @Synchronized
        private fun finish(result: SpoolOutcome) {
            if (!finished.compareAndSet(false, true)) return
            val tailMs = lastGrowthNanos?.let { (ElapsedClock.nanos() - it) / 1_000_000L }
            val gapMs = maxGrowthGapNanos / 1_000_000L
            if (result.timedOut) {
                request.timing.add("pcm-bytes", bytes)
                request.timing.add("gap-ms", gapMs)
                tailMs?.let { request.timing.add("tail-ms", it) }
            }
            closeQuietly()
            outcome = result
            timer?.cancel(false)
            ready.countDown()
            done.countDown()
            signalGrowth()
            if (tailMs != null && DiagnosticsLog.verbosity() == LogVerbosity.VERBOSE) {
                DiagnosticsLog.key(Category.ENGINE, "请求 ${request.requestId} · ${request.segmentId} · pcm-progress",
                    "bytes=$bytes gap-ms=$gapMs tail-ms=$tailMs code=${result.code}")
            }
        }

        private fun closeQuietly() {
            runCatching { stream?.close() }
            stream = null
        }
    }

    private data class SpoolOutcome(
        val ok: Boolean,
        val file: File,
        val code: Int,
        val message: String?,
        val bytes: Long,
        val timedOut: Boolean = false,
    )

    private fun buildRequest(job: Job, planned: PlannedSegment, voice: VoiceDescriptor): SynthesisRequest {
        val now = ElapsedClock.nanos()
        val deadline = job.limitDeadline(now + timeoutMillis(planned.segment.text.length, job.timeoutMs) * 1_000_000L)
        return SynthesisRequest(
            text = planned.segment.text,
            voiceId = voice.systemName,
            rate = app.noveltts.engine.api.SynthesisParameters.rate(job.rate * voice.defaultSpeed * planned.segment.speechRate),
            pitch = app.noveltts.engine.api.SynthesisParameters.pitch(job.pitch * voice.defaultPitch * planned.segment.speechPitch),
            volume = app.noveltts.engine.api.SynthesisParameters.volume(job.volume * voice.defaultVolume * planned.segment.speechVolume),
            options = job.options,
            requestId = job.requestId,
            segmentId = planned.segment.id,
            deadlineNanos = deadline,
        ).also { it.timing.add("budget-ms", TimeUnit.NANOSECONDS.toMillis(deadline - now)) }
    }

    /** 统一的终止路径：取消或已失败时不再回调，保证 listener 只收到一次 onError。 */
    private fun failJob(job: Job, index: Int, code: Int, message: String?) {
        if (job.cancelled.get() || !job.failed.compareAndSet(false, true)) return
        DiagnosticsLog.error(Category.SPEECH, "请求 ${job.requestId} · ${job.segments.getOrNull(index)?.segment?.id} 合成失败 [${code}]", message?.take(200))
        // 预取线程可能正等着下一段的引擎结果：先 abort 再 cancel，顺序同超时路径。
        job.attempts.forEach { it.cancel() }
        job.listener.onError(code, message)
    }

    private class Job(
        val segments: List<PlannedSegment>,
        val rate: Float,
        val pitch: Float,
        val volume: Float,
        val listener: SynthesisListener,
        val progress: SegmentProgressListener?,
        val spoolDir: File,
        val playback: SegmentPlaybackListener?,
        val retryPolicy: RetryPolicy,
        val silenceMs: Int,
        val timeoutMs: Long,
        val options: app.noveltts.engine.api.EngineRequestOptions?,
        val cacheEnabled: Boolean,
        val revisions: Map<String, String>,
        val requestId: String,
        /** 当前段回放期间提前准备下一段。 */
        val lookahead: Boolean,
        private val requestDeadlineNanos: Long?,
        /** 是否对流式后端提前返回 Growing；整句缓冲型入口关闭后允许中途断流重试。 */
        val incrementalDelivery: Boolean = true,
        val systemTts: Boolean,
    ) {
        private val createdAt = ElapsedClock.nanos()
        fun elapsedMs(): Long = (ElapsedClock.nanos() - createdAt) / 1_000_000
        fun expired() = requestDeadlineNanos != null && ElapsedClock.nanos() - requestDeadlineNanos >= 0L
        fun canWaitForRetry(delayMs: Long) = incrementalDelivery || requestDeadlineNanos == null ||
            requestDeadlineNanos - ElapsedClock.nanos() > TimeUnit.MILLISECONDS.toNanos(delayMs)
        fun shouldUseShortEdgeFirstFrame(voice: VoiceDescriptor, attempt: Int): Boolean =
            (systemTts || (!incrementalDelivery && requestDeadlineNanos != null)) &&
                !voice.requiresAccount && !voice.draftPreview &&
                app.noveltts.data.voicepack.SupportedOriginalEngines.isEdgeCompatible(voice.engineCode) &&
                retryPolicy.shouldRetry(SynthesisError.NETWORK_FAILED, attempt)
        fun canResumeEdgeStream(voice: VoiceDescriptor, completedAttempts: Int, code: Int): Boolean =
            incrementalDelivery && !voice.requiresAccount &&
                app.noveltts.data.voicepack.SupportedOriginalEngines.isEdgeCompatible(voice.engineCode) &&
                !isFatal(code) &&
                retryPolicy.shouldRetry(code, completedAttempts)
        fun limitDeadline(deadline: Long) =
            if (requestDeadlineNanos != null && deadline - requestDeadlineNanos > 0L) requestDeadlineNanos else deadline
        val cancelled = AtomicBoolean(false)
        val started = AtomicBoolean(false)
        val failed = AtomicBoolean(false)
        val completed = AtomicBoolean(false)
        val attempts = java.util.concurrent.ConcurrentHashMap.newKeySet<SpoolAttempt>()
    }

    private companion object {
        const val SAMPLE_RATE_HZ = 24_000
        const val SPOOL_CHUNK_BYTES = 4 * 1024
        const val MAX_STANDBY_VOICES = 2
        const val MAX_READY_BATCHES = 8 // 限制一次提前打开的文件描述符数量
        const val DEFAULT_SILENCE_MS = 80
        const val MAX_SILENCE_MS = 2_000
        const val DEFAULT_REQUEST_TIMEOUT_SEC = 60
        const val BYTES_PER_FRAME = 2L
        const val MB = 1024L * 1024L
    }
}
