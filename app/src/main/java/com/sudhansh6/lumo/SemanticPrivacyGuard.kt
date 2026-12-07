package com.sudhansh6.lumo

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Cannot be deserialized, copied with new content, or constructed outside its owner.
 *
 * Only this owner mints cloud text, deterministically on the phone: secrets (codes, passwords) are dropped and
 * names/identifiers are masked. Text goes only to sources the user allowed, and transport checks current
 * source/provider consent and ZDR routing again.
 */
class GuardedText private constructor(val value: String, private val verdict: PrivacyVerdict) {
    internal val cloudApproved: Boolean get() = verdict == PrivacyVerdict.ALLOW || verdict == PrivacyVerdict.REDACT
    private var redaction: PrivacyPatterns.Redaction? = null
    internal fun restore(answer: String, jsonEscaped: Boolean = false): String = redaction?.restore(answer, jsonEscaped) ?: answer
    internal fun restore(element: kotlinx.serialization.json.JsonElement): kotlinx.serialization.json.JsonElement = redaction?.restore(element) ?: element
    override fun toString() = "GuardedText"

    /** One guard per request: items and their assembled prompt share mask identities, never another request. */
    class SemanticPrivacyGuard internal constructor(names: () -> List<String>) {
        private val redaction by lazy { PrivacyPatterns.Redaction(names()) }
        internal suspend fun inspect(raw: String, senderName: String? = null, sources: Set<CloudSource> = emptySet()): PrivacyAssessment {
            // Mask the normalized text itself: masking the raw text would need offsets that "…" or a zero-width space
            // shifts, so ordinary mail with a name in it was dropped as a secret.
            val text = PrivacyPatterns.normalize(raw)
            if (text.length > MAX_CHARS) return PrivacyAssessment(PrivacyVerdict.LOCAL_ONLY, reason = PrivacyReason.TOO_LONG)
            return withContext(Dispatchers.IO) {
                if (PrivacyPatterns.find(text) == null) return@withContext PrivacyAssessment(PrivacyVerdict.DROP)
                if (sources.isEmpty()) return@withContext PrivacyAssessment(PrivacyVerdict.LOCAL_ONLY, reason = PrivacyReason.NO_SOURCE)
                val mask = try { redaction } catch (_: SecurityException) { return@withContext PrivacyAssessment(PrivacyVerdict.LOCAL_ONLY, reason = PrivacyReason.CONTACTS_UNAVAILABLE) }
                catch (_: IllegalStateException) { return@withContext PrivacyAssessment(PrivacyVerdict.LOCAL_ONLY, reason = PrivacyReason.CONTACTS_UNAVAILABLE) }
                val spans = mask.find(text, senderName) ?: return@withContext PrivacyAssessment(PrivacyVerdict.DROP)
                val verdict = if (spans.isEmpty()) PrivacyVerdict.ALLOW else PrivacyVerdict.REDACT
                val guarded = GuardedText(mask.redact(text, spans), verdict).also { it.redaction = mask }
                PrivacyAssessment(verdict, spans, egress = guarded, lockScreen = guarded.takeIf { spans.isEmpty() })
            }
        }

        /**
         * A Lumo recipe skeleton: a signed-in site's structure with every user value removed (RecipeSkeleton.build).
         * Allowed only when the deterministic structure check and the secret/identifier patterns both find nothing;
         * anything else stays on the phone. Page text never takes this path.
         */
        internal fun inspectStructure(text: String): PrivacyAssessment {
            if (!RecipeSkeleton.structureOnly(text)) return localOnly
            val spans = PrivacyPatterns.find(text) ?: return PrivacyAssessment(PrivacyVerdict.DROP)
            if (spans.isNotEmpty()) return localOnly
            val guarded = GuardedText(text, PrivacyVerdict.ALLOW)
            return PrivacyAssessment(PrivacyVerdict.ALLOW, egress = guarded)
        }

        companion object {
            internal const val MAX_CHARS = 4_000 // Bound each item and assembled prompt.
            private val localOnly = PrivacyAssessment(PrivacyVerdict.LOCAL_ONLY)
            fun forRequest(context: Context): SemanticPrivacyGuard {
                val app = context.applicationContext
                return SemanticPrivacyGuard({ contactNames(app) })
            }
            private fun contactNames(context: Context): List<String> {
                if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return emptyList()
                return context.contentResolver.query(ContactsContract.Contacts.CONTENT_URI,
                    arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY), null, null, null)?.use { cursor ->
                    buildList { while (cursor.moveToNext()) cursor.getString(0)?.takeIf(String::isNotBlank)?.let(::add) }
                } ?: error("Contacts unavailable")
            }
        }
    }
}

typealias SemanticPrivacyGuard = GuardedText.SemanticPrivacyGuard

internal enum class PrivacyReason { APPROVED, SECRET, TOO_LONG, NO_SOURCE, CONTACTS_UNAVAILABLE, UNAVAILABLE, PROMPT_LIMIT }
enum class PrivacyVerdict { ALLOW, REDACT, LOCAL_ONLY, DROP }
data class PrivacySpan(val start: Int, val endExclusive: Int, val type: String = "account")
class PrivacyAssessment internal constructor(
    val verdict: PrivacyVerdict,
    val spans: List<PrivacySpan> = emptyList(),
    val egress: GuardedText? = null,
    val lockScreen: GuardedText? = null,
    internal val reason: PrivacyReason = when (verdict) {
        PrivacyVerdict.ALLOW, PrivacyVerdict.REDACT -> PrivacyReason.APPROVED
        PrivacyVerdict.DROP -> PrivacyReason.SECRET
        PrivacyVerdict.LOCAL_ONLY -> PrivacyReason.UNAVAILABLE
    }
)
