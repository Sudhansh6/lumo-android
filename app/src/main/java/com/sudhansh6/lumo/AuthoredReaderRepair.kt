package com.sudhansh6.lumo

import kotlinx.serialization.Serializable

/**
 * A local review proposal stored with the exact source row. No HTML, records, provider data, or
 * executable code. A newer link or a change to the approved reader invalidates the proposal.
 */
@Serializable
data class AuthoredReaderRepair internal constructor(
    val sourceId: String,
    val forReader: String,
    val proposedAt: Long,
    val checkedRows: Int,
    val replacement: AuthoredConnector,
) {
    internal fun current(source: WebSource, installed: AuthoredConnector?, now: Long): Boolean =
        installed != null && installed.publicLinkedAt > 0 && source.id == sourceId &&
            source.id == WebSourceIds.forUrl(source.url) && source.addedAt == installed.publicLinkedAt &&
            source.addedAt == replacement.publicLinkedAt && source.state == WebSourceState.FAILED &&
            !source.signInAvailable && source.readerRevision == forReader &&
            forReader == AuthoredConnectors.revision(installed) && proposedAt >= source.addedAt &&
            proposedAt in (now - 24 * 60 * 60_000L)..now && checkedRows in 3..50 &&
            replacement != installed && replacement.fallback == null &&
            runCatching { replacement.validated() }.isSuccess

    internal companion object {
        fun from(source: WebSource, installed: AuthoredConnector, proof: ReaderBrowserProof, now: Long): AuthoredReaderRepair? {
            if (source.addedAt != installed.publicLinkedAt || proof.recipe.publicLinkedAt != 0L ||
                proof.recipe.fallback != null || proof.verified !in 3..50) return null
            val replacement = proof.recipe.copy(publicLinkedAt = source.addedAt)
            if (replacement == installed || runCatching { replacement.validated() }.isFailure) return null
            return AuthoredReaderRepair(source.id, AuthoredConnectors.revision(installed), now, proof.verified, replacement)
        }
    }
}
