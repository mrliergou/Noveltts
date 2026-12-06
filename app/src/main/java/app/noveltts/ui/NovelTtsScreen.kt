package app.noveltts.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.BackgroundNotificationPermission
import app.noveltts.ui.common.MenuCloseIcon
import app.noveltts.ui.log.LogEventBar
import app.noveltts.ui.log.LogPage
import app.noveltts.ui.packs.PacksPage
import app.noveltts.ui.rules.ReplacementsPage
import app.noveltts.ui.settings.SettingsPage
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import app.noveltts.ui.settings.SettingsDetailPage
import app.noveltts.ui.workbench.WorkbenchPage
import kotlinx.coroutines.launch

/**
 * 应用外壳：底部切换四个主页面，抽屉补充工具入口，播放条承载朗读控制与状态。
 * 各页面实现位于 `ui/workbench`、`ui/packs`、`ui/rules`、`ui/settings`。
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
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.padding(24.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
                Text(state.startupError ?: "正在加载配置与音色…", style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(16.dp))
                if (state.startupError != null) Button(onClick = viewModel::refreshAll) { Text("重新加载") }
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        return
    }
    var lastSoundSection by rememberSaveable { mutableStateOf(AppSection.PACKS) }
    var managedSource by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(state.section) { if (state.section.isSoundSection()) lastSoundSection = state.section }
    BackgroundNotificationPermission(active = state.isSpeaking || state.forwardRunning)
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val drawerActive = drawerState.isOpen || drawerState.targetValue == DrawerValue.Open || drawerState.isAnimationRunning
    var showLogs by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val pageStates = rememberSaveableStateHolder()
    BackHandler(enabled = showLogs) { showLogs = false }
    // Registered before page editors; their modal back handlers retain priority.
    BackHandler(enabled = !showLogs && !drawerActive && state.canNavigateBack) { viewModel.navigateBack() }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) viewModel.importPack(uri)
    }

    LaunchedEffect(openSectionOnStart, openGlobalRolesOnStart, openLogsOnStart, openIntegrationOnStart, openSettingsDetailOnStart) {
        if (openLogsOnStart) showLogs = true
        if (openSectionOnStart == AppSection.BOOKS) viewModel.openRoles(openGlobalRolesOnStart)
        else if (openSectionOnStart != null) viewModel.selectSection(openSectionOnStart)
        val detail = if (openIntegrationOnStart) SettingsDetailPage.INTEGRATION
            else SettingsDetailPage.entries.firstOrNull { it.name == openSettingsDetailOnStart }
        if (detail != null) viewModel.openSettingsDetail(detail)
        onOpenConsumed()
    }

    var dismissedRecovery by rememberSaveable { mutableStateOf<String?>(null) }
    state.recoveryWarning?.takeIf { it != dismissedRecovery }?.let { message ->
        app.noveltts.ui.common.ConfirmDialog(title = "请检查还原后的配置", message = message,
            confirmLabel = "知道了", dangerous = false, onConfirm = { dismissedRecovery = message },
            onDismiss = { dismissedRecovery = message })
    }
    if (showLogs) {
        LogPage(onBack = { showLogs = false })
        return
    }

    app.noveltts.ui.common.ProvideVoiceFilters(state.voiceSourceKeys, state.voiceCatalogLoaded && state.packProblems.isEmpty()) {
    androidx.compose.runtime.CompositionLocalProvider(app.noveltts.ui.common.LocalManageSounds provides { source: String ->
        viewModel.stopPreview()
        managedSource = source
    }) {
    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = !state.isDetailPage,
        drawerContent = {
            AppDrawer(
                current = state.section,
                onSelect = { section ->
                    viewModel.selectSection(if (section == AppSection.PACKS) lastSoundSection else section)
                    scope.launch { drawerState.close() }
                },
                onOpenLogs = {
                    showLogs = true
                    scope.launch { drawerState.close() }
                },
                onOpenSystemSpeechSettings = {
                    scope.launch { drawerState.close() }
                    onOpenSystemSpeechSettings()
                },
            )
        },
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    actions = {
                        if (!state.isDetailPage) androidx.compose.material3.TextButton({ viewModel.openSettingsDetail(SettingsDetailPage.APPEARANCE) },
                            modifier = Modifier.semantics { contentDescription = "主题与配色：${state.themeMode.label}，${state.themeColor.label}" }) { Text("主题") }
                    },
                    navigationIcon = {
                        if (state.isDetailPage) {
                            IconButton(onClick = viewModel::navigateBack, modifier = Modifier.semantics { contentDescription = "返回上一页" }) {
                                AppIconGlyph(AppIcon.ARROW_BACK)
                            }
                        } else {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                MenuCloseIcon(expanded = drawerState.isOpen)
                            }
                        }
                    },
                    title = {
                        Text(text = state.settingsDetail?.title ?: when {
                            state.section.isSoundSection() -> "声音"
                            state.section == AppSection.REPLACEMENTS -> "替换规则"
                            else -> state.section.label
                        }, fontWeight = FontWeight.SemiBold, color = Ink)
                    },
                )
            },
            bottomBar = {
                BottomPanel(
                    state = state,
                    viewModel = viewModel,
                    onOpenLogs = { showLogs = true },
                    onOpenSounds = { viewModel.selectSection(lastSoundSection) },
                )
            },
        ) { innerPadding ->
            pageStates.SaveableStateProvider("${state.section.name}/${state.settingsDetail?.name ?: "index"}") {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                when (state.section) {
                    AppSection.WORKBENCH -> WorkbenchPage(state = state, viewModel = viewModel)
                    AppSection.ONLINE_SERVICES, AppSection.PACKS -> SoundsPage(
                        state = state,
                        viewModel = viewModel,
                        section = state.section,
                        onSelect = viewModel::switchSoundSection,
                        onImport = {
                            importLauncher.launch(
                                arrayOf("application/zip", "application/octet-stream", "*/*"),
                            )
                        },
                    )

                    AppSection.BOOKS -> app.noveltts.ui.books.BookRolesPage(state.toBooksUiState(), state.toRulesUiState(), viewModel)
                    AppSection.REPLACEMENTS -> ReplacementsPage(state = state.toRulesUiState(), viewModel = viewModel)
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
    BackHandler(enabled = drawerActive) { scope.launch { drawerState.close() } }
    managedSource?.let { source ->
        SoundManagementDialog(source, state, viewModel,
            onImport = { importLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
            onDismiss = { viewModel.stopPreview(); managedSource = null })
    }
    }
    }
    state.pendingPackUpdate?.let { preview ->
        app.noveltts.ui.common.ConfirmDialog(title = "确认更新语音包",
            message = "${preview.name}　${preview.previousVersion} → ${preview.nextVersion}\n" +
                "全局角色 ${preview.linkedRoles ?: "未知"} · 书籍人物 ${preview.linkedCharacters ?: "未知"}\n" +
                "书籍声音池 ${preview.linkedPools ?: "未知"} · 阅读方案 ${preview.linkedProfiles ?: "未知"}\n" +
                "默认音色设置 ${preview.linkedDefaults}\n" +
                "更新会保留原绑定。缺失音色按原规则回落。",
            confirmLabel = "更新", dangerous = false, onConfirm = { viewModel.confirmPackUpdate(true) }, onDismiss = { viewModel.confirmPackUpdate(false) })
    }
}

/** 抽屉与底部导航的线性图标映射：图标仅作辅助，文字标签始终保留。 */
private fun AppSection.icon(): AppIcon = when (this) {
    AppSection.WORKBENCH -> AppIcon.TEXT
    AppSection.PACKS -> AppIcon.FOLDER
    AppSection.ONLINE_SERVICES -> AppIcon.GLOBE
    AppSection.BOOKS -> AppIcon.BOOK
    AppSection.REPLACEMENTS -> AppIcon.SWAP
    AppSection.SETTINGS -> AppIcon.GEAR
}

/** 高频 4 个底部主导航：用“角色”承载按书人物配音，避免单字“书籍”引起书架联想。 */
private val PrimaryNavSections = listOf(
    AppSection.WORKBENCH to "工作台",
    AppSection.BOOKS to "角色",
    AppSection.PACKS to "声音",
    AppSection.SETTINGS to "设置",
)

private val SecondaryDrawerSections = listOf(
    AppSection.REPLACEMENTS,
)

@Composable
private fun AppDrawer(
    current: AppSection,
    onSelect: (AppSection) -> Unit,
    onOpenLogs: () -> Unit,
    onOpenSystemSpeechSettings: () -> Unit,
) {
    ModalDrawerSheet(modifier = Modifier.width(272.dp)) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(vertical = 18.dp),
        ) {
            Column(modifier = Modifier.padding(horizontal = 20.dp)) {
                Text(
                    text = "NovelTTS",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = Ink,
                )
                Text(
                    text = "多语音合成工作台",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
            }
            Spacer(Modifier.height(12.dp))
            PrimaryNavSections.forEach { (section, label) ->
                NavigationDrawerItem(
                    label = { Text(label) },
                    icon = { AppIconGlyph(section.icon()) },
                    selected = current == section || (section == AppSection.PACKS && current.isSoundSection()),
                    onClick = { onSelect(section) },
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            HorizontalDivider(modifier = Modifier.padding(horizontal = 20.dp))
            Spacer(Modifier.height(8.dp))
            Text(
                text = "高级规则与工具",
                style = MaterialTheme.typography.labelSmall,
                color = Muted,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            SecondaryDrawerSections.forEach { section ->
                NavigationDrawerItem(
                    label = { Text(section.label) },
                    icon = { AppIconGlyph(section.icon()) },
                    selected = current == section,
                    onClick = { onSelect(section) },
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
            NavigationDrawerItem(
                label = { Text("诊断日志") },
                icon = { AppIconGlyph(AppIcon.TERMINAL) },
                selected = false,
                onClick = onOpenLogs,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            NavigationDrawerItem(
                label = { Text("打开系统语音设置") },
                icon = { AppIconGlyph(AppIcon.EXTERNAL) },
                selected = false,
                onClick = onOpenSystemSpeechSettings,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "在系统语音设置中选择 NovelTTS 后，可供阅读器调用",
                style = MaterialTheme.typography.labelSmall,
                color = Muted,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
    }
}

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
    onOpenLogs: () -> Unit,
    onOpenSounds: () -> Unit,
) {
    if (state.isDetailPage && !state.isSpeaking && !state.isPaused) return
    val controls = state.readingControls()
    val primaryAction: () -> Unit = when (controls.primary) {
        ReadingAction.START -> viewModel::speak
        ReadingAction.PAUSE -> viewModel::pause
        ReadingAction.RESUME -> viewModel::resume
        ReadingAction.STOP_PREVIEW -> viewModel::stopPreview
    }
    val primaryLabel = when {
        controls.preparing -> "准备朗读…"
        controls.primary == ReadingAction.START -> "开始朗读"
        controls.primary == ReadingAction.PAUSE -> "暂停朗读"
        controls.primary == ReadingAction.RESUME -> "继续朗读"
        else -> "停止试听"
    }
    val primaryIcon = when (controls.primary) {
        ReadingAction.PAUSE -> AppIcon.PAUSE
        ReadingAction.STOP_PREVIEW -> AppIcon.STOP
        else -> AppIcon.PLAY
    }
    Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 8.dp) {
        Column(modifier = Modifier.fillMaxWidth().then(if (state.isDetailPage) Modifier.navigationBarsPadding() else Modifier)) {
            if (state.section != AppSection.WORKBENCH && (state.isSpeaking || state.isPaused)) {
                if (!state.isPreview && state.totalSegments > 0) {
                    LinearProgressIndicator(
                        progress = { (state.completedSegments.toFloat() / state.totalSegments).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp),
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button, onClickLabel = "返回工作台查看朗读") {
                            viewModel.selectSection(AppSection.WORKBENCH)
                        }
                        .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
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
                                text = "已暂停 · 点此返回工作台",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    androidx.compose.material3.TextButton(
                        onClick = primaryAction, enabled = controls.primaryEnabled,
                    ) { Text(when {
                        controls.preparing -> "准备中"
                        state.isPreview -> "停止试听"
                        state.isPaused -> "继续"
                        else -> "暂停"
                    }) }
                    if (controls.showStop) androidx.compose.material3.TextButton(onClick = viewModel::stop) {
                        Text(if (controls.preparing) "取消" else "停止")
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            if (state.section == AppSection.WORKBENCH) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = primaryAction, enabled = controls.primaryEnabled, modifier = Modifier.weight(1f)) {
                            AppIconGlyph(primaryIcon, size = 20.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(primaryLabel)
                        }
                        if (controls.showStop) {
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton(onClick = viewModel::stop) {
                                Text(if (controls.preparing) "取消" else "停止")
                            }
                        }
                    }
                    if (controls.showSegments) {
                        Row(modifier = Modifier.fillMaxWidth()) {
                            androidx.compose.material3.TextButton(onClick = viewModel::previousSegment,
                                enabled = controls.previousEnabled, modifier = Modifier.weight(1f)) { Text("上一段") }
                            if (controls.showRestart) androidx.compose.material3.TextButton(
                                onClick = viewModel::speak, enabled = state.text.isNotBlank(), modifier = Modifier.weight(1f),
                            ) { Text("从头朗读") }
                            androidx.compose.material3.TextButton(onClick = viewModel::nextSegment,
                                enabled = controls.nextEnabled, modifier = Modifier.weight(1f)) { Text("下一段") }
                        }
                    }
                    if (controls.showResumeReading) androidx.compose.material3.TextButton(onClick = viewModel::resume) {
                        Text("结束试听，继续原朗读")
                    }
                    if (state.playbackError && state.isPaused && !state.isPreview) Row(modifier = Modifier.fillMaxWidth()) {
                        androidx.compose.material3.TextButton(onClick = viewModel::retryCurrentSegment, modifier = Modifier.weight(1f)) { Text("重试当前段") }
                        androidx.compose.material3.TextButton(onClick = viewModel::useStandbyVoice, modifier = Modifier.weight(1f)) { Text("使用备用音色") }
                    }
                    LogEventBar(onClick = onOpenLogs)
                    Spacer(Modifier.height(2.dp))
                    // 固定两行：状态文案长短变化（合成/播放/失败）不再让底部面板和上方内容区跟着伸缩。
                    Text(
                        text = state.readingSaveError ?: if (!state.isSpeaking && !state.isPaused && state.text.isBlank())
                            "输入或粘贴文字后即可开始朗读。" else state.statusMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = Muted,
                        minLines = 2,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            if (!state.isDetailPage) NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface,
                tonalElevation = 0.dp,
            ) {
                PrimaryNavSections.forEach { (section, label) ->
                    NavigationBarItem(
                        selected = state.section == section || (section == AppSection.PACKS && state.section.isSoundSection()),
                        onClick = { if (section == AppSection.PACKS) onOpenSounds() else viewModel.selectSection(section) },
                        icon = { AppIconGlyph(section.icon(), size = 22.dp) },
                        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
        }
    }
}
