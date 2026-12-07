package com.sudhansh6.lumo

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import org.json.JSONObject

/** What a link card shows. [ok] = false is a cached failure: the card falls back to icon + domain. */
data class LinkPreview(
    val url: String,
    val siteName: String,
    val title: String,
    val description: String,
    val imageUrl: String?,
    val iconUrl: String?,
    val fetchedAt: Long,
    val ok: Boolean
)

/**
 * On-device link previews: one plain HTTP GET of the page's <head> (OpenGraph/Twitter/HTML tags),
 * at most [MAX_BYTES], [TIMEOUT_MS] timeouts, no cookies, no caches, http(s) only. Never via a model
 * or any Lumo service. Results and thumbnails live in filesDir/link-previews.
 */
object LinkPreviews {
    const val MAX_BYTES = 256 * 1024
    private const val TIMEOUT_MS = 5_000
    private const val MAX_IMAGE_BYTES = 2 * 1024 * 1024
    private const val FRESH_MS = 14L * 24 * 60 * 60 * 1000
    private const val RETRY_FAILED_MS = 24L * 60 * 60 * 1000
    private val bareUrl = Regex("^https?://[^\\s<>\"]+$")

    /** Bare URLs on their own line, in order (each becomes a preview card under its run). */
    fun bareUrls(text: String): List<String> = text.split('\n').map(String::trim).filter { bareUrl.matches(it) }.distinct()

    fun isBareUrlLine(line: String) = bareUrl.matches(line)

    fun enabled(context: Context): Boolean = runCatching { SettingsStore.read(context).linkPreviews }.getOrDefault(true)

    fun domain(url: String): String = runCatching { URL(url).host.removePrefix("www.") }.getOrDefault(url)

    /** The cached preview, or a fetched one (blocking; call off the main thread). */
    fun load(context: Context, url: String, now: Long = System.currentTimeMillis()): LinkPreview {
        val cached = cached(context, url)
        if (cached != null && now - cached.fetchedAt < (if (cached.ok) FRESH_MS else RETRY_FAILED_MS)) return cached
        val fetched = fetch(url, now)
        val result = if (!fetched.ok && cached?.ok == true) cached else fetched // keep a good card over a flaky refetch
        write(context, result)
        if (result.ok) {
            result.imageUrl?.let { image -> runCatching { download(image, thumbnail(context, url), MAX_IMAGE_BYTES) } }
            result.iconUrl?.let { icon -> runCatching { download(icon, favicon(context, url), MAX_BYTES) } }
        }
        return result
    }

    fun cached(context: Context, url: String): LinkPreview? = runCatching {
        val file = File(dir(context), "${key(url)}.json").takeIf(File::isFile) ?: return null
        val o = JSONObject(file.readText())
        LinkPreview(
            o.getString("url"), o.optString("site"), o.optString("title"), o.optString("description"),
            o.optString("image").ifBlank { null }, o.optString("icon").ifBlank { null }, o.optLong("at"), o.optBoolean("ok")
        )
    }.getOrNull()

    fun thumbnail(context: Context, url: String) = File(dir(context), "${key(url)}.img")
    fun favicon(context: Context, url: String) = File(dir(context), "${key(url)}.ico")

    private fun write(context: Context, p: LinkPreview) = runCatching {
        val o = JSONObject().put("url", p.url).put("site", p.siteName).put("title", p.title).put("description", p.description)
            .put("image", p.imageUrl.orEmpty()).put("icon", p.iconUrl.orEmpty()).put("at", p.fetchedAt).put("ok", p.ok)
        val dir = dir(context).apply { mkdirs() }
        val temp = File(dir, "${key(p.url)}.json.tmp")
        temp.writeText(o.toString())
        if (!temp.renameTo(File(dir, "${key(p.url)}.json"))) temp.delete()
    }

    private fun dir(context: Context) = File(context.filesDir, "link-previews")

    fun key(url: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        .take(16).joinToString("") { "%02x".format(it) }

    private fun open(url: String): HttpURLConnection? {
        val parsed = runCatching { URL(url) }.getOrNull() ?: return null
        if (parsed.protocol != "http" && parsed.protocol != "https") return null
        // No cookies: Android's HttpURLConnection sends none unless a process-wide CookieHandler is installed;
        // if one ever is, previews fail closed rather than send cookies.
        if (java.net.CookieHandler.getDefault() != null) return null
        return (parsed.openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            instanceFollowRedirects = true
            useCaches = false
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10) Lumo link preview")
            setRequestProperty("Accept", "text/html,application/xhtml+xml")
        }
    }

    private fun fetch(url: String, now: Long): LinkPreview {
        val failed = LinkPreview(url, domain(url), "", "", null, null, now, ok = false)
        val connection = open(url) ?: return failed
        return try {
            if (connection.responseCode !in 200..299) return failed
            val type = connection.contentType.orEmpty()
            if (type.isNotBlank() && !type.contains("html", ignoreCase = true)) return failed
            val bytes = readHead(connection)
            val charset = Regex("charset=([\\w-]+)", RegexOption.IGNORE_CASE).find(type)?.groupValues?.get(1)
                ?: Regex("<meta[^>]+charset=[\"']?([\\w-]+)", RegexOption.IGNORE_CASE).find(String(bytes, Charsets.ISO_8859_1))?.groupValues?.get(1)
            val html = String(bytes, runCatching { Charset.forName(charset ?: "UTF-8") }.getOrDefault(Charsets.UTF_8))
            parseHead(html, connection.url.toString(), now)
        } catch (_: Exception) {
            failed
        } finally {
            connection.disconnect()
        }
    }

    /** Reads until </head> or [MAX_BYTES], whichever comes first. */
    private fun readHead(connection: HttpURLConnection): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        connection.inputStream.use { input ->
            while (out.size() < MAX_BYTES) {
                val read = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES - out.size()))
                if (read <= 0) break
                out.write(buffer, 0, read)
                if (String(out.toByteArray(), Charsets.ISO_8859_1).contains("</head>", ignoreCase = true)) break
            }
        }
        return out.toByteArray()
    }

    private fun download(url: String, target: File, limit: Int) {
        val connection = open(url) ?: return
        try {
            if (connection.responseCode !in 200..299) return
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            connection.inputStream.use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    if (out.size() > limit) return
                }
            }
            target.parentFile?.mkdirs()
            val temp = File(target.parentFile, target.name + ".tmp")
            temp.writeBytes(out.toByteArray())
            if (!temp.renameTo(target)) temp.delete()
        } finally {
            connection.disconnect()
        }
    }

    // ---- Pure head parsing (JVM-tested) ----

    private val metaTag = Regex("<meta\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val linkTag = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val titleTag = Regex("<title[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE)
    private val attribute = Regex("([a-zA-Z_:][-a-zA-Z0-9_:.]*)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))")

    private fun attributes(tag: String): Map<String, String> = attribute.findAll(tag).associate { m ->
        m.groupValues[1].lowercase() to (m.groups[2]?.value ?: m.groups[3]?.value ?: m.groups[4]?.value.orEmpty())
    }

    fun parseHead(html: String, pageUrl: String, now: Long = 0L): LinkPreview {
        val head = html.substringBefore("</head>").substringBefore("</HEAD>")
        val meta = HashMap<String, String>()
        metaTag.findAll(head).forEach { tag ->
            val a = attributes(tag.value)
            val name = (a["property"] ?: a["name"] ?: a["itemprop"])?.lowercase() ?: return@forEach
            val content = a["content"]?.let(::decode)?.trim().orEmpty()
            if (content.isNotEmpty() && name !in meta) meta[name] = content
        }
        val title = meta["og:title"] ?: meta["twitter:title"] ?: titleTag.find(head)?.groupValues?.get(1)?.let(::decode)?.trim().orEmpty()
        val description = meta["og:description"] ?: meta["twitter:description"] ?: meta["description"].orEmpty()
        val image = (meta["og:image:secure_url"] ?: meta["og:image"] ?: meta["og:image:url"] ?: meta["twitter:image"] ?: meta["twitter:image:src"])
            ?.let { resolve(pageUrl, it) }
        val icons = linkTag.findAll(head).map { attributes(it.value) }.filter { (it["rel"] ?: "").contains("icon", ignoreCase = true) && !it["href"].isNullOrBlank() }.toList()
        val icon = (icons.firstOrNull { it["rel"]!!.contains("apple-touch-icon", true) } ?: icons.firstOrNull())?.get("href")
            ?.let { resolve(pageUrl, decode(it)) } ?: resolve(pageUrl, "/favicon.ico")
        val site = meta["og:site_name"] ?: meta["application-name"] ?: domain(pageUrl)
        val ok = title.isNotBlank() || description.isNotBlank()
        return LinkPreview(pageUrl, site.take(80), title.replace(Regex("\\s+"), " ").take(200), description.replace(Regex("\\s+"), " ").take(300), image, icon, now, ok)
    }

    private fun resolve(base: String, href: String): String? = runCatching {
        URL(URL(base), href).toString().takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }.getOrNull()

    private fun decode(text: String): String = text
        .replace(Regex("&#x([0-9a-fA-F]+);")) { m -> m.groupValues[1].toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value }
        .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value }
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&nbsp;", " ").replace("&amp;", "&")
}
