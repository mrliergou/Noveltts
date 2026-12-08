package app.noveltts.domain

import app.noveltts.data.backup.BackupManager
import app.noveltts.data.config.RuleImportStrategy
import app.noveltts.data.config.RulesRepository
import app.noveltts.data.config.RulesStoreException
import app.noveltts.rules.RuleWire
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class GenderHintRulesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun builtinExplicitTitlesHandlePrecedenceAndNeutralTerms() {
        assertEquals(VoicePreference.MALE, GenderHintBuiltin.match(listOf("张先生"))?.preference)
        assertEquals(VoicePreference.MALE, GenderHintBuiltin.match(listOf("大舅父"))?.preference)
        assertEquals(VoicePreference.MALE, GenderHintBuiltin.match(listOf("二师兄"))?.preference)
        assertEquals(VoicePreference.FEMALE, GenderHintBuiltin.match(listOf("三公主"))?.preference)
        assertEquals(VoicePreference.FEMALE, GenderHintBuiltin.match(listOf("伯爵夫人"))?.preference)
        assertEquals(VoicePreference.FEMALE, GenderHintBuiltin.match(listOf("沈嬷嬷"))?.preference)
        assertNull(GenderHintBuiltin.match(listOf("小徒弟")))
        assertNull(GenderHintBuiltin.match(listOf("学堂家老")))
        assertNull(GenderHintBuiltin.match(listOf("陈老师")))
    }

    @Test fun builtinGivenNameCharsStripSurnamesAndAvoidOvermatching() {
        assertEquals(VoicePreference.FEMALE, GenderHintBuiltin.match(listOf("欧阳婉"))?.preference)
        assertEquals(VoicePreference.FEMALE, GenderHintBuiltin.match(listOf("陈婷"))?.preference)
        assertEquals(VoicePreference.MALE, GenderHintBuiltin.match(listOf("司马刚"))?.preference)
        assertEquals(VoicePreference.MALE, GenderHintBuiltin.match(listOf("张伟"))?.preference)
        assertNull(GenderHintBuiltin.match(listOf("姚明")))
        assertNull(GenderHintBuiltin.match(listOf("姬发")))
        assertNull(GenderHintBuiltin.match(listOf("姜子牙")))
        assertNull(GenderHintBuiltin.match(listOf("方源")))
        assertNull(GenderHintBuiltin.match(listOf("凯特")))
        assertNull(GenderHintBuiltin.match(listOf("罗兰")))
        assertNull(GenderHintBuiltin.match(listOf("张刚婉")))
    }

    @Test fun aliasesPreferExplicitTitleAndCancelConflicts() {
        val hint = GenderHintBuiltin.match(listOf("林墨", "大师姐"))
        assertEquals(VoicePreference.FEMALE, hint?.preference)
        assertTrue(hint!!.detail.contains("显性称谓"))
        assertNull(GenderHintBuiltin.match(listOf("二师兄", "大师姐")))
    }

    @Test fun customRulesOverrideBuiltinAndSupportKeywordModesAndRegex() {
        val set = GenderHintSet(
            rules = listOf(
                GenderHintRule(id = "r1", name = "特定字", pattern = "皎｜婉", preference = VoicePreference.FEMALE,
                    matchMode = GenderHintMatchMode.CONTAINS, sortIndex = 0),
                GenderHintRule(id = "r2", name = "正则称号", pattern = "^老祖.*", preference = VoicePreference.MALE,
                    matchMode = GenderHintMatchMode.REGEX, sortIndex = 1),
                GenderHintRule(id = "r3", name = "停用规则", pattern = "陈平", preference = VoicePreference.FEMALE,
                    matchMode = GenderHintMatchMode.LITERAL_EXACT, enabled = false, sortIndex = 2),
            ),
            builtinEnabled = true,
        )
        assertEquals("特定字", GenderHintMatcher.resolve(listOf("林皎"), set)?.sourceName)
        assertEquals(VoicePreference.MALE, GenderHintMatcher.resolve(listOf("老祖宗"), set)?.preference)
        assertNull(GenderHintMatcher.resolve(listOf("陈平"), set))
        assertEquals(VoicePreference.MALE, GenderHintMatcher.resolve(listOf("李公子"), set)?.preference)
        assertNull(GenderHintMatcher.resolve(listOf("李公子"), set.copy(builtinEnabled = false)))
    }

    @Test fun bookPoolAllocationUsesHintOnlyWhenUnspecifiedAndNeverMutatesManualPreference() {
        val male = "noveltts:p:fake:male"
        val female = "noveltts:p:fake:female"
        val genders = mapOf(male to 1, female to 2)
        val book = BookRoleProfile(
            id = "b",
            name = "测试",
            voicePool = listOf(male, female),
            characters = listOf(
                BookCharacter("c1", "林小姐"),
                BookCharacter("c2", "张婉", voicePreference = VoicePreference.ANY),
                BookCharacter("c3", "王刚", voiceId = female),
            ),
        )
        val assigned = book.assignPending(genders.keys, genders, GenderHintSet())
        assertEquals(female, assigned.characters[0].voiceId)
        assertEquals(VoicePreference.UNSPECIFIED, assigned.characters[0].voicePreference)
        assertEquals(male, assigned.characters[1].voiceId)
        assertEquals(female, assigned.characters[2].voiceId)

        val reassigned = assigned.reassignPoolCharacters(genders.keys, genders, GenderHintSet())
        assertEquals(male, reassigned.characters[2].voiceId)
    }

    @Test fun roleTargetNamesSkipsComplexRegex() {
        val simple = RoleRule(name = "林小姐", pattern = "林小姐|大小姐", voiceIds = listOf("v1"), matchScope = RoleMatchScope.AUTO)
        val complex = RoleRule(name = "女侠测试", pattern = "^(?:她|某人)说.*", voiceIds = listOf("v1"), matchScope = RoleMatchScope.AUTO)
        assertEquals(listOf("林小姐", "大小姐"), GenderHintMatcher.roleTargetNames(simple))
        assertEquals(emptyList<String>(), GenderHintMatcher.roleTargetNames(complex))
    }

    @Test fun repositoryBackupAndWireRoundTripGenderHints() {
        val dir = temp.newFolder()
        val repo = RulesRepository(dir)
        assertEquals(GenderHintSet(emptyList(), builtinEnabled = true), repo.loadGenderHints())

        val rule = GenderHintRule(id = "g1", name = "特定", pattern = "皎", preference = VoicePreference.FEMALE)
        repo.upsertGenderHint(rule)
        repo.setBuiltinGenderHintEnabled(false)
        val loaded = repo.loadGenderHints()
        assertFalse(loaded.builtinEnabled)
        assertEquals(listOf(rule), loaded.rules)

        val backup = BackupManager.parse(BackupManager.exportJson(RuleSet(), RuleSet(), emptyMap(), genderHints = loaded))
        assertEquals(loaded, backup.genderHints)

        val skipped = BackupManager.mergeGenderHints(GenderHintSet(builtinEnabled = true), loaded, RuleImportStrategy.SKIP)
        assertTrue(skipped.builtinEnabled)
        assertEquals(listOf(rule), skipped.rules)

        val out = ByteArrayOutputStream()
        RuleWire.write(out, loaded)
        assertEquals(loaded, RuleWire.read(ByteArrayInputStream(out.toByteArray())))

        File(dir, "gender-hints.json").writeText("{broken")
        assertThrows(RulesStoreException::class.java) { repo.loadGenderHints() }
        assertTrue(File(dir, "gender-hints.json.corrupt").isFile)
    }

    @Test fun invalidRegexHintIsRejectedByValidation() {
        val invalid = GenderHintRule(name = "坏正则", pattern = "[abc", preference = VoicePreference.MALE, matchMode = GenderHintMatchMode.REGEX)
        assertNotNull(RuleValidation.genderRuleError(invalid))
    }

    @Test fun genderBatchAndValidationRoundTripThroughRuleWire() {
        fun roundTrip(value: Any): Any {
            val out = ByteArrayOutputStream()
            RuleWire.write(out, value)
            return RuleWire.read(ByteArrayInputStream(out.toByteArray()))
        }
        val regexRule = GenderHintRule(
            id = "rx1",
            name = "正则",
            pattern = "^老祖.*",
            preference = VoicePreference.MALE,
            matchMode = GenderHintMatchMode.REGEX,
        )
        val hintSet = GenderHintSet(rules = listOf(regexRule), builtinEnabled = true)
        val batchWork = RuleWork(
            validation = "genderBatch",
            genderHints = hintSet,
            genderTargets = mapOf("c1" to listOf("老祖宗", "备用").subList(0, 1), "c2" to listOf("林小姐")),
        )
        val receivedBatch = roundTrip(batchWork) as RuleWork
        val batchReply = roundTrip(RuleRuntime.local(receivedBatch)) as RuleReply
        assertEquals(VoicePreference.MALE, batchReply.genderMatches["c1"]?.preference)
        assertEquals(VoicePreference.FEMALE, batchReply.genderMatches["c2"]?.preference)

        val validateWork = RuleWork(validation = "genderRule", genderHints = GenderHintSet(rules = listOf(regexRule)))
        val validateReply = roundTrip(RuleRuntime.local(roundTrip(validateWork) as RuleWork)) as RuleReply
        assertNull(validateReply.validation)
    }
}
