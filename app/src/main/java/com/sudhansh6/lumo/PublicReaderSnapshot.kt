package com.sudhansh6.lumo

import java.net.Inet4Address
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** Anonymous, bounded, static HTTPS evidence. This transport never receives a WebView session. */
internal object PublicReaderSnapshot {
    const val MAX_BYTES = 160 * 1024
    private val forbiddenSegments = setOf("login", "log-in", "signin", "sign-in", "logout", "auth", "oauth", "account")
    private val hostname = Regex("(?=.{4,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}")
    private val suffixes = setOf("local", "localhost", "internal", "test", "invalid", "example", "onion")

    fun target(raw: String): HttpUrl? {
        if (raw.length !in 1..512 || raw.any { it <= ' ' || it == '\\' } ||
            WebUrls.normalize(raw) != raw || !WebUrls.permitsCapture(raw)) return null
        val url = raw.toHttpUrlOrNull() ?: return null
        return url.takeIf {
            it.toString() == raw && it.scheme == "https" && it.port == 443 &&
                it.encodedUsername.isEmpty() && it.encodedPassword.isEmpty() && it.fragment == null &&
                it.query == null && hostname.matches(it.host) && it.host.substringAfterLast('.') !in suffixes &&
                '%' !in it.encodedPath && it.pathSegments.none { segment ->
                    segment.lowercase(java.util.Locale.ROOT) in forbiddenSegments
                }
        }
    }

    /** Use only one vetted family. DNS answers are checked by OkHttp's socket resolver, not preflighted separately. */
    fun publicAddress(ip: InetAddress): Boolean {
        if (ip !is Inet4Address) return false
        val bytes = ip.address.map { it.toInt() and 255 }
        val (a, b, c) = bytes
        return a in 1..223 && a !in setOf(10, 127) &&
            !(a == 100 && b in 64..127) && !(a == 169 && b == 254) &&
            !(a == 172 && b in 16..31) && !(a == 192 && b == 168) &&
            !(a == 192 && b == 0 && c in setOf(0, 2)) &&
            !(a == 192 && b == 88 && c == 99) &&
            !(a == 198 && (b in 18..19 || b == 51 && c == 100)) &&
            !(a == 203 && b == 0 && c == 113)
    }

    private val client by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .cookieJar(CookieJar.NO_COOKIES)
            .cache(null)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                val all = Dns.SYSTEM.lookup(hostname)
                val addresses = all.filter(::publicAddress)
                // Mixed public/private IPv4 answers are not a valid target, even if a public answer comes first.
                if (addresses.isEmpty() || all.any { it is Inet4Address && !publicAddress(it) })
                    throw UnknownHostException("Reader destination not public")
                    return addresses
                }
            })
            .callTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    fun fetch(raw: String): String? {
        val url = target(raw) ?: return null
        val request = Request.Builder().url(url)
            .header("Accept", "text/html").header("User-Agent", "LumoPublicReader/1").build()
        return runCatching {
            client.newCall(request).execute().use { response ->
                if (response.code != 200) return null
                val body = response.body ?: return null
                val type = body.contentType() ?: return null
                if (type.type != "text" || type.subtype != "html" ||
                    type.charset(Charsets.UTF_8) != Charsets.UTF_8 || body.contentLength() > MAX_BYTES) return null
                val buffer = okio.Buffer()
                val source = body.source()
                while (buffer.size <= MAX_BYTES) {
                    if (source.read(buffer, minOf(8192, MAX_BYTES + 1L - buffer.size)) < 0) break
                }
                if (buffer.size !in 1..MAX_BYTES.toLong()) return null
                buffer.readUtf8()
            }
        }.getOrNull()
    }
}
