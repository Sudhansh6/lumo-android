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

    suspend fun lifecycle(
        step: SourceProfileProbe.Step, scope: SourceProfileScope, page: String, script: String,
        store: SignedReaderFixtureStore, active: suspend () -> SignedReaderEvidence.Active?,
        evaluate: suspend (String) -> String?,
    ) {
        val now = System::currentTimeMillis
        val grant = requireNotNull(SignedReaderEvidence.open(scope, page, now()))
        suspend fun authorized() = active()?.let { grant.allows(it, now()) } == true
        suspend fun prove(recipe: AuthoredConnector, stage: Int, key: String) {
            write(stage, changed = false, evaluate)
            val records = requireNotNull(grant.read(script, recipe, active, now, evaluate))
            check(records.rows.size == 4 && records.rows.all { it.href.startsWith("/fixture-record/$key-") ||
                it.href.startsWith("${scope.origin}/fixture-record/$key-") })
        }
        check(authorized())
        when (step) {
            SourceProfileProbe.Step.PREVIEW -> {
                check(store.read() == null)
                write(0, changed = false, evaluate)
                val proof = requireNotNull(grant.discover(script, active, now, evaluate))
                check(proof.verified == 3)
                prove(proof.recipe, 1, "held")
                check(authorized())
                store.write(SignedReaderFixtureStore.Entry(SignedReaderFixtureStore.State.REVIEW, proof.recipe))
            }
            SourceProfileProbe.Step.APPLY -> {
                val draft = requireNotNull(store.read())
                check(draft.state == SignedReaderFixtureStore.State.REVIEW)
                prove(draft.recipe, 1, "held")
                check(authorized())
                store.write(draft.copy(state = SignedReaderFixtureStore.State.APPLIED))
            }
            SourceProfileProbe.Step.REFRESH -> {
                val saved = requireNotNull(store.read())
                check(saved.state == SignedReaderFixtureStore.State.APPLIED)
                prove(saved.recipe, 3, "recovered")
            }
            SourceProfileProbe.Step.UNDO -> {
                check(store.read() != null && authorized())
                store.remove()
            }
            SourceProfileProbe.Step.REMOVED -> check(store.absent())
            else -> error("Not a lifecycle step")
        }
        if (!authorized()) {
            store.remove()
            error("Fixture access changed during the operation")
        }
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
