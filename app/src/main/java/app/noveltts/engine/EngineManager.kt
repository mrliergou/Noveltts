package app.noveltts.engine

import android.content.Context
import app.noveltts.data.settings.SettingsStore
import app.noveltts.data.voicepack.SupportedOriginalEngines
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.domain.sha256Hex
import app.noveltts.engine.api.EngineRequestOptions
import app.noveltts.engine.api.SynthesisError
import app.noveltts.engine.api.SynthesisHandle
import app.noveltts.engine.api.SynthesisListener
import app.noveltts.engine.api.SynthesisRequest
import app.noveltts.engine.edge.EdgeTtsEngine
import app.noveltts.engine.microsoft.MicrosoftEmbeddedEngine

class EngineManager(
    context: Context,
    private val settings: SettingsStore,
    adapters: List<EngineAdapter> = defaultEngineAdapters(context.applicationContext, settings),
) {
    private val appContext: Context = context.applicationContext
    private val registered: List<EngineAdapter> = adapters.distinct()
    private val byCode: Map<String, EngineAdapter> = registered.associateBy { it.engineCode }

    @Volatile
    private var closed = false

    private val onlineAccounts by app.noveltts.data.config.configurationLazy { app.noveltts.data.voicepack.OnlineAccounts(appContext) }
    fun accountCurrent(voice: VoiceDescriptor) = voice.connection?.auth.let { it == null || it == "none" || onlineAccounts.current(voice) }

    fun requestOptions(): EngineRequestOptions = settings.synthesisSnapshot().options

    internal fun adapterFor(engineCode: String): EngineAdapter? =
        byCode[engineCode] ?: if (SupportedOriginalEngines.isEdgeCompatible(engineCode)) byCode[EdgeTtsEngine.CODE] else null

    fun cacheRevision(voice: VoiceDescriptor, options: EngineRequestOptions): String =
        cacheRevisionFor(voice, options)

    fun speak(
        descriptor: VoiceDescriptor,
        request: SynthesisRequest,
        listener: SynthesisListener,
    ): SynthesisHandle {
        if (closed) {
            listener.onError(SynthesisError.NOT_READY, "引擎已关闭")
            return NoopHandle
        }
        if (!descriptor.usable) {
            DiagnosticsLog.warn(Category.ENGINE, "音色不可用：${descriptor.engineCode} · ${descriptor.displayName}", descriptor.unusableReason)
            listener.onError(
                if (descriptor.licenseRequired && descriptor.licenseFile == null && !settings.hasLicense()) {
                    SynthesisError.LICENSE_REQUIRED
                } else {
                    SynthesisError.NOT_READY
                },
                descriptor.unusableReason ?: "该音色当前不可用",
            )
            return NoopHandle
        }
        val adapter = adapterFor(descriptor.engineCode)
        if (adapter == null) {
            DiagnosticsLog.error(Category.ENGINE, "引擎未注册：${descriptor.engineCode}")
            listener.onError(SynthesisError.BAD_REQUEST, "不支持的引擎：${descriptor.engineCode}")
            return NoopHandle
        }
        if (!adapter.isAvailable()) {
            DiagnosticsLog.warn(Category.ENGINE, "引擎未就绪：${descriptor.engineCode} · ${descriptor.displayName}")
            listener.onError(SynthesisError.NOT_READY, "引擎未就绪：${descriptor.engineCode}")
            return NoopHandle
        }
        val observed = object : SynthesisListener {
            override fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int) = listener.onStart(sampleRateHz, audioFormat, channelCount)
            override fun onAudio(pcm: ByteArray, offset: Int, length: Int) = listener.onAudio(pcm, offset, length)
            override fun onComplete() { EngineHealth.record(descriptor.engineCode, 0); listener.onComplete() }
            override fun onError(code: Int, message: String?) { EngineHealth.record(descriptor.engineCode, code); listener.onError(code, message) }
        }
        return BackendScheduler.shared.submit(this, request, observed) { scheduled -> adapter.synthesize(descriptor, request, scheduled) }
    }

    fun shutdown() {
        closed = true
        BackendScheduler.shared.cancelOwner(this)
        registered.forEach { adapter ->
            runCatching { adapter.shutdown() }.onFailure { error ->
                DiagnosticsLog.warn(Category.ENGINE, "关闭引擎失败：${adapter.engineCode}", error.message?.take(200))
            }
        }
    }

    private object NoopHandle : SynthesisHandle {
        override fun cancel() = Unit
    }

    companion object {
        /** 协议无关的缓存修订键：对在线音色纳入远端标识、指令、连接指纹与账号世代摘要（零明文）。 */
        fun cacheRevisionFor(voice: VoiceDescriptor, options: EngineRequestOptions?): String {
            val adapter = when {
                SupportedOriginalEngines.isEdgeCompatible(voice.engineCode) ->
                    "edge:${app.noveltts.engine.edge.EdgeGec.SEC_MS_GEC_VERSION}:frames2:${options?.edgeEndpoint.orEmpty()}"
                voice.engineCode == MicrosoftEmbeddedEngine.CODE -> "embedded:1.37.0:pcm2"
                else -> "online:pcm2:${onlineFingerprint(voice)}"
            }
            return "${voice.contentRevision}|$adapter"
        }

        private fun onlineFingerprint(voice: VoiceDescriptor): String {
            val builder = StringBuilder()
            fun field(value: String) {
                builder.append(value.length).append(':').append(value).append('|')
            }
            field(voice.engineCode)
            field(voice.voiceCode)
            field(voice.providerVoiceId)
            field(voice.style.orEmpty())
            field(voice.speechInstruction.trim())
            field(voice.accountStamp.orEmpty())
            val conn = voice.connection
            if (conn == null) {
                field("")
            } else {
                field(conn.origin)
                field(conn.path)
                field(conn.method)
                field(conn.auth)
                field(conn.model.orEmpty())
                field(conn.format)
                field(conn.bodyEncoding)
                field(conn.inverseRate.toString())
                field(canonicalValue(conn.fields))
            }
            return builder.toString().sha256Hex()
        }

        private fun canonicalValue(value: Any?): String = when (value) {
            null -> "null"
            is Map<*, *> -> value.entries
                .map { (k, v) -> k.toString() to canonicalValue(v) }
                .sortedBy { it.first }
                .joinToString(prefix = "{", postfix = "}", separator = ",") { (k, v) ->
                    "${k.length}:$k=$v"
                }
            is Iterable<*> -> value.joinToString(prefix = "[", postfix = "]", separator = ",") { canonicalValue(it) }
            else -> "${value.javaClass.simpleName}:$value"
        }
    }
}

private fun defaultEngineAdapters(
    context: Context,
    settings: SettingsStore,
): List<EngineAdapter> = listOf(
    EdgeTtsEngine(settings),
    MicrosoftEmbeddedEngine(settings),
    app.noveltts.engine.online.OnlineEngineAdapter(context, app.noveltts.data.voicepack.OnlinePack.MIMO),
    app.noveltts.engine.online.OnlineEngineAdapter(context, app.noveltts.data.voicepack.OnlinePack.BAIDU),
    app.noveltts.engine.online.OnlineEngineAdapter(context, app.noveltts.data.voicepack.OnlinePack.HTTP),
    app.noveltts.engine.online.OnlineEngineAdapter(context, app.noveltts.data.voicepack.OnlinePack.AZURE),
    app.noveltts.engine.online.OnlineEngineAdapter(context, app.noveltts.data.voicepack.OnlinePack.AISPEECH),
    app.noveltts.engine.online.OnlineEngineAdapter(context, app.noveltts.data.voicepack.OnlinePack.HUOSHAN),
)
