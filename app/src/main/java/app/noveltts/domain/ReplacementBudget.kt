package app.noveltts.domain

import java.util.concurrent.ConcurrentHashMap

open class PipelineLimitException(message: String) : IllegalArgumentException(message)

/** Pre-filtered and lazily compiled replacement cache shared across requests within the :rules worker. */
internal class CompiledReplacements(
    val key: String?,
    val active: List<ReplacementRule>,
) {
    val all: List<ReplacementRule> = active.filter { it.scope == ReplacementScope.ALL }
    val narration: List<ReplacementRule> = active.filter { it.scope == ReplacementScope.NARRATION }
    val dialogue: List<ReplacementRule> = active.filter { it.scope == ReplacementScope.DIALOGUE }
    val role: List<ReplacementRule> = active.filter { it.scope == ReplacementScope.ROLE }
    private val roleByTargetId: Map<String, List<ReplacementRule>> = role.groupBy { it.targetRoleId }
    private val validations = ConcurrentHashMap<ReplacementRule, String>()
    private val patterns = ConcurrentHashMap<String, java.util.regex.Pattern>()

    fun rolesFor(roleId: String): List<ReplacementRule> = roleByTargetId[roleId].orEmpty()

    fun validationError(rule: ReplacementRule): String? {
        val cached = validations[rule]
        if (cached != null) return cached.ifEmpty { null }
        val error = RuleValidation.localReplacementError(rule)
        validations[rule] = error.orEmpty()
        return error
    }

    fun pattern(source: String): java.util.regex.Pattern =
        patterns.computeIfAbsent(source) { java.util.regex.Pattern.compile(it) }
}

/** Checks generated UTF-16 units before appending, including expanded capture groups. */
internal class ReplacementBudget(
    private val maximum: Int = 2_000_000,
    private val workMaximum: Long = 16_000_000,
    private val compiled: CompiledReplacements? = null,
) {
    private var work = 0L
    private var replacementCredit = 0
    private val patterns = HashMap<String, java.util.regex.Pattern>()
    private val validations = HashMap<ReplacementRule, String?>()
    fun validationError(rule: ReplacementRule): String? {
        if (compiled != null) return compiled.validationError(rule)
        if (!validations.containsKey(rule)) validations[rule] = RuleValidation.localReplacementError(rule)
        return validations[rule]
    }
    private fun generated(out: StringBuilder, text: String, start: Int = 0, end: Int = text.length) {
        val count = end - start
        val free = minOf(replacementCredit, count)
        charge(count - free)
        replacementCredit -= free
        append(out, text, start, end)
    }
    private fun charge(count: Int) {
        if (count < 0 || count.toLong() > workMaximum - work) throw PipelineLimitException("规则累计处理量超过上限")
        work += count
    }
    private fun append(out: StringBuilder, text: String, start: Int = 0, end: Int = text.length) {
        val count = end - start
        if (count < 0 || count > maximum - out.length) throw PipelineLimitException("规则展开文本超过上限（$maximum 字符）")
        out.append(text, start, end)
    }
    fun replace(text: String, rule: ReplacementRule): String {
        if (!rule.isRegex) {
            var index = text.indexOf(rule.find)
            // Zero-match fast path: avoid allocating StringBuilder and copying full text for non-matching rules.
            if (index < 0) return text
            val out = StringBuilder(minOf(text.length, maximum))
            var copied = 0
            while (index >= 0) {
                append(out, text, copied, index)
                replacementCredit = rule.find.length
                generated(out, rule.replaceWith)
                copied = index + rule.find.length
                index = text.indexOf(rule.find, copied)
            }
            append(out, text, copied)
            return out.toString()
        } else {
            val pattern = compiled?.pattern(rule.find)
                ?: patterns.getOrPut(rule.find) { java.util.regex.Pattern.compile(rule.find) }
            val matcher = pattern.matcher(text)
            if (!matcher.find()) return text
            val out = StringBuilder(minOf(text.length, maximum))
            var copied = 0
            do {
                append(out, text, copied, matcher.start())
                replacementCredit = matcher.end() - matcher.start()
                val replacement = rule.replaceWith
                var i = 0
                while (i < replacement.length) {
                    when (replacement[i]) {
                        '\\' -> { i++; require(i < replacement.length); generated(out, replacement, i, i + 1); i++ }
                        '$' -> {
                            i++
                            val group = if (replacement[i] == '{') {
                                val end = replacement.indexOf('}', i)
                                val value = matcher.group(replacement.substring(i + 1, end))
                                i = end + 1
                                value
                            } else {
                                var number = replacement[i++] - '0'
                                // Strictly ASCII '0'..'9' to match RuleValidation and Java Matcher (never swallow fullwidth ０-９).
                                while (i < replacement.length && replacement[i] in '0'..'9' && number * 10 + (replacement[i] - '0') <= matcher.groupCount()) {
                                    number = number * 10 + (replacement[i++] - '0')
                                }
                                matcher.group(number)
                            }
                            if (group != null) generated(out, group)
                        }
                        else -> { val start = i++; while (i < replacement.length && replacement[i] != '$' && replacement[i] != '\\') i++; generated(out, replacement, start, i) }
                    }
                }
                copied = matcher.end()
            } while (matcher.find())
            append(out, text, copied)
            return out.toString()
        }
    }
}