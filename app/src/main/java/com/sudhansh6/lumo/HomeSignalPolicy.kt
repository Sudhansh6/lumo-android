package com.sudhansh6.lumo

import android.content.Context
import android.content.Intent
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Affects proactive Home eligibility, not retention in source apps or explicit search. */
@Serializable
data class HomeSignalPolicy(
    val ttlHours: Map<String, Int> = emptyMap(),
    val openWeight: Double = 0.35,
    val actionWeight: Double = 1.0,
    val instanceTtlHours: Map<String, Int> = emptyMap(),
    val localDecisionSources: Set<String> = emptySet(),
) {
    fun validated(): HomeSignalPolicy {
        require(ttlHours.all { (key, hours) -> key in SOURCES && hours in 0..720 })
        require(instanceTtlHours.size <= 128 && instanceTtlHours.all { (key, hours) ->
            instanceKey(key.substringBefore('/'), key.substringAfter('/', "")) == key && hours in 0..720
        })
        require(localDecisionSources.size <= 128 && localDecisionSources.all { key ->
            instanceKey(key.substringBefore('/'), key.substringAfter('/', "")) == key
        })
        require(openWeight in 0.0..2.0 && actionWeight in 0.0..2.0)
        return this
    }

    fun effectiveHours(source: String): Int? = (ttlHours[source] ?: DEFAULT_HOURS[source])?.takeIf { it > 0 }

    internal fun effectiveHours(item: Item, instanceId: String? = identity(item)): Int? =
        when (val hours = instanceId?.let { instanceKey(item.source, it) }?.let(instanceTtlHours::get)) {
            null -> effectiveHours(item.source)
            0 -> null
            else -> hours
        }

    fun localDecision(item: Item): Boolean = localDecision(item.source, identity(item))

    internal fun admitsAutomaticModel(item: Item): Boolean =
        "authored_record" !in item.facts && !localDecision(item)

    /** Older Home summaries only know source kinds, not instance identities. Keep a mixed
     * summary local if it could contain a newly opted-out instance. Unknown ancestry fails closed. */
    internal fun admitsCachedSummary(sourceKinds: Set<String>): Boolean =
        sourceKinds.isNotEmpty() && sourceKinds.all { name -> CloudSource.entries.any { it.name == name } } &&
            localDecisionSources.none { key ->
                when (key.substringBefore('/')) {
                    "notification" -> CloudSource.NOTIFICATIONS.name
                    "mail" -> CloudSource.MAIL.name
                    "web" -> CloudSource.WEB_MESSAGES.name
                    else -> null
                } in sourceKinds
            }

    internal fun localDecision(kind: String, id: String?): Boolean =
        id != null && instanceKey(kind, id) in localDecisionSources

    internal fun localDecision(notice: LumoNotificationItem): Boolean =
        if (notice.isWebPreview) localDecision("web", WebMessages.sourceId(notice.key))
        else localDecision("notification", notice.packageName)

    private fun cutoff(item: Item, hours: Int): Long? =
        item.at.takeIf { it > 0 && it <= Long.MAX_VALUE - hours * HOUR }?.let { it + hours * HOUR }

    // An arbitrary date found in a notification body is not evidence of an upcoming event.
    private fun futureEvent(item: Item): Long? = item.start?.takeIf {
        it > item.at && (item.source !in NOTICES || item.facts.any { fact -> fact in FUTURE_FACTS })
    }

    fun cutoff(item: Item): Long? = cutoffFor(item, effectiveHours(item))

    private fun cutoffFor(item: Item, hours: Int?): Long? = hours?.let {
        cutoff(item, it)?.let { ageLimit -> maxOf(ageLimit, futureEvent(item) ?: ageLimit) }
    }

    fun visible(item: Item, now: Long): Boolean = visibleAt(item, now, identity(item))

    internal fun visibleAt(item: Item, now: Long, instanceId: String?): Boolean {
        if ("home_message" in item.facts && item.at !in 1..now) return false
        val hours = effectiveHours(item, instanceId) ?: return true
        if (item.source in NOTICES && item.at <= 0L) return false
        return cutoffFor(item, hours)?.let { now < it } == true
    }

    /** Non-message web feeds had no kind-level Home cap. Respect only a specific feed override there. */
    internal fun readingCutoff(item: WebContextItem): Long? = instanceKey("web", item.source)?.let(instanceTtlHours::get)
        ?.takeIf { it > 0 }?.let { cutoff(Item("reading", "web", at = item.ts), it) }

    companion object {
        internal val SOURCES = setOf("notification", "mail", "web")
        private val DEFAULT_HOURS = mapOf("notification" to 48, "web" to 48)
        private val NOTICES = DEFAULT_HOURS.keys
        private val FUTURE_FACTS = setOf("trip", "reminder", "calendar_notice")
        private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)*$")
        private val WEB_INDEX_ID = Regex("""web:(w-[0-9a-f]{24}):[0-9a-f]{24}""")
        private const val HOUR = 3_600_000L

        internal fun instanceKey(kind: String, id: String): String? = when (kind) {
            "notification" -> id.length <= 200 && PACKAGE.matches(id)
            "mail" -> EmailIds.isSafe(id)
            "web" -> WebSourceIds.isSafe(id)
            else -> false
        }.takeIf { it }?.let { "$kind/$id" }

        internal fun identity(item: Item): String? = when (item.source) {
            "notification" -> item.app
            "mail" -> item.id.takeIf { it.startsWith("email:") }?.substringAfter(':')?.substringBefore(':')
            "web" -> WebMessages.sourceId(item.id) ?: WEB_INDEX_ID.matchEntire(item.id)?.groupValues?.get(1)
            else -> null
        }
    }
}

/** Home projection only: app-read disappearance and source preview state are not interchangeable with a tap. */
internal object HomeNoticeEvidence {
    fun item(notice: LumoNotificationItem, canClassify: Boolean = true): Item = ContextBuilder.notification(notice).let {
        if ("message" !in it.facts || "person" !in it.facts) it
        // A source can withdraw live evidence sooner than an editable Home rule would expire it.
        else it.copy(at = notice.sourceMessageAt ?: it.at,
            end = if (WebMessages.verifiedIncoming(notice)) WebMessages.expiresAt(notice.postTime) else it.end,
            facts = it.facts + buildSet {
                add("home_message")
                if (!notice.conversation.isNullOrBlank()) add("group_message")
                else if (!canClassify && !notice.sender.isNullOrBlank() && "reply" in it.facts) add("local_direct_reply")
            })
    }

    private const val RECEIPT_PREFIX = "receipt:"
    fun isReceiptKey(key: String) = key.startsWith(RECEIPT_PREFIX)

    // The app can repost the same message with different notification actions or post time.
    fun replyKey(notice: LumoNotificationItem): String = RECEIPT_PREFIX + WebHash.short(
        listOf(notice.packageName, notice.key, (notice.sourceMessageAt ?: notice.postTime).toString(),
            notice.title, notice.text, notice.sender.orEmpty(), notice.conversation.orEmpty())
            .joinToString("") { "${it.length}:$it" }
    )

    fun pending(notice: LumoNotificationItem, receipts: Map<String, Attention>): Boolean =
        (receipts[replyKey(notice)]?.replies ?: 0.0) <= 0.0

    fun eligible(notice: LumoNotificationItem, modes: Map<String, UiNotificationMode>, rules: InboxRules,
                 receipts: Map<String, Attention>): Boolean =
        (modes[notice.packageName] ?: UiNotificationMode.NORMAL) == UiNotificationMode.NORMAL &&
            notice.packageName !in rules.neverApps && notice.packageName !in rules.quietApps &&
            !notice.outgoingMessage && pending(notice, receipts)
}

internal object HomeSignalPreview : AskPreview {
    /** Private, locally looked up labels/aliases. Never part of the model's tool schema or prompts. */
    data class Source(val kind: String, val id: String, val label: String, val aliases: Set<String>) {
        val key get() = HomeSignalPolicy.instanceKey(kind, id)
    }

    fun sources(app: Context): List<Source> = buildList {
        val pm = app.packageManager
        val launchables = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .associate { it.activityInfo.packageName to it.loadLabel(pm).toString() }
        val active = LumoNotificationListener.feedItems().filterNot { it.debugTest || it.isWebPreview }
            .associate { it.packageName to it.app }
        (active + launchables).forEach { (pkg, label) ->
            if (pkg != app.packageName) add(Source("notification", pkg, "$label ($pkg)", setOf(label, pkg)))
        }
        EmailAccounts.all(app).forEach {
            add(Source("mail", it.id, it.email, setOf(it.email) + if (it.google) setOf("Gmail") else emptySet()))
        }
        WebSources.all(app).forEach {
            val origin = WebUrls.origin(it.url).orEmpty()
            val host = origin.substringAfter("://")
            val label = it.title.ifBlank { host }
            add(Source("web", it.id, if (label == host) label else "$label ($host)", setOf(label, host, origin, it.url)))
        }
    }.filter { it.key != null }

    override val tool = AiTool("preview_home_signals",
        "Preview Home freshness, learning and automatic model settings, including one locally resolved app, web source or email account. No deletion or automatic apply.",
        Json.parseToJsonElement("""{"type":"object","additionalProperties":false,"properties":{
          "notification":{"type":"integer","minimum":0,"maximum":720},
          "mail":{"type":"integer","minimum":0,"maximum":720},
          "web":{"type":"integer","minimum":0,"maximum":720},
          "openWeight":{"type":"number","minimum":0,"maximum":2},
          "actionWeight":{"type":"number","minimum":0,"maximum":2},
          "source":{"type":"object","required":["kind","op"],"additionalProperties":false,"properties":{
            "kind":{"type":"string","enum":["notification","mail","web"]},
            "name":{"type":"string","description":"Exact source name typed by the user; omit if redacted. Never guess an ID."},
            "op":{"type":"string","enum":["set","inherit","local_decisions","inherit_decisions"]},
            "hours":{"type":"integer","minimum":0,"maximum":720}
          }}
        }}""") as JsonObject)
    override val instructions = """
        For an explicit request to tune Home freshness or learning, use preview_home_signals.
        Only include fields the user wants to change. For a specific app, connected site or email account, use source with its kind and exact user-typed name; never guess names or IDs. Omit name if the user-typed target was redacted; local resolution uses exactly one matching source. Do not use a whole-kind field for a single named source. For source.op set, provide hours; use 0 for no additional cap. For inherit, omit hours and remove that specific override. Native and web notification kinds default to 48 hours.
        For a named source explicitly requesting on-device Home ranking, use source.op local_decisions; inherit_decisions returns to the configured decision route and never grants new provider access. Omit hours in both cases. This changes automatic Home decisions and reasoning, not Chat or the global provider settings.
        Signal weights are 0–2. Defaults: open 0.35, explicit action/reply 1. Scrolls, swipes, and impressions are neutral.
        A named conversation's importance is an editable launcher skill, not a whole-source freshness setting. Do not use unread volume or a lack of opens as evidence of importance or disinterest.
        A TTL only affects proactive Home suggestions based on the original source time. It cannot bring back items the source doesn't supply and does not change Inbox, Search, or underlying data.
        Propose, never imply a change was applied. An explicit alternative request to delete data is not a TTL request.
    """.trimIndent()

    private val localCommand = Regex("(?i)keep (.{1,120}) home ranking local")
    private val inheritCommand = Regex("(?i)restore usual home ranking for (.{1,120})")

    fun directRequest(text: String): Pair<String, Boolean>? {
        if (text.length > 155 || text.any(Char::isISOControl)) return null
        val clean = text.trim().trimEnd('?', '.', '!')
        for ((pattern, local) in listOf(localCommand to true, inheritCommand to false)) {
            val name = pattern.matchEntire(clean)?.groupValues?.get(1)?.trim()?.takeIf(String::isNotEmpty)
            if (name != null) return name to local
        }
        return null
    }

    fun directPreview(request: Pair<String, Boolean>, all: List<Source>, config: UiConfig): AskProtocol.Reply {
        val (name, local) = request
        val source = all.filter { it.key != null && it.aliases.any { alias -> alias.equals(name, ignoreCase = true) } }
            .distinctBy(Source::key).singleOrNull()
            ?: return AskProtocol.Reply("Use the exact name of one source. Nothing changed.", null)
        val args = buildJsonObject {
            put("source", buildJsonObject {
                put("kind", source.kind)
                put("name", name)
                put("op", if (local) "local_decisions" else "inherit_decisions")
            })
        }
        return reply(args, config, name) { listOf(source) }
    }

    fun scoped(userText: String, sources: () -> List<Source>): AskPreview = object : AskPreview by this@HomeSignalPreview {
        override fun reply(args: JsonObject, config: UiConfig) = this@HomeSignalPreview.reply(args, config, userText, sources)
    }

    override fun reply(args: JsonObject, config: UiConfig) = reply(args, config, "", ::emptyList)

    private fun mentions(userText: String, alias: String): Boolean {
        val name = alias.trim().lowercase(Locale.ROOT)
        if (name.isBlank() || name.length > 2048) return false
        val text = userText.lowercase(Locale.ROOT)
        return Regex("(?<![\\p{L}\\p{N}_])" + Regex.escape(name) + "(?![\\p{L}\\p{N}_])").containsMatchIn(text)
    }

    private fun reply(args: JsonObject, config: UiConfig, userText: String, sources: () -> List<Source>): AskProtocol.Reply = try {
        require(args.isNotEmpty() && args.keys.all { it in HomeSignalPolicy.SOURCES || it in setOf("openWeight", "actionWeight", "source") })
        fun JsonObject.primitive(key: String) = (getValue(key) as? JsonPrimitive)?.takeUnless { it.isString } ?: error("type")
        fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
        val previous = config.homeSignalPolicy
        val ttl = previous.ttlHours.toMutableMap()
        val instances = previous.instanceTtlHours.toMutableMap()
        val localDecisions = previous.localDecisionSources.toMutableSet()
        val lines = mutableListOf<String>()
        HomeSignalPolicy.SOURCES.forEach { source -> if (source in args) {
            val hours = args.primitive(source).intOrNull ?: error("hours")
            require(hours in 0..720)
            if (hours == (HomeSignalPolicy().effectiveHours(source) ?: 0)) ttl.remove(source) else ttl[source] = hours
            val label = when (source) { "notification" -> "Notifications"; "mail" -> "Email"; else -> "Web messages" }
            val before = previous.effectiveHours(source)?.let { "$it h" } ?: "no extra limit"
            lines += "$label: $before → " + if (hours == 0) "no extra limit" else "$hours h"
        } }
        if ("source" in args) {
            val change = args["source"] as? JsonObject ?: error("source")
            require(change.keys.all { it in setOf("kind", "name", "op", "hours") })
            val kind = change.string("kind") ?: error("kind")
            require(kind in HomeSignalPolicy.SOURCES && kind !in args)
            val name = change.string("name")?.trim()
            require("name" !in change || !name.isNullOrBlank())
            val candidates = sources().asSequence().filter { it.kind == kind && it.key != null }.filter { source ->
                source.aliases.any { alias -> (name == null || alias.equals(name, ignoreCase = true)) && mentions(userText, alias) }
            }.distinctBy { it.key }.take(2).toList()
            val source = candidates.singleOrNull()
            if (source == null) AskProtocol.Reply("I couldn’t identify one source. Use the exact app, connected site, or account name. Nothing changed.", null)
            else {
                val key = requireNotNull(source.key)
                when (change.string("op")) {
                    "set" -> {
                        val hours = change.primitive("hours").intOrNull ?: error("hours")
                        require(hours in 0..720)
                        instances[key] = hours
                        lines += AskProtocol.clean(source.label, 100) + if (hours == 0) ": no extra limit" else ": $hours h"
                    }
                    "inherit" -> {
                        require("hours" !in change)
                        instances.remove(key)
                        lines += AskProtocol.clean(source.label, 100) + ": use the default for this source type"
                    }
                    "local_decisions", "inherit_decisions" -> {
                        require("hours" !in change && args.size == 1)
                        val local = change.string("op") == "local_decisions"
                        if (local) localDecisions.add(key) else localDecisions.remove(key)
                        lines += AskProtocol.clean(source.label, 100) +
                            if (local) ": Home uses on-device rules without sending this source for automatic ranking"
                            else ": Home may use the configured decision model when already permitted"
                    }
                    else -> error("op")
                }
                result(previous, ttl, instances, localDecisions, args, lines, config)
            }
        } else result(previous, ttl, instances, localDecisions, args, lines, config)
    } catch (_: IllegalArgumentException) {
        AskProtocol.Reply("Those Home settings are outside the supported limits. Nothing changed.", null)
    } catch (_: NoSuchElementException) {
        AskProtocol.Reply("I couldn’t read those Home settings. Nothing changed.", null)
    } catch (_: IllegalStateException) {
        AskProtocol.Reply("I couldn’t read those Home settings. Nothing changed.", null)
    }

    private fun result(previous: HomeSignalPolicy, ttl: Map<String, Int>, instances: Map<String, Int>, localDecisions: Set<String>, args: JsonObject,
                       lines: MutableList<String>, config: UiConfig): AskProtocol.Reply {
        fun weight(key: String, label: String, old: Double): Double =
            if (key !in args) old else ((args[key] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull ?: error("weight")).also {
                require(it in 0.0..2.0); lines += "$label: $old → $it"
            }
        val next = HomeSignalPolicy(ttl, weight("openWeight", "Open", previous.openWeight),
            weight("actionWeight", "Act or reply", previous.actionWeight), instances, localDecisions).validated()
        return if (next == previous) AskProtocol.Reply("Home already uses those settings. Nothing changed.", null)
        else AskProtocol.Reply(lines.joinToString("\n") + "\nThis changes Home suggestions only; nothing is deleted.", null, buildJsonObject {
            put("summary", "Updated Home freshness and learning")
            put("patch", buildJsonArray { add(buildJsonObject {
                put("op", "replace")
                put("path", "/homeSignalPolicy")
                put("value", InterfacePatch.encode(config.copy(homeSignalPolicy = next)).getValue("homeSignalPolicy"))
            }) })
        })
    }
}
