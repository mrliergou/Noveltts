package app.noveltts.domain

/**
 * 严格防误触发的章节标题检测器（纯 Kotlin，无外部依赖）。
 *
 * 宁漏勿误：只有非对话、不含引号、行首强锚定、长度 <= 36 字且不含正文叙述虚词/句中标点的独立标题行才命中。
 */
object ChapterTitleDetector {
    private const val MAX_TITLE_LENGTH = 36

    private val QUOTE_CHARS = setOf('“', '”', '「', '」', '『', '』', '"')

    private val CHAPTER_HEAD = Regex(
        "^(?:正文\\s*)?第\\s*[0-9０-９零一二三四五六七八九十百千万两〇]{1,7}\\s*[章回节卷集幕部](.*)$",
    )

    /** 紧跟在「第XX章」后的正文叙述虚词/动词，命中则判定为普通正文而非章节标题。 */
    private val NARRATIVE_FOLLOW = Regex(
        "^(?:的|里|中|内|外|上|下|前|后|是|有|写|说|讲|就|才|都|也|还|已|已经|开始|结束|完|被|让|把|给|和|与|或|到|在|从|比|很|太|真|好|挺|非常|特别|内容|情节|剧情|故事)",
    )

    /** 句中标点（不含允许的冒号/破折号/书名号/括号分隔符）。 */
    private val MID_SENTENCE_PUNCT = setOf('，', ',', '；', ';', '、', '…')

    private val TERMINAL_PUNCT = setOf('。', '！', '!', '？', '?')

    fun isChapterTitle(rawText: String, isDialogue: Boolean = false): Boolean {
        if (isDialogue) return false
        val text = rawText.trim()
        if (text.isEmpty() || text.length > MAX_TITLE_LENGTH) return false
        if (text.any { it in QUOTE_CHARS }) return false

        val match = CHAPTER_HEAD.matchEntire(text) ?: return false
        val rest = match.groupValues[1]
        if (rest.isEmpty()) return true

        // 紧跟在「章/回/节」后若不是空白或常见标题分隔符，检查是否为正文叙述虚词/动词。
        val first = rest[0]
        val isSeparator = first.isWhitespace() || first in setOf(':', '：', '-', '—', '–', '·', '《', '【', '[', '（', '(')
        if (!isSeparator) {
            if (NARRATIVE_FOLLOW.containsMatchIn(rest)) return false
        }

        // 去掉末尾可能由阅读器补上的单个句末标点后，正文内部不得再出现句中/句末标点。
        val body = if (rest.last() in TERMINAL_PUNCT) rest.dropLast(1) else rest
        if (body.any { it in MID_SENTENCE_PUNCT || it in TERMINAL_PUNCT }) return false
        return true
    }
}
