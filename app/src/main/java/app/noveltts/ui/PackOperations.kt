package app.noveltts.ui

import android.app.Application
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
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

internal class PackOperations(
    private val application: Application,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val _uiState: UiStateAccess<PacksUiState>,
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
                failure = { error -> "导入失败：${error.message ?: error.javaClass.simpleName}" },
            )
        }
    }

    fun refreshCatalog() {
        val url = _uiState.value.catalogUrl.trim()
        if (url.isEmpty()) {
            _uiState.update { it.copy(packStatus = "请先填写在线目录地址") }
            return
        }
        updatePackBusy(PACK_BUSY_CATALOG, "正在拉取在线语音包目录…")
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { VoicePackCatalog.fetch(url) } }
            result.onSuccess { entries ->
                _uiState.update {
                    it.copy(
                        catalog = entries,
                        packBusyId = null,
                        packProgress = -1,
                        packStatus = if (entries.isEmpty()) "目录里暂时没有语音包" else "在线语音包 ${entries.size} 个",
                    )
                }
            }.onFailure { error ->
                _uiState.update {
                    it.copy(
                        packBusyId = null,
                        packProgress = -1,
                        packStatus = "目录获取失败：${error.message ?: error.javaClass.simpleName}",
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
                failure = { error -> "下载失败：${error.message ?: error.javaClass.simpleName}" },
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
                failure = { error -> "安装失败：${error.message ?: error.javaClass.simpleName}" },
            )
        }
    }

    private fun approvePackUpdate(candidate: VoicePack, previous: VoicePack): Boolean {
        val preview = rulesRepository.withConfigurationLock {
            PackUpdatePreview.from(
                candidate, previous,
                roles = loadRules { rulesRepository.loadRoles() }.getOrNull()?.items,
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
                it.copy(packStatus = if (removed) "已删除「${pack.name}」" else "删除失败：${pack.name}")
            }
        }
    }

    private fun installedPackSummary(pack: VoicePack): String {
        val connected = pack.engines.filter { it.supported }.map { it.code }.toSet()
        val count = if (pack.format == app.noveltts.data.voicepack.VoicePackFormat.LEGACY_JSON) 0 else pack.voices.count { it.engineCode in connected }
        return "已导入「${pack.name}」，声明 ${pack.voices.size} 个，后端已接入 $count 个"
    }

    private fun finishPackOperation(
        result: Result<VoicePack>,
        success: (VoicePack) -> String,
        failure: (Throwable) -> String,
    ) {
        result.onSuccess {
            VoicePackEvents.notifyChanged(application)
            refreshVoices()
        }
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
            )
        }
    }

    private fun updatePackBusy(id: String, status: String) {
        _uiState.update { it.copy(packBusyId = id, packProgress = -1, packStatus = status) }
    }

    private fun <T> loadRules(load: () -> RuleSet<T>): Result<RuleSet<T>> =
        try {
            Result.success(load())
        } catch (error: RulesStoreException) {
            Log.w(TAG, "rules load failed", error)
            Result.failure(error)
        }

    private companion object {
        const val TAG = "PackOperations"
        const val PACK_BUSY_CATALOG = "catalog"
    }
}
