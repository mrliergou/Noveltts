package app.noveltts.domain

object RuleValidation {
    /** Import validation stays in the rules worker; a worker failure aborts the preview, not individual rules. */
    fun replacementErrors(rules: List<ReplacementRule>): List<String?> = rules.chunked(100).flatMap { batch ->
        RuleRuntime.execute(RuleWork(replacements = batch, validation = "replacements")).validations.also {
            check(it.size == batch.size) { "规则校验结果不完整，请重试" }
        }
    }

    fun roleError(rule: RoleRule): String? = try {
        RuleRuntime.execute(RuleWork(roles = listOf(rule), validation = "role")).validation
    } catch (error: Exception) { error.message ?: "规则校验失败" }
    fun replacementError(rule: ReplacementRule): String? = try {
        RuleRuntime.execute(RuleWork(replacements = listOf(rule), validation = "replacement")).validation
    } catch (error: Exception) { error.message ?: "规则校验失败" }

    fun genderRuleError(rule: GenderHintRule): String? = try {
        RuleRuntime.execute(RuleWork(genderHints = GenderHintSet(rules = listOf(rule)), validation = "genderRule")).validation
    } catch (error: Exception) { error.message ?: "规则校验失败" }

    internal fun localGenderRuleError(rule: GenderHintRule): String? = when {
        rule.name.isBlank() -> "请输入规则名称"
        rule.pattern.isBlank() -> "请输入匹配内容"
        rule.matchMode != GenderHintMatchMode.REGEX &&
            rule.pattern.split('|', '｜').none { it.isNotBlank() } -> "请输入至少一个关键词"
        rule.matchMode == GenderHintMatchMode.REGEX -> runCatching { Regex(rule.pattern) }
            .exceptionOrNull()?.let { "正则无效：${it.message}" }
        else -> null
    }
    internal fun localRoleError(rule: RoleRule): String? = when {
        rule.name.isBlank() -> "请输入规则名称"
        rule.pattern.isBlank() -> "请输入匹配内容"
        rule.voiceIds.none { it.isNotBlank() } -> "请至少选择一个音色"
        rule.matchMode != RoleMatchMode.LITERAL_EXACT -> runCatching { Regex(rule.pattern) }
            .exceptionOrNull()?.let { "正则无效：${it.message}" }
        else -> null
    }

    internal fun localReplacementError(rule: ReplacementRule): String? {
        if (rule.find.isEmpty()) return "请输入查找内容"
        if (!rule.isRegex) return null
        return runCatching {
            val pattern = Regex(rule.find).toPattern()
            val groupCount = pattern.matcher("").groupCount()
            val names = extractNamedGroups(rule.find)
            var index = 0
            while (index < rule.replaceWith.length) {
                when (rule.replaceWith[index]) {
                    '\\' -> { require(++index < rule.replaceWith.length) { "替换内容末尾不能是单独的反斜杠" }; index++ }
                    '$' -> {
                        require(++index < rule.replaceWith.length) { "替换内容末尾不能是单独的 $" }
                        if (rule.replaceWith[index] == '{') {
                            val end = rule.replaceWith.indexOf('}', index)
                            require(end > index + 1) { "命名分组引用不完整" }
                            require(rule.replaceWith.substring(index + 1, end) in names) { "引用了不存在的命名分组" }
                            index = end + 1
                        } else {
                            require(rule.replaceWith[index] in '0'..'9') { "请使用 $0、$1 或命名分组引用" }
                            var group = rule.replaceWith[index++].digitToInt()
                            require(group <= groupCount) { "引用了不存在的分组 $group" }
                            while (index < rule.replaceWith.length && rule.replaceWith[index] in '0'..'9') {
                                val next = group * 10 + rule.replaceWith[index].digitToInt()
                                if (next > groupCount) break
                                group = next; index++
                            }
                        }
                    }
                    else -> index++
                }
            }
        }.exceptionOrNull()?.let { "替换规则无效：${it.message}" }
    }

    /** Extract real (?<name>...) capturing groups while ignoring escaped sequences and character classes [...]. */
    private fun extractNamedGroups(regex: String): Set<String> {
        val names = HashSet<String>()
        var i = 0
        var inClass = false
        while (i < regex.length) {
            when (regex[i]) {
                '\\' -> i += 2
                '[' -> { inClass = true; i++ }
                ']' -> { inClass = false; i++ }
                '(' -> {
                    if (!inClass && i + 3 < regex.length && regex[i + 1] == '?' && regex[i + 2] == '<') {
                        val end = regex.indexOf('>', i + 3)
                        if (end > i + 3) {
                            val candidate = regex.substring(i + 3, end)
                            if (candidate.first() in 'A'..'Z' || candidate.first() in 'a'..'z') {
                                if (candidate.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' }) {
                                    names += candidate
                                }
                            }
                        }
                    }
                    i++
                }
                else -> i++
            }
        }
        return names
    }
}
