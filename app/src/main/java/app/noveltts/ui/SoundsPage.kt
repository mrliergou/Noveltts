package app.noveltts.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import app.noveltts.ui.online.OnlineServicesState
import app.noveltts.ui.online.OnlineServicesViewModel
import app.noveltts.ui.online.ServiceEditorPage
import app.noveltts.ui.online.VoiceEditorPage
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.noveltts.data.voicepack.sourceKey
import app.noveltts.ui.common.InsetDivider
import app.noveltts.ui.common.InsetGroupedSection
import app.noveltts.ui.common.WideContentContainer
import app.noveltts.ui.online.OnlineServicesPage
import app.noveltts.ui.packs.SourceVoicesPage
import app.noveltts.ui.packs.PacksPage
import app.noveltts.ui.packs.VoiceCheckPanel
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.TextButton

internal fun AppSection.isSoundSection() = this == AppSection.PACKS || this == AppSection.ONLINE_SERVICES
internal fun soundSectionForSource(source: String) = if (source.startsWith("pack:")) AppSection.PACKS else AppSection.ONLINE_SERVICES

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SoundsPage(
    state: MainUiState,
    viewModel: MainViewModel,
    section: AppSection,
    onSelect: (AppSection) -> Unit,
    onInspectPack: (String) -> Unit,
    onImport: () -> Unit,
    services: OnlineServicesViewModel,
    online: OnlineServicesState,
) {
    when (state.onlineEditor) {
        OnlineEditor.SERVICE -> {
            online.draft?.let { ServiceEditorPage(it, online, services, state, viewModel) }
            return
        }
        OnlineEditor.VOICE -> {
            online.voiceDraft?.let { VoiceEditorPage(it, online, services, state, viewModel) }
            return
        }
        null -> Unit
    }
    val serviceVoiceRevisions = state.voices
        .asSequence()
        .filter { it.serviceId != null }
        .associate { it.serviceId!! to it.contentRevision }
    LaunchedEffect(serviceVoiceRevisions, section) {
        if (section != AppSection.ONLINE_SERVICES) return@LaunchedEffect
        val stored = online.services.associate { it.id to it.revision }
        if (stored != serviceVoiceRevisions && !online.busy) services.reload()
    }
    state.voiceSourceDetailKey?.let { source ->
        val pack = state.packs.firstOrNull { source == "pack:${it.id}" }
        val service = online.services.firstOrNull { source == "service:${it.id}" }
        state.voiceCheckFilter?.let { filter ->
            val allSourceVoices = state.voices.filter { it.sourceKey == source }
            val targets = when (filter) {
                "" -> allSourceVoices.filter { it.userEnabled }
                "all" -> allSourceVoices
                else -> allSourceVoices.filter { it.systemName == filter }
            }
            VoiceCheckPanel(
                voices = targets,
                check = viewModel::checkPackVoice,
                onFinish = viewModel::refreshVoices,
            )
            return
        }
        when {
            pack != null || service != null -> SourceVoicesPage(
                source = source,
                pack = pack,
                service = service,
                state = state,
                viewModel = viewModel,
                onEditVoice = { voice ->
                    if (service != null && !online.busy) {
                        services.editVoice(service, voice)
                        viewModel.openOnlineEditor(OnlineEditor.VOICE)
                    }
                },
                onOpenVoiceCheck = viewModel::openVoiceCheck,
            )
            online.loading && section == AppSection.ONLINE_SERVICES -> WideContentContainer(Modifier.fillMaxSize()) {
                Text("正在读取服务…", modifier = Modifier.padding(24.dp), style = MaterialTheme.typography.bodyMedium)
            }
            online.loadError != null && section == AppSection.ONLINE_SERVICES -> WideContentContainer(Modifier.fillMaxSize()) {
                Column(Modifier.padding(16.dp)) {
                    InsetGroupedSection(contentPadding = PaddingValues(16.dp)) {
                        Text(online.loadError, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = services::reload) { Text("重新读取") }
                    }
                }
            }
            else -> LaunchedEffect(source) { viewModel.navigateBack() }
        }
        return
    }

    val packCount = state.packs.size
    val serviceCount = online.services.size
    val tabs = listOf(
        Triple(AppSection.PACKS, "语音包", packCount),
        Triple(AppSection.ONLINE_SERVICES, "在线服务", serviceCount),
    )
    Column(Modifier.fillMaxSize()) {
        WideContentContainer {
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
        InsetDivider(startIndent = 0.dp)
        key(section) {
            if (section == AppSection.ONLINE_SERVICES) {
                OnlineServicesPage(
                    mainState = state,
                    state = online,
                    servicesViewModel = services,
                    onSettings = { service ->
                        services.edit(service)
                        viewModel.openOnlineEditor(OnlineEditor.SERVICE)
                    },
                    onOpenVoices = viewModel::openSourceVoices,
                )
            } else {
                PacksPage(
                    state = state,
                    viewModel = viewModel,
                    onImport = onImport,
                    onInspectPack = onInspectPack,
                )
            }
        }
    }
}
