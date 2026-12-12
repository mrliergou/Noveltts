package app.noveltts.ui.online

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.noveltts.data.online.*
import app.noveltts.data.voicepack.OnlineAccounts
import app.noveltts.data.voicepack.VoicePackEvents
import app.noveltts.domain.sha256Hex
import app.noveltts.engine.online.ServiceDiscovery
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class OnlineServicesState(
    val services: List<OnlineService> = emptyList(),
    val loading: Boolean = true,
    val loadError: String? = null,
    val draft: OnlineService? = null,
    val expectedRevision: String? = null,
    val keyDraft: String = "",
    val voiceDraft: ServiceVoiceDraft? = null,
    val busy: Boolean = false,
    val saving: Boolean = false,
    val message: String = "",
    val error: String? = null,
    val generation: Long = 0,
    val balances: Map<String, ServiceBalance> = emptyMap(),
    val balanceErrors: Map<String, String> = emptyMap(),
    val checkingBalanceId: String? = null,
    val dailyUsage: Map<String, ServiceDailyUsage> = emptyMap(),
)

data class ServiceVoiceDraft(val service: OnlineService, val voice: ServiceVoice)

class OnlineServicesViewModel(application: Application) : AndroidViewModel(application) {
    private val store = OnlineServiceStore(application)
    private val accounts = OnlineAccounts(application)
    private val usageStore = OnlineUsageStore(application)
    private val state = MutableStateFlow(OnlineServicesState())
    val uiState = state.asStateFlow()
    private var operation: Job? = null
    private var operationVersion = 0L
    private var loadVersion = 0L

    init { reload() }

    fun reload() {
        if (state.value.busy) return
        val version = ++loadVersion
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching { store.load() }
            val usage = runCatching { usageStore.allToday() }.getOrDefault(emptyMap())
            withContext(Dispatchers.Main) {
                if (version == loadVersion) {
                    val loaded = result.getOrNull() ?: state.value.services
                    val cached = loaded.mapNotNull { s -> OnlineBudgetGuard.cachedBalance(s.id)?.let { s.id to it } }.toMap()
                    state.update {
                        it.copy(
                            services = loaded,
                            loading = false,
                            loadError = result.exceptionOrNull()?.message,
                            dailyUsage = usage,
                            balances = it.balances + cached,
                        )
                    }
                }
            }
        }
    }

    fun checkBalance(service: OnlineService) {
        if (state.value.checkingBalanceId != null) return
        state.update { it.copy(checkingBalanceId = service.id, balanceErrors = it.balanceErrors - service.id) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val connection = service.connection()
                    val key = accounts.read(service.id, connection)
                        ?: throw IllegalStateException("尚未保存 API Key，请先连接并保存")
                    val balance = MimoBalanceClient.fetch(connection, key, timeoutSec = service.timeoutSec.coerceAtMost(30))
                    balance to key.sha256Hex().take(16)
                }
            }
            result.fold(
                onSuccess = { (balance, stamp) ->
                    OnlineBudgetGuard.updateBalance(service.id, balance, stamp)
                    state.update {
                        it.copy(
                            checkingBalanceId = null,
                            balances = it.balances + (service.id to balance),
                            balanceErrors = it.balanceErrors - service.id,
                        )
                    }
                },
                onFailure = { err ->
                    state.update {
                        it.copy(
                            checkingBalanceId = null,
                            balanceErrors = it.balanceErrors + (service.id to (err.message ?: "余额查询失败，请使用单 Key 每日使用上限控制消耗")),
                        )
                    }
                },
            )
        }
    }

    fun resetDailyUsage(service: OnlineService) {
        if (state.value.busy) return
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    usageStore.resetToday(service.id)
                    usageStore.allToday()
                }
            }
            result.fold(
                onSuccess = { usage ->
                    state.update { it.copy(dailyUsage = usage, error = null, message = "已清零「${service.name}」今日用量计数") }
                },
                onFailure = { error ->
                    state.update { it.copy(error = "清零今日用量失败：${error.message ?: "存储写入异常"}") }
                },
            )
        }
    }

    fun edit(service: OnlineService? = null) {
        if (state.value.busy || state.value.loadError != null) return
        state.update { it.copy(draft = service ?: OnlineService(), expectedRevision = service?.revision, keyDraft = "", error = null, message = "") }
    }

    fun updateDraft(transform: (OnlineService) -> OnlineService) {
        if (!state.value.busy) state.update { it.copy(draft = it.draft?.let(transform), error = null) }
    }

    // Kept only in the retained ViewModel; never written to saved instance state or configuration JSON.
    fun updateKey(key: String) { if (!state.value.busy) state.update { it.copy(keyDraft = key) } }

    internal fun ownsSavedKey(identity: SavedKeyIdentity): Boolean {
        val snapshot = state.value
        return !snapshot.busy && snapshot.expectedRevision == identity.revision &&
            snapshot.services.any { it.id == identity.serviceId && runCatching { SavedKeyIdentity.from(it) }.getOrNull() == identity } &&
            snapshot.draft?.let { runCatching { SavedKeyIdentity.from(it, identity.revision) }.getOrNull() } == identity
    }

    internal suspend fun savedKeyInfo(identity: SavedKeyIdentity): SavedKeyInfo =
        withContext(Dispatchers.IO) { accounts.savedKeyInfo(identity) }

    internal suspend fun readSavedKey(identity: SavedKeyIdentity, stamp: String): SavedKeyResult =
        withContext(Dispatchers.IO) { accounts.readSavedKey(identity, stamp) }

    fun closeEditor() {
        if (state.value.saving) return
        operationVersion++
        operation?.cancel()
        state.update { it.copy(draft = null, keyDraft = "", busy = false, error = null, message = "") }
    }

    fun editVoice(service: OnlineService, voice: ServiceVoice) {
        if (!state.value.busy) state.update { it.copy(voiceDraft = ServiceVoiceDraft(service, voice), error = null) }
    }

    fun updateVoice(transform: (ServiceVoice) -> ServiceVoice) {
        if (!state.value.busy) state.update { state -> state.copy(voiceDraft = state.voiceDraft?.let { it.copy(voice = transform(it.voice)) }, error = null) }
    }

    fun closeVoiceEditor() {
        if (!state.value.busy) state.update { it.copy(voiceDraft = null, error = null) }
    }

    fun save(connect: Boolean) {
        val snapshot = state.value
        val draft = snapshot.draft ?: return
        if (snapshot.busy) return
        val providedKey = snapshot.keyDraft.trim()
        val version = ++operationVersion
        loadVersion++
        state.update { it.copy(busy = true, error = null, message = if (connect) "正在连接并加载音色…" else "正在保存…") }
        operation = viewModelScope.launch {
            try {
                var saved = draft.validate()
                val key = withContext(Dispatchers.IO) { providedKey.ifEmpty { accounts.read(saved.id, saved.connection()).orEmpty() } }
                require(key.isNotEmpty()) { "请填写 API Key；更换服务来源后需要重新填写" }
                require(key.length <= 8192 && key.all { it.code in 33..126 }) { "API Key 格式无效" }
                var message = "参数已保存，本次未验证连接；请先试听或测试音色。"
                if (connect) {
                    val discovery = withContext(Dispatchers.IO) { ServiceDiscovery.fetch(saved, key) }
                    saved = if (snapshot.expectedRevision == null && saved.voices == MimoDefaults.voices && saved.catalogPath.isNotEmpty())
                        saved.copy(voices = discovery.voices).validate() else saved.withDiscovered(discovery.voices)
                    message = discovery.message
                }
                ensureActive()
                state.update { it.copy(saving = true, message = "正在保存…") }
                // Once the disk transaction starts, finish it and publish its result before allowing another edit.
                val services = withContext(NonCancellable + Dispatchers.IO) {
                    store.save(saved, snapshot.expectedRevision) { commit -> accounts.withCredential(saved.id, saved.connection(), key, commit) }
                    if (providedKey.isNotEmpty()) OnlineBudgetGuard.invalidate(saved.id)
                    VoicePackEvents.notifyChanged(getApplication())
                    store.load()
                }
                state.update { it.copy(services = services, draft = null, keyDraft = "", busy = false, saving = false,
                    message = "$message API Key 已加密保存，可在连接与设置中查看或复制。", error = null,
                    generation = it.generation + 1) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (version == operationVersion) state.update { it.copy(busy = false, saving = false, error = safeMessage(e), message = "") }
            }
        }
    }

    fun saveVoice() {
        val (service, draft) = state.value.voiceDraft ?: return
        val voice = draft.copy(name = draft.name.trim(), remoteId = draft.remoteId.trim(), locale = draft.locale.trim())
        mutate {
            val voices = if (service.voices.any { it.id == voice.id }) service.voices.map { if (it.id == voice.id) voice else it }
                else service.voices + voice
            store.save(service.copy(voices = voices), service.revision)
            return@mutate { state.update { it.copy(voiceDraft = null) } }
        }
    }

    fun setEnabled(service: OnlineService, enabled: Boolean) = mutate {
        store.save(service.copy(enabled = enabled), service.revision)
        null
    }

    fun delete(service: OnlineService) = mutate {
        store.delete(service) { commit -> accounts.withCredential(service.id, service.connection(), null, commit) }
        null
    }

    private fun mutate(action: () -> (() -> Unit)?) {
        if (state.value.busy) return
        loadVersion++
        state.update { it.copy(busy = true, saving = true, error = null) }
        operation = viewModelScope.launch {
            try {
                val (finished, services) = withContext(NonCancellable + Dispatchers.IO) {
                    val callback = action()
                    VoicePackEvents.notifyChanged(getApplication())
                    callback to store.load()
                }
                state.update { it.copy(services = services, busy = false, saving = false, error = null, message = "已保存", generation = it.generation + 1) }
                finished?.invoke()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { state.update { it.copy(busy = false, saving = false, error = safeMessage(e)) } }
        }
    }

    private fun safeMessage(error: Exception): String = when (error) {
        is org.json.JSONException -> "服务返回的目录格式不符合约定，请检查地址或使用内置目录"
        is java.io.IOException -> "连接或保存失败，请检查网络与存储后重试"
        else -> error.message?.take(200) ?: "操作失败，请检查配置"
    }
}
