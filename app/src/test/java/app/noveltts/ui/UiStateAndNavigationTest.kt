package app.noveltts.ui

import app.noveltts.data.config.ReadingProfile
import app.noveltts.data.settings.ThemeColor
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.data.voicepack.VoicePack
import app.noveltts.domain.BookCharacter
import app.noveltts.domain.BookLibrary
import app.noveltts.domain.BookRoleProfile
import app.noveltts.domain.BuiltInRoleSettings
import app.noveltts.domain.RolePlaybackSettings
import app.noveltts.domain.RoleRule
import app.noveltts.ui.settings.SettingsDetailPage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UiStateAndNavigationTest {
    private fun voice(id: String) = VoiceDescriptor(
        id, "pack", "pack", "fake", id, id, id, "zh-CN",
        0, false, 24000, 1f, 1f, 1f, "", false, true, null,
    )

    @Test
    fun readingRequestFreezesPlanInputsPreservesMissingBindingsAndBlocksCorruptBooks() {
        val originalVoice = voice("noveltts:pack:fake:original")
        val otherVoice = voice("noveltts:pack:fake:other")
        val book = BookRoleProfile(
            id = "book", name = "book",
            characters = listOf(BookCharacter(id = "speaker", name = "Alice", voiceId = originalVoice.systemName)),
        )
        val root = MutableStateFlow(
            MainUiState(
                text = "First sentence.", speed = 37, pitch = 18, volume = 62,
                voices = listOf(originalVoice, otherVoice),
                builtInRoles = BuiltInRoleSettings(narrator = RolePlaybackSettings(originalVoice.systemName, 1.2f)),
                bookLibrary = BookLibrary(listOf(book), book.id), requestTimeoutSec = 42, maxSegmentChars = 80,
            ),
        )
        val frozen = root.value.readingRequest()
        val plan = frozen.buildPlan()
        root.update {
            it.copy(
                text = "New sentence.", speed = 90,
                builtInRoles = BuiltInRoleSettings(narrator = RolePlaybackSettings(otherVoice.systemName)),
                bookLibrary = BookLibrary(), section = AppSection.PACKS,
            )
        }
        assertEquals(plan, frozen.buildPlan())
        assertEquals(originalVoice.systemName, plan.segments.first().voice.systemName)
        assertEquals(otherVoice.systemName, root.value.readingRequest().buildPlan().segments.first().voice.systemName)

        val fallback = voice("noveltts:pack:fake:available")
        val fallbackState = MainUiState(
            text = "Read this.", voices = listOf(fallback),
            builtInRoles = BuiltInRoleSettings(narrator = RolePlaybackSettings("noveltts:pack:fake:missing")),
        )
        assertEquals(fallback.systemName, fallbackState.readingRequest().buildPlan().segments.first().voice.systemName)
        assertEquals("noveltts:pack:fake:missing", fallbackState.narratorVoiceId)

        val corrupt = MainUiState(text = "Read this.", voices = listOf(fallback), booksLoadError = "book data unreadable").readingRequest()
        assertThrows(IllegalStateException::class.java) { corrupt.buildPlan() }
    }

    @Test
    fun navigationBackStackSoundTabsAndRootSelectionUnwindPredictably() {
        listOf(AppSection.WORKBENCH, AppSection.SETTINGS, AppSection.PACKS, AppSection.ONLINE_SERVICES, AppSection.BOOKS).forEach { origin ->
            val before = MainUiState(section = origin)
            val tool = before.openPage(PageDestination(AppSection.REPLACEMENTS))
            assertTrue(tool.canNavigateBack && tool.isDetailPage)
            assertEquals(before, tool.backToParent())
        }

        listOf(AppSection.SETTINGS, AppSection.BOOKS, AppSection.PACKS, AppSection.ONLINE_SERVICES).forEach { section ->
            val state = MainUiState(section = section)
            assertTrue(state.canNavigateBack)
            assertFalse(state.isDetailPage)
            val home = state.backToParent()
            assertEquals(AppSection.WORKBENCH, home.section)
            assertFalse(home.canNavigateBack)
        }

        val index = MainUiState(section = AppSection.SETTINGS)
        val about = index.openPage(PageDestination(AppSection.SETTINGS, SettingsDetailPage.ABOUT))
        assertEquals(index, about.backToParent())
        val synthesis = index.openPage(PageDestination(AppSection.SETTINGS, SettingsDetailPage.SYNTHESIS))
        val appearance = synthesis.openPage(PageDestination(AppSection.SETTINGS, SettingsDetailPage.APPEARANCE))
        assertEquals(synthesis, appearance.backToParent())
        assertEquals(index, appearance.backToParent().backToParent())

        val settingsCaller = MainUiState(section = AppSection.SETTINGS)
        val packs = settingsCaller.openPage(PageDestination(AppSection.ONLINE_SERVICES)).switchSoundPage(AppSection.PACKS)
        assertEquals(settingsCaller, packs.backToParent())

        val detail = PageDestination(AppSection.SETTINGS, SettingsDetailPage.READING)
        val reading = index.openPage(detail)
        assertSame(reading, reading.openPage(detail))
        val reset = reading.selectRootPage(AppSection.PACKS)
        assertTrue(reset.navigationBackStack.isEmpty())
        assertNull(reset.settingsDetail)

        val root = MutableStateFlow(appearance)
        root.update { it.copy(isSpeaking = true, completedSegments = 3, themeColor = ThemeColor.ROSE) }
        val back = root.value.backToParent()
        assertTrue(back.isSpeaking)
        assertEquals(3, back.completedSegments)
        assertEquals(ThemeColor.ROSE, back.themeColor)
    }

    @Test
    fun readingControlsAndPackUpdatePreviewReflectSessionStateAndReferences() {
        val empty = MainUiState(text = " \n").readingControls()
        assertEquals(ReadingAction.START, empty.primary)
        assertFalse(empty.primaryEnabled)

        val saved = MainUiState(text = "", isPaused = true, currentSegmentIndex = 2, totalSegments = 5).readingControls()
        assertEquals(ReadingAction.RESUME, saved.primary)
        assertTrue(saved.primaryEnabled && saved.showStop && saved.showRestart)

        val prep = MainUiState(isSpeaking = true, currentSegmentIndex = -1, totalSegments = 5).readingControls()
        assertTrue(prep.preparing && prep.showStop)
        assertFalse(prep.primaryEnabled || prep.previousEnabled || prep.nextEnabled)

        val speaking = MainUiState(isSpeaking = true, currentSegmentIndex = 0, totalSegments = 3).readingControls()
        assertEquals(ReadingAction.PAUSE, speaking.primary)
        assertFalse(speaking.previousEnabled)
        assertTrue(speaking.nextEnabled)

        val preview = MainUiState(isSpeaking = true, isPreview = true, isPaused = true, currentSegmentIndex = 0, totalSegments = 1).readingControls()
        assertEquals(ReadingAction.STOP_PREVIEW, preview.primary)
        assertTrue(preview.showResumeReading)

        val oldPack = VoicePack("p", "旧", version = "1")
        val newPack = oldPack.copy(name = "新", version = "2")
        val id = "noveltts:p:edgetts:old"
        val missing = "noveltts:p:edgetts:missing"
        val other = "noveltts:p2:edgetts:other"
        val book1 = BookRoleProfile(name = "甲", characters = listOf(BookCharacter(name = "配角", voiceId = id)), voicePool = listOf(id, missing))
        val book2 = BookRoleProfile(name = "乙", characters = listOf(BookCharacter(name = "配角", voiceId = missing)), voicePool = listOf(other))
        val roles = listOf(RoleRule(name = "全局", pattern = "甲", voiceIds = listOf(id, missing), enabled = false))
        val profile = ReadingProfile(name = "方案", narratorVoice = missing, dialogueVoice = other, systemVoice = id, roleGroups = emptyList(), replacementGroups = emptyList())
        val packPreview = PackUpdatePreview.from(newPack, oldPack, roles, BookLibrary(listOf(book1, book2), book1.id), listOf(profile), listOf(id, other, id))
        assertEquals(1, packPreview.linkedRoles)
        assertEquals(2, packPreview.linkedCharacters)
        assertEquals(1, packPreview.linkedPools)
        assertEquals(1, packPreview.linkedProfiles)
        assertEquals(2, packPreview.linkedDefaults)
        assertNull(PackUpdatePreview.from(newPack, oldPack, null, null, null, emptyList()).linkedRoles)
    }
}
