package app.noveltts.data.voicepack

import app.noveltts.data.backup.BackupManager
import app.noveltts.data.online.MimoDefaults
import app.noveltts.domain.RuleSet
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoiceFiltersAndOverridesTest {
    @get:Rule val temp = TemporaryFolder()

    private fun voice(
        id: String = "one", pack: String = "a", service: String? = null, online: Boolean = false,
        gender: Int = 2, locale: String = "zh-CN", favorite: Boolean = false, usable: Boolean = true,
    ) = VoiceDescriptor(
        "noveltts:$pack:engine:$id", pack, "Same name", "engine", id, "", id, locale, gender, online,
        24000, 1f, 1f, 1f, "", false, usable, null, serviceId = service, favorite = favorite,
    )

    @Test
    fun filtersMatchSourcesPersistenceReconciliationAndBatchSelection() {
        val voices = listOf(voice(), voice(pack = "b"), voice(pack = "a", service = "a", online = true))
        assertEquals(3, voiceSources(voices).size)
        assertEquals(listOf(voices[0]), voices.filter { VoiceFilters(source = "pack:a").matches(it) })
        assertEquals(listOf(voices[2]), voices.filter { VoiceFilters(source = "service:a").matches(it) })

        val unknown = voice(gender = 0, locale = "")
        assertTrue(VoiceFilters(gender = -1, locale = UNKNOWN_VOICE_LOCALE).matches(unknown))
        assertFalse(VoiceFilters(gender = -1).matches(voice()))

        val expected = VoiceFilters("service:a", VoiceConnectivity.ONLINE, true, "en-US", -1, cost = VoiceCostFilter.FREE_PLAN)
        assertEquals(expected, VoiceFilters.decode(expected.encode()))
        assertEquals(VoiceFilters(), VoiceFilters.decode(listOf("bad", "future", "bad", "", "99")))

        val reconcileTarget = VoiceFilters(source = "pack:a", favorites = true)
        assertEquals(reconcileTarget, reconcileTarget.reconcile(emptySet(), false))
        assertEquals(reconcileTarget.copy(source = ""), reconcileTarget.reconcile(setOf("service:a"), true))

        val selected = (1..63).map { "bound:$it" }
        assertEquals(64, addVisibleVoices(selected, listOf(voice()), 64).ids.size)
        assertTrue(addVisibleVoices(selected, listOf(voice(), voice("two")), 64).exceedsLimit)
        assertEquals(listOf("missing", voice("two").systemName), removeVisibleVoices(listOf("missing", voice().systemName, voice("two").systemName), listOf(voice())))

        val serviceOnly = VoiceFilters(source = "pack:p", connectivity = VoiceConnectivity.OFFLINE).withSourceKind(VoiceSourceKind.SERVICE)
        assertEquals(VoiceSourceKind.SERVICE, serviceOnly.sourceKind)
        assertEquals("", serviceOnly.source)
        assertEquals(VoiceConnectivity.ALL, serviceOnly.connectivity)
    }

    @Test
    fun networkCountsSeparateSourcesEvenWithTheSameNameAndId() {
        val offline = voice(usable = false).copy(licenseRequired = true)
        val hidden = voice("hidden", online = true, usable = false).copy(userEnabled = false)
        val service = voice("external", service = "a", online = true, usable = false)
        val sources = voiceSources(listOf(offline, hidden, service, voice(pack = "b"))).associateBy { it.key }
        val mixed = sources.getValue("pack:a")
        assertEquals(VoiceNetworkCounts(1, 1), mixed.network)
        assertEquals(2, mixed.count)
        assertEquals("混合 · 离线 1 · 在线 1", mixed.network.summary)
        assertEquals("在线 · 1 个音色", sources.getValue("service:a").network.summary)
        assertEquals("离线 · 1 个音色", sources.getValue("pack:b").network.summary)
        assertEquals("在线服务", sources.getValue("service:a").kind)
    }

    @Test
    fun filteringPacksKeepsMixedPacksInBothResultsAndUnregisteredOnlyInAll() {
        val empty = emptyList<VoiceDescriptor>().networkCounts()
        val mixed = listOf(voice(), voice("remote", online = true)).networkCounts()
        val offline = listOf(voice()).networkCounts()
        val online = listOf(voice(online = true)).networkCounts()
        val packs = listOf(offline, empty, mixed, online)
        assertEquals("暂无已注册音色", empty.label)
        assertEquals(packs, packs.filter { it.includes(VoiceConnectivity.ALL) })
        assertEquals(listOf(offline, mixed), packs.filter { it.includes(VoiceConnectivity.OFFLINE) })
        assertEquals(listOf(mixed, online), packs.filter { it.includes(VoiceConnectivity.ONLINE) })

        val unknown = PackVoice("legacy", "未接入音色")
        assertTrue(VoiceFilters().matchesDeclared(unknown))
        assertFalse(VoiceFilters(connectivity = VoiceConnectivity.OFFLINE).matchesDeclared(unknown))
        assertFalse(VoiceFilters(connectivity = VoiceConnectivity.ONLINE).matchesDeclared(unknown.copy(isOnline = true)))
    }

    @Test
    fun selectingASourceClearsOnlyConflictingNetworkFilters() {
        val offline = voice(favorite = true)
        val remote = voice("online", online = true, favorite = true)
        val onlinePack = remote.copy(packId = "b")
        val sources = voiceSources(listOf(offline, remote, onlinePack)).associateBy { it.key }
        val filters = VoiceFilters.decode(listOf("", "OFFLINE", "true", "", "-2"))
        assertEquals(0, filters.activeDetailCount())
        assertEquals(3, filters.copy(locale = "zh-CN", gender = 2, cost = VoiceCostFilter.PAID).activeDetailCount())
        val mixed = filters.withSource(sources.getValue("pack:a"))
        assertTrue(mixed.matches(offline))
        assertFalse(mixed.matches(remote))
        assertEquals(VoiceConnectivity.OFFLINE, mixed.withSource(null).connectivity)
        val switched = mixed.withSource(sources.getValue("pack:b"))
        assertEquals(VoiceConnectivity.ALL, switched.connectivity)
        assertTrue(switched.favorites)
        assertTrue(switched.matches(onlinePack))
        assertFalse(switched.matches(remote))
        assertEquals(switched, VoiceFilters.decode(switched.encode()))
    }

    @Test
    fun voiceOverridesPersistOptimisticallyAndApplyOnlyConfiguredFields() {
        val id = "noveltts:pack:edgetts:voice"
        val directory = temp.newFolder()
        val store = VoiceOverrides(directory)
        val value = VoiceOverride(alias = "My voice", favorite = true, enabled = false, pitch = 1.5f)
        store.save(id, value, null)
        assertEquals(mapOf(id to value), store.load())
        val backup = BackupManager.exportJson(RuleSet(), RuleSet(), emptyMap(), voiceOverrides = store.load())
        assertEquals(store.load(), BackupManager.parse(backup).voiceOverrides)

        assertThrows(IllegalStateException::class.java) { store.save(id, VoiceOverride(alias = "stale"), null) }
        File(directory, VoiceOverrides.FILE).writeText("{\"schema\":99,\"entries\":{}}")
        assertThrows(IllegalArgumentException::class.java) { store.save(id, VoiceOverride(), null) }

        val rawVoice = VoiceDescriptor(id, "p", "p", "edgetts", "v", "v", "Original", "zh-CN", 2, true, 24000, 1.2f, 1.1f, 0.8f, "", false, true, null, contentRevision = "rev")
        val metadata = VoiceOverride(alias = "Alias", favorite = true).apply(rawVoice)
        assertEquals(rawVoice.defaultSpeed, metadata.defaultSpeed)
        assertFalse(VoiceOverride(enabled = false).apply(rawVoice).usable)
        assertEquals(1.5f, VoiceOverride(rate = 1.5f).apply(rawVoice).defaultSpeed)
        assertNull(BackupManager.parse(BackupManager.exportJson(RuleSet(), RuleSet(), emptyMap())).voiceOverrides)
        assertThrows(IllegalArgumentException::class.java) { VoiceOverrides.encode(mapOf(id to VoiceOverride(pitch = 4f))) }
    }

    @Test
    fun voiceCostsClassifyOfficialHttpsEndpointsAndOfflineLicenseGuidance() {
        val mimo = OnlineConnection("https://api.xiaomimimo.com", "bearer", "/v1/chat/completions", model = MimoDefaults.MODEL)
        val mimoInfo = VoiceCosts.describe(OnlinePack.MIMO, mimo)
        assertTrue(mimoInfo.freePlan)
        assertEquals("2026-12-01", mimoInfo.checkedOn)

        for (custom in listOf("https://example.org", "http://api.xiaomimimo.com", "https://api.xiaomimimo.com:8443", "https://user@api.xiaomimimo.com")) {
            assertTrue(custom, VoiceCosts.describe(OnlinePack.MIMO, mimo.copy(origin = custom)).matches(VoiceCostFilter.UNKNOWN))
        }
        assertFalse(VoiceCosts.describe(OnlinePack.MIMO, mimo.copy(model = "future-model")).freePlan)

        val azure = VoiceCosts.describe(OnlinePack.AZURE, mimo.copy(origin = "https://eastasia.tts.speech.microsoft.com"))
        assertTrue(azure.matches(VoiceCostFilter.FREE_PLAN) && azure.matches(VoiceCostFilter.PAID))
        assertTrue(VoiceCosts.describe(OnlinePack.BAIDU, OnlinePack.baidu).paid)
        assertTrue(VoiceCosts.describe("edgetts", null).matches(VoiceCostFilter.UNKNOWN))

        val offline = VoiceCosts.describe("microsoft", null, online = false, licenseRequired = true)
        assertTrue(offline.matches(VoiceCostFilter.OFFLINE))
        assertTrue(offline.label.contains("需许可证"))
        assertTrue(offline.conditions.contains("license.txt"))
    }
}
