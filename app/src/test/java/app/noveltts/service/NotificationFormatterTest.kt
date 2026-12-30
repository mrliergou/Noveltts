package app.noveltts.service

import app.noveltts.audio.BgmPlaybackState
import app.noveltts.audio.IndependentBgm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationFormatterTest {

    @Test
    fun independentMusicDoesNotImplyListeningOrExposeTrackNameOnLockScreen() {
        val music = BgmPlaybackState(independent = IndependentBgm.PLAYING, isPlaying = true, currentTrackName = "私有曲名")
        val standalone = ForwardNotificationSnapshot("", 0, running = false, music = music)
        val active = NotificationFormatter.formatForward(standalone, 1000)
        assertFalse(active.title.contains("转发"))
        assertEquals("私有曲名", active.text)
        assertFalse(active.publicText.contains("私有曲名"))
        val paused = standalone.copy(running = true, music = music.copy(independent = IndependentBgm.PAUSED, isPlaying = false))
        val waiting = NotificationFormatter.formatForward(paused, 1000)
        assertTrue(waiting.title.contains("转发"))
        assertEquals("音乐已暂停 · 私有曲名", waiting.text)
        assertEquals("音乐已暂停 · 私有曲名\n等待新请求", waiting.bigText)
        assertFalse(waiting.publicText.contains("私有曲名"))
        val busy = NotificationFormatter.formatForward(paused.copy(activeRequests = 1, sentence = "小说正文"), 1000)
        assertTrue(busy.bigText!!.contains("音乐已暂停"))
        assertFalse(busy.publicText.contains("小说正文"))
        assertFalse(busy.publicText.contains("私有曲名"))
    }

    @Test
    fun onlyExplicitShutdownOfRunningLinkedForwardingEndsMusic() {
        assertTrue(shouldEndIndependentBgm(true, false, true, true))
        assertFalse(shouldEndIndependentBgm(true, false, true, false))
        assertFalse(shouldEndIndependentBgm(false, false, true, true))
        assertFalse(shouldEndIndependentBgm(true, true, true, true))
        assertFalse(shouldEndIndependentBgm(true, false, false, true))
    }

    @Test
    fun sanitizeSnippetNormalizesWhitespaceAndTruncatesCleanly() {
        val cleaned = NotificationFormatter.sanitizeSnippet("  第一行\r\n\t第二行   第三行\u0007  ", 40)
        assertEquals("第一行 第二行 第三行", cleaned)

        val longText = "“你早就知道那扇门背后藏着什么秘密，对不对？可是你一直没有告诉我真相。”"
        val truncated = NotificationFormatter.sanitizeSnippet(longText, 12)
        assertTrue(truncated.endsWith("…"))
        assertEquals(13, truncated.length)
    }

    @Test
    fun formatPlaybackShowsSentencePrivatelyAndHidesSentenceInPublicVersion() {
        val secretSentence = "「别回头，走廊尽头的灯已经灭了，快顺着暗门离开！」"
        val formatted = NotificationFormatter.formatPlayback(
            PlaybackNotificationState(
                source = PlaybackNotificationSource.APP_READING,
                speaker = "林月",
                voiceName = "晓晓",
                sentence = secretSentence,
                ruleName = "诡秘之主",
                segmentIndex = 2,
                totalSegments = 18,
                bgmActive = true,
            ),
        )

        assertEquals("林月 · 晓晓", formatted.title)
        assertEquals(secretSentence, formatted.text)
        assertEquals("诡秘之主 · 第 3/18 段 · 伴乐", formatted.subText)
        assertFalse(formatted.publicTitle.contains("走廊尽头"))
        assertFalse(formatted.publicText.contains("走廊尽头"))
        assertEquals("第 3/18 段 · 林月 · 晓晓", formatted.publicText)
    }

    @Test
    fun formatSystemTtsIncludesFallbackAndKeepsPublicVersionClean() {
        val formatted = NotificationFormatter.formatPlayback(
            PlaybackNotificationState(
                source = PlaybackNotificationSource.SYSTEM_TTS,
                speaker = "旁白",
                voiceName = "云希",
                sentence = "夜雨淅淅沥沥地敲打在窗棂上。",
                ruleName = "默认规则",
                fallbackReason = "在线服务超时，已切换本地音色",
            ),
        )

        assertEquals("旁白 · 云希", formatted.title)
        assertEquals("夜雨淅淅沥沥地敲打在窗棂上。", formatted.text)
        assertNotNull(formatted.bigText)
        assertTrue(formatted.bigText!!.contains("临时回落：在线服务超时"))
        val sub = formatted.subText
        assertNotNull(sub)
        assertTrue(sub!!.contains("默认规则"))
        assertTrue(sub.contains("已回落备用音色"))
        assertFalse(formatted.publicText.contains("夜雨"))
    }

    @Test
    fun formatForwardSwitchesBetweenBusyRecentIdleAndPureIdle() {
        val baseTime = 1_000_000L
        val busy = NotificationFormatter.formatForward(
            ForwardNotificationSnapshot(
                host = "127.0.0.1",
                port = 8080,
                running = true,
                activeRequests = 2,
                queuedRequests = 1,
                speaker = "陈默",
                voiceName = "云扬",
                sentence = "“把账本交给王大人，今晚之前必须送到。”",
                lastActiveAtMs = baseTime,
            ),
            nowMs = baseTime,
        )
        assertEquals("正在合成 · 陈默 · 云扬 · 2 路 · 排队 1", busy.title)
        assertTrue(busy.text.contains("把账本交给王大人"))
        assertTrue(busy.bigText!!.contains("127.0.0.1:8080"))
        assertFalse(busy.bigText.contains("本次已合成"))
        assertFalse(busy.publicText.contains("账本"))

        val recentIdle = NotificationFormatter.formatForward(
            ForwardNotificationSnapshot(
                host = "127.0.0.1",
                port = 8080,
                running = true,
                activeRequests = 0,
                queuedRequests = 0,
                speaker = "陈默",
                voiceName = "云扬",
                sentence = "“把账本交给王大人，今晚之前必须送到。”",
                lastActiveAtMs = baseTime,
            ),
            nowMs = baseTime + 30_000L,
        )
        assertEquals("HTTP 转发 · 待机", recentIdle.title)
        assertEquals("127.0.0.1:8080 · 上次：陈默 · 云扬", recentIdle.text)
        assertFalse(recentIdle.text.contains("账本"))
        assertNull(recentIdle.bigText)

        val longIdle = NotificationFormatter.formatForward(
            ForwardNotificationSnapshot(
                host = "127.0.0.1",
                port = 8080,
                running = true,
                activeRequests = 0,
                queuedRequests = 0,
                speaker = "陈默",
                voiceName = "云扬",
                sentence = "“把账本交给王大人。”",
                lastActiveAtMs = baseTime,
            ),
            nowMs = baseTime + NotificationFormatter.FORWARD_IDLE_CLEAR_MS + 1_000L,
        )
        assertEquals("HTTP 转发 · 待机", longIdle.title)
        assertEquals("监听 127.0.0.1:8080", longIdle.text)
        assertNull(longIdle.bigText)
        assertEquals("监听 127.0.0.1:8080", longIdle.publicText)
    }

    @Test
    fun forwardStartsIdleWithoutPlaybackHints() {
        val idle = ForwardNotificationSnapshot("127.0.0.1", 8888, running = true)
        val ready = NotificationFormatter.formatForward(idle, 1000)
        assertEquals("HTTP 转发 · 待机", ready.title)
        assertEquals("监听 127.0.0.1:8888", ready.text)
        assertNull(ready.bigText)

        val noAddress = NotificationFormatter.formatForward(idle.copy(host = "", port = 0), 1000)
        assertEquals("等待新请求", noAddress.text)
        assertNull(noAddress.bigText)
    }

    @Test
    fun throttleAllowsFirstAndImmediateUpdatesAndBatchesBurst() {
        val throttle = NotificationThrottle(minIntervalMs = 380L)
        assertEquals(0L, throttle.delayBeforeEmit(nowMs = 1_000L))
        throttle.markEmitted(1_000L)

        assertEquals(280L, throttle.delayBeforeEmit(nowMs = 1_100L))
        assertEquals(0L, throttle.delayBeforeEmit(nowMs = 1_100L, immediate = true))
        assertEquals(0L, throttle.delayBeforeEmit(nowMs = 1_380L))

        throttle.reset()
        assertEquals(0L, throttle.delayBeforeEmit(nowMs = 1_390L))
    }

    @Test
    fun screenOffSuppressionAndIdleClearDelayFollowForwardPowerContract() {
        // 灭屏且已有首帧通知时，抑制非关键台词滚动刷新；亮屏或 immediate 强制刷新始终放行
        assertTrue(shouldSkipScreenOffForwardNotification(interactive = false, immediate = false, hasRendered = true))
        assertFalse(shouldSkipScreenOffForwardNotification(interactive = false, immediate = false, hasRendered = false))
        assertFalse(shouldSkipScreenOffForwardNotification(interactive = false, immediate = true, hasRendered = true))
        assertFalse(shouldSkipScreenOffForwardNotification(interactive = true, immediate = false, hasRendered = true))

        val base = 1_000_000L
        assertEquals(
            90_000L,
            forwardIdleClearDelayMs(
                running = true,
                activeRequests = 0,
                queuedRequests = 0,
                lastActiveAtMs = base,
                nowMs = base + 30_000L,
            ),
        )
        assertNull(
            forwardIdleClearDelayMs(
                running = true,
                activeRequests = 1,
                queuedRequests = 0,
                lastActiveAtMs = base,
                nowMs = base + 30_000L,
            ),
        )
        assertNull(
            forwardIdleClearDelayMs(
                running = true,
                activeRequests = 0,
                queuedRequests = 0,
                lastActiveAtMs = base,
                nowMs = base + NotificationFormatter.FORWARD_IDLE_CLEAR_MS,
            ),
        )
        assertNull(
            forwardIdleClearDelayMs(
                running = false,
                activeRequests = 0,
                queuedRequests = 0,
                lastActiveAtMs = base,
                nowMs = base + 10_000L,
            ),
        )
    }
}
