package app.noveltts.service

import android.content.Context
import android.os.PowerManager
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 引用计数的有界防睡门控：有在途合成请求时持有短时 PARTIAL_WAKE_LOCK，归零立即释放。
 * 每次新请求进入刷新有界租期，防止静音间隙触发 CPU 深睡并避免异常泄漏永久锁。
 */
internal class WakeLockGate(
    private val acquireLock: (timeoutMs: Long) -> Unit,
    private val releaseLock: () -> Unit,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    private var activeCount = 0

    fun acquire(): AutoCloseable {
        synchronized(this) {
            activeCount += 1
            acquireLock(timeoutMs)
        }
        val closed = AtomicBoolean(false)
        return AutoCloseable {
            if (!closed.compareAndSet(false, true)) return@AutoCloseable
            synchronized(this) {
                if (activeCount <= 0) return@synchronized
                activeCount -= 1
                if (activeCount == 0) releaseLock()
            }
        }
    }

    @Synchronized
    fun activeCount(): Int = activeCount

    companion object {
        const val DEFAULT_TIMEOUT_MS = 6 * 60 * 1000L
    }
}

/** 跨应用内朗读、系统 TTS 与 HTTP 转发共享的合成期防睡守卫。 */
internal object SynthesisWakeGuard {
    private const val TAG = "NovelTTS:synthesis"
    private val lockInit = Any()
    @Volatile private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var appContext: Context? = null

    private val gate = WakeLockGate(
        acquireLock = { timeoutMs ->
            val lock = ensureWakeLock() ?: return@WakeLockGate
            runCatching { lock.acquire(timeoutMs) }
        },
        releaseLock = {
            runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        },
    )

    fun acquire(context: Context): AutoCloseable {
        if (appContext == null) {
            synchronized(lockInit) {
                if (appContext == null) appContext = context.applicationContext
            }
        }
        return gate.acquire()
    }

    private fun ensureWakeLock(): PowerManager.WakeLock? {
        wakeLock?.let { return it }
        val context = appContext ?: return null
        return synchronized(lockInit) {
            wakeLock ?: runCatching {
                val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return@runCatching null
                power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG).apply {
                    setReferenceCounted(false)
                }
            }.getOrNull()?.also { wakeLock = it }
        }
    }
}
