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
}
