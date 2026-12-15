package com.example.dipperproxy

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * A small Burp-style spider. Breadth-first from a start URL: fetches each page, pulls out
 * links (href/src/action, meta refresh, optionally endpoints inside JavaScript), reads
 * robots.txt and sitemap.xml for hidden paths, and records the forms it sees (listed, never
 * submitted). It stays on the start host (optionally its subdomains), honors Dipper's scope
 * list, and stops at a page limit and a depth limit. Plain network code, no UI, so it can be
 * driven from any screen.
 */
class Crawler(private val cfg: Config, private val listener: Listener) {

    data class Config(
        val startUrl: String,
        val maxPages: Int,
        val maxDepth: Int,
        val includeSubdomains: Boolean,
        val useRobotsAndSitemap: Boolean,
        val parseJs: Boolean,
        val ignoreCertErrors: Boolean,
        val scope: List<String>,
        val threads: Int = 4
    )

    data class Form(val action: String, val method: String, val fields: List<String>)

    data class Page(
        val url: String,
        val status: Int,          // 0 = the request itself failed (see error)
        val contentType: String,
        val size: Long,
        val depth: Int,
        val foundOn: String,
        val error: String,
        val linkCount: Int,
        val forms: List<Form>,
        val location: String      // redirect target, if any
    )

    interface Listener {
        /** Called from worker threads. */
        fun onPage(page: Page)
        fun onProgress(fetched: Int, queued: Int)
        fun onFinished(stopped: Boolean)
    }

    private class Item(val url: String, val depth: Int, val from: String)

    private val seen: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val queue = ConcurrentLinkedQueue<Item>()
    private val inFlight = AtomicInteger(0)
    private val fetched = AtomicInteger(0)
    private val accepted = AtomicInteger(0)
    @Volatile private var cancelled = false
    private var startHost = ""

    fun stop() { cancelled = true }

    /** Throws IllegalArgumentException (with a user-readable message) for a bad start URL. */
    fun start() {
        val first = normalize(cfg.startUrl)
            ?: throw IllegalArgumentException("Not a valid http(s) URL")
        startHost = URL(first).host.lowercase().removePrefix("www.")
        if (startHost.isEmpty()) throw IllegalArgumentException("Start URL has no host")

        enqueue(first, 0, "(start)")
        if (cfg.useRobotsAndSitemap) {
            val u = URL(first)
            val port = if (u.port != -1 && u.port != u.defaultPort) ":${u.port}" else ""
            val origin = "${u.protocol}://${u.host}$port"
            enqueue("$origin/robots.txt", 1, "(robots hint)")
            enqueue("$origin/sitemap.xml", 1, "(sitemap hint)")
        }

        val workers = (1..cfg.threads.coerceIn(1, 8)).map {
            Thread { workerLoop() }.apply { isDaemon = true; start() }
        }
        Thread {
            workers.forEach { try { it.join() } catch (_: InterruptedException) {} }
            listener.onFinished(cancelled)
        }.apply { isDaemon = true; start() }
    }

    // ---------------- queue + workers ----------------

    private fun workerLoop() {
        while (!cancelled) {
            inFlight.incrementAndGet()
            val item = queue.poll()
            if (item == null) {
                val busy = inFlight.decrementAndGet()
                if (busy == 0 && queue.isEmpty()) return
                try { Thread.sleep(40) } catch (_: InterruptedException) { return }
                continue
            }
            try {
                process(item)
            } catch (_: Exception) {
                // one bad page must never kill the crawl
            } finally {
                inFlight.decrementAndGet()
            }
        }
    }

    private fun enqueue(abs: String, depth: Int, from: String) {
        if (cancelled || depth > cfg.maxDepth) return
        val n = normalize(abs) ?: return
        if (!inScope(n)) return
        if (!seen.add(n)) return
        if (accepted.incrementAndGet() > cfg.maxPages) {
            accepted.decrementAndGet()
            return
        }
        queue.add(Item(n, depth, from))
    }

    private fun inScope(url: String): Boolean = try {
        val host = URL(url).host.lowercase()
        val hostOk = host == startHost || host == "www.$startHost" ||
            (cfg.includeSubdomains && host.endsWith(".$startHost"))
        hostOk && (cfg.scope.isEmpty() || FlowText.inScope(host, cfg.scope))
    } catch (e: Exception) {
        false
    }

    // ---------------- fetching ----------------

    private fun process(item: Item) {
        val conn = try {
            open(item.url)
        } catch (e: Exception) {
            emit(errorPage(item, e)); return
        }
        try {
            val status = conn.responseCode
            val ctype = (conn.contentType ?: "").substringBefore(';').trim().lowercase()
            val declared = conn.getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: -1L
            val location = conn.getHeaderField("Location") ?: ""
            var size = if (declared >= 0) declared else 0L
            val links = LinkedHashSet<String>()
            var forms: List<Form> = emptyList()
            var linkDepth = item.depth + 1

            if (status in 200..299 && isTextual(ctype)) {
                val bytes = readCapped(conn.inputStream, MAX_BODY)
                if (declared < 0) size = bytes.size.toLong()
                val body = String(bytes, Charsets.UTF_8)
                val path = try { URL(item.url).path.lowercase() } catch (e: Exception) { "" }
                when {
                    path.endsWith("/robots.txt") -> parseRobots(item.url, body, links)
                    ctype.contains("xml") && !ctype.contains("html") || path.endsWith(".xml") ->
                        parseSitemap(item.url, body, links)
                    ctype.contains("javascript") || path.endsWith(".js") ->
                        if (cfg.parseJs) parseJs(item.url, body, links)
                    ctype.contains("html") || ctype.isEmpty() -> {
                        parseHtml(item.url, body, links)
                        forms = parseForms(item.url, body)
                        for (f in forms) resolve(item.url, f.action)?.let { links.add(it) }
                    }
                }
            } else if (status in 300..399 && location.isNotEmpty()) {
                resolve(item.url, location)?.let { links.add(it) }
                linkDepth = item.depth // following a redirect isn't going deeper
            }

            for (l in links) enqueue(l, linkDepth, item.url)
            emit(Page(item.url, status, ctype, size, item.depth, item.from, "", links.size, forms, location))
        } catch (e: Exception) {
            emit(errorPage(item, e))
        } finally {
            try { conn.disconnect() } catch (_: Exception) {}
        }
    }

    private fun emit(p: Page) {
        fetched.incrementAndGet()
        listener.onPage(p)
        listener.onProgress(fetched.get(), queue.size)
    }

    private fun errorPage(item: Item, e: Exception) = Page(
        item.url, 0, "", 0, item.depth, item.from,
        e.javaClass.simpleName + (e.message?.let { ": $it" } ?: ""),
        0, emptyList(), ""
    )

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        c.connectTimeout = 8000
        c.readTimeout = 10000
        c.requestMethod = "GET"
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) Dipper-Crawler")
        c.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        if (c is HttpsURLConnection && cfg.ignoreCertErrors) {
            c.sslSocketFactory = trustAll.socketFactory
            c.hostnameVerifier = HostnameVerifier { _, _ -> true }
        }
        return c
    }

    private val trustAll: SSLContext by lazy {
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
            }), SecureRandom())
        }
    }

    private fun readCapped(input: InputStream, cap: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        input.use { s ->
            while (out.size() < cap) {
                val n = s.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }

    private fun isTextual(ctype: String): Boolean =
        ctype.isEmpty() || ctype.startsWith("text/") || ctype.contains("json") ||
            ctype.contains("xml") || ctype.contains("javascript")

    // ---------------- URL helpers ----------------

    /** Absolute http(s) URL, lowercase host, no fragment, default port dropped. */
    private fun normalize(raw: String): String? = try {
        val u = URL(raw.trim().substringBefore('#'))
        if (u.protocol != "http" && u.protocol != "https") {
            null
        } else {
            val port = if (u.port == -1 || u.port == u.defaultPort) "" else ":${u.port}"
            val file = if (u.file.isEmpty()) "/" else u.file
            "${u.protocol}://${u.host.lowercase()}$port$file"
        }
    } catch (e: Exception) {
        null
    }

    /** Resolve [href] against [base]; null for things that aren't crawlable links. */
    private fun resolve(base: String, href: String): String? = try {
        val h = href.trim().replace("&amp;", "&")
        val l = h.lowercase()
        if (h.isEmpty() || h.startsWith("#") || l.startsWith("javascript:") || l.startsWith("mailto:") ||
            l.startsWith("tel:") || l.startsWith("data:") || l.startsWith("blob:") || l.startsWith("about:")
        ) null else URL(URL(base), h).toString().substringBefore('#')
    } catch (e: Exception) {
        null
    }

    // ---------------- parsing ----------------

    private fun parseHtml(base: String, body: String, out: MutableSet<String>) {
        for (m in ATTR_LINK.findAll(body)) {
            val v = m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } ?: continue
            resolve(base, v)?.let { out.add(it) }
        }
        for (m in SRCSET.findAll(body)) {
            val v = m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } ?: continue
            for (part in v.split(',')) {
                resolve(base, part.trim().substringBefore(' '))?.let { out.add(it) }
            }
        }
        for (m in META_REFRESH.findAll(body)) resolve(base, m.groupValues[1])?.let { out.add(it) }
    }

    private fun parseJs(base: String, body: String, out: MutableSet<String>) {
        for (m in JS_PATH.findAll(body)) {
            val v = m.groupValues[1]
            if (v.length < 3 || !v.any { it.isLetter() }) continue
            resolve(base, v)?.let { out.add(it) }
        }
    }

    private fun parseRobots(base: String, body: String, out: MutableSet<String>) {
        for (line in body.lineSequence()) {
            val t = line.substringBefore('#').trim()
            val idx = t.indexOf(':')
            if (idx < 0) continue
            val key = t.substring(0, idx).trim().lowercase()
            val value = t.substring(idx + 1).trim()
            when (key) {
                "allow", "disallow" -> {
                    val path = value.substringBefore('*').substringBefore('$')
                    if (path.length > 1) resolve(base, path)?.let { out.add(it) }
                }
                "sitemap" -> resolve(base, value)?.let { out.add(it) }
            }
        }
    }

    private fun parseSitemap(base: String, body: String, out: MutableSet<String>) {
        for (m in SITEMAP_LOC.findAll(body)) resolve(base, m.groupValues[1])?.let { out.add(it) }
    }

    private fun parseForms(base: String, body: String): List<Form> {
        val result = ArrayList<Form>()
        for (m in FORM.findAll(body)) {
            val tag = m.groupValues[1]
            val inner = m.groupValues[2]
            val action = attr(tag, "action").orEmpty()
            val method = (attr(tag, "method") ?: "GET").uppercase()
            val fields = LinkedHashSet<String>()
            for (f in FIELD.findAll(inner)) {
                val name = f.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
                if (!name.isNullOrEmpty()) fields.add(name)
            }
            result.add(Form(resolve(base, action.ifEmpty { base }) ?: action, method, fields.toList()))
            if (result.size >= 50) break
        }
        return result
    }

    private fun attr(tag: String, name: String): String? {
        val m = Regex("""\b$name\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))""", RegexOption.IGNORE_CASE).find(tag)
            ?: return null
        return m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
    }

    companion object {
        private const val MAX_BODY = 1_000_000

        private val ATTR_LINK = Regex(
            """(?:href|src|action|data-src|data-href|poster)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))""",
            RegexOption.IGNORE_CASE
        )
        private val SRCSET = Regex(
            """srcset\s*=\s*(?:"([^"]*)"|'([^']*)')""",
            RegexOption.IGNORE_CASE
        )
        private val META_REFRESH = Regex(
            """<meta[^>]+http-equiv\s*=\s*["']?refresh["']?[^>]*content\s*=\s*["'][^"']*url=([^"'>\s]+)""",
            RegexOption.IGNORE_CASE
        )
        private val JS_PATH = Regex(
            """["'`]((?:https?:)?//[^\s"'`<>\\]{4,}|/[A-Za-z0-9_\-./~%]+(?:\?[^\s"'`<>\\]*)?)["'`]"""
        )
        private val SITEMAP_LOC = Regex("""<loc>\s*([^<\s]+)\s*</loc>""", RegexOption.IGNORE_CASE)
        private val FORM = Regex(
            """<form\b([^>]*)>(.*?)</form>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val FIELD = Regex(
            """<(?:input|textarea|select|button)\b[^>]*?\bname\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))""",
            RegexOption.IGNORE_CASE
        )
    }
}
