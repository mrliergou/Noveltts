package app.noveltts.domain

import java.io.Serializable

/**
 * Bounded, pure-memory dialogue state carried between sequential requests (e.g. external reader
 * sending one paragraph per System TTS call). Stores only role IDs and turn flags, never novel text.
 */
data class DialogueCarryover(
    val lastRoleId: String? = null,
    val otherRoleId: String? = null,
    val narrationActorRoleId: String? = null,
    val narrationGap: Int = 0,
    val consecutiveBareTurns: Int = 0,
    val lastActorRoleId: String? = null,
    val lastMaleRoleId: String? = null,
    val lastFemaleRoleId: String? = null,
    val lastPronounRoleId: String? = null,
    val lastPronounChar: Char? = null,
) : Serializable {
    val isEmpty: Boolean
        get() = lastRoleId == null && otherRoleId == null && narrationActorRoleId == null &&
            lastActorRoleId == null && lastMaleRoleId == null && lastFemaleRoleId == null &&
            lastPronounRoleId == null
}

/**
 * In-memory short-lived session tracker per entry point. Never persisted to disk;
 * invalidated automatically on TTL expiry, book switch, or role configuration change.
 */
object DialogueSessionMemory {
    const val DEFAULT_TTL_MS = 90_000L

    private data class Entry(
        val bookId: String,
        val bookRevision: String,
        val rolesDigest: String,
        val carryover: DialogueCarryover,
        val updatedAtMs: Long,
    )

    private val entries = HashMap<String, Entry>()

    @Synchronized
    fun peek(
        scope: String,
        bookId: String,
        bookRevision: String,
        rolesDigest: String,
        nowMs: Long = System.currentTimeMillis(),
        ttlMs: Long = DEFAULT_TTL_MS,
    ): DialogueCarryover? {
        val saved = entries[scope] ?: return null
        if (nowMs < saved.updatedAtMs ||
            nowMs - saved.updatedAtMs > ttlMs ||
            saved.bookId != bookId ||
            saved.bookRevision != bookRevision ||
            saved.rolesDigest != rolesDigest
        ) {
            entries.remove(scope)
            return null
        }
        return saved.carryover
    }

    @Synchronized
    fun commit(
        scope: String,
        bookId: String,
        bookRevision: String,
        rolesDigest: String,
        carryover: DialogueCarryover?,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (carryover == null || carryover.isEmpty) {
            entries.remove(scope)
            return
        }
        entries[scope] = Entry(bookId, bookRevision, rolesDigest, carryover, nowMs)
    }

    @Synchronized
    fun clear(scope: String) {
        entries.remove(scope)
    }

    @Synchronized
    fun clearAll() {
        entries.clear()
    }

    fun rolesDigest(roles: RuleSet<RoleRule>, cues: CueProfile? = null): String {
        val groupsPart = roles.groups.joinToString("|") { "${it.id}:${it.enabled}" }
        val itemsPart = roles.items.joinToString("|") {
            "${it.id}:${it.enabled}:${it.groupId}:${it.matchScope}:${it.matchMode}:${it.pattern}:${it.voiceIds.joinToString(",")}"
        }
        val cuePart = cues?.let { "#${it.id}#${it.words.fingerprint()}" }.orEmpty()
        return "$groupsPart#$itemsPart$cuePart".sha256Hex().take(16)
    }
}
