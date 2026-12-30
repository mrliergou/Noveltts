package app.noveltts.forward

import app.noveltts.engine.api.SynthesisHandle
import app.noveltts.engine.Category
import app.noveltts.engine.DiagnosticsLog
import app.noveltts.engine.ElapsedClock
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal class ForwardRequestContext private constructor(
    private val acceptedAt: Long,
    val id: String,
    timeoutMs: Long,
    private val clockMs: () -> Long,
) {
    constructor(timeoutMs: Long = 300_000, clockMs: () -> Long = ElapsedClock::millis) :
        this(clockMs(), newId(), timeoutMs, clockMs)

    companion object {
        private fun newId() = UUID.randomUUID().toString().take(8)

        // 接入后不得等待配置锁。即使随后设置改变，本连接仍使用接入时的预算。
        fun accepted(
            listenPort: Int,
            loopbackPort: Int?,
            timeoutMs: Long,
            clockMs: () -> Long = ElapsedClock::millis,
        ): ForwardRequestContext {
            val start = clockMs()
            val id = newId()
            val peer = if (loopbackPort == null) "remote" else "loopback-port=$loopbackPort"
            DiagnosticsLog.key(Category.ENGINE, "HTTP 请求 $id 接入连接", "listen-port=$listenPort $peer")
            return ForwardRequestContext(start, id, timeoutMs, clockMs)
        }
    }

    private val deadline = acceptedAt + timeoutMs
    fun elapsedMs(): Long = clockMs() - acceptedAt
    fun remainingMs(): Long = (deadline - clockMs()).coerceAtLeast(0L)
    val deadlineNanos = TimeUnit.MILLISECONDS.toNanos(deadline)
    private class Result(val failure: ForwardHttpException?)
    @Volatile private var result: Result? = null
    private var handle: SynthesisHandle? = null
    private val started = AtomicBoolean()
    @Volatile var responseBytes = 0L
        private set
    @Volatile private var flushedBytes = 0L
    @Volatile var currentStage: String = "read-request"
        private set
    var onSynthesisStart: () -> Unit = {}
    // 只由处理本次 /tts 的工作线程登记和结算。
    var onAudioResponse: ((Boolean) -> Unit)? = null
    val isFinished: Boolean get() = result != null

    fun beginResponse(total: Long) {
        ensureActive()
        responseBytes = total
    }

    fun recordFlush(count: Int) {
        flushedBytes += count
        ensureActive()
    }

    fun setStage(stage: String) {
        currentStage = stage
    }

    /** Check elapsed time even while a peer keeps sending data below the socket idle timeout. */
    fun guardInput(input: InputStream): InputStream = object : InputStream() {
        override fun read(): Int {
            ensureActive()
            val value = input.read()
            ensureActive()
            return value
        }
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            ensureActive()
            val count = input.read(bytes, offset, length)
            ensureActive()
            return count
        }
    }

    fun attach(value: SynthesisHandle) {
        synchronized(this) {
            if (!isFinished) {
                handle = value
                return
            }
        }
        cancelHandle(value)
    }
    @Synchronized fun detach() { handle = null }

    fun beginSynthesis() { ensureActive(); if (started.compareAndSet(false, true)) onSynthesisStart() }
    fun ensureActive() {
        if (clockMs() >= deadline) cancel("请求等待或合成超时", 504, "request_timeout")
        result?.failure?.let { throw it }
    }
    fun cancel(message: String = "调用方已断开连接", status: Int = 499, code: String = "client_disconnected") {
        settle(ForwardHttpException(status, code, message), terminated = true)
    }

    fun fail(error: ForwardHttpException, cause: Exception? = null): ForwardHttpException {
        settle(error, cause = cause)
        return requireNotNull(result?.failure)
    }

    fun finish(): Boolean = settle(null)

    // 只在锁内裁决结果、移交句柄。上游取消可能阻塞或同步回调。
    private fun settle(error: ForwardHttpException?, terminated: Boolean = false, cause: Exception? = null): Boolean {
        val failure: ForwardHttpException?
        val pending: SynthesisHandle?
        synchronized(this) {
            if (result != null) return false
            failure = if (clockMs() >= deadline) ForwardHttpException(504, "request_timeout", "请求等待或合成超时")
                else error
            result = Result(failure)
            pending = handle
            handle = null
        }
        if (failure == null) return true
        val progress = if (responseBytes == 0L) "" else
            " response-bytes-written=$flushedBytes response-bytes-total=$responseBytes"
        val extra = if (cause != null && error === failure) " error=${cause.javaClass.simpleName}" else ""
        val event = if (terminated || failure.code == "request_timeout") "终止" else "处理失败"
        DiagnosticsLog.key(Category.ENGINE, "HTTP 请求 $id $event",
            "stage=$currentStage$progress status=${failure.status} code=${failure.code}$extra elapsed=${elapsedMs()}ms")
        pending?.let(::cancelHandle)
        return false
    }

    private fun cancelHandle(value: SynthesisHandle) {
        try { value.cancel() } catch (error: Exception) {
            DiagnosticsLog.warn(Category.ENGINE, "HTTP 请求 $id 取消合成失败", error.javaClass.simpleName)
        }
    }
}

internal class ForwardRequestQueue(workers: Int = 3, capacity: Int = 9) {
    private val pool = ThreadPoolExecutor(workers, workers, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(capacity), { runnable -> Thread(runnable, "noveltts-http").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy())
    val activeCount: Int get() = pool.activeCount
    val pendingCount: Int get() = pool.queue.size
    fun execute(task: () -> Unit): Boolean = try { pool.execute(task); true }
        catch (_: java.util.concurrent.RejectedExecutionException) { false }
    fun shutdown() { pool.shutdownNow() }
}
