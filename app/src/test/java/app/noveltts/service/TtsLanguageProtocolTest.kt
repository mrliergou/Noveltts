package app.noveltts.service

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class TtsLanguageProtocolTest {
    @Test fun checkUsesLocalesAndDeduplicatesAcrossAvailability() {
        val result = TtsLanguageProtocol.check(listOf(
            TtsLanguageProtocol.Language("zh-CN", true), TtsLanguageProtocol.Language("zh-CN", true),
            TtsLanguageProtocol.Language("zh-CN", false), TtsLanguageProtocol.Language("en-US", false),
            TtsLanguageProtocol.Language("multitts:vp-123:edgetts:zh-CN-XiaoxiaoNeural", true)))
        assertEquals(listOf("zho-CHN"), result.available)
        assertEquals(listOf("eng-USA"), result.unavailable)
    }
    @Test fun unknownAndEmptyLanguagesNeverReachSystemSettings() {
        assertNull(TtsLanguageProtocol.identifier(""))
        assertNull(TtsLanguageProtocol.identifier("xx-YY"))
        assertEquals("eng", TtsLanguageProtocol.identifier("en"))
        assertTrue(TtsLanguageProtocol.check(emptyList()).available.isEmpty())
    }
    @Test fun matchesIsoTwoAndThreeLetterCodes() {
        assertTrue(TtsLanguageProtocol.matches(Locale.SIMPLIFIED_CHINESE, "zho", "CHN", ""))
        assertTrue(TtsLanguageProtocol.matches(Locale.US, "en", "US", null))
        assertFalse(TtsLanguageProtocol.matches(Locale.US, "zho", "CHN", null))
    }
}
