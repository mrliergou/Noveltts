package app.noveltts.ui.common

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import android.widget.Toast
import app.noveltts.data.voicepack.VoiceDescriptor
import java.util.Locale

fun formatSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024.0)
    bytes >= 1024L -> String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

fun voiceStatusLabel(voice: VoiceDescriptor): String = when {
    voice.usable && voice.isOnline -> "在线可用"
    voice.usable -> "离线可用"
    voice.licenseRequired -> "缺许可证"
    else -> "不可用"
}

fun voiceSubtitle(voice: VoiceDescriptor): String = buildString {
    append(voice.packName)
    append(" · ").append(voiceGenderLabel(voice.gender))
    append(" · ").append(voice.engineCode)
    if (voice.localeTag.isNotBlank()) append(" · ").append(voice.localeTag)
    append(if (voice.isOnline) " · 在线" else " · 离线")
}

fun copyToClipboard(
    context: Context,
    label: String,
    text: String,
    toastMessage: String? = null,
    sensitive: Boolean = false,
): Boolean {
    if (text.isBlank()) return false
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
    val copied = runCatching {
        val clip = ClipData.newPlainText(label, text)
        if (sensitive) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        manager.setPrimaryClip(clip)
    }.isSuccess
    if (copied && !toastMessage.isNullOrBlank()) {
        Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
    }
    return copied
}
