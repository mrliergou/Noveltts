package app.noveltts.ui

import app.noveltts.ui.settings.SettingsDetailPage

enum class OnlineEditor { SERVICE, VOICE }

/** A return destination contains navigation only, never a copy of configuration or playback. */
data class PageDestination(
    val section: AppSection,
    val settingsDetail: SettingsDetailPage? = null,
    val rolesTab: RolesSubTab = RolesSubTab.BOOK,
    val onlineEditor: OnlineEditor? = null,
    val voiceSourceDetailKey: String? = null,
    val voiceCheckFilter: String? = null,
    val managedSoundSource: String? = null,
    val roleDetail: RoleDetailPage? = null,
)

internal fun MainUiState.destination() = PageDestination(
    section = section,
    settingsDetail = settingsDetail,
    rolesTab = rolesTab,
    onlineEditor = onlineEditor,
    voiceSourceDetailKey = voiceSourceDetailKey,
    voiceCheckFilter = voiceCheckFilter,
    managedSoundSource = managedSoundSource,
    roleDetail = roleDetail,
)

internal val MainUiState.isDetailPage: Boolean
    get() = onlineEditor != null ||
        settingsDetail != null ||
        roleDetail != null ||
        voiceSourceDetailKey != null ||
        voiceCheckFilter != null ||
        managedSoundSource != null ||
        section == AppSection.REPLACEMENTS ||
        navigationBackStack.isNotEmpty()

internal val MainUiState.canNavigateBack: Boolean
    get() = isDetailPage || section != AppSection.WORKBENCH

private fun MainUiState.atPage(page: PageDestination, backStack: List<PageDestination>) = copy(
    section = page.section,
    settingsDetail = page.settingsDetail,
    rolesTab = page.rolesTab,
    onlineEditor = page.onlineEditor,
    voiceSourceDetailKey = page.voiceSourceDetailKey,
    voiceCheckFilter = page.voiceCheckFilter,
    managedSoundSource = page.managedSoundSource,
    roleDetail = page.roleDetail,
    navigationBackStack = backStack,
)

internal fun MainUiState.selectRootPage(target: AppSection): MainUiState =
    atPage(PageDestination(target, rolesTab = rolesTab), emptyList())

internal fun MainUiState.openPage(target: PageDestination): MainUiState {
    val current = destination()
    if (target == current) return this
    val existing = navigationBackStack.indexOfLast { it == target }
    val parents = if (existing >= 0) navigationBackStack.take(existing) else navigationBackStack + current
    return atPage(target, parents)
}

internal fun MainUiState.backToParent(): MainUiState {
    val parent = navigationBackStack.lastOrNull()
    if (parent != null) return atPage(parent, navigationBackStack.dropLast(1))
    if (roleDetail != null) return selectRootPage(AppSection.BOOKS)
    if (voiceSourceDetailKey != null) return selectRootPage(if (voiceSourceDetailKey.startsWith("pack:")) AppSection.PACKS else AppSection.ONLINE_SERVICES)
    if (settingsDetail != null) return selectRootPage(AppSection.SETTINGS)
    return selectRootPage(AppSection.WORKBENCH)
}

/** Switching the two sound tabs keeps the caller of the sound-management page. */
internal fun MainUiState.switchSoundPage(target: AppSection): MainUiState {
    require(target == AppSection.PACKS || target == AppSection.ONLINE_SERVICES)
    return copy(
        section = target,
        settingsDetail = null,
        onlineEditor = null,
        voiceSourceDetailKey = null,
        voiceCheckFilter = null,
        roleDetail = null,
    )
}
