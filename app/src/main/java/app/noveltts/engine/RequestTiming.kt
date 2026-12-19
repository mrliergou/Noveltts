package app.noveltts.engine

/** Stage names, elapsed time and request IDs only. Never records text or request options. */
class RequestTiming(private val requestId: String?, private val segmentId: String?) {
    private val started = ElapsedClock.nanos()
    private val seen = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val milestones = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val counters = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()
    @Volatile private var phase = "created"
    fun enter(stage: String) { phase = stage; mark(stage) }
    fun add(metric: String, value: Long) { counters.computeIfAbsent(metric) { java.util.concurrent.atomic.AtomicLong() }.addAndGet(value) }
    fun snapshot(): String = "phase=$phase elapsed=${(ElapsedClock.nanos() - started) / 1_000_000}ms · " +
        counters.entries.sortedBy { it.key }.joinToString(" ") { "${it.key}=${it.value.get()}" } + " · " +
        milestones.entries.sortedBy { it.value }.joinToString(" ") { "${it.key}=${it.value}ms" }
    fun failure(kind: String) { DiagnosticsLog.warn(Category.ENGINE, "请求 $requestId · $segmentId · $kind", snapshot()) }
    fun mark(stage: String, key: Boolean = false) {
        if (seen.add(stage)) {
            val elapsed = (ElapsedClock.nanos() - started) / 1_000_000
            milestones[stage] = elapsed
            val message = "请求 $requestId · $segmentId · $stage"
            if (key) DiagnosticsLog.key(Category.ENGINE, message, "elapsed=${elapsed}ms")
            else DiagnosticsLog.debug(Category.ENGINE, message, "elapsed=${elapsed}ms")
        }
    }
}
