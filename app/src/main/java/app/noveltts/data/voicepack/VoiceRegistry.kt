package app.noveltts.data.voicepack

import android.content.Context

/**
 * 把已安装语音包转换为稳定、可用于 Android Voice 的系统音色名。
 *
 * 系统音色名格式固定为 `multitts:<packId>:<engineCode>:<voiceCode>`，
 * 系统 TTS 回调时也通过同一格式反查，避免依赖可变显示名。
 *
 * 注意：应用已改名 NovelTTS，但这个 `multitts:` 前缀**故意保留**——它会被第三方阅读器、
 * 系统设置以及本应用的已保存设置同时记住，换掉等于让所有已选音色失效。
 * 前缀迁移属于路线图 D-05 的待决策方向；当前保留 [systemName] 和 [find] 的格式。
 * 如另行批准迁移，需覆盖旧 ID 解析、持久引用、备份及外部客户端兼容。
 */
class VoiceRegistry(
    context: Context,
    private val store: VoicePackStore,
) {
    private val appContext = context.applicationContext

    private val accounts = OnlineAccounts(appContext)
    private val services = app.noveltts.data.online.OnlineServiceStore(appContext)
    @Volatile var serviceProblem: String? = null
        private set
    @Volatile var sourceKeys: Set<String> = emptySet()
        private set

    fun packs(): List<VoicePack> = store.installed()

    fun voices(licenseConfigured: Boolean, localEnginePackage: String = ""): List<VoiceDescriptor> = buildList {
        val installed = packs()
        installed.forEach { pack ->
            if (pack.format == VoicePackFormat.LEGACY_JSON) return@forEach
            val account = pack.connection?.takeIf { it.auth != "none" }?.let { accounts.stamp(pack.id, it) }
            val needsAccount = pack.connection?.auth?.let { it != "none" } == true && account == null
            pack.voices.forEach { voice ->
                val engineCode = voice.engineCode ?: return@forEach
                val engine = pack.engines.firstOrNull { it.code == engineCode }
                if (engine?.supported != true) return@forEach
                val providerId = when {
                    pack.id == OriginalPackParser.BAIDU_ORIGINAL -> OriginalPackParser.baiduPer[voice.code] ?: return@forEach
                    pack.format == VoicePackFormat.ONLINE_YAML -> voice.param
                    else -> voice.code
                }
                val modelDir = when (engineCode) {
                    "microsoft" -> embeddedModelDirectory(store.directoryOf(pack.id), voice.code)
                    else -> null
                }
                val licenseRequired = engineCode == "microsoft"
                val modelReady = !licenseRequired || modelDir?.isDirectory == true
                // android-<包名> 的桥接引擎只有设置里配了同一个包名时才真的能合成，
                // 否则会在合成时报 BAD_REQUEST；这里提前把原因显示给用户。
                val bridgePackage = if (engineCode.startsWith(LOCAL_ENGINE_PREFIX)) {
                    engineCode.removePrefix(LOCAL_ENGINE_PREFIX)
                } else {
                    null
                }
                val bridgeReady = bridgePackage == null ||
                    (localEnginePackage.isNotBlank() && bridgePackage == localEnginePackage)
                val status = if (voice.isOnline) OnlineVoiceAccess.status(pack, account, voice.code) else null
                val usable = status != 401 && status != 403 && status != OnlineVoiceAccess.PROBE_FAILED && !needsAccount && modelReady && (!licenseRequired || licenseConfigured) && bridgeReady
                val reason = when {
                    status == 401 -> "登录已失效，请重新连接"
                    status == 403 -> "服务拒绝此账号或音色，检查权限后重试"
                    status == OnlineVoiceAccess.PROBE_FAILED -> "本次音色测试失败，可在包内复测"
                    needsAccount -> "请在语音包页连接服务账号"
                    !modelReady -> "离线模型目录缺失"
                    licenseRequired && !licenseConfigured -> "需要 Microsoft Embedded Speech 许可证"
                    !bridgeReady -> "需要在设置里把本地引擎配置为 " + bridgePackage
                    else -> null
                }
                add(
                    VoiceDescriptor(
                        systemName = systemName(pack.id, engineCode, voice.code),
                        packId = pack.id,
                        packName = pack.name,
                        engineCode = engineCode,
                        voiceCode = voice.code,
                        param = voice.param,
                        displayName = "${voice.name} · ${engine.name}",
                        localeTag = voice.locale,
                        gender = voice.gender,
                        isOnline = voice.isOnline,
                        sampleRate = voice.sampleRate,
                        defaultSpeed = voice.speed,
                        defaultPitch = voice.pitch,
                        defaultVolume = voice.volume,
                        description = voice.description,
                        licenseRequired = licenseRequired,
                        usable = usable,
                        modelDirectory = modelDir,
                        unusableReason = reason,
                        contentRevision = pack.contentRevision,
                        connection = pack.connection,
                        accountStamp = account,
                        styles = voice.styles, style = voice.style, onlineStatus = status,
                        providerVoiceId = providerId,
                    ),
                )
            }
        }
        val serviceResult = runCatching { services.load() }
        serviceProblem = serviceResult.exceptionOrNull()?.message
        sourceKeys = installed.mapTo(HashSet()) { "pack:${it.id}" } +
            serviceResult.getOrDefault(emptyList()).map { "service:${it.id}" }
        serviceResult.getOrDefault(emptyList()).forEach { service ->
            val connection = service.connection()
            val stamp = accounts.stamp(service.id, connection)
            service.voices.forEach { voice ->
                val status = OnlineVoiceAccess.status(service.id, service.revision, stamp, voice.id)
                val reason = when {
                    !service.enabled -> "在线服务已停用"
                    !voice.enabled -> "音色预设已停用"
                    stamp == null -> "请在在线服务页填写 API Key"
                    status == 401 -> "Key 已失效，请重新连接"
                    status == 403 -> "服务拒绝此音色或账号，请检查权限"
                    status == OnlineVoiceAccess.PROBE_FAILED -> "本次音色测试失败，可重新测试"
                    else -> null
                }
                add(VoiceDescriptor(systemName(service.id, service.provider, voice.id), service.id, service.name,
                    service.provider, voice.id, voice.remoteId, "${voice.name} · ${service.name}", voice.locale,
                    -1, true, 24000, voice.speed, voice.pitch, voice.volume, "MiMo 预置音色；支持风格指令与本地语速/音调调节", false, reason == null, null,
                    unusableReason = reason, contentRevision = service.revision, userEnabled = service.enabled && voice.enabled,
                    connection = connection, accountStamp = stamp, providerVoiceId = voice.remoteId,
                    onlineStatus = status, serviceId = service.id, speechInstruction = voice.instruction))
            }
        }
        }.let { voices ->
            val overrides = runCatching { VoiceOverrides(appContext).load() }
            val values = overrides.getOrNull()
            val settings = app.noveltts.data.settings.SettingsStore(appContext)
            val packSpeed = settings.packSpeedMultiplier
            val serviceSpeed = settings.onlineServiceSpeedMultiplier
            voices.map { raw ->
                // Service presets own their parameters and enable state; legacy pack overrides cannot shadow them.
                val applied = if (raw.serviceId != null || values == null) raw else values[raw.systemName]?.apply(raw) ?: raw
                val multiplier = if (applied.serviceId != null) serviceSpeed else packSpeed
                if (kotlin.math.abs(multiplier - 1f) < 0.005f) applied
                else applied.copy(defaultSpeed = app.noveltts.engine.api.SynthesisParameters.rate(applied.defaultSpeed * multiplier))
            }
        }.sortedWith(compareByDescending<VoiceDescriptor> { it.favorite }.thenBy { it.isOnline }.thenBy { it.displayName })

    fun find(
        voiceId: String?,
        licenseConfigured: Boolean,
        localEnginePackage: String = "",
    ): VoiceDescriptor? {
        if (voiceId.isNullOrBlank()) return null
        return voices(licenseConfigured, localEnginePackage).firstOrNull { it.systemName == voiceId }
    }

    companion object {
        /** 桥接给本地系统 TTS 引擎的引擎代码前缀，与 EngineManager 保持一致。 */
        private const val LOCAL_ENGINE_PREFIX = "android-"

        fun systemName(packId: String, engineCode: String, voiceCode: String): String =
            "multitts:$packId:$engineCode:$voiceCode"
    }
}
