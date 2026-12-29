package com.sh1roko.sdjupocket.adapters.sdju.academic

import com.sh1roko.sdjupocket.contracts.academic.AcademicError
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.nodes.Document

// The page embeds examples and old declarations in comments and string literals.
// Track their boundaries only up to each potential assignment. Never evaluate a script.
internal fun String.codeMatches(pattern: Regex): Sequence<MatchResult> = sequence {
    var offset = 0
    for (candidate in pattern.findAll(this@codeMatches)) {
        val start = candidate.range.first
        while (offset < start) {
            when (val c = get(offset++)) {
                '/' -> when (getOrNull(offset)) {
                    '/' -> {
                        offset++
                        while (offset < length && get(offset) != '\n' && get(offset) != '\r') offset++
                    }
                    '*' -> {
                        val end = indexOf("*/", offset + 1)
                        if (end == -1) return@sequence
                        offset = end + 2
                    }
                }
                '"', '\'', '`' -> while (offset < length) {
                    when (get(offset++)) {
                        '\\' -> offset++
                        c -> break
                    }
                }
            }
        }
        if (offset == start) yield(candidate)
    }
}

internal fun Document.scripts() = select("script:not([src])").joinToString("\n;\n") { it.data() }

private fun invalidLiteral(): Nothing = throw AcademicError("无法识别教务页面中的数据，请稍后刷新")

// Read exactly one JS object or array. Inline pages also use single-quoted strings.
// Normalize quoted text only, leaving delimiters inside strings out of the depth count.
private fun JSONTokener.literal(): Any {
    var depth = 0
    val raw = buildString {
        do {
            when (val c = next()) {
                '\u0000' -> invalidLiteral()
                '"', '\'' -> append(JSONObject.quote(nextString(c)))
                '[', '{' -> {
                    if (++depth > 32) invalidLiteral()
                    append(c)
                }
                ']', '}' -> {
                    depth--
                    append(c)
                }
                else -> append(c)
            }
        } while (depth > 0)
    }
    return when (raw.firstOrNull()) {
        '[' -> academicArray(raw)
        '{' -> academicJson(raw)
        else -> invalidLiteral()
    }
}

internal fun String.jsValue(name: String): Any? {
    val declaration = Regex("""\b(?:var|let|const)\s+$name\s*=\s*""")
    val start = codeMatches(declaration).firstOrNull()?.range?.last ?: return null
    val rest = substring(start + 1)
    // A parsed prefix such as [] in [].concat(...) is not the value of the assignment.
    val wrapped = rest.startsWith("JSON.parse(")
    val source = JSONTokener(if (wrapped) rest.substringAfter('(') else rest)
    return try {
        val value = if (wrapped) {
            val quote = source.nextClean()
            if (quote != '\'' && quote != '"') invalidLiteral()
            val literal = JSONTokener(source.nextString(quote).trimStart())
            val decoded = literal.literal()
            if (literal.nextClean() != '\u0000' || source.nextClean() != ')') invalidLiteral()
            decoded
        } else source.literal()
        if (!source.assignmentEnds()) invalidLiteral()
        value
    } catch (_: JSONException) {
        invalidLiteral()
    }
}

private fun JSONTokener.assignmentEnds(): Boolean {
    var c = next()
    var lineBreak = false
    while (c.isWhitespace()) {
        if (c == '\n' || c == '\r') lineBreak = true
        c = next()
    }
    if (c == '\u0000' || c == ';' || c == ',' || c == '}') return true
    // Without a semicolon, a declaration on a new line cannot continue the expression.
    if (!lineBreak) return false
    val keyword = when (c) {
        'v' -> "var"
        'l' -> "let"
        'c' -> "const"
        else -> return false
    }
    return c + next(keyword.length - 1) == keyword && next().isWhitespace()
}
