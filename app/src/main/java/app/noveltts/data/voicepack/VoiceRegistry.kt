package app.noveltts.data.voicepack

import android.content.Context
import app.noveltts.domain.VoiceId

/**
 * 把已安装语音包转换为稳定、可用于 Android Voice 的系统音色名。
 *
 * 系统音色名使用 `noveltts:<packId>:<engineCode>:<voiceCode>`。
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

    fun voices(licenseConfigured: Boolean): List<VoiceDescriptor> = buildList {
        val installed = packs()
        installed.forEach { pack ->
            val packDir = store.directoryOf(pack.id)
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
                val licenseRequired = engineCode == "microsoft"
                val modelDir = if (licenseRequired) embeddedModelDirectory(packDir, voice.code) else null
                val packLicense = if (licenseRequired) embeddedLicenseFile(packDir, modelDir) else null
                val modelReady = !licenseRequired || modelDir?.isDirectory == true
                val hasLicense = !licenseRequired || packLicense != null || licenseConfigured
                val status = if (voice.isOnline) OnlineVoiceAccess.status(pack, account, voice.code) else null
                val usable = status != 401 && status != 403 && status != OnlineVoiceAccess.PROBE_FAILED &&
                    !needsAccount && modelReady && hasLicense
                val reason = when {
                    status == 401 -> "登录已失效，请重新连接"
                    status == 403 -> "服务拒绝此账号或音色，请检查权限"
                    status == OnlineVoiceAccess.PROBE_FAILED -> "音色测试未通过，可在包内复测"
                    needsAccount -> "请在语音包页连接服务账号"
                    !modelReady -> "离线模型目录缺失"
                    !hasLicense -> "缺少离线许可证（可在包内放 license.txt 或在设置中填写）"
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
                        licenseFile = packLicense,
                        unusableReason = reason,
                        contentRevision = pack.contentRevision,
                        connection = pack.connection,
                        accountStamp = account,
                        styles = voice.styles,
                        style = voice.style,
                        onlineStatus = status,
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
                    status == OnlineVoiceAccess.PROBE_FAILED -> "音色测试未通过，可重新测试"
                    else -> null
                }
                add(
                    VoiceDescriptor(
                        systemName(service.id, service.provider, voice.id), service.id, service.name,
                        service.provider, voice.id, voice.remoteId, "${voice.name} · ${service.name}", voice.locale,
                        voice.gender, true, 24000, voice.speed, voice.pitch, voice.volume,
                        "MiMo 预置音色；支持风格指令与本地语速调节", false, reason == null, null,
                        unusableReason = reason, contentRevision = service.revision, userEnabled = service.enabled && voice.enabled,
                        connection = connection, accountStamp = stamp, providerVoiceId = voice.remoteId,
                        onlineStatus = status, serviceId = service.id, speechInstruction = voice.instruction,
                    ),
                )
            }
        }
    }.let { voices ->
        val values = runCatching { VoiceOverrides(appContext).load() }.getOrNull()
        val settings = app.noveltts.data.settings.SettingsStore(appContext)
        val packSpeed = settings.packSpeedMultiplier
        val serviceSpeed = settings.onlineServiceSpeedMultiplier
        voices.map { raw ->
            val applied = if (raw.serviceId != null || values == null) raw else values[raw.systemName]?.apply(raw) ?: raw
            val multiplier = if (applied.serviceId != null) serviceSpeed else packSpeed
            if (kotlin.math.abs(multiplier - 1f) < 0.005f) applied
            else applied.copy(defaultSpeed = app.noveltts.engine.api.SynthesisParameters.rate(applied.defaultSpeed * multiplier))
        }
    }.sortedWith(compareByDescending<VoiceDescriptor> { it.favorite }.thenBy { it.isOnline }.thenBy { it.displayName })

    companion object {
        fun systemName(packId: String, engineCode: String, voiceCode: String): String =
            VoiceId.create(packId, engineCode, voiceCode)
    }
}
