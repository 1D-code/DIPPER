package com.example.dipperproxy

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** Turns the JSON the Go engine gives us into readable text. */
object FlowText {
    private const val MAX_CHARS = 200_000

    private val skipInCurl = setOf(
        "connection", "proxy-connection", "keep-alive", "proxy-authenticate",
        "proxy-authorization", "te", "trailer", "upgrade", "content-length",
        "transfer-encoding", "accept-encoding", "host"
    )

    fun url(f: JSONObject): String =
        "${f.getString("scheme")}://${f.getString("host")}${f.getString("path")}"

    fun searchText(o: JSONObject): String {
        val st = when {
            o.optString("error").isNotEmpty() -> "err"
            o.optBoolean("tunnel") -> "tun"
            else -> o.optInt("status").toString()
        }
        return "$st ${o.getString("method")} ${o.getString("host")}${o.getString("path")}".lowercase()
    }

    fun headersText(h: JSONObject?): String {
        if (h == null || h.length() == 0) return "(no headers)\n"
        val sb = StringBuilder()
        for (k in h.keys()) {
            val vals = h.getJSONArray(k)
            for (i in 0 until vals.length()) sb.append("$k: ${vals.getString(i)}\n")
        }
        return sb.toString()
    }

    fun headerValue(h: JSONObject?, name: String): String {
        if (h == null) return ""
        for (k in h.keys()) {
            if (k.equals(name, ignoreCase = true)) return h.getJSONArray(k).optString(0)
        }
        return ""
    }

    // ---------- scope ----------

    fun hostOnly(host: String): String {
        val i = host.lastIndexOf(':')
        return if (i > 0 && host.indexOf(':') == i) host.substring(0, i) else host
    }

    /** Empty scope means "everything". Patterns: example.com or *.example.com */
    fun inScope(host: String, patterns: List<String>): Boolean {
        if (patterns.isEmpty()) return true
        val h = hostOnly(host).lowercase()
        return patterns.any { p ->
            when {
                p.startsWith("*.") -> h == p.substring(2) || h.endsWith(p.substring(1))
                else -> h == p
            }
        }
    }

    /** The one scope list, shared by Dashboard, History and Recon -- same SharedPreferences
     *  key everywhere, so setting it in one place applies it everywhere ("universal"). */
    fun loadScope(ctx: Context): List<String> =
        (ctx.getSharedPreferences(ProxyService.PREFS, Context.MODE_PRIVATE).getString("scope", "") ?: "")
            .split("\n").map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()

    fun saveScope(ctx: Context, lines: List<String>) {
        val cleaned = lines.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        ctx.getSharedPreferences(ProxyService.PREFS, Context.MODE_PRIVATE)
            .edit().putString("scope", cleaned.joinToString("\n")).apply()
    }

    /** Turns anything someone might paste -- a bare host, "host/path", or a full URL with
     *  scheme/port/query -- into just the hostname, the way Dig and Port Map expect it. */
    fun cleanHost(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return s
        val withScheme = if (s.contains("://")) s else "http://$s"
        return try {
            Uri.parse(withScheme).host ?: s
        } catch (e: Exception) {
            s
        }
    }

    /** True once the text looks like a URL/path rather than a bare host being typed letter
     *  by letter -- the signal Dig uses to auto-run instead of waiting for a button tap. */
    fun looksLikeUrl(s: String): Boolean = s.contains("://") || s.contains("/")

    // ---------- bodies ----------

    private fun readAll(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        try {
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > 4_000_000) break
            }
        } catch (e: IOException) {
            // cut-off or damaged stream: keep whatever we managed to read
        }
        return out.toByteArray()
    }

    private fun strictUtf8(b: ByteArray): String? =
        try {
            if (b.contains(0.toByte())) {
                null
            } else {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(b)).toString()
            }
        } catch (e: CharacterCodingException) {
            null
        }

    /** Re-indents JSON without touching any value (numbers and escapes stay exactly as sent). */
    fun prettyJson(s: String): String? {
        val t = s.trim()
        if (t.isEmpty() || (t[0] != '{' && t[0] != '[') || t.length > 300_000) return null
        val out = StringBuilder()
        var indent = 0
        var inStr = false
        var esc = false
        var justOpened = false
        fun nl() {
            out.append('\n')
            repeat(indent) { out.append("  ") }
        }
        for (c in t) {
            if (inStr) {
                out.append(c)
                if (esc) esc = false else if (c == '\\') esc = true else if (c == '"') inStr = false
                continue
            }
            if (c == ' ' || c == '\n' || c == '\r' || c == '\t') continue
            if (c == '}' || c == ']') {
                indent--
                if (indent < 0) return null
                if (!justOpened) nl()
                out.append(c)
                justOpened = false
                continue
            }
            if (justOpened) {
                nl()
                justOpened = false
            }
            when (c) {
                '"' -> { inStr = true; out.append(c) }
                '{', '[' -> { out.append(c); indent++; justOpened = true }
                ',' -> { out.append(c); nl() }
                ':' -> out.append(": ")
                else -> out.append(c)
            }
        }
        return if (indent == 0 && !inStr) out.toString() else null
    }

    /** Body as readable text: decodes gzip/deflate, pretty-prints JSON, flags binary. */
    fun body(b64: String, headers: JSONObject?, truncated: Boolean): String {
        if (b64.isEmpty()) return "(empty)\n"
        var bytes = Base64.decode(b64, Base64.DEFAULT)
        val notes = ArrayList<String>()

        when (val enc = headerValue(headers, "Content-Encoding").lowercase().trim()) {
            "", "identity" -> {}
            "gzip", "x-gzip" -> {
                val out = try {
                    readAll(GZIPInputStream(ByteArrayInputStream(bytes)))
                } catch (e: IOException) {
                    ByteArray(0)
                }
                if (out.isNotEmpty()) { bytes = out; notes.add("decoded gzip") } else notes.add("gzip decode failed")
            }
            "deflate" -> {
                var out = readAll(InflaterInputStream(ByteArrayInputStream(bytes)))
                if (out.isEmpty()) {
                    out = readAll(InflaterInputStream(ByteArrayInputStream(bytes), Inflater(true)))
                }
                if (out.isNotEmpty()) { bytes = out; notes.add("decoded deflate") } else notes.add("deflate decode failed")
            }
            else -> notes.add("body is $enc-compressed (not decoded yet)")
        }
        if (truncated) notes.add("body was cut at 1 MiB")

        var text = strictUtf8(bytes)
        if (text == null && truncated && !bytes.contains(0.toByte())) {
            text = String(bytes, Charsets.UTF_8) // cut mid-character at the size limit
        }
        val shown = if (text == null) {
            "[binary data, ${bytes.size} bytes]"
        } else {
            val pretty = prettyJson(text) ?: text
            if (pretty.length > MAX_CHARS) pretty.take(MAX_CHARS) + "\n...(cut)" else pretty
        }
        val prefix = if (notes.isEmpty()) "" else "[" + notes.joinToString("; ") + "]\n"
        return prefix + shown + "\n"
    }

    // ---------- cURL ----------

    private fun sq(s: String) = "'" + s.replace("'", "'\\''") + "'"

    fun curl(f: JSONObject): String {
        val sb = StringBuilder("curl -i -X ${f.getString("method")} ${sq(url(f))}")
        val h = f.optJSONObject("req_headers")
        if (h != null) {
            for (k in h.keys()) {
                if (k.lowercase() in skipInCurl) continue
                val vals = h.getJSONArray(k)
                for (i in 0 until vals.length()) {
                    sb.append(" \\\n  -H ").append(sq("$k: ${vals.getString(i)}"))
                }
            }
        }
        val b64 = f.optString("req_body")
        if (b64.isNotEmpty()) {
            val text = strictUtf8(Base64.decode(b64, Base64.DEFAULT))
            if (text != null) sb.append(" \\\n  --data-raw ").append(sq(text))
            else sb.append("\n# (binary request body omitted)")
        }
        return sb.toString()
    }
}
