package app.noveltts.data.voicepack

import app.noveltts.data.online.OnlineService
import app.noveltts.data.online.OnlineServiceJson
import app.noveltts.data.online.OnlineServiceStore
import app.noveltts.data.online.ServiceVoice
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files

class VoiceCurationRepositoryTest {
    private fun voice(
        id: String,
        serviceId: String? = null,
        enabled: Boolean = true,
        favorite: Boolean = false,
    ) = VoiceDescriptor(
        systemName = if (serviceId == null) "noveltts:pack-1:edge:$id" else "noveltts:$serviceId:mimo:$id",
        packId = serviceId ?: "pack-1",
        packName = serviceId ?: "Test pack",
        engineCode = if (serviceId == null) "edge" else "mimo",
        voiceCode = id,
        param = id,
        displayName = id,
        localeTag = "zh-CN",
        gender = -1,
        isOnline = true,
        sampleRate = 24000,
        defaultSpeed = 1f,
        defaultPitch = 1f,
        defaultVolume = 1f,
        description = "",
        licenseRequired = false,
        usable = enabled,
        modelDirectory = null,
        favorite = favorite,
        userEnabled = enabled,
        serviceId = serviceId,
    )

    private fun withDirectory(action: (java.io.File) -> Unit) {
        val directory = Files.createTempDirectory("voice-curation-").toFile()
        try { action(directory) } finally { directory.deleteRecursively() }
    }

    @Test fun onlineFavoriteRemainsBackwardCompatibleWithLegacyServiceJson() {
        val encoded = JSONObject(OnlineServiceJson.encode(listOf(OnlineService(id = "service-test"))))
        val voices = encoded.getJSONArray("services").getJSONObject(0).getJSONArray("voices")
        for (index in 0 until voices.length()) voices.getJSONObject(index).remove("favorite")
        assertTrue(OnlineServiceJson.decode(encoded.toString()).single().voices.all { !it.favorite })

        val malformed = JSONObject(encoded.toString())
        malformed.getJSONArray("services").getJSONObject(0).getJSONArray("voices").getJSONObject(0)
            .put("favorite", "yes")
        assertTrue(runCatching { OnlineServiceJson.decode(malformed.toString()) }.isFailure)
    }

    @Test fun mixedBatchWritesEachSourceAndBroadcastsOnceWhileKeepingServiceAvailabilitySeparate() = withDirectory { directory ->
        val store = OnlineServiceStore(directory)
        val serviceVoice = ServiceVoice(id = "voice-1", remoteId = "remote-1", name = "Voice")
        val service = store.save(
            OnlineService(id = "service-test", enabled = false, voices = listOf(serviceVoice)),
            expectedRevision = null,
        )
        val packVoice = voice("pack-voice")
        val onlineVoice = voice("voice-1", serviceId = service.id)
        val overrides = VoiceOverrides(directory)
        overrides.save(packVoice.systemName, VoiceOverride(alias = "My voice", rate = 1.25f), expected = null)
        var broadcasts = 0
        val repository = VoiceCurationRepository(directory) { broadcasts++ }

        val changed = repository.apply(
            listOf(packVoice, onlineVoice),
            VoiceCurationPatch(enabled = false, favorite = true, gender = 2),
        )

        assertEquals(2, changed)
        assertEquals(1, broadcasts)
        val packOverride = overrides.load().getValue(packVoice.systemName)
        assertEquals("My voice", packOverride.alias)
        assertEquals(1.25f, packOverride.rate!!, 0f)
        assertFalse(packOverride.enabled)
        assertTrue(packOverride.favorite)
        assertEquals(2, packOverride.gender)

        val saved = store.load().single()
        assertFalse("Service-level availability remains disabled", saved.enabled)
        assertFalse(saved.voices.single().enabled)
        assertTrue(saved.voices.single().favorite)
        assertEquals(2, saved.voices.single().gender)
        assertTrue("Curation changes service revision for optimistic editors", saved.revision != service.revision)
    }

    @Test fun noOpDoesNotWriteOrBroadcastAndDefaultPackOverrideIsPruned() = withDirectory { directory ->
        var broadcasts = 0
        val repository = VoiceCurationRepository(directory) { broadcasts++ }
        val voice = voice("voice-1")
        val hide = VoiceCurationPatch(enabled = false, favorite = true)
        assertEquals(1, repository.apply(listOf(voice), hide))
        assertEquals(0, repository.apply(listOf(voice), hide))
        assertEquals(1, broadcasts)
        assertEquals(1, repository.apply(listOf(voice), VoiceCurationPatch(enabled = true, favorite = false)))
        assertEquals(2, broadcasts)
        assertTrue(VoiceOverrides(directory).load().isEmpty())
    }

    @Test fun staleOnlineTargetFailsBeforeWritingPackChanges() = withDirectory { directory ->
        val store = OnlineServiceStore(directory)
        store.save(
            OnlineService(id = "service-test", voices = listOf(ServiceVoice("voice-1", "remote-1", "Voice"))),
            expectedRevision = null,
        )
        var broadcasts = 0
        val repository = VoiceCurationRepository(directory) { broadcasts++ }
        val packVoice = voice("pack-voice")
        val staleOnlineVoice = voice("removed-voice", serviceId = "service-test")

        assertTrue(runCatching {
            repository.apply(listOf(packVoice, staleOnlineVoice), VoiceCurationPatch(favorite = true))
        }.isFailure)
        assertTrue(VoiceOverrides(directory).load().isEmpty())
        assertFalse(store.load().single().voices.single().favorite)
        assertEquals(0, broadcasts)
    }

    @Test fun repositoryPatchNullPreservesGenderAndExplicitUnmarkedUsesMinusOne() = withDirectory { directory ->
        val overrides = VoiceOverrides(directory)
        val voice = voice("voice-1")
        overrides.save(voice.systemName, VoiceOverride(gender = 2), expected = null)
        val repository = VoiceCurationRepository(directory) { }
        repository.apply(listOf(voice), VoiceCurationPatch(favorite = true))
        assertEquals(2, overrides.load().getValue(voice.systemName).gender)
        repository.apply(listOf(voice), VoiceCurationPatch(gender = -1))
        assertEquals(-1, overrides.load().getValue(voice.systemName).gender)
    }

    @Test fun mimoLocalePresetKeepsUnknownDefaultAndHidesOnlyFourEnglishVoices() {
        val service = OnlineService(id = "service-mimo")
        val voices = service.voices.map { voice -> service.voiceDescriptor(voice, "account", null) }
        val hidden = VoiceLocaleCuration.targetsForPreset(voices, VoiceHidePreset.ONLY_ZH_CN)
        assertEquals(setOf("mia", "chloe", "milo", "dean"), voices.filter { it.systemName in hidden }.map { it.voiceCode }.toSet())
        assertFalse("mimo-default" in voices.filter { it.systemName in hidden }.map { it.voiceCode })
        assertEquals(5, voices.count { it.systemName !in hidden })
    }
    @Test fun draftPreviewNeverPublishesEphemeralSynthesisResultsAsSavedVoiceEvidence() {
        val service = OnlineService(id = "service-draft-evidence")
        val descriptor = service.voiceDescriptor(service.voices.first(), "account", null).copy(draftPreview = true)
        assertFalse(OnlineVoiceAccess.record(descriptor, 200))
        assertNull(OnlineVoiceAccess.status(service.id, service.revision, "account", descriptor.engineCode, descriptor.voiceCode))
    }}
