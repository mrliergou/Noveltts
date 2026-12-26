package app.noveltts.data.voicepack

import app.noveltts.domain.toHexLower
import java.io.File
import java.security.MessageDigest

/**
 * 解析原版 MultiTTS 语音包。
 *
 * 原版包在 zip 根目录提供 config.yaml（引擎代码 -> 音色列表）和 engines.yaml
 * （引擎元数据）。YAML 的读取逻辑在 [PackYaml]，这里只负责补包 ID、时间戳并映射成
 * [VoicePack] 数据模型。
 */
object OriginalPackParser {
    const val CONFIG_NAME = "config.yaml"
    const val ENGINES_NAME = "engines.yaml"

    internal const val BAIDU_ORIGINAL = "vp-639b7e24aca392b8"
    private val BAIDU_PER_PATTERN = Regex("0|[1-9][0-9]{0,8}")
    // Only mappings whose number AND speaker name matched the public Baidu catalog.
    internal val baiduPer = mapOf(
        "along_" to "4114", "tac_sub_m8" to "4115", "miduo" to "4103", "duxiaotai" to "4007",
        "fduxiaoyue" to "20100", "4114_112" to "4114", "4115_112" to "4115", "4106_111" to "4106",
        "4154_112" to "4154", "4117_112" to "4117", "4105_12" to "4105", "0_111" to "0",
        "4103_112" to "4103", "20100_112" to "20100", "4132_112" to "4132", "4007_112" to "4007",
    )

    internal fun connectionForEngine(engineCode: String): OnlineConnection? = when (engineCode) {
        OnlinePack.AISPEECH -> OnlinePack.aispeech
        OnlinePack.BAIDU -> OnlinePack.baidu
        OnlinePack.AZURE -> OnlinePack.azure()
        OnlinePack.HUOSHAN -> OnlinePack.huoshan
        else -> null
    }

    internal fun resolveBaiduPer(voice: PackVoice): String? {
        baiduPer[voice.code]?.let { return it }
        val fromParam = voice.param.substringBefore(',').trim()
        if (BAIDU_PER_PATTERN.matches(fromParam)) return fromParam
        val fromCode = voice.code.substringBefore('_').trim()
        if (BAIDU_PER_PATTERN.matches(fromCode)) return fromCode
        return null
    }

    fun isOriginalPack(directory: File): Boolean =
        File(directory, CONFIG_NAME).isFile && File(directory, ENGINES_NAME).isFile

    fun packId(directory: File): String = packId(
        PackInput.readFile(File(directory, CONFIG_NAME)),
        PackInput.readFile(File(directory, ENGINES_NAME)),
    )

    /** 包 ID 只由两个 YAML 的字节决定，同一包重复导入得到同一 ID。 */
    fun packId(configBytes: ByteArray, enginesBytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(configBytes)
        digest.update(0.toByte())
        digest.update(enginesBytes)
        return "vp-" + digest.digest().toHexLower(8)
    }

    fun parse(
        directory: File,
        sourceUrl: String? = null,
        installedAt: Long = System.currentTimeMillis(),
    ): VoicePack {
        val configFile = File(directory, CONFIG_NAME)
        val enginesFile = File(directory, ENGINES_NAME)
        require(configFile.isFile) { "缺少 $CONFIG_NAME" }
        require(enginesFile.isFile) { "缺少 $ENGINES_NAME" }

        val configBytes = PackInput.readFile(configFile)
        val enginesBytes = PackInput.readFile(enginesFile)
        val parsed = PackYaml.parse(configBytes.toString(Charsets.UTF_8), enginesBytes.toString(Charsets.UTF_8))

        val id = packId(configBytes, enginesBytes)
        // Built-in online engines always bind to fixed safe connections; templates in engines.yaml are never evaluated.
        val engines = parsed.engines.map { engine ->
            PackEngine(
                code = engine.code,
                name = engine.name,
                supported = engine.supported,
            )
        }
        val engineConnections = engines.mapNotNull { connectionForEngine(it.code) }.distinct()
        val primaryConnection = engineConnections.firstOrNull { it.auth != "none" } ?: engineConnections.firstOrNull()

        val voices = parsed.voices.map { voice ->
            PackVoice(
                id = "${voice.engineCode}:${voice.code}",
                name = voice.name,
                locale = voice.locale,
                engineCode = voice.engineCode,
                code = voice.code,
                param = voice.param,
                gender = voice.gender,
                isOnline = voice.isOnline,
                sampleRate = voice.sampleRate,
                speed = voice.speed,
                pitch = voice.pitch,
                volume = voice.volume,
                description = voice.description,
            )
        }

        return VoicePack(
            id = id,
            connection = primaryConnection,
            name = "${parsed.displayName} 语音包",
            version = "1.0.0",
            author = "原版语音包",
            description = engines.joinToString("、") { it.name },
            voices = voices,
            installedAt = installedAt,
            sourceUrl = sourceUrl,
            format = VoicePackFormat.ORIGINAL_YAML,
            engines = engines,
        )
    }
}
