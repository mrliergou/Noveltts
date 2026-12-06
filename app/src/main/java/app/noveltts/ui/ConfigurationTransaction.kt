package app.noveltts.ui

import android.app.Application
import app.noveltts.data.config.BookRolesRepository
import app.noveltts.data.config.RulesRepository
import app.noveltts.data.settings.SettingsStore
import java.io.File

internal class ConfigurationTransaction(
    private val application: Application,
    private val rulesRepository: RulesRepository,
    private val bookRepository: BookRolesRepository,
    private val voiceOverrides: app.noveltts.data.voicepack.VoiceOverrides,
    private val settings: SettingsStore,
) {
    fun run(apply: () -> Unit) = rulesRepository.withConfigurationLock {
        settings.flush()
        val settingsBefore = settings.snapshot()
        val credentialsBefore = settings.credentialSnapshot()
        val restoreApp = application
        val shared = File(restoreApp.applicationInfo.dataDir, "shared_prefs")
        app.noveltts.data.backup.ConfigurationRecovery.transaction(restoreApp).run(
            rulesRepository.transactionFiles() + bookRepository.files() + voiceOverrides.files() +
                app.noveltts.data.online.OnlineServiceStore(restoreApp).files() + listOf(File(shared, "noveltts.xml"), File(shared, "noveltts.xml.bak"),
                File(shared, "noveltts.secrets.xml"), File(shared, "noveltts.secrets.xml.bak")),
            rollbackMemory = { settings.commitValues(settingsBefore, replace = true); settings.restoreCredentialSnapshot(credentialsBefore) },
            apply = apply)
    }
}
