package app.noveltts.domain

import java.security.MessageDigest

/** Proposes names from complete direct-speech clauses; never assigns a voice or speaker. */
object CharacterDiscovery {
    private val pairs = mapOf('“' to '”', '「' to '」', '『' to '』', '"' to '"')
    private val clauseEnds = setOf('。', '！', '？', '!', '?', '；', ';', '\n', '\r', '，', ',')
    private const val SUBJECT = "([\\p{IsHan}]{2,4}?)(?:轻声|低声|大声|冷冷|缓缓|笑着|认真地|轻轻)?(?:说道|问道|答道|笑道|喊道|叫道|喝道|说|问|答)"
    private val leading = Regex("^$SUBJECT[：:]?$")
    private val trailing = Regex("^$SUBJECT(?:[。！？!?；;，,：:]|$)")
    private val generic = setOf("众人", "大家", "有人", "无人", "别人", "对方", "自己", "两人", "二人", "一人", "那人", "此人",
        "男人", "女人", "男子", "女子", "男孩", "女孩", "少年", "少女", "老人", "老者", "青年", "中年人", "小孩", "孩子",
        "父亲", "母亲", "哥哥", "姐姐", "弟弟", "妹妹", "师父", "师傅", "老师", "弟子", "长老", "家老", "掌门", "宗主", "族长")
    private val disallowed = setOf('我', '你', '他', '她', '它', '谁', '某', '这', '那', '不', '没', '未', '别', '听', '据', '传', '向', '对', '让', '被', '与', '和', '是', '又', '便', '就', '只', '都')

    fun find(text: String): List<BookCharacterCandidate> {
        val input = text.take(100_000)
        val found = linkedMapOf<String, MutableSet<String>>()
        var opening = -1
        var closing: Char? = null
        var nested = false
        for ((index, char) in input.withIndex()) {
            if (char == '\n' || char == '\r') { opening = -1; closing = null; nested = false; continue }
            if (opening < 0) {
                pairs[char]?.let { opening = index; closing = it; nested = false }
            } else if (char == closing) {
                val start = opening
                opening = -1; closing = null
                if (nested || index - start <= 1) continue
                val before = input.substring(maxOf(0, start - 80), start).trim()
                    .takeLastWhile { it !in clauseEnds }
                val after = input.substring(index + 1, minOf(input.length, index + 81)).trimStart()
                val front = leading.find(before)?.groupValues?.get(1)?.takeIf(::eligible)
                val back = trailing.find(after)?.groupValues?.get(1)?.takeIf(::eligible)
                if (front != null && back != null && front != back) continue
                val name = front ?: back ?: continue
                if (name !in found && found.size >= 100) continue
                val quote = input.substring(start + 1, index).trim()
                if (quote.none { it.isLetterOrDigit() }) continue
                val digest = MessageDigest.getInstance("SHA-256").digest((name + "\n" + quote).toByteArray())
                    .joinToString("") { "%02x".format(it) }
                val evidence = found.getOrPut(name) { linkedSetOf() }
                if (evidence.size < 3) evidence += digest
            } else if (char in pairs) nested = true
        }
        return found.map { (name, evidence) -> BookCharacterCandidate(name, evidence.toList()) }
    }

    private fun eligible(name: String) = name !in generic && name.none { it in disallowed } &&
        !name.endsWith("人") && !name.endsWith("们") && !name.endsWith("声")
}
