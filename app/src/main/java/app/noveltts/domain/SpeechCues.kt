package app.noveltts.domain

/**
 * Shared Chinese dialogue & speech-cue built-in foundation used by both speaker attribution
 * (known roles) and character discovery (unknown speakers).
 * User-editable cue profiles layer lightweight deltas on top of these authoritative defaults.
 */
internal object SpeechCues {
    val QUOTE_PAIRS = mapOf('“' to '”', '「' to '」', '『' to '』', '"' to '"')

    /** Authoritative built-in Chinese speech verbs (simplified & traditional). */
    val DEFAULT_SPEECH_VERBS: List<String> = (
        "解释道|解釋道|承认道|承認道|反问道|反問道|追问道|追問道|询问道|詢問道|质问道|質問道|盘问道|盤問道|" +
            "喝问道|喝問道|惊问道|驚問道|笑问道|笑問道|轻问道|輕問道|低问道|低問道|" +
            "回答道|回应道|回應道|回复道|回覆道|笑答道|轻答道|輕答道|补充道|補充道|提醒道|警告道|" +
            "安慰道|宽慰道|寬慰道|劝说道|勸說道|劝告道|勸告道|感叹道|感嘆道|惊叹道|驚嘆道|惊呼道|驚呼道|" +
            "赞叹道|讚嘆道|称赞道|稱讚道|夸奖道|誇獎道|嘀咕道|嘟囔道|呢喃道|喃喃道|试探道|試探道|" +
            "提议道|提議道|建议道|建議道|吩咐道|嘱咐道|囑咐道|叮嘱道|叮囑道|汇报道|彙報道|报告道|報告道|" +
            "评价道|評價道|总结道|總結道|猜测道|猜測道|肯定道|否认道|否認道|拒绝道|拒絕道|同意道|" +
            "调侃道|調侃道|打趣道|嘲讽道|嘲諷道|揶揄道|挪揄道|吐槽道|威胁道|威脅道|道歉道|感谢道|感謝道|" +
            "道谢道|道謝道|招呼道|催促道|阻止道|阻拦道|阻攔道|开口道|開口道|脱口道|脫口道|接话道|接話道|" +
            "插嘴道|插话道|插話道|附和道|打断道|打斷道|反唇道|关照道|關照道|出声道|出聲道|" +
            "冷哼道|轻哼道|輕哼道|重哼道|闷哼道|悶哼道|干咳道|乾咳道|轻咳道|輕咳道|干咳|乾咳|轻咳|輕咳|咳嗽|微笑道|浅笑道|淺笑道|轻笑道|輕笑道|冷笑道|苦笑道|" +
            "干笑道|乾笑道|赔笑道|賠笑道|失笑道|大笑道|嗤笑道|哂笑道|讪笑道|訕笑道|坏笑道|壞笑道|邪笑道|阴笑道|陰笑道|" +
            "叹息道|嘆息道|长叹道|長嘆道|轻叹道|輕嘆道|沉声道|沉聲道|低声道|低聲道|轻声道|輕聲道|" +
            "小声道|小聲道|大声道|大聲道|高声道|高聲道|厉声道|厲聲道|冷声道|冷聲道|温声道|溫聲道|" +
            "柔声道|柔聲道|哑声道|啞聲道|朗声道|朗聲道|温言道|溫言道|" +
            "大吼道|怒吼道|嘶吼道|咆哮道|大喊道|高喊道|低喊道|惨叫道|慘叫道|尖叫道|大叫道|惊叫道|驚叫道|" +
            "低呵道|轻呵道|輕呵道|怒呵道|冷呵道|大喝道|怒喝道|冷喝道|暴喝道|厉喝道|厲喝道|轻喝道|輕喝道|" +
            "低喝道|大骂道|大罵道|怒骂道|怒罵道|痛骂道|痛罵道|低骂道|低罵道|笑骂道|笑罵道|" +
            "说道|說道|问道|問道|答道|笑道|喊道|叫道|喝道|吼道|骂道|罵道|叹道|嘆道|赞道|讚道|回道|劝道|勸道|" +
            "忙道|急道|忽道|乐道|樂道|念道|念叨道|嗔道|喘道|哼道|嚷道|叱道|斥道|低语道|低語道|喃道|忙问|忙問|急问|急問|笑问|笑問|大喝|介绍着|介紹著|介绍|介紹|" +
            "碎碎念起来|碎碎念|笑起来|笑起來|" +
            "解释|解釋|承认|承認|反问|反問|追问|追問|询问|詢問|回答|回应|回應|补充|補充|提醒|警告|" +
            "安慰|宽慰|寬慰|感叹|感嘆|赞叹|讚嘆|惊叹|驚嘆|惊呼|驚呼|呼唤|呼喚|嘀咕|嘟囔|喃喃|" +
            "提议|提議|建议|建議|吩咐|嘱咐|囑咐|汇报|彙報|调侃|調侃|打趣|吐槽|催促|阻止|开口|開口|出声|出聲|" +
            "说|說|问|問|答|喊|吼|喝|骂|罵|哼|道|曰"
        ).split('|').distinct()

    /** Authoritative built-in carrier modifiers used before speech verbs and addressee relations. */
    val DEFAULT_MANNER_MODIFIERS: List<String> = (
        "又|也|才|便|就|则|則|却|卻|仍|还|還|忙|急忙|连忙|連忙|随即|隨即|接着|接著|继续|繼續|" +
            "缓缓|緩緩|轻轻|輕輕|低声|低聲|小声|小聲|大声|大聲|高声|高聲|沉声|沉聲|冷冷|厉声|厲聲|" +
            "诚恳|誠懇|平静|平靜|认真|認真|无奈|無奈|痛快|沉思|笑着|笑著|笑|叹息|嘆息|开口|開口|" +
            "转头|轉頭|转身|轉身|回头|回頭|忍不住|不禁|不由|微笑|轻笑|冷笑|苦笑|干笑|诧异|惊讶|硬气|" +
            "好奇|犹豫|淡然|激动|得意|主动|结巴|乐呵呵|笑眯眯|地|着|著"
        ).split('|').distinct()

    /** Authoritative built-in self mind/body/voice possessive nouns (e.g. 方源的心中 / 山梨博士的眉头 / 阿金的笑声). */
    val DEFAULT_SELF_POSSESSIVES: List<String> = listOf(
        "心中", "心里", "心头", "心底", "脑海", "内心",
        "声音", "嗓音", "话音", "笑声", "叹息声", "冷哼声", "语气", "口吻",
        "嘴角", "脸上", "面上", "神色", "神情", "表情", "眼中", "眼里", "目光", "眼神", "眉头", "嘴里", "口中",
    )

    /** Authoritative built-in crowd / scene cues that reset speaker carryover. */
    val DEFAULT_CROWD_CUES: List<String> = listOf(
        "弹幕", "众人", "议论纷纷", "七嘴八舌", "大家纷纷", "人群中", "四周响起", "全场一片",
    )

    /** Generic occupations / role titles: allowed to graduate at >= 2 hits, and yield to adjacent proper names. */
    val OCCUPATION_TITLES = setOf(
        "教职工", "助手", "会计", "经理", "店员", "侍者", "服务员", "工作人员", "主管", "老板", "分析员",
        "研究员", "饲养员", "训练家", "训练师", "馆主", "道馆主", "社长", "副社长", "主任", "院长", "校长",
        "老师", "教授", "博士", "院士", "教练", "主持人", "解说员", "裁判", "评委", "观众", "围观者", "粉丝",
        "同学", "学生", "室友", "同事", "邻居", "行人", "游客", "顾客", "买家", "卖家", "掌柜", "伙计", "小二",
        "店小二", "医生", "护士", "警察", "警官", "保安", "司机", "导游", "记者", "主播", "侍卫", "护卫", "守卫",
        "士兵", "将士", "士卒", "丫鬟", "丫头", "仆人", "仆役", "下人", "管家", "管事", "快递小哥",
        "父亲", "母亲", "哥哥", "姐姐", "弟弟", "妹妹", "师父", "师傅", "弟子", "长老", "家老", "掌门", "宗主", "族长",
    )

    /** Appended title suffixes used for appositive resolution (e.g. 杜鹃老师 -> 杜鹃) and Tier-S scoring (山梨博士). */
    val TITLE_SUFFIXES = listOf(
        "副社长", "道馆主", "馆主", "社长", "博士", "老师", "教授", "院长", "校长", "主任", "队长",
        "警官", "经理", "老板", "教练", "先生", "小姐", "女士", "夫人", "太太", "公子", "少爷", "姑娘", "嬷嬷",
        "大师", "前辈", "师兄", "师姐", "师弟", "师妹", "师父", "师傅", "长老", "宗主", "掌门", "族长",
        "大人", "陛下", "殿下", "将军", "元帅", "院士", "大叔", "大伯", "阿姨", "奶奶", "爷爷", "哥", "姐", "弟", "妹",
    )

    /** Leading occupational/role appositives that yield to an immediately following proper name (e.g. 教职工陆野 -> 陆野). */
    val LEADING_APPOSITIVES = listOf(
        "副社长", "道馆主", "教职工", "服务员", "工作人员", "分析员", "研究员", "训练家", "训练师",
        "主持人", "解说员", "馆主", "社长", "博士", "老师", "教授", "院长", "校长", "主任", "队长",
        "警官", "经理", "老板", "主管", "助手", "会计", "店员", "教练", "医生", "护士", "记者", "保安",
        "司机", "掌柜", "管家", "长老", "掌门", "宗主", "族长",
    )

    /** Combined unique built-in title/occupation reference list for user inspection & overlay customization. */
    val DEFAULT_TITLES: List<String> = (OCCUPATION_TITLES + TITLE_SUFFIXES + LEADING_APPOSITIVES).distinct()

    /** Canonical Chinese compound surnames shared by CharacterDiscovery and GenderHintBuiltin. */
    val COMPOUND_SURNAMES = setOf(
        "欧阳", "太史", "端木", "上官", "司马", "东方", "独孤", "南宫", "万俟", "闻人",
        "夏侯", "诸葛", "尉迟", "公羊", "赫连", "澹台", "皇甫", "宗政", "濮阳", "公冶",
        "太叔", "申屠", "公孙", "慕容", "仲孙", "钟离", "长孙", "宇文", "司徒", "鲜于",
        "司空", "闾丘", "子车", "亓官", "司寇", "巫马", "公西", "颛孙", "壤驷", "公良",
        "漆雕", "乐正", "宰父", "谷梁", "拓跋", "夹谷", "轩辕", "令狐", "段干", "百里",
        "呼延", "东郭", "南门", "羊舌", "微生", "公户", "公玉", "公仪", "梁丘", "公仲",
        "公上", "公门", "公山", "公坚", "左丘", "公伯", "西门", "公祖", "第五", "公乘",
        "贯丘", "公皙", "南荣", "东里", "东宫", "仲长", "子书", "子桑", "即墨", "达奚",
        "褚师", "纳兰", "淳于", "单于", "叔孙", "季孙", "常磐",
    )

    val SINGLE_SURNAMES: Set<Char> = (
        "王李张刘陈杨黄赵周吴徐孙马朱胡郭何林罗高郑梁谢宋唐许邓冯韩曹曾彭萧蔡潘田董袁于余叶蒋杜苏魏程吕丁沈任姚卢傅钟姜崔谭廖范汪陆金石戴贾韦夏邱方侯邹熊孟秦白江阎薛尹段雷黎史龙陶贺顾毛郝龚邵万钱严赖武覃莫孔向常汤康易乔樊兰殷施洪翟安颜倪牛温芦季俞章鲁葛伍申尤毕聂丛焦柳邢路岳齐沿梅庄辛管祝左涂谷祁时舒耿牟卜詹关苗凌费纪靳盛童欧甄项曲成游阳裴席卫查屈鲍位霍翁隋植甘景薄单包司柏宁柯阮桂闵解强柴华车冉房边辜吉饶刁瞿戚丘古米池滕晋苑邬臧畅宫来嵺苟全褚廉简娄盖符奚木穆党燕郎邸冀谈姬屠连郜晏年爱佟言福" +
            "楚商喻水窦云奚郎昌凤花酆廉岑滕邬乐皮卞元平湛禹狄米贝明计伏成茅庞纪屈蓝麻危荣翁荀羊於惠家封芮羿储汲邴糜松井富巫乌巴弓牧隗山车宓蓬郗班仰秋仲伊仇栾暴钭厉戎祖景束幸韶蓟薄印宿怀蒲邰从鄂索咸籍卓蔺屠蒙池阴鬱胥能苍双闻莘贡劳逄扶堵冉宰郦雍卻璩桑濮寿通边扈郏浦尚农别庄充慕连茹习宦艾鱼容慎戈庾终暨居衡步都满弘匡国文寇广禄阙东殳沃利蔚越夔隆师巩厍聂晁勾敖融冷訾阚那空毋沙乜养鞠须丰巢蒯相查后荆红竺权逯益桓公"
        ).toSet()

    private val inlineBefore = Regex("(?:叫|称|名为|写着|给|所谓|号称|名叫|自称|人称|俗称|简称|题为|写有|刻着|印着|放着|输入|调侃|位于|还有|创下|叫做|算是|堪称|成为|被称作|密码|这句|那个|这个|一个)$")
    private val inlineAfter = Regex("^(?:的|、|等等|之类|二字|两字|三字|四字|一词|这几个字|几个字|称号|外号|之名|之称|评论|标题|徽章|技能|招式|特性|道具|牌子|字样|标签|ID)")
    private val quoteStopChars = setOf('。', '！', '？', '!', '?', '…', '；', ';')
    private val unknownActorIntro = Regex("(?:一位|一名|一个|某个|那名|那位|这名|这位|走进|走来|走出|传来|响起|少年|少女|男子|女子|男人|女人|老者|老人|中年|青年|黑衣|白衣)")

    /** Narration introducing an unnamed new person (e.g. 走进一位少年) must reset actor carryover. */
    fun hasUnknownActorIntro(text: String): Boolean = unknownActorIntro.containsMatchIn(text)

    /**
     * Conservative inline scare-quote detector: treats a short quote (<= 10 chars, no sentence-ending punctuation,
     * no colon/speech lead-in) as inline narration when framed by explicit noun syntax or embedded mid-clause.
     */
    fun isInlineQuote(paragraph: String, openIndex: Int, closeIndex: Int, cues: CueMatcher = CueMatcher.DEFAULT): Boolean {
        val content = paragraph.substring(openIndex + 1, closeIndex).trim()
        if (content.isEmpty() || content.length > 10) return false
        if (content.any { it in quoteStopChars }) return false
        val before = paragraph.substring(0, openIndex).replace('\u3000', ' ').trimEnd()
        if (before.endsWith('：') || before.endsWith(':')) return false
        val after = paragraph.substring(closeIndex + 1).replace('\u3000', ' ').trimStart()
        // Explicit post-quote noun suffix (e.g. “下饭”的缘故 / “战斗之人”的评论 / “X”二字) is always inline narration.
        if (inlineAfter.containsMatchIn(after)) return true
        if (before.isNotEmpty() && cues.speechStart(before.trimEnd('，', ',')) != null) return false
        if (inlineBefore.containsMatchIn(before)) return true
        // Mid-clause embedded short term (e.g. 输入密码“樱岛麻衣”，皮卡丘的动态屏保顿时亮起).
        if (before.isNotEmpty() && after.isNotEmpty()) {
            val lastBefore = before.last()
            if (lastBefore !in quoteStopChars && lastBefore !in QUOTE_PAIRS.values) {
                val firstAfterClause = after.takeWhile { it !in quoteStopChars && it != '，' && it != ',' }
                if (cues.speechStart(firstAfterClause) == null) return true
            }
        }
        return false
    }

    private val chapterHeading = Regex("^(?:第[零一二三四五六七八九十百千万0-9]+[章节回卷集幕]|Chapter\\s+\\d+)", RegexOption.IGNORE_CASE)
    private val sceneSeparator = Regex("^[…\\-—*=#~·\\s]+$")

    fun isChapterOrSceneBreak(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return true
        return chapterHeading.containsMatchIn(trimmed) || sceneSeparator.matches(trimmed)
    }

    fun hasCrowdCue(text: String, cues: CueMatcher = CueMatcher.DEFAULT): Boolean = cues.hasCrowdCue(text)
}
