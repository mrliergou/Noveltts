package app.noveltts.domain

/** Proposes names from complete direct-speech clauses; never assigns a voice or speaker. */
object CharacterDiscovery {
    private val clauseEnds = setOf('。', '！', '？', '!', '?', '；', ';', '\n', '\r', '，', ',')
    private val sentenceEnds = (clauseEnds - setOf('，', ',')) + SpeechCues.QUOTE_PAIRS.keys + SpeechCues.QUOTE_PAIRS.values
    private val trailingStops = setOf('。', '！', '？', '!', '?', '；', ';', '，', ',', '：', ':', '\n', '\r')
    private val hanOnly = Regex("^[\\p{IsHan}]{2,4}$")


    private val leadingPrefix = Regex("^(?:但是|可是|不过|然而|于是|只是|其实|因此|所以|然后|果然|随后|接着|此时|这时|那时|此刻|闻言|见状|见此|听罢|听完|但|而)")

    /** Four-character idioms and progressive forms that commonly precede speech verbs. */
    private val idiomModifierSuffix = Regex(
        "(?:下意识|毫不在意|小心翼翼|漫不经心|若有所思|意味深长|面无表情|不动声色|不慌不忙|不紧不慢|" +
            "斩钉截铁|理直气壮|似笑非笑|哭笑不得|气急败坏|咬牙切齿|一本正经|若无其事|迫不及待|恍然大悟|" +
            "半信半疑|没好气|不耐烦|慢条斯理|财大气粗|开门见山|义正言辞|心平气和|语重心长|轻描淡写|" +
            "不以为意|不以为然|漫无目的|绘声绘色|津津有味|兴高采烈|眉飞色舞|咬文嚼字|一字一顿|字正腔圆|" +
            "阴阳怪气|冷言冷语|轻言细语|细声细气|有气无力|五味陈杂|五味杂陈|心有余悸|大言不惭|" +
            "面不改色|神色如常|毫不犹豫|毫不客气|不假思索|脱口而出|狮子大开口)地?$"
    )
    /** AABB reduplications with or without 地/着 (e.g. 结结巴巴、支支吾吾、吞吞吐吐). */
    private val aabbSuffix = Regex("([\\p{IsHan}])\\1([\\p{IsHan}])\\2[地着]?$")
    /** ABB reduplications with or without 地/着 (e.g. 乐呵呵、笑眯眯地、冷冰冰), anchored on genuine manner heads so names like 林阿姨/沈嬷嬷 + 呵呵地 never get split. */
    private val abbSuffix = Regex("[乐笑冷阴恶气喜美急慢怯羞兴怒傻呆眼直轻静干狠苦酸甜虚弱惨乖憨懒]([\\p{IsHan}])\\1[地着]?$")
    /** Action reduplications like 摇了摇头、点了点头、笑了笑、推了推眼镜. */
    private val xLeXSuffix = Regex("([\\p{IsHan}])了\\1[\\p{IsHan}]{0,2}$")
    /** Numeral + classifier phrases (e.g. 九十度、三步、一声、一口气) are never speaker names. */
    private val numeralClassifierPattern = Regex("[零一二三四五六七八九十百千万两半几]+[度个次声步下回天年秒分米寸尺斤块张只条位名番遍口眼句]+")
    private val numeralClassifierSuffix = Regex("${numeralClassifierPattern.pattern}$")

    private val progressiveSuffix = Regex(
        "(?:微笑着|轻笑着|冷笑着|苦笑着|哭笑着|低着头|摇着头|点着头|皱着眉|眯着眼|瞪着眼|" +
            "红着脸|黑着脸|板着脸|沉着脸|抿着嘴|叹着气|摆着手|挥着手|笑着)$"
    )
    private val degreeAndParticleSuffix = Regex(
        "(?:非常|十分|格外|有点|有些|略微|稍微|极其|特别|挺|蛮|颇|很|太|更|最|越|真|也|又|便|就|还|再|却|仍|只|则|都|先|正|刚)$"
    )

    /**
     * Common 2-3 char emotion, manner, posture, discourse, and action words that sit right before
     * speech verbs (e.g. 陆野无奈道、赤红干咳道、敬礼道、结巴道、主动道) and are never names.
     */
    internal val DEFAULT_MANNER_WORDS = setOf(
        "解释", "承认", "反问", "追问", "询问", "质问", "盘问", "回答", "回应", "回复", "补充", "继续", "接着",
        "连忙", "急忙", "赶忙", "赶紧", "立刻", "立即", "马上", "顿时", "忽然", "突然", "随即", "旋即", "随后", "然后",
        "最后", "终于", "果然", "竟然", "居然", "显然", "明显", "直接", "干脆", "索性", "只好", "只能", "忍不住",
        "不禁", "不由", "下意识", "开口", "张口", "脱口", "顺口", "随口", "改口", "转口", "插口", "插嘴", "插话",
        "接话", "搭话", "发话", "回话", "传话", "问话", "说话", "讲话", "喊话", "叫喊", "呐喊", "大喊", "高喊",
        "低喊", "怒喝", "冷喝", "大喝", "暴喝", "厉喝", "轻喝", "低喝", "低呵", "轻呵", "怒呵", "冷呵", "呵斥",
        "训斥", "斥责", "怒斥", "痛骂", "大骂", "微笑", "轻笑", "冷笑", "苦笑", "干笑", "赔笑", "失笑", "嘲笑",
        "讥笑", "大笑", "狂笑", "浅笑", "坏笑", "邪笑", "阴笑", "嗤笑", "哂笑", "莞尔", "哈哈", "呵呵", "嘿嘿",
        "啧啧", "傻笑", "憨笑", "偷笑", "怪笑", "强笑", "讪笑",
        "叹气", "叹息", "长叹", "轻叹", "感慨", "感叹", "赞叹", "惊叹", "惊呼", "低呼", "高呼", "欢呼",
        "呼喊", "提醒", "警告", "劝说", "劝告", "安慰", "宽慰", "安抚", "鼓励", "表扬", "夸奖", "称赞", "赞扬",
        "批评", "指责", "抱怨", "埋怨", "嘟囔", "嘀咕", "呢喃", "喃喃", "咕哝", "自语", "低语", "轻语", "私语", "耳语",
        "细语", "言语", "介绍", "说明", "阐明", "表明", "声明", "宣布", "宣告", "宣称", "声称", "断言", "猜测",
        "推测", "估计", "怀疑", "质疑", "反驳", "辩解", "辩驳", "否认", "否定", "肯定", "确定", "确认", "同意",
        "赞同", "赞成", "反对", "拒绝", "推辞", "敷衍", "试探", "打探", "打听", "嘱咐", "叮嘱", "吩咐", "交代",
        "交待", "命令", "下令", "请求", "恳求", "哀求", "要求", "请教", "讨教", "汇报", "报告", "禀报", "禀告",
        "告知", "通知", "转告", "告诉", "诉说", "倾诉", "陈述", "叙述", "描述", "讲述", "复述", "转述", "总结",
        "归纳", "分析", "判断", "评价", "评论", "议论", "讨论", "商量", "商议", "提议", "建议", "提出", "指出",
        "点明", "道破", "挑明", "戏谑", "调侃", "打趣", "玩笑", "嘲讽", "讽刺", "挖苦", "奚落", "揶揄", "挪揄",
        "吐槽", "威胁", "恐吓", "哄骗", "欺骗", "撒谎", "吹嘘", "炫耀", "附和", "应和", "帮腔", "解围", "打断",
        "抢话", "顶嘴", "辩护", "求情", "求饶", "道歉", "致歉", "赔罪", "道谢", "感谢", "致谢", "告别", "道别",
        "辞行", "挽留", "迎接", "招呼", "寒暄", "客套", "恭维", "奉承", "关照", "催促", "阻止", "阻拦", "加紧",
        "点头", "摇头", "摆手", "挥手", "招手", "伸手", "抬手", "拍手", "拱手", "抱拳", "鼓掌", "抚掌", "行礼", "鞠躬",
        "敬礼", "立正", "起身", "站起", "坐下", "转身", "转头", "回头", "扭头", "低头", "抬头", "仰头", "侧头", "俯身", "倾身",
        "躬身", "欠身", "皱眉", "蹙眉", "挑眉", "扬眉", "瞪眼", "眯眼", "眨眼", "闭眼", "睁眼", "撇嘴", "颔首",
        "摊手", "耸肩", "肃容", "哽咽", "呼唤", "嘴上", "神情", "神色", "脸色", "面色", "语气", "闻言", "见状", "见此",
        "听罢", "听完", "说完", "话落", "冷哼", "轻哼", "重哼", "闷哼", "鼻哼", "轻咳", "干咳", "咳嗽", "沉默",
        "沉吟", "思索", "思考", "犹豫", "迟疑", "果断", "坚定", "坚决", "严肃", "郑重", "正色", "认真", "诚恳",
        "真诚", "坦诚", "坦白", "老实", "殷切", "殷勤", "温和", "温柔", "平静", "无奈", "无语", "心累", "郁闷",
        "沮丧", "失望", "绝望", "遗憾", "惋惜", "汗颜", "尴尬", "讪讪", "歉然", "愧疚", "委屈", "含糊", "愤怒",
        "恼怒", "生气", "发火", "发怒", "动怒", "大怒", "暴怒", "惊恐", "恐惧", "害怕", "紧张", "慌张", "焦急",
        "着急", "急切", "兴奋", "激动", "高兴", "开心", "愉快", "欣喜", "惊喜", "惊讶", "惊愕", "震惊", "诧异",
        "讶然", "愕然", "茫然", "迷茫", "疑惑", "困惑", "不解", "奇怪", "古怪", "狐疑", "好奇", "得意", "傲慢",
        "骄傲", "自豪", "谦虚", "客气", "礼貌", "恭敬", "敬畏", "卑微", "不屑",
        "轻声", "低声", "小声", "大声", "高声", "沉声", "厉声", "冷声", "温声", "柔声", "哑声", "嘶声", "出声",
        "颤声", "朗声", "脆声", "娇声", "尖声", "闷声", "应声", "冷冷", "缓缓", "轻轻", "淡淡", "默默", "静静",
        "微微", "慢慢", "急急", "匆匆", "连连", "频频", "暗暗", "悄悄", "偷偷", "幽幽", "悠悠", "深深", "重重",
        "狠狠", "用力", "仔细", "小心", "谨慎", "迅速", "飞快", "随意", "随便", "痛苦", "艰难", "勉强", "顺势",
        "再次", "一边", "口中", "已经", "正在", "刚刚", "刚才", "淡然", "坦然", "漠然", "欣然", "毅然", "断然",
        "骇然", "恍然", "猛然", "骤然", "陡然",
        "主动", "被动", "结巴", "硬气", "发愣", "愣神", "呆愣", "犯难", "咋舌", "搓手", "背手", "接茬", "抢白",
        "打圆场", "找话题", "清嗓子", "碎碎念",
        "咬牙", "冷静", "如实", "虔诚", "假意", "此刻", "心中", "心里", "暗自", "暗中", "喝斥", "纠正", "叫屈", "自言",
    )

    /** Additional non-name discourse/location/noun words rejected as standalone candidates. */
    private val extraNonNames = setOf(
        "话音", "语音", "声音", "语气", "神色", "神情", "脸色", "面色", "表情", "目光", "眼神", "嘴角", "眉头",
        "心里", "心中", "内心", "脑海", "心想", "心道", "暗道", "暗想", "默念", "其实", "确实", "的确", "实在",
        "真的", "当然", "自然", "不过", "但是", "可是", "然而", "虽然", "尽管", "即使", "哪怕", "如果", "要是",
        "只要", "只有", "除非", "无论", "不管", "因为", "所以", "因此", "于是", "此时", "这时", "那时", "此刻",
        "片刻", "半晌", "良久", "之后", "以后", "以前", "之前", "曾经", "一直", "总是", "经常", "常常", "偶尔",
        "有时", "应该", "可能", "或许", "大概", "仿佛", "似乎", "好像", "眼前", "耳边", "身旁", "身后", "身前",
        "面前", "一旁", "旁边", "周围", "四周", "对面", "上方", "下方", "里面", "外面", "门口", "窗外", "空中",
        "天上", "地上", "桌上", "手上", "手里", "手中", "脸上", "眼里", "眼中", "嘴里", "上前", "退后", "缓步",
        "打字", "发消息", "私聊", "留言", "回消息", "发语音", "评论", "弹幕", "干咳", "轻咳", "咳嗽",
    )

    private val nonNamePrefixes = listOf(
        "一边", "立即", "立刻", "马上", "顿时", "低头", "抬头", "转头", "回头", "俯身", "起身", "上前", "退后",
        "口中", "心中", "心里", "内心", "眼看", "只见", "突然", "忽然", "果然", "竟然", "居然", "另一", "一位",
        "一名", "一个", "某个", "这位", "那位", "此人", "那人", "来人", "后者", "前者", "加紧", "连忙", "急忙",
        "赶紧", "直接", "干脆", "不禁", "不由", "顺手", "随手", "伸手", "抬手", "拍手", "鼓掌", "双手", "满脸",
        "一脸", "眉头", "嘴角", "目光", "眼神", "神色", "神情", "脸色", "面色", "话音", "声音", "语气", "神秘",
        "陌生", "年轻", "中年", "老年", "白发", "黑衣", "白衣", "青衣", "红衣", "灰衣", "紫衣", "蓝衣", "黄衣",
        "绿衣", "情道", "开门", "义正", "狮子",
    )

    /** Bounded single-actor reaction predicates allowed to carry a sentence-initial subject across one comma. */
    private val reactionPredicate = Regex(
        "^([\\p{IsHan}]{2,4}?)(?:" +
            "神情一松|神色一松|神色平静|神色微变|神色凝重|神色严肃|脸色一变|脸色微变|脸色一沉|面色一沉|面色平静|面色微变|" +
            "语气不变|语气平静|语气温和|耳根微红|脸颊微红|微微一愣|愣了一下|愣了片刻|顿了一下|顿了片刻|" +
            "沉吟片刻|沉吟了一下|沉默片刻|沉默了一下|想了想|思索片刻|眉头一皱|眉头微皱|皱了皱眉|挑了挑眉|" +
            "眼睛一亮|眼前一亮|瞪大眼睛|瞪大了眼睛|眯起眼睛|眯起了眼|嘴角微扬|嘴角上扬|嘴角一勾|" +
            "微微一笑|淡淡一笑|轻笑一声|冷笑一声|苦笑一声|干笑一声|长长地叹了口气|叹了口气|长叹一声|轻叹一声|" +
            "深吸一口气|深吸了口气|清了清嗓子|干咳一声|轻咳一声|心头一动|心中一动|一拍脑袋|一跃而下|" +
            "点了点头|点点头|连连点头|轻轻点头|摇了摇头|摇摇头|轻轻摇头|摆了摆手|摆摆手|挥了挥手|挥挥手|" +
            "耸了耸肩|耸耸肩|摊了摊手|摊摊手|拍了拍手|拱了拱手|抱了抱拳|推了推眼镜|扶了扶眼镜|挠了挠头|" +
            "摸了摸鼻子|摸了摸下巴|揉了揉眉心|揉了揉太阳穴|双手叉腰|双手抱胸|双手背在身后|" +
            "抬起头|低下头|转过头|回过头|侧过头|转过身|站起身|起身|坐了下来|停下动作|停下脚步|走上前|走了过来|走了进来|" +
            "(?:收起|放下|拿起|接过)[\\p{IsHan}]{1,8}" +
            ")$"
    )
    private val barredReactionCues = Regex("(?:对|向|朝|冲|跟|与|和|让|被|把|将|叫|请|看向|看着|望向|望着|盯着|告诉|听|没|未|不肯|不愿|不再|不敢|的)")
    private val anchorTailBlockers = Regex("(?:对|向|朝|冲|跟|与|和|让|被|把|将|叫|请|听见|听到|的)")

    /** Pronouns, crowd labels, and generic age/gender descriptors are never individual characters. */
    private val pronounOrCrowd = setOf(
        "众人", "大家", "有人", "无人", "别人", "对方", "自己", "两人", "二人", "一人", "那人", "此人", "几人", "数人",
        "后者", "前者", "一位", "另一位", "另一人", "某人", "大家伙", "那家伙", "这家伙", "所有人", "路人", "旁人",
        "来人", "三人组", "两人组", "客人", "主人", "敌人", "对手", "队友", "同伴", "伙伴", "朋友", "熟人", "陌生人",
        "小哥", "小姐姐", "小伙子", "大叔", "大妈", "大爷", "大娘",
        "男人", "女人", "男子", "女子", "男孩", "女孩", "少年", "少女", "老人", "老者", "老头儿", "老头", "青年", "中年人", "小孩", "孩子",
    )

    private val genericPrefixWords = setOf(
        "老人", "老者", "老头儿", "老板", "老师", "老头", "老太", "老伴", "老兄", "老弟", "老哥", "老大", "老二", "老三", "老婆", "老公",
        "小孩", "小哥", "小伙", "小二", "小子", "小姐", "小弟", "小妹",
    )

    private val kinshipFastTrack = setOf(
        "叔父", "叔母", "伯父", "伯母", "舅父", "舅母", "姑父", "姑母", "姨父", "姨母",
        "祖父", "祖母", "外公", "外婆", "老爷", "夫人", "老太太",
    )

    private val disallowedChars = setOf(
        '我', '你', '您', '他', '她', '它', '咱', '谁', '某', '这', '那', '哪',
        '不', '没', '未', '别', '勿', '莫', '否', '非',
        '听', '据', '传', '向', '对', '朝', '冲', '让', '被', '把', '将', '给', '替', '帮', '跟', '与', '和', '同', '是', '在',
        '的', '地', '得', '着', '了', '过', '吗', '呢', '吧', '啊', '呀', '哦', '嗯', '嘛', '罢', '啦', '咧',
        '又', '便', '就', '只', '都', '也', '却', '还', '再', '仍', '则', '很', '太',
    )

    private val disallowedSuffixes = setOf(
        '人', '们', '声', '地', '得', '着', '了', '过', '的', '也', '则',
        '道', '说', '问', '答', '喊', '叫', '吼', '骂', '叹', '笑', '嘴', '眼', '眉', '脸',
    )
    private val addedSpeechNegation = Regex("(?:没有|沒有|没|沒|并未|並未|未曾|从未|從未|不曾|不肯|不愿|不願|不再|不敢|拒绝|拒絕)\\s*$")
    private val addedSpeechReport = Regex("(?:想起|回忆|回憶|忆起|憶起|记得|記得|听说|聽說)")

    /**
     * Positive Tier-S check (Option A): common Chinese surname+name, named title (e.g. 山梨博士),
     * 阿/小/老 nickname (e.g. 阿速、小胖子), or explicit kinship title (e.g. 叔父、伯母) may auto-adopt on 1 hit.
     * Transliterated/anime names (e.g. 铁旋、杜鹃) and generic occupations (e.g. 教职工、助手) graduate at >= 2 hits.
     */
    private val fastTrackPrefixes = setOf('阿', '小', '老')

    fun isFastTrackName(name: String, words: CueWords = CueWords.DEFAULT): Boolean {
        val cues = CueMatcher.forWords(words)
        if (!eligible(name, cues) || name in cues.occupationTitles) return false
        if (name in kinshipFastTrack) return true
        if (SpeechCues.COMPOUND_SURNAMES.any { name.startsWith(it) && name.length in (it.length + 1)..(it.length + 2) }) return true
        if (cues.titleSuffixes.any { name.endsWith(it) && name.length > it.length }) return true
        if (name.length in 2..3 && name[0] in fastTrackPrefixes && name !in genericPrefixWords) return true
        if (name.length in 2..3 && name[0] in SpeechCues.SINGLE_SURNAMES) return true
        return false
    }

    fun find(text: String, knownNames: Set<String> = emptySet(), words: CueWords = CueWords.DEFAULT): List<BookCharacterCandidate> {
        val cues = CueMatcher.forWords(words)
        val input = text.take(100_000)
        val sortedKnown = knownNames.filter { it.length >= 2 }.sortedByDescending(String::length)
        val found = linkedMapOf<String, MutableSet<String>>()
        var opening = -1
        var closing: Char? = null
        var nested = false
        var index = 0
        while (index < input.length) {
            val char = input[index]
            if (char == '\n' || char == '\r') { opening = -1; closing = null; nested = false; index++; continue }
            if (opening < 0) {
                val close = SpeechCues.QUOTE_PAIRS[char]
                if (close != null) {
                    val lineStart = input.lastIndexOf('\n', index).let { if (it < 0) 0 else it + 1 }
                    val lineEnd = input.indexOf('\n', index).let { if (it < 0) input.length else it }
                    val closeIndex = input.indexOf(close, index + 1)
                    if (closeIndex in (index + 1) until lineEnd &&
                        SpeechCues.isInlineQuote(input.substring(lineStart, lineEnd), index - lineStart, closeIndex - lineStart, cues)
                    ) {
                        index = closeIndex + 1
                        continue
                    }
                    opening = index
                    closing = close
                    nested = false
                }
            } else if (char == closing) {
                val start = opening
                opening = -1; closing = null
                if (!nested && index - start > 1) {
                    val before = input.substring(maxOf(0, start - 80), start)
                        .takeLastWhile { it !in sentenceEnds }.trim()
                    val after = input.substring(index + 1, minOf(input.length, index + 81))
                        .takeWhile { it != '\n' && it != '\r' }
                        .trimStart()
                    val front = extractLeading(before, sortedKnown, cues)
                    val back = extractTrailing(after, sortedKnown, cues)
                    val conflict = front != null && back != null && front != back
                    val name = if (conflict) null else (front ?: back)
                    if (name != null && (name in found || found.size < 100)) {
                        val quote = input.substring(start + 1, index).trim()
                        if (quote.any { it.isLetterOrDigit() }) {
                            val digest = (name + "\n" + quote).sha256Hex()
                            val evidence = found.getOrPut(name) { linkedSetOf() }
                            if (evidence.size < 3) evidence += digest
                        }
                    }
                }
            } else if (char in SpeechCues.QUOTE_PAIRS) {
                nested = true
            }
            index++
        }
        return found.map { (name, evidence) -> BookCharacterCandidate(name, evidence.toList()) }
    }

    private fun extractLeading(before: String, knownNames: List<String>, cues: CueMatcher): String? {
        if (before.isEmpty()) return null
        val clauses = before.split('，', ',').map(String::trim).filter(String::isNotEmpty)
        if (clauses.isEmpty()) return null
        val last = clauses.last()
        val body = stripLeadingSpeechTail(last, cues) ?: return null
        if (isAnchoredToKnown(body, knownNames, cues)) return null
        val direct = stripLeadingModifiers(body, cues)
        if (direct.isNotEmpty()) return normalizeCandidate(direct, knownNames, cues)
        // Only backtrack across one comma when the final speech clause itself is subject-less.
        if (clauses.size < 2) return null
        val previous = leadingPrefix.replaceFirst(clauses[clauses.lastIndex - 1], "")
        if (previous.length > 16 || barredReactionCues.containsMatchIn(previous)) return null
        if (isAnchoredToKnown(previous, knownNames, cues)) return null
        val subject = reactionPredicate.find(previous)?.groupValues?.get(1) ?: return null
        return normalizeCandidate(subject, knownNames, cues)
    }

    private fun extractTrailing(after: String, knownNames: List<String>, cues: CueMatcher): String? {
        if (after.isEmpty()) return null
        val firstClause = after.takeWhile { it !in trailingStops }.trim()
        if (firstClause.isEmpty()) return null
        val body = stripSpeechTail(firstClause, cues) ?: return null
        if (isAnchoredToKnown(body, knownNames, cues)) return null
        val candidate = stripLeadingModifiers(body, cues)
        return normalizeCandidate(candidate, knownNames, cues)
    }

    private fun stripLeadingSpeechTail(clause: String, cues: CueMatcher): String? {
        return stripSpeechTail(clause.trimEnd('：', ':').trim(), cues)
    }

    private fun stripSpeechTail(clause: String, cues: CueMatcher): String? {
        val start = cues.speechStart(clause) ?: return null
        val body = clause.substring(0, start).trim()
        if (addedSpeechNegation.containsMatchIn(body) || addedSpeechReport.containsMatchIn(body)) return null
        return body
    }

    /**
     * Known-Entity Anchoring: if the clause subject already starts with a configured book/global character
     * (e.g. 陆野硬气道 -> 陆野, 小胖子很无奈道 -> 小胖子, 杜鹃老师道 -> 杜鹃), never invent a split character.
     */
    private fun isAnchoredToKnown(rawBody: String, knownNames: List<String>, cues: CueMatcher): Boolean {
        if (knownNames.isEmpty()) return false
        val clean = leadingPrefix.replaceFirst(rawBody.trim(), "").trim()
        // Strip leading occupation appositive before checking known proper names (e.g. 教职工陆野 -> 陆野).
        for (title in cues.leadingTitles) {
            if (clean.startsWith(title) && clean.length > title.length) {
                val rest = clean.substring(title.length)
                if (knownNames.any { rest == it || (rest.startsWith(it) && isModifierTail(rest.substring(it.length), cues)) }) {
                    return true
                }
            }
        }
        return knownNames.any { known ->
            clean == known || (clean.startsWith(known) && isModifierTail(clean.substring(known.length), cues))
        }
    }

    private fun isModifierTail(tail: String, cues: CueMatcher): Boolean {
        if (tail.isEmpty()) return true
        if (cues.isTitle(tail)) return true
        if (tail.length > 8) return false
        return !anchorTailBlockers.containsMatchIn(tail)
    }

    private fun normalizeCandidate(raw: String, knownNames: List<String>, cues: CueMatcher): String? {
        var name = raw.trim()
        if (name.isEmpty()) return null
        // Appositive stripping: 教职工陆野 -> 陆野.
        for (title in cues.leadingTitles) {
            if (name.startsWith(title) && name.length in (title.length + 2)..(title.length + 3)) {
                val proper = name.substring(title.length)
                if (proper in knownNames) return null
                if (eligible(proper, cues)) {
                    name = proper
                    break
                }
            }
        }
        if (knownNames.any { name == it || (name.startsWith(it) && isModifierTail(name.substring(it.length), cues)) }) {
            return null
        }
        return name.takeIf { eligible(it, cues) }
    }

    private fun stripLeadingModifiers(raw: String, cues: CueMatcher): String {
        var current = leadingPrefix.replaceFirst(raw.trim(), "").trim()
        repeat(5) {
            if (current.isEmpty()) return ""
            val idiom = idiomModifierSuffix.find(current)
            if (idiom != null && (idiom.range.first == 0 || idiom.range.first >= 2)) {
                current = current.substring(0, idiom.range.first).trim()
                return@repeat
            }
            val prog = progressiveSuffix.find(current)
            if (prog != null && (prog.range.first == 0 || prog.range.first >= 2)) {
                current = current.substring(0, prog.range.first).trim()
                return@repeat
            }
            val aabb = aabbSuffix.find(current)
            if (aabb != null && (aabb.range.first == 0 || aabb.range.first >= 2)) {
                current = current.substring(0, aabb.range.first).trim()
                return@repeat
            }
            val xLeX = xLeXSuffix.find(current)
            if (xLeX != null && (xLeX.range.first == 0 || xLeX.range.first >= 2)) {
                current = current.substring(0, xLeX.range.first).trim()
                return@repeat
            }
            // Strip genuine ABB manner reduplications (e.g. 经理乐呵呵 -> 经理) BEFORE manner words (呵呵).
            val abb = abbSuffix.find(current)
            if (abb != null && (abb.range.first == 0 || abb.range.first >= 2)) {
                current = current.substring(0, abb.range.first).trim()
                return@repeat
            }
            // Strip built-in + user-added manner/emotion words uniformly (with optional 地).
            val strippedManner = cues.stripMannerSuffix(current)
            if (strippedManner != null) {
                current = strippedManner
                return@repeat
            }
            val numClf = numeralClassifierSuffix.find(current)
            if (numClf != null && (numClf.range.first == 0 || numClf.range.first >= 2)) {
                current = current.substring(0, numClf.range.first).trim()
                return@repeat
            }
            val particle = degreeAndParticleSuffix.find(current)
            if (particle != null && (particle.range.first == 0 || particle.range.first >= 2)) {
                current = current.substring(0, particle.range.first).trim()
                return@repeat
            }
            // A short standalone adverbial ending in 地 (e.g. 惊讶地/狠狠地) has no subject.
            if (current.length <= 4 && current.endsWith('地')) return ""
            return current
        }
        return current
    }

    private fun eligible(name: String, cues: CueMatcher): Boolean =
        hanOnly.matches(name) &&
            name !in pronounOrCrowd &&
            !cues.isCrowdWord(name) &&
            !cues.isMannerWord(name) &&
            name !in extraNonNames &&
            !numeralClassifierPattern.containsMatchIn(name) &&
            nonNamePrefixes.none { name.startsWith(it) } &&
            name.none { it in disallowedChars } &&
            name.last() !in disallowedSuffixes
}
