package app.noveltts.domain

import java.util.UUID

enum class GenderHintMatchMode {
    LITERAL_EXACT,
    CONTAINS,
    PREFIX,
    SUFFIX,
    REGEX,
}

/** A single global rule that suggests male or female voice preference from character names/aliases. */
data class GenderHintRule(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val pattern: String,
    val preference: VoicePreference,
    val matchMode: GenderHintMatchMode = GenderHintMatchMode.CONTAINS,
    val enabled: Boolean = true,
    val sortIndex: Int = 0,
) : java.io.Serializable {
    init {
        require(preference == VoicePreference.MALE || preference == VoicePreference.FEMALE) {
            "性别提示规则结果只能是男声或女声"
        }
    }
}

data class GenderHintSet(
    val rules: List<GenderHintRule> = emptyList(),
    val builtinEnabled: Boolean = true,
) : java.io.Serializable

data class GenderHintMatch(
    val preference: VoicePreference,
    val sourceName: String,
    val builtin: Boolean,
    val detail: String,
) : java.io.Serializable

/**
 * Built-in default fallback for gender hints:
 * 1) Explicit titles across name & aliases (compound female titles checked before male roots).
 * 2) Strong surname-stripped given-name characters (2-4 Han chars only; bidirectional conflict stays unspecified).
 */
object GenderHintBuiltin {
    const val RULE_NAME = "默认 · 显性称谓与强名部用字"

    private val femaleCompound = Regex(
        "(?:公|侯|伯|子|男)爵夫人|(?:皇)?太后|太皇太后|皇后|公主|郡主|王妃|世子妃|女皇|女王|女帝|女爵|女侠|女警|女神",
    )

    private val maleTitle = Regex(
        "(?:(?:[大二三四五六七八九十小老表堂干义养继]?)(?:哥|兄|(?<!徒)弟|叔|伯|舅|爷|爸|爹)|" +
            "爷爷|大爷|老爷|祖父|外公|父亲|叔父|伯父|舅父|生父|养父|义父|继父|岳父|老丈人|公公|" +
            "姑父|姨父|姨夫|妹夫|姐夫|女婿|儿子|养子|义子|干儿子|孙子|外孙|侄子|外甥|" +
            "丈夫|老公|夫君|相公|郎君|官人|新郎|" +
            "(?:[大二三四五小老]?)(?:师兄|师弟|师叔|师伯|师祖|师公)|" +
            "公子|少爷|大少|二少|少主|太子|皇子|王爷|世子|侯爷|国公|皇上|皇帝|陛下|太上皇|国王|王子|亲王|大王|" +
            "将军|元帅|大帅|校尉|都督|太监|道长|真人|方丈|禅师|和尚|沙弥|法师|" +
            "先生|男士|男生|男孩|男子|男人|小伙|少年|小哥|帅哥|大叔|老汉|老头|老者|老翁|老丈|大汉|壮汉|" +
            "绅士|骑士|爵士|神父|牧师|(?:公|侯|伯|子|男)爵)$|" +
            "^(?:男(?:主|配|同学|医生|老师|警|生|孩|子|人|士|友)|(?:老|大|小)男)",
    )

    private val femaleTitle = Regex(
        "(?:(?:[大二三四五六七八九十小老表堂干义养继]?)(?:姐|妹|姑|姨|婶|奶|妈|娘|嫂)|" +
            "奶奶|外婆|姥姥|祖母|母亲|岳母|丈母娘|婆婆|伯母|舅妈|弟妹|儿媳|媳妇|女儿|闺女|孙女|外孙女|侄女|外甥女|" +
            "妻子|老婆|夫人|太太|娘子|内人|新娘|" +
            "(?:[大二三四五小老]?)(?:师姐|师妹|师姑|师姨|师太|师奶)|" +
            "小姐|女士|姑娘|少女|闺秀|千金|贵妃|妃子|皇妃|宫女|侍女|丫鬟|丫头|婢女|奴婢|" +
            "仙子|仙姑|圣女|魔女|妖女|神女|尼姑|修女|女巫|女仆|嬷嬷|婆子|老妪|老太婆|老太太|大妈|大娘|妹子|" +
            "美女|靓女|女生|女孩|女子|女人)$|" +
            "^女(?:主|配|同学|医生|老师|警|生|孩|子|人|士|友|皇|王|帝|神|巫|仆|侠)",
    )

    private val hanName = Regex("^\\p{IsHan}{2,4}$")

    private val compoundSurnames = setOf(
        "欧阳", "太史", "端木", "上官", "司马", "东方", "独孤", "南宫", "万俟", "闻人",
        "夏侯", "诸葛", "尉迟", "公羊", "赫连", "澹台", "皇甫", "宗政", "濮阳", "公冶",
        "太叔", "申屠", "公孙", "慕容", "仲孙", "钟离", "长孙", "宇文", "司徒", "鲜于",
        "司空", "闾丘", "子车", "亓官", "司寇", "巫马", "公西", "颛孙", "壤驷", "公良",
        "漆雕", "乐正", "宰父", "谷梁", "拓跋", "夹谷", "轩辕", "令狐", "段干", "百里",
        "呼延", "东郭", "南门", "羊舌", "微生", "公户", "公玉", "公仪", "梁丘", "公仲",
        "公上", "公门", "公山", "公坚", "左丘", "公伯", "西门", "公祖", "第五", "公乘",
        "贯丘", "公皙", "南荣", "东里", "东宫", "仲长", "子书", "子桑", "即墨", "达奚",
        "褚师", "纳兰",
    )

    private val strongMaleChars = setOf(
        '刚', '强', '伟', '勇', '猛', '威', '武', '雄', '豪', '杰', '毅', '彪', '霸', '魁', '壮', '硕',
        '钢', '栋', '梁', '锋', '勋', '俊', '朗', '磊', '鹏', '涛', '虎', '豹', '鹰', '狼', '龙',
        '军', '兵', '将', '帅',
    )

    private val strongFemaleChars = setOf(
        '婷', '娜', '莉', '娟', '娇', '媚', '娥', '妮', '媛', '娴', '婉', '嫣', '妍', '婵', '妩',
        '妤', '婕', '婧', '姝', '妃', '娆', '黛', '绮', '璐', '璇', '璃', '珊', '姗', '茜', '萱',
        '蓉', '荷', '莺', '蝶', '蕊', '薇', '蕾', '琳', '瑶', '芳', '翠', '梅', '莲', '萍',
    )

    fun match(names: List<String>): GenderHintMatch? {
        val cleaned = names.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleaned.isEmpty()) return null

        var maleTitleName: String? = null
        var femaleTitleName: String? = null
        for (name in cleaned) {
            if (femaleCompound.containsMatchIn(name)) {
                if (femaleTitleName == null) femaleTitleName = name
                continue
            }
            val male = maleTitle.containsMatchIn(name)
            val female = femaleTitle.containsMatchIn(name)
            if (male && female) return null
            if (male && maleTitleName == null) maleTitleName = name
            if (female && femaleTitleName == null) femaleTitleName = name
        }
        when {
            maleTitleName != null && femaleTitleName != null -> return null
            maleTitleName != null -> return GenderHintMatch(
                preference = VoicePreference.MALE,
                sourceName = RULE_NAME,
                builtin = true,
                detail = "显性称谓「$maleTitleName」",
            )
            femaleTitleName != null -> return GenderHintMatch(
                preference = VoicePreference.FEMALE,
                sourceName = RULE_NAME,
                builtin = true,
                detail = "显性称谓「$femaleTitleName」",
            )
        }

        var maleCharName: String? = null
        var femaleCharName: String? = null
        for (name in cleaned) {
            if (!hanName.matches(name)) continue
            val given = if (name.length >= 3 && name.substring(0, 2) in compoundSurnames) {
                name.substring(2)
            } else {
                name.substring(1)
            }
            val male = given.any { it in strongMaleChars }
            val female = given.any { it in strongFemaleChars }
            if (male && female) return null
            if (male && maleCharName == null) maleCharName = name
            if (female && femaleCharName == null) femaleCharName = name
        }
        return when {
            maleCharName != null && femaleCharName != null -> null
            maleCharName != null -> GenderHintMatch(
                preference = VoicePreference.MALE,
                sourceName = RULE_NAME,
                builtin = true,
                detail = "强名部用字「$maleCharName」",
            )
            femaleCharName != null -> GenderHintMatch(
                preference = VoicePreference.FEMALE,
                sourceName = RULE_NAME,
                builtin = true,
                detail = "强名部用字「$femaleCharName」",
            )
            else -> null
        }
    }
}

object GenderHintMatcher {
    /** Evaluates via the rules worker only when an enabled REGEX user rule is present. */
    fun resolve(names: List<String>, hintSet: GenderHintSet): GenderHintMatch? {
        val cleaned = names.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleaned.isEmpty()) return null
        val active = hintSet.rules.filter { it.enabled }.sortedBy { it.sortIndex }
        if (active.none { it.matchMode == GenderHintMatchMode.REGEX }) {
            return resolveLocal(cleaned, hintSet)
        }
        return RuleRuntime.preview {
            RuleRuntime.execute(
                RuleWork(
                    genderHints = hintSet,
                    genderTargets = mapOf("single" to cleaned),
                    validation = "genderBatch",
                ),
            ).genderMatches["single"]
        }
    }

    fun resolveBatch(targets: Map<String, List<String>>, hintSet: GenderHintSet): Map<String, GenderHintMatch> {
        if (targets.isEmpty()) return emptyMap()
        val active = hintSet.rules.filter { it.enabled }.sortedBy { it.sortIndex }
        if (active.none { it.matchMode == GenderHintMatchMode.REGEX }) {
            return resolveBatchLocal(targets, hintSet)
        }
        return RuleRuntime.preview {
            RuleRuntime.execute(
                RuleWork(
                    genderHints = hintSet,
                    genderTargets = targets,
                    validation = "genderBatch",
                ),
            ).genderMatches
        }
    }

    fun roleTargetNames(rule: RoleRule): List<String> = when {
        rule.matchMode == RoleMatchMode.LITERAL_EXACT -> listOf(rule.name, rule.pattern).map(String::trim).filter(String::isNotEmpty).distinct()
        else -> RoleAliases.decode(rule.pattern)?.let { (listOf(rule.name) + it).map(String::trim).filter(String::isNotEmpty).distinct() }.orEmpty()
    }

    internal fun resolveBatchLocal(targets: Map<String, List<String>>, hintSet: GenderHintSet): Map<String, GenderHintMatch> {
        val active = hintSet.rules.filter { it.enabled }.sortedBy { it.sortIndex }
        val compiled = active.map { rule ->
            if (rule.matchMode == GenderHintMatchMode.REGEX) runCatching { Regex(rule.pattern) }.getOrNull() else null
        }
        return buildMap {
            targets.forEach { (id, names) ->
                resolveLocalPrepared(names, active, compiled, hintSet.builtinEnabled)?.let { put(id, it) }
            }
        }
    }

    internal fun resolveLocal(names: List<String>, hintSet: GenderHintSet): GenderHintMatch? {
        val active = hintSet.rules.filter { it.enabled }.sortedBy { it.sortIndex }
        val compiled = active.map { rule ->
            if (rule.matchMode == GenderHintMatchMode.REGEX) runCatching { Regex(rule.pattern) }.getOrNull() else null
        }
        return resolveLocalPrepared(names, active, compiled, hintSet.builtinEnabled)
    }

    private fun resolveLocalPrepared(
        names: List<String>,
        active: List<GenderHintRule>,
        compiled: List<Regex?>,
        builtinEnabled: Boolean,
    ): GenderHintMatch? {
        val cleaned = names.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleaned.isEmpty()) return null
        active.forEachIndexed { index, rule ->
            if (matchesRule(cleaned, rule, compiled[index])) {
                return GenderHintMatch(
                    preference = rule.preference,
                    sourceName = rule.name,
                    builtin = false,
                    detail = "命中规则「${rule.name}」",
                )
            }
        }
        return if (builtinEnabled) GenderHintBuiltin.match(cleaned) else null
    }

    private fun matchesRule(names: List<String>, rule: GenderHintRule, regex: Regex?): Boolean {
        if (rule.pattern.isBlank()) return false
        if (rule.matchMode == GenderHintMatchMode.REGEX) {
            return regex != null && names.any { regex.containsMatchIn(it) }
        }
        val terms = rule.pattern.split('|', '｜').map { it.trim() }.filter { it.isNotEmpty() }
        if (terms.isEmpty()) return false
        return names.any { name ->
            terms.any { term ->
                when (rule.matchMode) {
                    GenderHintMatchMode.LITERAL_EXACT -> name == term
                    GenderHintMatchMode.CONTAINS -> name.contains(term)
                    GenderHintMatchMode.PREFIX -> name.startsWith(term)
                    GenderHintMatchMode.SUFFIX -> name.endsWith(term)
                    GenderHintMatchMode.REGEX -> false
                }
            }
        }
    }
}
