package app.noveltts.engine.online

import android.content.Context
import android.media.AudioFormat
import app.noveltts.data.online.KeySelectionResult
import app.noveltts.data.online.KeySelectionStrategy
import app.noveltts.data.online.OnlineBudgetGuard
import app.noveltts.data.online.OnlineServiceStore
import app.noveltts.data.online.OnlineUsageStore
import app.noveltts.data.online.ServiceKeyScheduler
import app.noveltts.data.voicepack.OnlineAccounts
import app.noveltts.data.voicepack.OnlineConnection
import app.noveltts.data.voicepack.OnlinePack
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.EngineAdapter
import app.noveltts.engine.api.*
import app.noveltts.engine.edge.Mp3PcmDecoder
import okhttp3.*
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*

internal val onlineClient = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
    .retryOnConnectionFailure(false)
    .addNetworkInterceptor { chain ->
        val response = chain.proceed(chain.request())
        // OkHttp otherwise silently replays a 503 with Retry-After: 0, even for paid POSTs.
        if (response.code == 503 && response.header("Retry-After") == "0")
            response.newBuilder().removeHeader("Retry-After").build() else response
    }
    .callTimeout(30, TimeUnit.SECONDS).build()

/** Minimal incremental MP3 decoder contract so OnlineEngineAdapter stays testable on JVM without MediaCodec hardware. */
internal interface OnlineMp3Decoder : AutoCloseable {
    val emittedBytes: Long
    fun feed(chunk: ByteArray, offset: Int, length: Int)
    fun finish()
}

/** Multi-Key session boundary used by independent online services across all three entrypoints. */
internal interface KeyPoolSession {
    fun select(descriptor: VoiceDescriptor, excludedKeyIds: Set<String>, pendingChars: Int): KeySelectionResult
    fun allowFailover(descriptor: VoiceDescriptor): Boolean
    fun isSlotCurrent(descriptor: VoiceDescriptor, keyId: String, keyStamp: String): Boolean
    fun beginInFlight(serviceId: String, keyId: String, chars: Int)
    fun endInFlight(serviceId: String, keyId: String, chars: Int)
    fun reportSuccess(serviceId: String, keyId: String)
    fun reportRateLimited(serviceId: String, keyId: String, retryAfterSec: Long?)
    fun reportAuthFailed(serviceId: String, keyId: String, keyStamp: String)
    fun reportQuotaExhausted(serviceId: String, keyId: String, keyStamp: String)
    fun recordUsage(serviceId: String, keyId: String, chars: Int, tokens: Long)
}

internal class StoreKeyPoolSession(
    private val serviceStore: OnlineServiceStore,
    private val accounts: OnlineAccounts,
    private val usageStore: OnlineUsageStore,
    private val scheduler: ServiceKeyScheduler = ServiceKeyScheduler.shared,
) : KeyPoolSession {
    private fun loadService(serviceId: String) =
        runCatching { serviceStore.load().firstOrNull { it.id == serviceId } }.getOrNull()

    override fun select(descriptor: VoiceDescriptor, excludedKeyIds: Set<String>, pendingChars: Int): KeySelectionResult {
        val serviceId = descriptor.serviceId ?: return KeySelectionResult.Blocked("缺少在线服务标识", SynthesisError.SERVICE_ACCESS)
        val service = loadService(serviceId) ?: return KeySelectionResult.Blocked("在线服务已删除", SynthesisError.SERVICE_ACCESS)
        if (!descriptor.draftPreview && service.revision != descriptor.contentRevision) {
            return KeySelectionResult.Blocked("服务配置已变更，请重新开始朗读", 401)
        }
        val connection = descriptor.connection ?: service.connection()
        val usage = runCatching { usageStore.today(serviceId) }.getOrDefault(app.noveltts.data.online.ServiceDailyUsage())
        OnlineBudgetGuard.checkServiceTotalCaps(service, usage, pendingChars)?.let {
            return KeySelectionResult.Blocked(it, SynthesisError.SERVICE_ACCESS)
        }
        return scheduler.select(
            service = service,
            excludedKeyIds = excludedKeyIds,
            stampReader = { keyId -> accounts.slotStamp(serviceId, connection, keyId) },
            secretReader = { keyId -> accounts.readSlot(serviceId, connection, keyId) },
            budgetChecker = { slot, secret ->
                OnlineBudgetGuard.checkBeforeSynthesis(
                    service = service,
                    usage = usage,
                    key = secret,
                    keySlot = slot,
                    pendingChars = pendingChars,
                )
            },
        )
    }

    override fun allowFailover(descriptor: VoiceDescriptor): Boolean {
        val serviceId = descriptor.serviceId ?: return false
        val service = loadService(serviceId) ?: return false
        return service.keyStrategy != KeySelectionStrategy.FIXED && service.effectiveKeySlots.size > 1
    }

    override fun isSlotCurrent(descriptor: VoiceDescriptor, keyId: String, keyStamp: String): Boolean {
        val serviceId = descriptor.serviceId ?: return false
        val connection = descriptor.connection ?: return false
        if (descriptor.draftPreview) {
            return accounts.slotStamp(serviceId, connection, keyId) == keyStamp
        }
        return accounts.isSlotCurrent(serviceId, descriptor.contentRevision, connection, keyId, keyStamp)
    }

    override fun beginInFlight(serviceId: String, keyId: String, chars: Int) =
        OnlineBudgetGuard.beginInFlight(serviceId, keyId, chars)

    override fun endInFlight(serviceId: String, keyId: String, chars: Int) =
        OnlineBudgetGuard.endInFlight(serviceId, keyId, chars)

    override fun reportSuccess(serviceId: String, keyId: String) =
        scheduler.reportSuccess(serviceId, keyId)

    override fun reportRateLimited(serviceId: String, keyId: String, retryAfterSec: Long?) =
        scheduler.reportRateLimited(serviceId, keyId, retryAfterSec)

    override fun reportAuthFailed(serviceId: String, keyId: String, keyStamp: String) =
        scheduler.reportAuthFailed(serviceId, keyId, keyStamp)

    override fun reportQuotaExhausted(serviceId: String, keyId: String, keyStamp: String) =
        scheduler.reportQuotaExhausted(serviceId, keyId, keyStamp)

    override fun recordUsage(serviceId: String, keyId: String, chars: Int, tokens: Long) {
        runCatching { usageStore.record(serviceId, chars, tokens, keyId = keyId) }.onFailure {
            DiagnosticsLog.warn(Category.STORAGE, "在线用量记录失败", it.javaClass.simpleName)
        }
    }
}

internal class OnlineEngineAdapter(
    override val engineCode: String,
    private val client: OkHttpClient,
    private val credential: (VoiceDescriptor) -> String?,
    private val accountCurrent: (VoiceDescriptor) -> Boolean,
    private val renew: (VoiceDescriptor, String) -> String? = { _, _ -> null },
    private val report: (VoiceDescriptor, Int) -> Unit = { _, _ -> },
    private val baiduClientId: () -> String = { error("缺少百度客户端标识") },
    private val budgetCheck: (VoiceDescriptor, String?) -> String? = { _, _ -> null },
    private val usageRecord: (VoiceDescriptor, Int, Long) -> Unit = { _, _, _ -> },
    private val mp3DecoderFactory: (Float, Long?, () -> Boolean, (ByteArray) -> Unit) -> OnlineMp3Decoder = ::defaultMp3Decoder,
    private val keyPool: KeyPoolSession? = null,
) : EngineAdapter {
    constructor(context: Context, engineCode: String) : this(
        appContext = context.applicationContext,
        engineCode = engineCode,
        accounts = OnlineAccounts(context.applicationContext),
        serviceStore = OnlineServiceStore(context.applicationContext),
        usageStore = OnlineUsageStore(context.applicationContext),
    )

    private constructor(
        appContext: Context,
        engineCode: String,
        accounts: OnlineAccounts,
        serviceStore: OnlineServiceStore,
        usageStore: OnlineUsageStore,
    ) : this(
        engineCode = engineCode,
        client = onlineClient,
        credential = accounts::credential,
        accountCurrent = accounts::current,
        renew = accounts::renew,
        report = { voice, status ->
            if (app.noveltts.data.voicepack.OnlineVoiceAccess.record(voice, status)) {
                app.noveltts.data.voicepack.VoicePackEvents.notifyChanged(appContext)
            }
        },
        baiduClientId = { BaiduSpeech.installationId(appContext) },
        budgetCheck = { voice, secret ->
            val serviceId = voice.serviceId
            if (serviceId == null) null
            else runCatching {
                val service = serviceStore.load().firstOrNull { it.id == serviceId }
                if (service == null) null
                else OnlineBudgetGuard.checkBeforeSynthesis(service, usageStore.today(serviceId), secret)
            }.onFailure {
                DiagnosticsLog.warn(Category.ENGINE, "在线预算检查失败", it.javaClass.simpleName)
            }.getOrNull()
        },
        usageRecord = { voice, chars, tokens ->
            voice.serviceId?.let { id ->
                runCatching { usageStore.record(id, chars, tokens) }.onFailure {
                    DiagnosticsLog.warn(Category.STORAGE, "在线用量记录失败", it.javaClass.simpleName)
                }
            }
        },
        keyPool = StoreKeyPoolSession(serviceStore, accounts, usageStore),
    )

    private class StreamFailure(val code: Int, message: String) : IOException(message)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = mutableSetOf<SynthesisHandle>()
    @Volatile private var closed = false
    override fun isAvailable() = !closed

    override fun synthesize(descriptor: VoiceDescriptor, request: SynthesisRequest, listener: SynthesisListener): SynthesisHandle {
        val cfg = requireNotNull(descriptor.connection)
        val timingPrefix = if (cfg.auth == "mimo-key") "mimo" else "online"
        val done = AtomicBoolean(false)
        val current = AtomicReference<Call?>()
        fun fail(code: Int, message: String) {
            if (done.compareAndSet(false, true) && !closed) {
                if (code == SynthesisError.CANCELLED) {
                    request.timing.mark("$timingPrefix-cancelled", key = true)
                } else {
                    request.timing.failure("$timingPrefix-error-$code")
                }
                listener.onError(code, message)
            }
        }
        val handle = object : SynthesisHandle {
            override fun cancel() {
                fail(SynthesisError.CANCELLED, "已取消")
                current.get()?.cancel()
            }
        }
        synchronized(active) {
            check(!closed) { "后端已关闭" }
            active.add(handle)
        }
        scope.launch {
            fun checkActive() {
                if (done.get() || closed) throw IOException("已取消")
                if (request.remainingTimeoutMillis() == 0L) throw SocketTimeoutException("请求超时")
            }
            fun execute(http: Request): Response {
                checkActive()
                val remaining = request.remainingTimeoutMillis() ?: ((cfg.timeoutSec ?: request.options?.timeoutSec ?: 30) * 1000L)
                val timeout = (cfg.timeoutSec?.let { minOf(remaining, it * 1000L) } ?: remaining).coerceAtLeast(1L)
                val requestClient = client.newBuilder().apply {
                    // Always apply effective timeout so non-MiMo packs aren't capped at OkHttp's 10s default readTimeout.
                    readTimeout(timeout, TimeUnit.MILLISECONDS)
                    writeTimeout(timeout, TimeUnit.MILLISECONDS)
                    callTimeout(timeout, TimeUnit.MILLISECONDS)
                    eventListener(OnlineNetworkTiming(request.timing, timingPrefix))
                }.build()
                request.timing.enter("$timingPrefix-http")
                val call = requestClient.newCall(http)
                call.timeout().timeout(timeout, TimeUnit.MILLISECONDS)
                current.set(call)
                checkActive()
                return call.execute()
            }
            var activeSlotId: String? = null
            var activeSlotStamp: String? = null
            fun credentialStillCurrent(): Boolean {
                val pool = keyPool
                val slotId = activeSlotId
                val slotStamp = activeSlotStamp
                return if (pool != null && slotId != null && slotStamp != null) {
                    pool.isSlotCurrent(descriptor, slotId, slotStamp)
                } else {
                    accountCurrent(descriptor)
                }
            }
            fun deliver(pcm: ByteArray) {
                checkActive()
                if (!credentialStillCurrent()) { fail(401, "账号已变更"); return }
                if (done.compareAndSet(false, true)) {
                    request.timing.mark("$timingPrefix-first-pcm")
                    if (!request.voiceCheck && !descriptor.draftPreview) report(descriptor, 200)
                    listener.onStart(24_000, AudioFormat.ENCODING_PCM_16BIT, 1)
                    listener.onAudio(pcm, 0, pcm.size)
                    listener.onComplete()
                }
            }
            fun openStreamSink(localRate: Float, volumeGain: Float = 1f): Pair<PcmSpeedProcessor.Stream, () -> Unit> {
                var started = false
                val processor = PcmSpeedProcessor.Stream(localRate, volumeGain, ::checkActive) { pcm ->
                    checkActive()
                    if (!credentialStillCurrent()) throw StreamFailure(401, "账号已变更")
                    if (!started) {
                        started = true
                        request.timing.mark("$timingPrefix-first-pcm")
                        listener.onStart(24_000, AudioFormat.ENCODING_PCM_16BIT, 1)
                    }
                    checkActive()
                    if (cfg.auth == "mimo-key") request.timing.mark("mimo-output-first")
                    listener.onAudio(pcm, 0, pcm.size)
                }
                val complete = {
                    processor.finish()
                    checkActive()
                    if (!credentialStillCurrent()) throw StreamFailure(401, "账号已变更")
                    if (!started) throw StreamFailure(SynthesisError.UNSUPPORTED_AUDIO, "在线音频未产生有效 PCM")
                    if (done.compareAndSet(false, true)) {
                        request.timing.enter("$timingPrefix-complete")
                        if (!request.voiceCheck && !descriptor.draftPreview) report(descriptor, 200)
                        listener.onComplete()
                    }
                }
                return processor to complete
            }
            try {
                checkActive()
                if (cfg.auth == "mimo-key") {
                    request.timing.enter("mimo-credential")
                }
                val pool = keyPool
                val serviceId = descriptor.serviceId
                if (pool != null && cfg.auth == "mimo-key" && serviceId != null) {
                    val triedKeys = LinkedHashSet<String>()
                    var failoversUsed = 0
                    while (!done.get() && !closed) {
                        checkActive()
                        request.timing.enter("mimo-budget-check")
                        val selection = pool.select(descriptor, triedKeys, request.text.length)
                        request.timing.mark("mimo-budget-done")
                        if (selection is KeySelectionResult.Blocked) {
                            if (selection.code == 401 && !descriptor.draftPreview && accountCurrent(descriptor)) {
                                report(descriptor, 401)
                            }
                            fail(selection.code, selection.reason)
                            break
                        }
                        val picked = selection as KeySelectionResult.Selected
                        triedKeys += picked.slot.id
                        activeSlotId = picked.slot.id
                        activeSlotStamp = picked.stamp
                        pool.beginInFlight(serviceId, picked.slot.id, request.text.length)
                        var switchToNextKey = false
                        try {
                            val http = OnlineRequests.synthesis(
                                cfg, picked.secret, descriptor.providerVoiceId, descriptor.localeTag,
                                request, descriptor.style, descriptor.speechInstruction,
                            )
                            execute(http).use { response ->
                                if (!response.isSuccessful) {
                                    when (response.code) {
                                        401 -> pool.reportAuthFailed(serviceId, picked.slot.id, picked.stamp)
                                        402 -> pool.reportQuotaExhausted(serviceId, picked.slot.id, picked.stamp)
                                        429 -> {
                                            val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()
                                            pool.reportRateLimited(serviceId, picked.slot.id, retryAfter)
                                        }
                                    }
                                    val preBillingReject = response.code in setOf(401, 402, 429)
                                    if (preBillingReject && pool.allowFailover(descriptor) && failoversUsed < ServiceKeyScheduler.MAX_PRE_BILLING_FAILOVER) {
                                        failoversUsed++
                                        switchToNextKey = true
                                        return@use
                                    }
                                    if (!done.get() && (!request.voiceCheck || response.code == 401) && !descriptor.draftPreview && credentialStillCurrent()) {
                                        report(descriptor, response.code)
                                    }
                                    fail(response.code, httpStatus(response.code))
                                    return@use
                                }
                                val body = response.body ?: throw IOException()
                                if (MimoSpeech.supportsStreaming(cfg)) {
                                    if (body.contentType()?.subtype != "event-stream") {
                                        throw MimoSpeech.Failure(SynthesisError.UNSUPPORTED_AUDIO, "MiMo 未返回流式音频")
                                    }
                                    val (processor, complete) = openStreamSink(localRate = request.rate, volumeGain = request.volume)
                                    val tokens = MimoStream.decode(body, request.timing, ::checkActive) { pcm ->
                                        request.timing.enter("mimo-speed")
                                        processor.append(pcm)
                                    }
                                    request.timing.enter("mimo-speed-finish")
                                    pool.reportSuccess(serviceId, picked.slot.id)
                                    pool.recordUsage(serviceId, picked.slot.id, request.text.length, tokens)
                                    complete()
                                    return@use
                                }
                                request.timing.enter("mimo-full-decode")
                                val decoded = MimoSpeech.decodeWithUsage(body, request.volume, ::checkActive, request.timing)
                                request.timing.enter("mimo-speed")
                                val processed = PcmSpeedProcessor.process(decoded.pcm, request.rate, 1f, ::checkActive)
                                pool.reportSuccess(serviceId, picked.slot.id)
                                pool.recordUsage(serviceId, picked.slot.id, request.text.length, decoded.totalTokens)
                                deliver(processed)
                            }
                        } catch (e: MimoSpeech.Failure) {
                            if (e.usageReported || e.reportedTokens > 0L) {
                                pool.recordUsage(serviceId, picked.slot.id, request.text.length, e.reportedTokens)
                            }
                            fail(e.code, e.message ?: "MiMo 合成失败")
                            break
                        } finally {
                            pool.endInFlight(serviceId, picked.slot.id, request.text.length)
                        }
                        if (!switchToNextKey) break
                    }
                    return@launch
                }
                var secret = if (cfg.auth == "none") null else credential(descriptor)
                var refreshed = false
                while (!done.get() && !closed) {
                    checkActive()
                    if (cfg.auth != "none" && (secret == null || !accountCurrent(descriptor))) {
                        fail(401, "账号已变更或需要重新连接")
                        break
                    }
                    if (cfg.auth == "mimo-key") request.timing.enter("mimo-budget-check")
                    val blocked = budgetCheck(descriptor, secret)
                    if (cfg.auth == "mimo-key") request.timing.mark("mimo-budget-done")
                    if (blocked != null) {
                        fail(SynthesisError.SERVICE_ACCESS, blocked)
                        break
                    }
                    if (cfg.auth == "baidu-token") {
                        val (processor, complete) = openStreamSink(localRate = 1f)
                        BaiduSpeech.synthesizeStream(cfg.origin + cfg.path, requireNotNull(secret), baiduClientId(),
                            descriptor.providerVoiceId, request, execute = { http ->
                                checkActive()
                                if (!accountCurrent(descriptor)) throw BaiduSpeech.Failure(401, "账号已变更")
                                execute(http)
                            }, checkActive = ::checkActive) { pcm ->
                            processor.append(pcm)
                        }
                        complete()
                        break
                    }
                    if (engineCode == OnlinePack.HUOSHAN) {
                        val (processor, complete) = openStreamSink(localRate = request.rate)
                        var totalNormalizedBytes = 0L
                        var failedHttp = false
                        for (part in HuoshanSpeech.chunks(request.text)) {
                            checkActive()
                            val http = HuoshanSpeech.request(
                                cfg.origin, cfg.path, descriptor.providerVoiceId, descriptor.localeTag, part,
                            )
                            execute(http).use { response ->
                                if (!response.isSuccessful) {
                                    if (!done.get() && (!request.voiceCheck || response.code == 401) &&
                                        !descriptor.draftPreview && accountCurrent(descriptor)
                                    ) report(descriptor, response.code)
                                    fail(response.code, httpStatus(response.code))
                                    failedHttp = true
                                    return@use
                                }
                                val body = response.body ?: throw IOException()
                                AudioBudget.check(0, body.contentLength().coerceAtLeast(0), AudioBudget.COMPRESSED, "在线音频")
                                val audio = HuoshanSpeech.decodeAudio(HuoshanSpeech.readBody(body, ::checkActive))
                                // 服务不接受语速/音调参数：多段共用单个本地变速流增量交付，音调由服务固定。
                                val emitPcm: (ByteArray) -> Unit = { pcm ->
                                    AudioBudget.check(totalNormalizedBytes, pcm.size.toLong(), AudioBudget.NORMALIZED_PCM, "火山合成")
                                    totalNormalizedBytes += pcm.size
                                    processor.append(pcm)
                                }
                                when (audio.format) {
                                    HuoshanSpeech.AudioFormat.WAV -> {
                                        val wavStream = OnlineWav.Stream(request.volume, ::checkActive, emitPcm)
                                        try {
                                            wavStream.feed(audio.bytes, 0, audio.bytes.size)
                                            wavStream.finish()
                                        } catch (_: IllegalArgumentException) {
                                            throw HuoshanSpeech.Failure(SynthesisError.UNSUPPORTED_AUDIO, "火山语音返回了不支持的音频格式")
                                        }
                                    }
                                    HuoshanSpeech.AudioFormat.MP3 -> {
                                        decodeMp3Bytes(
                                            audio.bytes,
                                            request.volume,
                                            request.deadlineNanos,
                                            { done.get() || closed },
                                            ::checkActive,
                                            emitPcm,
                                        )
                                    }
                                }
                            }
                            if (failedHttp) break
                        }
                        if (!failedHttp) complete()
                        break
                    }
                    val http = OnlineRequests.synthesis(cfg, secret, descriptor.providerVoiceId, descriptor.localeTag, request, descriptor.style,
                        descriptor.speechInstruction)
                    var retryAuth = false
                    execute(http).use { response ->
                        if (response.code == 401 && cfg.auth == "device-code" && !refreshed) {
                            retryAuth = true
                            return@use
                        }
                        if (!response.isSuccessful) {
                            if (!done.get() && (!request.voiceCheck || response.code == 401) && !descriptor.draftPreview && accountCurrent(descriptor)) report(descriptor, response.code)
                            fail(response.code, httpStatus(response.code))
                            return@use
                        }
                        val body = response.body ?: throw IOException()
                        if (cfg.auth == "mimo-key") {
                            if (MimoSpeech.supportsStreaming(cfg)) {
                                if (body.contentType()?.subtype != "event-stream")
                                    throw MimoSpeech.Failure(SynthesisError.UNSUPPORTED_AUDIO, "MiMo 未返回流式音频")
                                val (processor, complete) = openStreamSink(localRate = request.rate, volumeGain = request.volume)
                                val tokens = MimoStream.decode(body, request.timing, ::checkActive) { pcm ->
                                    request.timing.enter("mimo-speed")
                                    processor.append(pcm)
                                }
                                request.timing.enter("mimo-speed-finish")
                                usageRecord(descriptor, request.text.length, tokens)
                                complete()
                                return@use
                            }
                            request.timing.enter("mimo-full-decode")
                            val decoded = MimoSpeech.decodeWithUsage(body, request.volume, ::checkActive, request.timing)
                            // Only time-scale speech rate locally; keep native pitch to avoid formant distortion.
                            request.timing.enter("mimo-speed")
                            val processed = PcmSpeedProcessor.process(decoded.pcm, request.rate, 1f, ::checkActive)
                            usageRecord(descriptor, request.text.length, decoded.totalTokens)
                            deliver(processed)
                            return@use
                        }
                        AudioBudget.check(0, body.contentLength().coerceAtLeast(0), AudioBudget.COMPRESSED, "在线音频")
                        val gain = if ("{volume}" in cfg.fields.values) 1f else request.volume
                        val localRate = if (cfg.auth == "azure-key" || "{rate}" in cfg.fields.values) 1f else request.rate
                        val (processor, complete) = openStreamSink(localRate = localRate)
                        if (cfg.format == "wav") {
                            streamWavResponse(body, gain, ::checkActive, request.timing, timingPrefix) { pcm ->
                                processor.append(pcm)
                            }
                        } else {
                            streamMp3Response(body, gain, request.deadlineNanos, { done.get() || closed }, ::checkActive, request.timing, timingPrefix) { pcm ->
                                processor.append(pcm)
                            }
                        }
                        complete()
                    }
                    if (!retryAuth) break
                    checkActive()
                    secret = renew(descriptor, requireNotNull(secret))
                    if (secret == null && !descriptor.draftPreview && accountCurrent(descriptor)) report(descriptor, 401)
                    refreshed = true
                }
            } catch (e: StreamFailure) { fail(e.code, e.message ?: "在线音频合成失败") }
            catch (e: MimoSpeech.Failure) {
                if (e.usageReported || e.reportedTokens > 0L) {
                    usageRecord(descriptor, request.text.length, e.reportedTokens)
                }
                fail(e.code, e.message ?: "MiMo 合成失败")
            }
            catch (e: BaiduSpeech.Failure) {
                if (!done.get() && (!request.voiceCheck || e.status == 401) && !descriptor.draftPreview && accountCurrent(descriptor)) report(descriptor, e.status)
                fail(e.status, e.message ?: "百度合成失败")
            } catch (e: HuoshanSpeech.Failure) {
                fail(e.code, e.message ?: "火山语音合成失败")
            } catch (e: ResourceLimitException) { fail(SynthesisError.RESOURCE_LIMIT, "在线音频超过资源上限") }
            catch (e: OutOfMemoryError) { fail(SynthesisError.RESOURCE_LIMIT, "在线音频内存不足") }
            catch (e: Exception) {
                if (!done.get()) request.timing.failure("$timingPrefix-exception-${e.javaClass.simpleName}")
                val message = when (e) {
                    is java.net.SocketTimeoutException, is java.io.InterruptedIOException -> "在线语音请求超时，请检查网络或调大超时时间"
                    is java.net.UnknownHostException, is java.net.ConnectException, is javax.net.ssl.SSLException -> "无法连接在线语音服务，请检查网络或服务地址"
                    is org.json.JSONException, is IllegalArgumentException -> "在线语音响应格式无效"
                    is IOException -> "在线语音网络传输中断"
                    else -> e.message?.take(120) ?: "在线语音合成失败"
                }
                fail(SynthesisError.NETWORK_FAILED, message)
            }
            finally {
                current.set(null)
                synchronized(active) { active.remove(handle) }
            }
        }
        return handle
    }

    private fun streamWavResponse(
        body: ResponseBody,
        gain: Float,
        checkActive: () -> Unit,
        timing: app.noveltts.engine.RequestTiming,
        prefix: String,
        onPcm: (ByteArray) -> Unit,
    ) {
        val wavStream = OnlineWav.Stream(gain, checkActive, onPcm)
        val buffer = ByteArray(8192)
        var count = 0L
        var firstChunk = false
        body.byteStream().use { input ->
            while (true) {
                checkActive()
                val n = input.read(buffer)
                if (n < 0) break
                if (n == 0) throw IOException()
                if (!firstChunk) {
                    firstChunk = true
                    timing.mark("$prefix-body-first")
                }
                AudioBudget.check(count, n.toLong(), AudioBudget.COMPRESSED, "在线音频")
                count += n
                try {
                    wavStream.feed(buffer, 0, n)
                } catch (e: IllegalArgumentException) {
                    throw StreamFailure(SynthesisError.UNSUPPORTED_AUDIO, "不支持的音频内容")
                }
            }
        }
        try {
            wavStream.finish()
        } catch (e: IllegalArgumentException) {
            throw StreamFailure(SynthesisError.UNSUPPORTED_AUDIO, "不支持的音频内容")
        }
    }

    private fun streamMp3Response(
        body: ResponseBody,
        gain: Float,
        deadlineNanos: Long?,
        cancelled: () -> Boolean,
        checkActive: () -> Unit,
        timing: app.noveltts.engine.RequestTiming,
        prefix: String,
        onPcm: (ByteArray) -> Unit,
    ) {
        val buffer = ByteArray(8192)
        var count = 0L
        var firstChunk = false
        mp3DecoderFactory(gain, deadlineNanos, cancelled, onPcm).use { decoder ->
            body.byteStream().use { input ->
                while (true) {
                    checkActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (n == 0) throw IOException()
                    if (!firstChunk) {
                        firstChunk = true
                        timing.mark("$prefix-body-first")
                    }
                    AudioBudget.check(count, n.toLong(), AudioBudget.COMPRESSED, "在线音频")
                    count += n
                    try {
                        decoder.feed(buffer, 0, n)
                    } catch (e: ResourceLimitException) {
                        throw e
                    } catch (e: StreamFailure) {
                        throw e
                    } catch (e: android.media.MediaCodec.CodecException) {
                        checkActive()
                        throw StreamFailure(SynthesisError.UNSUPPORTED_AUDIO, "设备无法解码本次 MP3")
                    } catch (e: IOException) {
                        checkActive()
                        throw StreamFailure(SynthesisError.UNSUPPORTED_AUDIO, "在线 MP3 无法解码")
                    } catch (e: IllegalArgumentException) {
                        checkActive()
                        throw StreamFailure(SynthesisError.UNSUPPORTED_AUDIO, "不支持的音频内容")
                    }
                }
            }
            try {
                decoder.finish()
            } catch (e: ResourceLimitException) {
                throw e
            } catch (e: StreamFailure) {
                throw e
            } catch (e: android.media.MediaCodec.CodecException) {
                checkActive()
                throw StreamFailure(SynthesisError.UNSUPPORTED_AUDIO, "设备无法解码本次 MP3")
            } catch (e: IOException) {
                checkActive()
                throw StreamFailure(SynthesisError.UNSUPPORTED_AUDIO, "在线 MP3 无法解码")
            } catch (e: IllegalArgumentException) {
                checkActive()
                throw StreamFailure(SynthesisError.UNSUPPORTED_AUDIO, "不支持的音频内容")
            }
            if (decoder.emittedBytes <= 0L) {
                checkActive()
                throw StreamFailure(SynthesisError.UNSUPPORTED_AUDIO, "在线 MP3 无法解码")
            }
        }
    }

    private fun decodeMp3Bytes(
        bytes: ByteArray,
        gain: Float,
        deadlineNanos: Long?,
        cancelled: () -> Boolean,
        checkActive: () -> Unit,
        onPcm: (ByteArray) -> Unit,
    ) {
        mp3DecoderFactory(gain, deadlineNanos, cancelled, onPcm).use { decoder ->
            try {
                checkActive()
                decoder.feed(bytes, 0, bytes.size)
                decoder.finish()
            } catch (e: ResourceLimitException) {
                throw e
            } catch (e: StreamFailure) {
                throw e
            } catch (e: android.media.MediaCodec.CodecException) {
                checkActive()
                throw StreamFailure(SynthesisError.UNSUPPORTED_AUDIO, "设备无法解码本次 MP3")
            } catch (e: IOException) {
                checkActive()
                throw StreamFailure(SynthesisError.UNSUPPORTED_AUDIO, "在线 MP3 无法解码")
            } catch (e: IllegalArgumentException) {
                checkActive()
                throw StreamFailure(SynthesisError.UNSUPPORTED_AUDIO, "不支持的音频内容")
            }
            if (decoder.emittedBytes <= 0L) {
                checkActive()
                throw StreamFailure(SynthesisError.UNSUPPORTED_AUDIO, "在线 MP3 无法解码")
            }
        }
    }

    override fun shutdown() {
        val pending = synchronized(active) { closed = true; active.toList().also { active.clear() } }
        pending.forEach { it.cancel() }
        scope.cancel()
    }

    companion object {
        /** All non-MiMo online packs (WAV / MP3 / Baidu) and official streaming MiMo support incremental PCM delivery. */
        fun supportsStreaming(connection: OnlineConnection?): Boolean =
            connection != null && (connection.auth != "mimo-key" || MimoSpeech.supportsStreaming(connection))

        private fun defaultMp3Decoder(
            gain: Float,
            deadlineNanos: Long?,
            cancelled: () -> Boolean,
            onPcm: (ByteArray) -> Unit,
        ): OnlineMp3Decoder {
            val delegate = Mp3PcmDecoder.Stream(gain, deadlineNanos, cancelled, onPcm)
            return object : OnlineMp3Decoder {
                override val emittedBytes: Long get() = delegate.emittedBytes
                override fun feed(chunk: ByteArray, offset: Int, length: Int) = delegate.feed(chunk, offset, length)
                override fun finish() = delegate.finish()
                override fun close() = delegate.close()
            }
        }
    }
}

internal fun httpStatus(code: Int) = when (code) {
    401 -> "凭据无效或已过期，请重新连接"
    403 -> "服务拒绝当前账号或音色的访问权限"
    429 -> "服务已限流或配额用尽"
    in 300..399 -> "服务返回了未允许的重定向"
    else -> "在线服务返回 HTTP $code"
}
