package com.sudhansh6.lumo

import java.io.File
import java.nio.file.Files
import org.junit.Test

class WorkflowReceiptTest {
    @Test fun sharedProjectionReceiptsAreBoundedAndPrivate() {
        val dir = Files.createTempDirectory("workflow-receipts").toFile()
        try {
            val p = "synthetic.comm"
            val q = "synthetic.second"
            val source = "native:$p:12345"
            val other = "native:$q:54321"
            val now = 1_900_000_000_000L
            val rule = NativeNoticeWorkflow(12345, 5, true)
            fun e(key: String, revision: String, at: Long?, reply: Boolean = false) =
                NativeNoticeProjection.Evidence(p, key, revision, at, reply)
            val observed = listOf(e("synthetic-key", "revision-one", now - 100, reply = true),
                e("old-key", "old-rev", now - 300_001), e("unknown-key", "unknown-rev", null),
                e("ambiguous-key", "ambiguous-one", now - 100), e("ambiguous-key", "ambiguous-two", now - 100))
            val result = NativeNoticeProjection.evaluate(p, rule, 12345, now, observed)
            check(result.metrics == WorkflowReceipts.Metrics(5, 1, 1, 1, 1, 2))
            check(NativeNoticeProjection.evaluate(p, rule, 4, now, observed).state == WorkflowReceipts.State.SOURCE_CHANGED)
            check(NativeNoticeProjection.evaluate(p, rule, 12345, now, null).state == WorkflowReceipts.State.UNAVAILABLE)
            check(NativeNoticeProjection.evaluate(p, rule, 12345, now, List(201) { e("over-$it", "revision", now) }).state ==
                WorkflowReceipts.State.OVER_LIMIT)
            val kind = WorkflowReceipts.Kind.NATIVE_NOTICE
            val home = WorkflowReceipts.Origin.HOME_EVALUATION
            val agent = WorkflowReceipts.Origin.AGENT_INSPECTION
            check(WorkflowReceipts.recent(dir, setOf(source), now).isEmpty() && dir.list()?.isEmpty() == true)
            fun store(origin: WorkflowReceipts.Origin, scope: String = source, revision: Long = 88, at: Long = now) =
                WorkflowReceipts.record(dir, kind, origin, scope, revision, at, result.state, result.metrics, 4, 2)
            check(store(home))
            check(!store(home))
            check(store(agent))
            check(store(home, other))
            val recent = WorkflowReceipts.recent(dir, setOf(source), now)
            check(recent.map { it.second.origin } == listOf(agent, home))
            check(recent.all { (scope, row) -> scope == source && row.configRevision == 88L && row.snapshotMs == 4 && row.evaluationMs == 2 })
            check(WorkflowReceipts.recent(dir, setOf("native:$p:99999"), now).isEmpty())
            check(WorkflowReceipts.recent(dir, emptySet(), now).isEmpty())
            val file = File(dir, "workflow-inspection/receipts-v1.tsv")
            for (privateField in listOf(p, q, source, "synthetic-key", "revision-one", "ambiguous-one")) {
                check(privateField !in file.readText())
            }
            repeat(80) { index -> check(store(home, revision = 100L + index)) }
            check(file.readLines().size == 48)
            check(WorkflowReceipts.recent(dir, setOf(source), now + 3 * 24 * 3_600_000L).isEmpty())
            file.appendText("malformed\trow\n")
            check(WorkflowReceipts.recent(dir, setOf(source), now).size == 47)
        } finally { dir.deleteRecursively() }
    }
}
