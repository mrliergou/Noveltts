package app.noveltts.data.online

import app.noveltts.data.backup.BackupManager
import app.noveltts.data.config.RuleImportStrategy
import app.noveltts.domain.RuleSet
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class OnlineServiceTest {
    private val service = OnlineService(id = "service-test")
    private fun fails(action: () -> Unit) { assertTrue(runCatching(action).isFailure) }
    private fun withStore(action: (OnlineServiceStore, java.io.File) -> Unit) {
        val dir = Files.createTempDirectory("noveltts-services-").toFile()
        try { action(OnlineServiceStore(dir), dir) } finally { dir.deleteRecursively() }
    }

    @Test fun defaultsNeedOnlyAKeyAndHaveDistinctNarrationAndDialoguePresets() {
        val ready = service.validate()
        assertEquals(9, ready.voices.size)
        assertEquals(9, ready.voices.map { it.remoteId }.distinct().size)
        assertEquals("白桦", ready.voices[0].remoteId)
        assertEquals("冰糖", ready.voices[1].remoteId)
        assertTrue(ready.voices.take(2).all { it.instruction.isNotBlank() })
        assertEquals("mimo-key", ready.connection().auth)
        assertEquals("mimo-v2.5-tts", ready.connection().model)
        assertEquals(60, ready.connection().timeoutSec)
    }

    @Test fun baseUrlsNormalizeWithoutDuplicatingVersionOrPath() {
        listOf("https://example.test", "https://example.test/", "https://example.test/v1/", "https://example.test/v1/chat/completions").forEach {
            assertEquals("https://example.test/v1/chat/completions", MimoDefaults.endpoint(it))
        }
        val custom = service.copy(endpoint = "https://example.test:444/proxy/v1/").connection()
        assertEquals("https://example.test:444", custom.origin)
        assertEquals("/proxy/v1/chat/completions", custom.path)
    }

    @Test fun insecureOrCredentialBearingEndpointsAndUnimplementedModelsAreRejected() {
        listOf("http://example.test", "https://user:password@example.test", "https://example.test?key=secret", "https://example.test/#token", "https://example.test/v1/audio/speech").forEach {
            fails { service.copy(endpoint = it).validate() }
        }
        listOf("//other.test/voices", "/../voices", "/voices?key=secret").forEach { fails { service.copy(catalogPath = it).validate() } }
        // Model validation checks syntax only (no name-based lockouts for future models or providers).
        listOf("", "bad model with space", "bad/model").forEach { fails { service.copy(model = it).validate() } }
        listOf("mimo-v2.5-tts-voiceclone", "mimo-v2-flash", "gemini-2.5-flash-preview-tts", "chirp3-hd", "my-relay-alias").forEach {
            assertEquals(it, service.copy(model = it).validate().model)
        }
        assertEquals(ModelTier.RECOMMENDED, OnlineModelAdvisor.advise("mimo-v2.5-tts", endpoint = MimoDefaults.ENDPOINT).tier)
        assertEquals(ModelTier.RECOMMENDED, OnlineModelAdvisor.advise("gemini-2.5-flash-preview-tts").tier)
        assertEquals(ModelTier.NEUTRAL, OnlineModelAdvisor.advise("my-relay-alias").tier)
        assertEquals(ModelTier.CAUTION, OnlineModelAdvisor.advise("dall-e-3").tier)
        assertEquals(ModelTier.CAUTION, OnlineModelAdvisor.advise("mimo-v2.5-tts-voiceclone").tier)
    }

    @Test fun discoveryPreservesEditsDisabledVoicesAndStableIds() {
        val edited = service.voices.first().copy(name = "我的旁白", volume = .4f, instruction = "轻声朗读", enabled = false)
        val original = service.copy(voices = listOf(edited))
        val refreshed = original.withDiscovered(MimoDefaults.voices)
        assertEquals(edited, refreshed.voices.first())
        assertEquals(9, refreshed.voices.size)
        assertEquals(refreshed, refreshed.withDiscovered(MimoDefaults.voices))
        val collision = original.withDiscovered(listOf(edited.copy(remoteId = "新音色")))
        assertNotEquals(collision.voices.first().id, collision.voices.last().id)
    }

    @Test fun configurationRoundTripsWithoutCredentialFields() {
        val json = OnlineServiceJson.encode(listOf(service))
        assertEquals(listOf(service), OnlineServiceJson.decode(json))
        val row = JSONObject(json).getJSONArray("services").getJSONObject(0)
        assertFalse(row.has("key")); assertFalse(row.has("apiKey")); assertFalse(row.has("credentials"))
    }

    @Test fun malformedTypesBoundsAndDuplicateIdsCannotReplaceConfiguration() {
        val json = OnlineServiceJson.encode(listOf(service))
        fails { OnlineServiceJson.decode(JSONObject(json).put("schema", "1").toString()) }
        listOf("enabled" to "true", "timeoutSec" to 30.5, "name" to 17).forEach { (field, value) ->
            val root = JSONObject(json)
            root.getJSONArray("services").getJSONObject(0).put(field, value)
            fails { OnlineServiceJson.decode(root.toString()) }
        }
        fails { OnlineServiceJson.encode(listOf(service, service)) }
        fails { service.copy(voices = listOf(service.voices.first().copy(locale = ""))).validate() }
        fails { service.copy(voices = listOf(service.voices.first().copy(volume = Float.NaN))).validate() }
        fails { service.copy(voices = List(129) { ServiceVoice("v$it", "$it", "$it") }).validate() }
        fails { OnlineServiceJson.decode(" ".repeat(OnlineServiceJson.MAX_BYTES + 1)) }
    }

    @Test fun saveEditAndDeleteUseRevisionsAndPreserveVoiceIdentity() = withStore { store, _ ->
        val first = store.save(service, null)
        val next = store.save(first.copy(name = "新名称"), first.revision)
        assertNotEquals(first.revision, next.revision)
        assertEquals(first.voices, next.voices)
        assertFalse(store.current(first.id, first.revision))
        assertTrue(store.current(next.id, next.revision))
        fails { store.save(first, first.revision) }
        fails { store.delete(first) }
        assertEquals(listOf(next), store.load())
        store.delete(next)
        assertTrue(store.load().isEmpty())
        fails { store.save(next, next.revision) }
    }

    @Test fun disablingAServiceInvalidatesAnInFlightSnapshot() = withStore { store, _ ->
        val first = store.save(service, null)
        val disabled = store.save(first.copy(enabled = false), first.revision)
        assertFalse(store.current(first.id, first.revision))
        assertFalse(store.current(disabled.id, disabled.revision))
    }

    @Test fun separateServiceEditsDoNotReplaceEachOthersUpdates() = withStore { store, dir ->
        val a = store.save(service, null)
        val secondStore = OnlineServiceStore(dir)
        val b = secondStore.save(service.copy(id = "service-second"), null)
        val changed = store.save(a.copy(name = "A changed"), a.revision)
        val other = secondStore.save(b.copy(name = "B changed"), b.revision)
        assertEquals(setOf(changed, other), store.load().toSet())
    }

    @Test fun rejectedCredentialTransactionPreservesConfigurationForSaveAndDelete() = withStore { store, dir ->
        val first = store.save(service, null)
        val before = java.io.File(dir, OnlineServiceStore.FILE).readBytes()
        fails { store.save(first.copy(name = "不得写入"), first.revision) { error("credential write failed") } }
        fails { store.delete(first) { error("credential delete failed") } }
        assertArrayEquals(before, java.io.File(dir, OnlineServiceStore.FILE).readBytes())
        assertEquals(listOf(first), store.load())
        assertFalse(dir.listFiles()!!.any { it.extension == "tmp" })
    }

    @Test fun corruptionNeverBecomesAnEmptyServiceList() = withStore { store, dir ->
        store.save(service, null)
        val target = java.io.File(dir, OnlineServiceStore.FILE)
        target.writeText("broken")
        fails { store.load() }
        fails { store.save(service.copy(id = "service-other"), null) }
        assertEquals("broken", target.readText())
    }

    @Test fun voiceSpeedAndPitchRoundTripAndLegacyJsonDefaultsToOne() {
        val tuned = service.copy(voices = listOf(service.voices.first().copy(speed = 1.35f, pitch = 0.9f)))
        val encoded = OnlineServiceJson.encode(listOf(tuned))
        assertEquals(listOf(tuned), OnlineServiceJson.decode(encoded))
        val legacyRoot = JSONObject(encoded)
        val voiceObj = legacyRoot.getJSONArray("services").getJSONObject(0).getJSONArray("voices").getJSONObject(0)
        voiceObj.remove("speed")
        voiceObj.remove("pitch")
        val decodedLegacy = OnlineServiceJson.decode(legacyRoot.toString()).single().voices.single()
        assertEquals(1f, decodedLegacy.speed, 0.0001f)
        assertEquals(1f, decodedLegacy.pitch, 0.0001f)
        fails { service.copy(voices = listOf(service.voices.first().copy(speed = 5f))).validate() }
        fails { service.copy(voices = listOf(service.voices.first().copy(pitch = 0.1f))).validate() }
    }

    @Test fun backupsRoundTripPresetsAndOldBackupsLeaveThemAbsent() {
        fun export(services: List<OnlineService>?) = BackupManager.exportJson(RuleSet(emptyList(), emptyList()), RuleSet(emptyList(), emptyList()),
            emptyMap(), onlineServices = services)
        assertEquals(listOf(service), BackupManager.parse(export(listOf(service))).onlineServices)
        assertNull(BackupManager.parse(export(null)).onlineServices)
        assertEquals(emptyList<OnlineService>(), BackupManager.parse(export(emptyList())).onlineServices)
        fails { BackupManager.parse(JSONObject(export(null)).put("onlineServices", JSONObject.NULL).toString()) }
    }

    @Test fun restoreMergesByIdAndDoesNotResurrectOldRequestRevisions() = withStore { store, _ ->
        val first = store.save(service, null)
        val incoming = first.copy(name = "恢复的预设")
        store.restore(listOf(incoming), RuleImportStrategy.SKIP, store.fingerprint(), false)
        assertEquals(first, store.load().single())
        store.restore(listOf(incoming), RuleImportStrategy.OVERWRITE, store.fingerprint(), false)
        val restored = store.load().single()
        assertEquals(incoming.name, restored.name)
        assertEquals(incoming.voices, restored.voices)
        assertNotEquals(incoming.revision, restored.revision)
        store.restore(emptyList(), RuleImportStrategy.REPLACE_ALL, store.fingerprint(), false)
        assertTrue(store.load().isEmpty())
    }

    @Test fun staleRestoreIsRejectedAndExplicitRepairKeepsCorruptBytes() = withStore { store, dir ->
        val fingerprint = store.fingerprint()
        store.save(service, null)
        fails { store.restore(emptyList(), RuleImportStrategy.REPLACE_ALL, fingerprint, false) }
        val target = java.io.File(dir, OnlineServiceStore.FILE)
        target.writeText("broken")
        fails { store.restore(listOf(service), RuleImportStrategy.REPLACE_ALL, store.fingerprint(), false) }
        store.restore(listOf(service), RuleImportStrategy.REPLACE_ALL, store.fingerprint(), true)
        assertEquals(service.id, store.load().single().id)
        assertEquals("broken", dir.listFiles()!!.single { it.name.contains("before-recovery") }.readText())
    }

    @Test fun multiKeyPoolRoundTripsWithoutSecretsAndLegacyDefaultsToSingleSlot() {
        val multi = service.copy(
            keyStrategy = KeySelectionStrategy.FAILOVER,
            fixedKeyId = "k-b",
            keySlots = listOf(
                ServiceKeySlot("default", "主账号", enabled = true, dailyCharLimit = 50_000),
                ServiceKeySlot("k-b", "备用账号", enabled = true, dailyTokenLimit = 200_000, minBalance = 2.5),
            ),
        )
        val json = OnlineServiceJson.encode(listOf(multi))
        assertEquals(listOf(multi), OnlineServiceJson.decode(json))
        assertFalse(json.contains("apiKey"))
        assertFalse(json.contains("secret"))
        val legacy = OnlineServiceJson.decode(OnlineServiceJson.encode(listOf(service))).single()
        assertEquals(1, legacy.effectiveKeySlots.size)
        assertEquals(ServiceKeySlot.DEFAULT_ID, legacy.effectiveKeySlots.single().id)
        fails { service.copy(fixedKeyId = "missing").validate() }
        fails { service.copy(keySlots = List(ServiceKeySlot.MAX_KEYS + 1) { ServiceKeySlot("k$it") }).validate() }
    }
}
