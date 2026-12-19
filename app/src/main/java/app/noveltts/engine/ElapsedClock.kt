package app.noveltts.engine

import android.os.SystemClock

/**
 * 含休眠时间的单调时钟（Android 上使用 CLOCK_BOOTTIME，JVM 单测环境回落到 System.nanoTime）。
 * 锁屏深睡期间超时截止时间与阶段耗时继续推进，避免随 CPU 挂起停表。
 */
internal object ElapsedClock {
    private val useSystemClock: Boolean = try {
        SystemClock.elapsedRealtimeNanos() > 0L
    } catch (_: Throwable) {
        false
    }

    fun nanos(): Long = if (useSystemClock) SystemClock.elapsedRealtimeNanos() else System.nanoTime()

    fun millis(): Long = nanos() / 1_000_000L
}
