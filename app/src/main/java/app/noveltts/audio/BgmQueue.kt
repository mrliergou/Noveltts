package app.noveltts.audio

import app.noveltts.data.config.BgmPlayMode
import app.noveltts.data.config.BgmTrack
import kotlin.math.pow
import kotlin.random.Random

/**
 * 背景音乐实际播放音量（0f..1f）。
 *
 * 采用对数听感曲线（`global^2.5 × track`）：
 * - 全局 20% × 单曲 100% ≈ 0.018（-35 dB），适合日常听书伴播；
 * - 全局 50% × 单曲 100% ≈ 0.177（-15 dB）；全局 100% × 单曲 100% = 1.0。
 */
internal fun bgmEffectiveVolume(globalPercent: Int, trackPercent: Int = BgmTrack.DEFAULT_VOLUME_PERCENT): Float {
    val global = globalPercent.coerceIn(0, 100) / 100f
    val track = trackPercent.coerceIn(BgmTrack.VOLUME_RANGE) / 100f
    val perceptualGlobal = global.toDouble().pow(2.5).toFloat()
    return (perceptualGlobal * track).coerceIn(0f, 1f)
}

/**
 * 纯逻辑背景音乐播放队列（不依赖 Android，便于单测）。
 *
 * - [BgmPlayMode.SEQUENTIAL]：按列表顺序循环。
 * - [BgmPlayMode.SHUFFLE]：整轮洗牌，播完一轮再重新洗牌；曲目数 > 1 时避免跨轮首尾连播同一首。
 * - [BgmPlayMode.SINGLE_LOOP]：自然结束时重复当前曲目；手动 [next]/[previous] 仍可切歌。
 * - [skipFailed] 带连续失败上限（等于曲目总数），全部不可播时返回 null 防止死循环。
 */
internal class BgmQueue(
    private val random: Random = Random.Default,
) {
    private var tracks: List<BgmTrack> = emptyList()
    private var mode: BgmPlayMode = BgmPlayMode.DEFAULT
    private var currentId: String? = null
    private var shuffleOrder: List<String> = emptyList()
    private var shuffleCursor: Int = -1
    private val failedIds: MutableSet<String> = LinkedHashSet()

    fun current(): BgmTrack? = currentId?.let { id -> tracks.firstOrNull { it.id == id } }

    fun update(newTracks: List<BgmTrack>, newMode: BgmPlayMode): BgmTrack? {
        val modeChanged = mode != newMode
        val idsChanged = tracks.map { it.id } != newTracks.map { it.id }
        tracks = newTracks
        mode = newMode
        if (tracks.isEmpty()) {
            currentId = null
            shuffleOrder = emptyList()
            shuffleCursor = -1
            failedIds.clear()
            return null
        }
        val existing = current()
        if (existing == null) {
            failedIds.clear()
            if (mode == BgmPlayMode.SHUFFLE) {
                rebuildShuffle(avoidFirstId = null, pinCurrentId = null)
                shuffleCursor = 0
                currentId = shuffleOrder.firstOrNull()
            } else {
                currentId = tracks.first().id
            }
            return current()
        }
        if (mode == BgmPlayMode.SHUFFLE && (modeChanged || idsChanged || shuffleOrder.isEmpty())) {
            rebuildShuffle(avoidFirstId = null, pinCurrentId = existing.id)
        }
        return existing
    }

    fun selectTrack(trackId: String): BgmTrack? {
        val target = tracks.firstOrNull { it.id == trackId } ?: return null
        currentId = target.id
        failedIds.clear()
        if (mode == BgmPlayMode.SHUFFLE) {
            val idx = shuffleOrder.indexOf(target.id)
            if (idx >= 0) shuffleCursor = idx else rebuildShuffle(avoidFirstId = null, pinCurrentId = target.id)
        }
        return target
    }

    fun markPlaybackStarted() {
        failedIds.clear()
    }

    /** 自然播放结束时决定下一首。 */
    fun onTrackCompleted(): BgmTrack? {
        if (tracks.isEmpty()) return null
        if (mode == BgmPlayMode.SINGLE_LOOP) return current() ?: tracks.first().also { currentId = it.id }
        return advance(delta = 1)
    }

    /** 手动切下一首。 */
    fun next(): BgmTrack? {
        if (tracks.isEmpty()) return null
        failedIds.clear()
        return advance(delta = 1)
    }

    /** 手动切上一首。 */
    fun previous(): BgmTrack? {
        if (tracks.isEmpty()) return null
        failedIds.clear()
        return advance(delta = -1)
    }

    /** 当前曲目读取或播放失败时跳到下一首未失败曲目；全部失败时返回 null 停止重试。 */
    fun skipFailed(): BgmTrack? {
        if (tracks.isEmpty()) return null
        currentId?.let { failedIds.add(it) }
        if (failedIds.size >= tracks.size) return null
        repeat(tracks.size) {
            val candidate = advance(delta = 1) ?: return null
            if (candidate.id !in failedIds) return candidate
        }
        return tracks.firstOrNull { it.id !in failedIds }?.also { selectTrackPreservingFailures(it.id) }
    }

    private fun selectTrackPreservingFailures(trackId: String) {
        currentId = trackId
        if (mode == BgmPlayMode.SHUFFLE) {
            val idx = shuffleOrder.indexOf(trackId)
            if (idx >= 0) shuffleCursor = idx
        }
    }

    private fun advance(delta: Int): BgmTrack? {
        if (tracks.isEmpty()) return null
        if (tracks.size == 1) {
            currentId = tracks.first().id
            return tracks.first()
        }
        if (mode == BgmPlayMode.SHUFFLE) {
            if (shuffleOrder.size != tracks.size) {
                rebuildShuffle(avoidFirstId = null, pinCurrentId = currentId)
            }
            val nextCursor = shuffleCursor + delta
            if (nextCursor >= shuffleOrder.size) {
                val lastPlayed = currentId
                rebuildShuffle(avoidFirstId = lastPlayed, pinCurrentId = null)
                shuffleCursor = 0
            } else if (nextCursor < 0) {
                shuffleCursor = shuffleOrder.lastIndex
            } else {
                shuffleCursor = nextCursor
            }
            currentId = shuffleOrder[shuffleCursor]
            return current()
        }
        val currentIndex = tracks.indexOfFirst { it.id == currentId }.let { if (it < 0) 0 else it }
        val nextIndex = Math.floorMod(currentIndex + delta, tracks.size)
        currentId = tracks[nextIndex].id
        return tracks[nextIndex]
    }

    private fun rebuildShuffle(avoidFirstId: String?, pinCurrentId: String?) {
        val ids = tracks.map { it.id }.toMutableList()
        if (ids.size <= 1) {
            shuffleOrder = ids
            shuffleCursor = if (ids.isEmpty()) -1 else 0
            return
        }
        if (pinCurrentId != null && ids.remove(pinCurrentId)) {
            ids.shuffle(random)
            ids.add(0, pinCurrentId)
            shuffleOrder = ids
            shuffleCursor = 0
            return
        }
        ids.shuffle(random)
        if (avoidFirstId != null && ids.first() == avoidFirstId) {
            val swapIndex = 1 + random.nextInt(ids.size - 1)
            val first = ids[0]
            ids[0] = ids[swapIndex]
            ids[swapIndex] = first
        }
        shuffleOrder = ids
        shuffleCursor = 0
    }
}
