package app.noveltts.engine.api

/**
 * 归一化后的合成请求。
 *
 * [rate] 取值 0.25f..4f，[pitch] 取值 0.25f..2f（1f 为原值），[volume] 取值 0f..1f。
 * 调用方负责把 UI 的 0..100 滑块和系统的百分比参数映射到这段区间。
 */
data class SynthesisRequest(
    val text: String,
    val voiceId: String? = null,
    val rate: Float = 1f,
    val pitch: Float = 1f,
    val volume: Float = 1f,
    val options: EngineRequestOptions? = null,
    val requestId: String? = null,
    val segmentId: String? = null,
    val prefetch: Boolean = false,
    /** Retry path may bypass pooled connections after a network failure to avoid stale sockets. */
    val preferFreshConnection: Boolean = false,
    /** Elapsed-realtime deadline (including sleep) shared by queueing, network, decode and spool waiters. */
    val deadlineNanos: Long? = null,
    val timing: app.noveltts.engine.RequestTiming = app.noveltts.engine.RequestTiming(requestId, segmentId),
    /** The foreground voice check publishes success only after inspecting the returned PCM. */
    val voiceCheck: Boolean = false,
    /** HTTP or system TTS, only before PCM and with a same-voice Edge retry left. */
    val shortEdgeFirstFrame: Boolean = false,
    val attemptNumber: Int = 1,
)

data class EngineRequestOptions(val edgeEndpoint: String, val timeoutSec: Int)

/** 合成结果回调。除 [onStart] 之外，所有回调都在同一个后台线程上串行触发。 */
interface SynthesisListener {
    /** 在第一个音频块之前恰好调用一次，声明 PCM 格式。 */
    fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int)

    /** 输出一块 PCM。回调返回后，[pcm] 这段缓冲区可能被复用，接收方必须自行拷贝。 */
    fun onAudio(pcm: ByteArray, offset: Int, length: Int)

    /** 音效和段间静音沿用音频输出顺序，系统回调据此区分首块正文。 */
    fun onNonSpeechAudio(pcm: ByteArray, offset: Int, length: Int) = onAudio(pcm, offset, length)

    fun onComplete()

    fun onError(code: Int, message: String?)
}

/** 可用于取消一次进行中的合成。 */
interface SynthesisHandle {
    fun cancel()
}

/** 引擎层错误码，与 [android.speech.tts.TextToSpeech] 的错误码语义保持接近。 */
object SynthesisError {
    const val NOT_READY = -2
    const val BAD_REQUEST = -3
    const val SYNTHESIS_FAILED = -4
    const val UNSUPPORTED_AUDIO = -5
    const val CANCELLED = -6
    const val LICENSE_REQUIRED = -7
    const val NETWORK_FAILED = -8
    const val RESOURCE_LIMIT = -9
    const val BUSY = -10
    const val NO_AUDIO = -11
    const val SERVICE_ACCESS = -12
    const val MODEL_MISMATCH = -13
    const val RETRY_BUDGET_EXHAUSTED = -14
}

internal fun synthesisTimeoutMillis(textLength: Int, configuredMillis: Long): Long {
    require(textLength >= 0)
    return (20_000L + textLength.toLong() * 150L)
        .coerceIn(configuredMillis.coerceIn(10_000L, 300_000L), 300_000L)
}

internal fun SynthesisRequest.remainingTimeoutMillis(nowNanos: Long = app.noveltts.engine.ElapsedClock.nanos()): Long? =
    deadlineNanos?.let { java.util.concurrent.TimeUnit.NANOSECONDS.toMillis((it - nowNanos).coerceAtLeast(0L)) }
