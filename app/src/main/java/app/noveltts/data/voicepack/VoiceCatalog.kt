package app.noveltts.data.voicepack

import app.noveltts.data.config.CONFIGURATION_LOCK

/** Short-lived availability snapshot. Mutations invalidate immediately; expiry catches file changes. */
internal class VoiceCatalog(
    private val load: () -> List<VoiceDescriptor>,
    private val revision: () -> Long = { VoicePackEvents.revision },
    private val now: () -> Long = System::nanoTime,
    private val ttlNanos: Long = DEFAULT_TTL_NANOS,
) {
    private data class Snapshot(val revision: Long, val expires: Long, val voices: List<VoiceDescriptor>)
    @Volatile private var cached: Snapshot? = null

    fun voices(): List<VoiceDescriptor> {
        fun current(): Snapshot? = cached?.takeIf { it.revision == revision() && now() < it.expires }
        current()?.let { return it.voices }
        return synchronized(CONFIGURATION_LOCK) {
            current()?.voices ?: run {
                val version = revision()
                val voices = load().toList()
                cached = Snapshot(version, now() + ttlNanos, voices)
                voices
            }
        }
    }

    companion object {
        /** 兜底刷新周期：应用内变更经 VoicePackEvents 即时失效，60 秒兼顾外部目录改动兜底与热路径低 CPU 消耗。 */
        const val DEFAULT_TTL_NANOS = 60_000_000_000L
    }
}