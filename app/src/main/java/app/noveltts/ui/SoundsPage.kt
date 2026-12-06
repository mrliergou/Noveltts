package app.noveltts.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.noveltts.ui.online.OnlineServicesPage
import app.noveltts.ui.packs.PacksPage

internal fun AppSection.isSoundSection() = this == AppSection.PACKS || this == AppSection.ONLINE_SERVICES
internal fun soundSectionForSource(source: String) = if (source.startsWith("pack:")) AppSection.PACKS else AppSection.ONLINE_SERVICES

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SoundsPage(state: MainUiState, viewModel: MainViewModel, section: AppSection,
    onSelect: (AppSection) -> Unit, onImport: () -> Unit, source: String = "") {
    val packCount = state.packs.size
    val serviceCount = remember(state.voices) { state.voices.mapNotNull { it.serviceId }.distinct().size }
    val tabs = listOf(
        Triple(AppSection.PACKS, "语音包", packCount),
        Triple(AppSection.ONLINE_SERVICES, "在线服务", serviceCount),
    )
    Column(Modifier.fillMaxSize()) {
        Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                tabs.forEachIndexed { index, (target, label, count) ->
                    val selected = section == target
                    SegmentedButton(
                        selected = selected,
                        onClick = { onSelect(target) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = tabs.size),
                        colors = SegmentedButtonDefaults.colors(
                            activeContainerColor = MaterialTheme.colorScheme.primary,
                            activeContentColor = MaterialTheme.colorScheme.onPrimary,
                            inactiveContainerColor = MaterialTheme.colorScheme.surface,
                            inactiveContentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                        label = {
                            Text(
                                text = if (count > 0) "$label ($count)" else label,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            )
                        },
                    )
                }
            }
        }
        HorizontalDivider()
        key(section) {
            if (section == AppSection.ONLINE_SERVICES) OnlineServicesPage(state.toPacksUiState(), viewModel,
                initialServiceId = source.takeIf { it.startsWith("service:") }?.substringAfter(':'))
            else PacksPage(state.toPacksUiState(), viewModel, onImport, initialPackId = source.takeIf { it.startsWith("pack:") }?.substringAfter(':'))
        }
    }
}

/** Keep the calling editor composed so even an unconfirmed multi-selection survives this round trip. */
@Composable
internal fun SoundManagementDialog(source: String, state: MainUiState, viewModel: MainViewModel,
    onImport: () -> Unit, onDismiss: () -> Unit) {
    var section by rememberSaveable(source) { mutableStateOf(soundSectionForSource(source)) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("管理声音", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(vertical = 12.dp))
                    TextButton(onDismiss) { Text("返回选择") }
                }
                SoundsPage(state, viewModel, section, { section = it }, onImport, source)
            }
        }
    }
}
