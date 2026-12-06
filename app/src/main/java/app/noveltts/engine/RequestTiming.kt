package app.noveltts.engine

/** Stage names, elapsed time and request IDs only. Never records text or request options. */
class RequestTiming(private val requestId: String?, private val segmentId: String?) {
    private val started = System.nanoTime()
    private val seen = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val milestones = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val counters = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()
    @Volatile private var phase = "created"
    fun enter(stage: String) { phase = stage; mark(stage) }
    fun add(metric: String, value: Long) { counters.computeIfAbsent(metric) { java.util.concurrent.atomic.AtomicLong() }.addAndGet(value) }
    fun snapshot(): String = "phase=$phase elapsed=${(System.nanoTime() - started) / 1_000_000}ms · " +
        milestones.entries.sortedBy { it.value }.joinToString(" ") { "${it.key}=${it.value}ms" } + " · " +
        counters.entries.sortedBy { it.key }.joinToString(" ") { "${it.key}=${it.value.get()}" }
    fun failure(kind: String) { DiagnosticsLog.warn(Category.ENGINE, "请求 $requestId · $segmentId · $kind", snapshot()) }
    fun mark(stage: String) {
        if (seen.add(stage)) {
            val elapsed = (System.nanoTime() - started) / 1_000_000
            milestones[stage] = elapsed
            DiagnosticsLog.debug(Category.ENGINE, "请求 $requestId · $segmentId · $stage", "elapsed=${elapsed}ms")
        }
    }
}
