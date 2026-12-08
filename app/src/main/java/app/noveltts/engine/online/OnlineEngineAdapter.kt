package app.noveltts.engine.online

import android.content.Context
import android.media.AudioFormat
import app.noveltts.data.online.OnlineBudgetGuard
import app.noveltts.data.online.OnlineServiceStore
import app.noveltts.data.online.OnlineUsageStore
import app.noveltts.data.voicepack.OnlineAccounts
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.EngineAdapter
import app.noveltts.engine.api.*
import app.noveltts.engine.edge.Mp3PcmDecoder
import okhttp3.*
import java.io.File
import java.io.IOException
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

internal class OnlineEngineAdapter(
    private val directory: File,
    override val engineCode: String,
    private val client: OkHttpClient,
    private val credential: (VoiceDescriptor) -> String?,
    private val accountCurrent: (VoiceDescriptor) -> Boolean,
    private val renew: (VoiceDescriptor, String) -> String? = { _, _ -> null },
    private val report: (VoiceDescriptor, Int) -> Unit = { _, _ -> },
    private val baiduClientId: () -> String = { error("缺少百度客户端标识") },
    private val budgetCheck: (VoiceDescriptor, String?) -> String? = { _, _ -> null },
    private val usageRecord: (VoiceDescriptor, Int, Long) -> Unit = { _, _, _ -> },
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
        directory = appContext.cacheDir,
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
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = mutableSetOf<SynthesisHandle>()
    @Volatile private var closed = false
    override fun isAvailable() = !closed

    override fun synthesize(descriptor: VoiceDescriptor, request: SynthesisRequest, listener: SynthesisListener): SynthesisHandle {
        val cfg = requireNotNull(descriptor.connection)
        val done = AtomicBoolean(false)
        val current = AtomicReference<Call?>()
        fun fail(code: Int, message: String) {
            if (done.compareAndSet(false, true) && !closed) {
                if (cfg.auth == "mimo-key") request.timing.failure("mimo-error-$code")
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
                if (done.get() || closed || request.remainingTimeoutMillis() == 0L) throw IOException()
            }
            fun execute(http: Request): Response {
                checkActive()
                val remaining = request.remainingTimeoutMillis() ?: ((cfg.timeoutSec ?: request.options?.timeoutSec ?: 30) * 1000L)
                val timeout = cfg.timeoutSec?.let { minOf(remaining, it * 1000L) } ?: remaining
                val requestClient = client.newBuilder().apply {
                    if (cfg.timeoutSec != null) {
                        readTimeout(timeout.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
                        writeTimeout(timeout.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
                    }
                    if (cfg.auth == "mimo-key") eventListener(MimoNetworkTiming(request.timing))
                }.build()
                if (cfg.auth == "mimo-key") request.timing.enter("mimo-http")
                val call = requestClient.newCall(http)
                call.timeout().timeout(timeout.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
                current.set(call)
                checkActive()
                return call.execute()
            }
            fun deliver(pcm: ByteArray) {
                checkActive()
                if (!accountCurrent(descriptor)) { fail(401, "账号已变更"); return }
                if (done.compareAndSet(false, true)) {
                    if (!request.voiceCheck) report(descriptor, 200)
                    listener.onStart(24_000, AudioFormat.ENCODING_PCM_16BIT, 1)
                    listener.onAudio(pcm, 0, pcm.size)
                    listener.onComplete()
                }
            }
            try {
                checkActive()
                if (cfg.auth == "mimo-key") request.timing.enter("mimo-credential")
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
                        val pcm = BaiduSpeech.synthesize(cfg.origin + cfg.path, requireNotNull(secret), baiduClientId(),
                            descriptor.providerVoiceId, request, execute = { http ->
                                checkActive()
                                if (!accountCurrent(descriptor)) throw BaiduSpeech.Failure(401, "账号已变更")
                                execute(http)
                            }, checkActive = ::checkActive)
                        deliver(pcm)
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
                            if (!done.get() && (!request.voiceCheck || response.code == 401) && accountCurrent(descriptor)) report(descriptor, response.code)
                            fail(response.code, httpStatus(response.code))
                            return@use
                        }
                        val body = response.body ?: throw IOException()
                        if (cfg.auth == "mimo-key") {
                            if (MimoSpeech.supportsStreaming(cfg)) {
                                if (body.contentType()?.subtype != "event-stream")
                                    throw MimoSpeech.Failure(SynthesisError.UNSUPPORTED_AUDIO, "MiMo 未返回流式音频")
                                var started = false
                                val processor = PcmSpeedProcessor.Stream(request.rate, request.volume, ::checkActive) { pcm ->
                                    checkActive()
                                    if (!accountCurrent(descriptor)) throw MimoSpeech.Failure(401, "账号已变更")
                                    if (!started) {
                                        started = true
                                        listener.onStart(24_000, AudioFormat.ENCODING_PCM_16BIT, 1)
                                    }
                                    checkActive()
                                    request.timing.mark("mimo-output-first")
                                    listener.onAudio(pcm, 0, pcm.size)
                                }
                                val tokens = MimoStream.decode(body, request.timing, ::checkActive) { pcm ->
                                    request.timing.enter("mimo-speed")
                                    processor.append(pcm)
                                }
                                request.timing.enter("mimo-speed-finish")
                                processor.finish()
                                checkActive()
                                if (!accountCurrent(descriptor)) throw MimoSpeech.Failure(401, "账号已变更")
                                usageRecord(descriptor, request.text.length, tokens)
                                if (done.compareAndSet(false, true)) {
                                    request.timing.enter("mimo-complete")
                                    if (!request.voiceCheck) report(descriptor, 200)
                                    listener.onComplete()
                                }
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
                        val rawPcm = try {
                            if (cfg.format == "wav") OnlineWav.decode(readAudio(body, AudioBudget.COMPRESSED, ::checkActive), gain, ::checkActive)
                            else {
                                val file = File.createTempFile("online-audio-", ".mp3", directory)
                                try {
                                    file.outputStream().use { out -> copyAudio(body.byteStream(), out, AudioBudget.COMPRESSED, ::checkActive) }
                                    try {
                                        Mp3PcmDecoder.decodeToPcm16(file, gain, request.deadlineNanos) { done.get() || closed }
                                    } catch (e: ResourceLimitException) {
                                        throw e
                                    } catch (e: IOException) {
                                        checkActive()
                                        fail(SynthesisError.UNSUPPORTED_AUDIO, "在线 MP3 无法解码")
                                        return@use
                                    } catch (e: android.media.MediaCodec.CodecException) {
                                        checkActive()
                                        fail(SynthesisError.UNSUPPORTED_AUDIO, "设备无法解码本次 MP3")
                                        return@use
                                    }
                                } finally { file.delete() }
                            }
                        } catch (e: ResourceLimitException) { throw e }
                        catch (e: IllegalArgumentException) {
                            fail(SynthesisError.UNSUPPORTED_AUDIO, "不支持的音频内容")
                            return@use
                        }
                        val localRate = if (cfg.auth == "azure-key" || "{rate}" in cfg.fields.values) 1f else request.rate
                        deliver(PcmSpeedProcessor.process(rawPcm, localRate, 1f, ::checkActive))
                    }
                    if (!retryAuth) break
                    checkActive()
                    secret = renew(descriptor, requireNotNull(secret))
                    if (secret == null && accountCurrent(descriptor)) report(descriptor, 401)
                    refreshed = true
                }
            } catch (e: MimoSpeech.Failure) { fail(e.code, e.message ?: "MiMo 合成失败") }
            catch (e: BaiduSpeech.Failure) {
                if (!done.get() && (!request.voiceCheck || e.status == 401) && accountCurrent(descriptor)) report(descriptor, e.status)
                fail(e.status, e.message ?: "百度合成失败")
            } catch (e: ResourceLimitException) { fail(SynthesisError.RESOURCE_LIMIT, "在线音频超过资源上限") }
            catch (e: OutOfMemoryError) { fail(SynthesisError.RESOURCE_LIMIT, "在线音频内存不足") }
            catch (e: Exception) {
                if (cfg.auth == "mimo-key" && !done.get()) request.timing.failure("mimo-exception-${e.javaClass.simpleName}")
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

    override fun shutdown() {
        val pending = synchronized(active) { closed = true; active.toList().also { active.clear() } }
        pending.forEach { it.cancel() }
        scope.cancel()
    }

    private fun readAudio(body: ResponseBody, limit: Long, checkActive: () -> Unit): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        body.byteStream().use { copyAudio(it, out, limit, checkActive) }
        return out.toByteArray()
    }

    private fun copyAudio(input: java.io.InputStream, out: java.io.OutputStream, limit: Long, checkActive: () -> Unit) {
        val buffer = ByteArray(8192)
        var count = 0L
        while (true) {
            checkActive()
            val n = input.read(buffer)
            if (n < 0) return
            if (n == 0) throw IOException()
            AudioBudget.check(count, n.toLong(), limit, "在线音频")
            out.write(buffer, 0, n)
            count += n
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
