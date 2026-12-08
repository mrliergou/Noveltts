package app.noveltts.data.config

import app.noveltts.data.backup.BackupManager
import app.noveltts.data.online.OnlineService
import app.noveltts.data.online.OnlineServiceJson
import app.noveltts.data.online.ServiceVoice
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.data.voicepack.VoiceOverride
import app.noveltts.data.voicepack.VoiceOverrides
import app.noveltts.domain.*
import app.noveltts.rules.RuleWire
import app.noveltts.ui.common.roleVoiceSummary
import app.noveltts.ui.common.voiceBindingText
import app.noveltts.ui.common.voicePreferenceStatus
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class VoicePreferenceTest {
    @get:Rule val temp = TemporaryFolder()
    private val male = "noveltts:p:fake:male"
    private val female = "noveltts:p:fake:female"
    private val unknown = "noveltts:p:fake:unknown"
    private val genders = linkedMapOf(male to 1, female to 2, unknown to -1)
    private fun voice(id: String, gender: Int, usable: Boolean = true) = VoiceDescriptor(
        id, "p", "测试包", "fake", id.substringAfterLast(':'), "", id.substringAfterLast(':'), "zh-CN",
        gender, false, 24000, 1f, 1f, 1f, "", false, usable, null,
    )
    private val voices get() = genders.map { voice(it.key, it.value) }
    private fun book(vararg characters: BookCharacter) = BookRoleProfile(
        id = "book", name = "测试书", voicePool = genders.keys.toList(), characters = characters.toList(),
    )

    @Test fun sameCategoryWinsEvenWhenItsVoiceIsAlreadyUsed() {
        val source = book(BookCharacter("one", "甲", voiceId = female),
            BookCharacter("two", "乙", voicePreference = VoicePreference.FEMALE))
        assertEquals(female, source.assignPending(genders.keys, genders).characters.last().voiceId)
    }

    @Test fun missingCategoryUsesAvailablePoolWithoutSpecialUnknownPriority() {
        val source = book(BookCharacter("one", "甲", voicePreference = VoicePreference.FEMALE))
        val available = linkedMapOf(male to 1, unknown to -1)
        assertEquals(male, source.assignPending(available.keys, available).characters.single().voiceId)
        assertEquals(unknown, source.assignPending(setOf(unknown), genders).characters.single().voiceId)
        assertEquals("", source.assignPending(emptySet(), genders).characters.single().voiceId)
    }

    @Test fun unspecifiedAndAnyAllocateNormallyAndNoExistingBindingChanges() {
        val source = book(BookCharacter("one", "甲"), BookCharacter("two", "乙", voicePreference = VoicePreference.ANY))
        val assigned = source.assignPending(genders.keys, genders)
        assertEquals(listOf(male, female), assigned.characters.map { it.voiceId })
        val changed = assigned.copy(characters = assigned.characters.map { it.copy(voicePreference = VoicePreference.FEMALE) })
        assertEquals(changed, changed.assignPending(setOf(female), genders))
        assertEquals(changed, changed.assignPending(genders.keys, genders.mapValues { 2 }))
    }

    @Test fun explicitReassignmentPreservesFixedDefaultAndPreference() {
        val source = book(
            BookCharacter("pool", "甲", voiceId = male, voicePreference = VoicePreference.FEMALE),
            BookCharacter("fixed", "乙", voiceId = male, voiceMode = BookVoiceMode.FIXED, voicePreference = VoicePreference.FEMALE),
            BookCharacter("default", "丙", voiceMode = BookVoiceMode.DEFAULT, voicePreference = VoicePreference.MALE),
        )
        val result = source.reassignPoolCharacters(genders.keys, genders)
        assertEquals(listOf(female, male, ""), result.characters.map { it.voiceId })
        assertEquals(source.characters.map { it.voicePreference }, result.characters.map { it.voicePreference })
        assertEquals(source, source.reassignPoolCharacters(emptySet(), genders))
    }

    @Test fun repositoryPersistsPreferencesButChangingThemDoesNotRebind() {
        val directory = temp.newFolder()
        val repository = BookRolesRepository(directory)
        val initial = repository.create(book(), select = true).activeBook!!
        val assigned = repository.saveCharacter(initial,
            BookCharacter("one", "甲", voicePreference = VoicePreference.FEMALE), genders.keys, genders).activeBook!!
        assertEquals(female, assigned.characters.single().voiceId)
        val saved = repository.saveCharacter(assigned,
            assigned.characters.single().copy(voicePreference = VoicePreference.MALE), genders.keys, genders).activeBook!!
        assertEquals(female, saved.characters.single().voiceId)
        assertEquals(VoicePreference.MALE, BookRolesRepository(directory).load().activeBook!!.characters.single().voicePreference)
        assertThrows(IllegalStateException::class.java) {
            repository.saveCharacter(assigned, assigned.characters.single().copy(voiceId = male), genders.keys, genders)
        }
        assertEquals(saved, repository.load().activeBook)
    }

    @Test fun staleAllocationPreviewIsRejectedWithoutChangingSavedVoice() {
        val repository = BookRolesRepository(temp.newFolder())
        val initial = repository.create(book(), select = true).activeBook!!
        val saved = repository.saveCharacter(initial, BookCharacter("one", "甲", voiceId = male), genders.keys, genders).activeBook!!
        assertThrows(IllegalArgumentException::class.java) {
            repository.saveCharacter(saved, saved.characters.single().copy(voiceId = female), setOf(male), genders,
                requireAvailablePoolSelection = true)
        }
        assertEquals(male, repository.load().activeBook!!.characters.single().voiceId)
    }

    @Test fun pendingPreferencesReachPreparationAndSelection() {
        val repository = BookRolesRepository(temp.newFolder())
        val initial = repository.create(book(), select = true).activeBook!!
        val pending = repository.saveCharacter(initial, BookCharacter("one", "甲", voicePreference = VoicePreference.FEMALE),
            emptySet(), genders).activeBook!!
        assertEquals("", pending.characters.single().voiceId)
        assertEquals(female, repository.prepare(genders.keys, genders).activeBook!!.characters.single().voiceId)
        assertEquals(female, repository.select(initial.id, repository.load().revision, genders.keys, genders)
            .activeBook!!.characters.single().voiceId)
    }

    @Test fun bookCompatibilityAndGlobalCopyKeepIndependentPreference() {
        val source = book(BookCharacter("one", "甲", voiceId = female, voicePreference = VoicePreference.FEMALE))
        val library = BookLibrary(listOf(source), source.id)
        assertEquals(library, BookLibraryJson.decode(BookLibraryJson.encode(library)))
        val old = JSONObject(BookLibraryJson.encode(library))
        old.getJSONArray("books").getJSONObject(0).getJSONArray("characters").getJSONObject(0).remove("voicePreference")
        val legacy = BookLibraryJson.decode(old.toString()).activeBook!!.characters.single()
        assertEquals(VoicePreference.UNSPECIFIED, legacy.voicePreference)
        assertEquals(female, legacy.voiceId)
        val global = source.globalRoleDraft("one")
        assertEquals(VoicePreference.FEMALE, global.voicePreference)
        assertEquals(listOf(female), global.voiceIds)
        assertEquals(VoicePreference.FEMALE, source.characters.single().voicePreference)
    }

    @Test fun globalDraftStorageBackupAndWorkerPreservePreferenceAndRotation() {
        val role = RoleRule(id = "role", name = "甲", pattern = "甲", voiceIds = listOf(male, female),
            voiceSelectionMode = VoiceSelectionMode.ROUND_ROBIN, voicePreference = VoicePreference.FEMALE)
        val repo = RulesRepository(temp.newFolder())
        repo.upsertRole(role)
        assertEquals(role, repo.loadRoles().items.single())
        assertEquals(role, RuleDrafts.readRole(RuleDrafts.encodeRole(role, listOf(RuleGroup.DEFAULT), "", emptyMap(), role)).rule)
        val library = BookLibrary(listOf(book(BookCharacter("one", "甲", voicePreference = VoicePreference.ANY))))
        val backup = BackupManager.parse(BackupManager.exportJson(RuleSet(items = listOf(role)), RuleSet(), emptyMap(), bookLibrary = library))
        val restored = RulesImport.previewRoles(backup.rolesJson, emptyList(), emptyList())
        assertEquals(VoicePreference.FEMALE, restored.entries.single().rule.voicePreference)
        assertEquals(library, backup.bookLibrary)
        val output = ByteArrayOutputStream()
        RuleWire.write(output, role)
        assertEquals(role, RuleWire.read(ByteArrayInputStream(output.toByteArray())))
    }

    @Test fun explicitUnknownOverrideSurvivesBackupAndCanRestoreSource() {
        val raw = voice(female, 2)
        val values = mapOf(female to VoiceOverride(gender = -1), male to VoiceOverride(gender = null))
        val restored = VoiceOverrides.decode(VoiceOverrides.encode(values))
        assertEquals(-1, restored.getValue(female).apply(raw).gender)
        assertEquals(2, restored.getValue(male).apply(raw).gender)
        assertEquals(values, BackupManager.parse(BackupManager.exportJson(RuleSet(), RuleSet(), emptyMap(),
            voiceOverrides = values)).voiceOverrides)
        assertEquals(2, restored.getValue(female).copy(gender = null).apply(raw).gender)
        assertThrows(IllegalArgumentException::class.java) { VoiceOverride(gender = 0).validate() }
    }

    @Test fun serviceClassificationSurvivesRefreshAndOldDataDefaultsToUnknown() {
        val service = OnlineService(id = "service-test", voices = listOf(ServiceVoice("v", "remote", "测试", gender = 2)))
        val decoded = OnlineServiceJson.decode(OnlineServiceJson.encode(listOf(service))).single()
        assertEquals(2, decoded.voices.single().gender)
        assertEquals(2, decoded.withDiscovered(listOf(ServiceVoice("other", "remote", "新名称", gender = 1))).voices.single().gender)
        val old = JSONObject(OnlineServiceJson.encode(listOf(service)))
        old.getJSONArray("services").getJSONObject(0).getJSONArray("voices").getJSONObject(0).remove("gender")
        assertEquals(-1, OnlineServiceJson.decode(old.toString()).single().voices.single().gender)
    }

    @Test fun displaySeparatesUnknownUnassignedMismatchAndUnavailable() {
        assertEquals("暂未分配", voiceBindingText("", voices))
        assertTrue(voiceBindingText(unknown, voices).contains("未标注"))
        assertTrue(voiceBindingText("missing-id", voices).contains("missing-id"))
        assertTrue(voiceBindingText("missing-id", voices).contains("不可用"))
        assertEquals("符合配音偏好", voicePreferenceStatus(VoicePreference.FEMALE, listOf(female), voices))
        assertEquals("与配音偏好不同", voicePreferenceStatus(VoicePreference.FEMALE, listOf(male), voices))
        assertTrue(voicePreferenceStatus(VoicePreference.FEMALE, listOf(unknown), voices)!!.contains("无法判断"))
        assertNull(voicePreferenceStatus(VoicePreference.ANY, listOf(male), voices, includeNormal = false))
        assertTrue(voicePreferenceStatus(VoicePreference.FEMALE, listOf(female), listOf(voice(female, 2, false)))!!.contains("不可用"))
    }

    @Test fun rotationSummaryCannotMasqueradeAsOneMatchedVoice() {
        val ids = listOf(male, female, unknown)
        assertTrue(roleVoiceSummary(ids, VoiceSelectionMode.ROUND_ROBIN, voices).startsWith("轮转 3 个声音"))
        assertEquals(voiceBindingText(male, voices), roleVoiceSummary(ids, VoiceSelectionMode.FIXED, voices))
        assertEquals("部分声音与配音偏好不同", voicePreferenceStatus(VoicePreference.FEMALE, ids, voices))
    }
}
