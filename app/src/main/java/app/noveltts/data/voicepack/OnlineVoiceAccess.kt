package app.noveltts.data.voicepack

/** Ephemeral evidence belongs to one pack revision and account. Local overrides remain untouched. */
internal object OnlineVoiceAccess {
    // Local test outcome, distinct from HTTP 422 on an ordinary reading request.
    const val PROBE_FAILED = -1001
    private data class Key(
        val pack: String,
        val revision: String,
        val account: String?,
        val engine: String,
        val voice: String,
    )
    private val results = LinkedHashMap<Key, Int>(128, 0.75f, true)

    @Synchronized fun record(v: VoiceDescriptor, status: Int): Boolean {
        if (v.draftPreview || status !in setOf(200, 401, 403, PROBE_FAILED)) return false
        val key = Key(v.packId, v.contentRevision, v.accountStamp, v.engineCode, if (status == 401) "" else v.voiceCode)
        if (results.put(key, status) == status) return false
        if (results.size > 5000) results.remove(results.keys.first())
        return true
    }

    @Synchronized fun status(pack: VoicePack, stamp: String?, engineCode: String, code: String): Int? =
        results[Key(pack.id, pack.contentRevision, stamp, engineCode, "")] ?:
            results[Key(pack.id, pack.contentRevision, stamp, engineCode, code)]

    @Synchronized fun status(id: String, revision: String, stamp: String?, engineCode: String, code: String): Int? =
        results[Key(id, revision, stamp, engineCode, "")] ?:
            results[Key(id, revision, stamp, engineCode, code)]

    @Synchronized fun clear(packId: String) { results.keys.removeAll { it.pack == packId } }
}
