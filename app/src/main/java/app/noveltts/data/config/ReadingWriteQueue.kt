package app.noveltts.data.config

import java.util.concurrent.Executors

/** FIFO ownership of accepted reading writes; never serialize a snapshot on the caller thread. */
internal class ReadingWriteQueue(private val onFailure: (Exception) -> Unit) : AutoCloseable {
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "noveltts-reading-store").apply { isDaemon = true }
    }
    // Accessed only by the writer. A failed write must not suppress its retry.
    private var progress: Pair<Int, Boolean>? = null
    private var writable = true

    fun replace(write: () -> Unit) = enqueue {
        progress = null
        writable = false
        write()
        writable = true
    }
    fun update(write: () -> Unit) = enqueue { if (writable) write() }
    fun progress(index: Int, error: Boolean, write: () -> Unit) = enqueue {
        val next = index to error
        if (writable && progress != next) { write(); progress = next }
    }
    fun clear(write: () -> Unit) = enqueue { progress = null; writable = false; write() }

    private fun enqueue(write: () -> Unit) {
        executor.execute { try { write() } catch (error: Exception) { onFailure(error) } }
    }

    /** Called only from background restoration/tests, outside CONFIGURATION_LOCK. */
    fun awaitIdle() { executor.submit {}.get() }
    override fun close() { executor.shutdown() }
}
