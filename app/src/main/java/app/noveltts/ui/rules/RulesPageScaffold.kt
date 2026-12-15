package app.noveltts.ui.rules

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import android.net.Uri
import app.noveltts.data.config.RuleImportStrategy
import app.noveltts.data.config.RulesImportApplyResult
import app.noveltts.data.config.RulesImportPreview
import app.noveltts.data.config.RulesImportReport
import app.noveltts.data.config.RulesKind
import app.noveltts.data.config.normalizeRuleGroups
import app.noveltts.domain.RuleGroup
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.ConfirmDialog
import app.noveltts.ui.common.EmptyState
import app.noveltts.ui.common.FilterChipRow
import app.noveltts.ui.common.SearchField
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.launch

/** 列表的启用状态筛选。 */
internal enum class RulesFilter(val label: String) {
    ALL("全部"),
    ENABLED("已启用"),
    DISABLED("已停用"),
}

/** 分组按 order、名称排序，并保证「默认」分组存在。 */
internal fun sortedRuleGroups(groups: List<RuleGroup>): List<RuleGroup> =
    normalizeRuleGroups(groups).sortedWith(compareBy<RuleGroup> { it.order }.thenBy { it.name })

/**
 * 角色页保留滚动页头，替换页固定常用工具；分组与规则始终使用单一惰性列表。
 */
@Composable
internal fun RulesPageScaffold(
    title: String,
    description: String,
    loadError: String?,
    query: String,
    onQueryChange: (String) -> Unit,
    filter: RulesFilter,
    onFilterChange: (RulesFilter) -> Unit,
    onCreate: () -> Unit,
    onCreateGroup: () -> Unit,
    onImport: () -> Unit,
    onExport: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
    dragController: RuleDragController? = null,
    showTitle: Boolean = true,
    replacementMode: Boolean = false,
    importing: Boolean = false,
    onShowImportReport: (() -> Unit)? = null,
    controls: @Composable () -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    val editable = loadError == null
    val dragEnabled = editable && query.isBlank() && filter == RulesFilter.ALL
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val focus = LocalFocusManager.current
    var listBounds by remember { mutableStateOf(Rect.Zero) }
    DisposableEffect(dragController) { onDispose { dragController?.cancel() } }
    LaunchedEffect(dragController?.draggingKey) {
        var previousFrame = 0L
        while (dragController?.draggingKey != null) {
            val frame = withFrameNanos { it }
            val frameScale = if (previousFrame == 0L) 1f else ((frame - previousFrame) / 16_666_667f).coerceIn(0f, 3f)
            previousFrame = frame
            val delta = dragController.scrollDelta(listBounds.top, listBounds.bottom,
                with(density) { 56.dp.toPx() }, with(density) { 6.dp.toPx() } * frameScale)
            if (delta != 0f) dragController.didScroll(listState.scrollBy(delta))
        }
    }
    Column(Modifier.fillMaxSize()) {
    if (replacementMode) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val separateTitle = density.fontScale > 1.2f ||
                androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 360
            if (separateTitle) Text(description, style = MaterialTheme.typography.titleMedium, color = Ink)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!separateTitle) {
                    Text(description, style = MaterialTheme.typography.titleMedium, color = Ink, modifier = Modifier.weight(1f))
                } else {
                    Spacer(Modifier.weight(1f))
                }
                TextButton(onClick = onCreate, enabled = editable, modifier = Modifier.heightIn(min = 48.dp)) { Text("新增") }
                Button(onClick = onImport, enabled = editable && !importing, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(if (importing) "检测中…" else "导入")
                }
                RulesOverflowMenu(editable && !importing, onCreateGroup, onImport, onExport,
                    replacementMode = true, onShowImportReport = onShowImportReport)
            }
            SearchField(query, onQueryChange, "搜索规则、角色、内容或来源", onSearch = { focus.clearFocus() })
            controls()
            if (importing) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("正在读取并校验规则…", style = MaterialTheme.typography.labelSmall, color = Muted)
            }
        }
    }
    Box(Modifier.weight(1f)) {
    LazyColumn(
        state = listState,
        // 拖拽接管手势，避免列表先消费移动事件；边缘自动滚动仍可用。
        userScrollEnabled = dragController?.draggingKey == null,
        modifier = Modifier.fillMaxSize().onGloballyPositioned { listBounds = it.boundsInWindow() }
            .pointerInput(dragController, dragEnabled) {
                val controller = dragController ?: return@pointerInput
                if (!dragEnabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val origin = Offset(listBounds.left, listBounds.top)
                    if (!controller.canDragAt(origin + down.position)) return@awaitEachGesture
                    val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                    if (!controller.startAt(origin + held.position)) return@awaitEachGesture
                    held.consume()
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    try {
                        val completed = drag(held.id) { change -> controller.drag(change.positionChange()); change.consume() }
                        if (completed) { currentEvent.changes.forEach { if (!it.pressed) it.consume() }; controller.end() }
                        else controller.cancel()
                    } finally { if (controller.draggingKey != null) controller.cancel() }
                }
            },
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!replacementMode) item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        if (showTitle) Text(
                            text = title,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = Ink,
                        )
                        Text(text = description, style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    Button(onClick = onCreate, enabled = editable) { Text("新增") }
                }
                RulesToolbar(
                    query = query,
                    onQueryChange = onQueryChange,
                    filter = filter,
                    onFilterChange = onFilterChange,
                    editable = editable,
                    onCreateGroup = onCreateGroup,
                    onImport = onImport,
                    onExport = onExport,
                )
                if (editable && !dragEnabled) Text("筛选时可用每条规则的「排序」菜单调整位置。",
                    style = MaterialTheme.typography.labelSmall, color = Muted)
            }
        }
        if (loadError != null) {
            item(key = "load-error") { LoadErrorBanner(loadError) }
        }
        content()
    }
    if (dragController?.draggingKey != null) Surface(
        modifier = Modifier.align(Alignment.TopCenter).padding(12.dp),
        shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.primaryContainer,
    ) { Text("正在移动规则，滚动到目标后松手", modifier = Modifier.padding(12.dp),
        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer) }
    }
    }
}

/** 搜索框 + 启用筛选 chips + 溢出菜单（新建分组 / 导入 / 导出）。 */
@Composable
private fun RulesToolbar(
    query: String,
    onQueryChange: (String) -> Unit,
    filter: RulesFilter,
    onFilterChange: (RulesFilter) -> Unit,
    editable: Boolean,
    onCreateGroup: () -> Unit,
    onImport: () -> Unit,
    onExport: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SearchField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = "搜索名称、表达式或音色",
                modifier = Modifier.weight(1f),
            )
            RulesOverflowMenu(
                editable = editable,
                onCreateGroup = onCreateGroup,
                onImport = onImport,
                onExport = onExport,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppIconGlyph(AppIcon.FILTER, size = 18.dp, tint = Muted)
            Spacer(Modifier.width(8.dp))
            FilterChipRow(
                options = RulesFilter.entries.map { it to it.label },
                selected = filter,
                onSelect = onFilterChange,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun RulesOverflowMenu(
    editable: Boolean,
    onCreateGroup: () -> Unit,
    onImport: () -> Unit,
    onExport: () -> Unit,
    replacementMode: Boolean = false,
    onShowImportReport: (() -> Unit)? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        if (replacementMode) IconButton(onClick = { expanded = true }) {
            AppIconGlyph(AppIcon.MORE, size = 22.dp, contentDescription = "替换规则更多操作")
        } else TextButton(onClick = { expanded = true }) {
            AppIconGlyph(AppIcon.MORE, size = 18.dp)
            Spacer(Modifier.width(4.dp))
            Text("更多")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                leadingIcon = { AppIconGlyph(AppIcon.ADD, size = 18.dp) },
                text = { Text("新建分组") },
                enabled = editable,
                onClick = {
                    expanded = false
                    onCreateGroup()
                },
            )
            if (!replacementMode) DropdownMenuItem(
                leadingIcon = { AppIconGlyph(AppIcon.DOWNLOAD, size = 18.dp) },
                text = { Text("导入 JSON") },
                enabled = editable,
                onClick = {
                    expanded = false
                    onImport()
                },
            )
            DropdownMenuItem(
                leadingIcon = { AppIconGlyph(AppIcon.UPLOAD, size = 18.dp) },
                text = { Text("导出 JSON") },
                onClick = {
                    expanded = false
                    onExport()
                },
            )
            if (onShowImportReport != null) DropdownMenuItem(
                text = { Text("上次导入结果") },
                onClick = { expanded = false; onShowImportReport() },
            )
        }
    }
}

@Composable
private fun LoadErrorBanner(message: String) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = "规则文件无法读取，编辑已暂停",
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

private data class GroupDialogState(val group: RuleGroup?)

/**
 * 角色页与替换页共用的完整分组列表、拖拽排序、导入导出与分组弹窗骨架。
 */
@Composable
internal fun <T> ManagedRulesPage(
    kind: RulesKind,
    title: String,
    showTitle: Boolean = true,
    description: String,
    emptyMessage: String,
    emptyActionLabel: String,
    loadError: String?,
    rawGroups: List<RuleGroup>,
    rules: List<T>,
    viewModel: MainViewModel,
    idOf: (T) -> String,
    nameOf: (T) -> String,
    groupIdOf: (T) -> String,
    sortIndexOf: (T) -> Int,
    enabledOf: (T) -> Boolean,
    sourceOf: (T) -> String = { "" },
    matchesQuery: (T, String, Map<String, String>) -> Boolean,
    prepareImport: suspend (Uri) -> Result<RulesImportPreview<T>>,
    applyImport: suspend (RulesImportPreview<T>, RuleImportStrategy) -> Result<RulesImportApplyResult<T>>,
    onCreate: (firstGroupId: String) -> Unit,
    onEdit: (T, String) -> Unit,
    onToggle: (T, Boolean) -> Unit,
    onDelete: (T) -> Unit,
    bannerContent: LazyListScope.() -> Unit = {},
    rowContent: @Composable (T) -> Unit,
) {
    val editable = loadError == null
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(RulesFilter.ALL) }
    var collapsed by remember { mutableStateOf(setOf<String>()) }
    var initializedGroups by remember { mutableStateOf(setOf<String>()) }
    var selectedGroup by rememberSaveable { mutableStateOf<String?>(null) }
    var groupMenu by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var groupDialog by remember { mutableStateOf<GroupDialogState?>(null) }
    var pendingGroupDelete by remember { mutableStateOf<RuleGroup?>(null) }
    var pendingImport by remember { mutableStateOf<RulesImportPreview<T>?>(null) }
    var importError by remember { mutableStateOf<String?>(null) }
    var importReport by remember { mutableStateOf<RulesImportReport?>(null) }
    var showImportReport by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                importing = true
                try { prepareImport(uri).fold(
                    onSuccess = { pendingImport = it },
                    onFailure = { importError = it.message ?: "导入失败，请检查规则文件格式" },
                ) } finally { importing = false }
            }
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch { viewModel.exportRulesTo(uri, kind) }
    }

    val groups = remember(rawGroups) { sortedRuleGroups(rawGroups) }
    val replacementMode = kind == RulesKind.REPLACEMENT
    val groupedRules = remember(rules, groups) { rules.groupBy(groupIdOf).mapValues { (_, items) -> items.sortedBy(sortIndexOf) } }
    val groupSourceNames = remember(groupedRules) { groupedRules.mapValues { (_, items) ->
        items.map(sourceOf).filter(String::isNotBlank).distinct()
    } }
    val groupSources = remember(groupSourceNames) { groupSourceNames.mapValues { (_, sources) ->
        if (sources.size > 1) "${sources.size} 个来源" else sources.firstOrNull().orEmpty()
    } }
    val groupSourceDetails = remember(groupSourceNames) { groupSourceNames.mapValues { it.value.joinToString("、") } }
    LaunchedEffect(groups, rules.size) {
        if (replacementMode) {
            val fresh = groups.filter { it.id !in initializedGroups }.map { it.id }
            if (rules.size > 100) collapsed = collapsed + fresh
            initializedGroups = groups.mapTo(HashSet()) { it.id }
            if (selectedGroup != null && groups.none { it.id == selectedGroup }) selectedGroup = null
        }
    }
    val firstGroupId = groups.firstOrNull()?.id ?: RuleGroup.DEFAULT_ID
    val controller = remember(viewModel, kind) {
        RuleDragController { ruleId, groupId, index -> viewModel.moveRule(kind, ruleId, groupId, index) }
    }
    val listState = rememberLazyListState()
    val groupNames = remember(groups) { groups.associate { it.id to it.name } }
    val enabledGroups = remember(groups) { groups.associate { it.id to it.enabled } }
    val needle = query.trim()
    val visibleRules = remember(rules, groups, needle, filter, selectedGroup) { rules.filter { rule ->
        val groupEnabled = enabledGroups[groupIdOf(rule)] != false
        val active = enabledOf(rule) && (!replacementMode || groupEnabled)
        val byFilter = when (filter) {
            RulesFilter.ALL -> true
            RulesFilter.ENABLED -> active
            RulesFilter.DISABLED -> !active
        }
        byFilter && (selectedGroup == null || groupIdOf(rule) == selectedGroup) &&
            (needle.isEmpty() || matchesQuery(rule, needle, groupNames))
    } }
    val visibleByGroup = remember(visibleRules) { visibleRules.groupBy(groupIdOf).mapValues { (_, items) -> items.sortedBy(sortIndexOf) } }
    val filtering = needle.isNotEmpty() || filter != RulesFilter.ALL
    val visibleGroups = groups.filter { group ->
        (selectedGroup == null || group.id == selectedGroup) && (!filtering || visibleByGroup[group.id].orEmpty().isNotEmpty())
    }
    LaunchedEffect(needle, filter, selectedGroup) {
        if (needle.isNotEmpty() || filter != RulesFilter.ALL) collapsed = collapsed - visibleByGroup.keys
        listState.scrollToItem(0)
    }

    RulesPageScaffold(
        title = title,
        showTitle = showTitle,
        description = description,
        replacementMode = replacementMode,
        importing = importing,
        onShowImportReport = if (importReport != null) ({ showImportReport = true }) else null,
        controls = {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(selected = selectedGroup != null, onClick = { groupMenu = true },
                    label = { Text(selectedGroup?.let { groupNames[it] } ?: "全部分组", maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp)) },
                    trailingIcon = { AppIconGlyph(AppIcon.CHEVRON_DOWN, size = 16.dp) }, modifier = Modifier.heightIn(min = 48.dp))
                RulesFilter.entries.forEach { option ->
                    FilterChip(selected = filter == option, onClick = { filter = option }, label = { Text(option.label) },
                        modifier = Modifier.heightIn(min = 48.dp))
                }
            }
        },
        listState = listState,
        dragController = controller,
        loadError = loadError,
        query = query,
        onQueryChange = { query = it },
        filter = filter,
        onFilterChange = { filter = it },
        onCreate = { onCreate(selectedGroup ?: firstGroupId) },
        onCreateGroup = { groupDialog = GroupDialogState(null) },
        onImport = {
            importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"))
        },
        onExport = { exportLauncher.launch(viewModel.exportFileName(kind)) },
    ) {
        bannerContent()
        if (replacementMode && rules.isNotEmpty()) item(key = "list-summary") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("显示 ${visibleRules.size} / ${rules.size} 条 · ${visibleGroups.size} 个分组", style = MaterialTheme.typography.bodySmall,
                    color = Muted, modifier = Modifier.weight(1f))
                if (visibleGroups.isNotEmpty()) {
                    val allCollapsed = visibleGroups.all { it.id in collapsed }
                    TextButton(onClick = {
                        val visibleIds = visibleGroups.mapTo(HashSet()) { it.id }
                        collapsed = if (allCollapsed) collapsed - visibleIds else collapsed + visibleIds
                    }, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (allCollapsed) "展开分组" else "收起分组") }
                }
            }
        }
        if (!replacementMode) importReport?.let { report -> item(key = "import-result") {
            Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(report.summary, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { showImportReport = true }) { Text("查看上次导入结果") }
                }
            }
        } }
        if (rules.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    message = emptyMessage,
                    actionLabel = if (!editable || importing) null else emptyActionLabel,
                    onAction = { onCreate(selectedGroup ?: firstGroupId) },
                )
            }
        } else if (visibleRules.isEmpty()) {
            item(key = "no-match") {
                EmptyState("没有匹配的规则", actionLabel = "清除搜索与筛选", onAction = {
                    query = ""; filter = RulesFilter.ALL; selectedGroup = null
                })
            }
        }
        groups.forEach { group ->
            if (selectedGroup != null && group.id != selectedGroup) return@forEach
            val allGroupRules = groupedRules[group.id].orEmpty()
            val groupRules = visibleByGroup[group.id].orEmpty()
            if (groupRules.isEmpty() && filtering) return@forEach
            val expanded = group.id !in collapsed
            item(key = "group:" + group.id) {
                RuleGroupHeader(
                    group = group,
                    count = allGroupRules.size,
                    enabledCount = allGroupRules.count(enabledOf),
                    sourceLabel = groupSources[group.id].orEmpty(),
                    compact = replacementMode,
                    expanded = expanded,
                    highlighted = controller.hoveredGroupId == group.id,
                    editable = editable,
                    canDelete = group.id != RuleGroup.DEFAULT_ID,
                    onToggleExpand = {
                        collapsed = if (expanded) collapsed + group.id else collapsed - group.id
                    },
                    onToggleEnabled = { viewModel.saveRuleGroup(kind, group.copy(enabled = it)) },
                    onRename = { groupDialog = GroupDialogState(group) },
                    onDelete = { pendingGroupDelete = group },
                    onEnableAll = if (replacementMode) ({ viewModel.toggleReplacementGroupItems(group.id, true) }) else null,
                    onDisableAll = if (replacementMode) ({ viewModel.toggleReplacementGroupItems(group.id, false) }) else null,
                    onBounds = { bounds -> controller.registerHeader(group.id, bounds) },
                    onBoundsRemoved = { controller.unregisterHeader(group.id) },
                )
            }
            if (expanded) {
                itemsIndexed(groupRules, key = { _, rule -> "rule:" + idOf(rule) }) { _, rule ->
                    val ruleId = idOf(rule)
                    val index = allGroupRules.indexOfFirst { idOf(it) == ruleId }
                    DraggableRuleRow(
                        rowKey = "${kind.filePrefix}:$ruleId",
                        groupId = group.id,
                        index = index,
                        enabled = enabledOf(rule),
                        editable = editable,
                        compact = replacementMode,
                        groupEnabled = group.enabled,
                        groupSources = groupSourceDetails,
                        accessibilityName = nameOf(rule),
                        controller = controller,
                        draggable = editable && !filtering,
                        groups = groups,
                        onMoveUp = if (index > 0) ({ viewModel.moveRule(kind, ruleId, group.id, index - 1) }) else null,
                        onMoveDown = if (index < allGroupRules.lastIndex) ({ viewModel.moveRule(kind, ruleId, group.id, index + 2) }) else null,
                        onMoveGroup = { viewModel.moveRule(kind, ruleId, it, Int.MAX_VALUE) },
                        onToggle = { onToggle(rule, it) },
                        onEdit = { onEdit(rule, group.id) },
                        onDelete = { onDelete(rule) },
                        modifier = Modifier.animateItem(),
                    ) {
                        rowContent(rule)
                    }
                }
            }
        }
    }

    if (groupMenu) RuleGroupPickerSheet(
        title = "选择分组", groups = groups, selectedGroupId = selectedGroup,
        counts = groupedRules.mapValues { it.value.size }, sources = groupSourceDetails, allowAll = true,
        onSelect = { id ->
            selectedGroup = id
            if (id != null) collapsed = collapsed - id
            groupMenu = false
        },
        onDismiss = { groupMenu = false },
    )

    groupDialog?.let { dialog ->
        val existing = dialog.group
        RuleGroupDialog(
            title = if (existing == null) "新建分组" else "重命名分组",
            initialName = existing?.name.orEmpty(),
            onDismiss = { groupDialog = null },
            onConfirm = { name ->
                viewModel.saveRuleGroup(kind, existing?.copy(name = name) ?: RuleGroup(name = name))
                groupDialog = null
            },
        )
    }

    pendingGroupDelete?.let { group ->
        ConfirmDialog(
            title = "删除分组",
            message = "删除分组「${group.name}」？组内规则会移到默认分组，不会被删除。",
            dangerous = false,
            onConfirm = {
                viewModel.deleteRuleGroup(kind, group)
                pendingGroupDelete = null
            },
            onDismiss = { pendingGroupDelete = null },
        )
    }

    pendingImport?.let { preview ->
        ImportConflictSheet(
            kindLabel = kind.label,
            preview = preview,
            nameOf = nameOf,
            onApply = { selectedPreview, strategy ->
                applyImport(selectedPreview, strategy).fold(
                    onSuccess = { result ->
                        pendingImport = when (result) {
                            is RulesImportApplyResult.Applied -> {
                                importReport = result.report
                                showImportReport = true
                                if (replacementMode && result.configuration.items.size > 100)
                                    collapsed = result.configuration.groups.mapTo(HashSet()) { it.id }
                                null
                            }
                            is RulesImportApplyResult.PreviewChanged -> result.preview
                        }
                    },
                    onFailure = { importError = it.message ?: "导入失败" },
                )
            },
            onDismiss = { pendingImport = null },
        )
    }

    if (showImportReport) importReport?.let { report -> RulesImportResultSheet(report) { showImportReport = false } }

    importError?.let { message ->
        AlertDialog(
            onDismissRequest = { importError = null },
            title = { Text("导入失败") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { importError = null }) { Text("知道了") } },
        )
    }
}
