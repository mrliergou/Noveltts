package app.noveltts.ui.books

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.noveltts.data.config.BookLibraryJson
import app.noveltts.domain.BuiltInRoleSettings
import app.noveltts.domain.CharacterDiscovery
import app.noveltts.domain.CueGroup
import app.noveltts.domain.CueGroupPatch
import app.noveltts.domain.CueProfile
import app.noveltts.domain.CueProfiles
import app.noveltts.domain.CueWords
import app.noveltts.domain.RoleAliases
import app.noveltts.domain.RoleMatchMode
import app.noveltts.domain.RoleMatchScope
import app.noveltts.domain.RoleRule
import app.noveltts.domain.RuleGroup
import app.noveltts.domain.TextPipeline
import app.noveltts.domain.UnattributedPolicy
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.Badge
import app.noveltts.ui.common.ConfirmDialog
import app.noveltts.ui.common.EmptyState
import app.noveltts.ui.common.FluidMotion
import app.noveltts.ui.common.InsetDivider
import app.noveltts.ui.common.InsetGroupedSection
import app.noveltts.ui.common.InsetListRow
import app.noveltts.ui.common.SearchField
import app.noveltts.ui.common.WideContentContainer
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.LocalVisualPreferences
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.launch

/**
 * 统一 L2「高级识别规则」推送页：
 * 将全局低频的「说话人词表」与「性别提示」收拢在同一双分段页内，取代原 92% 性别规则大抽屉，
 * 释放配音规则首页空间给高频的「声音池 / 忽略池 / 人物花名册」。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AdvancedRecognitionPage(state: MainUiState, viewModel: MainViewModel) {
    val tabs = listOf("说话人词表", "性别提示")
    Column(Modifier.fillMaxSize()) {
        WideContentContainer {
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                tabs.forEachIndexed { index, label ->
                    val selected = state.advancedRecognitionTab == index
                    SegmentedButton(
                        selected = selected,
                        onClick = { viewModel.selectAdvancedRecognitionTab(index) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = tabs.size),
                        colors = SegmentedButtonDefaults.colors(
                            activeContainerColor = MaterialTheme.colorScheme.primary,
                            activeContentColor = MaterialTheme.colorScheme.onPrimary,
                            inactiveContainerColor = MaterialTheme.colorScheme.surface,
                            inactiveContentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                        label = {
                            Text(
                                text = label,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }
        }
        InsetDivider(startIndent = 0.dp)
        if (state.advancedRecognitionTab == 1) {
            app.noveltts.ui.rules.GenderHintRulesPageContent(state, viewModel)
        } else {
            SpeakerCuesPage(state, viewModel)
        }
    }
}

/**
 * 说话人识别词表方案列表页（L2 推送页 / 高级识别规则「说话人词表」分段）。
 * 内置默认词表常驻代码并随版本自动升级，自定义方案以轻量增量叠层保存、切换、备份与一键还原。
 */
@Composable
internal fun SpeakerCuesPage(state: MainUiState, viewModel: MainViewModel) {
    val scope = rememberCoroutineScope()
    val profiles = state.bookLibrary.cues ?: CueProfiles()
    val active = profiles.active
    var pendingDelete by remember { mutableStateOf<CueProfile?>(null) }
    var fileBusy by remember { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var exportTargetId by rememberSaveable { mutableStateOf("") }
    val ready = state.booksLoadError == null && !state.bookBusy && !fileBusy
    val canAdd = profiles.items.size < BookLibraryJson.MAX_CUE_PROFILES

    fun persist(next: CueProfiles, successMessage: String) {
        message = null
        scope.launch {
            viewModel.saveCues(profiles, next).fold(
                onSuccess = { message = successMessage },
                onFailure = { message = it.message ?: "保存失败" },
            )
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val profile = profiles.items.firstOrNull { it.id == exportTargetId }
        if (uri != null && profile != null) {
            scope.launch {
                fileBusy = true
                message = viewModel.exportCues(uri, profile).fold(
                    onSuccess = { "已导出「${profile.name}」" },
                    onFailure = { "导出失败：${it.message}" },
                )
                fileBusy = false
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                fileBusy = true
                viewModel.importCues(uri).fold(
                    onSuccess = { imported ->
                        message = null
                        viewModel.openSpeakerCueEditor(imported, existing = false, label = imported.name)
                    },
                    onFailure = { message = "导入失败：${it.message}" },
                )
                fileBusy = false
            }
        }
    }

    WideContentContainer(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            (state.booksLoadError ?: message)?.let { notice ->
                item(key = "notice") {
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.booksLoadError != null || notice.startsWith("导入失败") || notice.startsWith("导出失败")) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                }
            }

            item(key = "current") {
                InsetGroupedSection(
                    title = "当前生效方案",
                    footnote = "自定义方案默认叠加在仓库内置识别词库之上，随版本升级自动继承新内置规则；句法守卫由引擎固定保护。",
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 60.dp)
                            .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = active?.name ?: "内置默认",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = Ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Badge(text = "使用中", highlight = true)
                            }
                            Text(
                                text = active?.words?.summary() ?: "仓库内置五类中文识别词库（说话动词 / 修饰 / 身心声音 / 称谓 / 群像）",
                                style = MaterialTheme.typography.bodySmall,
                                color = Muted,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (active != null) {
                            TextButton(
                                enabled = ready,
                                onClick = { viewModel.openSpeakerCueEditor(active, existing = true) },
                            ) { Text("编辑") }
                        }
                    }
                    if (active != null) {
                        InsetDivider(startIndent = 16.dp)
                        InsetListRow(
                            title = "一键恢复内置默认",
                            subtitle = "立即切回仓库内置词表，保留全部自定义方案不删除",
                            enabled = ready,
                            showChevron = false,
                            onClick = { persist(profiles.copy(activeId = ""), "已切回内置默认词表") },
                        )
                    }
                }
            }

            item(key = "actions") {
                InsetGroupedSection {
                    InsetListRow(
                        leadingIcon = AppIcon.ADD,
                        title = "新建识别方案",
                        subtitle = if (canAdd) "在仓库内置默认上补充新词（如打字道、传音道、识海）" else "已达 ${BookLibraryJson.MAX_CUE_PROFILES} 套上限",
                        enabled = ready && canAdd,
                        onClick = { viewModel.openSpeakerCueEditor(profile = null, existing = false, label = "") },
                    )
                    InsetDivider(startIndent = 52.dp)
                    InsetListRow(
                        leadingIcon = AppIcon.DOWNLOAD,
                        title = "导入单套方案",
                        subtitle = "从 JSON 文件导入词表方案并在保存前核对",
                        enabled = ready && canAdd,
                        showChevron = false,
                        onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                    )
                }
            }

            if (profiles.items.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        message = "当前使用仓库内置默认识别词表。遇到特殊题材表达时，点「新建识别方案」按需补充即可。",
                        icon = AppIcon.TEXT,
                    )
                }
            } else {
                item(key = "profiles") {
                    InsetGroupedSection(title = "自定义方案（${profiles.items.size}/${BookLibraryJson.MAX_CUE_PROFILES}）") {
                        profiles.items.forEachIndexed { index, profile ->
                            if (index > 0) InsetDivider(startIndent = 16.dp)
                            val isActive = profile.id == profiles.activeId
                            var rowMenu by remember(profile.id) { mutableStateOf(false) }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = ready && !isActive) {
                                        persist(profiles.copy(activeId = profile.id), "已切换至「${profile.name}」")
                                    }
                                    .heightIn(min = 60.dp)
                                    .padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = profile.name,
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                            color = Ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (isActive) Badge(text = "当前", highlight = true)
                                    }
                                    Text(
                                        text = profile.words.summary(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Muted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Box {
                                    IconButton(
                                        enabled = ready,
                                        onClick = { rowMenu = true },
                                        modifier = Modifier.semantics { contentDescription = "「${profile.name}」更多操作" },
                                    ) {
                                        AppIconGlyph(AppIcon.MORE, size = 19.dp, tint = Muted)
                                    }
                                    DropdownMenu(expanded = rowMenu, onDismissRequest = { rowMenu = false }) {
                                        if (!isActive) {
                                            DropdownMenuItem(
                                                text = { Text("启用此方案") },
                                                onClick = {
                                                    rowMenu = false
                                                    persist(profiles.copy(activeId = profile.id), "已切换至「${profile.name}」")
                                                },
                                            )
                                        }
                                        DropdownMenuItem(
                                            text = { Text("编辑词表") },
                                            onClick = {
                                                rowMenu = false
                                                viewModel.openSpeakerCueEditor(profile, existing = true)
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("复制方案") },
                                            enabled = canAdd,
                                            onClick = {
                                                rowMenu = false
                                                viewModel.openSpeakerCueEditor(
                                                    profile,
                                                    existing = false,
                                                    label = "${profile.name.take(28)} 副本",
                                                )
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("导出 JSON") },
                                            onClick = {
                                                rowMenu = false
                                                exportTargetId = profile.id
                                                exportLauncher.launch("NovelTTS-识别词表-${profile.name}.json")
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("删除方案", color = MaterialTheme.colorScheme.error) },
                                            onClick = { rowMenu = false; pendingDelete = profile },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { target ->
        ConfirmDialog(
            title = "删除识别方案？",
            message = if (target.id == profiles.activeId) {
                "将删除「${target.name}」并自动切回仓库内置默认词表。"
            } else {
                "将删除未启用的识别方案「${target.name}」，不影响当前正在使用的方案。"
            },
            confirmLabel = "删除",
            dangerous = true,
            onConfirm = {
                pendingDelete = null
                persist(profiles.remove(target.id), "已删除「${target.name}」")
            },
            onDismiss = { pendingDelete = null },
        )
    }
}

/**
 * 说话人识别词表 L2 编辑推送页：单顶栏返回/保存、五组增量补充、可搜索内置词参考与实时试测沙盒。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SpeakerCueEditorPage(state: MainUiState, viewModel: MainViewModel) {
    val draft = state.cueEditorDraft
    if (draft == null) {
        LaunchedEffect(Unit) { viewModel.navigateBack() }
        return
    }
    val prefs = LocalVisualPreferences.current
    val ready = !state.bookBusy
    var groupIndex by rememberSaveable { mutableIntStateOf(0) }
    var batchInput by rememberSaveable(groupIndex) { mutableStateOf("") }
    var batchError by remember(groupIndex) { mutableStateOf<String?>(null) }
    var showBuiltInPanel by rememberSaveable(groupIndex) { mutableStateOf(false) }
    var builtInQuery by rememberSaveable(groupIndex) { mutableStateOf("") }
    var testNames by rememberSaveable { mutableStateOf("陆野, 许山") }
    var testSample by rememberSaveable { mutableStateOf("陆野打字道：“收到，马上到。”") }

    val group = CueGroup.entries[groupIndex]
    val patch = draft.words[group]
    val builtInWords = remember(group) { group.builtInWords() }

    fun updatePatch(next: CueGroupPatch) {
        batchError = null
        viewModel.updateSpeakerCueDraft { it.copy(words = it.words.withPatch(group, next)) }
    }

    val livePreview = remember(draft.words, testNames, testSample) {
        evaluateCueSample(testNames, testSample, draft.words)
    }

    WideContentContainer(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            draft.error?.let { err ->
                item(key = "draft-error") {
                    Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }

            item(key = "name") {
                InsetGroupedSection(title = "方案名称", contentPadding = PaddingValues(16.dp)) {
                    OutlinedTextField(
                        value = draft.name,
                        onValueChange = { input ->
                            if (input.length <= 32) viewModel.updateSpeakerCueDraft { it.copy(name = input) }
                        },
                        label = { Text("名称（如：仙侠玄幻补词 / 现代网聊）") },
                        singleLine = true,
                        enabled = ready,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            item(key = "groups") {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CueGroup.entries.forEachIndexed { index, entry ->
                        val p = draft.words[entry]
                        val deltaCount = p.added.size + p.removed.size + (if (p.includeBuiltin) 0 else 1)
                        val label = if (deltaCount > 0) "${entry.shortTitle} ($deltaCount)" else entry.shortTitle
                        FilterChip(
                            selected = index == groupIndex,
                            enabled = ready,
                            onClick = { groupIndex = index },
                            label = { Text(label) },
                        )
                    }
                }
            }

            item(key = "added") {
                InsetGroupedSection(
                    title = "${group.title} · 补充词（${patch.added.size}）",
                    footnote = "${group.hint} 常见示例：${group.example}。",
                    contentPadding = PaddingValues(16.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = batchInput,
                                onValueChange = { if (it.length <= CueGroup.MAX_BATCH_INPUT) { batchInput = it; batchError = null } },
                                label = { Text("添加词条（用 |、顿号或换行批量分隔）") },
                                singleLine = false,
                                maxLines = 3,
                                enabled = ready,
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                enabled = ready && batchInput.isNotBlank(),
                                onClick = {
                                    runCatching {
                                        val parsed = group.parseBatch(batchInput)
                                        val merged = (patch.added + parsed).distinct()
                                        require(merged.size <= CueGroup.MAX_WORDS_PER_GROUP) {
                                            "${group.title}补充词最多 ${CueGroup.MAX_WORDS_PER_GROUP} 个"
                                        }
                                        updatePatch(patch.copy(added = merged, removed = patch.removed - parsed.toSet()))
                                        batchInput = ""
                                    }.onFailure { err ->
                                        batchError = err.message ?: "输入包含无效词条"
                                    }
                                },
                            ) { Text("添加") }
                        }
                        batchError?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                        if (patch.added.isEmpty()) {
                            Text(
                                text = "尚未添加补充词；当前直接使用仓库内置词表。",
                                style = MaterialTheme.typography.bodySmall,
                                color = Muted,
                            )
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                patch.added.forEach { word ->
                                    InputChip(
                                        selected = true,
                                        enabled = ready,
                                        onClick = { updatePatch(patch.copy(added = patch.added - word)) },
                                        label = { Text(word) },
                                        trailingIcon = {
                                            AppIconGlyph(AppIcon.CLOSE, size = 14.dp, contentDescription = "移除 $word")
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item(key = "builtin") {
                InsetGroupedSection(
                    title = "仓库内置默认词（共 ${builtInWords.size} 词）",
                    contentPadding = PaddingValues(16.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("沿用仓库内置默认词", style = MaterialTheme.typography.bodyLarge, color = Ink)
                                Text(
                                    text = "推荐保持开启，后续版本更新内置词库时自动继承",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Muted,
                                )
                            }
                            Switch(
                                checked = patch.includeBuiltin,
                                onCheckedChange = { enabled ->
                                    updatePatch(patch.copy(includeBuiltin = enabled, removed = if (enabled) patch.removed else emptyList()))
                                },
                                enabled = ready,
                            )
                        }

                        if (patch.removed.isNotEmpty() && patch.includeBuiltin) {
                            Text("已屏蔽的内置词（点按恢复）", style = MaterialTheme.typography.labelMedium, color = Muted)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                patch.removed.forEach { word ->
                                    InputChip(
                                        selected = false,
                                        enabled = ready,
                                        onClick = { updatePatch(patch.copy(removed = patch.removed - word)) },
                                        label = { Text("已屏蔽：$word") },
                                        trailingIcon = { AppIconGlyph(AppIcon.CLOSE, size = 14.dp) },
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(onClick = { showBuiltInPanel = !showBuiltInPanel }) {
                                Text(if (showBuiltInPanel) "收起内置词参考" else "浏览或屏蔽内置词")
                            }
                            if (!patch.isDefault) {
                                TextButton(
                                    enabled = ready,
                                    onClick = { updatePatch(CueGroupPatch()) },
                                ) { Text("恢复本组默认") }
                            }
                        }

                        AnimatedVisibility(
                            visible = showBuiltInPanel,
                            enter = fadeIn(FluidMotion.standardSpring(prefs.reducedMotion)) +
                                expandVertically(FluidMotion.standardSpring(prefs.reducedMotion)),
                            exit = fadeOut(FluidMotion.standardSpring(prefs.reducedMotion)) +
                                shrinkVertically(FluidMotion.standardSpring(prefs.reducedMotion)),
                        ) {
                            val filtered = remember(builtInWords, builtInQuery) {
                                val q = builtInQuery.trim()
                                val matches = if (q.isEmpty()) builtInWords else builtInWords.filter { it.contains(q) }
                                matches.take(80)
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SearchField(
                                    value = builtInQuery,
                                    onValueChange = { builtInQuery = it },
                                    placeholder = "搜索内置${group.shortTitle}（点按词条可屏蔽/恢复）",
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    filtered.forEach { word ->
                                        val isMuted = word in patch.removed
                                        FilterChip(
                                            selected = isMuted,
                                            enabled = ready && patch.includeBuiltin,
                                            onClick = {
                                                val nextRemoved = if (isMuted) patch.removed - word else (patch.removed + word).distinct()
                                                updatePatch(patch.copy(removed = nextRemoved))
                                            },
                                            label = { Text(if (isMuted) "× $word" else word) },
                                        )
                                    }
                                }
                                if (builtInQuery.isBlank() && builtInWords.size > 80) {
                                    Text(
                                        text = "仅展示前 80 词；输入关键词可检索全部 ${builtInWords.size} 个内置词。",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Muted,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item(key = "sandbox") {
                InsetGroupedSection(
                    title = "实时试测（使用当前未保存草稿）",
                    footnote = "纯本地演练，不会保存配置或影响当前朗读会话。",
                    contentPadding = PaddingValues(16.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = testNames,
                            onValueChange = { if (it.length <= 120) testNames = it },
                            label = { Text("假设已知角色名（逗号或空格分隔，可留空测候选发现）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = testSample,
                            onValueChange = { if (it.length <= 300) testSample = it },
                            label = { Text("测试例句") },
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        InsetDivider(startIndent = 0.dp)
                        Text(
                            text = livePreview,
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink,
                        )
                    }
                }
            }
        }
    }
}

private fun evaluateCueSample(namesRaw: String, sample: String, words: CueWords): String {
    val text = sample.trim()
    if (text.isEmpty()) return "请输入一段带对白引号的例句查看识别结果。"
    val names = namesRaw.split(',', '，', '、', ' ', '\n').map(String::trim).filter(String::isNotEmpty).distinct().take(8)
    val roles = names.mapIndexed { idx, name ->
        RoleRule(
            id = "test-$idx",
            name = name,
            pattern = RoleAliases.encode(listOf(name)),
            voiceIds = listOf("test-voice-$idx"),
            matchScope = RoleMatchScope.AUTO,
            matchMode = RoleMatchMode.REGEX_CONTAINS,
        )
    }
    val pipeline = TextPipeline.buildLocal(
        text = text,
        builtInRoles = BuiltInRoleSettings(),
        roles = roles,
        replacements = emptyList(),
        filterPurePunctuation = false,
        roleGroups = listOf(RuleGroup.DEFAULT),
        replacementGroups = listOf(RuleGroup.DEFAULT),
        maxSegmentChars = TextPipeline.DEFAULT_MAX_SEGMENT_CHARS,
        unattributedPolicy = UnattributedPolicy.INHERIT,
        cueWords = words,
    )
    val dialogues = pipeline.segments.filter { it.isDialogue }
    val candidates = CharacterDiscovery.find(text, names.toSet(), words)
    return buildString {
        if (dialogues.isEmpty()) {
            append("未检测到对白片段（可能整句按旁白/句内短引用处理）。")
        } else {
            dialogues.forEachIndexed { idx, seg ->
                if (idx > 0) append('\n')
                val who = seg.roleName ?: "默认对话（未归属）"
                val conf = seg.attribution?.confidence?.name ?: "-"
                val ev = seg.attribution?.evidence?.takeIf { it.isNotBlank() }?.let { " · 依据「$it」" }.orEmpty()
                append("对白 ${idx + 1}：$who（$conf$ev）")
            }
        }
        if (candidates.isNotEmpty()) {
            append("\n候选人物发现：")
            append(candidates.joinToString("、") { it.name })
        }
    }
}
