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
import androidx.compose.material3.AlertDialog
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
import app.noveltts.ui.rules.RolesPage
import app.noveltts.ui.settings.SettingsPage
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import app.noveltts.ui.theme.ThemeModeSelector
import app.noveltts.ui.workbench.WorkbenchPage
import kotlinx.coroutines.launch

/**
 * 应用外壳：左侧抽屉切换各页面，底部面板承载朗读控制与状态行。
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
    var showTheme by rememberSaveable { mutableStateOf(false) }
    if (showTheme) AlertDialog(
        onDismissRequest = { showTheme = false },
        title = { Text("主题模式") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ThemeModeSelector(state.themeMode) { viewModel.setThemeMode(it); showTheme = false }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton({ showTheme = false }) { Text("关闭") } },
    )
    BackgroundNotificationPermission(active = state.isSpeaking || state.forwardRunning)
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    var showLogs by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    BackHandler(enabled = showLogs) { showLogs = false }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) viewModel.importPack(uri)
    }

    var pendingSettingsDetail by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(openSectionOnStart, openLogsOnStart, openIntegrationOnStart, openSettingsDetailOnStart) {
        if (openIntegrationOnStart) pendingSettingsDetail = "INTEGRATION"
        else if (openSettingsDetailOnStart != null) pendingSettingsDetail = openSettingsDetailOnStart
        if (openLogsOnStart) showLogs = true
        if (openSectionOnStart != null) viewModel.selectSection(openSectionOnStart)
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
                        androidx.compose.material3.TextButton({ showTheme = true },
                            modifier = Modifier.semantics { contentDescription = "主题模式：${state.themeMode.label}" }) { Text("主题") }
                    },
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            MenuCloseIcon(expanded = drawerState.isOpen)
                        }
                    },
                    title = {
                        Column {
                            Text(text = "NovelTTS", fontWeight = FontWeight.SemiBold, color = Ink)
                            Text(
                                text = state.section.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                        }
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
                        onSelect = viewModel::selectSection,
                        onImport = {
                            importLauncher.launch(
                                arrayOf("application/zip", "application/octet-stream", "*/*"),
                            )
                        },
                    )

                    AppSection.ROLES -> RolesPage(state = state, viewModel = viewModel)
                    AppSection.BOOKS -> app.noveltts.ui.books.BookRolesPage(state, viewModel)
                    AppSection.REPLACEMENTS -> ReplacementsPage(state = state, viewModel = viewModel)
                    AppSection.SETTINGS -> SettingsPage(
                        state = state,
                        viewModel = viewModel,
                        onOpenSystemSpeechSettings = onOpenSystemSpeechSettings,

                        openDetail = pendingSettingsDetail,
                        onOpenConsumed = { pendingSettingsDetail = null },
                        backEnabled = !drawerState.isOpen,
                    )
                }
            }
        }
    }
    BackHandler(enabled = drawerState.isOpen) { scope.launch { drawerState.close() } }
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
    AppSection.ROLES -> AppIcon.PERSON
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
    AppSection.ROLES,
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
            NavigationDrawerItem(
                label = { Text(AppSection.ONLINE_SERVICES.label) },
                icon = { AppIconGlyph(AppIcon.GLOBE) },
                selected = current == AppSection.ONLINE_SERVICES,
                onClick = { onSelect(AppSection.ONLINE_SERVICES) },
                modifier = Modifier.padding(horizontal = 12.dp),
            )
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
    Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 8.dp) {
        Column(modifier = Modifier.fillMaxWidth()) {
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
                    if (!state.isPreview) androidx.compose.material3.TextButton(
                        onClick = if (state.isPaused) viewModel::resume else viewModel::pause,
                    ) { Text(if (state.isPaused) "继续" else "暂停") }
                    androidx.compose.material3.TextButton(onClick = if (state.isPreview) viewModel::stopPreview else viewModel::stop) {
                        Text(if (state.isPreview) "停止试听" else "停止")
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
                        if (state.isSpeaking) {
                            OutlinedButton(onClick = viewModel::stop, modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    AppIconGlyph(AppIcon.STOP, size = 20.dp)
                                    Spacer(Modifier.width(8.dp))
                                    Text("停止朗读")
                                }
                            }
                        } else {
                            Button(onClick = if (state.isPaused) viewModel::resume else viewModel::speak, modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    AppIconGlyph(AppIcon.PLAY, size = 20.dp)
                                    Spacer(Modifier.width(8.dp))
                                    Text(if (state.isPaused) "继续朗读" else "开始朗读")
                                }
                            }
                        }
                    }
                    if (state.isSpeaking && !state.isPreview || state.isPaused) {
                        Row(modifier = Modifier.fillMaxWidth()) {
                            androidx.compose.material3.TextButton(onClick = viewModel::previousSegment, modifier = Modifier.weight(1f)) { Text("上一段") }
                            androidx.compose.material3.TextButton(
                                onClick = if (state.isPaused) viewModel::speak else viewModel::pause,
                                modifier = Modifier.weight(1f),
                            ) { Text(if (state.isPaused) "重新朗读" else "暂停") }
                            androidx.compose.material3.TextButton(onClick = viewModel::nextSegment, modifier = Modifier.weight(1f)) { Text("下一段") }
                        }
                    }
                    if (state.playbackError && state.isPaused) Row(modifier = Modifier.fillMaxWidth()) {
                        androidx.compose.material3.TextButton(onClick = viewModel::retryCurrentSegment, modifier = Modifier.weight(1f)) { Text("重试当前段") }
                        androidx.compose.material3.TextButton(onClick = viewModel::useStandbyVoice, modifier = Modifier.weight(1f)) { Text("使用备用音色") }
                    }
                    LogEventBar(onClick = onOpenLogs)
                    Spacer(Modifier.height(2.dp))
                    // 固定两行：状态文案长短变化（合成/播放/失败）不再让底部面板和上方内容区跟着伸缩。
                    Text(
                        text = state.readingSaveError ?: state.statusMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = Muted,
                        minLines = 2,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            NavigationBar(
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
