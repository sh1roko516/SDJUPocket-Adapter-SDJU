package com.sh1roko.sdjupocket.adapters.sdju.notice

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

// Adapted from SDJUPocket core/common/BoundedJson.kt for standalone portal responses.
/**
 * Read one JSON object. Bound nesting before the platform's recursive parser runs, then
 * detect keys silently overwritten by Android. Callers separately limit bytes before reading.
 * The input may include private data, so do not propagate platform diagnostics or causes.
 */
internal fun boundedJsonObject(raw: String, maxDepth: Int): JSONObject {
    require(maxDepth in 1..32)
    try {
        val fields = countJsonFields(raw, maxDepth)
        val input = JSONTokener(raw)
        val root = JSONObject(input)
        require(input.nextClean() == '\u0000' && fieldCount(root) == fields)
        return root
    } catch (_: JSONException) {
        throw IllegalArgumentException("Invalid JSON object")
    } catch (_: IllegalArgumentException) {
        throw IllegalArgumentException("Invalid JSON object")
    }
}

// Disallow non-JSON comments, alternative delimiters and quote styles that could
// change how Android's lenient parser interprets structural characters.
private fun countJsonFields(raw: String, maxDepth: Int): Int {
    var fields = 0
    var depth = 0
    var quoted = false
    var escaped = false
    for (c in raw) when {
        escaped -> escaped = false
        quoted && c == '\\' -> escaped = true
        c == '"' -> quoted = !quoted
        quoted -> continue
        c == ':' -> fields++
        c == '{' || c == '[' -> require(++depth <= maxDepth)
        c == '}' || c == ']' -> require(--depth >= 0)
        else -> require(c != '\'' && c != '/' && c != '#' && c != '=' && c != ';' && c != '\u0000')
    }
    require(depth == 0 && !quoted)
    return fields
}

// Count object fields before and after decoding. A duplicate anywhere in the tree
// would otherwise be silently discarded by Android's JSONObject (even an escaped key).
private fun fieldCount(value: Any?): Int {
    var count = 0
    when (value) {
        is JSONObject -> {
            count = value.length()
            for (key in value.keys()) count += fieldCount(value.opt(key))
        }
        is JSONArray -> for (i in 0 until value.length()) count += fieldCount(value.opt(i))
    }
    return count
}
