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
import app.noveltts.ui.MainUiState
import app.noveltts.ui.MainViewModel
import app.noveltts.ui.common.WideContentContainer
import app.noveltts.ui.log.LogPage

/** 设置页的二级页面；一级列表只负责入口与摘要。枚举名保持不变以兼容启动 Intent。 */
enum class SettingsDetailPage(val title: String) {
    READING("朗读与分段"),
    SYNTHESIS("合成与网络"),
    BACKGROUND_MUSIC("氛围与音效"),
    EXTERNAL_CALL("阅读器与 HTTP 转发"),
    DATA("备份与缓存"),
    INTEGRATION("系统语音与许可证"),
    APPEARANCE("外观与主题"),
    PROFILES("阅读方案"),
    LOGS("诊断日志"),
    ABOUT("关于与更新"),
}

/**
 * 设置：一级分组索引 + 二级推送详情页。
 * 页面与返回来源归应用外壳，详情不再叠加局部导航标题。
 */
@Composable
fun SettingsPage(
    state: MainUiState,
    viewModel: MainViewModel,
    onOpenSystemSpeechSettings: () -> Unit,
    page: SettingsDetailPage? = null,
) {
    if (page == null) {
        SettingsIndexPage(state = state, onOpen = viewModel::openSettingsDetail)
        return
    }
    if (page == SettingsDetailPage.LOGS) {
        LogPage(
            verbosity = state.logVerbosity,
            capacity = state.logDiskMiB,
            onVerbosityChange = viewModel::setLogVerbosity,
            onCapacityChange = viewModel::setLogDiskMiB,
        )
        return
    }
    WideContentContainer(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            when (page) {
                SettingsDetailPage.READING -> ReadingBehaviorSettings(state, viewModel)
                SettingsDetailPage.SYNTHESIS -> SynthesisNetworkSettings(state, viewModel)
                SettingsDetailPage.BACKGROUND_MUSIC -> AmbienceSettings(state, viewModel)
                SettingsDetailPage.EXTERNAL_CALL -> ExternalCallSettings(state, viewModel)
                SettingsDetailPage.DATA -> DataManagementSettings(state, viewModel)
                SettingsDetailPage.INTEGRATION ->
                    SystemIntegrationSettings(state, viewModel, onOpenSystemSpeechSettings)
                SettingsDetailPage.APPEARANCE -> AppearanceSettings(state, viewModel)
                SettingsDetailPage.PROFILES -> ReadingProfilesSection(state, viewModel)
                SettingsDetailPage.ABOUT -> AboutAndUpdateSettings(state, viewModel)
                SettingsDetailPage.LOGS -> Unit
            }
        }
    }
}
