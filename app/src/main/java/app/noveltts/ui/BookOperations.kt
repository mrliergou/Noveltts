package app.noveltts.ui

import android.content.SharedPreferences
import app.noveltts.data.config.BookRolesRepository
import app.noveltts.data.config.RuleDrafts
import app.noveltts.data.config.RulesRepository
import app.noveltts.data.settings.SettingsStore
import app.noveltts.data.voicepack.VoiceRegistry
import app.noveltts.domain.BookCharacter
import app.noveltts.domain.BookRoleProfile
import app.noveltts.domain.CueProfiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class BookOperations(
    private val scope: CoroutineScope,
    private val _uiState: MutableStateFlow<MainUiState>,
    private val preferences: SharedPreferences,
    private val rulesRepository: RulesRepository,
    private val bookRepository: BookRolesRepository,
    private val registry: VoiceRegistry,
    private val settings: SettingsStore,
    private val refreshBooks: () -> Unit,
    private val transaction: ConfigurationTransaction,
) {
    private fun usableBookVoices() = registry.voices(settings.hasLicense())
        .filter { it.usable }.associate { it.systemName to it.gender }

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
            _uiState.update {
                it.copy(
                    bookBusy = false,
                    rolesTab = if (showGlobal) RolesSubTab.GLOBAL else it.rolesTab,
                    bookOperationError = result.exceptionOrNull()?.message,
                    statusMessage = result.exceptionOrNull()?.message
                        ?: "已复制为全局草稿，请确认音色后保存；本书人物保持独立",
                )
            }
        }
    }

    suspend fun runBookAction(action: () -> Unit): Result<Unit> {
        if (_uiState.value.bookBusy) return Result.failure(IllegalStateException("正在处理上一项书籍变更"))
        _uiState.update { it.copy(bookBusy = true, bookOperationError = null) }
        val result = withContext(Dispatchers.IO) { runCatching { action(); refreshBooks() } }
        _uiState.update {
            it.copy(
                bookBusy = false,
                bookOperationError = result.exceptionOrNull()?.message,
                statusMessage = result.exceptionOrNull()?.message ?: "书籍角色已保存，对下一次新朗读生效",
            )
        }
        return result
    }

    private fun launchBookAction(action: () -> Unit) {
        scope.launch { runBookAction(action) }
    }

    suspend fun createBook(book: BookRoleProfile): Result<Unit> = runBookAction {
        bookRepository.create(book, select = true)
    }

    suspend fun saveCues(expected: CueProfiles, updated: CueProfiles): Result<Unit> = runBookAction {
        bookRepository.saveCues(expected, updated)
    }

    fun selectBook(id: String, expectedRevision: String) = launchBookAction {
        rulesRepository.withConfigurationLock {
            val voices = usableBookVoices()
            bookRepository.select(id, expectedRevision, voices.keys, voices, rulesRepository.loadGenderHints())
        }
        // 切换配音规则时清空纯内存短时会话记忆，防止上一本书尾句说话人串场。
        app.noveltts.domain.DialogueSessionMemory.clearAll()
    }

    suspend fun updateBook(expected: BookRoleProfile, name: String, pool: List<String>): Result<Unit> = runBookAction {
        rulesRepository.withConfigurationLock {
            val voices = usableBookVoices()
            bookRepository.update(expected, name, pool, voices.keys, voices, rulesRepository.loadGenderHints())
        }
    }

    suspend fun saveBookCharacter(
        expected: BookRoleProfile,
        character: BookCharacter,
        resolvedCandidateName: String? = null,
    ): Result<Unit> = runBookAction {
        rulesRepository.withConfigurationLock {
            val voices = usableBookVoices()
            bookRepository.saveCharacter(expected, character, voices.keys, voices, requireAvailablePoolSelection = true,
                genderHints = rulesRepository.loadGenderHints(), resolvedCandidateName = resolvedCandidateName)
        }
    }

    suspend fun deleteBook(expected: BookRoleProfile): Result<Unit> = runBookAction {
        bookRepository.delete(expected)
    }

    fun setBookDiscovery(expected: BookRoleProfile, enabled: Boolean) = launchBookAction {
        bookRepository.setDiscovery(expected, enabled)
    }

    fun setBookAutoAdopt(expected: BookRoleProfile, enabled: Boolean) = launchBookAction {
        bookRepository.setAutoAdopt(expected, enabled)
    }

    fun reassignBookPoolCharacters(expected: BookRoleProfile) = launchBookAction {
        rulesRepository.withConfigurationLock {
            val voices = usableBookVoices()
            bookRepository.reassignPoolCharacters(expected, voices.keys, voices, rulesRepository.loadGenderHints())
        }
    }

    fun ignoreBookCandidate(expected: BookRoleProfile, name: String) = launchBookAction {
        bookRepository.ignoreCandidate(expected, name)
    }

    suspend fun addIgnoredBookName(expected: BookRoleProfile, rawName: String): Result<Boolean> {
        if (_uiState.value.bookBusy) return Result.failure(IllegalStateException("正在处理上一项规则变更"))
        _uiState.update { it.copy(bookBusy = true, bookOperationError = null) }
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val added = bookRepository.addIgnoredName(expected, rawName)
                refreshBooks()
                added.removedCandidate
            }
        }
        _uiState.update {
            val cleaned = rawName.trim()
            val msg = result.fold(
                onSuccess = { removedCandidate ->
                    if (removedCandidate) "已将「$cleaned」加入忽略池，并从待确认中移出"
                    else "已将「$cleaned」加入忽略池"
                },
                onFailure = { err -> err.message ?: "添加忽略称呼失败" },
            )
            it.copy(
                bookBusy = false,
                bookOperationError = result.exceptionOrNull()?.message,
                statusMessage = msg,
            )
        }
        return result
    }

    fun removeIgnoredBookName(expected: BookRoleProfile, name: String) = launchBookAction {
        bookRepository.removeIgnoredName(expected, name)
    }

    fun resetIgnoredBookNames(expected: BookRoleProfile) = launchBookAction {
        bookRepository.resetIgnored(expected)
    }

    suspend fun deleteBookCharacter(expected: BookRoleProfile, id: String): Result<Unit> = runBookAction {
        bookRepository.deleteCharacter(expected, id)
    }

    suspend fun mergeBookCharacters(expected: BookRoleProfile, source: String, target: String): Result<Unit> = runBookAction {
        bookRepository.mergeCharacters(expected, source, target)
    }

    suspend fun bookRecoveryPreview(): Result<Pair<String, Int>> = withContext(Dispatchers.IO) {
        runCatching {
            rulesRepository.withConfigurationLock {
                bookRepository.recoveryFingerprint() to bookRepository.readBackup().books.size
            }
        }
    }

    suspend fun recoverBooks(fingerprint: String): Result<Unit> = runBookAction {
        transaction.run { bookRepository.recoverBackup(fingerprint) }
    }
}
