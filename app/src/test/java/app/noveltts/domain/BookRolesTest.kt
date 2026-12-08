package app.noveltts.domain

import app.noveltts.data.config.ReadingSnapshot
import app.noveltts.data.voicepack.VoiceDescriptor
import org.junit.Assert.*
import org.junit.Test

class BookRolesTest {
    private val a = "noveltts:pack:fake:a"
    private val b = "noveltts:pack:fake:b"
    private val fallback = "noveltts:pack:fake:default"
    private fun voice(id: String) = VoiceDescriptor(id, "pack", "pack", "fake", id, id, id, "zh-CN",
        0, false, 24000, 1f, 1f, 1f, "", false, true, null)
    private fun book() = BookRoleProfile(id = "book", name = "测试", voicePool = listOf(a, b),
        characters = listOf("易心", "许山", "林越", "李明", "王林").mapIndexed { i, name -> BookCharacter("c$i", name) })
    private fun plan(book: BookRoleProfile?, voices: List<VoiceDescriptor> = listOf(voice(a), voice(b), voice(fallback)),
        roles: RuleSet<RoleRule> = RuleSet(emptyList(), emptyList()), text: String = "易心说：“你好。”") = SynthesisPlanBuilder.build(
        text, BuiltInRoleSettings().withVoices(fallback, fallback), roles, RuleSet(emptyList(), emptyList()), true, voices, book = book)

    @Test fun firstAllocationUsesUnusedThenLeastUsedInPoolOrder() {
        val assigned = book().assignPending(setOf(a, b))
        assertEquals(listOf(a, b, a, b, a), assigned.characters.map { it.voiceId })
        assertEquals(assigned, assigned.assignPending(setOf(a, b)))
    }
    @Test fun emptyOrUnavailablePoolWaitsWithoutPermanentDefaultBinding() {
        val initial = book().copy(voicePool = emptyList())
        assertSame(initial, initial.assignPending(setOf(a, b)))
        assertTrue(initial.characters.all { it.voiceId.isBlank() })
    }
    @Test fun unavailablePoolAndReappearanceAllocateOnlyOnce() {
        val initial = book()
        assertSame(initial, initial.assignPending(emptySet()))
        val assigned = initial.assignPending(setOf(b))
        assertTrue(assigned.characters.all { it.voiceId == b })
        assertEquals(assigned, assigned.assignPending(setOf(a, b)))
    }
    @Test fun removingReorderingOrDisablingPoolNeverRewritesExistingBindings() {
        val assigned = book().assignPending(setOf(a, b))
        listOf(listOf(b, a), listOf(b), emptyList()).forEach { pool ->
            assertEquals(assigned.characters, assigned.copy(voicePool = pool).assignPending(setOf(b)).characters)
        }
    }
    @Test fun fixedAndDefaultModesAreNeverAutomaticallyAssigned() {
        val source = book().copy(characters = listOf(BookCharacter(name = "手动", voiceId = a, voiceMode = BookVoiceMode.FIXED),
            BookCharacter(name = "默认", voiceMode = BookVoiceMode.DEFAULT), BookCharacter(name = "新人物")))
        val assigned = source.assignPending(setOf(a, b)).characters
        assertEquals(listOf(a, "", b), assigned.map { it.voiceId })
    }
    @Test fun sameNameInAnotherBookUsesIndependentBinding() {
        val first = book().copy(characters = listOf(BookCharacter("c", "易心", voiceId = a)))
        val second = first.copy(id = "second", characters = listOf(BookCharacter("c", "易心", voiceId = b)))
        assertEquals(a, plan(first).segments.single { it.segment.isDialogue }.voice.systemName)
        assertEquals(b, plan(second).segments.single { it.segment.isDialogue }.voice.systemName)
        assertNotEquals(plan(first).segments.last().segment.roleId, plan(second).segments.last().segment.roleId)
    }
    @Test fun missingVoiceUsesExplicitDefaultAndKeepsRequestedIdentity() {
        val source = book().assignPending(setOf(a, b))
        val segment = plan(source, listOf(voice(b), voice(fallback))).segments.single { it.segment.isDialogue }
        assertEquals(fallback, segment.voice.systemName)
        assertEquals(a, segment.segment.requestedVoiceId)
        assertNotNull(segment.segment.fallbackReason)
        assertEquals(fallback, segment.standbyVoice!!.systemName)
        assertTrue(segment.useDefaultStandby)
        assertEquals(a, plan(source).segments.single { it.segment.isDialogue }.voice.systemName)
        assertEquals(a, source.characters.first().voiceId)
    }
    @Test fun selectedBookTakesPriorityAndOtherGlobalAliasesRemainAvailable() {
        val source = book().copy(characters = listOf(BookCharacter("c", "易心", listOf("小易"), a)))
        val global = RoleRule(id = "global", name = "全局", pattern = RoleAliases.encode(listOf("易心", "小易", "老陈")),
            voiceIds = listOf(b), matchScope = RoleMatchScope.AUTO)
        val rules = RuleSet(listOf(RuleGroup.DEFAULT), listOf(global))
        val result = plan(source, roles = rules, text = "小易说：“你好。”老陈说：“再见。”")
        assertEquals(listOf(a, b), result.segments.filter { it.segment.isDialogue }.map { it.voice.systemName })
        assertEquals(2, source.withRules(rules, fallback).items.size)
        assertEquals(global, rules.items.single())
    }
    @Test fun sharedRoleWorksAcrossBooksAndDoesNotOverrideBookOrDisabledGroup() {
        val source = book().copy(characters = listOf(BookCharacter("c", "易心", voiceId = a)))
        val global = source.globalRoleDraft("c").copy(voiceIds = listOf(b), priority = Int.MAX_VALUE)
        val rules = RuleSet(listOf(RuleGroup.DEFAULT), listOf(global))
        val emptyBook = BookRoleProfile(name = "另一本书")
        assertEquals(b, plan(emptyBook, roles = rules).segments.last().voice.systemName)
        assertEquals(b, plan(null, roles = rules).segments.last().voice.systemName)
        assertEquals(a, plan(source, roles = rules).segments.last().voice.systemName)
        assertEquals(fallback, plan(emptyBook, roles = rules.copy(groups = listOf(RuleGroup.DEFAULT.copy(enabled = false)))).segments.last().voice.systemName)
        assertEquals(fallback, plan(emptyBook, roles = rules.copy(items = listOf(global.copy(enabled = false)))).segments.last().voice.systemName)
    }
    @Test fun globalRegexAndLegacyRulesCannotOverrideBookMention() {
        val source = book().copy(characters = listOf(BookCharacter("c", "易心", voiceId = a)))
        val global = RoleRule(name = "全局", pattern = "易.说", voiceIds = listOf(b), matchScope = RoleMatchScope.AUTO)
        val legacy = global.copy(id = "legacy", pattern = ".+", matchScope = RoleMatchScope.SEGMENT, priority = Int.MAX_VALUE)
        val result = plan(source, roles = RuleSet(items = listOf(global, legacy)))
        assertEquals(a, result.segments.last().voice.systemName)
        assertEquals(source.roleId("c"), result.segments.last().segment.roleId)
    }
    @Test fun globalDraftPreservesOriginalBindingAndDoesNotCaptureFallback() {
        val source = book().copy(characters = listOf(BookCharacter("c", "易心", listOf("小易"), "unavailable")))
        val draft = source.globalRoleDraft("c")
        assertEquals(listOf("易心", "小易"), RoleAliases.decode(draft.pattern))
        assertEquals(listOf("unavailable"), draft.voiceIds)
        assertEquals(draft.id, source.globalRoleDraft("c").id)
        assertNotEquals(source.roleId("c"), draft.id)
        assertEquals("unavailable", source.characters.single().voiceId)
        for (character in listOf(source.characters.single().copy(voiceMode = BookVoiceMode.DEFAULT),
            source.characters.single().copy(voiceId = ""))) {
            val unbound = source.copy(characters = listOf(character)).globalRoleDraft("c")
            assertTrue(unbound.voiceIds.isEmpty())
            assertNotNull(RuleValidation.roleError(unbound))
        }
    }
    @Test fun reassignPoolCharactersUpdatesOnlyPoolModeAndPreservesFixedAndDefault() {
        val c = "noveltts:pack:fake:c"
        val source = BookRoleProfile(
            id = "book",
            name = "测试",
            voicePool = listOf(c),
            characters = listOf(
                BookCharacter("c1", "方源", voiceId = a, voiceMode = BookVoiceMode.POOL),
                BookCharacter("c2", "手动", voiceId = b, voiceMode = BookVoiceMode.FIXED),
                BookCharacter("c3", "默认", voiceId = "", voiceMode = BookVoiceMode.DEFAULT),
            ),
        )
        val reassigned = source.reassignPoolCharacters(setOf(a, b, c))
        assertEquals(listOf(c, b, ""), reassigned.characters.map { it.voiceId })
    }
    @Test fun noBookKeepsLegacyRuleAndFallbackPolicy() {
        val global = RoleRule(name = "易心", pattern = RoleAliases.encode(listOf("易心")), voiceIds = listOf(b), matchScope = RoleMatchScope.AUTO)
        val result = plan(null, roles = RuleSet(listOf(RuleGroup.DEFAULT), listOf(global)))
        val dialogue = result.segments.single { it.segment.isDialogue }
        assertEquals(b, dialogue.voice.systemName)
        assertFalse(dialogue.useDefaultStandby)
        assertNull(dialogue.standbyVoice)
    }
    @Test fun defaultAndUnboundCharactersStillMatchByName() {
        listOf(BookVoiceMode.DEFAULT, BookVoiceMode.POOL).forEach { mode ->
            val source = book().copy(characters = listOf(BookCharacter("c", "易心", voiceMode = mode)))
            val segment = plan(source).segments.single { it.segment.isDialogue }
            assertEquals(source.roleId("c"), segment.segment.roleId)
            assertEquals(fallback, segment.voice.systemName)
        }
    }
    @Test fun persistedPlanKeepsBookIdentityAndUsesRecoveredOriginalVoice() {
        val source = book().assignPending(setOf(a, b))
        val before = plan(source, listOf(voice(fallback))).segments
        val restored = ReadingSnapshot.decode(ReadingSnapshot.encode(before), listOf(voice(a), voice(b), voice(fallback)), b, b)
        val dialogue = restored.single { it.segment.isDialogue }
        assertEquals(a, dialogue.voice.systemName)
        assertNull(dialogue.segment.fallbackReason)
        assertEquals(source.roleId("c0"), dialogue.segment.roleId)
        assertEquals(fallback, dialogue.standbyVoice!!.systemName)
        assertEquals(before.map { it.segment.text }, restored.map { it.segment.text })
    }
    @Test fun sharedSnapshotRemainsFrozenAfterSwitchingBook() {
        var library = BookLibrary(listOf(book().assignPending(setOf(a, b))), "book")
        val snapshot = SynthesisPlanBuilder.Snapshot("易心说：“你好。”", BuiltInRoleSettings().withVoices(fallback, fallback),
            RuleSet(emptyList(), emptyList()), RuleSet(emptyList(), emptyList()), true, listOf(voice(a), voice(b), voice(fallback)), 500,
            UnattributedPolicy.DEFAULT, library.activeBook)
        library = library.copy(activeBookId = "")
        assertNull(library.activeBook)
        assertEquals(a, snapshot.build().segments.single { it.segment.isDialogue }.voice.systemName)
    }
}
