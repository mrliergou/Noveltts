package app.noveltts.ui.rules

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.dp
import app.noveltts.domain.RuleGroup
import app.noveltts.ui.common.AppIcon
import app.noveltts.ui.common.AppIconGlyph
import app.noveltts.ui.theme.Ink
import app.noveltts.ui.theme.Muted

/**
 * 分组头：折叠箭头、组名 + 条数、启用开关、溢出菜单（重命名 / 删除）。
 * 拖拽经过时整行高亮，onBounds 把窗口坐标交给拖拽协调器用来判定落点。
 */
@Composable
internal fun RuleGroupHeader(
    group: RuleGroup,
    count: Int,
    enabledCount: Int = count,
    sourceLabel: String = "",
    compact: Boolean = false,
    expanded: Boolean,
    highlighted: Boolean,
    editable: Boolean,
    canDelete: Boolean,
    onToggleExpand: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onEnableAll: (() -> Unit)? = null,
    onDisableAll: (() -> Unit)? = null,
    onBounds: ((Rect) -> Unit)? = null,
    onBoundsRemoved: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    DisposableEffect(group.id) { onDispose { onBoundsRemoved() } }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (highlighted) colors.primary.copy(alpha = 0.14f) else if (compact) colors.surfaceContainerHigh else colors.surfaceVariant,
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { coordinates -> onBounds?.invoke(coordinates.boundsInWindow()) }
            .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
            .clickable(onClickLabel = if (expanded) "收起分组" else "展开分组", onClick = onToggleExpand),
    ) {
        Row(
            modifier = Modifier.heightIn(min = 64.dp).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppIconGlyph(
                icon = if (expanded) AppIcon.CHEVRON_DOWN else AppIcon.CHEVRON_RIGHT,
                size = 20.dp,
                tint = Muted,
            )
            Spacer(Modifier.width(8.dp))
            if (!compact) {
                AppIconGlyph(AppIcon.FOLDER, size = 18.dp, tint = Muted)
                Spacer(Modifier.width(6.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = group.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                Text(if (group.enabled) "$count 条 · 启用 $enabledCount 条" else "$count 条 · 整组已停用",
                    style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.labelSmall, color = Muted)
                if (sourceLabel.isNotEmpty()) Text(sourceLabel, style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.labelSmall,
                    color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Switch(
                checked = group.enabled,
                onCheckedChange = onToggleEnabled,
                enabled = editable,
                modifier = Modifier.semantics { contentDescription = "启用分组 ${group.name}" },
            )
            GroupOverflowMenu(groupName = group.name, editable = editable, canDelete = canDelete, onRename = onRename, onDelete = onDelete,
                onEnableAll = onEnableAll, onDisableAll = onDisableAll)
        }
    }
}

@Composable
private fun GroupOverflowMenu(
    groupName: String,
    editable: Boolean,
    canDelete: Boolean,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onEnableAll: (() -> Unit)?,
    onDisableAll: (() -> Unit)?,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, enabled = editable) {
            AppIconGlyph(AppIcon.MORE, size = 20.dp, contentDescription = "${groupName}分组菜单")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (onEnableAll != null) DropdownMenuItem(text = { Text("启用组内全部规则") },
                onClick = { expanded = false; onEnableAll() })
            if (onDisableAll != null) DropdownMenuItem(text = { Text("停用组内全部规则") },
                onClick = { expanded = false; onDisableAll() })
            DropdownMenuItem(
                leadingIcon = { AppIconGlyph(AppIcon.EDIT, size = 18.dp) },
                text = { Text("重命名") },
                onClick = {
                    expanded = false
                    onRename()
                },
            )
            DropdownMenuItem(
                leadingIcon = { AppIconGlyph(AppIcon.DELETE, size = 18.dp) },
                text = { Text(if (canDelete) "删除分组" else "默认分组不可删除") },
                enabled = canDelete,
                onClick = {
                    expanded = false
                    onDelete()
                },
            )
        }
    }
}

/** 新建 / 重命名分组的单输入弹窗。 */
@Composable
internal fun RuleGroupDialog(
    title: String,
    initialName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = title, fontWeight = FontWeight.SemiBold, color = Ink) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(40) },
                label = { Text("分组名称") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = { onConfirm(name.trim()) },
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
