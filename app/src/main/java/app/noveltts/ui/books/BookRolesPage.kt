package app.noveltts.ui.books

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.noveltts.domain.BookCharacter
import app.noveltts.domain.BookLibrary
import app.noveltts.domain.BookRoleProfile
import app.noveltts.domain.BookVoiceMode
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.RoleDetailPage
import app.noveltts.ui.RolesSubTab
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.AppModalBottomSheet
import app.noveltts.ui.common.Badge
import app.noveltts.ui.common.ConfirmDialog
import app.noveltts.ui.common.EmptyState
import app.noveltts.ui.common.FluidMotion
import app.noveltts.ui.common.InsetDivider
import app.noveltts.ui.common.InsetGroupedSection
import app.noveltts.ui.common.InsetListRow
import app.noveltts.ui.common.LocalTabReselectTick
import app.noveltts.ui.common.SearchField
import app.noveltts.ui.common.WideContentContainer
import app.noveltts.ui.common.effectiveVoicePreference
import app.noveltts.ui.common.voiceBindingText
import app.noveltts.ui.common.voicePreferenceLabel
import app.noveltts.ui.common.voicePreferenceStatus
import app.noveltts.ui.rules.GenderHintRuleEditorPage
import app.noveltts.ui.rules.ReplacementsPage
import app.noveltts.ui.rules.RolesPage
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.LocalVisualPreferences
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.launch

/**
 * 统一角色与规则中心：
 * - 顶部三段切换：配音规则 / 全局角色 / 替换规则（大字号自动降级下拉选择）；
 * - 声音池与防误触忽略池以标准推送二级页呈现，不再把长列表或芯片墙堆在首页。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookRolesPage(state: MainUiState, viewModel: MainViewModel) {
    // 推送进入声音池或忽略池二级页：复用应用外壳单顶栏返回与悬浮迷你播控。
    state.roleDetail?.let { detail ->
        val active = state.bookLibrary.activeBook
        when {
            detail == RoleDetailPage.ADVANCED_RECOGNITION -> AdvancedRecognitionPage(state, viewModel)
            detail == RoleDetailPage.SPEAKER_CUES -> AdvancedRecognitionPage(state, viewModel)
            detail == RoleDetailPage.SPEAKER_CUE_EDITOR -> SpeakerCueEditorPage(state, viewModel)
            detail == RoleDetailPage.GENDER_HINT_EDITOR -> GenderHintRuleEditorPage(state, viewModel)
            active == null -> LaunchedEffect(detail) { viewModel.navigateBack() }
            detail == RoleDetailPage.VOICE_POOL -> VoicePoolPage(active, state, viewModel)
            detail == RoleDetailPage.IGNORED_NAMES -> IgnoredNamesPage(active, state, viewModel)
        }
        return
    }

    var tabMenuOpen by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val useCompactTabPicker = density.fontScale > 1.35f ||
        LocalConfiguration.current.screenWidthDp / density.fontScale < 340f

    Column(Modifier.fillMaxSize()) {
        WideContentContainer {
            if (useCompactTabPicker) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    OutlinedButton(
                        onClick = { tabMenuOpen = true },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text("当前视图：${state.rolesTab.label}", modifier = Modifier.weight(1f))
                        AppIconGlyph(AppIcon.CHEVRON_DOWN, size = 16.dp)
                    }
                    DropdownMenu(expanded = tabMenuOpen, onDismissRequest = { tabMenuOpen = false }) {
                        RolesSubTab.entries.forEach { tab ->
                            DropdownMenuItem(
                                text = { Text(tab.label) },
                                onClick = { tabMenuOpen = false; viewModel.selectRoleTab(tab) },
                            )
                        }
                    }
                }
            } else {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    RolesSubTab.entries.forEachIndexed { index, tab ->
                        SegmentedButton(
                            selected = state.rolesTab == tab,
                            onClick = { viewModel.selectRoleTab(tab) },
                            shape = SegmentedButtonDefaults.itemShape(index, RolesSubTab.entries.size),
                            colors = SegmentedButtonDefaults.colors(
                                activeContainerColor = MaterialTheme.colorScheme.primary,
                                activeContentColor = MaterialTheme.colorScheme.onPrimary,
                                inactiveContainerColor = MaterialTheme.colorScheme.surface,
                                inactiveContentColor = MaterialTheme.colorScheme.onSurface,
                            ),
                            label = { Text(tab.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
            }
        }
        InsetDivider(startIndent = 0.dp)
        Box(Modifier.weight(1f)) {
            when (state.rolesTab) {
                RolesSubTab.BOOK -> VoiceProfileRolesPage(
                    state = state,
                    viewModel = viewModel,
                )
                RolesSubTab.GLOBAL -> RolesPage(
                    state = state,
                    viewModel = viewModel,
                    onOpenGenderRules = { viewModel.openAdvancedRecognition(tab = 1) },
                )
                RolesSubTab.REPLACEMENTS -> ReplacementsPage(state, viewModel)
            }
        }
    }
}

@Composable
private fun VoiceProfileRolesPage(
    state: MainUiState,
    viewModel: MainViewModel,
) {
    val prefs = LocalVisualPreferences.current
    val listState = rememberLazyListState()
    val reselectTick = LocalTabReselectTick.current
    LaunchedEffect(reselectTick) {
        if (reselectTick > 0) listState.animateScrollToItem(0)
    }

    var editorKind by rememberSaveable { mutableStateOf("") }
    var editorBookId by rememberSaveable { mutableStateOf("") }
    var editorCharacterId by rememberSaveable { mutableStateOf("") }
    var candidateName by rememberSaveable { mutableStateOf("") }
    var pendingDeleteBook by remember { mutableStateOf<BookRoleProfile?>(null) }
    var pendingDeleteCharacter by remember { mutableStateOf<Pair<BookRoleProfile, BookCharacter>?>(null) }
    var recoveryPreview by remember { mutableStateOf<Pair<String, Int>?>(null) }
    var recoveryError by rememberSaveable { mutableStateOf<String?>(null) }
    var recoveryChecking by remember { mutableStateOf(false) }
    var showRulePicker by rememberSaveable { mutableStateOf(false) }
    var showManagement by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val profile = state.bookLibrary.activeBook
    var query by rememberSaveable(profile?.id) { mutableStateOf("") }
    val editable = state.booksLoadError == null && !state.bookBusy
    var showCandidates by rememberSaveable(profile?.id) { mutableStateOf(false) }
    var reviewOnly by rememberSaveable(profile?.id) { mutableStateOf(false) }
    val usableVoiceIds = remember(state.voices) {
        state.voices.filter { it.usable }.mapTo(HashSet()) { it.systemName }
    }
    val needsReview = remember(profile?.characters, usableVoiceIds) {
        profile?.characters.orEmpty().filter { it.needsVoiceReview(usableVoiceIds) }
    }
    val candidatesOpen = showCandidates && !profile?.candidates.isNullOrEmpty()
    val reviewing = reviewOnly && needsReview.isNotEmpty()
    LaunchedEffect(profile?.candidates.isNullOrEmpty()) {
        if (profile?.candidates.isNullOrEmpty()) showCandidates = false
    }
    val characters = remember(profile?.characters, needsReview, reviewing, query) {
        val roster = if (reviewing) needsReview else profile?.characters.orEmpty()
        roster.filter { person -> person.names.any { it.contains(query.trim(), ignoreCase = true) } }
    }
    LaunchedEffect(needsReview.isEmpty()) {
        if (needsReview.isEmpty()) reviewOnly = false
    }

    fun openEditor(kind: String, source: BookRoleProfile? = null, character: BookCharacter? = null, initialCandidateName: String = "") {
        editorKind = kind
        editorBookId = source?.id.orEmpty()
        editorCharacterId = character?.id.orEmpty()
        candidateName = initialCandidateName
    }

    fun checkRecovery() {
        recoveryChecking = true
        scope.launch {
            try {
                viewModel.bookRecoveryPreview().onSuccess {
                    recoveryError = null
                    recoveryPreview = it
                }.onFailure { recoveryError = it.message ?: "没有可用备份" }
            } finally {
                recoveryChecking = false
            }
        }
    }

    WideContentContainer(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            // 无框编辑式规则头：点按规则名直接切换，副标题交代跨书复用与规模。
            item(key = "rule-header") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clickable(enabled = editable, role = Role.Button, onClickLabel = "切换配音规则") {
                                    showRulePicker = true
                                }
                                .padding(vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = profile?.name ?: "仅使用全局角色",
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = Ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                AppIconGlyph(AppIcon.CHEVRON_DOWN, size = 18.dp, tint = Muted)
                                if (profile?.isBuiltIn == true) {
                                    Badge(text = "内置", highlight = true)
                                }
                            }
                            val available = profile?.voicePool?.count { it in usableVoiceIds } ?: 0
                            val subtitle = if (profile != null) {
                                "跨书沿用 · 声音池可用 $available 个"
                            } else {
                                "已暂停局部人物匹配与发现 · 点击可切回配音规则"
                            }
                            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                        Box {
                            IconButton({ showManagement = true }, enabled = !state.bookBusy && !recoveryChecking) {
                                AppIconGlyph(AppIcon.MORE, contentDescription = "配音规则更多操作")
                            }
                            DropdownMenu(showManagement, { showManagement = false }) {
                                DropdownMenuItem(
                                    text = { Text("新建规则") },
                                    enabled = editable,
                                    onClick = { showManagement = false; openEditor("new") },
                                )
                                if (profile != null && state.booksLoadError == null) {
                                    DropdownMenuItem(
                                        text = { Text("重命名规则") },
                                        enabled = editable,
                                        onClick = { showManagement = false; openEditor("rename", profile) },
                                    )
                                    if (!profile.isBuiltIn) {
                                        DropdownMenuItem(
                                            text = { Text("删除规则", color = MaterialTheme.colorScheme.error) },
                                            enabled = editable,
                                            onClick = { showManagement = false; pendingDeleteBook = profile },
                                        )
                                    }
                                    InsetDivider(startIndent = 0.dp)
                                }
                                DropdownMenuItem(
                                    text = { Text("高级识别规则（词表 / 性别）") },
                                    enabled = editable,
                                    onClick = { showManagement = false; viewModel.openAdvancedRecognition(tab = 0) },
                                )
                                InsetDivider(startIndent = 0.dp)
                                DropdownMenuItem(
                                    text = { Text("刷新配置") },
                                    onClick = { showManagement = false; viewModel.refreshAll() },
                                )
                                DropdownMenuItem(
                                    text = { Text("检查本机备份") },
                                    onClick = { showManagement = false; checkRecovery() },
                                )
                            }
                        }
                    }
                    if (profile != null && state.booksLoadError == null) {
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .clickable(role = Role.Button, onClickLabel = "跳到人物花名册") {
                                    showCandidates = false
                                    reviewOnly = false
                                    query = ""
                                    scope.launch {
                                        // 规则头和新人物设置后紧跟花名册。
                                        if (prefs.reducedMotion) listState.scrollToItem(2) else listState.animateScrollToItem(2)
                                    }
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            AppIconGlyph(AppIcon.PERSON, size = 20.dp, tint = MaterialTheme.colorScheme.primary)
                            Text("人物花名册 · ${profile.characters.size} 人", Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                            if (needsReview.isNotEmpty()) {
                                Text("${needsReview.size} 人待配音", style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.tertiary)
                            }
                            AppIconGlyph(AppIcon.CHEVRON_DOWN, size = 16.dp, tint = Muted)
                        }
                    }
                    if (state.bookBusy || recoveryChecking) LinearProgressIndicator(Modifier.fillMaxWidth())
                    state.booksLoadError?.let { error ->
                        InsetGroupedSection(contentPadding = PaddingValues(14.dp)) {
                            Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            TextButton({ checkRecovery() }, enabled = !state.bookBusy && !recoveryChecking) { Text("从本机备份恢复") }
                        }
                    }
                    (recoveryError ?: state.bookOperationError)?.takeIf { editorKind.isBlank() }?.let { error ->
                        Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            if (profile != null && state.booksLoadError == null) {
                val availableCount = profile.voicePool.count { it in usableVoiceIds }
                val hiddenIds = state.voices.filter { !it.userEnabled }.mapTo(HashSet()) { it.systemName }
                val hiddenInPool = profile.voicePool.count { it in hiddenIds }
                val poolSummary = buildString {
                    append("$availableCount 个可用")
                    if (hiddenInPool > 0) append(" · 含 $hiddenInPool 已隐藏")
                }

                // 单组「规则配置」面板：收敛原 5 张卡片，清晰紧凑。
                item(key = "rule-config") {
                    InsetGroupedSection(
                        title = "新人物与配音",
                    ) {
                        InsetListRow(
                            leadingIcon = AppIcon.VOICE,
                            title = "声音池",
                            subtitle = if (availableCount == 0) "暂无可用音色 · 新人物暂用默认对话" else "共 ${profile.voicePool.size} 个音色 · 新人物自动均衡分配",
                            trailingText = poolSummary,
                            enabled = editable,
                            onClick = { viewModel.openRoleDetail(RoleDetailPage.VOICE_POOL) },
                        )
                        InsetDivider(startIndent = 52.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .toggleable(
                                    value = profile.discoverCharacters,
                                    enabled = editable,
                                    role = Role.Switch,
                                    onValueChange = { viewModel.setBookDiscovery(profile, it) },
                                )
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                                AppIconGlyph(AppIcon.SEARCH, size = 20.dp, tint = Muted)
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("发现候选人物", style = MaterialTheme.typography.bodyLarge, color = Ink)
                                Text("新发现的名字列入待确认名单", style = MaterialTheme.typography.bodySmall, color = Muted)
                            }
                            Switch(checked = profile.discoverCharacters, onCheckedChange = null, enabled = editable)
                        }
                        AnimatedVisibility(
                            visible = profile.discoverCharacters,
                            enter = fadeIn(FluidMotion.standardSpring(prefs.reducedMotion)) +
                                expandVertically(FluidMotion.standardSpring(prefs.reducedMotion)),
                            exit = fadeOut(FluidMotion.standardSpring(prefs.reducedMotion)) +
                                shrinkVertically(FluidMotion.standardSpring(prefs.reducedMotion)),
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                InsetDivider(startIndent = 52.dp)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 56.dp)
                                        .toggleable(
                                            value = profile.autoAdoptCharacters,
                                            enabled = editable,
                                            role = Role.Switch,
                                            onValueChange = { viewModel.setBookAutoAdopt(profile, it) },
                                        )
                                        .padding(start = 52.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("自动加入人物并配音", style = MaterialTheme.typography.bodyLarge, color = Ink)
                                        Text("符合条件的人物直接加入花名册，优先从声音池配音", style = MaterialTheme.typography.bodySmall, color = Muted)
                                    }
                                    Switch(checked = profile.autoAdoptCharacters, onCheckedChange = null, enabled = editable)
                                }
                            }
                        }
                        InsetDivider(startIndent = 52.dp)
                        InsetListRow(
                            leadingIcon = AppIcon.FILTER,
                            title = "忽略池",
                            subtitle = "不再列入候选的称呼",
                            trailingText = "${profile.ignoredNames.size} 个称呼",
                            enabled = editable,
                            onClick = { viewModel.openRoleDetail(RoleDetailPage.IGNORED_NAMES) },
                        )
                    }
                }

                // 花名册始终排在可能很长的候选名单之前。
                item(key = "characters-header") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "人物花名册",
                                style = MaterialTheme.typography.titleLarge,
                                color = Ink,
                                modifier = Modifier.weight(1f).padding(start = 4.dp),
                            )
                            Button({ openEditor("character", profile) }, enabled = editable) {
                                AppIconGlyph(AppIcon.ADD, size = 16.dp)
                                Spacer(Modifier.width(4.dp))
                                Text("添加人物")
                            }
                        }
                        Text(
                            "「${profile.name}」共 ${profile.characters.size} 人 · 同名时优先于全局角色",
                            style = MaterialTheme.typography.bodySmall, color = Muted,
                        )
                        if (profile.candidates.isNotEmpty()) {
                            FilterChip(
                                selected = candidatesOpen,
                                onClick = { showCandidates = !candidatesOpen },
                                leadingIcon = { AppIconGlyph(if (candidatesOpen) AppIcon.CHECK else AppIcon.PERSON, size = 16.dp) },
                                label = { Text(if (candidatesOpen) "返回花名册" else "待确认 · ${profile.candidates.size} 人") },
                            )
                        }
                        if (!candidatesOpen && needsReview.isNotEmpty()) {
                            val pending = needsReview.count { it.voiceId.isBlank() }
                            FilterChip(
                                selected = reviewing,
                                onClick = { reviewOnly = !reviewing },
                                leadingIcon = { AppIconGlyph(if (reviewing) AppIcon.CHECK else AppIcon.WARNING, size = 16.dp) },
                                label = { Text(listOfNotNull(
                                    if (pending > 0) "待分配 $pending 人" else null,
                                    if (needsReview.size > pending) "音色失效 ${needsReview.size - pending} 人" else null,
                                ).joinToString(" · ")) },
                            )
                        }
                        if (!candidatesOpen && profile.characters.isNotEmpty()) {
                            SearchField(query, { query = it }, "搜索人物姓名或别名")
                        }
                    }
                }

                if (candidatesOpen) {
                    item(key = "candidates-section") {
                        InsetGroupedSection(title = "候选人物 · 待确认（${profile.candidates.size}）") {
                            profile.candidates.forEachIndexed { index, candidate ->
                                if (index > 0) InsetDivider(startIndent = 16.dp)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 56.dp)
                                        .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(candidate.name, style = MaterialTheme.typography.titleMedium, color = Ink)
                                        Text("${candidate.evidence.size} 条引语线索", style = MaterialTheme.typography.bodySmall, color = Muted)
                                    }
                                    TextButton({ viewModel.ignoreBookCandidate(profile, candidate.name) }, enabled = editable) { Text("忽略") }
                                    OutlinedButton({ openEditor("character", profile, initialCandidateName = candidate.name) }, enabled = editable) {
                                        Text("加入")
                                    }
                                }
                            }
                        }
                    }
                } else if (profile.characters.isEmpty()) {
                    item(key = "empty") {
                        EmptyState(if (profile.candidates.isEmpty()) "还没有专属配音的人物" else "待确认的候选人物尚未加入花名册")
                    }
                } else if (characters.isEmpty()) {
                    item(key = "no-match") {
                        EmptyState("没有匹配的人物或别名", actionLabel = "清空搜索", onAction = { query = "" })
                    }
                } else {
                    item(key = "characters-list") {
                        InsetGroupedSection {
                            characters.forEachIndexed { index, character ->
                                if (index > 0) InsetDivider(startIndent = 16.dp)
                                CharacterListRow(
                                    profile = profile,
                                    character = character,
                                    state = state,
                                    editable = editable,
                                    onEdit = { openEditor("character", profile, character) },
                                    onShareGlobal = { viewModel.prepareGlobalRole(profile, character) },
                                    onMerge = { openEditor("merge", profile, character) },
                                    onDelete = { pendingDeleteCharacter = profile to character },
                                )
                            }
                        }
                    }
                }
            } else if (state.booksLoadError == null) {
                item(key = "global-only-help") {
                    EmptyState(
                        message = "当前为「仅使用全局角色」模式。可继续听书，或点击顶部切换回「默认规则」以启用局部人物与声音池。",
                        actionLabel = "选择配音规则",
                        onAction = { showRulePicker = true },
                    )
                }
            }
        }
    }

    pendingDeleteBook?.let { targetRule ->
        ConfirmDialog(
            title = "删除配音规则",
            message = "确定删除「${targetRule.name}」及其 ${targetRule.characters.size} 个人物配音？删除后将自动切回内置「默认规则」；已加入全局角色的人物不受影响。",
            confirmLabel = "删除",
            dangerous = true,
            onConfirm = {
                pendingDeleteBook = null
                scope.launch { viewModel.deleteBook(targetRule) }
            },
            onDismiss = { pendingDeleteBook = null },
        )
    }

    pendingDeleteCharacter?.let { (targetRule, character) ->
        ConfirmDialog(
            title = "删除人物",
            message = "确定从「${targetRule.name}」删除人物「${character.name}」？后续自动发现将自动忽略该姓名。",
            confirmLabel = "删除",
            dangerous = true,
            onConfirm = {
                pendingDeleteCharacter = null
                scope.launch { viewModel.deleteBookCharacter(targetRule, character.id) }
            },
            onDismiss = { pendingDeleteCharacter = null },
        )
    }

    recoveryPreview?.let { (fingerprint, count) ->
        ConfirmDialog(
            title = "恢复本机规则备份",
            message = "确定恢复上次备份的 $count 套配音规则配置？当前配置将被替换。",
            confirmLabel = "确认恢复",
            dangerous = true,
            onConfirm = {
                recoveryPreview = null
                scope.launch { viewModel.recoverBooks(fingerprint) }
            },
            onDismiss = { recoveryPreview = null },
        )
    }

    if (showRulePicker) {
        BookPickerDialog(
            library = state.bookLibrary,
            enabled = editable,
            onSelect = { id ->
                showRulePicker = false
                if (id != state.bookLibrary.activeBookId) viewModel.selectBook(id, state.bookLibrary.revision)
            },
            onCreateNew = {
                showRulePicker = false
                openEditor("new")
            },
            onDismiss = { showRulePicker = false },
        )
    }

    if (editorKind.isNotBlank()) key(editorKind, editorBookId, editorCharacterId, candidateName) {
        val targetRule = if (editorKind == "new") BookRoleProfile(name = "")
        else state.bookLibrary.books.firstOrNull { it.id == editorBookId }
        if (targetRule == null) {
            LaunchedEffect(editorKind, editorBookId) { editorKind = "" }
        } else {
            val originalCharacter = targetRule.characters.firstOrNull { it.id == editorCharacterId }
                ?: candidateName.takeIf { it.isNotBlank() }?.let { BookCharacter(name = it) }
            val capturedRule = remember { targetRule }
            val capturedCharacter = remember { originalCharacter }
            val isExistingCharacter = remember { targetRule.characters.any { it.id == editorCharacterId } }
            BookEditorSheet(
                kind = editorKind,
                expected = capturedRule,
                original = capturedCharacter,
                isExistingCharacter = isExistingCharacter,
                state = state,
                viewModel = viewModel,
                onDismiss = { editorKind = "" },
            )
        }
    }
}

@Composable
private fun CharacterListRow(
    profile: BookRoleProfile,
    character: BookCharacter,
    state: MainUiState,
    editable: Boolean,
    onEdit: () -> Unit,
    onShareGlobal: () -> Unit,
    onMerge: () -> Unit,
    onDelete: () -> Unit,
) {
    var showActions by remember(character.id) { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = editable, role = Role.Button, onClickLabel = "编辑${character.name}", onClick = onEdit)
            .padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(character.name, style = MaterialTheme.typography.titleMedium, color = Ink)
                if (character.aliases.isNotEmpty()) {
                    Text(
                        text = character.aliases.joinToString("、"),
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            val bound = state.voices.firstOrNull { it.systemName == character.voiceId }
            val warning = when {
                character.voiceMode == BookVoiceMode.DEFAULT -> null
                character.voiceId.isBlank() -> "待分配音色"
                bound == null -> "原音色缺失 · 已保留绑定"
                !bound.userEnabled -> "${bound.displayName}已隐藏"
                !bound.usable -> "${bound.displayName}暂不可用"
                else -> null
            }
            Text(
                warning ?: bindingLabel(character, state),
                style = MaterialTheme.typography.bodySmall,
                color = if (warning == null) Ink else MaterialTheme.colorScheme.tertiary,
            )
            val hint = state.bookCharacterHints[character.id]
            val effectivePreference = effectiveVoicePreference(character.voicePreference, hint)
            Text(voicePreferenceLabel(character.voicePreference, hint), style = MaterialTheme.typography.labelSmall, color = Muted)
            val comparedId = if (character.voiceMode == BookVoiceMode.DEFAULT) state.dialogueVoiceId else character.voiceId
            voicePreferenceStatus(effectivePreference, listOf(comparedId), state.voices, includeNormal = false)?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = Muted)
            }
        }
        Box {
            IconButton({ showActions = true }, enabled = editable) {
                AppIconGlyph(AppIcon.MORE, size = 20.dp, contentDescription = "${character.name}的更多操作")
            }
            DropdownMenu(showActions, { showActions = false }) {
                DropdownMenuItem(text = { Text("编辑姓名与音色") }, onClick = { showActions = false; onEdit() })
                val shared = state.roles.any { it.id == profile.globalRoleId(character.id) }
                DropdownMenuItem(
                    text = { Text(if (shared) "已加入全局角色" else "加入全局角色…") },
                    enabled = !shared && state.rolesLoadError == null,
                    onClick = { showActions = false; onShareGlobal() },
                )
                DropdownMenuItem(
                    text = { Text("合并到其他人物") },
                    enabled = profile.characters.size > 1,
                    onClick = { showActions = false; onMerge() },
                )
                DropdownMenuItem(
                    text = { Text("删除人物", color = MaterialTheme.colorScheme.error) },
                    onClick = { showActions = false; onDelete() },
                )
            }
        }
    }
}

internal fun BookCharacter.needsVoiceReview(usableVoiceIds: Set<String>): Boolean =
    voiceMode != BookVoiceMode.DEFAULT && (voiceId.isBlank() || voiceId !in usableVoiceIds)

internal fun bindingLabel(character: BookCharacter, state: MainUiState): String {
    if (character.voiceMode == BookVoiceMode.DEFAULT) return "跟随默认对话：" +
        if (state.dialogueVoiceId.isBlank()) "使用默认声音" else voiceBindingText(state.dialogueVoiceId, state.voices)
    return "当前声音：" + voiceBindingText(character.voiceId, state.voices)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookPickerDialog(
    library: BookLibrary,
    enabled: Boolean,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    onCreateNew: (() -> Unit)? = null,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val rules = remember(library.books, query) {
        library.books.filter { it.name.contains(query.trim(), ignoreCase = true) }
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    AppModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("选择配音规则", style = MaterialTheme.typography.titleLarge, color = Ink, modifier = Modifier.weight(1f))
                if (onCreateNew != null) {
                    TextButton(onClick = onCreateNew, enabled = enabled) {
                        AppIconGlyph(AppIcon.ADD, size = 16.dp)
                        Spacer(Modifier.width(4.dp))
                        Text("新建规则")
                    }
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
            if (library.books.size > 4) {
                SearchField(query, { query = it }, "搜索规则名称")
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp).selectableGroup()) {
                items(rules, key = { it.id }) { rule ->
                    BookChoiceRow(
                        title = if (rule.isBuiltIn) "${rule.name}（内置）" else rule.name,
                        subtitle = "${rule.characters.size} 个人物 · ${rule.voicePool.size} 个池音色",
                        selected = library.activeBookId == rule.id,
                        enabled = enabled,
                    ) { onSelect(rule.id) }
                    InsetDivider(startIndent = 52.dp)
                }
                item(key = "global-only") {
                    BookChoiceRow(
                        title = "仅使用全局角色",
                        subtitle = "暂停局部人物匹配与发现",
                        selected = library.activeBookId.isEmpty(),
                        enabled = enabled,
                    ) { onSelect("") }
                }
                if (rules.isEmpty() && query.isNotBlank()) {
                    item { Text("没有匹配的配音规则", Modifier.padding(12.dp), color = Muted) }
                }
            }
        }
    }
}

@Composable
internal fun BookChoiceRow(title: String, subtitle: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected, onClick = null, enabled = enabled)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = Ink)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}
