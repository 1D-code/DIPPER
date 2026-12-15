package com.example.dipperproxy

/**
 * Hand-written, heuristic tokenizers for coloring HTTP/JSON/HTML text like a code editor.
 * Deliberately pure Kotlin (String in, plain data out) rather than touching
 * android.text.Editable directly, so the actual logic -- where an off-by-one or an
 * infinite loop would hide -- can be unit tested outside the Android runtime. CodeView
 * is the thin, untestable glue that turns a List<Span> into real text spans.
 */
object SyntaxTokens {

    enum class TokColor {
        METHOD, STATUS_2XX, STATUS_3XX, STATUS_4XX, STATUS_5XX, HEADER_NAME,
        JSON_KEY, JSON_STRING, JSON_NUMBER, JSON_LITERAL, JSON_PUNCT,
        HTML_TAG, HTML_ATTR, HTML_ATTR_VALUE, HTML_COMMENT,
    }

    data class Span(val start: Int, val end: Int, val color: TokColor, val bold: Boolean = false)

    private val requestLineRe = Regex("^([A-Za-z]+)\\s+\\S+\\s+HTTP/\\S+")
    // Matches both a real wire status line ("HTTP/1.1 200 OK") and FlowActivity's own
    // plain "HTTP 200" summary line, since both appear in text this tokenizer sees.
    private val statusLineRe = Regex("^HTTP\\S*\\s+(\\d{3})")

    private fun statusColor(code: Int): TokColor = when {
        code in 200..299 -> TokColor.STATUS_2XX
        code in 300..399 -> TokColor.STATUS_3XX
        code in 400..499 -> TokColor.STATUS_4XX
        code >= 500 -> TokColor.STATUS_5XX
        else -> TokColor.STATUS_2XX
    }

    private fun forEachLine(text: String, action: (start: Int, end: Int) -> Unit) {
        var start = 0
        val n = text.length
        var i = 0
        while (i <= n) {
            if (i == n || text[i] == '\n') {
                action(start, i)
                start = i + 1
            }
            i++
        }
    }

    /** A request or response: method/status line, header names, and -- if the body
     *  looks like JSON or HTML -- the body gets its own tokens too. */
    fun http(text: String): List<Span> {
        val spans = ArrayList<Span>()
        var lineIndex = 0
        var inHeaders = true
        var bodyStart = -1
        forEachLine(text) { start, end ->
            val line = text.substring(start, end)
            if (lineIndex == 0) {
                val reqMatch = requestLineRe.find(line)
                if (reqMatch != null) {
                    val g = reqMatch.groups[1]!!
                    spans.add(Span(start + g.range.first, start + g.range.last + 1, TokColor.METHOD, bold = true))
                } else {
                    val statMatch = statusLineRe.find(line)
                    if (statMatch != null) {
                        val g = statMatch.groups[1]!!
                        val code = g.value.toIntOrNull() ?: 0
                        spans.add(Span(start + g.range.first, start + g.range.last + 1, statusColor(code), bold = true))
                    }
                }
            } else if (inHeaders) {
                if (line.isBlank()) {
                    inHeaders = false
                    bodyStart = end + 1
                } else {
                    val colon = line.indexOf(':')
                    if (colon > 0) spans.add(Span(start, start + colon, TokColor.HEADER_NAME))
                }
            }
            lineIndex++
        }
        if (bodyStart in 0 until text.length) {
            val bodyTrimmed = text.substring(bodyStart).trimStart()
            when {
                bodyTrimmed.startsWith("{") || bodyTrimmed.startsWith("[") -> spans.addAll(json(text, bodyStart, text.length))
                bodyTrimmed.startsWith("<") -> spans.addAll(html(text, bodyStart, text.length))
            }
        }
        return spans
    }

    private fun matchesWord(text: String, i: Int, to: Int, word: String): Boolean {
        if (i + word.length > to) return false
        for (k in word.indices) if (text[i + k] != word[k]) return false
        val after = i + word.length
        return after >= to || !text[after].isLetterOrDigit()
    }

    /** A JSON document or fragment, over [from, to). Keys are colored differently from
     *  string values by checking whether a `:` follows the closing quote. */
    fun json(text: String, from: Int = 0, to: Int = text.length): List<Span> {
        val spans = ArrayList<Span>()
        var i = from
        while (i < to) {
            val c = text[i]
            when {
                c == '"' -> {
                    val strStart = i
                    i++
                    while (i < to && text[i] != '"') {
                        if (text[i] == '\\' && i + 1 < to) i++
                        i++
                    }
                    i = (i + 1).coerceAtMost(to)
                    var j = i
                    while (j < to && text[j].isWhitespace()) j++
                    val isKey = j < to && text[j] == ':'
                    spans.add(Span(strStart, i, if (isKey) TokColor.JSON_KEY else TokColor.JSON_STRING))
                }
                c.isDigit() || (c == '-' && i + 1 < to && text[i + 1].isDigit()) -> {
                    val numStart = i
                    i++
                    while (i < to && (text[i].isDigit() || text[i] in ".eE+-")) i++
                    spans.add(Span(numStart, i, TokColor.JSON_NUMBER))
                }
                matchesWord(text, i, to, "true") -> { spans.add(Span(i, i + 4, TokColor.JSON_LITERAL)); i += 4 }
                matchesWord(text, i, to, "false") -> { spans.add(Span(i, i + 5, TokColor.JSON_LITERAL)); i += 5 }
                matchesWord(text, i, to, "null") -> { spans.add(Span(i, i + 4, TokColor.JSON_LITERAL)); i += 4 }
                c == '{' || c == '}' || c == '[' || c == ']' || c == ':' || c == ',' -> {
                    spans.add(Span(i, i + 1, TokColor.JSON_PUNCT)); i++
                }
                else -> i++
            }
        }
        return spans
    }

    private fun matchesLiteral(text: String, i: Int, to: Int, lit: String): Boolean {
        if (i + lit.length > to) return false
        for (k in lit.indices) if (text[i + k] != lit[k]) return false
        return true
    }

    /** HTML/XML-ish markup over [from, to): tag names, attribute names, quoted attribute
     *  values, and comments. A heuristic, not a spec parser -- every branch strictly
     *  advances its position, so malformed input degrades rather than hangs. */
    fun html(text: String, from: Int = 0, to: Int = text.length): List<Span> {
        val spans = ArrayList<Span>()
        var i = from
        while (i < to) {
            if (text[i] == '<') {
                if (matchesLiteral(text, i, to, "<!--")) {
                    val end = text.indexOf("-->", i)
                    val commentEnd = if (end < 0) to else (end + 3).coerceAtMost(to)
                    spans.add(Span(i, commentEnd, TokColor.HTML_COMMENT))
                    i = commentEnd
                    continue
                }
                val closeAngle = text.indexOf('>', i)
                val tagEnd = if (closeAngle < 0 || closeAngle >= to) to else closeAngle + 1

                var p = i + 1
                if (p < tagEnd && text[p] == '/') p++
                val nameStart = p
                while (p < tagEnd && (text[p].isLetterOrDigit() || text[p] == '-')) p++
                if (p > nameStart) spans.add(Span(nameStart, p, TokColor.HTML_TAG, bold = true))

                while (p < tagEnd) {
                    while (p < tagEnd && text[p].isWhitespace()) p++
                    if (p >= tagEnd || text[p] == '>' || text[p] == '/') break
                    val attrStart = p
                    while (p < tagEnd && text[p] != '=' && text[p] != '>' && text[p] != '/' && !text[p].isWhitespace()) p++
                    if (p > attrStart) {
                        spans.add(Span(attrStart, p, TokColor.HTML_ATTR))
                    } else {
                        p++ // stray character (e.g. a bare quote): force progress, nothing to color
                        continue
                    }
                    while (p < tagEnd && text[p].isWhitespace()) p++
                    if (p < tagEnd && text[p] == '=') {
                        p++
                        while (p < tagEnd && text[p].isWhitespace()) p++
                        if (p < tagEnd && (text[p] == '"' || text[p] == '\'')) {
                            val quote = text[p]
                            val vStart = p
                            p++
                            while (p < tagEnd && text[p] != quote) p++
                            p = (p + 1).coerceAtMost(tagEnd)
                            spans.add(Span(vStart, p, TokColor.HTML_ATTR_VALUE))
                        }
                    }
                }
                i = tagEnd
            } else {
                i++
            }
        }
        return spans
    }

    /** Sniffs which highlighter fits free-form text (Decoder's output, Comparer's
     *  slots, Source's body) -- JSON if it parses as a JSON value, HTML if it looks
     *  tag-like, else no highlighting. */
    fun detect(text: String): List<Span> {
        val t = text.trim()
        return when {
            t.startsWith("{") || t.startsWith("[") -> json(text)
            t.startsWith("<") && Regex("<[a-zA-Z!/]").containsMatchIn(t) -> html(text)
            else -> emptyList()
        }
    }
}
