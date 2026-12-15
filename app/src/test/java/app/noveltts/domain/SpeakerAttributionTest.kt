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

    @Test
    fun editableSpeechMannerPossessiveTitlesAndCrowdOverlaysApplyWithoutGuessingListeners() {
        val profile = CueProfile(
            "custom",
            CueWords.of(
                CueGroup.SPEECH_VERBS to CueGroupPatch(added = listOf("打字道", "请求道", "叫喊道"), removed = listOf("曰")),
                CueGroup.MANNER_MODIFIERS to CueGroupPatch(added = listOf("敲键盘", "没好气")),
                CueGroup.SELF_POSSESSIVES to CueGroupPatch(added = listOf("识海")),
                CueGroup.TITLES to CueGroupPatch(added = listOf("执事")),
                CueGroup.CROWD_CUES to CueGroupPatch(added = listOf("公屏")),
            ),
        )
        val single = listOf(auto("易心"))
        fun run(text: String, cues: CueProfile = profile) = TextPipeline.build(
            text, defaultVoices, single, emptyList(), true, unattributedPolicy = UnattributedPolicy.DEFAULT,
            cueWords = cues.words,
        )
        assertEquals("易心", run("易心敲键盘打字道：“好。”").segments.single { it.isDialogue }.roleName)
        assertEquals("易心", run("易心没好气请求道：“快点。”").segments.single { it.isDialogue }.roleName)
        assertEquals("易心", run("易心的识海中涌动：“好。”").segments.single { it.isDialogue }.roleName)
        // Removed built-in verb '曰' no longer triggers HIGH-confidence speech verb match.
        val removedVerb = run("易心曰：“好。”").segments.single { it.isDialogue }
        assertTrue(removedVerb.attribution?.confidence != Confidence.HIGH)
        // Custom title appositive resolves 执事易心 -> 易心 without conflict.
        val withTitle = TextPipeline.build(
            "执事易心说道：“开始吧。”", defaultVoices, listOf(auto("易心"), auto("执事")), emptyList(), true,
            unattributedPolicy = UnattributedPolicy.DEFAULT, cueWords = profile.words,
        )
        assertEquals("易心", withTitle.segments.single { it.isDialogue }.roleName)
        // Custom crowd cue resets carryover in INHERIT mode.
        val crowdReset = TextPipeline.build(
            "易心说道：“开始。”\n公屏瞬间刷屏。\n“太强了！”", defaultVoices, single, emptyList(), true,
            unattributedPolicy = UnattributedPolicy.INHERIT, cueWords = profile.words,
        )
        assertNull(crowdReset.segments.last { it.isDialogue }.roleName)
        // Negation and listener conflicts still blocked cleanly.
        val ambiguous = TextPipeline.build("许山打断易心打字道：“好。”", defaultVoices, both, emptyList(), true,
            unattributedPolicy = UnattributedPolicy.DEFAULT, cueWords = profile.words)
        assertNull(ambiguous.segments.single { it.isDialogue }.roleName)
        assertNull(run("易心没有打字道：“好。”").segments.single { it.isDialogue }.roleName)
        val split = SpeakerAttributor(
            listOf(Regex("易心")), UnattributedPolicy.INHERIT, roleIds = listOf("易心"), cueWords = profile.words,
        )
        assertEquals(0, split.paragraph(listOf(SpeechUnit("易心敲键盘打字道：", false), SpeechUnit("好。", true))).last()?.roleIndex)
        assertNull(split.paragraph(listOf(SpeechUnit("易心没有打字道：", false), SpeechUnit("好。", true))).last()?.takeIf { it.roleIndex == 0 })
    }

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

    @Test
    fun tolerantEmotionPredicatesAppositivesInlineQuotesAndCarryover() {
        val luye = auto("陆野")
        val chihong = auto("赤红")
        val dingxiang = auto("常磐丁香")
        val dujuan = auto("杜鹃")
        val staff = auto("教职工")
        val roles = listOf(luye, chihong, dingxiang, dujuan, staff)

        // Same character keeps consistent voice across arbitrary manner/emotion verbs
        val emotions = listOf(
            "陆野微笑道：“你好。”",
            "“买！”陆野硬气道。",
            "陆野诧异道：“真的吗？”",
            "回复完陆野后，赤红一拍脑袋，惊呼道：“差点忘了！”",
            "“有第二次，就有第三次嘛。”教职工乐呵呵道，“您一看就是冠军。”",
        ).joinToString("\n")
        val emotionResult = build(emotions, roles)
        assertEquals(listOf("陆野", "陆野", "陆野", "赤红", "教职工", "教职工"), quoteVoices(emotionResult))
        assertTrue(dialogue(emotionResult).all { it.attribution?.confidence == Confidence.HIGH })

        // Possessive guard: 陆野的朋友说道 must not attribute to 陆野
        assertEquals(listOf("dialogue"), quoteVoices(build("陆野的朋友说道：“你好。”", roles)))

        // Appositive priority: 教职工陆野 -> 陆野, while standalone 教职工 -> 教职工
        val appositive = "教职工陆野道：“安静。”\n教职工提醒道：“开课了。”"
        assertEquals(listOf("陆野", "教职工"), quoteVoices(build(appositive, roles)))

        // Inline scare-quotes stay narration without switching voices mid-sentence
        val inline = build("挠了挠头，陆野给“战斗之人”的评论点了个赞，顺手点开他的主页。", roles)
        assertTrue(dialogue(inline).isEmpty())
        assertTrue(inline.segments.all { !it.isDialogue && it.voiceId == "narrator" })

        // Narration-only paragraph subject carries over to immediately following bare quote
        val narrationLead = "常磐丁香一愣，望着赤红急匆匆的背影，但还是遗憾地叹了口气。\n“还是，没能把电影的事说出口呢……”"
        assertEquals(listOf("常磐丁香"), quoteVoices(build(narrationLead, roles)))

        // Crowd cue or chapter break clears narration carry-over
        val crowdBreak = "陆野乐呵呵地刷着弹幕。\n“封面通知书。”"
        assertEquals(listOf("dialogue"), quoteVoices(build(crowdBreak, roles)))
        val chapterBreak = "陆野微笑道：“下章见。”\n第十二章 新的开始\n“你好。”"
        assertEquals(listOf("陆野", "dialogue"), quoteVoices(build(chapterBreak, roles)))

        // Cross-request DialogueCarryover + DialogueSessionMemory (external reader per-paragraph flow)
        DialogueSessionMemory.clearAll()
        val rolesSet = RuleSet(items = roles)
        val digest = DialogueSessionMemory.rolesDigest(rolesSet)
        val customCueProfile = CueProfile("test", CueWords.of(CueGroup.SPEECH_VERBS to CueGroupPatch(added = listOf("打字道"))))
        assertTrue(digest != DialogueSessionMemory.rolesDigest(rolesSet, customCueProfile))
        val p1 = TextPipeline.build(
            "常磐丁香一愣，望着赤红急匆匆的背影，叹了口气。",
            defaultVoices, roles, emptyList(), true,
            unattributedPolicy = UnattributedPolicy.INHERIT,
        )
        DialogueSessionMemory.commit("system", "b1", "rev1", digest, p1.nextCarryover, nowMs = 1_000L)
        val carry1 = DialogueSessionMemory.peek("system", "b1", "rev1", digest, nowMs = 2_000L)
        val p2 = TextPipeline.build(
            "“还是，没能说出口呢……”",
            defaultVoices, roles, emptyList(), true,
            unattributedPolicy = UnattributedPolicy.INHERIT,
            carryover = carry1,
        )
        assertEquals(listOf("常磐丁香"), quoteVoices(p2))
        // Expired TTL, backward clock jump, changed book revision, or group toggle invalidates carryover cleanly
        assertNull(DialogueSessionMemory.peek("system", "b1", "rev1", digest, nowMs = 100_000L))
        assertNull(DialogueSessionMemory.peek("system", "b1", "rev1", digest, nowMs = 500L))
        DialogueSessionMemory.commit("system", "b1", "rev1", digest, p2.nextCarryover, nowMs = 2_000L)
        assertNull(DialogueSessionMemory.peek("system", "b1", "rev2", digest, nowMs = 3_000L))
        val toggledGroupDigest = DialogueSessionMemory.rolesDigest(
            RuleSet(groups = listOf(RuleGroup(RuleGroup.DEFAULT_ID, "默认", enabled = false)), items = roles),
        )
        org.junit.Assert.assertNotEquals(digest, toggledGroupDigest)
        DialogueSessionMemory.clearAll()
    }

    @Test
    fun curatedSievesHandleMidClauseInlineSelfPossessiveAddresseeDeterminerAndGuardedPronouns() {
        val fangyuan = auto("方源").copy(voicePreference = VoicePreference.MALE)
        val gushi = auto("女蛊师").copy(voicePreference = VoicePreference.FEMALE)
        val luye = auto("陆野").copy(voicePreference = VoicePreference.MALE)
        val shanli = auto("山梨博士").copy(voicePreference = VoicePreference.MALE)
        val roles = listOf(fangyuan, gushi, luye, shanli)

        // Sieve 1: mid-clause embedded scare-quotes stay narration (0 dialogue segments)
        val inlineTerms = listOf(
            "打开电脑，输入密码“樱岛麻衣”，皮卡丘的动态屏保顿时亮起。",
            "这也是为何陆野总是被观众老爷调侃“下饭”的缘故。",
            "人生就像一个天平，一端放着“现实”，一端放着“内心”。",
            "生活没有准备，就算是“万事俱备”，不是还欠一缕东风么？",
        ).joinToString("\n")
        assertTrue(dialogue(build(inlineTerms, roles)).isEmpty())

        // Sieve 2: self body/mind/voice possessive allowed while other-person possessive stays blocked
        assertEquals(listOf("山梨博士"), quoteVoices(build("山梨博士的眉头舒展：“下午有几门专业课程。”", roles)))
        assertEquals(listOf("方源"), quoteVoices(build("“不过就算是没了，也可以再炼制一只。”可惜之后，方源的心中又不禁涌起一阵壮志豪情。", roles)))
        assertEquals(listOf("dialogue"), quoteVoices(build("方源的朋友说道：“你好。”", roles)))

        // Addressee determiner + new verb (赞道)
        assertEquals(listOf("方源"), quoteVoices(build("“我要购买一些石头。”方源便对那位女蛊师道。", roles)))
        assertEquals(listOf("女蛊师"), quoteVoices(build("“公子好手段！”女蛊师立即开口赞道。", roles)))

        // Sieve 3: gender-aware pronoun coreference (他/她) works across paragraphs
        val pronounFlow = listOf(
            "方源伸出手，目光定定地看着掌心。",
            "耳畔是细雨声，他缓缓地闭上眼，喟然一叹：“五百年的经历，真像是个梦啊。”",
            "女蛊师微笑点头。",
            "“看来这少年赌性不小。”她心中暗暗评价。",
        ).joinToString("\n")
        assertEquals(listOf("方源", "女蛊师"), quoteVoices(build(pronounFlow, roles)))

        // Sieve 3 Guard 1: pronoun targeting a known character as object (他瞪向方源) must NOT attribute to 方源
        val guardObject = "方源走了进来。\n“是你！”他瞪向方源，有些恼怒。"
        assertEquals(listOf("dialogue"), quoteVoices(build(guardObject, roles)))

        // Sieve 3 Guard 2: unknown named subject before pronoun (贾金生的脸上……他背部一挺) must NOT hijack to 方源
        val guardUnknownSubject = "方源看着对面。\n贾金生的脸上顿时流露出惊疑之色，他背部一挺：“你怎么知道？”"
        assertEquals(listOf("dialogue"), quoteVoices(build(guardUnknownSubject, roles)))

        // Sieve 3 Guard 3: opposite-side explicit conflict must block pronoun hijacking
        val guardOppositeConflict = "方源走了进来。\n陌生人说道：“我是陌生人。”他拍了拍桌子。\n他看了看四周。“我也是陌生人。”陌生人笑道。"
        assertEquals(listOf("dialogue", "dialogue"), quoteVoices(build(guardOppositeConflict, roles)))

        // Unknown actor intro resets carryover (走进一位少年 -> bare quote must not inherit 方源)
        val guardUnknownIntro = "方源站在窗边。\n就在这时，房门被轻轻推开，走进一位少年。\n“哥哥，你怎么站在窗边淋雨？”"
        assertEquals(listOf("dialogue"), quoteVoices(build(guardUnknownIntro, roles)))
    }

    @Test
    fun pronounWordBoundariesTraditionalPluralsIntraParagraphAndPriorityGuardsFixI024() {
        val zhou = auto("周明").copy(voicePreference = VoicePreference.MALE)
        val lin = auto("林月").copy(voicePreference = VoicePreference.FEMALE)
        val shen = auto("沈青") // UNSPECIFIED
        val cast = listOf(zhou, lin, shen)

        // 1. I-024: compound words & traditional plurals must NOT trigger single-speaker pronoun attribution or pollute subsequent bare quotes
        assertEquals(
            listOf("周明", "dialogue", "dialogue", "dialogue"),
            quoteVoices(build("周明说道：“快来。”\n他人说道：“等等。”\n“你听错了。”\n“我没听错。”", cast)),
        )
        assertEquals(listOf("周明", "dialogue"), quoteVoices(build("周明说道：“快来。”\n他們回答：“好。”", cast)))
        assertEquals(listOf("林月", "dialogue"), quoteVoices(build("林月说道：“快来。”\n她們回答：“好。”", cast)))
        assertEquals(listOf("周明", "dialogue"), quoteVoices(build("周明说道：“快来。”\n他日再见。“等等。”", cast)))
        assertEquals(listOf("周明", "dialogue"), quoteVoices(build("周明说道：“快来。”\n他乡遇故知。“好巧。”", cast)))
        // True pronoun prefixes remain protected
        assertEquals(listOf("周明", "周明"), quoteVoices(build("周明说道：“快来。”\n他仍然低声道：“等等。”", cast)))
        assertEquals(listOf("周明", "周明"), quoteVoices(build("周明说道：“快来。”\n他认为：“有道理。”", cast)))
        // Joint speech 他和她 must not pick a single character
        assertEquals(listOf("周明", "林月", "dialogue"), quoteVoices(build("周明说道：“走。”\n林月答道：“走。”\n他和她异口同声道：“出发！”", cast)))

        // 2. Same-paragraph prior sentence sole named subject aligns with newline and streamed forms
        assertEquals(listOf("林月"), quoteVoices(build("林月推开门。她轻声说：“进来吧。”", cast)))
        assertEquals(listOf("林月"), quoteVoices(build("林月推开门。\n她轻声说：“进来吧。”", cast)))

        // 3. Foreground UNSPECIFIED actor is never hijacked by an older same-gender pointer
        assertEquals(
            listOf("周明", "dialogue"),
            quoteVoices(build("周明说道：“我先走了。”\n沈青独自站在窗前。\n他低声说：“这里很冷。”", cast)),
        )

        // 4. Two-person known male/female dialogue still leverages grammatical gender disambiguation
        assertEquals(
            listOf("周明", "周明"),
            quoteVoices(build("周明说道：“你来了。”\n林月点了点头。\n他低声说道：“坐吧。”", cast)),
        )

        // 5. Single UNSPECIFIED character cannot absorb consecutive opposite pronouns (他 then 她)
        assertEquals(
            listOf("沈青", "沈青", "dialogue"),
            quoteVoices(build("沈青说道：“你好。”\n他轻声问：“在吗？”\n她低声回答：“在的。”", listOf(shen))),
        )

        // 6. Conflicting front/back pronouns abstain
        assertEquals(
            listOf("周明", "林月", "dialogue"),
            quoteVoices(build("周明说道：“快来。”\n林月说道：“我到了。”\n他低声说：“等等。”她答道。", cast)),
        )
    }
}
