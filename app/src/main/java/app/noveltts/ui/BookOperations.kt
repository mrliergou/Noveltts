package app.noveltts.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.noveltts.data.config.BookRolesRepository
import app.noveltts.domain.BookRoleProfile
import app.noveltts.domain.BookCharacter
import app.noveltts.data.config.RuleDrafts
import app.noveltts.data.config.RulesRepository
import app.noveltts.data.settings.SettingsStore
import app.noveltts.data.voicepack.VoiceRegistry
import java.util.UUID

internal class BookOperations(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val _uiState: UiStateAccess<BooksUiState>,
    private val preferences: android.content.SharedPreferences,
    private val rulesRepository: RulesRepository,
    private val bookRepository: BookRolesRepository,
    private val registry: VoiceRegistry,
    private val settings: SettingsStore,
    private val refreshBooks: () -> Unit,
    private val transaction: ConfigurationTransaction,
) {
    private fun transactionalConfiguration(action: () -> Unit) = transaction.run(action)
    fun prepareGlobalRole(book: BookRoleProfile, character: BookCharacter) {
        if (_uiState.value.rolesLoadError != null || _uiState.value.bookBusy) return
        _uiState.update { it.copy(bookBusy = true, bookOperationError = null) }
        scope.launch(Dispatchers.IO) {
            val result = runCatching {
                rulesRepository.withConfigurationLock {
                    check(!preferences.contains("roleDraft")) { "请先保存或放弃现有全局角色草稿，再加入本书人物" }
                    val current = bookRepository.load().books.firstOrNull { it.id == book.id }
                    check(current?.revision == book.revision) { "本书人物已变化，请刷新后重试" }
                    val roles = rulesRepository.loadRoles()
                    val draft = book.globalRoleDraft(character.id)
                    check(roles.items.none { it.id == draft.id }) { "该人物已加入全局，请在全局角色中编辑" }
                    preferences.edit().putString("roleDraft", RuleDrafts.encodeRole(draft, roles.groups, "", emptyMap()))
                        .putString("roleDraftGroup", "").apply()
                }
            }
            val showGlobal = result.isSuccess || preferences.contains("roleDraft")
            _uiState.update { it.copy(bookBusy = false, globalRolesTab = showGlobal,
                bookOperationError = result.exceptionOrNull()?.message,
                statusMessage = result.exceptionOrNull()?.message
                    ?: "已复制为全局草稿，请确认声音后保存；本书人物保持独立") }
        }
    }

    private fun changeBooks(operationId: String, action: () -> Unit) {
        if (_uiState.value.bookBusy) return
        _uiState.update { it.copy(bookBusy = true, bookOperationId = operationId, bookOperationError = null) }
        scope.launch(Dispatchers.IO) {
            val result = runCatching { action(); refreshBooks() }
            _uiState.update { it.copy(bookBusy = false, bookOperationError = result.exceptionOrNull()?.message,
                statusMessage = result.exceptionOrNull()?.message ?: "书籍角色已保存，对下一次新朗读生效") }
        }
    }

    private fun usableBookVoices() = registry.voices(settings.hasLicense(), settings.localTtsEnginePackage)
        .filter { it.usable }.mapTo(HashSet()) { it.systemName }

    fun createBook(operationId: String, book: BookRoleProfile) = changeBooks(operationId) {
        bookRepository.create(book, select = true)
    }

    fun selectBook(id: String, expectedRevision: String) = changeBooks(UUID.randomUUID().toString()) {
        rulesRepository.withConfigurationLock { bookRepository.select(id, expectedRevision, usableBookVoices()) }
    }

    fun updateBook(operationId: String, expected: BookRoleProfile, name: String, pool: List<String>) = changeBooks(operationId) {
        rulesRepository.withConfigurationLock { bookRepository.update(expected, name, pool, usableBookVoices()) }
    }

    fun saveBookCharacter(operationId: String, expected: BookRoleProfile, character: BookCharacter) = changeBooks(operationId) {
        rulesRepository.withConfigurationLock { bookRepository.saveCharacter(expected, character, usableBookVoices()) }
    }

    fun deleteBook(operationId: String, expected: BookRoleProfile) = changeBooks(operationId) { bookRepository.delete(expected) }

    fun setBookDiscovery(expected: BookRoleProfile, enabled: Boolean) = changeBooks(UUID.randomUUID().toString()) {
        bookRepository.setDiscovery(expected, enabled)
    }

    fun setBookAutoAdopt(expected: BookRoleProfile, enabled: Boolean) = changeBooks(UUID.randomUUID().toString()) {
        bookRepository.setAutoAdopt(expected, enabled)
    }

    fun reassignBookPoolCharacters(expected: BookRoleProfile) = changeBooks(UUID.randomUUID().toString()) {
        rulesRepository.withConfigurationLock { bookRepository.reassignPoolCharacters(expected, usableBookVoices()) }
    }

    fun ignoreBookCandidate(expected: BookRoleProfile, name: String) = changeBooks(UUID.randomUUID().toString()) {
        bookRepository.ignoreCandidate(expected, name)
    }

    fun resetIgnoredBookNames(expected: BookRoleProfile) = changeBooks(UUID.randomUUID().toString()) {
        bookRepository.resetIgnored(expected)
    }

    fun deleteBookCharacter(operationId: String, expected: BookRoleProfile, id: String) = changeBooks(operationId) {
        bookRepository.deleteCharacter(expected, id)
    }

    fun mergeBookCharacters(operationId: String, expected: BookRoleProfile, source: String, target: String) = changeBooks(operationId) {
        bookRepository.mergeCharacters(expected, source, target)
    }

    suspend fun bookRecoveryPreview(): Result<Pair<String, Int>> = withContext(Dispatchers.IO) { runCatching {
        rulesRepository.withConfigurationLock {
            val fingerprint = bookRepository.recoveryFingerprint()
            val backup = bookRepository.readBackup()
            fingerprint to backup.books.size
        }
    } }

    fun recoverBooks(operationId: String, fingerprint: String) = changeBooks(operationId) {
        transactionalConfiguration { bookRepository.recoverBackup(fingerprint) }
    }

}
