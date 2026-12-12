package com.sudhansh6.lumo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException

/** One instance per explicit, unlocked interface request. No tools are run from background context. */
class InterfaceTools internal constructor(
    private val store: UiConfigStore,
    private val policy: (String) -> ActionDisposition,
    private val nativeWorkflowGuard: (UiConfig, UiConfig) -> Boolean,
    private val readerGuard: (UiConfig, UiConfig) -> Boolean = { before, after ->
        before.authoredConnectors.filterValues { it.publicLinkedAt > 0 } ==
            after.authoredConnectors.filterValues { it.publicLinkedAt > 0 }
    }
) {
    internal constructor(store: UiConfigStore, policy: (String) -> ActionDisposition) : this(store, policy, { _, _ -> false })
    constructor(store: UiConfigStore) : this(store, ActionPolicy::decide)

    data class Change(val summary: String, val revision: Long)
    data class Result(val payload: JsonObject, val change: Change? = null)

    private val mutex = Mutex()
    private var observedRevision: Long? = null
    private var committed = false

    suspend fun execute(name: String, args: JsonObject): Result = withContext(Dispatchers.Default) {
        mutex.withLock {
            try {
                when (name) {
                    GET -> {
                        require(args.isEmpty()) { "get_interface takes no arguments." }
                        val snapshot = store.load()
                        observedRevision = snapshot.revision
                        Result(buildJsonObject {
                            put("revision", snapshot.revision)
                            put("config", InterfacePatch.encode(snapshot.config))
                        })
                    }
                    CHANGE -> change(args)
                    else -> error("Unknown interface tool. Use get_interface or change_interface.")
                }
            } catch (invalid: IllegalArgumentException) {
                error(invalid.message ?: "Invalid interface tool arguments.")
            } catch (_: IOException) {
                error("Lumo could not save the interface. No change was applied.")
            }
        }
    }

    private suspend fun change(args: JsonObject): Result {
        if (policy(ACTION_KIND) != ActionDisposition.AUTO) return error("Interface changes are not enabled for this assistant.")
        if (committed) return error("This request already changed the interface. Use a new request for another change.")
        val revision = observedRevision ?: return error("Call get_interface before changing the interface.")
        require(args.keys == setOf("patch", "summary")) { "change_interface requires exactly patch and summary." }
        val summary = args.string("summary").trim()
        require(summary.length in 1..120 && summary.none { it.isISOControl() || it.category == CharCategory.FORMAT }) {
            "Use one short, plain-text sentence for summary (up to 120 characters)."
        }
        val patch = args["patch"] as? JsonArray ?: throw IllegalArgumentException("patch must be an array of operations.")
        val saved = store.update(expectedRevision = revision) { before ->
            InterfacePatch.apply(before, patch).also { next ->
                require(readerGuard(before, next)) { "Review this source on the unlocked phone before applying changes." }
                require(before.nativeNoticeWorkflows == next.nativeNoticeWorkflows || nativeWorkflowGuard(before, next)) {
                    "Review this notification workflow on the unlocked phone before applying changes."
                }
            }
        }
            ?: return Result(buildJsonObject { put("changed", false); put("revision", revision) })
        committed = true
        return Result(buildJsonObject {
            put("changed", true)
            put("revision", saved.revision)
            // Return the effective config so the assistant sees clamps rather than claiming the raw patch won.
            put("config", InterfacePatch.encode(saved.config))
        }, Change(summary, saved.revision))
    }

    private fun error(message: String) = Result(buildJsonObject { put("error", message) })

    companion object {
        const val GET = "get_interface"
        const val CHANGE = "change_interface"
        const val ACTION_KIND = ActionPolicy.INTERFACE_CONFIG_UPDATE

        /** Function declarations without a transport-specific wrapper. */
        val declarations: JsonArray = JsonArray(listOf(
            declaration(GET, "Read Lumo's current interface configuration before proposing a patch.", """
                {"type":"object","properties":{}}
            """),
            declaration(CHANGE, "Apply one atomic Lumo-only interface edit requested by the user. Call get_interface first. This saves layout, launcher rules and Lumo preferences, including automatic Focus collection and where supported WhatsApp Web previews open. It never runs actions, grants access or changes Android settings.", """
                {"type":"object","required":["patch","summary"],"properties":{
                  "summary":{"type":"string","description":"One short plain-text sentence about what changed; no private data."},
                  "patch":{"type":"array","items":{"type":"object","required":["op","path"],"properties":{
                    "op":{"type":"string","enum":["add","remove","replace","move","test"]},
                    "path":{"type":"string","description":"JSON Pointer relative to the UiConfig document."},
                    "from":{"type":"string","description":"Source JSON Pointer; only for move."},
                    "value":{"description":"JSON value matching the target path; only for add, replace or test."}
                  }}}
                }}
            """)
        ))

        private fun declaration(name: String, description: String, parameters: String) = buildJsonObject {
            put("name", name)
            put("description", description)
            put("parameters", Json.parseToJsonElement(parameters))
        }
    }
}
