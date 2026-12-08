package app.noveltts.domain

import java.io.File
import java.security.MessageDigest

private const val HEX_DIGITS = "0123456789abcdef"

internal fun ByteArray.toHexLower(limitBytes: Int = size): String {
    val count = minOf(size, limitBytes)
    return buildString(count * 2) {
        for (index in 0 until count) {
            val value = this@toHexLower[index].toInt() and 0xFF
            append(HEX_DIGITS[value ushr 4])
            append(HEX_DIGITS[value and 0x0F])
        }
    }
}

internal fun ByteArray.sha256(): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(this)

internal fun ByteArray.sha256Hex(limitBytes: Int = 32): String =
    sha256().toHexLower(limitBytes)

internal fun String.sha256Hex(limitBytes: Int = 32): String =
    toByteArray(Charsets.UTF_8).sha256Hex(limitBytes)

internal fun File.sha256Hex(): String = inputStream().use { stream ->
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val read = stream.read(buffer)
        if (read <= 0) break
        digest.update(buffer, 0, read)
    }
    digest.digest().toHexLower()
}
