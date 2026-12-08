package app.noveltts.data

import org.json.JSONArray
import org.json.JSONObject

/** Android optString coerces JSON null to "null"; keep persisted values platform independent. */
internal fun JSONObject.stringOrDefault(key: String, fallback: String = ""): String =
    if (isNull(key)) fallback else optString(key, fallback)

internal fun JSONArray.stringOrDefault(index: Int, fallback: String = ""): String =
    if (isNull(index)) fallback else optString(index, fallback)

internal fun JSONObject?.stringMap(maxEntries: Int = 1000, maxValueChars: Int = 160): Map<String, String> =
    this?.keys()?.asSequence()?.take(maxEntries)
        ?.associateWith { stringOrDefault(it).take(maxValueChars) }
        ?: emptyMap()
