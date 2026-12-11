package com.sudhansh6.lumo

import android.content.Context
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

internal object NativeNoticeWorkflowDevice {
    data class Inspect(val origin: WorkflowReceipts.Origin, val revision: Long)
    fun receiptScope(pkg: String, rule: NativeNoticeWorkflow) = "native:$pkg:${rule.installedAt}"

    fun installation(context: Context, pkg: String): Long? = runCatching {
        context.packageManager.getPackageInfo(pkg, 0).firstInstallTime.takeIf { it > 0 }
    }.getOrNull()

    fun reviewedChange(before: UiConfig, after: UiConfig, installed: (String) -> Long?): Boolean {
        val changed = (before.nativeNoticeWorkflows.keys + after.nativeNoticeWorkflows.keys)
            .filter { before.nativeNoticeWorkflows[it] != after.nativeNoticeWorkflows[it] }
        if (changed.size != 1 || before.copy(nativeNoticeWorkflows = after.nativeNoticeWorkflows) != after) return false
        val key = changed.single()
        return after.nativeNoticeWorkflows[key]?.let { installed(key) == it.installedAt } ?: true
    }

    fun results(context: Context, definitions: Map<String, NativeNoticeWorkflow>, config: UiConfig, now: Long,
                rules: InboxRules = InboxPreferences.read(context), attention: Map<String, Attention> = AttentionLog.read(context),
                inspect: Inspect? = null):
        Map<String, NativeNoticeProjection.Result> {
        if (definitions.isEmpty()) return emptyMap()
        val started = android.os.SystemClock.elapsedRealtime()
        val snapshot = LumoNotificationListener.workflowNativeSnapshot(context)
        val evidence = snapshot?.asSequence()?.filter { it.packageName in definitions && !it.debugTest && !it.isWebPreview && !it.ongoing &&
            it.sender != null && !NotificationTap.providerOnly(it) &&
            HomeNoticeEvidence.eligible(it, config.notificationRules, rules, attention) }?.map {
            NativeNoticeProjection.Evidence(it.packageName, it.key, NotificationTap.revision(it), it.sourceMessageAt, it.canReply)
        }?.toList()
        val snapshotMs = (android.os.SystemClock.elapsedRealtime() - started).coerceIn(0, 60_000).toInt()
        return definitions.mapValues { (pkg, rule) ->
            val evaluatedAt = android.os.SystemClock.elapsedRealtime()
            val result = NativeNoticeProjection.evaluate(pkg, rule, installation(context, pkg), now, evidence)
            val current = UiConfigStore.shared(context.filesDir).state.value
            if (inspect != null && current.revision == inspect.revision && current.config.nativeNoticeWorkflows[pkg] == rule &&
                !context.phoneLocked()) {
                val elapsed = (android.os.SystemClock.elapsedRealtime() - evaluatedAt).coerceIn(0, 60_000).toInt()
                WorkflowReceipts.record(context.filesDir, WorkflowReceipts.Kind.NATIVE_NOTICE, inspect.origin, receiptScope(pkg, rule),
                    inspect.revision, now, result.state, result.metrics, snapshotMs, elapsed,
                    evidence = result.eligible.takeIf { inspect.origin == WorkflowReceipts.Origin.MIND_BACKGROUND })
            }
            result
        }
    }
}

/** Tool reply is local, including source name resolution and the redacted replay counts. */
internal class NativeNoticeWorkflowPreview(private val context: Context, private val userText: String) : AskPreview {
    override val tool = AiTool("preview_native_notice_workflow",
        "Inspect or preview an opt-in Home workflow for one named Android app's active message notifications. It cannot read provider unread state or send.",
        Json.parseToJsonElement("""{"type":"object","additionalProperties":false,"properties":{
          "source":{"type":"string"},"maxAgeMinutes":{"type":"integer","minimum":5,"maximum":1440},"replyFirst":{"type":"boolean"},"disable":{"type":"boolean"}
        }}""") as JsonObject)
    override val instructions = """
        Use preview_native_notice_workflow for explicit requests to inspect or configure a named Android app's active-notification workflow.
        Name the source as the user typed it; omit a redacted source. Without maxAgeMinutes or replyFirst, inspect without saving.
        The workflow only uses native active message notifications, not all unread in the app or a Web preview's private transport.
        replyFirst prefers sources whose current exact post has the app's own reply control. This never sends or drafts a reply.
        Changes require the user's Apply. Use disable=true alone with the source to turn this rule off. Do not translate a request to reply into a new workflow without being asked.
    """.trimIndent()

    override fun reply(args: JsonObject, config: UiConfig): AskProtocol.Reply = try {
        require(args.keys.all { it in setOf("source", "maxAgeMinutes", "replyFirst", "disable") })
        val named = args["source"]?.let {
            require(it is JsonPrimitive && it.isString && it.content.trim().length in 1..180)
            it.content.trim()
        }
        val raw = userText.lowercase(Locale.ROOT)
        val source = HomeSignalPreview.sources(context).asSequence().filter { it.kind == "notification" }
            .filter { candidate -> candidate.aliases.any { alias ->
                val word = alias.trim().lowercase(Locale.ROOT)
                word.length in 1..180 && (named == null || word == named.lowercase(Locale.ROOT)) &&
                    Regex("(?<![\\p{L}\\p{N}_])" + Regex.escape(word) + "(?![\\p{L}\\p{N}_])").containsMatchIn(raw)
            } }.distinctBy { it.id }.take(2).toList().singleOrNull()
        if (source == null) AskProtocol.Reply("Use the exact name of one Android app. Nothing changed.", null)
        else replyFor(source, args, config)
    } catch (_: IllegalArgumentException) { AskProtocol.Reply("That notification workflow could not be validated. Nothing changed.", null) }

    private fun replyFor(source: HomeSignalPreview.Source, args: JsonObject, config: UiConfig): AskProtocol.Reply {
        val pkg = source.id
        require(NativeNoticeWorkflow.validPackage(pkg))
        val before = config.nativeNoticeWorkflows[pkg]
        if ("disable" in args) {
            val disable = args["disable"]
            require(disable is JsonPrimitive && !disable.isString && disable.content == "true" &&
                args.keys.none { it in setOf("maxAgeMinutes", "replyFirst") })
            if (before == null) return AskProtocol.Reply("That workflow is already off.", null)
            val entry = buildJsonObject { put("op", "remove"); put("path", "/nativeNoticeWorkflows/$pkg") }
            return AskProtocol.Reply("Review turning off the Home workflow for ${AskProtocol.clean(source.label, 80)}.",
                AskCard("Native notification workflow", listOf(ReadingItem("Proposed Home rule", "Off · use existing Home behavior"))),
                buildJsonObject { put("summary", "Turned off a native notification Home workflow"); put("patch", JsonArray(listOf(entry))) },
                localWorkflowCard = true)
        }
        val installed = NativeNoticeWorkflowDevice.installation(context, pkg)
            ?: return AskProtocol.Reply("This app is unavailable on this phone. Nothing changed.", null)
        val current = before?.takeIf { it.installedAt == installed }
        val edit = "maxAgeMinutes" in args || "replyFirst" in args
        val base = current ?: NativeNoticeWorkflow(installed, 120)
        val minutes = args["maxAgeMinutes"]?.let { require(it is JsonPrimitive && !it.isString); requireNotNull(it.intOrNull) }
        val first = args["replyFirst"]?.let {
            require(it is JsonPrimitive && !it.isString && it.content in setOf("true", "false")); it.content == "true"
        }
        val after = base.copy(maxAgeMinutes = minutes ?: base.maxAgeMinutes, replyFirst = first ?: base.replyFirst).validated()
        val rows = buildList {
            add(ReadingItem("Scope", "Active phone notifications only; not unread history. No sending."))
            add(ReadingItem("Saved workflow", when { current != null -> "On · ${current.maxAgeMinutes} min"; before != null -> "App installation changed"; else -> "Off" }))
            if (current != null || edit) {
                val inspect = if (!edit && current != null) UiConfigStore.shared(context.filesDir).state.value
                    .takeIf { it.config == config }?.let { NativeNoticeWorkflowDevice.Inspect(WorkflowReceipts.Origin.AGENT_INSPECTION, it.revision) }
                    else null
                val state = NativeNoticeWorkflowDevice.results(context, mapOf(pkg to after), config, System.currentTimeMillis(), inspect = inspect).getValue(pkg)
                if (state.available) {
                    add(ReadingItem("Fresh exact posts", "${state.eligible.size} of ${state.active} active"))
                    add(ReadingItem("App-owned reply controls", "${state.replyReviewable} exact posts; no replies generated or sent"))
                    if (state.staleOrUnknown > 0) add(ReadingItem("Excluded", "${state.metrics.stale} stale · ${state.metrics.unknownTime} unknown time · ${state.metrics.ambiguous} ambiguous or duplicated"))
                } else add(ReadingItem("Availability", "No verified native snapshot for this app"))
            }
        }
        val card = AskCard("Native notification workflow", rows)
        if (!edit || before == after) return AskProtocol.Reply("Here is the local notification workflow inspection.", card, localWorkflowCard = true)
        val entry = buildJsonObject {
            put("op", if (before == null) "add" else "replace")
            put("path", "/nativeNoticeWorkflows/$pkg")
            put("value", Json.encodeToJsonElement(NativeNoticeWorkflow.serializer(), after))
        }
        return AskProtocol.Reply("Review this Home rule for ${AskProtocol.clean(source.label, 80)}.", card,
            buildJsonObject { put("summary", "Saved a native notification Home workflow"); put("patch", JsonArray(listOf(entry))) },
            localWorkflowCard = true)
    }
}
