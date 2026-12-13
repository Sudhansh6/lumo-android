package com.sudhansh6.lumo

import android.content.Context
import android.util.AtomicFile
import java.io.File
import kotlinx.serialization.encodeToString

object AttentionLog {
    private fun file(context: Context) = AtomicFile(File(context.filesDir, "home/attention.json"))
    @Synchronized fun read(context: Context): Map<String, Attention> = file(context).let {
        if (!it.baseFile.exists()) emptyMap() else SkillEngine.json.decodeFromString<Map<String, Attention>>(it.readFully().decodeToString())
    }
    fun shown(context: Context, hit: SkillHit, now: Long = System.currentTimeMillis()) = record(context, listOf(hit.attentionKey), "shown", now,
        minOf(hit.item.end ?: Long.MAX_VALUE, (hit.item.start ?: hit.item.at) + hit.skill.show.maxAge * 1000, hit.skill.until ?: Long.MAX_VALUE))

    fun notification(context: Context, item: LumoNotificationItem, event: String) {
        val now = System.currentTimeMillis()
        val hits = SkillEngine.evaluate(listOf(ContextBuilder.notification(item)), UiConfigStore.currentSkills(), now,
            decisions = MemoryStore.skillState(context).decisions)
        if (event == "shown") hits.forEach { shown(context, it, now) }
        else {
            val keys = hits.map { it.attentionKey }
            // Only a reply submitted to the posting app is evidence. Preview/open/copy is not.
            val receipts = if (event == "replied" && !item.isWebPreview) listOf(HomeNoticeEvidence.replyKey(item)) else emptyList()
            record(context, keys + receipts, event, now)
            if (receipts.isNotEmpty()) LumoBus.publish("view.updated", "source" to "attention")
        }
    }

    @Synchronized fun appOpened(context: Context, app: String, now: Long = System.currentTimeMillis()) {
        if (app.isBlank() || app == context.packageName) return
        val current = read(context)
        val next = current.mapValues { (_, stats) -> stats.appOpened(app, now) }
        if (next != current) save(context, next)
    }
    @Synchronized fun expire(context: Context, now: Long = System.currentTimeMillis()) {
        val current = read(context)
        val next = current.mapValues { (_, stats) -> if (stats.pendingShown && now >= stats.expiresAt) stats.record("ignored", now) else stats }
        if (next != current) save(context, next)
    }
    private fun save(context: Context, next: Map<String, Attention>) {
        val target = file(context); target.baseFile.parentFile!!.mkdirs()
        MemoryStore.writeAtomically(target.baseFile, SkillEngine.json.encodeToString(next.entries.sortedByDescending { it.value.at }.take(2000).associate { it.toPair() }))
    }
    /** Record each exact item once. The future-item ranking signal is separate from the hide. */
    @Synchronized fun dismiss(context: Context, hit: SkillHit, now: Long): Boolean {
        val current = read(context)
        val next = withDismissals(current, hit, now, learn = !TestData.shown(context))
        if (next == current) return false
        save(context, next)
        return true
    }
    internal fun withDismissals(current: Map<String, Attention>, hit: SkillHit, now: Long, learn: Boolean = true): Map<String, Attention> {
        val next = current.toMutableMap()
        hit.items.forEach { item ->
            val entry = SkillHit(hit.skill, listOf(item))
            if (next[entry.dismissalKey]?.hidden != true) {
                next[entry.dismissalKey] = Attention().record("dismissed", now)
                if (learn) next[entry.attentionKey] = (next[entry.attentionKey] ?: Attention()).record("less_often", now)
            }
        }
        return next
    }
    @Synchronized fun record(context: Context, keys: Collection<String>, event: String, now: Long = System.currentTimeMillis(), expiresAt: Long? = null) {
        if (keys.isEmpty()) return
        val next = read(context).toMutableMap()
        keys.distinct().forEach { next[it] = (next[it] ?: Attention()).record(event, now).let { value -> if (expiresAt == null) value else value.copy(expiresAt = expiresAt) } }
        save(context, next)
    }
}

