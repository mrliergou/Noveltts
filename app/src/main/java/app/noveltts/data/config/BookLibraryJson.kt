package app.noveltts.data.config

import app.noveltts.data.JsonInput
import app.noveltts.domain.BookCharacter
import app.noveltts.domain.BookCharacterCandidate
import app.noveltts.domain.BookLibrary
import app.noveltts.domain.BookRoleProfile
import app.noveltts.domain.BookVoiceMode
import app.noveltts.domain.CueGroup
import app.noveltts.domain.CueGroupPatch
import app.noveltts.domain.CueProfile
import app.noveltts.domain.CueProfiles
import app.noveltts.domain.CueWords
import app.noveltts.domain.VoicePreference
import org.json.JSONArray
import org.json.JSONObject

/** Strict, bounded format shared by the local store and application backup. */
object BookLibraryJson {
    const val MAX_BYTES = 2 * 1024 * 1024
    const val MAX_CUE_PROFILES = 20
    const val MAX_BOOKS = 100
    const val MAX_CHARACTERS = 500
    const val MAX_TOTAL_CHARACTERS = 5000
    const val MAX_POOL = 64
    const val MAX_ALIASES = 16
    const val MAX_CANDIDATES = 100
    const val MAX_IGNORED_NAMES = 1000
    private val idPattern = Regex("[A-Za-z0-9_-]{1,100}")

    fun validate(library: BookLibrary) {
        require(idPattern.matches(library.revision)) { "配音规则配置版本标识无效" }
        library.cues?.let { cues ->
            require(cues.items.size <= MAX_CUE_PROFILES) { "最多保存 $MAX_CUE_PROFILES 套识别方案" }
            require(cues.items.distinctBy { it.name }.size == cues.items.size) { "识别方案名称重复，请换一个名称" }
            require(cues.items.distinctBy { it.id }.size == cues.items.size) { "识别方案 ID 重复" }
            require(cues.activeId.isEmpty() || cues.active != null) { "当前识别方案不存在" }
            cues.items.forEach { profile ->
                require(idPattern.matches(profile.id)) { "识别方案标识无效" }
                label(profile.name, 32, "识别方案名称")
                require(profile.name != "内置默认") { "请换一个识别方案名称" }
                require(CueWords.normalize(profile.words.groups) == profile.words) { "识别词表未规范化" }
            }
        }
        val customCount = library.books.count { !it.isBuiltIn }
        require(customCount <= MAX_BOOKS && library.books.size <= MAX_BOOKS + 1) { "最多保存 $MAX_BOOKS 套自定义配音规则" }
        require(library.books.map { it.id }.distinct().size == library.books.size) { "配音规则 ID 重复" }
        require(library.books.sumOf { it.characters.size } <= MAX_TOTAL_CHARACTERS) { "人物总数超过上限" }
        require(library.activeBookId.isEmpty() || library.activeBook != null) { "当前配音规则不存在" }
        library.books.forEach { book ->
            require(idPattern.matches(book.id) && idPattern.matches(book.revision)) { "配音规则标识无效" }
            label(book.name, 80, "规则名称")
            require(book.voicePool.size <= MAX_POOL && book.voicePool.distinct() == book.voicePool) { "声音池过大或有重复音色" }
            book.voicePool.forEach(::voice)
            require(book.characters.size <= MAX_CHARACTERS) { "每套规则最多 $MAX_CHARACTERS 个人物" }
            require(book.characters.map { it.id }.distinct().size == book.characters.size) { "人物 ID 重复" }
            val names = HashSet<String>()
            book.characters.forEach { character ->
                require(idPattern.matches(character.id)) { "人物标识无效" }
                label(character.name, 60, "人物名")
                require(character.aliases.size <= MAX_ALIASES && character.aliases.distinct() == character.aliases &&
                    character.name !in character.aliases) { "人物别名重复或超过 $MAX_ALIASES 个" }
                character.aliases.forEach { label(it, 60, "别名") }
                require(character.names.all { names.add(it) }) { "当前规则已有同名人物或别名，请合并人物或调整称呼" }
                if (character.voiceId.isNotEmpty()) voice(character.voiceId)
                require(character.voiceMode != BookVoiceMode.FIXED || character.voiceId.isNotEmpty()) { "请指定人物音色" }
                require(character.voiceMode != BookVoiceMode.DEFAULT || character.voiceId.isEmpty()) { "默认音色模式不能包含固定绑定" }
            }
            require(book.candidates.size <= MAX_CANDIDATES && book.candidates.map { it.name }.distinct().size == book.candidates.size) { "候选人物过多或重复" }
            require(book.ignoredNames.size <= MAX_IGNORED_NAMES && book.ignoredNames.distinct() == book.ignoredNames) { "忽略称呼过多或重复" }
            book.ignoredNames.forEach { label(it, 60, "忽略称呼") }
            book.candidates.forEach { candidate ->
                label(candidate.name, 60, "候选人物名")
                require(candidate.name !in names && candidate.name !in book.ignoredNames) { "候选与已有人物或忽略称呼冲突" }
                require(candidate.evidence.size in 1..3 && candidate.evidence.distinct() == candidate.evidence &&
                    candidate.evidence.all { it.matches(Regex("[a-f0-9]{64}")) }) { "候选证据摘要无效" }
            }
        }
    }

    private fun cueJson(profile: CueProfile): JSONObject {
        val groupsObj = JSONObject()
        CueGroup.entries.forEach { group ->
            val patch = profile.words[group]
            if (!patch.isDefault) {
                groupsObj.put(
                    group.name,
                    JSONObject()
                        .put("includeBuiltin", patch.includeBuiltin)
                        .put("added", JSONArray(patch.added))
                        .put("removed", JSONArray(patch.removed)),
                )
            }
        }
        return JSONObject().put("name", profile.name).put("groups", groupsObj)
    }

    private fun cueWords(item: JSONObject): CueWords {
        val groupsObj = item.optJSONObject("groups") ?: error("识别方案缺少 groups 分组对象")
        val patches = CueGroup.entries.map { group ->
            if (!groupsObj.has(group.name)) {
                CueGroupPatch()
            } else {
                val obj = groupsObj.getJSONObject(group.name)
                val includeBuiltin = if (obj.has("includeBuiltin")) {
                    val v = obj.get("includeBuiltin")
                    require(v is Boolean) { "includeBuiltin 必须是布尔值" }
                    v
                } else true
                val added = if (obj.has("added")) strings(obj.getJSONArray("added"), CueGroup.MAX_WORDS_PER_GROUP) else emptyList()
                val removed = if (obj.has("removed")) strings(obj.getJSONArray("removed"), CueGroup.MAX_WORDS_PER_GROUP) else emptyList()
                group.normalizePatch(CueGroupPatch(includeBuiltin, added, removed))
            }
        }
        return CueWords(patches)
    }

    fun exportCueProfile(profile: CueProfile): String =
        cueJson(profile).put("format", "noveltts-speaker-cues-2").toString(2)

    fun importCueProfile(text: String): CueProfile {
        require(text.length <= 256_000) { "识别方案文件过大" }
        val item = JsonInput.parseObject(text, 5)
        require(item.opt("format") == "noveltts-speaker-cues-2") { "请选择有效的单套说话人识别方案文件" }
        val name = string(item, "name")
        label(name, 32, "识别方案名称")
        require(name != "内置默认") { "请换一个识别方案名称" }
        return CueProfile(name, cueWords(item))
    }

    fun encode(library: BookLibrary): String {
        validate(library)
        return JSONObject().put("schema", 1).put("revision", library.revision).put("activeBookId", library.activeBookId)
            .apply {
                library.cues?.let { cues ->
                    put("speakerCues", JSONObject().put("activeId", cues.activeId).put("items", JSONArray().apply {
                        cues.items.forEach { profile ->
                            put(cueJson(profile).put("id", profile.id))
                        }
                    }))
                }
            }
            .put("books", JSONArray().apply { library.books.forEach { book ->
                put(JSONObject().put("id", book.id).put("name", book.name).put("revision", book.revision)
                    .put("voicePool", JSONArray(book.voicePool)).put("characters", JSONArray().apply {
                        book.characters.forEach { character -> put(JSONObject().put("id", character.id)
                            .put("name", character.name).put("aliases", JSONArray(character.aliases))
                            .put("voiceId", character.voiceId).put("voiceMode", character.voiceMode.name)
                            .put("voicePreference", character.voicePreference.name)) }
                    }).put("discoverCharacters", book.discoverCharacters)
                    .put("autoAdoptCharacters", book.autoAdoptCharacters)
                    .put("candidates", JSONArray().apply { book.candidates.forEach { candidate ->
                        put(JSONObject().put("name", candidate.name).put("evidence", JSONArray(candidate.evidence)))
                    } }).put("ignoredNames", JSONArray(book.ignoredNames)))
            } }).toString().also { require(it.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "书籍配置超过 2 MB" } }
    }

    fun decode(text: String): BookLibrary {
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "书籍配置超过 2 MB" }
        val root = JsonInput.parseObject(text, 8)
        require(root.get("schema") == 1) { "书籍配置版本过新或无效" }
        val books = root.getJSONArray("books")
        require(books.length() <= MAX_BOOKS + 1) { "配音规则过多" }
        val cues = if (root.has("speakerCues")) {
            val block = root.getJSONObject("speakerCues")
            val items = block.getJSONArray("items")
            require(items.length() <= MAX_CUE_PROFILES) { "识别方案过多" }
            CueProfiles((0 until items.length()).map { index ->
                val item = items.getJSONObject(index)
                CueProfile(string(item, "name"), cueWords(item), string(item, "id"))
            }, string(block, "activeId"))
        } else null
        return BookLibrary((0 until books.length()).map { index ->
            val book = books.getJSONObject(index)
            val characters = book.getJSONArray("characters")
            require(characters.length() <= MAX_CHARACTERS) { "人物过多" }
            BookRoleProfile(string(book, "id"), string(book, "name"), strings(book.getJSONArray("voicePool"), MAX_POOL),
                (0 until characters.length()).map { i ->
                    val character = characters.getJSONObject(i)
                    BookCharacter(string(character, "id"), string(character, "name"),
                        strings(character.getJSONArray("aliases"), MAX_ALIASES), string(character, "voiceId"),
                        BookVoiceMode.valueOf(string(character, "voiceMode")),
                        if (character.has("voicePreference")) VoicePreference.decode(string(character, "voicePreference")) else VoicePreference.UNSPECIFIED)
                }, string(book, "revision"),
                if (book.has("discoverCharacters")) book.get("discoverCharacters").also { require(it is Boolean) { "发现开关必须是布尔值" } } as Boolean else false,
                if (book.has("candidates")) book.getJSONArray("candidates").let { candidates ->
                    require(candidates.length() <= MAX_CANDIDATES) { "候选人物过多" }
                    (0 until candidates.length()).map { i -> candidates.getJSONObject(i).let {
                        BookCharacterCandidate(string(it, "name"), strings(it.getJSONArray("evidence"), 3))
                    } }
                } else emptyList(),
                if (book.has("ignoredNames")) strings(book.getJSONArray("ignoredNames"), MAX_IGNORED_NAMES) else emptyList(),
                if (book.has("autoAdoptCharacters")) book.get("autoAdoptCharacters").also { require(it is Boolean) { "自动加入开关必须是布尔值" } } as Boolean else false)
        }, string(root, "activeBookId"), string(root, "revision"), cues).also(::validate)
    }

    private fun strings(array: JSONArray, max: Int): List<String> {
        require(array.length() <= max) { "书籍配置条目过多" }
        return (0 until array.length()).map { index ->
            val value = array.get(index)
            require(value is String) { "书籍配置数组元素必须是字符串" }
            value
        }
    }
    // Android's JSONObject.getString coerces numbers and booleans; reject them explicitly.
    private fun string(json: JSONObject, key: String): String {
        val value = json.get(key)
        require(value is String) { "书籍配置 $key 必须是字符串" }
        return value
    }
    private fun label(value: String, max: Int, label: String) {
        require(value.isNotBlank() && value == value.trim() && value.length <= max && value.none { it.isISOControl() }) {
            "$label 不能为空、含控制字符或超过 $max 字符"
        }
    }
    private fun voice(id: String) {
        // Preserve unresolved references for manual selection; only the registry resolves identities.
        require(id.length in 10..512 && id.none { it.isWhitespace() || it.isISOControl() }) { "音色 ID 无效" }
    }
}
