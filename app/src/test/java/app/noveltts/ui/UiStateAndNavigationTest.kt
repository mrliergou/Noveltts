package app.noveltts.ui

import app.noveltts.audio.BgmPlaybackState
import app.noveltts.audio.IndependentBgm
import app.noveltts.data.config.BgmTrack
import app.noveltts.data.config.ReadingProfile
import app.noveltts.data.settings.ThemeColor
import app.noveltts.data.voicepack.OnlineConnection
import app.noveltts.data.voicepack.OnlineVoiceAccess
import app.noveltts.data.voicepack.PackEngine
import app.noveltts.data.voicepack.PackVoice
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.data.voicepack.VoicePack
import app.noveltts.domain.BookCharacter
import app.noveltts.domain.BookLibrary
import app.noveltts.domain.BookRoleProfile
import app.noveltts.domain.BookVoiceMode
import app.noveltts.domain.BuiltInRoleSettings
import app.noveltts.domain.ReplacementScope
import app.noveltts.domain.RolePlaybackSettings
import app.noveltts.domain.RoleRule
import app.noveltts.ui.books.needsVoiceReview
import app.noveltts.ui.packs.PackAction
import app.noveltts.ui.packs.allEnginesUnsupported
import app.noveltts.ui.packs.packAction
import app.noveltts.ui.packs.unlistedVoiceReason
import app.noveltts.ui.rules.replacementScopeLabel
import app.noveltts.ui.settings.SettingsDetailPage
import app.noveltts.ui.settings.ambienceSummary
import app.noveltts.ui.settings.backgroundMusicStatus
import app.noveltts.ui.settings.trackGainLabel
import app.noveltts.ui.settings.trackMixSummary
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
    @Test
    fun forwardSwitchUsesSavedParametersEvenWithInvalidDraft() {
        val state = MainUiState(forwardRunning = true, forwardPort = 8088, forwardToken = "saved",
            forwardDraft = ForwardDraft("", "0.0.0.0", ""))
        assertFalse(state.forwardToggle(false).enabled)
        assertNull(state.forwardToggle(false).validationError())
        assertEquals(8088, state.forwardToggle(true).port)
        assertEquals("saved", state.forwardToggle(true).token)
        assertEquals("127.0.0.1", state.forwardToggle(true).bindAddress)
        assertTrue(MainUiState().forwardToggle(true).token.isNotBlank())
        val draft = ForwardDraft("8888", "0.0.0.0", " draft ")
        assertFalse(draft.config(false).enabled)
        assertTrue(draft.config(true).enabled)
        assertEquals("draft", draft.config(true).token)
        assertTrue(draft.copy(token = "").config(true).blockedByMissingToken)
    }

    private fun voice(id: String) = VoiceDescriptor(
        id, "pack", "pack", "fake", id, id, id, "zh-CN",
        0, false, 24000, 1f, 1f, 1f, "", false, true, null,
    )

    @Test
    fun packImportMatchesOnlyTheRefreshedInstallationAndPreservesExistingOrder() {
        val old = VoicePack("one", "旧包", installedAt = 1, contentRevision = "a")
        val other = VoicePack("two", "另一个包", installedAt = 2)
        val updated = old.copy(installedAt = 3, contentRevision = "b")
        val added = VoicePack("three", "新包", installedAt = 4)
        val result = PackImportResult("one", "b", 3)
        assertTrue(result.matches(updated))
        assertFalse(result.matches(updated.copy(id = "other")))
        assertFalse(result.matches(updated.copy(installedAt = 1)))
        assertFalse(result.matches(updated.copy(contentRevision = "a")))
        val sorted = listOf(added, updated, other).keepingPackOrder(listOf(other, old))
        assertEquals(listOf(added, other, updated), sorted)
        assertEquals(listOf(other, updated), listOf(updated, other).keepingPackOrder(sorted))
    }

    @Test
    fun packActionsSeparateHiddenVoicesMissingModelsAndLicenses() {
        val ok = voice("ok")
        val license = voice("offline").copy(usable = false, licenseRequired = true)
        val missing = license.copy(modelMissing = true, modelDirectory = java.io.File("missing"))
        val hidden = missing.copy(userEnabled = false)
        assertEquals(PackAction.IMPORT, packAction(emptyList(), false))
        assertEquals(PackAction.BROWSE, packAction(listOf(ok), false))
        assertEquals(PackAction.HIDDEN, packAction(listOf(hidden), false))
        assertEquals(PackAction.MODEL, packAction(listOf(ok, missing), false))
        assertEquals(PackAction.LICENSE, packAction(listOf(hidden, license), false))
        val unsupported = VoicePack("p", "包", voices = listOf(PackVoice("v", "音色", engineCode = "unknown")))
        assertTrue(unsupported.allEnginesUnsupported())
        assertFalse(unsupported.copy(engines = listOf(PackEngine("unknown", "已接入", true))).allEnginesUnsupported())
    }

    @Test
    fun unlistedVoiceReasonDoesNotBlameBaiduMappingForUnsupportedMixedEngines() {
        val baidu = VoicePack("p", "包", engines = listOf(PackEngine("bdotts", "百度", true)))
        assertEquals("百度映射", baidu.unlistedVoiceReason("百度映射", "未接入"))
        assertEquals("未接入", baidu.copy(engines = baidu.engines + PackEngine("msctts", "讯飞", false))
            .unlistedVoiceReason("百度映射", "未接入"))
        assertEquals("未接入", baidu.copy(engines = listOf(PackEngine("edgetts", "Edge", true)))
            .unlistedVoiceReason("百度映射", "未接入"))
    }

    @Test
    fun accountAndVoiceProbeFailuresHaveDifferentDestinations() {
        val login = voice("online").copy(isOnline = true, usable = false,
            connection = OnlineConnection("https://example.org", "bearer", "/tts"))
        assertEquals(PackAction.ACCOUNT, packAction(listOf(login), true))
        val connected = login.copy(accountStamp = "connected")
        for (status in listOf(401, 403)) {
            assertEquals(PackAction.ACCOUNT, packAction(listOf(connected.copy(onlineStatus = status)), true))
        }
        val failed = connected.copy(onlineStatus = OnlineVoiceAccess.PROBE_FAILED)
        assertEquals(PackAction.CHECK, packAction(listOf(failed), true))
        assertEquals(PackAction.HIDDEN, packAction(listOf(failed.copy(userEnabled = false)), true))
    }

    @Test
    fun rosterReviewHonorsExplicitDefaultAndPreservedBindings() {
        val available = setOf("usable")
        val person = BookCharacter(name = "老周")
        assertTrue(person.needsVoiceReview(available))
        assertFalse(person.copy(voiceMode = BookVoiceMode.DEFAULT).needsVoiceReview(available))
        assertFalse(person.copy(voiceId = "usable").needsVoiceReview(available))
        assertTrue(person.copy(voiceId = "gone", voiceMode = BookVoiceMode.FIXED).needsVoiceReview(available))
    }

    @Test
    fun replacementLabelsShowOnlyTheActualScope() {
        assertEquals("全文", replacementScopeLabel(ReplacementScope.ALL, "老周"))
        assertEquals("仅旁白", replacementScopeLabel(ReplacementScope.NARRATION, null))
        assertEquals("仅对话", replacementScopeLabel(ReplacementScope.DIALOGUE, null))
        assertEquals("全局角色 · 老周", replacementScopeLabel(ReplacementScope.ROLE, "老周"))
        assertTrue(replacementScopeLabel(ReplacementScope.ROLE, null).contains("失效"))
    }

    @Test
    fun trackSummaryUsesPlaybackCurveAndClippingLimit() {
        assertEquals("跟随歌单", trackGainLabel(100))
        assertEquals("减半", trackGainLabel(50))
        assertEquals("1.5×", trackGainLabel(150))
        assertEquals("歌单已静音", trackMixSummary(0, 50))
        assertEquals("此曲已静音", trackMixSummary(20, 0))
        assertTrue(trackMixSummary(20, 100).endsWith("-34.9 dB"))
        assertTrue(trackMixSummary(100, 200).endsWith(" 0.0 dB"))
    }

    @Test
    fun musicStatusSeparatesPreviewFromAutomaticPlaybackAndPermissionErrors() {
        val empty = MainUiState(bgmEnabled = false, bgmVolume = 20)
        assertTrue(backgroundMusicStatus(empty).contains("首次添加"))
        val track = BgmTrack(uri = "content://music/one", displayName = "雨声")
        val playlist = empty.copy(bgmTracks = listOf(track))
        val manual = BgmPlaybackState(independent = IndependentBgm.PLAYING, isPlaying = true, currentTrackName = track.displayName)
        assertEquals("独立播放中 · 雨声", backgroundMusicStatus(playlist.copy(bgmPlayback = manual)))
        assertEquals("已暂停 · 雨声", backgroundMusicStatus(playlist.copy(
            bgmPlayback = manual.copy(independent = IndependentBgm.PAUSED, isPlaying = false),
        )))
        assertTrue(backgroundMusicStatus(playlist).contains("已关"))
        val preview = playlist.copy(bgmPlayback = BgmPlaybackState(isPlaying = true, isPreview = true,
            currentTrackId = track.id, currentTrackName = track.displayName))
        assertTrue(ambienceSummary(preview).contains("试听中"))
        assertEquals("试听中 · 雨声", backgroundMusicStatus(preview))
        assertEquals("伴播中 · 雨声", backgroundMusicStatus(preview.copy(
            bgmEnabled = true, bgmPlayback = preview.bgmPlayback.copy(isPreview = false))))
        assertEquals("歌单已静音", backgroundMusicStatus(preview.copy(bgmVolume = 0)))
        val mutedTrack = preview.copy(bgmTracks = listOf(track.copy(volumePercent = 0)))
        assertEquals("单曲已静音 · 雨声", backgroundMusicStatus(mutedTrack))
        assertTrue(ambienceSummary(mutedTrack).contains("当前曲目已静音"))
        assertTrue(backgroundMusicStatus(playlist.copy(bgmMissingPermissionUris = setOf(track.uri))).contains("重新授权"))
        assertEquals("读取失败", backgroundMusicStatus(playlist.copy(bgmPlayback = BgmPlaybackState(lastError = "读取失败"))))
    }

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
        root.update { it.copy(isSpeaking = true, completedSegments = 3, themeColor = ThemeColor.ROSE, pureBlackDark = true) }
        val back = root.value.backToParent()
        assertTrue(back.isSpeaking)
        assertEquals(3, back.completedSegments)
        assertEquals(ThemeColor.ROSE, back.themeColor)
        assertTrue(back.pureBlackDark)

        // Stage 2: 首屏改名「朗读」、氛围与日志收编统一推送栈、语音包音色与管理声音无 Dialog 叠加推送。
        assertEquals("朗读", AppSection.WORKBENCH.label)
        assertEquals("氛围与音效", SettingsDetailPage.BACKGROUND_MUSIC.title)
        assertEquals("诊断日志", SettingsDetailPage.LOGS.title)
        val logsFromWorkbench = MainUiState(section = AppSection.WORKBENCH)
            .openPage(PageDestination(AppSection.SETTINGS, SettingsDetailPage.LOGS))
        assertTrue(logsFromWorkbench.isDetailPage)
        assertEquals(AppSection.WORKBENCH, logsFromWorkbench.backToParent().section)

        val packRoot = MainUiState(section = AppSection.PACKS)
        val packVoices = packRoot.openPage(PageDestination(AppSection.PACKS, voiceSourceDetailKey = "pack:pack-1"))
        assertTrue(packVoices.isDetailPage && packVoices.voiceSourceDetailKey == "pack:pack-1")
        assertEquals(packRoot, packVoices.backToParent())
        val serviceRoot = MainUiState(section = AppSection.ONLINE_SERVICES)
        val serviceVoices = serviceRoot.openPage(PageDestination(AppSection.ONLINE_SERVICES, voiceSourceDetailKey = "service:service-1"))
        assertTrue(serviceVoices.isDetailPage && serviceVoices.voiceSourceDetailKey == "service:service-1")
        assertEquals(serviceRoot, serviceVoices.backToParent())

        val serviceEditor = serviceVoices.openPage(
            PageDestination(AppSection.ONLINE_SERVICES, onlineEditor = OnlineEditor.VOICE, voiceSourceDetailKey = "service:service-1"),
        )
        assertTrue(serviceEditor.isDetailPage && serviceEditor.onlineEditor == OnlineEditor.VOICE)
        assertEquals(serviceVoices, serviceEditor.backToParent())
        val voiceCheck = serviceVoices.openPage(
            PageDestination(AppSection.ONLINE_SERVICES, voiceSourceDetailKey = "service:service-1", voiceCheckFilter = ""),
        )
        assertTrue(voiceCheck.isDetailPage && voiceCheck.voiceCheckFilter == "")
        assertEquals(serviceVoices, voiceCheck.backToParent())
        val serviceSettings = serviceRoot.openPage(
            PageDestination(AppSection.ONLINE_SERVICES, onlineEditor = OnlineEditor.SERVICE),
        )
        assertEquals(serviceRoot, serviceSettings.backToParent())
        val rolesCaller = MainUiState(section = AppSection.BOOKS, rolesTab = RolesSubTab.GLOBAL)
        val manageSounds = rolesCaller.openPage(PageDestination(AppSection.PACKS, voiceSourceDetailKey = "pack:pack-1", managedSoundSource = "pack:pack-1"))
        assertTrue(manageSounds.isDetailPage && manageSounds.managedSoundSource == "pack:pack-1")
        assertEquals(rolesCaller, manageSounds.backToParent())
        assertTrue(manageSounds.backToParent().globalRolesTab)

        // Stage 3: 角色子页签更名「配音规则」，声音池、忽略池与说话人识别词表/编辑页均走统一推送栈返回来源。
        assertEquals("配音规则", RolesSubTab.BOOK.label)
        val rolesRoot = MainUiState(section = AppSection.BOOKS, rolesTab = RolesSubTab.BOOK)
        val poolDetail = rolesRoot.openPage(PageDestination(AppSection.BOOKS, rolesTab = RolesSubTab.BOOK, roleDetail = RoleDetailPage.VOICE_POOL))
        assertTrue(poolDetail.isDetailPage && poolDetail.roleDetail == RoleDetailPage.VOICE_POOL)
        assertEquals(rolesRoot, poolDetail.backToParent())
        val ignoredDetail = rolesRoot.openPage(PageDestination(AppSection.BOOKS, rolesTab = RolesSubTab.BOOK, roleDetail = RoleDetailPage.IGNORED_NAMES))
        assertTrue(ignoredDetail.isDetailPage && ignoredDetail.roleDetail == RoleDetailPage.IGNORED_NAMES)
        assertEquals(rolesRoot, ignoredDetail.backToParent())
        val cuesDetail = rolesRoot.openPage(PageDestination(AppSection.BOOKS, rolesTab = RolesSubTab.BOOK, roleDetail = RoleDetailPage.ADVANCED_RECOGNITION))
        val cuesEditor = cuesDetail.openPage(PageDestination(AppSection.BOOKS, rolesTab = RolesSubTab.BOOK, roleDetail = RoleDetailPage.SPEAKER_CUE_EDITOR))
        assertEquals(cuesDetail, cuesEditor.backToParent())
        val genderEditor = cuesDetail.openPage(PageDestination(AppSection.BOOKS, rolesTab = RolesSubTab.BOOK, roleDetail = RoleDetailPage.GENDER_HINT_EDITOR))
        assertEquals(cuesDetail, genderEditor.backToParent())
        assertEquals(rolesRoot, cuesDetail.backToParent())
        val fromReadingSettings = MainUiState(section = AppSection.SETTINGS, settingsDetail = SettingsDetailPage.READING)
            .openPage(PageDestination(AppSection.BOOKS, rolesTab = RolesSubTab.BOOK, roleDetail = RoleDetailPage.ADVANCED_RECOGNITION))
        assertEquals(SettingsDetailPage.READING, fromReadingSettings.backToParent().settingsDetail)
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
