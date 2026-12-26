package app.noveltts.data.config

import android.content.Context
import app.noveltts.data.AtomicFiles
import app.noveltts.data.voicepack.PackInput
import app.noveltts.domain.BookCharacter
import app.noveltts.domain.BookLibrary
import app.noveltts.domain.BookRoleProfile
import app.noveltts.domain.CueProfile
import app.noveltts.domain.CueProfiles
import app.noveltts.domain.CueWords
import app.noveltts.domain.DialogueSessionMemory
import app.noveltts.domain.GenderHintSet
import app.noveltts.domain.sha256Hex
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.zip.CRC32

data class AddIgnoredNameResult(
    val library: BookLibrary,
    val removedCandidate: Boolean,
)

/** Main-process repositories share the configuration lock; the rule worker receives snapshots only. */
class BookRolesRepository(private val directory: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "config"))
    private val file get() = File(directory, FILE)
    private val cacheKey: String by lazy { File(directory.canonicalFile, FILE).path }
    fun files(): List<File> = listOf(file, File(directory, "$FILE.bak"))
    fun readBackup(): BookLibrary = synchronized(CONFIGURATION_LOCK) { read(File(directory, "$FILE.bak")) }

    fun load(): BookLibrary = synchronized(CONFIGURATION_LOCK) {
        val target = file
        val key = cacheKey
        val meta = ConfigFileMeta.inspect(target)
        if (meta == null) {
            bookCache.remove(key)
            BookLibrary()
        } else try {
            val now = System.currentTimeMillis()
            val cached = bookCache[key]
            if (cached != null && cached.meta == meta && meta.isRacyClean(now, cached.verifiedAtMillis)) {
                return@synchronized cached.value
            }
            val bytes = target.inputStream().use { PackInput.readBytes(it, BookLibraryJson.MAX_BYTES.toLong()) }
            val freshMeta = ConfigFileMeta.inspect(target) ?: ConfigFileMeta(bytes.size.toLong(), target.lastModified(), meta.fileKey)
            val stamp = BookFileStamp(bytes.size, freshMeta.lastModifiedMillis, CRC32().apply { update(bytes) }.value)
            if (cached != null && cached.stamp == stamp) {
                bookCache[key] = cached.copy(meta = freshMeta, verifiedAtMillis = now)
                return@synchronized cached.value
            }
            val decoded = BookLibraryJson.decode(bytes.toString(Charsets.UTF_8))
            if (bookCache.size >= MAX_CACHE_ENTRIES) bookCache.clear()
            bookCache[key] = CachedBooks(freshMeta, stamp, now, decoded)
            decoded
        } catch (error: Exception) {
            bookCache.remove(key)
            throw RulesStoreException("书籍配置无法读取，原文件已保留；请从备份恢复", error)
        }
    }

    fun prepare(
        usableIds: Set<String>,
        voiceGenders: Map<String, Int> = emptyMap(),
        genderHints: GenderHintSet = GenderHintSet(),
    ): BookLibrary = synchronized(CONFIGURATION_LOCK) {
        val current = load()
        val book = current.activeBook ?: return@synchronized current
        val assigned = book.assignPending(usableIds, voiceGenders, genderHints)
        if (assigned == book) current else replace(current, assigned)
    }

    /**
     * 确保内置「默认规则」存在且仅有一份，同时严格遵守兼容性边界：
     * - 全新安装（文件不存在）：自动创建并选中内置默认规则，开箱即可直接听书；
     * - 既有配置（文件已存在）：缺失内置项时补齐，原选中项与显式「仅使用全局角色」(`""`) 均保持不动，满 100 套旧方案亦不丢失；
     * - 文件损坏时 `load()` 直接抛错进入恢复流程，绝不覆盖损坏配置。
     */
    fun ensureDefaultProfile(
        usableIds: Set<String> = emptySet(),
        voiceGenders: Map<String, Int> = emptyMap(),
        genderHints: GenderHintSet = GenderHintSet(),
    ): BookLibrary = synchronized(CONFIGURATION_LOCK) {
        if (!file.exists()) {
            val fresh = BookLibrary(
                books = listOf(BookRoleProfile.builtInDefault()),
                activeBookId = BookRoleProfile.DEFAULT_ID,
            )
            return@synchronized write(fresh, backupCurrent = false)
        }
        val current = load()
        val ensured = if (current.books.none { it.isBuiltIn }) {
            write(current.copy(books = listOf(BookRoleProfile.builtInDefault()) + current.books))
        } else {
            current
        }
        val active = ensured.activeBook ?: return@synchronized ensured
        val assigned = active.assignPending(usableIds, voiceGenders, genderHints)
        if (assigned == active) ensured else replace(ensured, assigned)
    }

    fun create(book: BookRoleProfile, select: Boolean = false): BookLibrary = synchronized(CONFIGURATION_LOCK) {
        val current = load()
        check(current.books.none { it.id == book.id }) { "书籍已保存，请刷新后编辑" }
        require(book.characters.isEmpty()) { "新书籍请先保存方案，再添加人物" }
        write(current.copy(books = current.books + book.copy(name = book.name.trim(), revision = revision()),
            activeBookId = if (select) book.id else current.activeBookId))
    }

    fun saveCues(expected: CueProfiles, updated: CueProfiles): BookLibrary = synchronized(CONFIGURATION_LOCK) {
        val current = load()
        check((current.cues ?: CueProfiles()) == expected) { "识别方案已变化，请刷新后重试" }
        write(current.copy(cues = updated)).also { if (expected.active != updated.active) DialogueSessionMemory.clearAll() }
    }

    fun select(
        bookId: String,
        expectedLibraryRevision: String,
        usableIds: Set<String>,
        voiceGenders: Map<String, Int> = emptyMap(),
        genderHints: GenderHintSet = GenderHintSet(),
    ): BookLibrary = synchronized(CONFIGURATION_LOCK) {
        val current = load()
        check(current.revision == expectedLibraryRevision) { "书籍列表已变化，请刷新后重新选择" }
        require(bookId.isEmpty() || current.books.any { it.id == bookId }) { "所选书籍已删除" }
        val next = current.copy(activeBookId = bookId)
        val active = next.activeBook
        val assigned = active?.assignPending(usableIds, voiceGenders, genderHints)
        if (assigned != null && assigned != active) replace(next, assigned)
        else if (next == current) current else write(next)
    }

    fun update(
        expected: BookRoleProfile,
        name: String,
        pool: List<String>,
        usableIds: Set<String>,
        voiceGenders: Map<String, Int> = emptyMap(),
        genderHints: GenderHintSet = GenderHintSet(),
    ): BookLibrary =
        edit(expected) { it.copy(name = name.trim(), voicePool = pool.toList()).assignPending(usableIds, voiceGenders, genderHints) }

    fun saveCharacter(
        expected: BookRoleProfile,
        character: BookCharacter,
        usableIds: Set<String>,
        voiceGenders: Map<String, Int> = emptyMap(),
        requireAvailablePoolSelection: Boolean = false,
        genderHints: GenderHintSet = GenderHintSet(),
        resolvedCandidateName: String? = null,
    ): BookLibrary = edit(expected) { book ->
        val cleaned = character.copy(name = character.name.trim(),
            aliases = character.aliases.map { it.trim() }.filter { it.isNotBlank() && it != character.name.trim() }.distinct())
        val index = book.characters.indexOfFirst { it.id == cleaned.id }
        if (requireAvailablePoolSelection && cleaned.voiceMode == app.noveltts.domain.BookVoiceMode.POOL && cleaned.voiceId.isNotBlank() &&
            cleaned.voiceId != book.characters.getOrNull(index)?.voiceId) {
            require(cleaned.voiceId in book.voicePool && cleaned.voiceId in usableIds) {
                "预览声音已不可用或不在本书声音池中，请重新预览；草稿已保留"
            }
        }
        val characters = book.characters.toMutableList()
        if (index < 0) characters += cleaned else characters[index] = cleaned
        val previousNames = book.characters.firstOrNull { it.id == cleaned.id }?.names
            ?: expected.characters.firstOrNull { it.id == cleaned.id && book.candidates.any { candidate -> candidate.name == it.name } }?.names.orEmpty()
        val resolvedName = resolvedCandidateName?.trim()?.takeIf { it.isNotEmpty() }
        val removedNames = (previousNames + listOfNotNull(resolvedName)) - cleaned.names.toSet()
        book.copy(characters = characters, candidates = book.candidates.filterNot { it.name in cleaned.names || it.name in removedNames || it.name == resolvedName },
            ignoredNames = ((book.ignoredNames + removedNames).distinct() - cleaned.names.toSet()).takeLast(BookLibraryJson.MAX_IGNORED_NAMES))
            .assignPending(usableIds, voiceGenders, genderHints)
    }

    fun deleteCharacter(expected: BookRoleProfile, characterId: String): BookLibrary = edit(expected) { book ->
        check(book.characters.any { it.id == characterId }) { "人物已删除" }
        val names = book.characters.first { it.id == characterId }.names
        book.copy(characters = book.characters.filterNot { it.id == characterId },
            ignoredNames = (book.ignoredNames + names).distinct().takeLast(BookLibraryJson.MAX_IGNORED_NAMES))
    }

    fun setDiscovery(expected: BookRoleProfile, enabled: Boolean): BookLibrary = edit(expected) { it.copy(discoverCharacters = enabled) }
    fun setAutoAdopt(expected: BookRoleProfile, enabled: Boolean): BookLibrary = edit(expected) { it.copy(autoAdoptCharacters = enabled) }
    fun reassignPoolCharacters(
        expected: BookRoleProfile,
        usableIds: Set<String>,
        voiceGenders: Map<String, Int> = emptyMap(),
        genderHints: GenderHintSet = GenderHintSet(),
    ): BookLibrary = edit(expected) { book ->
        require(book.voicePool.any { it in usableIds }) { "当前声音池没有可用音色，请先在声音池中选择可用声音" }
        book.reassignPoolCharacters(usableIds, voiceGenders, genderHints)
    }
    fun ignoreCandidate(expected: BookRoleProfile, name: String): BookLibrary = synchronized(CONFIGURATION_LOCK) {
        val current = load()
        val book = current.books.firstOrNull { it.id == expected.id } ?: error("配音规则已删除")
        val cleaned = name.trim()
        require(cleaned.isNotEmpty()) { "忽略称呼不能为空" }
        val updated = book.copy(
            candidates = book.candidates.filterNot { it.name == cleaned },
            ignoredNames = (book.ignoredNames + cleaned).distinct().takeLast(BookLibraryJson.MAX_IGNORED_NAMES),
        )
        replace(current, updated)
    }

    /** 手动添加忽略称呼：严格校验空白/控制字符/长度/重复/人物冲突/上限，命中待确认项时同事务移出候选。 */
    fun addIgnoredName(expected: BookRoleProfile, rawName: String): AddIgnoredNameResult = synchronized(CONFIGURATION_LOCK) {
        val current = load()
        val book = current.books.firstOrNull { it.id == expected.id } ?: error("配音规则已删除")
        val cleaned = rawName.trim()
        validateManualIgnoredName(cleaned, book)?.let { throw IllegalArgumentException(it) }
        val removedCandidate = book.candidates.any { it.name == cleaned }
        val updated = book.copy(
            candidates = book.candidates.filterNot { it.name == cleaned },
            ignoredNames = book.ignoredNames + cleaned,
        )
        AddIgnoredNameResult(replace(current, updated), removedCandidate)
    }

    fun removeIgnoredName(expected: BookRoleProfile, name: String): BookLibrary = synchronized(CONFIGURATION_LOCK) {
        val current = load()
        val book = current.books.firstOrNull { it.id == expected.id } ?: error("配音规则已删除")
        replace(current, book.copy(ignoredNames = book.ignoredNames.filterNot { it == name }))
    }
    fun resetIgnored(expected: BookRoleProfile): BookLibrary = edit(expected) { it.copy(ignoredNames = emptyList()) }

    /** Evidence belongs to the frozen book, and is discarded if selection or manual edits changed. */
    fun recordCandidates(
        expected: BookRoleProfile?,
        text: String,
        usableIds: Set<String> = emptySet(),
        voiceGenders: Map<String, Int> = emptyMap(),
        genderHints: GenderHintSet = GenderHintSet(),
        excludedNames: Set<String> = emptySet(),
        cues: CueProfile? = null,
    ): BookLibrary? {
        if (expected?.discoverCharacters != true) return null
        val known = expected.characters.flatMap { it.names }.toSet() + excludedNames
        val found = app.noveltts.domain.CharacterDiscovery.find(text, known, cues?.words ?: CueWords.DEFAULT)
        if (found.isEmpty()) return null
        return synchronized(CONFIGURATION_LOCK) {
            val current = load()
            val book = current.activeBook
            if (current.cues?.active != cues || book == null || book.id != expected.id || book.revision != expected.revision || !book.discoverCharacters) return@synchronized null
            val owned = book.characters.flatMap { it.names }.toSet() + book.ignoredNames + excludedNames
            val fresh = found.filterNot { it.name in owned }
            if (fresh.isEmpty()) return@synchronized current
            val candidates = book.candidates.associateByTo(linkedMapOf()) { it.name }
            fresh.forEach { candidate ->
                val prior = candidates[candidate.name]
                if (prior != null || candidates.size < BookLibraryJson.MAX_CANDIDATES) {
                    candidates[candidate.name] = candidate.copy(
                        evidence = (prior?.evidence.orEmpty() + candidate.evidence).distinct().take(3),
                    )
                }
            }
            val updated = if (book.autoAdoptCharacters) {
                val existingCharacters = book.characters.toMutableList()
                val adoptedNames = HashSet<String>()
                fresh.forEach { candidate ->
                    val staged = candidates[candidate.name] ?: candidate
                    val qualifies = app.noveltts.domain.CharacterDiscovery.isFastTrackName(staged.name, cues?.words ?: CueWords.DEFAULT) ||
                        staged.evidence.size >= AUTO_ADOPT_MIN_EVIDENCE
                    if (qualifies && existingCharacters.size < BookLibraryJson.MAX_CHARACTERS && adoptedNames.add(staged.name)) {
                        existingCharacters += BookCharacter(name = staged.name, voiceMode = app.noveltts.domain.BookVoiceMode.POOL)
                    }
                }
                book.copy(
                    characters = existingCharacters,
                    candidates = candidates.values.filterNot { it.name in adoptedNames },
                ).assignPending(usableIds, voiceGenders, genderHints)
            } else {
                book.copy(candidates = candidates.values.toList())
            }
            if (updated == book) current else replace(current, updated)
        }
    }

    /** Optional discovery must never turn successful speech into a playback error. */
    fun recordCompletedCandidates(
        expected: BookRoleProfile?,
        text: String,
        usableIds: Set<String> = emptySet(),
        voiceGenders: Map<String, Int> = emptyMap(),
        genderHints: GenderHintSet = GenderHintSet(),
        excludedNames: Set<String> = emptySet(),
        cues: CueProfile? = null,
    ): BookLibrary? = try {
        recordCandidates(expected, text, usableIds, voiceGenders, genderHints, excludedNames, cues)
    } catch (_: Exception) {
        app.noveltts.engine.DiagnosticsLog.warn(app.noveltts.engine.Category.STORAGE, "本次人物候选未保存，请在书籍页刷新配置")
        null
    }

    fun mergeCharacters(expected: BookRoleProfile, sourceId: String, targetId: String): BookLibrary = edit(expected) { book ->
        require(sourceId != targetId) { "请选择另一个人物" }
        val source = book.characters.firstOrNull { it.id == sourceId } ?: error("来源人物已删除")
        val target = book.characters.firstOrNull { it.id == targetId } ?: error("目标人物已删除")
        val merged = target.copy(aliases = (target.aliases + source.names).distinct().filterNot { it == target.name })
        book.copy(characters = book.characters.filterNot { it.id == sourceId }.map { if (it.id == targetId) merged else it })
    }

    fun delete(expected: BookRoleProfile): BookLibrary = synchronized(CONFIGURATION_LOCK) {
        val current = load()
        val target = checked(current, expected)
        require(!target.isBuiltIn) { "内置「默认规则」不可删除" }
        val remaining = current.books.filterNot { it.id == expected.id }
        val nextActive = if (current.activeBookId == expected.id) {
            remaining.firstOrNull { it.isBuiltIn }?.id.orEmpty()
        } else {
            current.activeBookId
        }
        write(current.copy(books = remaining, activeBookId = nextActive))
    }

    /** Used within the enclosing application restore journal; old backups omit this store entirely. */
    fun restore(library: BookLibrary, expectedRevision: String?, repairCorrupt: Boolean = false): BookLibrary = synchronized(CONFIGURATION_LOCK) {
        if (!repairCorrupt) check(load().revision == expectedRevision) { "书籍配置已变化，请重新预览备份" }
        if (repairCorrupt && file.exists()) Files.copy(file.toPath(), File(directory, "$FILE.before-recovery-${revision()}").toPath())
        write(library.copy(books = library.books.map { it.copy(revision = revision()) }), backupCurrent = !repairCorrupt)
    }

    fun recoveryFingerprint(): String = synchronized(CONFIGURATION_LOCK) {
        files().joinToString(":") { target ->
            if (!target.exists()) "missing" else target.sha256Hex()
        }
    }

    fun recoverBackup(expectedFingerprint: String): BookLibrary = synchronized(CONFIGURATION_LOCK) {
        check(recoveryFingerprint() == expectedFingerprint) { "恢复来源已变化，请重新确认" }
        val saved = read(File(directory, "$FILE.bak"))
        if (file.exists()) Files.copy(file.toPath(), File(directory, "$FILE.before-recovery-${revision()}").toPath())
        write(saved.copy(books = saved.books.map { it.copy(revision = revision()) }), backupCurrent = false)
    }

    private fun edit(expected: BookRoleProfile, change: (BookRoleProfile) -> BookRoleProfile): BookLibrary = synchronized(CONFIGURATION_LOCK) {
        val current = load()
        val book = checked(current, expected)
        val next = change(book)
        if (next == book) current else replace(current, next)
    }

    private fun checked(current: BookLibrary, expected: BookRoleProfile): BookRoleProfile {
        val book = current.books.firstOrNull { it.id == expected.id }
        check(book != null && book.revision == expected.revision) { "本书已被修改或删除，草稿已保留；请刷新后重新编辑" }
        return book
    }

    private fun replace(current: BookLibrary, book: BookRoleProfile): BookLibrary =
        write(current.copy(books = current.books.map { if (it.id == book.id) book.copy(revision = revision()) else it }))

    private fun read(target: File): BookLibrary = target.inputStream().use {
        BookLibraryJson.decode(PackInput.readBytes(it, BookLibraryJson.MAX_BYTES.toLong()).toString(Charsets.UTF_8))
    }

    private fun write(library: BookLibrary, backupCurrent: Boolean = true): BookLibrary {
        val next = library.copy(revision = revision())
        val text = BookLibraryJson.encode(next)
        val key = cacheKey
        bookCache.remove(key)
        AtomicFiles.writeText(
            target = file,
            text = text,
            backupFile = if (backupCurrent) File(directory, "$FILE.bak") else null,
        )
        val meta = ConfigFileMeta.inspect(file)
        if (meta != null) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            val stamp = BookFileStamp(bytes.size, meta.lastModifiedMillis, CRC32().apply { update(bytes) }.value)
            bookCache[key] = CachedBooks(meta, stamp, System.currentTimeMillis(), next)
        }
        return next
    }

    private data class BookFileStamp(val length: Int, val lastModified: Long, val crc32: Long)
    private data class CachedBooks(
        val meta: ConfigFileMeta,
        val stamp: BookFileStamp,
        val verifiedAtMillis: Long,
        val value: BookLibrary,
    )

    companion object {
        const val FILE = "book-roles.json"
        const val AUTO_ADOPT_MIN_EVIDENCE = 2
        private const val MAX_CACHE_ENTRIES = 16
        private val bookCache = HashMap<String, CachedBooks>()
        private fun revision() = UUID.randomUUID().toString()

        fun validateManualIgnoredName(rawName: String, book: BookRoleProfile): String? {
            val cleaned = rawName.trim()
            if (cleaned.isEmpty()) return "请输入要忽略的称呼"
            if (cleaned.any { it.isISOControl() }) return "称呼不能包含换行或控制字符"
            if (cleaned.length > 60) return "称呼不能超过 60 个字符"
            if (book.ignoredNames.size >= BookLibraryJson.MAX_IGNORED_NAMES) {
                return "忽略池已达 ${BookLibraryJson.MAX_IGNORED_NAMES} 条上限，请先清理后再添加"
            }
            if (cleaned in book.ignoredNames) return "「$cleaned」已在忽略池中"
            val existingNames = book.characters.flatMap { it.names }.toSet()
            if (cleaned in existingNames) return "「$cleaned」与现有人物或别名冲突，请先修改或删除该人物"
            return null
        }

        private fun mergeCues(local: CueProfiles?, incoming: CueProfiles?, strategy: RuleImportStrategy): CueProfiles? {
            if (incoming == null) return local
            if (strategy == RuleImportStrategy.REPLACE_ALL) return incoming
            val current = local ?: CueProfiles()
            val merged = current.items.associateByTo(linkedMapOf()) { it.id }
            incoming.items.forEach { profile ->
                if (strategy == RuleImportStrategy.OVERWRITE || profile.id !in merged) merged[profile.id] = profile
            }
            // Different devices can independently create a same-named scheme. Keep both identifiable.
            val names = mutableSetOf<String>()
            val items = merged.values.map { profile ->
                var name = profile.name
                var number = 2
                while (!names.add(name)) name = "${profile.name.take(27)} (${number++})"
                profile.copy(name = name)
            }
            return CueProfiles(items, current.activeId)
        }

        /** Conflicts are whole books by stable ID; same titles may belong to different books. */
        fun merge(current: BookLibrary, incoming: BookLibrary, strategy: RuleImportStrategy): BookLibrary {
            val books = when (strategy) {
                RuleImportStrategy.REPLACE_ALL -> incoming.books
                RuleImportStrategy.SKIP -> current.books + incoming.books.filter { book -> current.books.none { it.id == book.id } }
                RuleImportStrategy.OVERWRITE -> current.books.map { book -> incoming.books.firstOrNull { it.id == book.id } ?: book } +
                    incoming.books.filter { book -> current.books.none { it.id == book.id } }
            }
            // Import never silently selects a different book for an external reader.
            return current.copy(books = books, activeBookId = current.activeBookId.takeIf { id -> books.any { it.id == id } }.orEmpty(),
                cues = mergeCues(current.cues, incoming.cues, strategy))
                .also(BookLibraryJson::validate)
        }
    }
}
