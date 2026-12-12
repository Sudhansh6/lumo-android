package com.sudhansh6.lumo

import java.net.URI
import kotlinx.serialization.json.Json
import org.json.JSONObject

/** Read-only, temporary authority for one exact document in one active, generation-bound session.
 * No page argument is a grant, and a grant is never exported to a provider. Existing sign-ins are
 * not attached to this port. The current caller is a synthetic Android profile proof.
 */
internal class SignedReaderEvidence private constructor(
    private val scope: SourceProfileScope, private val page: String, private val expiresAt: Long,
) {
    internal data class Active(val scope: SourceProfileScope, val profile: String, val address: String, val signedIn: Boolean)

    fun allows(active: Active, now: Long): Boolean = now in (expiresAt - MAX_AGE)..<expiresAt &&
        active.signedIn && active.address == page && active.profile == scope.profileName &&
        active.scope.id == scope.id && active.scope.generation == scope.generation &&
        active.scope.origin == scope.origin && scope.permits(active.address)

    private fun recordAddress(address: String): Boolean {
        val record = runCatching { URI(address) }.getOrNull() ?: return false
        return address.length <= 512 && address != page && record.rawQuery == null &&
            record.rawFragment == null && scope.permits(address)
    }

    /** Evaluate only the fixed bundled probe. The current session is checked both before and
     * after asynchronous browser work; data and redirects cannot choose a different document.
     */
    suspend fun discover(script: String, active: suspend () -> Active?, now: () -> Long,
                         evaluate: suspend (String) -> String?): ReaderBrowserProof? =
        ReaderBrowserProof.decode(execute(script, "discover", null, active, now, evaluate))

    suspend fun read(script: String, recipe: AuthoredConnector, active: suspend () -> Active?, now: () -> Long,
                     evaluate: suspend (String) -> String?): ReaderBrowserRows? {
        if (recipe.fallback != null || recipe.publicLinkedAt != 0L || runCatching { recipe.validated() }.isFailure) return null
        return ReaderBrowserRows.decode(execute(script, "read", recipe.primary, active, now, evaluate), ::recordAddress)
    }

    private suspend fun execute(script: String, mode: String, recipe: ConnectorFields?,
                                active: suspend () -> Active?, now: () -> Long,
                                evaluate: suspend (String) -> String?): String? {
        if (active()?.let { allows(it, now()) } != true) return null
        val target = JSONObject.quote(page)
        val mapping = recipe?.let { Json.encodeToString(ConnectorFields.serializer(), it) } ?: "null"
        // The packaged probe treats markup as inert. It stays in the browser; IPC gets only a
        // bounded mapping/record DTO, and the synthetic harness returns no per-record values.
        val value = evaluate("""(() => {
            if (location.href !== $target || !isSecureContext || document.readyState === 'loading') return null;
            const evidence = document.querySelector('main');
            if (!evidence || !document.getElementById('lumo-reader-proof')) return null;
            const LUMO_PUBLIC_HTML = evidence.outerHTML;
            if (LUMO_PUBLIC_HTML.length > 65536) return null;
            const LUMO_DISCOVERY = {url:'https://lumo-reader.invalid/snapshot',source:$target,mode:'$mode',recipe:$mapping};
            return $script;})()""")
        return value.takeIf { active()?.let { current -> allows(current, now()) } == true }
    }

    companion object {
        const val MAX_AGE = 32_000L
        fun open(scope: SourceProfileScope, exactPage: String, now: Long): SignedReaderEvidence? =
            if (scope.permits(exactPage) && now in 1..(Long.MAX_VALUE - MAX_AGE))
                SignedReaderEvidence(scope, exactPage, now + MAX_AGE)
            else null
    }
}
