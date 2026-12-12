package com.sudhansh6.lumo

import org.json.JSONObject

/** Synthetic acceptance controls. This cannot read a real browser or select a live URL. */
internal object SignedReaderFixture {
    suspend fun exercise(
        scope: SourceProfileScope, page: String, script: String,
        active: suspend () -> SignedReaderEvidence.Active?,
        evaluate: suspend (String) -> String?,
    ) {
        val now = System::currentTimeMillis
        val grant = requireNotNull(SignedReaderEvidence.open(scope, page, now()))
        // The synthetic page contains no records at all before the native adapter says this
        // named browser has the fixture's signed-in marker.
        check(active()?.let { grant.allows(it, now()) } == true)
        write(0, changed = false, evaluate)
        val first = requireNotNull(grant.discover(script, active, now, evaluate))
        check(first.verified == 3)
        write(1, changed = false, evaluate)
        val holdout = requireNotNull(grant.read(script, first.recipe, active, now, evaluate))
        check(holdout.rows.size == 4 && holdout.rows.all { it.href.contains("/fixture-record/held-") })
        write(2, changed = true, evaluate)
        check(grant.read(script, first.recipe, active, now, evaluate) == null)
        val repaired = requireNotNull(grant.discover(script, active, now, evaluate))
        check(repaired.recipe != first.recipe && repaired.verified == 3)
        write(3, changed = true, evaluate)
        val recovered = requireNotNull(grant.read(script, repaired.recipe, active, now, evaluate))
        check(recovered.rows.size == 4 && recovered.rows.all { it.href.contains("/fixture-record/recovered-") })
    }

    private suspend fun write(stage: Int, changed: Boolean, evaluate: suspend (String) -> String?) {
        val tag = if (changed) "li" else "article"
        val heading = if (changed) "h3" else "h2"
        val group = if (changed) "ul" else "section"
        val key = listOf("first", "held", "shifted", "recovered")[stage]
        val markup = buildString {
            append("<$group>")
            repeat(if (stage % 2 == 1) 4 else 3) { n ->
                append("<$tag class='row-$tag'><$heading>Sample item $n</$heading>")
                append("<a href='/fixture-record/$key-$n'>Open</a></$tag>")
            }
            append("</$group>")
        }
        check(evaluate("document.querySelector('main').innerHTML = ${JSONObject.quote(markup)}; true") == "true")
    }
}
