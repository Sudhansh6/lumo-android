package com.sudhansh6.lumo

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One repair call, only for a rejected preview. A model response is never authority to apply a change. */
internal object AskPreviewRecovery {
    suspend fun retry(
        provider: AiProvider,
        request: AiRequest,
        turn: AskPreviewTurn,
        issue: AskPreviewIssue,
        approve: suspend (String) -> GuardedText?,
        stillCurrent: suspend () -> Boolean,
        started: () -> Unit = {},
        dispatch: suspend (suspend () -> Unit) -> Boolean = { run -> run(); true },
    ): AskPreviewTurn? {
        val author = turn.repairTool(issue) ?: return null
        val replay = turn.replay ?: return null
        val approved = approve(issue.guidance) ?: return null
        if (!approved.cloudApproved || !stillCurrent()) return null
        val repaired = AskPreviewTurn(listOf(author))
        val repairRequest = request.copy(
            system = request.system + "\nRepair the rejected preview once, keeping the user's current request and all its constraints. " +
                "Only produce one call to the same preview tool. Do not run another tool, apply the change, or claim it succeeded.",
            messages = request.messages + AiMessage.Model("", replay, provider.kind) +
                AiMessage.ToolResult(turn.callId, author.tool.name, buildJsonObject {
                    put("status", "preview_rejected")
                    put("reason", issue.name.lowercase())
                    put("guidance", approved.value)
                }, approved),
            tools = listOf(author.tool),
        )
        try {
            if (!dispatch {
                started()
                provider.stream(repairRequest).collect { repaired.accept(it) }
            }) return null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        }
        return repaired.takeIf { it.called && stillCurrent() }
    }
}
