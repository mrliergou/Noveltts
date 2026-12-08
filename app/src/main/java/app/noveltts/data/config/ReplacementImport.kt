package app.noveltts.data.config

import app.noveltts.data.voicepack.PackInput
import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.ReplacementScope
import app.noveltts.domain.RuleGroup
import app.noveltts.domain.sha256Hex
import org.json.JSONObject
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.error.YAMLException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipInputStream

data class RuleImportFailure(val position: Int, val name: String, val reason: String)

internal data class IndexedReplacement(val position: Int, val rule: ReplacementRule)
internal data class ReplacementDocument(
    val format: String,
    val detectedCount: Int,
    val groups: List<RuleGroup>,
    val rules: List<IndexedReplacement>,
    val failures: List<RuleImportFailure>,
    val warnings: List<String> = emptyList(),
)

/** External formats end here. Stored rules and exports continue to use schema 2 JSON. */
internal object ReplacementImport {
    const val MAX_ITEMS = 5000

    fun readText(input: InputStream): String {
        val bytes = PackInput.readBytes(input, RulesImport.MAX_FILE_BYTES.toLong())
        if (bytes.size < 4 || bytes[0] != 0x50.toByte() || bytes[1] != 0x4b.toByte()) return utf8(bytes)
        var found: ByteArray? = null
        var expanded = 0L
        var entries = 0
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(++entries <= 128) { "ZIP 内文件过多，请选择替换规则文件" }
                val name = entry.name.replace('\\', '/').substringAfterLast('/')
                val isRules = !entry.isDirectory && name.lowercase() in setOf("replaces.yaml", "replaces.yml")
                val remaining = RulesImport.MAX_FILE_BYTES - expanded
                if (isRules) {
                    require(found == null) { "ZIP 内有多份 replaces.yaml/yml，请分别选择规则文件导入" }
                    found = PackInput.readBytes(zip, remaining)
                    expanded += found.size
                } else {
                    expanded += PackInput.copy(zip, null, remaining)
                }
                zip.closeEntry()
            }
        }
        return utf8(requireNotNull(found) { "ZIP 内未找到 replaces.yaml/yml，请选择替换规则包" })
    }

    private fun utf8(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: java.nio.charset.CharacterCodingException) {
        throw IllegalArgumentException("文件不是有效的 UTF-8 文本，请转换编码后再导入")
    }

    fun parse(text: String): ReplacementDocument {
        require(text.toByteArray(Charsets.UTF_8).size <= RulesImport.MAX_FILE_BYTES) { "导入文件超过 1 MB 上限，请拆分后再导入" }
        val clean = text.removePrefix("\uFEFF").trim()
        require(clean.isNotEmpty()) { "文件是空的" }
        return if (clean.startsWith("{")) json(clean) else yaml(clean)
    }

    private fun json(text: String): ReplacementDocument {
        val root = RulesImport.parseRoot(text, RulesKind.REPLACEMENT, true)
        RulesImport.checkSchema(root)
        val array = root.getJSONArray("items")
        checkCount(array.length())
        val failures = mutableListOf<RuleImportFailure>()
        val sourceId = text.sha256Hex().take(16)
        val rules = (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index)
            val name = item?.optString("name").orEmpty().ifBlank { "未命名规则" }
            try {
                requireNotNull(item) { "条目不是对象" }
                for (key in listOf("id", "name", "find", "replaceWith", "groupId", "scope", "targetRoleId", "importSourceId", "importSourceName")) {
                    require(!item.has(key) || item.opt(key) is String || (key == "replaceWith" && item.isNull(key))) { "$key 必须是文本" }
                }
                for (key in listOf("enabled", "isRegex")) {
                    require(!item.has(key) || item.opt(key) is Boolean) { "$key 必须为 true 或 false" }
                }
                require(!item.has("scope") || ReplacementScope.entries.any { it.name == item.getString("scope") }) { "不支持的替换范围" }
                val rule = requireNotNull(RuleJsonCodec.decodeReplacement(item, index, RuleJsonCodec.DecodePolicy.IMPORT)) { "缺少或为空的查找内容 find" }
                IndexedReplacement(index + 1, if (item.optString("id").isBlank()) rule.copy(id = "json-$sourceId-${index + 1}") else rule)
            } catch (error: IllegalArgumentException) {
                failures += RuleImportFailure(index + 1, name, error.message ?: "字段无效")
                null
            }
        }
        return ReplacementDocument("NovelTTS JSON", array.length(), RuleJsonCodec.readGroups(root), rules, failures)
    }

    private fun yaml(text: String): ReplacementDocument {
        val untagged = text.replaceFirst(
            Regex("\\A(?:---[ \\t]+)?!!org\\.nobody\\.multitts\\.tts\\.replace\\.ReplaceConfig[ \\t]*(?:\\r?\\n|$)"), "",
        )
        val options = LoaderOptions().apply {
            isAllowDuplicateKeys = false
            maxAliasesForCollections = 0
            nestingDepthLimit = 12
            codePointLimit = RulesImport.MAX_FILE_BYTES
        }
        val root = try { Yaml(SafeConstructor(options)).load<Any?>(untagged) as? Map<*, *> }
        catch (_: YAMLException) { throw IllegalArgumentException("YAML 语法或类型标签无效，请选择 MultiTTS 替换规则文件") }
        val items = root?.get("replaces") as? List<*>
            ?: throw IllegalArgumentException("缺少 replaces 列表，这不是 MultiTTS 替换规则文件")
        checkCount(items.size)
        val failures = mutableListOf<RuleImportFailure>()
        val groups = mutableListOf<RuleGroup>()
        val groupRuns = mutableMapOf<String, Int>()
        val names = items.map { (it as? Map<*, *>)?.get("name") as? String ?: "" }
        var previousGroup: String? = null
        var groupId = ""
        val sourceId = text.sha256Hex().take(16)
        val rules = items.mapIndexedNotNull { index, raw ->
            val name = names[index].ifBlank { "规则 ${index + 1}" }
            try {
                val item = requireNotNull(raw as? Map<*, *>) { "条目不是对象" }
                fun string(key: String, default: String? = null): String {
                    if (key !in item && default != null) return default
                    return requireNotNull(item[key] as? String) { "$key 缺失或不是文本" }
                }
                fun boolean(key: String, default: Boolean): Boolean {
                    if (key !in item) return default
                    return requireNotNull(item[key] as? Boolean) { "$key 必须为 true 或 false" }
                }
                val find = string("source")
                require(find.isNotEmpty()) { "查找内容 source 为空" }
                val replacement = string("target")
                val enabled = boolean("activate", true)
                val regex = boolean("regex", false)
                val originalName = string("name", name).ifBlank { name }
                val group = string("group", "默认分组").ifBlank { "默认分组" }
                // A repeated group starts a new run: coalescing it would reorder chained replacements.
                if (group != previousGroup) {
                    val run = (groupRuns[group] ?: 0) + 1
                    groupRuns[group] = run
                    groupId = "yaml-$sourceId-group-${groups.size}"
                    groups += RuleGroup(id = groupId, name = if (run == 1) group else "$group · 第${run}段", order = (groups.size + 1) * 100)
                    previousGroup = group
                }
                IndexedReplacement(index + 1, ReplacementRule(
                    id = "yaml-$sourceId-${index + 1}", name = originalName, find = find, replaceWith = replacement,
                    isRegex = regex, enabled = enabled, groupId = groupId, sortIndex = index,
                ))
            } catch (error: IllegalArgumentException) {
                failures += RuleImportFailure(index + 1, name, error.message ?: "字段无效")
                null
            }
        }
        val warnings = buildList {
            if (groupRuns.values.any { it > 1 }) add("同名分组按来源顺序分段保留，避免改变连续替换结果。")
            val dedicated = groupRuns.keys.filter { it.contains("专用") }
            if (dedicated.isNotEmpty()) add("来源标注：${dedicated.joinToString("、")}。组名不会自动限制使用的语音引擎，可在导入后停用不适用分组。")
            if (rules.any { Regex("\\([a-zA-Z]+[1-5]\\)").containsMatchIn(it.rule.replaceWith) })
                add("包含拼音标记，按原文保留；是否正确发音取决于所用语音引擎。")
        }
        return ReplacementDocument("MultiTTS YAML", items.size, groups, rules, failures, warnings)
    }

    private fun checkCount(count: Int) {
        require(count <= MAX_ITEMS) { "文件包含 $count 条规则，超过 $MAX_ITEMS 条上限，请拆分后再导入" }
    }
}
