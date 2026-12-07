package com.sudhansh6.lumo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Compact history of safe, automatically completed actions, with local snapshots for cheap undo. */
object AgentOutcomeStore {
    private val lock = Any()

    fun record(
        filesDir: File,
        actionKind: String,
        skill: String,
        title: String,
        summary: String,
        groupKey: String = "$actionKind:$skill",
        undoTargets: List<String> = emptyList(),
        at: Long = System.currentTimeMillis()
    ): String = synchronized(lock) {
        val id = UUID.randomUUID().toString()
        val snapshots = if (undoTargets.isEmpty()) JSONArray() else snapshotTargets(filesDir, id, undoTargets)
        val row = JSONObject()
            .put("id", id).put("actionKind", actionKind).put("skill", skill)
            .put("title", title.take(120)).put("summary", summary.take(320))
            .put("groupKey", groupKey.take(100)).put("at", at)
            .put("undoTargets", snapshots).put("undoAvailable", snapshots.length() > 0)
            .put("undone", false)
        val file = File(filesDir, "agents/outcomes.jsonl").apply { parentFile?.mkdirs() }
        file.appendText(row.toString() + "\n")
        val retained = file.readLines().takeLast(100)
        file.writeText(retained.joinToString("\n", postfix = if (retained.isEmpty()) "" else "\n"))
        val retainedIds = retained.mapNotNull { runCatching { JSONObject(it).optString("id") }.getOrNull() }.toSet()
        File(filesDir, "agents/undo").listFiles()?.filterNot { it.name in retainedIds }?.forEach { it.deleteRecursively() }
        id
    }

    fun recent(filesDir: File, limit: Int = 100): List<JSONObject> = synchronized(lock) {
        val file = File(filesDir, "agents/outcomes.jsonl")
        if (!file.isFile) return@synchronized emptyList()
        file.readLines().takeLast(limit).mapNotNull { runCatching { JSONObject(it) }.getOrNull() }.asReversed()
    }

    fun undo(filesDir: File, id: String): Boolean = synchronized(lock) {
        if (id.isBlank()) return@synchronized false
        val history = File(filesDir, "agents/outcomes.jsonl")
        if (!history.isFile) return@synchronized false
        val rows = history.readLines().mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
        val outcome = rows.firstOrNull { it.optString("id") == id } ?: return@synchronized false
        if (!outcome.optBoolean("undoAvailable") || outcome.optBoolean("undone")) return@synchronized false
        val root = filesDir.canonicalFile
        val targets = outcome.optJSONArray("undoTargets") ?: return@synchronized false
        for (index in 0 until targets.length()) {
            val item = targets.optJSONObject(index) ?: continue
            val target = File(filesDir, item.optString("path")).canonicalFile
            val backup = File(filesDir, item.optString("backup")).canonicalFile
            if (!target.path.startsWith(root.path + File.separator) || !backup.path.startsWith(File(filesDir, "agents/undo/$id").canonicalPath + File.separator)) return@synchronized false
            if (item.optBoolean("existed")) {
                if (!backup.isFile) return@synchronized false
                MemoryStore.writeAtomically(target, backup.readText())
            } else target.delete()
        }
        outcome.put("undone", true).put("undoAvailable", false)
        history.writeText(rows.joinToString("\n", postfix = "\n") { it.toString() })
        File(filesDir, "agents/undo/$id").deleteRecursively()
        true
    }

    /** Converts only known read/local-state proposals; external and unknown actions stay gated. */
    fun resolveLegacySafeProposals(filesDir: File) = synchronized(lock) {
        val file = File(filesDir, "agents/proposals.json")
        if (!file.isFile) return@synchronized
        val rows = runCatching { JSONArray(file.readText()) }.getOrDefault(JSONArray())
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            if (row.optString("status") != "pending") continue
            val kind = ActionPolicy.legacyProposalKind(row.optString("skill"), row.optString("actionKind").takeIf(String::isNotBlank)) ?: continue
            if (ActionPolicy.decide(kind) != ActionDisposition.AUTO) continue
            val skill = row.optString("skill")
            val summary = when (skill) {
                "InboxTriageSkill" -> "Sorted a notification for Lumo."
                "TripPlannerSkill" -> "Reviewed travel-related context."
                "CalendarPrepSkill" -> "Reviewed nearby calendar context."
                "MemorySkill" -> "Reviewed a recent note for useful context."
                "TranscribeSkill" -> "Saved a local transcript."
                "ViewComposer" -> "Updated Lumo's home view."
                else -> "Completed a local action."
            }
            row.put("actionKind", kind).put("status", "auto_applied")
            record(filesDir, kind, skill, row.optString("title", "Completed"), summary, at = row.optLong("createdAt", System.currentTimeMillis()))
        }
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(rows.toString())
        if (!temp.renameTo(file)) { file.writeText(rows.toString()); temp.delete() }
    }

    private fun snapshotTargets(filesDir: File, id: String, targets: List<String>): JSONArray {
        val root = filesDir.canonicalFile
        val directory = File(filesDir, "agents/undo/$id").apply { mkdirs() }
        val result = JSONArray()
        targets.distinct().take(8).forEachIndexed { index, relative ->
            val target = runCatching { File(filesDir, relative).canonicalFile }.getOrNull() ?: return@forEachIndexed
            if (!target.path.startsWith(root.path + File.separator) || !target.isFile && target.exists()) return@forEachIndexed
            val backup = File(directory, "$index.bak")
            val existed = target.isFile
            if (existed) target.copyTo(backup, overwrite = true) else backup.writeText("")
            result.put(JSONObject().put("path", target.relativeTo(root).invariantSeparatorsPath)
                .put("backup", backup.relativeTo(root).invariantSeparatorsPath).put("existed", existed))
        }
        return result
    }
}
