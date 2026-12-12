package app.noveltts.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterTitleDetectorTest {

    @Test
    fun matchesStandardChapterTitles() {
        val positives = listOf(
            "第1章",
            "第201章 初入常磐森林",
            "第两百零一章：风雨欲来",
            "正文 第三回 风起青萍",
            "第十二节（上）",
            "第1008章——决战之前！",
            "第一卷 少年游",
            "第零章 序幕",
            "第999幕 终局。",
            "第 42 章 《暗夜》",
        )
        positives.forEach { title ->
            assertTrue("Expected chapter title to match: $title", ChapterTitleDetector.isChapterTitle(title, isDialogue = false))
        }
    }

    @Test
    fun rejectsNarrativeSentencesAndDialogues() {
        val negatives = listOf(
            "第一章的内容让我非常震撼",
            "第一章里提到了这件事",
            "第三章写得真好",
            "他翻到第三章，发现里面夹着一张纸",
            "第二章已经结束了。",
            "第一章开始的时候天还是黑的",
            "第5章的剧情，让人意想不到",
            "“第201章 初入常磐森林”",
            "「第一章 序幕」",
            "第1章 这是一个超过三十六个字的超长章节标题用来测试长度上限保护避免把整段正文误判成章节标题",
            "普通旁白段落",
            "",
        )
        negatives.forEach { text ->
            assertFalse("Expected NOT to match: $text", ChapterTitleDetector.isChapterTitle(text, isDialogue = false))
        }
        assertFalse(ChapterTitleDetector.isChapterTitle("第201章 初入常磐森林", isDialogue = true))
    }
}
