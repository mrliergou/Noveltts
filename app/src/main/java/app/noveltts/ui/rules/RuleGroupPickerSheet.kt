package app.noveltts.ui.rules

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.noveltts.domain.RuleGroup
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.common.AppModalBottomSheet
import app.noveltts.ui.common.EmptyState
import app.noveltts.ui.common.SearchField
import app.noveltts.ui.theme.Muted

/** Long group lists share one searchable picker for filtering and moving replacement rules. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RuleGroupPickerSheet(
    title: String,
    groups: List<RuleGroup>,
    selectedGroupId: String?,
    counts: Map<String, Int> = emptyMap(),
    sources: Map<String, String> = emptyMap(),
    allowAll: Boolean = false,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val needle = query.trim()
    val visible = remember(groups, sources, needle) {
        groups.filter { it.name.contains(needle, true) || sources[it.id].orEmpty().contains(needle, true) }
    }
    val focus = LocalFocusManager.current
    val listState = rememberLazyListState()
    LaunchedEffect(needle) { listState.scrollToItem(0) }
    AppModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.85f).padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("取消") }
            }
            SearchField(query, { query = it }, "搜索分组或来源", onSearch = { focus.clearFocus() })
            LazyColumn(state = listState, modifier = Modifier.weight(1f).padding(top = 8.dp)) {
                if (allowAll) item(key = "all-groups") {
                    GroupChoice("全部分组", "${counts.values.sum()} 条规则", selectedGroupId == null) { onSelect(null) }
                }
                if (visible.isEmpty()) item(key = "no-groups") {
                    EmptyState("没有找到分组", actionLabel = "清空搜索", onAction = { query = "" })
                }
                items(visible, key = { "group:${it.id}" }) { group ->
                    val detail = listOfNotNull(
                        counts[group.id]?.let { "$it 条规则" },
                        if (!group.enabled) "整组已停用" else null,
                        sources[group.id]?.takeIf(String::isNotBlank),
                    ).joinToString(" · ")
                    GroupChoice(group.name, detail, selectedGroupId == group.id) { onSelect(group.id) }
                }
            }
        }
    }
}

@Composable
private fun GroupChoice(title: String, detail: String, checked: Boolean, onClick: () -> Unit) {
    Surface(color = if (checked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().semantics { selected = checked }
            .clickable(role = Role.RadioButton, onClick = onClick)) {
        Row(Modifier.heightIn(min = 64.dp).padding(12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = Muted,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            if (checked) AppIconGlyph(AppIcon.CHECK, size = 22.dp)
        }
    }
}
