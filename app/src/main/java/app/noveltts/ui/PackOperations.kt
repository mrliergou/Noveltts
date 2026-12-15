package app.noveltts.ui

import android.app.Application
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.noveltts.data.config.BookRolesRepository
import app.noveltts.data.config.ReadingProfiles
import app.noveltts.data.config.RulesRepository
import app.noveltts.data.config.RulesStoreException
import app.noveltts.data.settings.SettingsStore
import app.noveltts.data.voicepack.CatalogEntry
import app.noveltts.data.voicepack.PackUpdateCancelled
import app.noveltts.data.voicepack.VoicePack
import app.noveltts.data.voicepack.VoicePackCatalog
import app.noveltts.data.voicepack.VoicePackEvents
import app.noveltts.data.voicepack.VoicePackStore
import app.noveltts.domain.RuleSet
import java.io.File

data class PackImportResult(val id: String, val revision: String, val installedAt: Long) {
    fun matches(pack: VoicePack): Boolean =
        pack.id == id && pack.contentRevision == revision && pack.installedAt == installedAt
}

/** 商店按最新安装时间排序。覆盖导入只更新旧位置的内容，新包继续排在前面。 */
internal fun List<VoicePack>.keepingPackOrder(previous: List<VoicePack>): List<VoicePack> {
    if (previous.isEmpty() || isEmpty()) return this
    val byId = associateBy { it.id }
    val existing = previous.mapTo(HashSet()) { it.id }
    return filterNot { it.id in existing } + previous.mapNotNull { byId[it.id] }
}

internal class PackOperations(
    private val application: Application,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val _uiState: MutableStateFlow<MainUiState>,
    private val preferences: android.content.SharedPreferences,
    private val rulesRepository: RulesRepository,
    private val bookRepository: BookRolesRepository,
    private val packStore: VoicePackStore,
    private val settings: SettingsStore,
    private val refreshVoices: () -> Unit,
) {
    private class PackDecision { val ready = java.util.concurrent.CountDownLatch(1); @Volatile var accepted = false }
    private val packDecision = java.util.concurrent.atomic.AtomicReference<PackDecision?>(null)
    fun close() { packDecision.getAndSet(null)?.ready?.countDown() }
    fun importPack(uri: Uri) {
        if (_uiState.value.packBusyId != null) {
            _uiState.update { it.copy(packStatus = "正在处理另一个语音包，请完成后重新导入") }
            return
        }
        val resolver = application.contentResolver
        updatePackBusy(PACK_BUSY_IMPORT, "正在导入语音包…")
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    resolver.openInputStream(uri)?.use { stream ->
                        packStore.install(stream, expectedSha256 = null, sourceUrl = null, approveUpdate = ::approvePackUpdate)
                    } ?: throw IllegalArgumentException("无法读取所选文件")
                }
            }
            finishPackOperation(
                result = result,
                success = { pack ->
                    installedPackSummary(pack)
                },
                failure = { error -> "导入失败：${error.message ?: "语音包文件无效或读取失败"}" },
            )
        }
    }

    fun refreshCatalog() {
        if (_uiState.value.packBusyId != null) return
        val url = _uiState.value.catalogUrl.trim()
        if (url.isEmpty()) {
            _uiState.update { it.copy(packStatus = "请先填写在线目录地址", lastPackImport = null) }
            return
        }
        updatePackBusy(PACK_BUSY_CATALOG, "正在刷新在线目录…")
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { VoicePackCatalog.fetch(url) } }
            result.onSuccess { entries ->
                _uiState.update {
                    it.copy(
                        catalog = entries,
                        packBusyId = null,
                        packProgress = -1,
                        packStatus = if (entries.isEmpty()) "目录里暂时没有语音包" else "目录中有 ${entries.size} 个语音包",
                    )
                }
            }.onFailure { error ->
                _uiState.update {
                    it.copy(
                        packBusyId = null,
                        packProgress = -1,
                        packStatus = "目录获取失败：${error.message ?: "请检查目录地址与网络"}",
                    )
                }
            }
        }
    }

    fun downloadPack(entry: CatalogEntry) {
        if (_uiState.value.packBusyId != null) return
        val app = application
        updatePackBusy(entry.id, "正在下载「${entry.name}」…")
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val temp = File(app.cacheDir, "voicepack-${entry.id}.zip")
                    VoicePackCatalog.download(entry, temp) { received, total ->
                        val percent = if (total > 0) (received * 100 / total).toInt() else -1
                        _uiState.update { it.copy(packProgress = percent) }
                    }
                    try {
                        temp.inputStream().use { stream ->
                            packStore.install(stream, expectedSha256 = entry.sha256, sourceUrl = entry.url, approveUpdate = ::approvePackUpdate)
                        }
                    } finally {
                        temp.delete()
                    }
                }
            }
            finishPackOperation(
                result = result,
                success = ::installedPackSummary,
                failure = { error -> "下载失败：${error.message ?: "请检查网络与存储空间"}" },
            )
        }
    }

    fun installPackFromUrl(url: String) {
        val normalized = url.trim()
        val busy = _uiState.value.packBusyId
        if (normalized.isEmpty() || busy != null) {
            _uiState.update { it.copy(packStatus = if (busy != null) "正在处理另一个语音包，请完成后重新安装" else "语音包地址为空") }
            return
        }
        val app = application
        updatePackBusy(normalized, "正在下载语音包…")
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val temp = File(app.cacheDir, "voicepack-direct.zip")
                    VoicePackCatalog.download(
                        CatalogEntry(id = "direct", name = normalized.substringAfterLast('/'), url = normalized),
                        temp,
                    ) { received, total ->
                        val percent = if (total > 0) (received * 100 / total).toInt() else -1
                        _uiState.update { it.copy(packProgress = percent) }
                    }
                    try {
                        temp.inputStream().use { stream ->
                            packStore.install(stream, expectedSha256 = null, sourceUrl = normalized, approveUpdate = ::approvePackUpdate)
                        }
                    } finally {
                        temp.delete()
                    }
                }
            }
            finishPackOperation(
                result = result,
                success = ::installedPackSummary,
                failure = { error -> "安装失败：${error.message ?: "请检查地址、网络与存储空间"}" },
            )
        }
    }

    private fun approvePackUpdate(candidate: VoicePack, previous: VoicePack): Boolean {
        val preview = rulesRepository.withConfigurationLock {
            PackUpdatePreview.from(
                candidate, previous,
                roles = runCatching { rulesRepository.loadRoles() }.getOrNull()?.items,
                books = runCatching { bookRepository.load() }.getOrNull(),
                profiles = runCatching { ReadingProfiles.decode(preferences.getString(ReadingProfiles.KEY, null)) }.getOrNull(),
                defaults = listOf(settings.narratorVoice, settings.dialogueVoice, settings.systemVoice),
            )
        }
        val decision = PackDecision()
        check(packDecision.compareAndSet(null, decision)) { "已有等待确认的语音包更新" }
        _uiState.update { it.copy(pendingPackUpdate = preview) }
        return try {
            check(decision.ready.await(5, java.util.concurrent.TimeUnit.MINUTES)) { "更新确认已超时，请重新导入" }
            decision.accepted
        }
        finally { packDecision.compareAndSet(decision, null); _uiState.update { it.copy(pendingPackUpdate = null) } }
    }

    fun confirmPackUpdate(accepted: Boolean) {
        packDecision.get()?.let { it.accepted = accepted; it.ready.countDown() }
    }

    fun removePack(pack: VoicePack) {
        scope.launch {
            val removed = withContext(Dispatchers.IO) { packStore.delete(pack.id) }
            if (removed) {
                VoicePackEvents.notifyChanged(application)
                refreshVoices()
            }
            _uiState.update {
                it.copy(packStatus = if (removed) "已删除「${pack.name}」" else "删除失败：${pack.name}", lastPackImport = null)
            }
        }
    }

    private fun installedPackSummary(pack: VoicePack): String =
        "已导入「${pack.name}」，正在检查音色…"

    private fun finishPackOperation(
        result: Result<VoicePack>,
        success: (VoicePack) -> String,
        failure: (Throwable) -> String,
    ) {
        val status = result.fold(success) { error ->
            if (error is PackUpdateCancelled) error.message.orEmpty()
            else {
                Log.w(TAG, "pack operation failed", error)
                failure(error)
            }
        }
        _uiState.update {
            it.copy(
                packBusyId = null,
                packProgress = -1,
                packStatus = status,
                lastPackImport = result.getOrNull()?.let { pack ->
                    PackImportResult(pack.id, pack.contentRevision, pack.installedAt)
                },
            )
        }
        result.onSuccess {
            VoicePackEvents.notifyChanged(application)
            refreshVoices()
        }
    }

    private fun updatePackBusy(id: String, status: String) {
        _uiState.update { it.copy(packBusyId = id, packProgress = -1, packStatus = status, lastPackImport = null) }
    }

    private companion object {
        const val TAG = "PackOperations"
        const val PACK_BUSY_CATALOG = "catalog"
    }
}
