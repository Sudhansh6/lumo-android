package com.sudhansh6.lumo

/** Central permission policy for orchestrated actions. Unknown kinds require approval. */
enum class ActionDisposition { AUTO, APPROVE }

object ActionPolicy {
    const val READ_CONTEXT = "read_context"
    const val ANALYZE_CONTEXT = "analyze_context"
    const val TRANSCRIPTION = "transcription"
    const val SUMMARY = "summary"
    const val HOME_VIEW_UPDATE = "home_view_update"
    const val INTERFACE_CONFIG_UPDATE = "interface_config_update"
    const val MEMORY_UPDATE = "memory_update"
    const val MEMORY_ADD = "memory_add"
    const val MEMORY_MERGE = "memory_merge"
    const val MEMORY_FORGET = "memory_forget"
    const val SEARCH_INDEX_UPDATE = "search_index_update"
    const val AGENT_SCHEDULE_UPDATE = "agent_schedule_update"
    const val LOCAL_REMINDER = "local_reminder"
    const val DRAFT_MESSAGE = "draft_message"

    const val SEND_EMAIL = "send_email"
    const val SEND_MESSAGE = "send_message"
    const val CALENDAR_WRITE = "calendar_write"
    const val CONTACT_WRITE = "contact_write"
    const val JOURNAL_WRITE = "journal_write"
    const val PURCHASE = "purchase"
    const val WEBSITE_WRITE = "website_write"
    const val PLACE_CALL = "place_call"
    const val DELETE_EXTERNAL = "delete_external"
    const val FILE_SHARE = "file_share"
    const val PUBLISH_POST = "publish_post"
    const val SEND_SMS = "send_sms"

    private val decisions = mapOf(
        READ_CONTEXT to ActionDisposition.AUTO,
        ANALYZE_CONTEXT to ActionDisposition.AUTO,
        TRANSCRIPTION to ActionDisposition.AUTO,
        SUMMARY to ActionDisposition.AUTO,
        HOME_VIEW_UPDATE to ActionDisposition.AUTO,
        INTERFACE_CONFIG_UPDATE to ActionDisposition.AUTO, // Local config only. Ask still requires Apply.
        MEMORY_UPDATE to ActionDisposition.AUTO,
        MEMORY_ADD to ActionDisposition.AUTO,
        MEMORY_MERGE to ActionDisposition.AUTO,
        MEMORY_FORGET to ActionDisposition.AUTO,
        SEARCH_INDEX_UPDATE to ActionDisposition.AUTO,
        AGENT_SCHEDULE_UPDATE to ActionDisposition.AUTO,
        LOCAL_REMINDER to ActionDisposition.AUTO,
        DRAFT_MESSAGE to ActionDisposition.AUTO,
        SEND_EMAIL to ActionDisposition.APPROVE,
        SEND_MESSAGE to ActionDisposition.APPROVE,
        CALENDAR_WRITE to ActionDisposition.APPROVE,
        CONTACT_WRITE to ActionDisposition.APPROVE,
        JOURNAL_WRITE to ActionDisposition.APPROVE,
        PURCHASE to ActionDisposition.APPROVE,
        WEBSITE_WRITE to ActionDisposition.APPROVE,
        PLACE_CALL to ActionDisposition.APPROVE,
        DELETE_EXTERNAL to ActionDisposition.APPROVE,
        FILE_SHARE to ActionDisposition.APPROVE,
        PUBLISH_POST to ActionDisposition.APPROVE,
        SEND_SMS to ActionDisposition.APPROVE
    )

    fun decide(actionKind: String?): ActionDisposition =
        decisions[actionKind.orEmpty().trim().lowercase()] ?: ActionDisposition.APPROVE

    /** Maps legacy proposal records to their action class; unrecognized skills stay gated. */
    fun legacyProposalKind(skill: String, actionKind: String?): String? {
        if (!actionKind.isNullOrBlank()) return actionKind
        return when (skill) {
            "InboxTriageSkill", "CalendarPrepSkill", "MemorySkill" -> ANALYZE_CONTEXT
            "TripPlannerSkill" -> SUMMARY
            "TranscribeSkill" -> TRANSCRIPTION
            "ViewComposer" -> HOME_VIEW_UPDATE
            else -> null
        }
    }
}

data class AppliedAction(
    val summary: String,
    val undoTargets: List<String> = emptyList()
)
