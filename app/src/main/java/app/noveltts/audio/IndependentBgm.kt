package app.noveltts.audio

enum class IndependentBgm {
    OFF, PLAYING, PAUSED;

    val active get() = this != OFF

    internal fun keepPosition(remember: Boolean, sameTrack: Boolean): Boolean =
        this == PAUSED && remember && sameTrack

    // 手动暂停仍占有播放权，后续朗读请求不能恢复音乐。
    internal fun wantsAudio(preview: Boolean, follow: Boolean): Boolean = when (this) {
        OFF -> preview || follow
        PLAYING -> true
        PAUSED -> false
    }
}

/** 每次改变方向都从当前增益出发，快速暂停再继续也不跳变。 */
internal class BgmFade {
    var gain = 0f
        private set

    fun step(up: Boolean): Boolean {
        gain = if (up) (gain + 0.05f).coerceAtMost(1f) else (gain - 0.1f).coerceAtLeast(0f)
        return if (up) gain == 1f else gain == 0f
    }
}
