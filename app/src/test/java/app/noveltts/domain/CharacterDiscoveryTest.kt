package app.noveltts.domain

import org.junit.Assert.*
import org.junit.Test

class CharacterDiscoveryTest {
    @Test fun directLeadingAndTrailingNamesProduceHashedEvidence() {
        val found = CharacterDiscovery.find("张三说道：“出发吧。”\n“好的。”李四答道。\n方源冷冷说：“等等。”")
        assertEquals(listOf("张三", "李四", "方源"), found.map { it.name })
        assertTrue(found.all { it.evidence.single().matches(Regex("[a-f0-9]{64}")) })
    }
    @Test fun repeatedQuotesDoNotInflateEvidence() {
        val found = CharacterDiscovery.find("张三说：“你好。”\n".repeat(8) + "张三问：“去哪里？”")
        assertEquals(1, found.size); assertEquals(2, found.single().evidence.size)
    }
    @Test fun listenersNegationReportedSpeechGenericNamesAndActionsAreExcluded() {
        val input = listOf("张三对李四说：“你好。”", "他问：“你好。”", "众人说：“你好。”", "张三没说：“你好。”",
            "听李四说：“你好。”", "少年说：“你好。”", "张三笑了：“你好。”", "张三告诉李四说：“你好。”").joinToString("\n")
        assertTrue(CharacterDiscovery.find(input).isEmpty())
    }
    @Test fun conflictingUnclosedNestedAndCrossLineQuotesAreExcluded() {
        assertTrue(CharacterDiscovery.find("张三说：“你好。”李四说。\n王五说：“没结束\n赵六说：“里面有「嵌套」。 ”").isEmpty())
    }
    @Test fun absentOrDisabledBookNeverChangesPlanning() {
        assertEquals(emptyList<BookCharacterCandidate>(), CharacterDiscovery.find("这里只是一段没有引语的旁白。"))
        assertFalse(BookRoleProfile(name="book").discoverCharacters)
    }

    @Test fun mansionAndRomanceSamplesDiscoverExpectedSpeakersWithoutInventedNames() {
        val mansion = requireNotNull(javaClass.getResource("/samples/mansion-discovery.txt")).readText()
        assertEquals(setOf("叔父", "伯母", "陈嬷嬷"), CharacterDiscovery.find(mansion).map { it.name }.toSet())

        val romance = requireNotNull(javaClass.getResource("/samples/romance-dialogue.txt")).readText()
        assertEquals(setOf("苏婉", "林阿姨", "顾辰"), CharacterDiscovery.find(romance).map { it.name }.toSet())
    }

    @Test fun speechModifiersAndInflectionsDoNotBecomePartOfNames() {
        val input = "“先去安排。”舅父冷哼道。\n“房间备好了。”沈嬷嬷殷勤地介绍着。\n" +
            "沈嬷嬷呵呵地笑起来：“应该的。”"
        assertEquals(listOf("舅父", "沈嬷嬷"), CharacterDiscovery.find(input).map { it.name })
    }

    @Test fun customSpeechMannerTitlesAndCrowdCuesAreSharedWithCandidateDiscovery() {
        val words = CueWords.of(
            CueGroup.SPEECH_VERBS to CueGroupPatch(added = listOf("打字道", "请求道")),
            CueGroup.MANNER_MODIFIERS to CueGroupPatch(added = listOf("敲键盘", "没好气")),
            CueGroup.TITLES to CueGroupPatch(added = listOf("执事")),
            CueGroup.CROWD_CUES to CueGroupPatch(added = listOf("公屏")),
        )
        assertEquals(listOf("张三"), CharacterDiscovery.find("张三敲键盘打字道：“出发。”", words = words).map { it.name })
        assertEquals(listOf("张三"), CharacterDiscovery.find("张三没好气请求道：“快点。”", words = words).map { it.name })
        assertTrue(CharacterDiscovery.find("张三没有打字道：“出发。”", words = words).isEmpty())
        assertEquals(listOf("陆野"), CharacterDiscovery.find("执事陆野说道：“集合。”", words = words).map { it.name })
        assertTrue(CharacterDiscovery.isFastTrackName("张三执事", words))
        assertTrue(CharacterDiscovery.find("公屏说道：“刷起来。”", words = words).isEmpty())
    }

    @Test fun namedReactionCanLeadDirectSpeechAcrossOneComma() {
        val input = "舅母神情一松，笑起来：“坐下吧。”\n张三语气不变，又道：“等等。”"
        assertEquals(listOf("舅母", "张三"), CharacterDiscovery.find(input).map { it.name })
    }

    @Test fun reactionsDoNotBorrowListenersOrCrossQuotesSentencesOrRequests() {
        val input = listOf("张三对李四笑起来：“坐下吧。”", "舅母看向李四，笑起来：“坐下吧。”",
            "舅母神情一松。笑起来：“坐下吧。”", "舅母神情一松，李四笑起来：“坐下吧。”",
            "舅母没有笑起来：“坐下吧。”", "“舅母神情一松，”笑起来：“坐下吧。”")
        assertEquals(listOf("李四"), CharacterDiscovery.find(input.joinToString("\n")).map { it.name })
        assertTrue(CharacterDiscovery.find("舅母神情一松，").isEmpty())
        assertTrue(CharacterDiscovery.find("笑起来：“坐下吧。”").isEmpty())
        assertTrue(CharacterDiscovery.find("舅母神情一松，笑起来：\n“坐下吧。”").isEmpty())
    }

    @Test fun verbsAdverbsAndParticleSuffixesDoNotBecomeFakeNames() {
        val pureGarbage = listOf(
            "承认道：“确实如此。”",
            "解释道：“其实不是那样。”",
            "反问道：“你确定吗？”",
            "惊讶地说道：“竟然是真的！”",
            "片刻之后，解释道：“我早就知道了。”",
            "听完这话，反问道：“那又如何？”",
            "抬起头，惊讶地问道：“你怎么来了？”",
            "“嗯，”承认道，“是我做的。”",
        ).joinToString("\n")
        assertTrue(CharacterDiscovery.find(pureGarbage).isEmpty())

        val recovered = listOf(
            "陆离也说道：“先去看看情况。”",
            "小智惊讶地问道：“这是什么精灵？”",
            "大木博士推了推眼镜，笑着说道：“这是图鉴。”",
            "小霞双手叉腰，反问道：“你又忘带了吗？”",
            "“快看！”小刚兴奋地喊道。",
            "陆离点了点头，解释道：“这次稳了。”",
            "但林默无奈道：“那就出发吧。”",
            "“请讲。”苏辰忙道。",
            "苏辰神情严肃地道：“不能大意。”",
        ).joinToString("\n")
        assertEquals(listOf("陆离", "小智", "大木博士", "小霞", "小刚", "林默", "苏辰"), CharacterDiscovery.find(recovered).map { it.name })
    }

    @Test fun knownEntityAnchoringAppositivesMorphologyAndInlineQuotes() {
        val deviceNoise = listOf(
            "主动道：“我来帮忙。”",
            "大伯也咽了口唾沫，结巴道：“应该不是吧。”",
            "助手‘啪’地立正，敬礼道：“是！”",
            "分析员激动无比，九十度鞠躬道：“感谢您！”",
            "陆野给“战斗之人”的评论点了个赞。",
            "咬牙道：“绝不认输！”",
            "冷静道：“先别慌。”",
        ).joinToString("\n")
        assertTrue(CharacterDiscovery.find(deviceNoise).isEmpty())

        // ABB without 地 (乐呵呵道), degree adverbs (很), and appositive occupation + proper name (教职工陆野)
        val morph = listOf(
            "“有第二次，就有第三次嘛。”经理乐呵呵道，“您一看就是冠军的料。”",
            "小胖子很无奈道：“我真不是故意的。”",
            "教职工陆野道：“同学们安静一下。”",
            "董进咬牙道：“这次一定要赢！”",
            "江宸讪笑道：“不好意思。”",
        ).joinToString("\n")
        assertEquals(listOf("经理", "小胖子", "陆野", "董进", "江宸"), CharacterDiscovery.find(morph).map { it.name })

        // Known characters anchor modifiers and appended titles so they never split into duplicate characters
        val anchored = listOf(
            "“把剧毒宝珠给我装起来！”陆野硬气道。",
            "小胖子很惊讶地道：“真的吗？”",
            "杜鹃老师笑道：“开始上课吧。”",
            "教职工陆野说道：“准备出发。”",
        ).joinToString("\n")
        assertTrue(CharacterDiscovery.find(anchored, knownNames = setOf("陆野", "小胖子", "杜鹃")).isEmpty())

        // Tier-S fast-track vs Tier-B (>= 2 hits)
        assertTrue(CharacterDiscovery.isFastTrackName("陆野"))
        assertTrue(CharacterDiscovery.isFastTrackName("梁大佑"))
        assertTrue(CharacterDiscovery.isFastTrackName("山梨博士"))
        assertTrue(CharacterDiscovery.isFastTrackName("阿速"))
        assertTrue(CharacterDiscovery.isFastTrackName("小胖子"))
        assertTrue(CharacterDiscovery.isFastTrackName("常磐丁香"))
        assertFalse(CharacterDiscovery.isFastTrackName("铁旋"))
        assertFalse(CharacterDiscovery.isFastTrackName("教职工"))
        assertFalse(CharacterDiscovery.isFastTrackName("助手"))
        assertFalse(CharacterDiscovery.isFastTrackName("会计"))
        // Regression: 第 / 五 from compound surname 第五 must not be treated as single-char surnames
        assertFalse(CharacterDiscovery.isFastTrackName("第五"))
        assertFalse(CharacterDiscovery.isFastTrackName("五步"))
        assertTrue(CharacterDiscovery.isFastTrackName("第五明"))
    }
}
