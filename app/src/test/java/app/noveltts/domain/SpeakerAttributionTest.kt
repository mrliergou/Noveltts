package app.noveltts.domain

import app.noveltts.data.config.RulesImport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerAttributionTest {
    private val defaultVoices = BuiltInRoleSettings().withVoices("narrator", "dialogue")

    private fun auto(name: String, pattern: String = name, voice: String = name) =
        RoleRule(id = name, name = name, pattern = pattern, voiceIds = listOf(voice), matchScope = RoleMatchScope.AUTO)

    private val yixin = auto("易心")
    private val xushan = auto("许山")
    private val both = listOf(yixin, xushan)

    private fun build(text: String, roles: List<RoleRule> = both, policy: UnattributedPolicy = UnattributedPolicy.INHERIT) =
        TextPipeline.build(text, defaultVoices, roles, emptyList(), true, unattributedPolicy = policy)

    private fun quoteVoices(result: TextPipelineResult): List<String?> = result.segments.filter { it.isDialogue }
        .groupBy { it.id.split(':')[1] }.values.map { segments ->
            assertEquals("同一句引语必须由同一个音色读完", 1, segments.map { it.voiceId }.distinct().size)
            segments.first().voiceId
        }

    private fun dialogue(result: TextPipelineResult) = result.segments.filter { it.isDialogue }

    @Test
    fun elderShortNameWideAliasesAndEmphaticShoutsAttributeAccurately() {
        fun elderVoices(pattern: String, bookAliases: List<String>, separate: Boolean): List<String?> {
            val book = BookRoleProfile(
                id = "book", name = "sample",
                characters = listOf(BookCharacter(id = "elder", name = "学堂家老", aliases = bookAliases, voiceId = "bookVoice")),
            )
            val rules = book.withRules(RuleSet(items = listOf(auto("配角", pattern, "globalVoice"), auto("古月方正", voice = "guest"))), "dialogue")
            val paragraphs = listOf(
                "　　“唉……”学堂家老深深地叹了一口气，又喊道，“下一位，古月方正。”",
                "　　却无人应答。",
                "　　“古月方正！”家老大喝，声音在溶洞中嗡嗡回响。",
            )
            return (if (separate) paragraphs else listOf(paragraphs.joinToString("\n"))).flatMap { input ->
                val result = TextPipeline.build(
                    input, defaultVoices, rules.items, emptyList(), true,
                    roleGroups = rules.groups, unattributedPolicy = UnattributedPolicy.DEFAULT_VOICE,
                    preferredRoleIds = book.characters.map { book.roleId(it.id) },
                )
                quoteVoices(result)
            }
        }
        val shared = listOf("bookVoice", "bookVoice", "globalVoice")
        for (separate in listOf(true, false)) {
            assertEquals(shared, elderVoices("家老｜学堂家老", emptyList(), separate))
            assertEquals(shared, elderVoices("家老|学堂家老", emptyList(), separate))
            assertEquals(List(3) { "bookVoice" }, elderVoices("家老｜学堂家老", listOf("家老"), separate))
        }

        val wideRole = auto("长者", pattern = "师父｜许山")
        assertEquals(listOf("长者"), quoteVoices(build("“在！”许山回答。", listOf(wideRole))))
        for (verb in listOf("大喝", "大喝道")) {
            assertEquals("许山", dialogue(build("“易心！”许山$verb，声音在洞中回响。")).single().voiceId)
            assertEquals(listOf("dialogue"), quoteVoices(build("“好！”有人对许山$verb。")))
            assertEquals(listOf("dialogue"), quoteVoices(build("“好！”许山没有$verb。")))
        }
    }

    @Test
    fun sampleChapterLeadInsContinuationsListenersAndEdgeCases() {
        val text = requireNotNull(javaClass.getResource("/samples/xuanhuan-dialogue.txt")).readText()
        val linzhou = auto("林舟")
        val luyuan = auto("陆渊")
        val result = build(text, listOf(linzhou, luyuan))
        val l = "林舟"
        val u = "陆渊"
        assertEquals(listOf(l, l, l, u, l, u, l, l, l, u, l, l, l, u, l, l, u, l, l), quoteVoices(result))
        assertTrue(result.segments.filterNot { it.isDialogue }.all { it.voiceId == "narrator" && it.roleName == null })

        assertEquals(listOf("许山"), quoteVoices(build("许山沉思道：“这件事不急。”")))
        assertEquals(listOf("许山"), quoteVoices(build("“那也就是说，你没见到？”许山问。")))
        assertEquals(listOf("dialogue"), quoteVoices(build("易心停下脚步，就听到耳边传来长兄的声音：“走吧。”")))
        assertEquals(listOf("许山"), quoteVoices(build("易心听见许山的声音：“走吧。”")))
        assertEquals(listOf("dialogue"), quoteVoices(build("易心没有听见许山的声音：“走吧。”")))
        assertEquals(listOf("易心", "易心"), quoteVoices(build("“弟子想一同前去。”易心诚恳道，“弟子自知帮不上忙。”")))
        assertEquals(listOf("易心", "易心"), quoteVoices(build("易心道：“我早就习惯了。”\n“不知道何时启程？”")))
        assertEquals(listOf("易心", "dialogue"), quoteVoices(build("易心道：“我早就习惯了。”\n“不知道何时启程？”", policy = UnattributedPolicy.DEFAULT_VOICE)))
        assertEquals(listOf("易心", "dialogue"), quoteVoices(build("易心道：“走吧。”\n两人沉默了许久。\n“到了。”")))
        assertEquals(listOf("易心", "许山", "易心"), quoteVoices(build("易心道：“师尊。”\n许山道：“嗯。”\n“许山，你要去哪？”")))
        assertEquals(listOf("dialogue"), quoteVoices(build("“你错了。”许山闻言一愣。")))
        assertEquals(listOf("易心", "许山", "易心"), quoteVoices(build("易心道：「走吧。」\n许山道：『好。』\n易心道：\"嗯。\"")))

        val master = auto("许山", pattern = RoleAliases.encode(listOf("许山", "师尊")))
        assertEquals(listOf("许山"), quoteVoices(build("师尊沉思道：“这件事不急。”", listOf(yixin, master))))
        assertNull(RoleAliases.decode("许山|师.*"))

        val imported = RulesImport.previewRoles(RulesImport.exportRoles(RuleSet(items = listOf(yixin))), emptyList(), emptyList())
        assertEquals(RoleMatchScope.AUTO, imported.entries.single().rule.matchScope)
        assertEquals(UnattributedPolicy.DEFAULT_VOICE, UnattributedPolicy.fromStorage(" default_voice "))
    }

    @Test
    fun romanceSampleHandlesMixedQuotesReactionsListenersAndMultiSpeakerFlow() {
        val text = requireNotNull(javaClass.getResource("/samples/romance-dialogue.txt")).readText()
        val g = "顾辰"
        val s = "苏婉"
        val a = "林阿姨"
        val result = build(text, listOf(auto(g), auto(s), auto(a)))
        assertEquals(listOf(g, s, g, s, s, g, s, g, g, a, g, a, s, g, g, s), quoteVoices(result))
        assertTrue(result.segments.filterNot { it.isDialogue }.all { it.voiceId == "narrator" && it.roleName == null })
    }

    @Test
    fun precisionInvariantsAndIndependentParagraphRequestBoundaries() {
        fun planInvariant(input: String, roles: List<RoleRule> = SpeakerPrecisionTest.roles("base")) =
            TextPipeline.build(input, defaultVoices, roles, emptyList(), true)

        val ids = setOf("S03", "S06", "A01", "A02", "A03", "A07", "T14")
        SpeakerPrecisionTest.rows().filter { it[0] in ids }.forEach { row ->
            val rowText = row[6].replace("\\n", "\n")
            val roles = SpeakerPrecisionTest.roles(row[2])
            assertEquals(row[0], planInvariant(rowText, roles), planInvariant(rowText, roles.reversed()))
        }

        val zero = RoleRule(id = "zero", name = "zero", pattern = "(?=许)", voiceIds = listOf("zero"), matchScope = RoleMatchScope.AUTO)
        assertEquals(planInvariant("许山说道：“好。”"), planInvariant("许山说道：“好。”", listOf(zero) + SpeakerPrecisionTest.roles("base")))

        val narration = "易心" + "也".repeat(100_000) + "说道："
        val oversize = planInvariant(narration + "“好。”")
        assertEquals(listOf("dialogue"), oversize.segments.filter { it.isDialogue }.map { it.voiceId })

        // Independent paragraph requests lose unnamed speaker continuation across separate calls
        assertEquals(listOf("易心"), quoteVoices(build("易心道：“走吧。”")))
        assertEquals(listOf("dialogue"), quoteVoices(build("“到了。”")))
    }
}
