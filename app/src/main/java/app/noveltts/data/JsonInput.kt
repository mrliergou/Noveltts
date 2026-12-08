package app.noveltts.data

import org.json.JSONObject

/** Bounded, nonrecursive structural preflight before org.json's recursive parser. */
internal object JsonInput {
    const val MAX_DEPTH = 16

    fun parseObject(text: String, maxDepth: Int = MAX_DEPTH): JSONObject {
        checkDepth(text, maxDepth)
        return JSONObject(text.removePrefix("\uFEFF"))
    }

    // Reject lenient quoting/comments so the preflight and parser agree on string boundaries.
    // Remaining JSON grammar is checked by org.json after the nesting limit is established.
    fun checkDepth(text: String, maxDepth: Int = MAX_DEPTH) {
        require(maxDepth > 0)
        val closing = CharArray(maxDepth)
        var depth = 0
        var inString = false
        var escaped = false
        var canStartString = true
        for ((index, char) in text.withIndex()) {
            if (index == 0 && char == '\uFEFF') continue
            if (inString) {
                require(char >= ' ') { "JSON 字符串包含非法控制字符" }
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> {
                        inString = false
                        canStartString = false
                    }
                }
                continue
            }
            when (char) {
                ' ', '\t', '\r', '\n' -> Unit
                '"' -> {
                    require(canStartString) { "JSON 引号位置无效" }
                    inString = true
                }
                '{', '[' -> {
                    require(depth < maxDepth) { "JSON 嵌套超过 $maxDepth 层上限" }
                    closing[depth++] = if (char == '{') '}' else ']'
                    canStartString = true
                }
                '}', ']' -> {
                    require(depth > 0 && closing[depth - 1] == char) { "JSON 括号不匹配" }
                    depth--
                    canStartString = false
                }
                ',', ':' -> canStartString = true
                else -> {
                    require(char in '0'..'9' || char in "-+.eEtruefalsn") { "JSON 语法无效" }
                    canStartString = false
                }
            }
        }
        require(!inString && depth == 0) { "JSON 未正常闭合" }
    }
}
