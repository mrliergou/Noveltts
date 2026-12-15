package app.noveltts.ui.books

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.noveltts.data.config.BookLibraryJson
import app.noveltts.data.voicepack.VoiceCosts
import app.noveltts.data.voicepack.addVisibleVoices
import app.noveltts.data.voicepack.removeVisibleVoices
import app.noveltts.domain.BookCharacter
import app.noveltts.domain.BookRoleProfile
import app.noveltts.domain.BookVoiceMode
import app.noveltts.domain.GenderHintMatcher
import app.noveltts.domain.VoicePreference
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.*
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.launch
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookEditorSheet(
    kind: String,
    expected: BookRoleProfile,
    original: BookCharacter?,
    isExistingCharacter: Boolean,
    state: MainUiState,
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
) {
    val initialName = if (kind == "new") "" else if (kind == "character") original?.name.orEmpty() else expected.name
    val initialAliases = original?.aliases?.joinToString("\n").orEmpty()
    val initialMode = original?.voiceMode ?: BookVoiceMode.POOL
    val initialPoolVoice = original?.voiceId.orEmpty().takeIf { initialMode == BookVoiceMode.POOL }.orEmpty()
    var name by rememberSaveable { mutableStateOf(initialName) }
    var aliases by rememberSaveable { mutableStateOf(initialAliases) }
    var pool by rememberSaveable { mutableStateOf(expected.voicePool.joinToString("\n")) }
    var poolVoiceId by rememberSaveable { mutableStateOf(initialPoolVoice) }
    var fixedVoiceId by rememberSaveable { mutableStateOf(original?.voiceId.orEmpty()) }
    var modeName by rememberSaveable { mutableStateOf(initialMode.name) }
    var preference by rememberSaveable { mutableStateOf(original?.voicePreference ?: VoicePreference.UNSPECIFIED) }
    var pickingVoice by rememberSaveable { mutableStateOf(false) }
    var allocationMessage by remember { mutableStateOf<String?>(null) }
    val characterId = rememberSaveable { original?.id ?: UUID.randomUUID().toString() }
    var target by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var selectedExpanded by rememberSaveable { mutableStateOf(false) }
    var discard by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var nameEdited by rememberSaveable { mutableStateOf(false) }
    var aliasesEdited by rememberSaveable { mutableStateOf(false) }
    var nameInputTooLong by rememberSaveable { mutableStateOf(false) }
    var aliasesInputTooLong by rememberSaveable { mutableStateOf(false) }
    var poolPreviewId by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val currentPreviewId by rememberUpdatedState(state.previewVoiceId)
    DisposableEffect(Unit) {
        onDispose { if (poolPreviewId != null && currentPreviewId == poolPreviewId) viewModel.stopPreview() }
    }

    val mode = BookVoiceMode.valueOf(modeName)
    val voiceId = when (mode) {
        BookVoiceMode.POOL -> poolVoiceId
        BookVoiceMode.FIXED -> fixedVoiceId
        BookVoiceMode.DEFAULT -> ""
    }
    val ids = remember(pool) { pool.lines().filter { it.isNotBlank() } }
    val busy = state.bookBusy || saving
    val dirty = name != initialName || aliases != initialAliases || pool != expected.voicePool.joinToString("\n") ||
        mode != initialMode || poolVoiceId != initialPoolVoice || fixedVoiceId != original?.voiceId.orEmpty() ||
        preference != (original?.voicePreference ?: VoicePreference.UNSPECIFIED)
    val latestBusy by rememberUpdatedState(busy)
    val requestDismiss by rememberUpdatedState { if (!latestBusy) { if (dirty) discard = true else onDismiss() } }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = {
        if (it == SheetValue.Hidden) { requestDismiss(); false } else true
    })

    val currentCharacters = state.bookLibrary.books.firstOrNull { it.id == expected.id }?.characters.orEmpty()
    val characterErrors = remember(name, aliases, characterId, currentCharacters) {
        bookCharacterErrors(name, aliases, characterId, currentCharacters)
    }
    val nameError = when (kind) {
        "new", "rename" -> if (nameInputTooLong) "规则名称最多 80 字，超长粘贴未接收" else bookNameError(name, character = false)
        "character" -> if (nameInputTooLong) "人物名最多 60 字，超长粘贴未接收" else characterErrors.first
        else -> null
    }
    val aliasError = (if (aliasesInputTooLong) "输入过长，超长粘贴未接收；请整理为最多 16 个别名" else characterErrors.second)
        .takeIf { kind == "character" }
    val candidates = remember(currentCharacters, original?.id, query) {
        currentCharacters.filter { it.id != original?.id && it.names.any { alias -> alias.contains(query.trim(), ignoreCase = true) } }
    }
    val selectedTarget = currentCharacters.firstOrNull { it.id == target && it.id != original?.id }
    val poolFilters = rememberVoiceFilters()
    val poolCandidates = remember(state.voices, query, poolFilters.value) {
        state.voices.filter { it.usable && poolFilters.value.matches(it, query) }
    }
    val poolAddition = remember(ids, poolCandidates) { addVisibleVoices(ids, poolCandidates, BookLibraryJson.MAX_POOL) }
    val voicesById = remember(state.voices) { state.voices.associateBy { it.systemName } }
    val title = when (kind) {
        "new" -> "新建规则"
        "rename" -> "重命名规则"
        "pool" -> "管理声音池"
        "character" -> if (isExistingCharacter) "编辑人物" else "添加人物"
        else -> "合并人物"
    }
    val destructive = kind == "merge"
    val canSave = !busy && nameError == null && aliasError == null &&
        (kind != "merge" || selectedTarget != null) && (kind != "character" || mode != BookVoiceMode.FIXED || voiceId.isNotBlank())

    val draftCharacter = BookCharacter(characterId, name, aliases.lines(), voiceId, mode, preference)
    var draftHint by remember(original?.id) { mutableStateOf(original?.let { state.bookCharacterHints[it.id] }) }
    LaunchedEffect(kind, name, aliases, state.genderHints) {
        if (kind == "character") {
            val names = (listOf(name.trim()) + aliases.lines().map { it.trim() }).filter { it.isNotEmpty() }.distinct()
            draftHint = if (names.isEmpty()) null else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                runCatching { GenderHintMatcher.resolve(names, state.genderHints) }.getOrNull()
            }
        }
    }
    val effectivePreference = if (preference != VoicePreference.UNSPECIFIED) preference else draftHint?.preference ?: VoicePreference.UNSPECIFIED
    val changedVoice = voiceId != original?.voiceId.orEmpty() || mode != initialMode
    val available = state.usableVoices.associate { it.systemName to it.gender }
    val canAllocate = expected.voicePool.any { it in available }
    if (pickingVoice) {
        VoicePickerSheet(
            title = "选择发音人", voices = state.voices, selectedId = voiceId,
            onSelect = { fixedVoiceId = it; modeName = BookVoiceMode.FIXED.name; allocationMessage = null },
            onDismiss = { viewModel.stopPreview(); pickingVoice = false },
            onPreview = viewModel::previewVoice, onStopPreview = viewModel::stopPreview,
            previewVoiceId = state.previewVoiceId, previewStatus = state.statusMessage,
            preferredGender = effectivePreference.gender,
        )
    } else AppModalBottomSheet(onDismissRequest = { requestDismiss() }, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.92f).imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleLarge)
                    if (kind != "new") Text(expected.name, style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                IconButton({ requestDismiss() }, enabled = !busy) { AppIconGlyph(AppIcon.CLOSE, contentDescription = "关闭编辑") }
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth()
                    .then(if (kind == "merge") Modifier.selectableGroup() else Modifier),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (kind in setOf("new", "rename", "character")) item(key = "name") {
                    OutlinedTextField(name, {
                        nameInputTooLong = it.length > 256
                        if (!nameInputTooLong) name = it
                        nameEdited = true; error = null
                    },
                        label = { Text(if (kind == "character") "人物姓名" else "规则名称") },
                        supportingText = { Text(nameError ?: if (kind == "character") "保存到「${expected.name}」" else "例如：古风群像、现代都市（最多 80 字）") },
                        isError = nameEdited && nameError != null, enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                if (kind == "new") item(key = "new-help") {
                    Text("创建后将切换使用此规则，可连续用于多部小说；声音池与人物可稍后配置。", style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                if (kind == "character" && isExistingCharacter) item(key = "shared-warning") {
                    Text("修改已有配音将影响使用「${expected.name}」的所有书；保存后下一次规划使用新声。", style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                if (kind == "pool") {
                    item(key = "pool-summary") {
                        Text("已选 ${ids.size} / ${BookLibraryJson.MAX_POOL} 个音色", style = MaterialTheme.typography.titleMedium)
                        Text("勾选多个音色后统一保存。移除或重排只影响新分配，已有绑定不变。", style = MaterialTheme.typography.bodySmall, color = Muted)
                        if (ids.isEmpty()) Text("声音池为空时，未绑定人物先用默认对话音色。", color = Muted)
                        val unavailable = ids.count { voicesById[it]?.usable != true }
                        if (unavailable > 0) Text("$unavailable 个已选音色暂不可用；在已选列表中可查看或移除。", color = Muted)
                        if (ids.size >= BookLibraryJson.MAX_POOL) Text("声音池已满，请先移除一个音色再添加。", color = Muted)
                        BatchVoiceSelectionRow(
                            selectedIds = ids,
                            addition = poolAddition,
                            canRemoveVisible = poolCandidates.any { it.systemName in ids },
                            onAddVisible = { pool = poolAddition.ids.joinToString("\n") },
                            onRemoveVisible = { pool = removeVisibleVoices(ids, poolCandidates).joinToString("\n") },
                            expanded = selectedExpanded,
                            onToggleExpanded = { selectedExpanded = !selectedExpanded },
                            enabled = !busy,
                        )
                        if (poolAddition.exceedsLimit) {
                            Text("还可加入 ${(BookLibraryJson.MAX_POOL - ids.size).coerceAtLeast(0)} 个音色，请缩小筛选或逐项勾选。", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (selectedExpanded) itemsIndexed(ids, key = { _, id -> "selected:$id" }) { index, id ->
                        SelectedVoiceReorderRow(
                            index = index,
                            totalCount = ids.size,
                            voice = voicesById[id],
                            ids = ids,
                            onChange = { pool = it.joinToString("\n") },
                            enabled = !busy,
                        )
                    }
                    item(key = "pool-search") { SearchField(query, { query = it }, "搜索音色、语音包或语言") }
                    item(key = "pool-filters") {
                        VoiceFilterControls(state.voices, poolFilters, enabled = !busy)
                        if (!busy) ManageSoundsButton(poolFilters.value.source) { viewModel.stopPreview() }
                    }
                    item(key = "pool-count") {
                        Text("${poolCandidates.size} 个匹配音色", style = MaterialTheme.typography.labelMedium)
                    }
                    if (poolCandidates.isEmpty()) item(key = "pool-empty") {
                        Text(if (state.usableVoices.isEmpty()) "暂无可用音色，可在「管理声音」导入语音包、添加在线服务或配置许可证。" else "没有匹配的音色，请调整搜索或筛选。", color = Muted)
                    }
                    items(poolCandidates, key = { "available:${it.systemName}" }) { voice ->
                        val selected = voice.systemName in ids
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).heightIn(min = 64.dp)
                                .toggleable(selected, enabled = !busy && (selected || ids.size < BookLibraryJson.MAX_POOL), role = Role.Checkbox) { checked ->
                                    pool = (if (checked) ids + voice.systemName else ids.filterNot { it == voice.systemName }).joinToString("\n")
                                }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Checkbox(selected, onCheckedChange = null, enabled = !busy && (selected || ids.size < BookLibraryJson.MAX_POOL))
                                Column(Modifier.weight(1f)) {
                                    Text(voice.displayName, style = MaterialTheme.typography.bodyLarge)
                                    Text(voiceSubtitle(voice), style = MaterialTheme.typography.bodySmall, color = Muted)
                                    Text(VoiceCosts.describe(voice).label, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            TextButton({
                                if (state.previewVoiceId == voice.systemName) viewModel.stopPreview()
                                else { poolPreviewId = voice.systemName; viewModel.previewVoice(voice) }
                            }, enabled = !busy) {
                                Text(if (state.previewVoiceId == voice.systemName) "停止" else "试听")
                            }
                        }
                    }
                }
                if (kind == "character") {
                    item(key = "voice-preference") {
                        Text(if (changedVoice) "已保存声音" else "当前声音", style = MaterialTheme.typography.labelMedium, color = Muted)
                        Text(bindingLabel(original ?: BookCharacter(characterId, name), state).removePrefix("当前声音："),
                            style = MaterialTheme.typography.bodyMedium)
                        if (changedVoice) {
                            Text("待保存声音", style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.padding(top = 8.dp))
                            Text(bindingLabel(draftCharacter, state).removePrefix("当前声音："), style = MaterialTheme.typography.bodyMedium)
                        }
                        VoicePreferenceControls(preference, { preference = it; error = null; allocationMessage = null }, enabled = !busy, hint = draftHint)
                        val comparedId = if (mode == BookVoiceMode.DEFAULT) state.dialogueVoiceId else voiceId
                        val comparison = if (mode == BookVoiceMode.DEFAULT && comparedId.isBlank()) "跟随本次朗读的默认声音"
                            else voicePreferenceStatus(effectivePreference, listOf(comparedId), state.voices)
                        comparison?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                    }
                    item(key = "aliases") {
                        OutlinedTextField(aliases, {
                            aliasesInputTooLong = it.length > 2048
                            if (!aliasesInputTooLong) aliases = it
                            aliasesEdited = true; error = null
                        }, label = { Text("别名 / 常用称呼") },
                            supportingText = { Text(aliasError ?: "每行一个，最多 16 个；重复称呼自动去重") }, isError = aliasesEdited && aliasError != null,
                            enabled = !busy, minLines = 2, maxLines = 4, modifier = Modifier.fillMaxWidth())
                    }
                    item(key = "voice-mode") {
                        Text("配音方式", style = MaterialTheme.typography.titleMedium)
                        FilterChipRow(BookVoiceMode.entries.map { option -> option to when (option) {
                            BookVoiceMode.POOL -> "声音池"
                            BookVoiceMode.FIXED -> "手动指定"
                            BookVoiceMode.DEFAULT -> "默认对话"
                        } }, mode, { modeName = it.name; allocationMessage = null }, enabled = !busy)
                    }
                    item(key = "voice") {
                        if (mode != BookVoiceMode.DEFAULT) {
                            OutlinedButton(onClick = { pickingVoice = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                                Text("选择发音人")
                            }
                            if (mode == BookVoiceMode.POOL) TextButton(onClick = {
                                val pending = draftCharacter.copy(voiceId = "")
                                val snapshot = expected.copy(characters = expected.characters.filterNot { it.id == characterId } + pending)
                                val hints = state.genderHints
                                scope.launch {
                                    val preview = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                        runCatching { snapshot.assignPending(available.keys, available, hints) }.getOrNull()
                                    }?.characters?.firstOrNull { it.id == characterId }
                                    if (preview == null) {
                                        allocationMessage = "规则计算失败，请稍后重试。"
                                    } else if (preview.voiceId.isNotBlank()) {
                                        poolVoiceId = preview.voiceId
                                        allocationMessage = when {
                                            effectivePreference.gender != null && available[preview.voiceId] != effectivePreference.gender -> "没有同类候选，已预览池内其他可用声音。"
                                            preview.voiceId == original?.voiceId -> "当前声音已符合分配条件，保持不变。"
                                            else -> null
                                        }
                                    } else allocationMessage = "声音池暂无可用声音，原绑定保持。"
                                }
                            }, enabled = !busy && canAllocate) { Text(if (voiceId.isBlank()) "预览首次分配" else "按偏好重选 · 先预览") }
                        }
                        allocationMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
                        if (mode == BookVoiceMode.POOL && !canAllocate) {
                            Text("声音池暂无可用声音；未分配人物朗读时使用默认声音。", style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                        if (mode == BookVoiceMode.FIXED && fixedVoiceId.isBlank()) Text("请选择人物音色后保存", style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                }
                if (kind == "merge") {
                    item(key = "merge-explanation") {
                        Text("将「${original?.name}」合并到下方人物，保留目标人物的音色。来源姓名会转为别名。")
                        SearchField(query, { query = it }, "搜索要保留的人物")
                    }
                    items(candidates, key = { "target:${it.id}" }) { candidate ->
                        BookChoiceRow(candidate.name, bindingLabel(candidate, state), target == candidate.id, !busy) { target = candidate.id }
                    }
                    if (candidates.isEmpty()) item { Text("没有可合并到的人物，请调整搜索。", color = Muted) }
                }
            }
            HorizontalDivider()
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (kind == "character") Text(
                    if (changedVoice) "保存后用于后续朗读，不打断当前播放。"
                    else if (mode == BookVoiceMode.POOL && voiceId.isBlank()) {
                        if (canAllocate) "保存后首次分配声音。" else "仅保存人物和偏好，暂不分配声音。"
                    } else "修改偏好不会更换当前声音。",
                    style = MaterialTheme.typography.bodySmall, color = Muted,
                )
                if (kind == "merge" && selectedTarget != null) Text("保留「${selectedTarget.name}」及其音色", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton({ requestDismiss() }, enabled = !busy, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("取消") }
                    Button({
                        error = null
                        saving = true
                        scope.launch {
                            try {
                                val result = when (kind) {
                                    "new" -> viewModel.createBook(expected.copy(name = name, voicePool = ids))
                                    "rename", "pool" -> viewModel.updateBook(expected, name, ids)
                                    "character" -> viewModel.saveBookCharacter(
                                        expected,
                                        draftCharacter,
                                        resolvedCandidateName = initialName.takeIf { !isExistingCharacter && it.isNotBlank() },
                                    )
                                    else -> viewModel.mergeBookCharacters(expected, requireNotNull(original).id, target)
                                }
                                result.onSuccess { onDismiss() }
                                    .onFailure { error = it.message ?: "保存失败" }
                            } finally {
                                saving = false
                            }
                        }
                    }, enabled = canSave, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        colors = if (destructive) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)
                        else ButtonDefaults.buttonColors()) {
                        Text(if (busy) "正在保存…" else when (kind) {
                            "new" -> "创建并选中"
                            "merge" -> "确认合并"
                            "character" -> if (mode == BookVoiceMode.POOL && voiceId.isBlank() && canAllocate) "保存并分配" else "保存更改"
                            else -> "保存"
                        })
                    }
                }
            }
        }
    }
    BackHandler(enabled = !pickingVoice) { if (discard) discard = false else requestDismiss() }
    if (discard) ConfirmDialog("放弃修改？", "尚未保存的编辑内容将丢失。", "放弃", true,
        onConfirm = { discard = false; onDismiss() }, onDismiss = { discard = false })
}
