package app.noveltts.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noveltts.ui.books.BookRolesPage
import app.noveltts.ui.common.AmbienceIndicator
import app.noveltts.ui.common.AmbienceStatusGlyph
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.AppModalBottomSheet
import app.noveltts.ui.common.BackgroundNotificationPermission
import app.noveltts.ui.common.FluidMotion
import app.noveltts.ui.common.GlassBackdropState
import app.noveltts.ui.common.InsetDivider
import app.noveltts.ui.common.InsetGroupedSection
import app.noveltts.ui.common.InsetListRow
import app.noveltts.ui.common.LocalChromePadding
import app.noveltts.ui.common.LocalGlassBackdrop
import app.noveltts.ui.common.LocalManageSounds
import app.noveltts.ui.common.LocalTabReselectTick
import app.noveltts.ui.common.ThemeModeGlyph
import app.noveltts.ui.common.fluidPressScale
import app.noveltts.ui.common.glassBackdropSource
import app.noveltts.ui.common.glassChromeSurface
import app.noveltts.ui.common.rememberGlassBackdropState
import app.noveltts.ui.log.LogEventBar
import app.noveltts.ui.rules.ReplacementsPage
import app.noveltts.ui.settings.SettingsDetailPage
import app.noveltts.ui.settings.SettingsPage
import app.noveltts.ui.theme.AppearanceSelector
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.LocalVisualPreferences
import app.noveltts.ui.theme.Muted
import app.noveltts.ui.workbench.WorkbenchPage

/**
 * 应用外壳（四层导航宪法）：
 * - L1 唯一根导航：底部 4 Tab（朗读 / 角色 / 声音 / 设置），无重复左侧汉堡抽屉；
 * - L2 层级推送页：设置详情、语音包音色、在线服务设置、诊断日志共用单顶栏与轻量返回栈；
 * - L3 就地轻弹层：顶栏主题快调等单步操作原地展开，不打断当前页面与返回栈。
 *
 * 调用签名由 `MainActivity` 固定，改动需同步修改 Activity。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NovelTtsScreen(
    viewModel: MainViewModel,
    onOpenSystemSpeechSettings: () -> Unit,
    openSectionOnStart: AppSection? = null,
    openGlobalRolesOnStart: Boolean = false,
    openLogsOnStart: Boolean = false,
    openIntegrationOnStart: Boolean = false,
    openSettingsDetailOnStart: String? = null,
    onOpenConsumed: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    if (state.startupLoading || state.startupError != null) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.Center) {
                Text(state.startupError ?: "正在加载配置与音色…", style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(16.dp))
                if (state.startupError != null) Button(onClick = viewModel::refreshAll) { Text("重新加载") }
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        return
    }

    var lastSoundSection by rememberSaveable { mutableStateOf(AppSection.PACKS) }
    var showThemeSheet by rememberSaveable { mutableStateOf(false) }
    var tabReselectTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(state.section) {
        if (state.section.isSoundSection() && state.managedSoundSource == null) {
            lastSoundSection = state.section
        }
    }
    BackgroundNotificationPermission(active = state.isSpeaking || state.forwardRunning)
    val pageStates = rememberSaveableStateHolder()

    val services: app.noveltts.ui.online.OnlineServicesViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val online by services.uiState.collectAsStateWithLifecycle()
    var discard by rememberSaveable(state.onlineEditor) { mutableStateOf(false) }
    var discardCueDraft by rememberSaveable(state.roleDetail) { mutableStateOf(false) }
    var discardGenderDraft by rememberSaveable(state.roleDetail) { mutableStateOf(false) }
    fun closeEditor() {
        if (state.onlineEditor == OnlineEditor.VOICE) {
            viewModel.stopPreview()
            services.closeVoiceEditor()
        } else services.closeEditor()
    }
    fun goBack() {
        when {
            state.onlineEditor != null -> when {
                online.saving -> return
                online.dirty -> discard = true
                else -> closeEditor()
            }
            state.roleDetail == RoleDetailPage.SPEAKER_CUE_EDITOR -> when {
                state.bookBusy -> return
                state.cueEditorDraft?.dirty == true -> discardCueDraft = true
                else -> viewModel.closeSpeakerCueEditor()
            }
            state.roleDetail == RoleDetailPage.GENDER_HINT_EDITOR -> when {
                state.genderHintEditorDraft?.saving == true -> return
                state.genderHintEditorDraft?.dirty == true -> discardGenderDraft = true
                else -> viewModel.closeGenderHintEditor()
            }
            else -> viewModel.navigateBack()
        }
    }
    if (discard && state.onlineEditor != null) app.noveltts.ui.common.ConfirmDialog(
        title = "放弃未保存的修改？", message = "返回后本次修改将丢失。已产生的试听用量会保留。",
        confirmLabel = "放弃修改", dangerous = true, onDismiss = { discard = false },
        onConfirm = { discard = false; if (!online.saving) closeEditor() },
    )
    if (discardCueDraft && state.roleDetail == RoleDetailPage.SPEAKER_CUE_EDITOR) app.noveltts.ui.common.ConfirmDialog(
        title = "放弃未保存的词表修改？",
        message = "返回后本次未保存的词表改动将丢失。",
        confirmLabel = "放弃修改",
        dangerous = true,
        onDismiss = { discardCueDraft = false },
        onConfirm = { discardCueDraft = false; viewModel.closeSpeakerCueEditor() },
    )
    if (discardGenderDraft && state.roleDetail == RoleDetailPage.GENDER_HINT_EDITOR) app.noveltts.ui.common.ConfirmDialog(
        title = "放弃未保存的性别规则？",
        message = "返回后本次未保存的规则改动将丢失。",
        confirmLabel = "放弃修改",
        dangerous = true,
        onDismiss = { discardGenderDraft = false },
        onConfirm = { discardGenderDraft = false; viewModel.closeGenderHintEditor() },
    )
    LaunchedEffect(online.generation) { if (online.generation > 0) viewModel.refreshVoices() }
    LaunchedEffect(state.onlineEditor, online.draft == null, online.voiceDraft == null) {
        if ((state.onlineEditor == OnlineEditor.SERVICE && online.draft == null) ||
            (state.onlineEditor == OnlineEditor.VOICE && online.voiceDraft == null)) viewModel.navigateBack()
    }
    BackHandler(enabled = !showThemeSheet && state.canNavigateBack) { goBack() }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) viewModel.importPack(uri)
    }

    LaunchedEffect(openSectionOnStart, openGlobalRolesOnStart, openLogsOnStart, openIntegrationOnStart, openSettingsDetailOnStart) {
        if (openLogsOnStart) {
            viewModel.openLogs()
        } else {
            if (openSectionOnStart == AppSection.BOOKS) viewModel.openRoles(openGlobalRolesOnStart)
            else if (openSectionOnStart != null) viewModel.selectSection(openSectionOnStart)
            val detail = if (openIntegrationOnStart) SettingsDetailPage.INTEGRATION
                else SettingsDetailPage.entries.firstOrNull { it.name == openSettingsDetailOnStart }
            if (detail != null) viewModel.openSettingsDetail(detail)
        }
        onOpenConsumed()
    }

    var dismissedRecovery by rememberSaveable { mutableStateOf<String?>(null) }
    state.recoveryWarning?.takeIf { it != dismissedRecovery }?.let { message ->
        app.noveltts.ui.common.ConfirmDialog(
            title = "请检查还原后的配置",
            message = message,
            confirmLabel = "知道了",
            dangerous = false,
            onConfirm = { dismissedRecovery = message },
            onDismiss = { dismissedRecovery = message },
        )
    }

    val topBarTitle = when (state.onlineEditor) {
        OnlineEditor.SERVICE -> if (online.expectedRevision == null) "添加在线服务" else "连接与设置"
        OnlineEditor.VOICE -> "音色参数"
        null -> resolveTopBarTitle(state)
    }
    val ambienceIndicator = AmbienceIndicator.resolve(
        chapterSfxEnabled = state.chapterSfxEnabled,
        bgmEnabled = state.bgmEnabled || state.bgmPlayback.independent.active,
        bgmTrackCount = state.bgmTracks.size,
        bgmMissingPermissionCount = state.bgmMissingPermissionUris.size,
        bgmLastError = state.bgmPlayback.lastError,
    )

    app.noveltts.ui.common.ProvideVoiceFilters(state.voiceSourceKeys, state.voiceCatalogLoaded && state.packProblems.isEmpty()) {
        val glassBackdrop = rememberGlassBackdropState()
        CompositionLocalProvider(
            LocalManageSounds provides { source: String ->
                viewModel.stopPreview()
                viewModel.openManageSounds(source)
            },
            LocalGlassBackdrop provides glassBackdrop,
            LocalTabReselectTick provides tabReselectTick,
        ) {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                topBar = {
                    TopAppBar(
                        modifier = Modifier.glassChromeSurface(backdrop = glassBackdrop, specularBottom = true),
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = Color.Transparent,
                            scrolledContainerColor = Color.Transparent,
                        ),
                        navigationIcon = {
                            if (state.isDetailPage) {
                                IconButton(
                                    onClick = { goBack() },
                                    modifier = Modifier.semantics { contentDescription = "返回上一页" },
                                ) {
                                    AppIconGlyph(AppIcon.ARROW_BACK, size = 22.dp)
                                }
                            }
                        },
                        title = {
                            Text(
                                text = topBarTitle,
                                style = if (state.isDetailPage) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                                color = Ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        actions = {
                            if (state.onlineEditor != null) {
                                TextButton(enabled = !online.busy, onClick = {
                                    if (state.onlineEditor == OnlineEditor.VOICE) {
                                        viewModel.stopPreview()
                                        services.saveVoice()
                                    } else {
                                        viewModel.stopPreview()
                                        services.save(connect = false)
                                    }
                                }) { Text("保存") }
                            } else if (state.roleDetail == RoleDetailPage.SPEAKER_CUE_EDITOR) {
                                TextButton(
                                    enabled = !state.bookBusy && state.cueEditorDraft != null,
                                    onClick = viewModel::saveSpeakerCueDraft,
                                ) { Text("保存") }
                            } else if (!state.isDetailPage) {
                                if (state.section == AppSection.WORKBENCH) {
                                    val ambienceInteraction = remember { MutableInteractionSource() }
                                    IconButton(
                                        onClick = viewModel::openAmbience,
                                        interactionSource = ambienceInteraction,
                                        modifier = Modifier
                                            .fluidPressScale(ambienceInteraction, pressedScale = 0.94f)
                                            .semantics {
                                                contentDescription = ambienceIndicator.contentDescription
                                            },
                                    ) {
                                        AmbienceStatusGlyph(
                                            indicator = ambienceIndicator,
                                            size = 22.dp,
                                            showContainerHalo = true,
                                        )
                                    }
                                }
                                ThemeActionButton(
                                    themeMode = state.themeMode,
                                    pureBlackDark = state.pureBlackDark,
                                    themeColorLabel = state.themeColor.label,
                                    onClick = { showThemeSheet = true },
                                )
                            }
                        },
                    )
                },
                bottomBar = {
                    BottomPanel(
                        state = state,
                        viewModel = viewModel,
                        backdrop = glassBackdrop,
                        onOpenLogs = viewModel::openLogs,
                        onSelectTab = { target ->
                            val isSameTab = state.section == target || (target == AppSection.PACKS && state.section.isSoundSection())
                            if (isSameTab && !state.isDetailPage) {
                                tabReselectTick++
                            } else if (target == AppSection.PACKS) {
                                viewModel.selectSection(lastSoundSection)
                            } else {
                                viewModel.selectSection(target)
                            }
                        },
                    )
                },
            ) { innerPadding ->
                CompositionLocalProvider(LocalChromePadding provides innerPadding) {
                    val pageKey = buildString {
                        append(state.section.name)
                        append('/')
                        append(
                            state.onlineEditor?.name
                                ?: state.voiceCheckFilter?.let { "check:$it" }
                                ?: state.settingsDetail?.name
                                ?: state.roleDetail?.name
                                ?: state.voiceSourceDetailKey
                                ?: state.managedSoundSource
                                ?: "index",
                        )
                    }
                    pageStates.SaveableStateProvider(pageKey) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .glassBackdropSource(glassBackdrop)
                                .padding(innerPadding),
                        ) {
                            when (state.section) {
                                AppSection.WORKBENCH -> WorkbenchPage(state = state, viewModel = viewModel)
                                AppSection.ONLINE_SERVICES, AppSection.PACKS -> SoundsPage(
                                    state = state,
                                    viewModel = viewModel,
                                    section = state.section,
                                    onSelect = viewModel::switchSoundSection,
                                    onInspectPack = { id ->
                                        // 专用入口从完整列表开始，避免上次的搜索或筛选遮住目标。
                                        pageStates.removeState("${AppSection.PACKS.name}/pack:$id")
                                        viewModel.openPackVoices(id)
                                    },
                                    onImport = {
                                        importLauncher.launch(
                                            arrayOf("application/zip", "application/octet-stream", "*/*"),
                                        )
                                    },
                                    services = services,
                                    online = online,
                                )
                                AppSection.BOOKS -> BookRolesPage(state, viewModel)
                                AppSection.REPLACEMENTS -> ReplacementsPage(state = state, viewModel = viewModel)
                                AppSection.SETTINGS -> SettingsPage(
                                    state = state,
                                    viewModel = viewModel,
                                    onOpenSystemSpeechSettings = onOpenSystemSpeechSettings,
                                    page = state.settingsDetail,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showThemeSheet) {
        ThemeQuickSheet(
            state = state,
            viewModel = viewModel,
            onOpenMoreAppearance = {
                showThemeSheet = false
                viewModel.openSettingsDetail(SettingsDetailPage.APPEARANCE)
            },
            onDismiss = { showThemeSheet = false },
        )
    }

    state.pendingPackUpdate?.let { preview ->
        app.noveltts.ui.common.ConfirmDialog(
            title = "确认更新语音包",
            message = "${preview.name}　${preview.previousVersion} → ${preview.nextVersion}\n" +
                "全局角色 ${preview.linkedRoles ?: "未知"} · 书籍人物 ${preview.linkedCharacters ?: "未知"}\n" +
                "书籍声音池 ${preview.linkedPools ?: "未知"} · 阅读方案 ${preview.linkedProfiles ?: "未知"}\n" +
                "默认音色设置 ${preview.linkedDefaults}\n" +
                "更新会保留原绑定。缺失音色按原规则回落。",
            confirmLabel = "更新",
            dangerous = false,
            onConfirm = { viewModel.confirmPackUpdate(true) },
            onDismiss = { viewModel.confirmPackUpdate(false) },
        )
    }
}

private fun resolveTopBarTitle(state: MainUiState): String {
    if (state.voiceCheckFilter != null) return "阅读前测试音色"
    state.settingsDetail?.let { return it.title }
    state.roleDetail?.let { detail ->
        if (detail == RoleDetailPage.ADVANCED_RECOGNITION || detail == RoleDetailPage.SPEAKER_CUES) return detail.label
        if (detail == RoleDetailPage.SPEAKER_CUE_EDITOR) {
            return if (state.cueEditorDraft?.isNew == true) "新建识别方案" else detail.label
        }
        if (detail == RoleDetailPage.GENDER_HINT_EDITOR) {
            return if (state.genderHintEditorDraft?.isNew == true) "新增性别规则" else "编辑性别规则"
        }
        val ruleName = state.bookLibrary.activeBook?.name
        return if (ruleName.isNullOrBlank()) detail.label else "$ruleName · ${detail.label}"
    }
    state.voiceSourceDetailKey?.let { sourceKey ->
        val name = when {
            sourceKey.startsWith("pack:") -> state.packs.firstOrNull { it.id == sourceKey.removePrefix("pack:") }?.name
            sourceKey.startsWith("service:") -> state.voices.firstOrNull { it.serviceId == sourceKey.removePrefix("service:") }?.packName
            else -> null
        }
        return if (name.isNullOrBlank()) "音色" else "$name · 音色"
    }
    if (state.managedSoundSource != null) return "管理声音"
    return when {
        state.section.isSoundSection() -> "声音"
        state.section == AppSection.REPLACEMENTS -> "替换规则"
        else -> state.section.label
    }
}

@Composable
private fun ThemeActionButton(
    themeMode: app.noveltts.ui.theme.ThemeMode,
    pureBlackDark: Boolean,
    themeColorLabel: String,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pureBlackSuffix = if (pureBlackDark && themeMode == app.noveltts.ui.theme.ThemeMode.DARK) "纯黑，" else ""
    TextButton(
        onClick = onClick,
        interactionSource = interactionSource,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .fluidPressScale(interactionSource, pressedScale = 0.96f)
            .semantics { contentDescription = "主题与配色：${themeMode.label}，$pureBlackSuffix$themeColorLabel" },
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    ) {
        ThemeModeGlyph(
            themeMode = themeMode,
            pureBlackDark = pureBlackDark,
            tint = MaterialTheme.colorScheme.primary,
            size = 15.dp,
        )
        Spacer(Modifier.width(6.dp))
        Text("主题", style = MaterialTheme.typography.labelLarge, color = Ink)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThemeQuickSheet(
    state: MainUiState,
    viewModel: MainViewModel,
    onOpenMoreAppearance: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    AppModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "外观与主题",
                    style = MaterialTheme.typography.titleLarge,
                    color = Ink,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.semantics { contentDescription = "关闭外观弹层" },
                ) {
                    AppIconGlyph(AppIcon.CLOSE, size = 20.dp, tint = Muted)
                }
            }
            AppearanceSelector(
                themeMode = state.themeMode,
                themeColor = state.themeColor,
                pureBlackDark = state.pureBlackDark,
                onThemeMode = viewModel::setThemeMode,
                onThemeColor = viewModel::setThemeColor,
                onPureBlackDark = viewModel::setPureBlackDark,
                onReset = viewModel::resetAppearance,
                compact = true,
            )
            InsetGroupedSection {
                InsetListRow(
                    title = "更多外观与预览",
                    subtitle = "查看听书配色预览与材质说明",
                    leadingIcon = AppIcon.GEAR,
                    onClick = onOpenMoreAppearance,
                )
            }
        }
    }
}

/** 底部 4 个主导航的线性图标：声音固定使用 VOICE，切到在线服务不变为地球。 */
private fun primaryNavIcon(section: AppSection): AppIcon = when (section) {
    AppSection.WORKBENCH -> AppIcon.TEXT
    AppSection.BOOKS -> AppIcon.BOOK
    AppSection.PACKS, AppSection.ONLINE_SERVICES -> AppIcon.VOICE
    AppSection.SETTINGS -> AppIcon.GEAR
    AppSection.REPLACEMENTS -> AppIcon.SWAP
}

private val PrimaryNavSections = listOf(
    AppSection.WORKBENCH to "朗读",
    AppSection.BOOKS to "角色",
    AppSection.PACKS to "声音",
    AppSection.SETTINGS to "设置",
)

private fun miniPlayerSummary(state: MainUiState): String {
    if (state.readingControls().preparing) return "正在准备朗读"
    val voice = state.playbackVoiceName.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""
    if (state.isPreview) return "正在试听$voice"
    val progress = if (state.totalSegments > 0 && state.currentSegmentIndex >= 0) {
        "第 ${state.currentSegmentIndex + 1}/${state.totalSegments} 段"
    } else if (state.isPaused) {
        "朗读已暂停"
    } else {
        "正在朗读"
    }
    return progress + voice
}

@Composable
private fun BottomPanel(
    state: MainUiState,
    viewModel: MainViewModel,
    backdrop: GlassBackdropState,
    onOpenLogs: () -> Unit,
    onSelectTab: (AppSection) -> Unit,
) {
    val hasActiveSession = state.isSpeaking || state.isPaused
    if (state.isDetailPage && !hasActiveSession) return

    val prefs = LocalVisualPreferences.current
    val controls = state.readingControls()
    val primaryAction: () -> Unit = when (controls.primary) {
        ReadingAction.START -> viewModel::speak
        ReadingAction.PAUSE -> viewModel::pause
        ReadingAction.RESUME -> viewModel::resume
        ReadingAction.STOP_PREVIEW -> viewModel::stopPreview
    }
    val primaryLabel = when {
        controls.preparing -> "准备中…"
        controls.primary == ReadingAction.START -> "开始朗读"
        controls.primary == ReadingAction.PAUSE -> "暂停"
        controls.primary == ReadingAction.RESUME -> "继续"
        else -> "停止试听"
    }
    val primaryIcon = when (controls.primary) {
        ReadingAction.PAUSE -> AppIcon.PAUSE
        ReadingAction.STOP_PREVIEW -> AppIcon.STOP
        else -> AppIcon.PLAY
    }

    Surface(
        color = Color.Transparent,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = Modifier.glassChromeSurface(backdrop = backdrop, specularTop = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (state.isDetailPage) Modifier.navigationBarsPadding() else Modifier),
        ) {
            // 非朗读页且存在活动播放/暂停会话：单行悬浮迷你播控，与底栏共用同一玻璃层。
            if (state.section != AppSection.WORKBENCH && hasActiveSession) {
                if (!state.isPreview && state.totalSegments > 0) {
                    LinearProgressIndicator(
                        progress = { (state.completedSegments.toFloat() / state.totalSegments).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                        trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clickable(enabled = state.onlineEditor == null, role = Role.Button, onClickLabel = "返回朗读页查看进度") {
                                viewModel.selectSection(AppSection.WORKBENCH)
                            }
                            .padding(vertical = 6.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = miniPlayerSummary(state),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = Ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (state.isPaused && !state.isPreview) {
                            Text(
                                text = "已暂停 · 点此返回朗读",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    IconButton(
                        onClick = primaryAction,
                        enabled = controls.primaryEnabled,
                        modifier = Modifier.semantics { contentDescription = primaryLabel },
                    ) {
                        AppIconGlyph(primaryIcon, size = 22.dp, tint = MaterialTheme.colorScheme.primary)
                    }
                    if (controls.showStop) {
                        IconButton(
                            onClick = viewModel::stop,
                            modifier = Modifier.semantics {
                                contentDescription = if (controls.preparing) "取消朗读" else "停止朗读"
                            },
                        ) {
                            AppIconGlyph(AppIcon.STOP, size = 18.dp, tint = Muted)
                        }
                    }
                }
                if (!state.isDetailPage) InsetDivider(startIndent = 16.dp)
            }

            // 朗读根页：精简一体化播控条，异常/准备提示按需弹性滑入，常态零占位浪费。
            if (state.section == AppSection.WORKBENCH) {
                val showAlertBanner = state.readingSaveError != null ||
                    state.playbackError ||
                    state.playbackFallbackReason != null ||
                    controls.preparing
                val alertText = state.readingSaveError
                    ?: state.playbackFallbackReason?.let { "临时回落：$it" }
                    ?: state.statusMessage

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    LogEventBar(onClick = onOpenLogs)
                    AnimatedVisibility(
                        visible = showAlertBanner,
                        enter = fadeIn(FluidMotion.standardSpring(prefs.reducedMotion)) +
                            expandVertically(FluidMotion.standardSpring(prefs.reducedMotion)),
                        exit = fadeOut(FluidMotion.standardSpring(prefs.reducedMotion)) +
                            shrinkVertically(FluidMotion.standardSpring(prefs.reducedMotion)),
                    ) {
                        Text(
                            text = alertText,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.playbackError || state.readingSaveError != null) MaterialTheme.colorScheme.tertiary else Muted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (controls.showSegments) {
                            IconButton(
                                onClick = viewModel::previousSegment,
                                enabled = controls.previousEnabled,
                                modifier = Modifier.semantics { contentDescription = "上一段" },
                            ) {
                                AppIconGlyph(
                                    icon = AppIcon.CHEVRON_UP,
                                    size = 20.dp,
                                    tint = if (controls.previousEnabled) Ink else Muted.copy(alpha = 0.4f),
                                )
                            }
                        }
                        val primaryInteraction = remember { MutableInteractionSource() }
                        Button(
                            onClick = primaryAction,
                            enabled = controls.primaryEnabled,
                            interactionSource = primaryInteraction,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .fluidPressScale(primaryInteraction, enabled = controls.primaryEnabled),
                        ) {
                            AppIconGlyph(primaryIcon, size = 18.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(primaryLabel, style = MaterialTheme.typography.labelLarge)
                        }
                        if (controls.showSegments) {
                            IconButton(
                                onClick = viewModel::nextSegment,
                                enabled = controls.nextEnabled,
                                modifier = Modifier.semantics { contentDescription = "下一段" },
                            ) {
                                AppIconGlyph(
                                    icon = AppIcon.CHEVRON_DOWN,
                                    size = 20.dp,
                                    tint = if (controls.nextEnabled) Ink else Muted.copy(alpha = 0.4f),
                                )
                            }
                        }
                        if (controls.showStop) {
                            if (controls.showSegments) {
                                IconButton(
                                    onClick = viewModel::stop,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant)
                                        .semantics { contentDescription = if (controls.preparing) "取消朗读" else "停止朗读" },
                                ) {
                                    AppIconGlyph(AppIcon.STOP, size = 18.dp, tint = Ink)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = viewModel::stop,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(if (controls.preparing) "取消" else "停止")
                                }
                            }
                        }
                    }

                    val showSecondaryRow = controls.showRestart ||
                        controls.showResumeReading ||
                        (state.playbackError && state.isPaused && !state.isPreview)
                    AnimatedVisibility(
                        visible = showSecondaryRow,
                        enter = fadeIn(FluidMotion.standardSpring(prefs.reducedMotion)) +
                            expandVertically(FluidMotion.standardSpring(prefs.reducedMotion)),
                        exit = fadeOut(FluidMotion.standardSpring(prefs.reducedMotion)) +
                            shrinkVertically(FluidMotion.standardSpring(prefs.reducedMotion)),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (controls.showRestart) {
                                TextButton(onClick = viewModel::speak, enabled = state.text.isNotBlank()) {
                                    Text("从头朗读")
                                }
                            }
                            if (controls.showResumeReading) {
                                TextButton(onClick = viewModel::resume) {
                                    Text("结束试听，继续原朗读")
                                }
                            }
                            if (state.playbackError && state.isPaused && !state.isPreview) {
                                TextButton(onClick = viewModel::retryCurrentSegment) { Text("重试当前段") }
                                TextButton(onClick = viewModel::useStandbyVoice) { Text("使用备用音色") }
                            }
                        }
                    }
                }
                InsetDivider(startIndent = 16.dp)
            }

            if (!state.isDetailPage) {
                NavigationBar(
                    containerColor = Color.Transparent,
                    tonalElevation = 0.dp,
                ) {
                    PrimaryNavSections.forEach { (section, label) ->
                        val selected = state.section == section || (section == AppSection.PACKS && state.section.isSoundSection())
                        NavigationBarItem(
                            selected = selected,
                            onClick = { onSelectTab(section) },
                            icon = { AppIconGlyph(primaryNavIcon(section), size = 22.dp) },
                            label = {
                                Text(
                                    text = label,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                                unselectedIconColor = Muted,
                                unselectedTextColor = Muted,
                            ),
                        )
                    }
                }
            }
        }
    }
}
