package app.noveltts.ui

import app.noveltts.ui.settings.SettingsDetailPage

/** A return destination contains navigation only, never a copy of configuration or playback. */
data class PageDestination(
    val section: AppSection,
    val settingsDetail: SettingsDetailPage? = null,
    val globalRolesTab: Boolean = false,
)

internal fun MainUiState.destination() = PageDestination(section, settingsDetail, globalRolesTab)

internal val MainUiState.isDetailPage: Boolean
    get() = settingsDetail != null || section == AppSection.REPLACEMENTS || navigationBackStack.isNotEmpty()

internal val MainUiState.canNavigateBack: Boolean
    get() = isDetailPage || section != AppSection.WORKBENCH

private fun MainUiState.atPage(page: PageDestination, backStack: List<PageDestination>) = copy(
    section = page.section,
    settingsDetail = page.settingsDetail,
    globalRolesTab = page.globalRolesTab,
    navigationBackStack = backStack,
)

internal fun MainUiState.selectRootPage(target: AppSection): MainUiState =
    atPage(PageDestination(target, globalRolesTab = globalRolesTab), emptyList())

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
    if (settingsDetail != null) return selectRootPage(AppSection.SETTINGS)
    return selectRootPage(AppSection.WORKBENCH)
}

/** Switching the two sound tabs keeps the caller of the sound-management page. */
internal fun MainUiState.switchSoundPage(target: AppSection): MainUiState {
    require(target == AppSection.PACKS || target == AppSection.ONLINE_SERVICES)
    return copy(section = target, settingsDetail = null)
}
