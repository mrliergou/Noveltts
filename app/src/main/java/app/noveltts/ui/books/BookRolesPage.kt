package app.noveltts.ui.books

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.noveltts.domain.BookCharacter
import app.noveltts.domain.BookLibrary
import app.noveltts.domain.BookRoleProfile
import app.noveltts.domain.BookVoiceMode
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.*
import app.noveltts.ui.rules.GenderHintRulesSheet
import app.noveltts.ui.rules.RolesPage
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.launch

/** Each editor captures the original book/version, even when the active book later changes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookRolesPage(state: MainUiState, viewModel: MainViewModel) {
    var showGenderRules by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            listOf("本书人物", "全局角色").forEachIndexed { index, label ->
                SegmentedButton(
                    selected = state.globalRolesTab == (index == 1),
                    onClick = { viewModel.selectRoleTab(index == 1) },
                    shape = SegmentedButtonDefaults.itemShape(index, 2),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = MaterialTheme.colorScheme.primary,
                        activeContentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    label = { Text(label) },
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val activeCustom = state.genderHints.rules.count { it.enabled }
            val hintSummary = when {
                state.genderHintsLoadError != null -> "性别提示规则读取异常"
                activeCustom > 0 && state.genderHints.builtinEnabled -> "性别提示：自定义 $activeCustom 条 + 默认兜底"
                activeCustom > 0 -> "性别提示：自定义 $activeCustom 条"
                state.genderHints.builtinEnabled -> "性别提示：默认兜底已开启"
                else -> "性别提示：已全部停用"
            }
            Text(hintSummary, style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.weight(1f))
            TextButton(onClick = { showGenderRules = true }) { Text("性别提示规则") }
        }
        HorizontalDivider()
        Box(Modifier.weight(1f)) {
            if (state.globalRolesTab) RolesPage(state, viewModel) else BookCharactersPage(state, viewModel)
        }
    }
    if (showGenderRules) {
        GenderHintRulesSheet(state = state, viewModel = viewModel, onDismiss = { showGenderRules = false })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BookCharactersPage(state: MainUiState, viewModel: MainViewModel) {
    var editorKind by rememberSaveable { mutableStateOf("") }
    var editorBookId by rememberSaveable { mutableStateOf("") }
    var editorCharacterId by rememberSaveable { mutableStateOf("") }
    var candidateName by rememberSaveable { mutableStateOf("") }
    var pendingDeleteBook by remember { mutableStateOf<BookRoleProfile?>(null) }
    var pendingDeleteCharacter by remember { mutableStateOf<Pair<BookRoleProfile, BookCharacter>?>(null) }
    var recoveryPreview by remember { mutableStateOf<Pair<String, Int>?>(null) }
    var recoveryError by rememberSaveable { mutableStateOf<String?>(null) }
    var recoveryChecking by remember { mutableStateOf(false) }
    var showBooks by rememberSaveable { mutableStateOf(false) }
    var showManagement by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val book = state.bookLibrary.activeBook
    var query by rememberSaveable(book?.id) { mutableStateOf("") }
    var confirmReassign by remember { mutableStateOf(false) }
    val editable = state.booksLoadError == null && !state.bookBusy
    val characters = remember(book?.characters, query) {
        book?.characters.orEmpty().filter { person -> person.names.any { it.contains(query.trim(), ignoreCase = true) } }
    }
    val usableVoiceIds = remember(state.voices) {
        state.voices.filter { it.usable }.mapTo(HashSet()) { it.systemName }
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

    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "current-book") {
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("当前朗读书籍", style = MaterialTheme.typography.labelMedium, color = Muted)
                        Text(book?.name ?: "未选择书籍", style = MaterialTheme.typography.titleLarge)
                    }
                    Box {
                        IconButton({ showManagement = true }, enabled = !state.bookBusy && !recoveryChecking) {
                            AppIconGlyph(AppIcon.MORE, contentDescription = "书籍管理与恢复")
                        }
                        DropdownMenu(showManagement, { showManagement = false }) {
                            if (book != null && state.booksLoadError == null) {
                                DropdownMenuItem(text = { Text("修改书名") }, onClick = { showManagement = false; openEditor("rename", book) })
                                DropdownMenuItem(text = { Text("删除本书方案") }, onClick = { showManagement = false; pendingDeleteBook = book })
                                HorizontalDivider()
                            }
                            DropdownMenuItem(text = { Text("刷新配置") }, onClick = { showManagement = false; viewModel.refreshAll() })
                            DropdownMenuItem(text = { Text("检查本机书籍备份") }, onClick = { showManagement = false; checkRecovery() })
                        }
                    }
                }
                Text("换书后请手动切换。此选择同时用于工作台、系统 TTS 和 HTTP，下一次新朗读生效。",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ showBooks = true }, enabled = editable && state.bookLibrary.books.isNotEmpty()) { Text("切换书籍") }
                    TextButton({ openEditor("new") }, enabled = editable) {
                        AppIconGlyph(AppIcon.ADD, size = 18.dp)
                        Spacer(Modifier.width(4.dp)); Text("新建书籍")
                    }
                }
                if (state.bookBusy || recoveryChecking) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.booksLoadError?.let {
                    Text(it, color = MaterialTheme.colorScheme.error)
                    TextButton({ checkRecovery() }, enabled = !state.bookBusy && !recoveryChecking) { Text("从本机备份恢复") }
                }
                (recoveryError ?: state.bookOperationError)?.takeIf { editorKind.isBlank() }?.let {
                    Text(it, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        if (book != null && state.booksLoadError == null) {
            item(key = "rule-boundary") {
                val narratorName = state.voices.firstOrNull { it.systemName == state.builtInRoles.narrator.voiceId }
                    ?.let(app.noveltts.data.voicepack.VoiceLocaleCuration::displayLabel) ?: "未选（兜底）"
                val dialogueName = state.voices.firstOrNull { it.systemName == state.builtInRoles.dialogue.voiceId }
                    ?.let(app.noveltts.data.voicepack.VoiceLocaleCuration::displayLabel) ?: "跟随旁白"
                SectionCard {
                    Text("本书人物优先，全局角色跨书可用", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "旁白：$narratorName · 默认对话：$dialogueName。姓名或别名冲突时优先本书人物，其他已启用全局角色继续参与。",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                }
            }
            item(key = "discovery") {
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("发现候选人物", style = MaterialTheme.typography.titleMedium)
                            Text("朗读完成后从对白上下文提取说话人姓名", style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                        Switch(book.discoverCharacters, { viewModel.setBookDiscovery(book, it) }, enabled = editable)
                    }
                    if (book.discoverCharacters) {
                        HorizontalDivider()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("自动加入人物并配音", style = MaterialTheme.typography.bodyMedium)
                                Text("新人物自动加入列表并从声音池分配音色；删除人物后自动忽略",
                                    style = MaterialTheme.typography.bodySmall, color = Muted)
                            }
                            Switch(book.autoAdoptCharacters, { viewModel.setBookAutoAdopt(book, it) }, enabled = editable)
                        }
                    }
                    Text("使用外部阅读器换书时，请先在此切换当前书籍。", style = MaterialTheme.typography.bodySmall, color = Muted)
                    if (book.ignoredNames.isNotEmpty()) TextButton({ viewModel.resetIgnoredBookNames(book) }, enabled = editable) {
                        Text("重新发现已忽略称呼（${book.ignoredNames.size}）")
                    }
                }
            }
            if (book.candidates.isNotEmpty()) {
                item(key = "candidate-heading") { Text("待确认 · ${book.candidates.size}", style = MaterialTheme.typography.titleMedium) }
                items(book.candidates, key = { "candidate:${it.name}" }) { candidate ->
                    SectionCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(candidate.name, style = MaterialTheme.typography.titleMedium)
                                Text("${candidate.evidence.size} 条不同引语线索 · 尚未配音", style = MaterialTheme.typography.bodySmall, color = Muted)
                            }
                            TextButton({ viewModel.ignoreBookCandidate(book, candidate.name) }, enabled = editable) { Text("忽略") }
                            OutlinedButton({ openEditor("character", book, initialCandidateName = candidate.name) }, enabled = editable) { Text("确认 / 编辑") }
                        }
                    }
                }
            }
            if (book.ignoredNames.isNotEmpty()) {
                item(key = "ignored-pool") {
                    SectionCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("忽略池 · ${book.ignoredNames.size} 个称呼", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            TextButton({ viewModel.resetIgnoredBookNames(book) }, enabled = editable) { Text("清空") }
                        }
                        Text("忽略池中的词不会再次进入待确认或自动收录；点击可移出。", style = MaterialTheme.typography.bodySmall, color = Muted)
                        androidx.compose.foundation.layout.FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            book.ignoredNames.forEach { ignored ->
                                FilterChip(
                                    selected = false,
                                    enabled = editable,
                                    onClick = { viewModel.removeIgnoredBookName(book, ignored) },
                                    label = { Text("$ignored ×") },
                                )
                            }
                        }
                    }
                }
            }
            item(key = "pool") {
                SectionCard {
                    val available = remember(book.voicePool, usableVoiceIds) {
                        book.voicePool.count { it in usableVoiceIds }
                    }
                    val hiddenInPool = remember(book.voicePool, state.voices) {
                        val hiddenIds = state.voices.filter { !it.userEnabled }.mapTo(HashSet()) { it.systemName }
                        book.voicePool.count { it in hiddenIds }
                    }
                    val poolBoundCount = remember(book.characters) {
                        book.characters.count { it.voiceMode == BookVoiceMode.POOL }
                    }
                    val hiddenHint = if (hiddenInPool > 0) " · 含 $hiddenInPool 个已隐藏" else ""
                    Text("声音池 · ${book.voicePool.size} 个音色$hiddenHint", style = MaterialTheme.typography.titleMedium)
                    Text(if (available == 0) "尚无可分配音色，未绑定人物先用默认对话音色。"
                        else "$available 个可用 · 新人物自动固定分配，已绑定人物保持原音色。",
                        style = MaterialTheme.typography.bodySmall, color = Muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton({ openEditor("pool", book) }, enabled = editable) {
                            Text(if (book.voicePool.isEmpty()) "选择音色" else "管理声音池")
                        }
                        if (available > 0 && poolBoundCount > 0) {
                            TextButton({ confirmReassign = true }, enabled = editable) {
                                Text("按池重配人物")
                            }
                        }
                    }
                }
            }
            item(key = "characters") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("人物 · ${book.characters.size}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Button({ openEditor("character", book) }, enabled = editable) { Text("添加人物") }
                    }
                    if (book.characters.isNotEmpty()) SearchField(query, { query = it }, "搜索人物或别名")
                    Text("人物更多菜单可选择「加入全局角色」，供所有书籍使用。", style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
            if (book.characters.isEmpty()) item(key = "empty") {
                Text("添加人物姓名和常用称呼，再为他选择音色。人物与音色只保存在本书。", color = Muted)
            } else if (characters.isEmpty()) item(key = "no-match") {
                Text("没有匹配的人物或别名", color = Muted)
                TextButton({ query = "" }) { Text("清空搜索") }
            }
            items(characters, key = { "character:${it.id}" }) { character ->
                var showActions by remember { mutableStateOf(false) }
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(
                            Modifier.weight(1f).heightIn(min = 64.dp)
                                .clickable(enabled = editable, role = Role.Button, onClickLabel = "编辑${character.name}") {
                                    openEditor("character", book, character)
                                }.padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(character.name, style = MaterialTheme.typography.titleMedium)
                            if (character.aliases.isNotEmpty()) Text("别名：${character.aliases.joinToString("、")}",
                                style = MaterialTheme.typography.bodySmall, color = Muted)
                            Text(bindingLabel(character, state), style = MaterialTheme.typography.bodySmall)
                            val hint = state.bookCharacterHints[character.id]
                            val effectivePreference = effectiveVoicePreference(character.voicePreference, hint)
                            Text(voicePreferenceLabel(character.voicePreference, hint), style = MaterialTheme.typography.bodySmall, color = Muted)
                            val comparedId = if (character.voiceMode == BookVoiceMode.DEFAULT) state.dialogueVoiceId else character.voiceId
                            voicePreferenceStatus(effectivePreference, listOf(comparedId), state.voices, includeNormal = false)?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = Muted)
                            }
                        }
                        Box {
                            IconButton({ showActions = true }, enabled = editable) {
                                AppIconGlyph(AppIcon.MORE, contentDescription = "${character.name}的更多操作")
                            }
                            DropdownMenu(showActions, { showActions = false }) {
                                DropdownMenuItem(text = { Text("编辑姓名与音色") }, onClick = { showActions = false; openEditor("character", book, character) })
                                val shared = state.roles.any { it.id == book.globalRoleId(character.id) }
                                DropdownMenuItem(text = { Text(if (shared) "已加入全局角色" else "加入全局角色…") },
                                    enabled = !shared && state.rolesLoadError == null,
                                    onClick = { showActions = false; viewModel.prepareGlobalRole(book, character) })
                                DropdownMenuItem(text = { Text("合并到其他人物") }, enabled = book.characters.size > 1,
                                    onClick = { showActions = false; openEditor("merge", book, character) })
                                DropdownMenuItem(text = { Text("删除人物") }, onClick = { showActions = false; pendingDeleteCharacter = book to character })
                            }
                        }
                    }
                }
            }
        } else if (state.booksLoadError == null) item(key = "global-help") {
            Text("新建或选择一本书，即可为这本书单独保存人物与音色。未选书时继续使用全局角色。", color = Muted)
        }
    }

    if (confirmReassign && book != null) {
        ConfirmDialog(
            title = "按当前声音池重配人物？",
            message = "将为本书所有「声音池分配」人物重新分配当前声音池中的可用音色；手动指定的固定人物不受影响。",
            confirmLabel = "重新分配",
            dangerous = false,
            onConfirm = {
                confirmReassign = false
                viewModel.reassignBookPoolCharacters(book)
            },
            onDismiss = { confirmReassign = false },
        )
    }

    pendingDeleteBook?.let { targetBook ->
        ConfirmDialog(
            title = "删除书籍方案",
            message = "确定删除「${targetBook.name}」及其全部人物配音？已加入全局角色的人物不受影响。",
            confirmLabel = "删除",
            dangerous = true,
            onConfirm = {
                pendingDeleteBook = null
                scope.launch { viewModel.deleteBook(targetBook) }
            },
            onDismiss = { pendingDeleteBook = null },
        )
    }

    pendingDeleteCharacter?.let { (targetBook, character) ->
        ConfirmDialog(
            title = "删除人物",
            message = "确定删除人物「${character.name}」？后续自动发现将忽略该姓名。",
            confirmLabel = "删除",
            dangerous = true,
            onConfirm = {
                pendingDeleteCharacter = null
                scope.launch { viewModel.deleteBookCharacter(targetBook, character.id) }
            },
            onDismiss = { pendingDeleteCharacter = null },
        )
    }

    recoveryPreview?.let { (fingerprint, count) ->
        ConfirmDialog(
            title = "恢复本机书籍备份",
            message = "确定恢复上次备份的 $count 本书籍配置？当前书籍配置将被替换。",
            confirmLabel = "确认恢复",
            dangerous = true,
            onConfirm = {
                recoveryPreview = null
                scope.launch { viewModel.recoverBooks(fingerprint) }
            },
            onDismiss = { recoveryPreview = null },
        )
    }

    if (showBooks) BookPickerDialog(state.bookLibrary, editable, onSelect = {
        showBooks = false
        if (it != state.bookLibrary.activeBookId) viewModel.selectBook(it, state.bookLibrary.revision)
    }, onDismiss = { showBooks = false })

    if (editorKind.isNotBlank()) key(editorKind, editorBookId, editorCharacterId, candidateName) {
        val targetBook = if (editorKind == "new") BookRoleProfile(name = "新书籍")
        else state.bookLibrary.books.firstOrNull { it.id == editorBookId }
        if (targetBook == null) {
            LaunchedEffect(editorKind, editorBookId) { editorKind = "" }
        } else {
            val originalCharacter = targetBook.characters.firstOrNull { it.id == editorCharacterId }
                ?: candidateName.takeIf { it.isNotBlank() }?.let { BookCharacter(name = it) }
            val capturedBook = remember { targetBook }
            val capturedCharacter = remember { originalCharacter }
            val isExistingCharacter = remember { targetBook.characters.any { it.id == editorCharacterId } }
            BookEditorSheet(
                kind = editorKind,
                expected = capturedBook,
                original = capturedCharacter,
                isExistingCharacter = isExistingCharacter,
                state = state,
                viewModel = viewModel,
                onDismiss = { editorKind = "" },
            )
        }
    }
}

internal fun bindingLabel(character: BookCharacter, state: MainUiState): String {
    if (character.voiceMode == BookVoiceMode.DEFAULT) return "跟随默认对话：" +
        if (state.dialogueVoiceId.isBlank()) "使用默认声音" else voiceBindingText(state.dialogueVoiceId, state.voices)
    return "当前声音：" + voiceBindingText(character.voiceId, state.voices)
}

@Composable
internal fun BookPickerDialog(library: BookLibrary, enabled: Boolean, onSelect: (String) -> Unit, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val books = remember(library.books, query) { library.books.filter { it.name.contains(query.trim(), ignoreCase = true) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("切换朗读书籍") },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SearchField(query, { query = it }, "搜索书名")
                LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 400.dp).selectableGroup()) {
                    item { BookChoiceRow("未选择书籍", "仅使用全局角色", library.activeBookId.isEmpty(), enabled) { onSelect("") } }
                    items(books, key = { it.id }) { book ->
                        BookChoiceRow(book.name, "${book.characters.size} 个人物 · ${book.voicePool.size} 个池音色",
                            library.activeBookId == book.id, enabled) { onSelect(book.id) }
                    }
                    if (books.isEmpty()) item { Text("没有匹配的书籍", Modifier.padding(12.dp), color = Muted) }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("取消") } },
    )
}

@Composable
internal fun BookChoiceRow(title: String, subtitle: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp)
        .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
        .padding(vertical = 8.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RadioButton(selected, onClick = null, enabled = enabled)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}
