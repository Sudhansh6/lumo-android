package com.sudhansh6.lumo

import java.nio.file.Files
import org.junit.Test

class MindBackgroundReceiptTest {
    @Test fun backgroundEvidenceReplaysOnlyOnceAndDoesNotExposeContent() {
        val dir = Files.createTempDirectory("mind-background").toFile()
        try {
            val start = 1_900_000_000_000L
            val scope = "native:example.fixture:89"
            val kind = WorkflowReceipts.Kind.NATIVE_NOTICE
            val origin = WorkflowReceipts.Origin.MIND_BACKGROUND
            val state = WorkflowReceipts.State.EVALUATED
            val proof = linkedMapOf("opaque-preview-key" to "opaque-revision", "opaque-second" to "revision-two")
            val metrics = WorkflowReceipts.Metrics(2, 2, 0)
            check(!WorkflowReceipts.record(dir, kind, origin, scope, 1, start, state, metrics, 1, 1))
            check(WorkflowReceipts.record(dir, kind, origin, scope, 1, start, state, metrics, 1, 1, proof))
            check(!WorkflowReceipts.record(dir, kind, origin, scope, 1, start + 60_000, state, metrics, 1, 1, proof.toList().reversed().toMap()))
            val reopened = WorkflowReceipts.recent(dir, setOf(scope), start + 60_000)
            check(reopened.size == 1 && reopened.single().second.origin == origin)
            check(WorkflowReceipts.recent(dir, emptySet(), start + 60_000).isEmpty())
            check(WorkflowReceipts.recent(dir, setOf("native:example.fixture:90"), start + 60_000).isEmpty())
            val raw = dir.resolve("workflow-inspection/receipts-v1.tsv").readText()
            check(listOf(scope, "opaque-preview-key", "opaque-revision", "opaque-second", "revision-two").none { it in raw })
            check(WorkflowReceipts.record(dir, kind, origin, scope, 1, start + 60_000, state, metrics, 1, 1, proof + ("opaque-second" to "newer")))
            check(WorkflowReceipts.recent(dir, setOf(scope), start + 60_000).size == 2)
            check(WorkflowReceipts.record(dir, kind, origin, scope, 2, start + 60_000, state, metrics, 1, 1, proof))
        } finally { dir.deleteRecursively() }
    }

    @Test fun onlyExplicitReceiptReadsUseTheLocalRoute() {
        check(MindLocalCheckpoint.receiptQuery("What did Lumo’s Mind do?"))
        check(MindLocalCheckpoint.receiptQuery(" Show   Mind activity "))
        check(!MindLocalCheckpoint.receiptQuery("Show mind activity and send it to someone"))
        check(!MindLocalCheckpoint.receiptQuery("Why did that person message me?"))
    }
}
