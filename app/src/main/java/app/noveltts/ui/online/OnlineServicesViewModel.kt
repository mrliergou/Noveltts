package app.noveltts.ui.online

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.noveltts.data.online.*
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.data.voicepack.voiceDescriptor
import app.noveltts.engine.api.SynthesisParameters
import app.noveltts.data.voicepack.OnlineAccounts
import app.noveltts.data.voicepack.VoicePackEvents
import app.noveltts.domain.sha256Hex
import app.noveltts.engine.online.DiscoveredModel
import app.noveltts.engine.online.ServiceDiscovery
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class OnlineServicesState(
    val services: List<OnlineService> = emptyList(),
    val loading: Boolean = true,
    val loadError: String? = null,
    val original: OnlineService? = null,
    val draft: OnlineService? = null,
    val expectedRevision: String? = null,
    val keyDraft: String = "",
    val keyDrafts: Map<String, String> = emptyMap(),
    val voiceDraft: ServiceVoiceDraft? = null,
    val busy: Boolean = false,
    val saving: Boolean = false,
    val message: String = "",
    val error: String? = null,
    val generation: Long = 0,
    val configuredKeyCounts: Map<String, Int> = emptyMap(),
    val balances: Map<String, ServiceBalance> = emptyMap(),
    val balanceErrors: Map<String, String> = emptyMap(),
    val slotBalances: Map<String, ServiceBalance> = emptyMap(),
    val slotBalanceErrors: Map<String, String> = emptyMap(),
    val checkingBalanceId: String? = null,
    val dailyUsage: Map<String, ServiceDailyUsage> = emptyMap(),
    val modelsLoading: Boolean = false,
    val discoveredModels: List<DiscoveredModel> = emptyList(),
    val modelsError: String? = null,
    val modelsSourceKey: String? = null,
    val connectionTesting: Boolean = false,
    val connectionTestMessage: String? = null,
    val pendingDiscoveredVoices: List<ServiceVoice>? = null,
    val pendingVoicesSourceKey: String? = null,
) {
    val dirty: Boolean
        get() = keyDraft.isNotEmpty() ||
            keyDrafts.values.any { it.isNotEmpty() } ||
            draft != original ||
            voiceDraft?.let { it.voice != it.original } == true
    val editorBusy: Boolean get() = busy || connectionTesting
}

data class ServiceVoiceDraft(
    val service: OnlineService,
    val voice: ServiceVoice,
    val original: ServiceVoice = voice,
) {
    fun updatedService(): OnlineService {
        val edited = voice.copy(name = voice.name.trim(), remoteId = voice.remoteId.trim(), locale = voice.locale.trim())
        val voices = if (service.voices.any { it.id == edited.id }) service.voices.map { if (it.id == edited.id) edited else it }
            else service.voices + edited
        return service.copy(voices = voices).validate()
    }

    // Use only the saved connection and account generation. Never publish the edited preset to the catalog.
    internal fun preview(catalog: List<VoiceDescriptor>, speedMultiplier: Float): VoiceDescriptor {
        val current = catalog.firstOrNull { it.serviceId == service.id }
        require(current != null && current.contentRevision == service.revision) { "服务已变更，请重新打开音色" }
        require(service.enabled) { "在线服务已停用" }
        require(current.accountStamp != null) { "请先在服务设置中填写 API Key" }
        require(current.onlineStatus != 401) { "Key 已失效，请重新连接" }
        val edited = updatedService().voices.first { it.id == voice.id }
        require(edited.volume > 0f) { "音量为零，请调高后再试听" }
        val descriptor = service.voiceDescriptor(edited.copy(enabled = true), current.accountStamp, current.onlineStatus)
        return descriptor.copy(
            usable = true,
            unusableReason = null,
            defaultSpeed = SynthesisParameters.rate(edited.speed * speedMultiplier),
            draftPreview = true,
        )
    }
}

class OnlineServicesViewModel(application: Application) : AndroidViewModel(application) {
    private val store = OnlineServiceStore(application)
    private val accounts = OnlineAccounts(application)
    private val usageStore = OnlineUsageStore(application)
    private val state = MutableStateFlow(OnlineServicesState())
    val uiState = state.asStateFlow()
    private var operation: Job? = null
    private var modelFetchJob: Job? = null
    private var connectionTestJob: Job? = null
    private var operationVersion = 0L
    private var modelQueryVersion = 0L
    private var connectionTestVersion = 0L
    private var loadVersion = 0L

    init { reload() }

    fun reload() {
        if (state.value.busy) return
        val version = ++loadVersion
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching { store.load() }
            val usage = runCatching { usageStore.allToday() }.getOrDefault(emptyMap())
            val loadedList = result.getOrNull() ?: state.value.services
            val counts = loadedList.associate { s -> s.id to accounts.configuredKeyCount(s) }
            withContext(Dispatchers.Main) {
                if (version == loadVersion) {
                    val cached = loadedList.mapNotNull { s -> OnlineBudgetGuard.cachedBalance(s.id)?.let { s.id to it } }.toMap()
                    val cachedSlots = buildMap {
                        loadedList.forEach { s ->
                            s.effectiveKeySlots.forEach { slot ->
                                OnlineBudgetGuard.cachedBalance(s.id, slot.id)?.let { put("${s.id}:${slot.id}", it) }
                            }
                        }
                    }
                    state.update {
                        it.copy(
                            services = loadedList,
                            loading = false,
                            loadError = result.exceptionOrNull()?.message,
                            configuredKeyCounts = counts,
                            dailyUsage = usage,
                            balances = it.balances + cached,
                            slotBalances = it.slotBalances + cachedSlots,
                        )
                    }
                }
            }
        }
    }

    fun checkBalance(service: OnlineService, keyId: String = ServiceKeySlot.DEFAULT_ID) {
        if (state.value.checkingBalanceId != null) return
        val slotKey = "${service.id}:$keyId"
        state.update {
            it.copy(
                checkingBalanceId = slotKey,
                balanceErrors = if (keyId == ServiceKeySlot.DEFAULT_ID) it.balanceErrors - service.id else it.balanceErrors,
                slotBalanceErrors = it.slotBalanceErrors - slotKey,
            )
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val connection = service.connection()
                    val key = accounts.readSlot(service.id, connection, keyId)
                        ?: throw IllegalStateException("该项尚未保存 API Key，请先填写并保存")
                    val balance = MimoBalanceClient.fetch(connection, key, timeoutSec = service.timeoutSec.coerceAtMost(30))
                    balance to key.sha256Hex().take(16)
                }
            }
            result.fold(
                onSuccess = { (balance, stamp) ->
                    OnlineBudgetGuard.updateBalance(service.id, balance, stamp, keyId)
                    state.update {
                        it.copy(
                            checkingBalanceId = null,
                            balances = if (keyId == ServiceKeySlot.DEFAULT_ID) it.balances + (service.id to balance) else it.balances,
                            balanceErrors = if (keyId == ServiceKeySlot.DEFAULT_ID) it.balanceErrors - service.id else it.balanceErrors,
                            slotBalances = it.slotBalances + (slotKey to balance),
                            slotBalanceErrors = it.slotBalanceErrors - slotKey,
                        )
                    }
                },
                onFailure = { err ->
                    val errMsg = err.message ?: "余额查询失败，请使用每日使用上限控制消耗"
                    state.update {
                        it.copy(
                            checkingBalanceId = null,
                            balanceErrors = if (keyId == ServiceKeySlot.DEFAULT_ID) it.balanceErrors + (service.id to errMsg) else it.balanceErrors,
                            slotBalanceErrors = it.slotBalanceErrors + (slotKey to errMsg),
                        )
                    }
                },
            )
        }
    }

    fun resetDailyUsage(service: OnlineService, keyId: String? = null) {
        if (state.value.busy) return
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    usageStore.resetToday(service.id, keyId)
                    usageStore.allToday()
                }
            }
            result.fold(
                onSuccess = { usage ->
                    val target = if (keyId == null) "「${service.name}」今日总用量" else {
                        val slot = service.effectiveKeySlots.firstOrNull { it.id == keyId }
                        val idx = service.effectiveKeySlots.indexOfFirst { it.id == keyId }.coerceAtLeast(0)
                        "Key「${slot?.displayLabel(idx) ?: keyId}」今日用量"
                    }
                    state.update { it.copy(dailyUsage = usage, error = null, message = "已清零$target") }
                },
                onFailure = { error ->
                    state.update { it.copy(error = "清零今日用量失败：${error.message ?: "存储写入异常"}") }
                },
            )
        }
    }

    private fun cancelAuxQueries() {
        modelQueryVersion++
        connectionTestVersion++
        modelFetchJob?.cancel()
        connectionTestJob?.cancel()
    }

    private fun draftSourceKey(draft: OnlineService, keyDraft: String, keyDrafts: Map<String, String>): String {
        val digestInput = (keyDrafts + (ServiceKeySlot.DEFAULT_ID to keyDraft))
            .entries.sortedBy { it.key }.joinToString("|") { "${it.key}:${it.value.trim()}" }
        return "${draft.id}|${draft.endpoint.trim()}|${draft.catalogPath.trim()}|${digestInput.sha256Hex().take(12)}"
    }

    fun edit(service: OnlineService? = null) {
        if (state.value.busy || state.value.loadError != null) return
        cancelAuxQueries()
        val draft = service ?: OnlineService()
        state.update {
            it.copy(
                original = draft,
                draft = draft,
                expectedRevision = service?.revision,
                keyDraft = "",
                keyDrafts = emptyMap(),
                error = null,
                message = "",
                modelsLoading = false,
                discoveredModels = emptyList(),
                modelsError = null,
                modelsSourceKey = null,
                connectionTesting = false,
                connectionTestMessage = null,
                pendingDiscoveredVoices = null,
                pendingVoicesSourceKey = null,
            )
        }
    }

    fun updateDraft(transform: (OnlineService) -> OnlineService) {
        if (state.value.busy) return
        val prev = state.value.draft ?: return
        val next = transform(prev)
        val sourceChanged = prev.endpoint.trim() != next.endpoint.trim() || prev.catalogPath.trim() != next.catalogPath.trim()
        if (sourceChanged) cancelAuxQueries()
        state.update {
            it.copy(
                draft = next,
                error = null,
                modelsLoading = if (sourceChanged) false else it.modelsLoading,
                discoveredModels = if (sourceChanged) emptyList() else it.discoveredModels,
                modelsError = if (sourceChanged) null else it.modelsError,
                modelsSourceKey = if (sourceChanged) null else it.modelsSourceKey,
                connectionTesting = if (sourceChanged) false else it.connectionTesting,
                connectionTestMessage = if (sourceChanged || prev.model != next.model) null else it.connectionTestMessage,
                pendingDiscoveredVoices = if (sourceChanged) null else it.pendingDiscoveredVoices,
                pendingVoicesSourceKey = if (sourceChanged) null else it.pendingVoicesSourceKey,
            )
        }
    }

    // Kept only in the retained ViewModel; never written to saved instance state or configuration JSON.
    fun updateKey(key: String) {
        if (state.value.busy) return
        cancelAuxQueries()
        state.update {
            val firstSlotId = it.draft?.effectiveKeySlots?.firstOrNull()?.id ?: ServiceKeySlot.DEFAULT_ID
            val nextDrafts = if (key.isEmpty()) it.keyDrafts - firstSlotId else it.keyDrafts + (firstSlotId to key)
            it.copy(
                keyDraft = key,
                keyDrafts = nextDrafts,
                error = null,
                modelsLoading = false,
                discoveredModels = emptyList(),
                modelsError = null,
                modelsSourceKey = null,
                connectionTesting = false,
                connectionTestMessage = null,
                pendingDiscoveredVoices = null,
                pendingVoicesSourceKey = null,
            )
        }
    }

    fun updateSlotKey(slotId: String, key: String) {
        if (state.value.busy) return
        cancelAuxQueries()
        state.update {
            val nextDrafts = if (key.isEmpty()) it.keyDrafts - slotId else it.keyDrafts + (slotId to key)
            val firstSlotId = it.draft?.effectiveKeySlots?.firstOrNull()?.id ?: ServiceKeySlot.DEFAULT_ID
            it.copy(
                keyDraft = if (slotId == firstSlotId) key else it.keyDraft,
                keyDrafts = nextDrafts,
                error = null,
                modelsLoading = false,
                discoveredModels = emptyList(),
                modelsError = null,
                modelsSourceKey = null,
                connectionTesting = false,
                connectionTestMessage = null,
                pendingDiscoveredVoices = null,
                pendingVoicesSourceKey = null,
            )
        }
    }

    fun addKeySlot() {
        val current = state.value.draft ?: return
        if (state.value.busy) return
        val existing = current.effectiveKeySlots
        if (existing.size >= ServiceKeySlot.MAX_KEYS) return
        val newId = "k-" + java.util.UUID.randomUUID().toString().take(8)
        val nextSlots = existing + ServiceKeySlot(id = newId, label = "Key ${existing.size + 1}", enabled = true)
        updateDraft { it.copy(keySlots = nextSlots) }
    }

    fun updateKeySlot(slotId: String, transform: (ServiceKeySlot) -> ServiceKeySlot) {
        if (state.value.busy) return
        updateDraft { svc ->
            val slots = svc.effectiveKeySlots.map { if (it.id == slotId) transform(it) else it }
            svc.copy(keySlots = slots)
        }
    }

    fun moveKeySlot(slotId: String, delta: Int) {
        if (state.value.busy) return
        updateDraft { svc ->
            val list = svc.effectiveKeySlots.toMutableList()
            val idx = list.indexOfFirst { it.id == slotId }
            val target = idx + delta
            if (idx < 0 || target !in list.indices) return@updateDraft svc
            val item = list.removeAt(idx)
            list.add(target, item)
            svc.copy(keySlots = list)
        }
    }

    fun removeKeySlot(slotId: String) {
        if (state.value.busy) return
        val current = state.value.draft ?: return
        val remaining = current.effectiveKeySlots.filterNot { it.id == slotId }
        val nextSlots = if (remaining.isEmpty()) listOf(ServiceKeySlot(ServiceKeySlot.DEFAULT_ID, "默认 Key", enabled = true)) else remaining
        val nextFixed = if (current.fixedKeyId == slotId) "" else current.fixedKeyId
        state.update {
            it.copy(
                draft = current.copy(keySlots = nextSlots, fixedKeyId = nextFixed),
                keyDrafts = it.keyDrafts - slotId,
                keyDraft = if (slotId == current.effectiveKeySlots.firstOrNull()?.id) "" else it.keyDraft,
                error = null,
            )
        }
    }

    internal fun slotRuntimeStatus(service: OnlineService, slot: ServiceKeySlot): KeyRuntimeStatus {
        val conn = runCatching { service.connection() }.getOrNull()
        val stamp = if (conn != null) accounts.slotStamp(service.id, conn, slot.id) else null
        return ServiceKeyScheduler.shared.statusFor(service.id, slot, stamp)
    }

    private fun resolveDraftKey(draft: OnlineService, keyDraft: String, keyDrafts: Map<String, String>): String {
        val normalizedConn = OnlineService(
            id = draft.id,
            endpoint = draft.endpoint,
            model = MimoDefaults.MODEL,
            timeoutSec = draft.timeoutSec.coerceIn(10, 300),
        ).connection()
        val slots = draft.effectiveKeySlots
        val candidateOrder = when (draft.keyStrategy) {
            KeySelectionStrategy.FIXED -> {
                val fixed = slots.firstOrNull { it.id == draft.fixedKeyId }
                if (fixed != null) listOf(fixed) + slots.filterNot { it.id == fixed.id } else slots
            }
            else -> slots
        }
        for (slot in candidateOrder) {
            val typed = keyDrafts[slot.id]?.trim().orEmpty()
            if (typed.isNotEmpty()) {
                require(typed.length <= 8192 && typed.all { it.code in 33..126 }) { "API Key 格式无效" }
                return typed
            }
            val saved = accounts.readSlot(draft.id, normalizedConn, slot.id).orEmpty()
            if (saved.isNotEmpty()) return saved
        }
        val fallback = keyDraft.trim()
        require(fallback.isNotEmpty()) { "请填写 API Key；更换服务来源后需要重新填写" }
        require(fallback.length <= 8192 && fallback.all { it.code in 33..126 }) { "API Key 格式无效" }
        return fallback
    }

    fun fetchModels() {
        val snapshot = state.value
        val draft = snapshot.draft ?: return
        if (snapshot.busy) return
        val version = ++modelQueryVersion
        val sourceKey = draftSourceKey(draft, snapshot.keyDraft, snapshot.keyDrafts)
        modelFetchJob?.cancel()
        state.update { it.copy(modelsLoading = true, modelsError = null) }
        modelFetchJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val key = resolveDraftKey(draft, snapshot.keyDraft, snapshot.keyDrafts)
                    ServiceDiscovery.fetchModels(draft.endpoint, key, draft.timeoutSec)
                }
            }
            if (version != modelQueryVersion) return@launch
            result.fold(
                onSuccess = { models ->
                    state.update {
                        it.copy(
                            modelsLoading = false,
                            discoveredModels = models,
                            modelsError = if (models.isEmpty()) "服务返回了空模型列表，请手动填写模型 ID" else null,
                            modelsSourceKey = sourceKey,
                        )
                    }
                },
                onFailure = { err ->
                    if (err is CancellationException) throw err
                    state.update {
                        it.copy(
                            modelsLoading = false,
                            modelsError = safeMessage(err as? Exception ?: IllegalStateException(err.message)),
                        )
                    }
                },
            )
        }
    }

    fun testConnection() {
        val snapshot = state.value
        val draft = snapshot.draft ?: return
        if (snapshot.busy) return
        val version = ++connectionTestVersion
        val sourceKey = draftSourceKey(draft, snapshot.keyDraft, snapshot.keyDrafts)
        connectionTestJob?.cancel()
        state.update { it.copy(connectionTesting = true, connectionTestMessage = null, error = null) }
        connectionTestJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val key = resolveDraftKey(draft, snapshot.keyDraft, snapshot.keyDrafts)
                    ServiceDiscovery.testConnection(draft, key)
                }
            }
            if (version != connectionTestVersion) return@launch
            result.fold(
                onSuccess = { outcome ->
                    state.update {
                        it.copy(
                            connectionTesting = false,
                            discoveredModels = outcome.models,
                            modelsError = null,
                            modelsSourceKey = sourceKey,
                            connectionTestMessage = outcome.message,
                            pendingDiscoveredVoices = outcome.voices,
                            pendingVoicesSourceKey = sourceKey,
                        )
                    }
                },
                onFailure = { err ->
                    if (err is CancellationException) throw err
                    state.update {
                        it.copy(
                            connectionTesting = false,
                            error = safeMessage(err as? Exception ?: IllegalStateException(err.message)),
                        )
                    }
                },
            )
        }
    }

    internal fun previewModelDraft(catalog: List<VoiceDescriptor>, speedMultiplier: Float): VoiceDescriptor {
        val snapshot = state.value
        val draft = requireNotNull(snapshot.draft) { "当前没有编辑中的服务" }.validate()
        val saved = snapshot.services.firstOrNull { it.id == draft.id && it.revision == snapshot.expectedRevision }
            ?: error("请先点击右上角「保存」写入服务与 API Key，再发起模型试听")
        require(snapshot.keyDraft.isBlank()) { "已输入新的 API Key，请先保存后再试听验证" }
        val savedConn = saved.connection()
        val draftConn = draft.connection()
        require(savedConn.origin == draftConn.origin && savedConn.auth == draftConn.auth) {
            "接口来源已变化，请先保存后再试听验证"
        }
        val current = catalog.firstOrNull { it.serviceId == saved.id }
        require(current != null && current.accountStamp != null) { "请先保存有效的 API Key" }
        val sampleVoice = draft.voices.firstOrNull { it.enabled } ?: draft.voices.first()
        return draft.voiceDescriptor(sampleVoice.copy(enabled = true), current.accountStamp, null, draftConn).copy(
            usable = true,
            unusableReason = null,
            defaultSpeed = SynthesisParameters.rate(sampleVoice.speed * speedMultiplier),
            draftPreview = true,
        )
    }

    internal fun ownsSavedKey(identity: SavedKeyIdentity): Boolean {
        val snapshot = state.value
        return !snapshot.busy && snapshot.expectedRevision == identity.revision &&
            snapshot.services.any {
                it.id == identity.serviceId &&
                    it.effectiveKeySlots.any { slot -> slot.id == identity.keyId } &&
                    runCatching { SavedKeyIdentity.from(it, keyId = identity.keyId) }.getOrNull() == identity
            } &&
            snapshot.draft?.let {
                it.effectiveKeySlots.any { slot -> slot.id == identity.keyId } &&
                    runCatching { SavedKeyIdentity.from(it, identity.revision, identity.keyId) }.getOrNull() == identity
            } == true
    }

    internal suspend fun savedKeyInfo(identity: SavedKeyIdentity): SavedKeyInfo =
        withContext(Dispatchers.IO) { accounts.savedKeyInfo(identity) }

    internal suspend fun readSavedKey(identity: SavedKeyIdentity, stamp: String): SavedKeyResult =
        withContext(Dispatchers.IO) { accounts.readSavedKey(identity, stamp) }

    fun closeEditor() {
        if (state.value.saving) return
        cancelAuxQueries()
        operationVersion++
        operation?.cancel()
        state.update {
            it.copy(
                original = null,
                draft = null,
                keyDraft = "",
                keyDrafts = emptyMap(),
                busy = false,
                error = null,
                message = "",
                modelsLoading = false,
                discoveredModels = emptyList(),
                modelsError = null,
                modelsSourceKey = null,
                connectionTesting = false,
                connectionTestMessage = null,
                pendingDiscoveredVoices = null,
                pendingVoicesSourceKey = null,
            )
        }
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

    fun save(connect: Boolean = false) {
        val snapshot = state.value
        val draft = snapshot.draft ?: return
        if (snapshot.busy) return
        cancelAuxQueries()
        val sourceKey = draftSourceKey(draft, snapshot.keyDraft, snapshot.keyDrafts)
        val version = ++operationVersion
        loadVersion++
        state.update { it.copy(busy = true, connectionTesting = false, error = null, message = if (connect) "正在连接并加载音色…" else "正在保存…") }
        operation = viewModelScope.launch {
            try {
                var saved = draft.validate()
                val connection = saved.connection()
                val slots = saved.effectiveKeySlots
                val updates = LinkedHashMap<String, String?>()
                val allInputs = snapshot.keyDrafts.toMutableMap()
                if (snapshot.keyDraft.trim().isNotEmpty() && slots.isNotEmpty() && allInputs[slots.first().id].isNullOrBlank()) {
                    allInputs[slots.first().id] = snapshot.keyDraft.trim()
                }
                var configuredCount = 0
                withContext(Dispatchers.IO) {
                    for (slot in slots) {
                        val typed = allInputs[slot.id]?.trim().orEmpty()
                        if (typed.isNotEmpty()) {
                            require(typed.length <= 8192 && typed.all { it.code in 33..126 }) {
                                "Key「${slot.label.ifBlank { slot.id }}」格式无效"
                            }
                            updates[slot.id] = typed
                            configuredCount++
                        } else if (accounts.slotStamp(saved.id, connection, slot.id) != null) {
                            configuredCount++
                        }
                    }
                }
                require(configuredCount > 0) { "请至少填写一个 API Key；更换服务来源后需要重新填写" }
                var message = "配置已保存（未发起语音合成）。"
                if (connect) {
                    val primaryKey = withContext(Dispatchers.IO) { resolveDraftKey(saved, snapshot.keyDraft, snapshot.keyDrafts) }
                    val discovery = withContext(Dispatchers.IO) { ServiceDiscovery.fetch(saved, primaryKey) }
                    saved = if (snapshot.expectedRevision == null && saved.voices == MimoDefaults.voices && saved.catalogPath.isNotEmpty())
                        saved.copy(voices = discovery.voices).validate() else saved.withDiscovered(discovery.voices)
                    message = discovery.message
                } else if (snapshot.pendingDiscoveredVoices != null && snapshot.pendingVoicesSourceKey == sourceKey) {
                    val voices = snapshot.pendingDiscoveredVoices
                    saved = if (snapshot.expectedRevision == null && saved.voices == MimoDefaults.voices && saved.catalogPath.isNotEmpty())
                        saved.copy(voices = voices).validate() else saved.withDiscovered(voices)
                    message = "配置已保存并合并已检测的 ${voices.size} 个音色。"
                }
                ensureActive()
                state.update { it.copy(saving = true, message = "正在保存…") }
                val retainedIds = slots.mapTo(HashSet()) { it.id }
                // Once the disk transaction starts, finish it and publish its result before allowing another edit.
                val (services, counts) = withContext(NonCancellable + Dispatchers.IO) {
                    store.save(saved, snapshot.expectedRevision) { commit ->
                        accounts.withKeyMutations(saved.id, connection, retainedIds, updates, commit)
                    }
                    if (updates.isNotEmpty()) {
                        updates.keys.forEach { slotId ->
                            OnlineBudgetGuard.invalidate(saved.id, slotId)
                            ServiceKeyScheduler.shared.clearKey(saved.id, slotId)
                        }
                    } else {
                        ServiceKeyScheduler.shared.clearService(saved.id)
                    }
                    VoicePackEvents.notifyChanged(getApplication())
                    val loaded = store.load()
                    loaded to loaded.associate { it.id to accounts.configuredKeyCount(it) }
                }
                state.update {
                    it.copy(
                        services = services,
                        configuredKeyCounts = counts,
                        original = null,
                        draft = null,
                        keyDraft = "",
                        keyDrafts = emptyMap(),
                        busy = false,
                        saving = false,
                        message = "$message API Key 已加密保存，可在服务设置中查看或复制。",
                        error = null,
                        modelsLoading = false,
                        discoveredModels = emptyList(),
                        modelsError = null,
                        modelsSourceKey = null,
                        connectionTesting = false,
                        connectionTestMessage = null,
                        pendingDiscoveredVoices = null,
                        pendingVoicesSourceKey = null,
                        generation = it.generation + 1,
                    )
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (version == operationVersion) state.update { it.copy(busy = false, saving = false, error = safeMessage(e), message = "") }
            }
        }
    }

    fun saveVoice() {
        val draft = state.value.voiceDraft ?: return
        mutate {
            store.save(draft.updatedService(), draft.service.revision)
            return@mutate { state.update { it.copy(voiceDraft = null) } }
        }
    }

    fun setEnabled(service: OnlineService, enabled: Boolean) = mutate {
        store.save(service.copy(enabled = enabled), service.revision)
        null
    }

    fun delete(service: OnlineService) = mutate {
        store.delete(service) { commit -> accounts.withKeyMutations(service.id, service.connection(), emptySet(), emptyMap(), commit) }
        ServiceKeyScheduler.shared.clearService(service.id)
        null
    }

    private fun mutate(action: () -> (() -> Unit)?) {
        if (state.value.busy) return
        loadVersion++
        state.update { it.copy(busy = true, saving = true, error = null) }
        operation = viewModelScope.launch {
            try {
                val (finished, services, counts) = withContext(NonCancellable + Dispatchers.IO) {
                    val callback = action()
                    VoicePackEvents.notifyChanged(getApplication())
                    val loaded = store.load()
                    Triple(callback, loaded, loaded.associate { it.id to accounts.configuredKeyCount(it) })
                }
                state.update {
                    it.copy(
                        services = services,
                        configuredKeyCounts = counts,
                        busy = false,
                        saving = false,
                        error = null,
                        message = "已保存",
                        generation = it.generation + 1,
                    )
                }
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
