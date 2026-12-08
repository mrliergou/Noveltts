package app.noveltts.data

import app.noveltts.data.voicepack.VoiceCatalog
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceCatalogTest {
    @Test fun emptyResultsAreCachedAndRevisionAndExpiryReload() {
        var reads = 0
        var revision = 0L
        var clock = 0L
        val catalog = VoiceCatalog(load = { reads++; emptyList() }, revision = { revision }, now = { clock })
        repeat(10) { catalog.voices() }
        assertEquals(1, reads)
        revision++
        catalog.voices()
        assertEquals(2, reads)
        clock = 5_000_000_000L
        catalog.voices()
        assertEquals(3, reads)
    }

    @Test fun mutationDuringScanDoesNotPublishAsCurrent() {
        var reads = 0
        var revision = 0L
        val catalog = VoiceCatalog(load = { reads++; revision++; emptyList() }, revision = { revision })
        catalog.voices()
        catalog.voices()
        assertEquals(2, reads)
    }
}