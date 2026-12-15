package app.noveltts.ui.theme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

import app.noveltts.ui.common.InsetDivider

/** Shared by settings and the toolbar; labels wrap at large font sizes. */
@Composable
fun ThemeModeSelector(selected: ThemeMode, onSelect: (ThemeMode) -> Unit) {
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        ThemeMode.entries.forEachIndexed { index, mode ->
            if (index > 0) InsetDivider(startIndent = 52.dp)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    .selectable(selected == mode, role = Role.RadioButton, onClick = { onSelect(mode) })
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RadioButton(selected == mode, onClick = null)
                Text(mode.label, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}
