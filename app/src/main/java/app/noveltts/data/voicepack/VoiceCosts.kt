package app.noveltts.data.voicepack

import app.noveltts.data.online.MimoDefaults
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class VoiceCostFilter(val label: String) {
    ALL("全部费用"), FREE_PLAN("有免费方案"), PAID("可按量计费"), UNKNOWN("费用未确认"), OFFLINE("离线许可")
}

data class VoiceCostInfo(
    val label: String,
    val conditions: String,
    val freePlan: Boolean = false,
    val paid: Boolean = false,
    val offline: Boolean = false,
    val reference: String? = null,
    val checkedOn: String? = null,
) {
    fun matches(filter: VoiceCostFilter): Boolean = when (filter) {
        VoiceCostFilter.ALL -> true
        VoiceCostFilter.FREE_PLAN -> freePlan
        VoiceCostFilter.PAID -> paid
        VoiceCostFilter.OFFLINE -> offline
        VoiceCostFilter.UNKNOWN -> !offline && !freePlan && !paid
    }
}

object VoiceCosts {
    const val CHECKED_ON = "2026-12-01"

    fun describe(voice: VoiceDescriptor): VoiceCostInfo =
        describe(voice.engineCode, voice.connection, voice.isOnline, voice.licenseRequired)

    fun describe(provider: String, connection: OnlineConnection?, online: Boolean = true, licenseRequired: Boolean = false): VoiceCostInfo {
        if (!online) {
            return VoiceCostInfo(
                label = "离线运行 · ${if (licenseRequired) "需许可证" else "许可待确认"}",
                conditions = "本地离线合成，支持自动读取语音包内 license.txt 或使用设置中的全局许可证。",
                offline = true,
            )
        }
        val origin = connection?.origin?.toHttpUrlOrNull()
        val officialHttps = origin != null && origin.isHttps && origin.port == 443 && origin.username.isEmpty() && origin.password.isEmpty()
        return when {
            provider == OnlinePack.MIMO && officialHttps && origin.host == "api.xiaomimimo.com" && connection.model == MimoDefaults.MODEL ->
                VoiceCostInfo(
                    label = "限时免费 · 需 Key",
                    conditions = "官方 $CHECKED_ON 价格页将 ${MimoDefaults.MODEL} 列为限时免费，实际计费以官方最新说明为准。",
                    freePlan = true,
                    reference = "https://mimo.mi.com/docs/zh-CN/price/pay-as-you-go",
                    checkedOn = CHECKED_ON,
                )
            provider == OnlinePack.AZURE && officialHttps && origin.host.matches(Regex("[a-z][a-z0-9]{1,31}\\.tts\\.speech\\.microsoft\\.com")) ->
                VoiceCostInfo(
                    label = "有免费档 / 可按量计费",
                    conditions = "F0 神经语音每月含 50 万字符免费额度，其他档位与超额计费以 Azure 控制台为准。",
                    freePlan = true,
                    paid = true,
                    reference = "https://azure.microsoft.com/en-us/pricing/details/speech/",
                    checkedOn = CHECKED_ON,
                )
            provider == OnlinePack.BAIDU && officialHttps && origin.host == "tsn.baidu.com" ->
                VoiceCostInfo(
                    label = "有免费额度 / 可付费",
                    conditions = "免费测试额度与付费音库权限以百度智能云控制台为准。",
                    freePlan = true,
                    paid = true,
                    reference = "https://ai.baidu.com/ai-doc/SPEECH/Wl9mh4doe",
                    checkedOn = CHECKED_ON,
                )
            SupportedOriginalEngines.isEdgeCompatible(provider) ||
                (provider == OnlinePack.AISPEECH && connection?.auth == "none") ||
                (provider == OnlinePack.HUOSHAN && connection?.auth == "none") ->
                VoiceCostInfo("免填写 Key", "无需配置 API Key 即可在线调用。")
            else ->
                VoiceCostInfo("费用未确认", "自定义服务或第三方模型，请以提供方说明为准。")
        }
    }
}
