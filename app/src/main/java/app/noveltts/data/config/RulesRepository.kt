package app.noveltts.data.config

import app.noveltts.data.AtomicFiles
import app.noveltts.data.config.RuleJsonCodec.DecodePolicy
import android.content.Context
import app.noveltts.domain.GenderHintRule
import app.noveltts.domain.GenderHintSet
import app.noveltts.domain.ReplacementRule
import app.noveltts.domain.RoleRule
import app.noveltts.domain.RuleGroup
import app.noveltts.domain.RuleSet
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import java.util.zip.CRC32

/** 规则文件损坏、版本过新或无法写入。调用方不得把它当作「空配置」继续保存。 */
class RulesStoreException(message: String, cause: Throwable? = null) : IOException(message, cause)

internal val CONFIGURATION_LOCK = Any()

/** 与 [CONFIGURATION_LOCK] 共用同一把可重入锁的懒加载，避免独立 lazy 锁与配置锁形成 AB-BA 死锁。 */
internal fun <T> configurationLazy(initializer: () -> T): Lazy<T> = lazy(CONFIGURATION_LOCK, initializer)

/**
 * 配置文件轻量化元信息（单次 stat 读取大小、mtime 与 inode/fileKey）。
 *
 * 采用 racy-clean 双重时间窗判定：仅当文件上次修改距当前和距上次内容验证均满 [RACY_WINDOW_MILLIS]
 * 时，才允许跳过整文件读取与 CRC32；处于 2 秒窗口内或发生时钟回拨时自动退回字节级 CRC32 校验，
 * 既消除热路径重复全文件读取，又保留对同毫秒等长覆写的即时失效保证。
 */
internal data class ConfigFileMeta(
    val size: Long,
    val lastModifiedMillis: Long,
    val fileKey: Any?,
) {
    fun isRacyClean(nowMillis: Long, verifiedAtMillis: Long): Boolean =
        nowMillis - lastModifiedMillis >= RACY_WINDOW_MILLIS &&
            verifiedAtMillis - lastModifiedMillis >= RACY_WINDOW_MILLIS

    companion object {
        const val RACY_WINDOW_MILLIS = 2_000L

        fun inspect(file: File): ConfigFileMeta? = try {
            val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
            if (!attrs.isRegularFile) null
            else ConfigFileMeta(attrs.size(), attrs.lastModifiedTime().toMillis(), attrs.fileKey())
        } catch (_: Exception) {
            if (!file.isFile) null else ConfigFileMeta(file.length(), file.lastModified(), null)
        }
    }
}

/**
 * 角色与替换规则的 JSON 仓库（schema v2：`{schema, groups, items}`）。
 *
 * - 不兼容的旧 schema 拒绝覆盖，损坏的文件复制为 `.corrupt` 后抛出 [RulesStoreException]，原文件不动；
 * - 写入走「唯一临时文件 → 备份旧文件 → 原子替换」，并同步刷新进程内内容指纹缓存。
 */
class RulesRepository(private val directory: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "config"))

    private val canonicalDir: File

    init {
        directory.mkdirs()
        canonicalDir = directory.canonicalFile
    }

    fun loadRoles(): RuleSet<RoleRule> = synchronized(LOCK) {
        loadCached(ROLES_FILE, rolesCache, RuleSet()) { text ->
            val root = parseRoot(ROLES_FILE, text)
            checkSchema(root, ROLES_FILE)
            val groups = RuleJsonCodec.readGroups(root)
            val rules = items(root, ROLES_FILE).mapIndexedNotNull { index, item -> RuleJsonCodec.decodeRole(item, index, DecodePolicy.STORAGE) }
            normalizeRoles(RuleSet(groups, rules))
        }
    }

    fun saveRoles(ruleSet: RuleSet<RoleRule>) = synchronized(LOCK) {
        writeRoles(normalizeRoles(ruleSet))
    }

    /** Merge one complete role against the current file while holding the configuration lock. */
    fun upsertRole(rule: RoleRule, requireUniqueName: Boolean = false,
        newGroup: RuleGroup? = null, expected: RoleRule? = null, requireNew: Boolean = false): RuleSet<RoleRule> = synchronized(LOCK) {
        val current = loadRoles()
        if (requireNew && current.items.any { it.id == rule.id })
            throw RulesStoreException("该角色已加入全局，草稿已保留；请到全局角色中编辑")
        if (expected != null && current.items.firstOrNull { it.id == rule.id } != expected)
            throw RulesStoreException("该角色已被修改或删除，草稿已保留，请刷新后重试")
        if (requireUniqueName) require(current.items.none {
            it.id != rule.id && it.name.trim().equals(rule.name.trim(), ignoreCase = true)
        }) { "已有同名角色" }
        val groups = groupsWithNew(current.groups, newGroup)
        val knownGroups = groups.mapTo(HashSet()) { it.id }
        val groupId = (newGroup?.id ?: rule.groupId).takeIf { it in knownGroups } ?: RuleGroup.DEFAULT_ID
        val existing = current.items.firstOrNull { it.id == rule.id }
        val sortIndex = existing?.takeIf { it.groupId == groupId }?.sortIndex
            ?: ((current.items.filter { it.groupId == groupId }.maxOfOrNull { it.sortIndex } ?: -1) + 1)
        val saved = normalizeRoles(current.copy(groups = groups, items = current.items.filterNot { it.id == rule.id } +
            rule.copy(groupId = groupId, sortIndex = sortIndex)))
        writeRoles(saved)
        saved
    }

    fun loadReplacements(): RuleSet<ReplacementRule> = synchronized(LOCK) {
        loadCached(REPLACEMENTS_FILE, replacementsCache, RuleSet()) { text ->
            val root = parseRoot(REPLACEMENTS_FILE, text)
            checkSchema(root, REPLACEMENTS_FILE)
            val groups = RuleJsonCodec.readGroups(root)
            val rules = items(root, REPLACEMENTS_FILE).mapIndexedNotNull { index, item ->
                RuleJsonCodec.decodeReplacement(item, index, DecodePolicy.STORAGE)
            }
            normalizeReplacements(RuleSet(groups, rules))
        }
    }

    fun saveReplacements(ruleSet: RuleSet<ReplacementRule>) = synchronized(LOCK) {
        writeReplacements(normalizeReplacements(ruleSet))
    }

    /** Save one replacement without overwriting other rules restored since the editor opened. */
    fun upsertReplacement(rule: ReplacementRule, newGroup: RuleGroup? = null, expected: ReplacementRule? = null): RuleSet<ReplacementRule> = synchronized(LOCK) {
        val current = loadReplacements()
        if (expected != null && current.items.firstOrNull { it.id == rule.id } != expected)
            throw RulesStoreException("该替换规则已被修改或删除，草稿已保留，请刷新后重试")
        val groups = groupsWithNew(current.groups, newGroup)
        val knownGroups = groups.mapTo(HashSet()) { it.id }
        val groupId = (newGroup?.id ?: rule.groupId).takeIf { it in knownGroups } ?: RuleGroup.DEFAULT_ID
        val groupItems = current.items.filter { it.groupId == groupId && it.id != rule.id }
            .sortedBy { it.sortIndex }.toMutableList()
        groupItems.add(rule.sortIndex.coerceIn(0, groupItems.size), rule.copy(groupId = groupId))
        val reordered = groupItems.mapIndexed { index, item -> item.copy(sortIndex = index) }
        val saved = normalizeReplacements(RuleSet(groups,
            current.items.filterNot { it.id == rule.id || it.groupId == groupId } + reordered))
        writeReplacements(saved)
        saved
    }

    /** Existing group metadata wins if another writer already created the draft's group ID. */
    private fun groupsWithNew(groups: List<RuleGroup>, newGroup: RuleGroup?): List<RuleGroup> =
        if (newGroup == null || groups.any { it.id == newGroup.id }) groups
        else groups + newGroup.copy(order = nextRuleGroupOrder(groups))

    fun loadGenderHints(): GenderHintSet = synchronized(LOCK) {
        loadCached(GENDER_HINTS_FILE, genderHintsCache, GenderHintSet()) { text ->
            val target = File(directory, GENDER_HINTS_FILE)
            try {
                val root = JSONObject(text)
                normalizeGenderHints(RuleJsonCodec.decodeGenderHints(root))
            } catch (error: Exception) {
                preserveCorrupt(target, error)
            }
        }
    }

    fun saveGenderHints(hintSet: GenderHintSet): GenderHintSet = synchronized(LOCK) {
        val normalized = normalizeGenderHints(hintSet)
        writeAtomically(GENDER_HINTS_FILE, RuleJsonCodec.encodeGenderHints(normalized), genderHintsCache, normalized)
        normalized
    }

    fun upsertGenderHint(rule: GenderHintRule, expected: GenderHintRule? = null): GenderHintSet = synchronized(LOCK) {
        val current = loadGenderHints()
        if (expected != null && current.rules.firstOrNull { it.id == rule.id } != expected) {
            throw RulesStoreException("该性别提示规则已被修改或删除，草稿已保留，请刷新后重试")
        }
        val existing = current.rules.firstOrNull { it.id == rule.id }
        val sortIndex = existing?.sortIndex ?: ((current.rules.maxOfOrNull { it.sortIndex } ?: -1) + 1)
        val next = current.copy(
            rules = current.rules.filterNot { it.id == rule.id } + rule.copy(sortIndex = sortIndex),
        )
        saveGenderHints(next)
    }

    fun deleteGenderHint(id: String): GenderHintSet = synchronized(LOCK) {
        val current = loadGenderHints()
        check(current.rules.any { it.id == id }) { "规则已删除，请刷新后重试" }
        saveGenderHints(current.copy(rules = current.rules.filterNot { it.id == id }))
    }

    fun toggleGenderHint(id: String, enabled: Boolean): GenderHintSet = synchronized(LOCK) {
        val current = loadGenderHints()
        check(current.rules.any { it.id == id }) { "规则已删除，请刷新后重试" }
        saveGenderHints(current.copy(rules = current.rules.map { if (it.id == id) it.copy(enabled = enabled) else it }))
    }

    fun moveGenderHint(id: String, delta: Int): GenderHintSet = synchronized(LOCK) {
        val current = loadGenderHints()
        val ordered = current.rules.sortedBy { it.sortIndex }.toMutableList()
        val index = ordered.indexOfFirst { it.id == id }
        if (index < 0) return current
        val target = (index + delta).coerceIn(0, ordered.lastIndex)
        if (target == index) return current
        val moved = ordered.removeAt(index)
        ordered.add(target, moved)
        saveGenderHints(current.copy(rules = ordered.mapIndexed { idx, item -> item.copy(sortIndex = idx) }))
    }

    fun setBuiltinGenderHintEnabled(enabled: Boolean): GenderHintSet = synchronized(LOCK) {
        val current = loadGenderHints()
        if (current.builtinEnabled == enabled) return current
        saveGenderHints(current.copy(builtinEnabled = enabled))
    }

    fun recoveryCandidates(): List<RuleRecoveryCandidate> = synchronized(LOCK) { RuleRecovery.list(directory) }
    fun <T> withConfigurationLock(block: () -> T): T = synchronized(LOCK, block)
    fun transactionFiles(): List<File> = listOf(ROLES_FILE, REPLACEMENTS_FILE, GENDER_HINTS_FILE).flatMap { base ->
        (listOf("") + RuleRecovery.suffixes).map { File(directory, base + it) } }
    fun restoreCandidate(candidate: RuleRecoveryCandidate) = synchronized(LOCK) {
        val fresh = RuleRecovery.read(directory, candidate.fileName, candidate.kind)
        check(fresh.valid && fresh.modified == candidate.modified && fresh.bytes == candidate.bytes) { "恢复来源已变化或不可读，请重新预览" }
        val base = if (candidate.kind == RulesKind.ROLE) ROLES_FILE else REPLACEMENTS_FILE
        val source = File(directory, candidate.fileName)
        if (source.name != "$base.recovery.bak") Files.copy(source.toPath(), File(directory, "$base.recovery.bak").toPath(), REPLACE_EXISTING)
        val target = File(directory, base)
        if (target.isFile) Files.copy(target.toPath(), File(directory, "$base.before-recovery.bak").toPath(), REPLACE_EXISTING)
        if (candidate.kind == RulesKind.ROLE) writeRoles(normalizeRoles(requireNotNull(fresh.roles)))
        else writeReplacements(normalizeReplacements(requireNotNull(fresh.replacements)))
    }

    /**
     * 备份还原：角色与替换两个文件要么一起更新，要么都保持原样。
     *
     * 先把现有文件复制为 `<name>.restore.bak`，再走正常的原子写（内部还会留一份
     * `<name>.bak`）；任何一步失败都用备份把已写入的文件回滚。
     */
    fun restoreAll(
        roles: RuleSet<RoleRule>,
        replacements: RuleSet<ReplacementRule>,
        genderHints: GenderHintSet? = null,
    ) = synchronized(LOCK) {
        val rolesFile = File(directory, ROLES_FILE)
        val replacementsFile = File(directory, REPLACEMENTS_FILE)
        val hintsFile = File(directory, GENDER_HINTS_FILE)
        val rolesBackup = File(directory, "$ROLES_FILE.restore.bak")
        val replacementsBackup = File(directory, "$REPLACEMENTS_FILE.restore.bak")
        val hintsBackup = File(directory, "$GENDER_HINTS_FILE.restore.bak")
        val rolesExisted = rolesFile.isFile
        val replacementsExisted = replacementsFile.isFile
        val hintsExisted = hintsFile.isFile
        if (rolesExisted) Files.copy(rolesFile.toPath(), rolesBackup.toPath(), REPLACE_EXISTING)
        if (replacementsExisted) {
            Files.copy(replacementsFile.toPath(), replacementsBackup.toPath(), REPLACE_EXISTING)
        }
        if (genderHints != null && hintsExisted) {
            Files.copy(hintsFile.toPath(), hintsBackup.toPath(), REPLACE_EXISTING)
        }
        try {
            writeRoles(normalizeRoles(roles))
            writeReplacements(normalizeReplacements(replacements))
            if (genderHints != null) saveGenderHints(genderHints)
        } catch (error: Exception) {
            rollbackFile(rolesFile, rolesBackup, rolesExisted)
            rollbackFile(replacementsFile, replacementsBackup, replacementsExisted)
            if (genderHints != null) rollbackFile(hintsFile, hintsBackup, hintsExisted)
            invalidateCache(ROLES_FILE)
            invalidateCache(REPLACEMENTS_FILE)
            invalidateCache(GENDER_HINTS_FILE)
            throw if (error is RulesStoreException) error
            else RulesStoreException("还原失败，已回滚原有规则：${error.message}", error)
        }
    }

    /** 回滚单个文件；回滚本身失败时不掩盖原始异常，`.restore.bak` 仍可人工恢复。 */
    private fun rollbackFile(target: File, backup: File, existed: Boolean) {
        runCatching {
            if (existed && backup.isFile) {
                Files.copy(backup.toPath(), target.toPath(), REPLACE_EXISTING)
            } else if (!existed) {
                target.delete()
            }
        }
    }

    // ---- 归一化：保证默认分组存在、分组 id 唯一、条目引用的分组都存在 -----------

    private fun normalizeRoles(set: RuleSet<RoleRule>): RuleSet<RoleRule> {
        val groups = normalizeRuleGroups(set.groups)
        val known = groups.mapTo(HashSet()) { it.id }
        val seen = HashSet<String>()
        return RuleSet(
            groups = groups,
            items = set.items.map { rule ->
                rule.copy(
                    id = claimUniqueRuleId(seen, rule.id, "role"),
                    groupId = if (rule.groupId in known) rule.groupId else RuleGroup.DEFAULT_ID,
                    voiceIds = rule.voiceIds.distinct(),
                )
            },
        )
    }

    private fun normalizeReplacements(set: RuleSet<ReplacementRule>): RuleSet<ReplacementRule> {
        val groups = normalizeRuleGroups(set.groups)
        val known = groups.mapTo(HashSet()) { it.id }
        val seen = HashSet<String>()
        return RuleSet(
            groups = groups,
            items = set.items.map { rule ->
                rule.copy(
                    id = claimUniqueRuleId(seen, rule.id, "replacement"),
                    groupId = if (rule.groupId in known) rule.groupId else RuleGroup.DEFAULT_ID,
                )
            },
        )
    }

    private fun normalizeGenderHints(set: GenderHintSet): GenderHintSet {
        val seen = HashSet<String>()
        val ordered = set.rules.sortedBy { it.sortIndex }.mapIndexed { index, rule ->
            rule.copy(
                id = claimUniqueRuleId(seen, rule.id, "gender"),
                name = rule.name.trim(),
                sortIndex = index,
            )
        }
        return set.copy(rules = ordered)
    }

    // ---- 编码 ---------------------------------------------------------------

    private fun writeRoles(set: RuleSet<RoleRule>) =
        writeAtomically(ROLES_FILE, encodeRoot(set.groups, set.items.map(RuleJsonCodec::encodeRole)), rolesCache, set)

    private fun writeReplacements(set: RuleSet<ReplacementRule>) =
        writeAtomically(REPLACEMENTS_FILE, encodeRoot(set.groups, set.items.map(RuleJsonCodec::encodeReplacement)), replacementsCache, set)

    private fun encodeRoot(groups: List<RuleGroup>, items: List<JSONObject>) = JSONObject().apply {
        put("schema", SCHEMA)
        put("groups", RuleJsonCodec.encodeGroups(groups))
        put("items", JSONArray().apply { items.forEach(::put) })
    }

    // ---- 文件 IO ------------------------------------------------------------

    private fun parseRoot(name: String, text: String): JSONObject {
        val target = File(directory, name)
        val root = try {
            JSONObject(text)
        } catch (error: Exception) {
            preserveCorrupt(target, error)
        }
        if (root.optJSONArray("items") == null) {
            preserveCorrupt(target, IllegalStateException("缺少 items 数组"))
        }
        return root
    }

    private fun <T> loadCached(
        name: String,
        cache: MutableMap<String, CachedFile<T>>,
        empty: T,
        decode: (String) -> T,
    ): T {
        val target = File(directory, name)
        val key = File(canonicalDir, name).path
        val meta = ConfigFileMeta.inspect(target)
        if (meta == null) {
            cache.remove(key)
            return empty
        }
        val now = System.currentTimeMillis()
        val cached = cache[key]
        if (cached != null && cached.meta == meta && meta.isRacyClean(now, cached.verifiedAtMillis)) {
            return cached.value
        }
        val bytes = try {
            target.readBytes()
        } catch (error: Exception) {
            cache.remove(key)
            preserveCorrupt(target, error)
        }
        val freshMeta = ConfigFileMeta.inspect(target) ?: ConfigFileMeta(bytes.size.toLong(), target.lastModified(), meta.fileKey)
        val stamp = FileStamp.of(freshMeta, bytes)
        if (cached != null && cached.stamp == stamp) {
            cache[key] = cached.copy(meta = freshMeta, verifiedAtMillis = now)
            return cached.value
        }
        val parsed = try {
            decode(bytes.toString(Charsets.UTF_8))
        } catch (error: Exception) {
            cache.remove(key)
            throw error
        }
        if (cache.size >= MAX_CACHE_ENTRIES) cache.clear()
        cache[key] = CachedFile(freshMeta, stamp, now, parsed)
        return parsed
    }

    private fun invalidateCache(name: String) {
        val key = File(canonicalDir, name).path
        when (name) {
            ROLES_FILE -> rolesCache.remove(key)
            REPLACEMENTS_FILE -> replacementsCache.remove(key)
            GENDER_HINTS_FILE -> genderHintsCache.remove(key)
        }
    }

    private fun preserveCorrupt(target: File, cause: Exception): Nothing {
        val corrupt = File(directory, "${target.name}.corrupt")
        try {
            Files.copy(target.toPath(), corrupt.toPath(), REPLACE_EXISTING)
        } catch (copyError: Exception) {
            throw RulesStoreException("规则文件已损坏，且无法保存恢复副本", copyError)
        }
        throw RulesStoreException("规则文件已损坏，原文件已保留；可在「设置 → 备份与数据」中恢复备份", cause)
    }

    private fun checkSchema(root: JSONObject, name: String) {
        val schema = root.optInt("schema", -1)
        if (schema != SCHEMA) {
            throw RulesStoreException("$name 的 schema 不兼容（读取到 $schema，当前仅支持 $SCHEMA）")
        }
    }

    /** 非对象条目视为结构损坏：静默跳过会在下次保存时把它们永久丢掉。 */
    private fun items(root: JSONObject, name: String): List<JSONObject> {
        val array = root.getJSONArray("items")
        return (0 until array.length()).map { index ->
            array.optJSONObject(index) ?: preserveCorrupt(
                File(directory, name),
                IllegalStateException("items[$index] 不是对象"),
            )
        }
    }

    private fun <T> writeAtomically(
        name: String,
        root: JSONObject,
        cache: MutableMap<String, CachedFile<T>>? = null,
        value: T? = null,
    ) {
        invalidateCache(name)
        val target = File(directory, name)
        val text = root.toString(2)
        try {
            AtomicFiles.writeText(
                target = target,
                text = text,
                backupFile = File(directory, "$name.bak"),
            )
            if (cache != null && value != null) {
                val meta = ConfigFileMeta.inspect(target)
                if (meta != null) {
                    val bytes = text.toByteArray(Charsets.UTF_8)
                    val stamp = FileStamp.of(meta, bytes)
                    cache[File(canonicalDir, name).path] = CachedFile(meta, stamp, System.currentTimeMillis(), value)
                }
            }
        } catch (error: Exception) {
            throw RulesStoreException("无法保存 $name：${error.message}", error)
        }
    }

    private data class FileStamp(val length: Int, val lastModified: Long, val crc32: Long) {
        companion object {
            fun of(meta: ConfigFileMeta, bytes: ByteArray): FileStamp {
                val crc = CRC32().apply { update(bytes) }.value
                return FileStamp(bytes.size, meta.lastModifiedMillis, crc)
            }
        }
    }

    private data class CachedFile<T>(
        val meta: ConfigFileMeta,
        val stamp: FileStamp,
        val verifiedAtMillis: Long,
        val value: T,
    )

    private companion object {
        /** 应用进程与系统 TTS 服务可能同时触发迁移/写入，按进程全局串行化。 */
        val LOCK = CONFIGURATION_LOCK
        const val SCHEMA = 2
        const val ROLES_FILE = "roles.json"
        const val REPLACEMENTS_FILE = "replacements.json"
        const val GENDER_HINTS_FILE = "gender-hints.json"
        private const val MAX_CACHE_ENTRIES = 16
        private val rolesCache = HashMap<String, CachedFile<RuleSet<RoleRule>>>()
        private val replacementsCache = HashMap<String, CachedFile<RuleSet<ReplacementRule>>>()
        private val genderHintsCache = HashMap<String, CachedFile<GenderHintSet>>()
    }
}
