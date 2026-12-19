package app.noveltts.engine

import app.noveltts.engine.api.*
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** One process-wide budget shared by app, system TTS and HTTP managers. */
class BackendScheduler(private val limit: Int = 2, private val queueLimit: Int = 8) {
    private val lock = Any()
    private val active = mutableSetOf<Task>()
    private val waiting = mutableListOf<Task>()
    private var cleaning = 0
    private val executor = Executors.newFixedThreadPool(limit) { r -> Thread(r, "noveltts-backend").apply { isDaemon = true } }

    fun submit(owner: Any, request: SynthesisRequest, listener: SynthesisListener,
        start: (SynthesisListener) -> SynthesisHandle): SynthesisHandle {
        val task = Task(owner, request, listener, start)
        val accepted = synchronized(lock) {
            // A cancelled provider may still own resources. Bound teardown plus outstanding work.
            if (active.size + waiting.size + cleaning >= limit + queueLimit) false
            else if (active.size < limit) { active.add(task); executor.execute { task.run() }; true }
            else if (waiting.size < queueLimit) { waiting.add(task); true }
            else false
        }
        if (!accepted) {
            task.ended.set(true)
            listener.onError(SynthesisError.BUSY, "合成繁忙，正在处理或清理其他请求，请稍后重试")
        }
        return task
    }

    fun cancelOwner(owner: Any) {
        val tasks = synchronized(lock) { (active + waiting).filter { it.owner === owner } }
        tasks.forEach { it.cancel() }
    }

    private inner class Task(val owner: Any, val request: SynthesisRequest,
        private val listener: SynthesisListener, private val start: (SynthesisListener) -> SynthesisHandle) : SynthesisHandle {
        val ended = AtomicBoolean(false)
        // Guard provider ownership with lock. Never call a provider while holding it.
        private var provider: SynthesisHandle? = null
        private var starting = false
        private var cancelledDuringStart = false
        private val created = ElapsedClock.nanos()
        private val firstPcm = AtomicBoolean(false)
        fun run() {
            if (ended.get()) return
            if (request.remainingTimeoutMillis() == 0L) {
                finish { listener.onError(SynthesisError.SYNTHESIS_FAILED, "后端排队超时") }
                return
            }
            request.timing.mark("queue-finished")
            DiagnosticsLog.debug(Category.ENGINE, "请求 ${request.requestId} · ${request.segmentId} 后端开始",
                "queue=${(ElapsedClock.nanos() - created) / 1_000_000}ms · rate=${request.rate} pitch=${request.pitch} volume=${request.volume}")
            val callback = object : SynthesisListener {
                override fun onStart(sampleRateHz: Int, audioFormat: Int, channelCount: Int) {
                    if (!ended.get()) listener.onStart(sampleRateHz, audioFormat, channelCount)
                }
                override fun onAudio(pcm: ByteArray, offset: Int, length: Int) {
                    if (ended.get()) return
                    if (length > 0 && firstPcm.compareAndSet(false, true)) request.timing.mark("first-pcm", key = true)
                    listener.onAudio(pcm, offset, length)
                }
                override fun onComplete() { finish { listener.onComplete() } }
                override fun onError(code: Int, message: String?) { finish { listener.onError(code, message) } }
            }
            synchronized(lock) {
                if (ended.get()) return
                starting = true
            }
            try {
                val result = start(callback)
                val cancelLate = synchronized(lock) {
                    starting = false
                    if (!ended.get()) provider = result
                    cancelledDuringStart
                }
                if (cancelLate) cleanup(result, ::cleaned)
            } catch (error: Throwable) {
                synchronized(lock) {
                    if (starting && cancelledDuringStart) cleaning--
                    starting = false
                }
                val code = if (error is OutOfMemoryError) SynthesisError.RESOURCE_LIMIT else SynthesisError.SYNTHESIS_FAILED
                callback.onError(code, error.message)
                if (error is Error && error !is OutOfMemoryError) throw error
            }
        }
        private fun finish(callback: () -> Unit) {
            if (!ended.compareAndSet(false, true)) return
            try { callback() } finally { release() }
        }
        private fun release(cleaningProvider: Boolean = false) {
            synchronized(lock) {
                if (cleaningProvider) cleaning++
                waiting.remove(this)
                active.remove(this)
                while (active.size < limit && waiting.isNotEmpty()) {
                    val next = waiting.firstOrNull { !it.request.prefetch } ?: waiting.first()
                    waiting.remove(next)
                    if (!next.ended.get()) { active.add(next); executor.execute { next.run() } }
                }
            }
        }
        override fun cancel() = cancel(false)

        fun cancel(timedOut: Boolean) {
            val handle = synchronized(lock) {
                if (!ended.compareAndSet(false, true)) return
                cancelledDuringStart = starting
                release(cleaningProvider = starting || provider != null)
                provider.also { provider = null }
            }
            try { listener.onError(SynthesisError.CANCELLED, "已取消") }
            finally {
                if (handle != null) {
                    if (timedOut) cleanup(handle, ::cleaned)
                    else try { handle.cancel() } finally { cleaned() }
                }
            }
        }

        private fun cleaned() {
            synchronized(lock) { cleaning-- }
        }
    }

    companion object {
        val shared = BackendScheduler()
        private val cleanupExecutor = Executors.newFixedThreadPool(2) { runnable ->
            Thread(runnable, "noveltts-timeout-cleanup").apply { isDaemon = true }
        }

        // Retire the logical task now, even if both cleanup workers are inside provider code.
        internal fun cancelAfterTimeout(handle: SynthesisHandle) {
            if (handle is Task) handle.cancel(timedOut = true) else cleanup(handle)
        }

        private fun cleanup(provider: SynthesisHandle, after: () -> Unit = {}) {
            cleanupExecutor.execute {
                try { provider.cancel() } catch (error: Exception) {
                    DiagnosticsLog.warn(Category.ENGINE, "取消引擎失败", error.javaClass.simpleName)
                } finally { after() }
            }
        }
    }
}
