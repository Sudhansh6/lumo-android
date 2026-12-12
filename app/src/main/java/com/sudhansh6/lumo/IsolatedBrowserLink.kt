package com.sudhansh6.lumo

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.net.URI
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Source-specific browser authority, separate from the legacy connector and all reader grants. */
@Serializable
internal data class IsolatedBrowserLink(val source: String, val generation: Long, val page: String,
                                        val nonce: String, val revoked: Boolean = false) {
    fun valid(): Boolean = SourceProfileScope.exact(source, page, generation) != null &&
        runCatching { UUID.fromString(nonce).let { it.version() == 4 && it.toString() == nonce } }.getOrDefault(false)

    fun matches(value: WebSource?): Boolean = !revoked && valid() && value?.id == source &&
        value.addedAt == generation && value.url == page

    val directory: String get() = "source_link_$nonce"
}

internal object IsolatedBrowserLinks {
    private fun file(context: Context, id: String): AtomicFile =
        AtomicFile(File(context.noBackupFilesDir, "isolated-browser-$id"))

    fun read(context: Context, id: String): IsolatedBrowserLink? {
        if (!WebSourceIds.isSafe(id)) return null
        return runCatching {
            val path = file(context, id)
            if (path.baseFile.length() > 4_096) return null
            Json.decodeFromString(IsolatedBrowserLink.serializer(), path.readFully().decodeToString())
                .takeIf { it.source == id && it.valid() }
        }.getOrNull()
    }

    fun profile(profiles: List<WebSiteProfile>, source: WebSource): WebSiteProfile? =
        profiles.singleOrNull { it.isolatedLogin && it.desktop && it.url == source.url &&
            WebUrls.origin(it.url) == "https://${it.host}" && it.publicBrowserCheckHosts.isNotEmpty() }

    @Synchronized fun acquire(context: Context, source: WebSource): IsolatedBrowserLink? {
        if (context.phoneLocked() || profile(WebSites.all(context), source) == null ||
            WebSources.get(context, source.id)?.addedAt != source.addedAt) return null
        val previous = read(context, source.id)
        if (previous != null) return previous.takeIf { it.matches(source) }
        val link = IsolatedBrowserLink(source.id, source.addedAt, source.url, UUID.randomUUID().toString())
        return link.takeIf { it.valid() && write(context, it) }
    }

    @Synchronized fun revoke(context: Context, id: String): IsolatedBrowserLink? {
        if (context.phoneLocked()) return null
        val previous = read(context, id) ?: return null
        return previous.copy(revoked = true).takeIf { write(context, it) }
    }

    @Synchronized fun finishClear(context: Context, link: IsolatedBrowserLink): Boolean {
        if (!link.revoked || read(context, link.source) != link) return false
        file(context, link.source).delete()
        return read(context, link.source) == null
    }

    private fun write(context: Context, link: IsolatedBrowserLink): Boolean = runCatching {
        val path = file(context, link.source)
        val out = path.startWrite()
        try {
            out.write(Json.encodeToString(IsolatedBrowserLink.serializer(), link).toByteArray())
            path.finishWrite(out)
        } catch (ex: Exception) {
            path.failWrite(out)
            throw ex
        }
        read(context, link.source) == link
    }.getOrDefault(false)

    fun permits(profile: WebSiteProfile, address: String, main: Boolean, method: String = "GET"): Boolean {
        val uri = runCatching { URI(address) }.getOrNull() ?: return false
        if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port != -1 ||
            method !in setOf("GET", "HEAD", "POST")) return false
        return if (main) uri.host == profile.host
        else uri.host == profile.host || method in setOf("GET", "HEAD") && uri.host in profile.publicBrowserCheckHosts
    }
}
