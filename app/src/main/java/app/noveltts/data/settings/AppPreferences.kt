package app.noveltts.data.settings

import android.content.Context
import android.content.SharedPreferences
import app.noveltts.data.config.CONFIGURATION_LOCK

/** Application-owned files. Only encrypted credentials retain a legacy import boundary. */
internal object AppPreferences {
    const val SETTINGS = "noveltts"
    const val READING = "noveltts.reading"
    const val TEXT = "noveltts.text"
    const val SECRETS = "noveltts.secrets"
    private const val RECEIPTS = "noveltts.migrations"

    fun open(context: Context, name: String = SETTINGS): SharedPreferences = synchronized(CONFIGURATION_LOCK) {
        val app = context.applicationContext
        val target = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        if (name != SECRETS) return@synchronized target
        val receipts = app.getSharedPreferences(RECEIPTS, Context.MODE_PRIVATE)
        if (!receipts.getBoolean(name, false)) {
            val source = app.getSharedPreferences("multitts.secrets", Context.MODE_PRIVATE)
            LegacyCredentials.copyOnce(source, target, receipts)
        }
        target
    }
}

/** Retained source copies never receive application writes or override newer target values. */
internal object LegacyCredentials {
    fun copyOnce(source: SharedPreferences, target: SharedPreferences, receipts: SharedPreferences) {
        val receipt = AppPreferences.SECRETS
        if (receipts.getBoolean(receipt, false)) return
        val pending = source.all.filterKeys { !target.contains(it) }
        val editor = target.edit()
        pending.forEach { (key, value) ->
            check(value is String) { "旧凭据格式无效，原副本已保留" }
            editor.putString(key, value)
        }
        // A failed commit can still update Android's in-memory map. Flush it again on retry,
        // even when all keys now appear present, before recording a durable receipt.
        check(editor.commit()) { "凭据复制失败，旧副本已保留" }
        // Separate from target: restoring or clearing settings must never resurrect legacy data.
        if (!receipts.edit().putBoolean(receipt, true).commit()) {
            // Failed commits also change memory; do not let this process skip a later retry.
            receipts.edit().remove(receipt).commit()
            error("凭据复制回执保存失败，重试可继续")
        }
    }
}
