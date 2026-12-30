package app.noveltts.service

import app.noveltts.engine.api.SynthesisHandle
import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.api.SynthesisListener
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** The platform synthesis thread is the only caller of this sink. */
internal interface SynthesisSink {
    val maxBufferSize: Int
    fun start(sampleRate: Int, format: Int, channels: Int): Int
    fun audio(bytes: ByteArray, offset: Int, length: Int): Int
    fun error(code: Int)
    fun done()
    fun hasFinished(): Boolean
}

/** Bounded handoff from the plan thread; the timeout counts waiting, never platform backpressure. */
internal class SynthesisCallbackPump(
    private val idleTimeoutMillis: Long = 600_000,
    private val prebufferBytes: Int = DEFAULT_PREBUFFER_BYTES,
    private val prebufferMaxWaitMs: Long = DEFAULT_PREBUFFER_MAX_WAIT_MS,
    private val requestId: String? = null,
) : SynthesisListener {
    private sealed interface Event {
        data class Start(val rate: Int, val format: Int, val channels: Int) : Event
        data class Audio(val bytes: ByteArray, val speech: Boolean) : Event
        data object Wake : Event
    }
    private data class End(
        val error: Int? = null,
        val stopped: Boolean = false,
        val drainAudio: Boolean = false,
        val closed: Boolean = false,
    ) {
        val abortsAudio: Boolean get() = closed || stopped || (error != null && !drainAudio)
    }
    private val queue = ArrayBlockingQueue<Event>(8)
    private val end = AtomicReference<End?>()
    private val handle = AtomicReference<SynthesisHandle?>()
    private val timing = requestId?.let { app.noveltts.engine.RequestTiming(it, null) }

    fun attach(value: SynthesisHandle) {
        handle.set(value)
        if (end.get()?.let { it.stopped || it.error != null } == true) cancelHandle()
    }

    override fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int) {
        enqueue(Event.Start(sampleRateHz, audioFormat, channelCount))
    }

    override fun onAudio(pcm: ByteArray, offset: Int, length: Int) =
        enqueuePcm(pcm, offset, length, speech = true)

    override fun onNonSpeechAudio(pcm: ByteArray, offset: Int, length: Int) =
        enqueuePcm(pcm, offset, length, speech = false)

    private fun enqueuePcm(pcm: ByteArray, offset: Int, length: Int, speech: Boolean) {
        require(offset >= 0 && length >= 0 && offset <= pcm.size - length)
        var position = offset
        while (position < offset + length && end.get() == null) {
            val count = minOf(4096, offset + length - position)
            enqueue(Event.Audio(pcm.copyOfRange(position, position + count), speech))
            position += count
        }
    }

    override fun onComplete() {
        if (end.compareAndSet(null, End())) queue.offer(Event.Wake)
    }
    override fun onError(code: Int, message: String?) {
        // Account changes use 401; do not drain audio whose authorization was invalidated.
        if (code == 401 || code == 403) { fail(); return }
        // A later batch may fail while the preceding batch still has audio in this queue.
        if (end.compareAndSet(null, End(error = -3, drainAudio = true))) {
            queue.offer(Event.Wake)
            cancelHandle()
        }
    }

    fun fail(code: Int = -3, source: String = "callback-error") {
        while (true) {
            val current = end.get()
            if (current?.abortsAudio == true) return
            if (end.compareAndSet(current, End(error = code))) break
        }
        queue.clear()
        queue.offer(Event.Wake)
        cancelHandle()
        requestId?.let { DiagnosticsLog.key(Category.SPEECH, "系统请求 $it 终止", "reason=$source · code=$code") }
    }

    /** Platform stop already owns its terminal callback; never overwrite its STOPPED status. */
    fun stop(source: String = "platform-stop") {
        while (true) {
            val current = end.get()
            if (current?.stopped == true || current?.closed == true) return
            if (end.compareAndSet(current, End(stopped = true))) break
        }
        queue.clear()
        queue.offer(Event.Wake)
        cancelHandle()
        requestId?.let { DiagnosticsLog.key(Category.SPEECH, "系统请求 $it 停止", "reason=$source") }
    }

    private fun cancelHandle() { runCatching { handle.getAndSet(null)?.cancel() } }

    private fun enqueue(event: Event) {
        while (end.get() == null) {
            if (queue.offer(event, 25, TimeUnit.MILLISECONDS)) return
        }
    }

    fun drain(sink: SynthesisSink) {
        var started = false
        var waitingSince = app.noveltts.engine.ElapsedClock.nanos()
        var flushedPrebuffer = prebufferBytes <= 0
        var firstAudioAtNanos = 0L
        val prebuffer = if (prebufferBytes > 0) java.io.ByteArrayOutputStream(prebufferBytes) else null

        var firstSpeechOffset: Int? = null
        var audioDelivered = false
        var speechDelivered = false
        fun writePcm(bytes: ByteArray, speechOffset: Int?) {
            val max = sink.maxBufferSize
            require(max > 0) { "系统合成回调缓冲区大小无效" }
            var offset = 0
            while (offset < bytes.size) {
                if (end.get()?.abortsAudio == true) return
                val count = minOf(max, bytes.size - offset)
                if (sink.audio(bytes, offset, count) != 0) { stop("audio-rejected"); return }
                offset += count
                if (!audioDelivered) {
                    audioDelivered = true
                    timing?.mark("system-first-delivery", key = true)
                }
                // 同一个预缓冲区可同时含音效和正文，以平台实际接受的字节范围为准。
                if (!speechDelivered && speechOffset != null && offset > speechOffset) {
                    speechDelivered = true
                    timing?.mark("system-first-speech", key = true)
                }
            }
        }

        fun flushPrebufferIfNeeded() {
            if (flushedPrebuffer) return
            flushedPrebuffer = true
            val buffered = prebuffer?.takeIf { it.size() > 0 }?.toByteArray() ?: return
            val waitedMs = if (firstAudioAtNanos > 0L) TimeUnit.NANOSECONDS.toMillis(app.noveltts.engine.ElapsedClock.nanos() - firstAudioAtNanos) else 0L
            app.noveltts.engine.DiagnosticsLog.debug(
                app.noveltts.engine.Category.ENGINE,
                "系统 TTS 首包防抖预缓冲刷出",
                "bytes=${buffered.size} · wait=${waitedMs}ms",
            )
            prebuffer.reset()
            writePcm(buffered, firstSpeechOffset)
        }

        try {
            while (true) {
                val terminal = end.get()
                if (terminal?.stopped == true || terminal?.closed == true) return
                if (terminal != null && (terminal.abortsAudio || queue.isEmpty())) {
                    if (terminal.error == null && !started) {
                        if (sink.start(24_000, 2, 1) != 0) { stop("start-rejected"); return }
                        started = true
                    }
                    if (!terminal.abortsAudio) flushPrebufferIfNeeded()
                    // 平台调用可能阻塞。返回后按最新的停止或失败收尾，不沿用调用前的完成状态。
                    if (end.get() !== terminal) continue
                    val finished = sink.hasFinished()
                    val closed = terminal.copy(closed = true)
                    if (finished || terminal.error == null) {
                        // 在调用 done 前确定归属。迟到的停止不得再取消句柄或记录相反的终态。
                        if (!end.compareAndSet(terminal, closed)) continue
                        if (!finished) sink.done()
                    } else {
                        // 错误码一旦交给平台便不能替换。平台仍可在 error 期间停止并接管完成回调。
                        val reporting = terminal.copy(drainAudio = false)
                        if (!end.compareAndSet(terminal, reporting)) continue
                        try {
                            sink.error(terminal.error)
                        } finally {
                            if (end.compareAndSet(reporting, closed)) sink.done()
                        }
                    }
                    return
                }
                val event = queue.poll(25, TimeUnit.MILLISECONDS)
                if (end.get()?.abortsAudio == true) continue
                if (event == null || event === Event.Wake) {
                    if (end.get() != null) continue
                    if (!flushedPrebuffer && firstAudioAtNanos > 0L &&
                        TimeUnit.NANOSECONDS.toMillis(app.noveltts.engine.ElapsedClock.nanos() - firstAudioAtNanos) >= prebufferMaxWaitMs
                    ) {
                        flushPrebufferIfNeeded()
                        waitingSince = app.noveltts.engine.ElapsedClock.nanos()
                        continue
                    }
                    if (event == null && TimeUnit.NANOSECONDS.toMillis(app.noveltts.engine.ElapsedClock.nanos() - waitingSince) >= idleTimeoutMillis) {
                        fail(-7, "idle-timeout")
                    }
                    continue
                }
                when (event) {
                    Event.Wake -> Unit
                    is Event.Start -> if (!started) {
                        if (sink.start(event.rate, event.format, event.channels) != 0) { stop("start-rejected"); return }
                        started = true
                    }
                    is Event.Audio -> {
                        check(started) { "音频帧早于格式声明到达" }
                        if (!flushedPrebuffer && prebuffer != null) {
                            if (firstAudioAtNanos == 0L) firstAudioAtNanos = app.noveltts.engine.ElapsedClock.nanos()
                            if (event.speech && firstSpeechOffset == null) firstSpeechOffset = prebuffer.size()
                            prebuffer.write(event.bytes)
                            val reachedBytes = prebuffer.size() >= prebufferBytes
                            val reachedTime = TimeUnit.NANOSECONDS.toMillis(app.noveltts.engine.ElapsedClock.nanos() - firstAudioAtNanos) >= prebufferMaxWaitMs
                            if (reachedBytes || reachedTime || end.get() != null) flushPrebufferIfNeeded()
                        } else {
                            writePcm(event.bytes, if (event.speech) 0 else null)
                        }
                    }
                }
                waitingSince = app.noveltts.engine.ElapsedClock.nanos()
            }
        } catch (error: Throwable) {
            fail()
            throw error
        } finally {
            if (end.get()?.let { it.stopped || it.error != null } == true) cancelHandle()
            handle.set(null)
        }
    }

    companion object {
        /** 首包防抖预缓冲：24 kHz 16-bit mono 下 9600 B = 200 ms，最长等 450 ms，兜住慢首包抖动。 */
        const val DEFAULT_PREBUFFER_BYTES = 9_600
        const val DEFAULT_PREBUFFER_MAX_WAIT_MS = 450L
    }
}
