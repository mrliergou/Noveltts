package app.noveltts.ui.books

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.noveltts.data.config.BookLibraryJson
import app.noveltts.data.config.BookRolesRepository
import app.noveltts.domain.BookRoleProfile
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.ConfirmDialog
import app.noveltts.ui.common.EmptyState
import app.noveltts.ui.common.InsetDivider
import app.noveltts.ui.common.InsetGroupedSection
import app.noveltts.ui.common.SearchField
import app.noveltts.ui.common.WideContentContainer
import app.noveltts.ui.theme.Accent
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted
import kotlinx.coroutines.launch

/**
 * 独立防误触忽略池推送页：
 * - 搜索与手动添加严格分离；整行点击不触发删除，仅行尾显式「移出」生效并支持就地撤销；
 * - 手动添加执行完整空白/控制字符/60 字/重复/现有人物冲突/1000 条上限校验，命中待确认时同事务移出。
 */
@Composable
internal fun IgnoredNamesPage(
    profile: BookRoleProfile,
    state: MainUiState,
    viewModel: MainViewModel,
) {
    val scope = rememberCoroutineScope()
    val editable = state.booksLoadError == null && !state.bookBusy
    var newName by rememberSaveable(profile.id) { mutableStateOf("") }
    var query by rememberSaveable(profile.id) { mutableStateOf("") }
    var notice by remember(profile.id) { mutableStateOf<String?>(null) }
    var addError by remember(profile.id) { mutableStateOf<String?>(null) }
    var undoRemovedName by remember(profile.id) { mutableStateOf<String?>(null) }
    var confirmClear by remember(profile.id) { mutableStateOf(false) }

    val trimmedNew = newName.trim()
    val liveError = if (newName.isBlank()) null else BookRolesRepository.validateManualIgnoredName(newName, profile)
    val hitsCandidate = trimmedNew.isNotEmpty() && profile.candidates.any { it.name == trimmedNew }
    val isFull = profile.ignoredNames.size >= BookLibraryJson.MAX_IGNORED_NAMES

    val filtered = remember(profile.ignoredNames, query) {
        val needle = query.trim()
        if (needle.isEmpty()) profile.ignoredNames
        else profile.ignoredNames.filter { it.contains(needle, ignoreCase = true) }
    }

    WideContentContainer(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "add-section") {
                InsetGroupedSection(
                    title = "手动加入忽略池（${profile.name}）",
                    footnote = "忽略池中的称呼不会再次进入待确认或自动加入人物；不影响已绑定人物，移出后仅允许重新发现。",
                    contentPadding = PaddingValues(16.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = newName,
                            onValueChange = {
                                newName = it
                                addError = null
                            },
                            label = { Text("输入要忽略的称呼") },
                            placeholder = { Text("例如：众人、旁人、店小二") },
                            singleLine = true,
                            enabled = editable && !isFull,
                            isError = liveError != null || addError != null,
                            supportingText = {
                                val msg = when {
                                    isFull -> "已达 ${BookLibraryJson.MAX_IGNORED_NAMES} 条上限，请先清理后再添加。"
                                    addError != null -> addError
                                    liveError != null -> liveError
                                    hitsCandidate -> "「$trimmedNew」当前在待确认中，添加后将同时从候选移出。"
                                    else -> "最多 60 字；拒绝控制字符、重复项及与现有人物或别名冲突的名称。"
                                }
                                if (msg != null) Text(msg)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        val res = viewModel.addIgnoredBookName(profile, newName)
                                        res.fold(
                                            onSuccess = { removedCandidate ->
                                                notice = if (removedCandidate) {
                                                    "已将「$trimmedNew」加入忽略池，并从待确认候选中移出"
                                                } else {
                                                    "已将「$trimmedNew」加入忽略池"
                                                }
                                                newName = ""
                                                addError = null
                                                undoRemovedName = null
                                            },
                                            onFailure = { err ->
                                                addError = err.message ?: "添加失败"
                                            },
                                        )
                                    }
                                },
                                enabled = editable && !isFull && trimmedNew.isNotEmpty() && liveError == null,
                            ) {
                                Text("加入忽略池")
                            }
                        }
                    }
                }
            }

            undoRemovedName?.let { removed ->
                item(key = "undo-banner") {
                    InsetGroupedSection(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "已从「${profile.name}」移出「$removed」",
                                style = MaterialTheme.typography.bodySmall,
                                color = Ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        viewModel.addIgnoredBookName(profile, removed)
                                        undoRemovedName = null
                                    }
                                },
                                enabled = editable,
                            ) { Text("撤销") }
                        }
                    }
                }
            }

            notice?.let { message ->
                item(key = "notice") {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = Accent,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }

            item(key = "search-header") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "已忽略 ${profile.ignoredNames.size} / ${BookLibraryJson.MAX_IGNORED_NAMES}",
                            style = MaterialTheme.typography.labelMedium,
                            color = Muted,
                            modifier = Modifier.weight(1f).padding(start = 4.dp),
                        )
                        if (profile.ignoredNames.isNotEmpty()) {
                            TextButton(
                                onClick = { confirmClear = true },
                                enabled = editable,
                            ) {
                                Text("清空全部", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                    if (profile.ignoredNames.isNotEmpty()) {
                        SearchField(query, { query = it }, "搜索已忽略称呼")
                    }
                }
            }

            if (profile.ignoredNames.isEmpty()) {
                item(key = "empty") {
                    EmptyState("「${profile.name}」当前没有忽略称呼。")
                }
            } else if (filtered.isEmpty()) {
                item(key = "no-match") {
                    EmptyState(
                        message = "没有匹配的忽略称呼",
                        actionLabel = "清空搜索",
                        onAction = { query = "" },
                    )
                }
            } else {
                item(key = "list-container") {
                    InsetGroupedSection {
                        filtered.forEachIndexed { index, name ->
                            if (index > 0) InsetDivider(startIndent = 16.dp)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = Ink,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = {
                                        undoRemovedName = name
                                        notice = null
                                        viewModel.removeIgnoredBookName(profile, name)
                                    },
                                    enabled = editable,
                                    modifier = Modifier.semantics {
                                        contentDescription = "从「${profile.name}」忽略池移出「$name」"
                                    },
                                ) {
                                    Text("移出")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmClear) {
        ConfirmDialog(
            title = "清空「${profile.name}」忽略池？",
            message = "将清空「${profile.name}」的全部 ${profile.ignoredNames.size} 个忽略称呼（不受当前搜索词影响）。移出后允许再次发现，不会直接创建人物。",
            confirmLabel = "清空全部",
            dangerous = true,
            onConfirm = {
                confirmClear = false
                undoRemovedName = null
                notice = "已清空「${profile.name}」忽略池"
                viewModel.resetIgnoredBookNames(profile)
            },
            onDismiss = { confirmClear = false },
        )
    }
}
