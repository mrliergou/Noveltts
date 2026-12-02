package app.noveltts.data.voicepack

import app.noveltts.data.online.MimoDefaults
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.time.LocalDate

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
    val validUntil: LocalDate? = null,
) {
    fun effective(today: LocalDate): VoiceCostInfo = if (validUntil?.isBefore(today) == true)
        copy(label = "活动已到期，费用待核实", freePlan = false, paid = false) else this

    fun matches(filter: VoiceCostFilter): Boolean = when (filter) {
        VoiceCostFilter.ALL -> true
        VoiceCostFilter.FREE_PLAN -> freePlan
        VoiceCostFilter.PAID -> paid
        VoiceCostFilter.OFFLINE -> offline
        VoiceCostFilter.UNKNOWN -> !offline && !freePlan && !paid
    }
}

/** Public policy only. Neither credentials nor a successful request prove an account's remaining quota. */
object VoiceCosts {
    const val CHECKED_ON = "2026-12-01"

    fun describe(voice: VoiceDescriptor, today: LocalDate = LocalDate.now()): VoiceCostInfo =
        describe(voice.engineCode, voice.connection, voice.isOnline, voice.licenseRequired).effective(today)

    fun describe(provider: String, connection: OnlineConnection?, online: Boolean = true, licenseRequired: Boolean = false): VoiceCostInfo {
        if (!online) return VoiceCostInfo("离线运行 · ${if (licenseRequired) "需许可证" else "许可需核实"}",
            "本地合成不等于模型或许可证免费，请核对资源的使用授权。", offline = true)
        val origin = connection?.origin?.toHttpUrlOrNull()
        val officialHttps = origin != null && origin.isHttps && origin.port == 443 && origin.username.isEmpty() && origin.password.isEmpty()
        return when {
            provider == OnlinePack.MIMO && officialHttps && origin.host == "api.xiaomimimo.com" && connection.model == MimoDefaults.MODEL ->
                VoiceCostInfo("限时免费 · 需 Key", "官方 $CHECKED_ON 价格页将 ${MimoDefaults.MODEL} 列为限时免费，未给出结束时间。此说明不是当前账号权益或永久免费承诺；调用前请核对官方价格。",
                    freePlan = true, reference = "https://mimo.mi.com/docs/zh-CN/price/pay-as-you-go", checkedOn = CHECKED_ON)
            provider == OnlinePack.AZURE && officialHttps && origin.host.matches(Regex("[a-z][a-z0-9]{1,31}\\.tts\\.speech\\.microsoft\\.com")) ->
                VoiceCostInfo("有免费档 / 可按量计费", "F0 神经 TTS 每月 50 万字符；其他资源档、模型和超额条件以账号控制台为准。需要资源 Key，不能由 Key 判断剩余额度。",
                    freePlan = true, paid = true, reference = "https://azure.microsoft.com/en-us/pricing/details/speech/", checkedOn = CHECKED_ON)
            provider == OnlinePack.BAIDU && officialHttps && origin.host == "tsn.baidu.com" ->
                VoiceCostInfo("有免费额度 / 可付费", "短文本合成测试额度按认证状态和音库发放，使用完毕后需核对付费开通条件。不是按月无限重领，也不代表当前音色已有额度。",
                    freePlan = true, paid = true, reference = "https://ai.baidu.com/ai-doc/SPEECH/Wl9mh4doe", checkedOn = CHECKED_ON)
            provider == "edgetts" || (provider == OnlinePack.AISPEECH && connection?.auth == "none") ->
                VoiceCostInfo("无需 Key · 费用未确认", "当前接口无需填写账号；免认证不证明免费授权或长期服务保证。请向音源提供方核实使用条件。")
            else -> VoiceCostInfo("费用未确认", "自定义服务或未核实的模型，请向提供方核对收费、配额和授权；不会继承同名官方模型的免费政策。")
        }
    }
}
