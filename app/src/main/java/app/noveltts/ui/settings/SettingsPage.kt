package app.noveltts.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.noveltts.ui.SettingsUiState
import app.noveltts.ui.MainViewModel

/** 设置页的二级页面；一级列表只负责入口与摘要。 */
enum class SettingsDetailPage(val title: String) {
    READING("朗读与分段"),
    SYNTHESIS("合成与网络"),
    BACKGROUND_MUSIC("背景音乐"),
    EXTERNAL_CALL("阅读器与 HTTP"),
    DATA("备份与数据"),
    INTEGRATION("许可证与系统语音"),
    APPEARANCE("外观"),
    PROFILES("阅读方案"),
    EXPERIMENTS("实验功能"),
}

/**
 * 设置：一级入口列表 + 二级详情页。
 *
 * 页面与返回来源归应用外壳，详情不再叠加一套局部导航标题。
 */
@Composable
fun SettingsPage(
    state: SettingsUiState,
    viewModel: MainViewModel,
    onOpenSystemSpeechSettings: () -> Unit,
    page: SettingsDetailPage? = null,
) {
    if (page == null) {
        SettingsIndexPage(state = state, onOpenServices = viewModel::openOnlineServices, onOpen = viewModel::openSettingsDetail)
        return
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (page) {
            SettingsDetailPage.READING -> ReadingBehaviorSettings(state, viewModel)
            SettingsDetailPage.SYNTHESIS -> SynthesisNetworkSettings(state, viewModel)
            SettingsDetailPage.BACKGROUND_MUSIC -> BackgroundMusicSettings(state, viewModel)
            SettingsDetailPage.EXTERNAL_CALL -> ExternalCallSettings(state, viewModel)
            SettingsDetailPage.DATA -> DataManagementSettings(state, viewModel)
            SettingsDetailPage.INTEGRATION ->
                SystemIntegrationSettings(state, viewModel, onOpenSystemSpeechSettings)
            SettingsDetailPage.APPEARANCE -> AppearanceSettings(state, viewModel)
            SettingsDetailPage.PROFILES -> ReadingProfilesSection(state, viewModel)
            SettingsDetailPage.EXPERIMENTS -> ExperimentalReadingSettings(state, viewModel)
        }
    }
}
