package app.noveltts.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StatefulIconsTest {

    @Test
    fun ambienceIndicatorCoversFourStatesAndBgmWarnings() {
        val off = AmbienceIndicator.resolve(
            chapterSfxEnabled = false,
            bgmEnabled = false,
            bgmTrackCount = 0,
            bgmMissingPermissionCount = 0,
            bgmLastError = null,
        )
        assertFalse(off.anyOn)
        assertFalse(off.bothOn)
        assertFalse(off.showBgmBadge)
        assertFalse(off.bgmWarning)
        assertEquals("氛围与音效，未开启", off.contentDescription)

        val sfxOnly = AmbienceIndicator.resolve(
            chapterSfxEnabled = true,
            bgmEnabled = false,
            bgmTrackCount = 0,
            bgmMissingPermissionCount = 0,
            bgmLastError = null,
        )
        assertTrue(sfxOnly.anyOn)
        assertFalse(sfxOnly.bothOn)
        assertFalse(sfxOnly.showBgmBadge)
        assertFalse(sfxOnly.bgmWarning)
        assertEquals("氛围与音效，切章音效已开启", sfxOnly.contentDescription)

        val bgmOnly = AmbienceIndicator.resolve(
            chapterSfxEnabled = false,
            bgmEnabled = true,
            bgmTrackCount = 3,
            bgmMissingPermissionCount = 0,
            bgmLastError = null,
        )
        assertTrue(bgmOnly.anyOn)
        assertFalse(bgmOnly.bothOn)
        assertTrue(bgmOnly.showBgmBadge)
        assertFalse(bgmOnly.bgmWarning)
        assertEquals("氛围与音效，背景音乐已开启", bgmOnly.contentDescription)

        val both = AmbienceIndicator.resolve(
            chapterSfxEnabled = true,
            bgmEnabled = true,
            bgmTrackCount = 2,
            bgmMissingPermissionCount = 0,
            bgmLastError = null,
        )
        assertTrue(both.anyOn)
        assertTrue(both.bothOn)
        assertTrue(both.showBgmBadge)
        assertFalse(both.bgmWarning)
        assertEquals("氛围与音效，切章音效与背景音乐均已开启", both.contentDescription)

        val emptyPlaylistWarning = AmbienceIndicator.resolve(
            chapterSfxEnabled = false,
            bgmEnabled = true,
            bgmTrackCount = 0,
            bgmMissingPermissionCount = 0,
            bgmLastError = null,
        )
        assertTrue(emptyPlaylistWarning.bgmWarning)
        assertEquals("氛围与音效，背景音乐需要检查", emptyPlaylistWarning.contentDescription)

        val bothWithPermWarning = AmbienceIndicator.resolve(
            chapterSfxEnabled = true,
            bgmEnabled = true,
            bgmTrackCount = 2,
            bgmMissingPermissionCount = 1,
            bgmLastError = null,
        )
        assertTrue(bothWithPermWarning.bothOn)
        assertTrue(bothWithPermWarning.bgmWarning)
        assertEquals("氛围与音效，切章音效已开启，背景音乐需要检查", bothWithPermWarning.contentDescription)

        val errorWarning = AmbienceIndicator.resolve(
            chapterSfxEnabled = false,
            bgmEnabled = true,
            bgmTrackCount = 1,
            bgmMissingPermissionCount = 0,
            bgmLastError = "音频解码失败",
        )
        assertTrue(errorWarning.bgmWarning)
    }

    @Test
    fun forwardIconStateDistinguishesOffActiveAndWarning() {
        assertEquals(
            RuntimeIconState.OFF,
            resolveForwardIconState(enabled = false, running = false, applying = false, error = null),
        )
        assertEquals(
            RuntimeIconState.ACTIVE,
            resolveForwardIconState(enabled = true, running = true, applying = false, error = null),
        )
        assertEquals(
            RuntimeIconState.OFF,
            resolveForwardIconState(enabled = true, running = false, applying = true, error = null),
        )
        assertEquals(
            RuntimeIconState.WARNING,
            resolveForwardIconState(enabled = true, running = false, applying = false, error = "端口已占用"),
        )
    }
}
