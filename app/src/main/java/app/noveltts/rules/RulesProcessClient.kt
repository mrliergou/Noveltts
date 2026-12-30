package app.noveltts.rules

import android.content.*
import android.os.*
import app.noveltts.domain.*
import app.noveltts.domain.RuleProcessException.Reason
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal class RulesProcessClient(context: Context) {
    private val app = context.applicationContext
    private val gate = java.util.concurrent.locks.ReentrantLock(true)
    private val latestPreview = AtomicLong()
    private val callbacks = HandlerThread("noveltts-rule-ipc").apply { start() }
    private val callbackHandler = Handler(callbacks.looper)
    private var activeConnection: WorkerConnection? = null
    private var cachedWorkerPid: Int = 0
    private var cachedReplacementsKey: String? = null
    private var cachedReplacementsRef: List<ReplacementRule>? = null
    private var cachedReplacementGroupsRef: List<RuleGroup>? = null
    private val idleUnbind = Runnable {
        if (gate.tryLock()) {
            try {
                releaseConnection(killWorker = false)
            } finally {
                gate.unlock()
            }
        }
    }

    init {
        synchronized(preparedDirectories) {
            val root = app.cacheDir.canonicalFile
            if (preparedDirectories.add(root.path)) root.listFiles().orEmpty().filter {
                it.isFile && it.canonicalFile.parentFile == root &&
                    it.name.matches(Regex("rule-(in|out)-.+\\.bin"))
            }.forEach { it.delete() }
        }
    }

    fun execute(work: RuleWork, preview: Boolean): RuleReply {
        check(Looper.myLooper() != Looper.getMainLooper()) { "规则校验或预览必须在后台执行" }
        val coalescible = preview && work.validation == null
        val generation = if (coalescible) latestPreview.incrementAndGet() else 0
        val timeoutMs = if (preview) 2_000L else 10_000L
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        val acquired = try { gate.tryLock(timeoutMs, TimeUnit.MILLISECONDS) }
        catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw RuleProcessException(Reason.CANCELLED, "规则请求已取消")
        }
        if (!acquired) throw RuleProcessException(Reason.TIMEOUT, "规则队列等待超时，请稍后重试")
        return try {
            if (coalescible && generation != latestPreview.get()) throw PipelineLimitException("预览已被更新请求替代")
            callbackHandler.removeCallbacks(idleUnbind)
            var forceFullReplacements = false
            var lastReply: RuleReply? = null
            for (attempt in 0 until 2) {
                if (deadline - System.nanoTime() <= 0) throw timeout(preview)
                val reused = activeConnection?.isAlive() == true
                val connection = ensureConnection(deadline, preview)
                val canCache = work.validation == null && work.replacements.isNotEmpty()
                val reuseCache = canCache && !forceFullReplacements &&
                    connection.workerPid == cachedWorkerPid &&
                    cachedReplacementsKey != null &&
                    work.replacements === cachedReplacementsRef &&
                    work.replacementGroups === cachedReplacementGroupsRef
                val sentKey = when {
                    reuseCache -> cachedReplacementsKey
                    canCache -> UUID.randomUUID().toString()
                    else -> null
                }
                val payload = when {
                    reuseCache -> work.copy(
                        replacements = emptyList(),
                        replacementGroups = emptyList(),
                        cachedReplacementsKey = sentKey,
                        useCachedReplacements = true,
                    )
                    canCache -> work.copy(cachedReplacementsKey = sentKey, useCachedReplacements = false)
                    else -> work
                }
                val reply = runOnConnection(connection, payload, deadline, preview, allowRetryOnDead = reused && attempt == 0)
                if (reply == null) {
                    // Reused worker died while idle; rebind once with full snapshot within the remaining deadline.
                    forceFullReplacements = true
                    continue
                }
                if (reply.error == RuleRuntime.REPLACEMENTS_CACHE_MISS && reuseCache && attempt == 0) {
                    cachedReplacementsKey = null
                    forceFullReplacements = true
                    continue
                }
                if (canCache && !reuseCache && reply.error == null) {
                    cachedWorkerPid = connection.workerPid
                    cachedReplacementsKey = sentKey
                    cachedReplacementsRef = work.replacements
                    cachedReplacementGroupsRef = work.replacementGroups
                }
                lastReply = reply
                break
            }
            lastReply ?: throw RuleProcessException(Reason.UNAVAILABLE, "规则进程已断开")
        } finally {
            if (activeConnection != null) callbackHandler.postDelayed(idleUnbind, IDLE_UNBIND_MS)
            gate.unlock()
        }
    }

    private fun ensureConnection(deadline: Long, preview: Boolean): WorkerConnection {
        val current = activeConnection
        if (current != null && current.isAlive()) return current
        releaseConnection(killWorker = false)
        val connection = WorkerConnection(callbacks.looper)
        val bound = try {
            app.bindService(Intent(app, RulesProcessService::class.java), connection.serviceConnection, Context.BIND_AUTO_CREATE)
        } catch (_: SecurityException) {
            throw RuleProcessException(Reason.UNAVAILABLE, "规则进程无法绑定")
        }
        if (!bound) throw RuleProcessException(Reason.UNAVAILABLE, "规则进程启动失败")
        connection.bound = true
        activeConnection = connection
        try {
            awaitLatch(connection.connected, connection.connectFailed, deadline, preview)
        } catch (error: Throwable) {
            releaseConnection(killWorker = true)
            throw error
        }
        return connection
    }

    private fun runOnConnection(
        connection: WorkerConnection,
        work: RuleWork,
        deadline: Long,
        preview: Boolean,
        allowRetryOnDead: Boolean,
    ): RuleReply? {
        val input = File.createTempFile("rule-in-", ".bin", app.cacheDir)
        val output = try {
            File.createTempFile("rule-out-", ".bin", app.cacheDir)
        } catch (error: Throwable) {
            input.delete()
            throw error
        }
        var inputFd: ParcelFileDescriptor? = null
        var outputFd: ParcelFileDescriptor? = null
        val done = CountDownLatch(1)
        val failed = AtomicReference<String?>()
        val inFlight = InFlight(done, failed)
        connection.inFlight.set(inFlight)
        var terminateWorker = false
        try {
            input.outputStream().use { RuleWire.write(it, work) }
            inputFd = ParcelFileDescriptor.open(input, ParcelFileDescriptor.MODE_READ_ONLY)
            outputFd = ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE)
            if (deadline - System.nanoTime() <= 0) throw timeout(preview)
            try {
                requireNotNull(connection.endpoint.get()).send(Message.obtain(null, 2).apply {
                    replyTo = connection.replyMessenger
                    data = Bundle().apply { putParcelable("input", inputFd); putParcelable("output", outputFd) }
                })
            } catch (_: Exception) {
                releaseConnection(killWorker = false)
                if (allowRetryOnDead) return null
                throw RuleProcessException(Reason.UNAVAILABLE, "规则进程连接失败")
            }
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0 || !done.await(remaining, TimeUnit.NANOSECONDS)) {
                terminateWorker = true
                throw timeout(preview)
            }
            val failure = failed.get()
            if (failure != null) {
                val workerDead = connection.dead.get()
                releaseConnection(killWorker = !workerDead)
                if (workerDead && allowRetryOnDead) return null
                throw RuleProcessException(Reason.UNAVAILABLE, failure)
            }
            require(output.length() <= RuleWire.MAX_BYTES) { "规则结果超过传输预算" }
            return output.inputStream().use { RuleWire.read(it) as RuleReply }
        } catch (error: InterruptedException) {
            terminateWorker = true
            Thread.currentThread().interrupt()
            throw RuleProcessException(Reason.CANCELLED, "规则请求已取消")
        } finally {
            connection.inFlight.compareAndSet(inFlight, null)
            if (terminateWorker) releaseConnection(killWorker = true)
            runCatching { inputFd?.close() }; runCatching { outputFd?.close() }
            input.delete(); output.delete()
        }
    }

    private fun timeout(preview: Boolean) = RuleProcessException(Reason.TIMEOUT,
        if (preview) "规则预览超时（2 秒），请简化正则后重试" else "规则规划超时（10 秒），请简化正则后重试")

    private fun awaitLatch(latch: CountDownLatch, failed: AtomicReference<String?>, deadline: Long, preview: Boolean) {
        try {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0 || !latch.await(remaining, TimeUnit.NANOSECONDS)) {
                throw timeout(preview)
            }
            failed.get()?.let { throw RuleProcessException(Reason.UNAVAILABLE, it) }
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw RuleProcessException(Reason.CANCELLED, "规则请求已取消")
        }
    }

    private fun releaseConnection(killWorker: Boolean) {
        val connection = activeConnection ?: return
        activeConnection = null
        cachedWorkerPid = 0
        cachedReplacementsKey = null
        cachedReplacementsRef = null
        cachedReplacementGroupsRef = null
        connection.dead.set(true)
        if (connection.bound) {
            connection.bound = false
            runCatching { app.unbindService(connection.serviceConnection) }
        }
        // Drop the binding before killing the timed-out worker. Rebinding while its
        // death is still pending can attach the next request to a dying service.
        val workerPid = connection.workerPid
        if (killWorker && workerPid > 0 && workerPid != Process.myPid()) {
            val interrupted = Thread.interrupted()
            var interruptedDuringCleanup = false
            try {
                runCatching {
                    if (connection.endpoint.get()?.binder?.isBinderAlive == true) Process.killProcess(workerPid)
                    val cleanupDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
                    while (true) {
                        val remaining = cleanupDeadline - System.nanoTime()
                        if (remaining <= 0) break
                        try { connection.workerDied.await(remaining, TimeUnit.NANOSECONDS); break }
                        catch (_: InterruptedException) { interruptedDuringCleanup = true }
                    }
                }
            } finally {
                if (interrupted || interruptedDuringCleanup) Thread.currentThread().interrupt()
            }
        }
        runCatching { connection.endpoint.get()?.binder?.unlinkToDeath(connection.deathRecipient, 0) }
    }

    private class InFlight(
        val done: CountDownLatch,
        val failed: AtomicReference<String?>,
    )

    private class WorkerConnection(looper: Looper) {
        @Volatile var bound = false
        @Volatile var workerPid = 0
        val dead = AtomicBoolean(false)
        val workerDied = CountDownLatch(1)
        val connected = CountDownLatch(1)
        val connectFailed = AtomicReference<String?>()
        val endpoint = AtomicReference<Messenger?>()
        val inFlight = AtomicReference<InFlight?>()

        val deathRecipient = IBinder.DeathRecipient {
            dead.set(true)
            workerDied.countDown()
            failPending("规则进程已断开")
        }

        val replyMessenger = Messenger(object : Handler(looper) {
            override fun handleMessage(message: Message) {
                if (message.what == 1) {
                    workerPid = message.arg1
                    connected.countDown()
                } else {
                    val current = inFlight.get()
                    if (current != null) {
                        if (message.what != 2) current.failed.compareAndSet(null, "规则进程异常退出")
                        current.done.countDown()
                    }
                }
            }
        })

        val serviceConnection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (dead.get()) return
                try {
                    val remote = Messenger(binder)
                    endpoint.set(remote)
                    binder.linkToDeath(deathRecipient, 0)
                    remote.send(Message.obtain(null, 1).apply { replyTo = replyMessenger })
                } catch (_: Exception) {
                    dead.set(true)
                    failPending("规则进程连接失败")
                }
            }
            override fun onServiceDisconnected(name: ComponentName) {
                dead.set(true)
                failPending("规则进程已断开")
            }
            override fun onBindingDied(name: ComponentName) {
                dead.set(true)
                failPending("规则进程绑定已失效")
            }
            override fun onNullBinding(name: ComponentName) {
                dead.set(true)
                failPending("规则进程无法绑定")
            }
        }

        fun isAlive(): Boolean = !dead.get() && workerPid > 0 && endpoint.get()?.binder?.isBinderAlive == true

        private fun failPending(message: String) {
            connectFailed.compareAndSet(null, message)
            connected.countDown()
            inFlight.get()?.let {
                it.failed.compareAndSet(null, message)
                it.done.countDown()
            }
        }
    }

    private companion object {
        const val IDLE_UNBIND_MS = 60_000L
        val preparedDirectories = HashSet<String>()
    }
}
