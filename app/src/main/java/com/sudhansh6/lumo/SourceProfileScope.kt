package com.sudhansh6.lumo

import java.util.UUID

/** An opaque browser profile is scoped to an exact source link, not its domain or display name.
 * This describes an identity, not permission to browse. Never migrate or copy an existing cookie jar.
 */
internal class SourceProfileScope private constructor(val id: String, val generation: Long, val origin: String) {
    val profileName: String = "lumo-source-" + WebHash.short("$id\n$generation\n$origin")
    fun permits(url: String): Boolean = WebUrls.normalize(url) == url &&
        WebUrls.permitsCapture(url) && WebUrls.origin(url) == origin

    companion object {
        fun exact(id: String, url: String, generation: Long): SourceProfileScope? {
            if (generation <= 0 || WebUrls.normalize(url) != url || !WebUrls.permitsCapture(url) ||
                id != WebSourceIds.forUrl(url)) return null
            return SourceProfileScope(id, generation, WebUrls.origin(url) ?: return null)
        }
        val fixtureOrigin = "https://lumo-profile-fixture.invalid"
        fun fixture(run: String): List<SourceProfileScope>? {
            val valid = runCatching { UUID.fromString(run).let { it.version() == 4 && it.toString() == run } }.getOrDefault(false)
            if (!valid) return null
            val a = "$fixtureOrigin/${run}-a"
            val b = "$fixtureOrigin/${run}-b"
            return listOfNotNull(exact(WebSourceIds.forUrl(a), a, 1), exact(WebSourceIds.forUrl(b), b, 1),
                exact(WebSourceIds.forUrl(a), a, 2)).takeIf { it.size == 3 }
        }
    }
}
