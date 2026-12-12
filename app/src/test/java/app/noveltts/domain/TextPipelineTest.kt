package app.noveltts.domain

import app.noveltts.data.backup.BackupManager
import app.noveltts.data.config.ReadingProfile
import app.noveltts.data.config.ReadingProfiles
import app.noveltts.data.config.RulesImport
import app.noveltts.data.config.RulesRepository
import app.noveltts.data.voicepack.VoiceDescriptor
import app.noveltts.engine.RetryPolicy
import app.noveltts.engine.api.AudioBudget
import app.noveltts.engine.api.ResourceLimitException
import app.noveltts.engine.api.SynthesisError
import app.noveltts.engine.api.SynthesisParameters
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TextPipelineTest {
    private val voices = BuiltInRoleSettings().withVoices("narrator", "dialogue")
    private val tuned = BuiltInRoleSettings(
        narrator = RolePlaybackSettings("narrator", rate = 1.2f, pitch = 0.9f, volume = 0.8f),
        dialogue = RolePlaybackSettings("dialogue", rate = 0.8f, pitch = 1.1f, volume = 0.7f),
    )

    private fun voice(id: String, usable: Boolean = true) = VoiceDescriptor(
        id, "pack", "pack", "fake", id, id, id, "zh-CN", 0, false, 24000, 1f, 1f, 1f, "", false, usable, null,
    )

    @Test
    fun quotesRolesPriorityRotationGroupsAndPunctuationFilter() {
        val basic = TextPipeline.build("小明说：“你好。”\n“我是小红！”", voices, emptyList(), emptyList(), true)
        assertEquals(listOf(false, true, true), basic.segments.map { it.isDialogue })
        assertEquals(listOf("narrator", "dialogue", "dialogue"), basic.segments.map { it.voiceId })

        val priority = TextPipeline.build(
            "“我是小红！”",
            voices,
            listOf(
                RoleRule(name = "普通", pattern = "小红", voiceIds = listOf("role-low"), priority = 1),
                RoleRule(name = "主角", pattern = "小红", voiceIds = listOf("role-high"), priority = 99),
            ),
            emptyList(),
            true,
        )
        assertEquals("role-high", priority.segments.single().voiceId)
        assertEquals("主角", priority.segments.single().roleName)

        assertTrue(TextPipeline.build("……", voices, emptyList(), emptyList(), true).segments.isEmpty())
        assertEquals(1, TextPipeline.build("……", voices, emptyList(), emptyList(), false).segments.size)

        val roundRobin = TextPipeline.build(
            "“小红。”“小红！”“小红？”",
            voices,
            listOf(RoleRule(name = "小红", pattern = "小红", voiceIds = listOf("voice-a", "voice-b"), voiceSelectionMode = VoiceSelectionMode.ROUND_ROBIN)),
            emptyList(),
            true,
        )
        assertEquals(listOf("voice-a", "voice-b", "voice-a"), roundRobin.segments.map { it.voiceId })

        val invalidRegex = TextPipeline.build("“甲。”“乙。”", voices, listOf(RoleRule(name = "坏", pattern = "(", voiceIds = listOf("v"))), emptyList(), true)
        assertEquals(1, invalidRegex.issues.size)
        assertEquals(listOf("dialogue", "dialogue"), invalidRegex.segments.map { it.voiceId })

        val disabledGroup = TextPipeline.build(
            "“小红。”",
            voices,
            listOf(RoleRule(name = "小红", pattern = "小红", voiceIds = listOf("role"), groupId = "off")),
            emptyList(),
            true,
            roleGroups = listOf(RuleGroup(id = "off", name = "停用", enabled = false)),
        )
        assertEquals("dialogue", disabledGroup.segments.single().voiceId)

        fun voiceFor(pattern: String, mode: RoleMatchMode, text: String): String? =
            TextPipeline.build("“$text”", voices, listOf(RoleRule(name = "匹配", pattern = pattern, voiceIds = listOf("hit"), matchMode = mode)), emptyList(), true)
                .segments.single().voiceId
        assertEquals("hit", voiceFor("我是", RoleMatchMode.REGEX_PREFIX, "我是小红"))
        assertEquals("dialogue", voiceFor("小红", RoleMatchMode.REGEX_PREFIX, "我是小红"))
        assertEquals("hit", voiceFor("小红|小绿", RoleMatchMode.REGEX_SUFFIX, "我是小红"))
        assertEquals("hit", voiceFor("我是小红", RoleMatchMode.EXACT, "我是小红"))
        assertEquals("hit", voiceFor("[你好]", RoleMatchMode.LITERAL_EXACT, "[你好]"))
        assertEquals("dialogue", voiceFor("[你好]", RoleMatchMode.LITERAL_EXACT, "你"))
    }

    @Test
    fun replacementsHonorSortOrderGroupsScopesAndSegmentSplitting() {
        val ordered = TextPipeline.build(
            "我今年18岁。",
            voices,
            emptyList(),
            listOf(
                ReplacementRule(name = "年龄", find = "(\\d+)岁", replaceWith = "$1 周岁", isRegex = true, sortIndex = 0),
                ReplacementRule(name = "数字", find = "18", replaceWith = "十八", sortIndex = 1),
            ),
            true,
        )
        assertEquals("我今年十八 周岁。", ordered.transformedText)

        val grouped = TextPipeline.build(
            "A",
            BuiltInRoleSettings(),
            emptyList(),
            listOf(
                ReplacementRule(name = "后组", find = "B", replaceWith = "C", groupId = "later"),
                ReplacementRule(name = "前组", find = "A", replaceWith = "B", groupId = "earlier"),
                ReplacementRule(name = "停用组", find = "C", replaceWith = "D", groupId = "off"),
            ),
            false,
            replacementGroups = listOf(
                RuleGroup(id = "later", name = "后", order = 2),
                RuleGroup(id = "earlier", name = "前", order = 1),
                RuleGroup(id = "off", name = "停用", enabled = false, order = 0),
            ),
        )
        assertEquals("C", grouped.transformedText)

        val role = RoleRule(id = "speaker", name = "角色", pattern = "你好", voiceIds = listOf("a", "b"), voiceSelectionMode = VoiceSelectionMode.ROUND_ROBIN, speechRate = 1.2f)
        val expanded = ReplacementRule(name = "扩展", find = "你好", replaceWith = "长".repeat(210), scope = ReplacementScope.ROLE, targetRoleId = role.id)
        val split = TextPipeline.build("“你好。”“你好。”", voices, listOf(role), listOf(expanded), true, maxSegmentChars = 80)
        assertTrue(split.segments.all { it.text.length <= 80 && it.speechRate == 1.2f })
        assertEquals(listOf("a", "a", "a", "b", "b", "b"), split.segments.map { it.voiceId })

        val badRef = ReplacementRule(name = "bad", find = "(你)", replaceWith = "$2", isRegex = true, scope = ReplacementScope.DIALOGUE)
        val badResult = TextPipeline.build("“你”“你”", voices, emptyList(), listOf(badRef), false)
        assertEquals(listOf("你", "你"), badResult.segments.map { it.text })
        assertEquals(1, badResult.issues.size)
        assertNotNull(RuleValidation.replacementError(badRef))
        assertNull(RuleValidation.replacementError(badRef.copy(find = "(?<name>你)", replaceWith = "\${name}")))
    }

    @Test
    fun builtInRoleMultipliersContextMatchingAndPlanBuilderFallbacks() {
        val text = "旁白内容。“对话内容。”"
        val (narration, dialogue) = TextPipeline.build(text, tuned, emptyList(), emptyList(), true).segments
        assertEquals(listOf("narrator", 1.2f, 0.9f, 0.8f), listOf(narration.voiceId, narration.speechRate, narration.speechPitch, narration.speechVolume))
        assertEquals(listOf("dialogue", 0.8f, 1.1f, 0.7f), listOf(dialogue.voiceId, dialogue.speechRate, dialogue.speechPitch, dialogue.speechVolume))

        val prevRole = RoleRule(id = "r", name = "林黛玉", pattern = "林黛玉", voiceIds = listOf("daiyu"), matchScope = RoleMatchScope.PREVIOUS_NARRATION, contextChars = 30)
        val prevSegs = TextPipeline.build("林黛玉笑道：“你来了。”宝玉点头：“来了。”", tuned, listOf(prevRole), emptyList(), true).segments
        assertEquals(listOf("daiyu", "dialogue"), prevSegs.filter { it.isDialogue }.map { it.voiceId })

        val nextRole = RoleRule(name = "张三", pattern = "张三回答", voiceIds = listOf("zhang"), matchScope = RoleMatchScope.NEXT_NARRATION)
        assertEquals("zhang", TextPipeline.build("“你好。”张三回答。", voices, listOf(nextRole), emptyList(), false).segments.first().voiceId)

        val role = RoleRule(id = "master", name = "许山", pattern = "许山", voiceIds = listOf("bound"), matchScope = RoleMatchScope.AUTO)
        val configured = RuleSet(items = listOf(role))
        val fallback = SynthesisPlanBuilder.build(
            "许山道：“好。”", tuned, configured, RuleSet(), true,
            listOf(voice("narrator"), voice("dialogue"), voice("bound", false)),
        ).segments.single { it.segment.isDialogue }.segment
        assertEquals("dialogue", fallback.voiceId)
        assertEquals("bound", fallback.requestedVoiceId)
        assertNotNull(fallback.fallbackReason)

        val noVoicePlan = SynthesisPlanBuilder.build(
            "许山道：“好。”", tuned, configured, RuleSet(), true,
            listOf(voice("narrator", false), voice("dialogue", false), voice("bound", false)),
        )
        assertTrue(noVoicePlan.segments.isEmpty())
        assertTrue(noVoicePlan.pipeline.segments.all { it.fallbackReason == "没有可用音色" })

        assertEquals(RolePlaybackSettings("v", 1f, 4f, 0f), RolePlaybackSettings("v", Float.NaN, 9f, -1f).normalized())
        val legacyProfile = ReadingProfiles.fromArray(JSONArray().put(JSONObject().put("id", "p").put("name", "旧方案").put("narratorVoice", "n"))).single()
        assertEquals(BuiltInRoleSettings(RolePlaybackSettings("n"), RolePlaybackSettings("")), legacyProfile.builtInRoles)
        val newProfile = ReadingProfile("q", "新方案", "n", "d", "", emptyList(), emptyList(), narratorRate = 1.25f, dialogueVolume = 0.5f)
        assertEquals(listOf(newProfile), ReadingProfiles.decode(ReadingProfiles.encode(listOf(newProfile))))

        val tampered = JSONObject(BackupManager.exportJson(RuleSet(), RuleSet(), emptyMap()))
        tampered.getJSONObject("settings").put("narratorRate", 99).put("dialoguePitch", "fast")
        assertEquals(4f, BackupManager.parse(tampered.toString()).settings["narratorRate"])

        val dir = Files.createTempDirectory("rule-depth").toFile()
        try {
            val repo = RulesRepository(dir)
            val savedRole = RoleRule(name = "张三", pattern = "张三", voiceIds = listOf("voice"), matchScope = RoleMatchScope.NEXT_NARRATION, contextChars = 80, speechRate = 1.2f)
            repo.saveRoles(RuleSet(items = listOf(savedRole)))
            assertEquals(savedRole, repo.loadRoles().items.single())
            assertEquals(savedRole, RulesImport.previewRoles(RulesImport.exportRoles(RuleSet(items = listOf(savedRole))), emptyList(), emptyList()).entries.single().rule)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun resourceBudgetsAndLargeTextBoundsPreventUnboundedExpansion() {
        AudioBudget.check(AudioBudget.SPOOL - 1, 1, AudioBudget.SPOOL, "test")
        assertThrows(ResourceLimitException::class.java) { AudioBudget.check(AudioBudget.SPOOL, 1, AudioBudget.SPOOL, "test") }
        assertThrows(ResourceLimitException::class.java) { AudioBudget.normalizedBytes(100_000_000, 8_000) }
        assertFalse(RetryPolicy(maxAttemptsPerVoice = 5).shouldRetry(SynthesisError.RESOURCE_LIMIT, 1))
        assertFalse(RetryPolicy().allowsStandby(SynthesisError.RESOURCE_LIMIT))

        val rule = ReplacementRule(name = "test", find = "a", replaceWith = "0123456789")
        assertEquals(20, ReplacementBudget(20).replace("aa", rule).length)
        assertThrows(PipelineLimitException::class.java) { ReplacementBudget(19).replace("aa", rule) }
        assertEquals("bbb", ReplacementBudget(workMaximum = 0).replace("aaa", ReplacementRule(name = "same", find = "a", replaceWith = "b")))

        assertThrows(PipelineLimitException::class.java) {
            TextPipeline.build("a".repeat(1_000_001), BuiltInRoleSettings(), emptyList(), emptyList(), false)
        }
        val expRules = (0..22).map { ReplacementRule(name = "$it", find = "a", replaceWith = "aa", sortIndex = it) }
        assertThrows(PipelineLimitException::class.java) {
            TextPipeline.build("a", BuiltInRoleSettings(), emptyList(), expRules, false)
        }

        val longText = "a".repeat(300_000)
        val longResult = TextPipeline.build(longText, BuiltInRoleSettings(), emptyList(), emptyList(), false)
        assertEquals(longText, longResult.segments.joinToString("") { it.text })
        assertTrue(longResult.segments.all { it.text.length <= 500 })

        assertEquals(2f, SynthesisParameters.pitch(4f))
        assertEquals(1f, SynthesisParameters.rate(Float.NaN))
        assertEquals(0f, SynthesisParameters.volume(-2f))

        // Regression: ASCII-only group digits preserve fullwidth digits like ０ after $0, and escaped (?<name>) is rejected
        val fullwidthRule = ReplacementRule(name = "fw", find = "(abc)", replaceWith = "$0０", isRegex = true)
        assertNull(RuleValidation.localReplacementError(fullwidthRule))
        assertEquals("abc０", ReplacementBudget().replace("abc", fullwidthRule))
        val nonMatching = "unchanged-text"
        org.junit.Assert.assertSame(nonMatching, ReplacementBudget().replace(nonMatching, ReplacementRule(name = "miss", find = "xyz", replaceWith = "123")))
        val escapedGroupRule = ReplacementRule(name = "esc", find = "\\(\\?<foo>abc", replaceWith = "\${foo}", isRegex = true)
        assertNotNull(RuleValidation.localReplacementError(escapedGroupRule))
    }
}
