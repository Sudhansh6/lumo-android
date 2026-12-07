package com.sudhansh6.lumo

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** USER is also used by legacy workers; priority alone does not prove there was an explicit tap. */
internal suspend fun homeUsageTag(priority: GeminiPriority) = UsageTag(UsageFeature.HOME, usageOrigin(when (priority) {
    GeminiPriority.USER -> UsageOrigin.UNKNOWN
    GeminiPriority.SIGNIFICANT -> UsageOrigin.HOME
    GeminiPriority.NIGHTLY -> UsageOrigin.BACKGROUND
}))

/** Home buffers and validates a view from the selected background destination. It never switches providers. */
internal object HomeCompose {
    sealed interface Result {
        data class Output(val value: SkillAgentOutput, val detail: String) : Result
        data class NoChanges(val detail: String) : Result
        data class Failed(val detail: String, val blocked: Boolean) : Result
    }

    private const val MAX_REPLY = 64_000
    private const val ATTEMPT_MS = 35_000L

    suspend fun generate(routes: List<AiRouter.Route>, request: AiRequest, progress: (String) -> Unit): Result {
        val failures = mutableListOf<String>()
        for (route in routes.take(1)) {
            val provider = route.provider.kind
            progress((failures + "Trying ${provider.label}…").joinToString(" "))
            val text = StringBuilder()
            var done = false
            var oversized = false
            var error: AiDelta.Error? = null
            val completed = try {
                withTimeoutOrNull(ATTEMPT_MS) {
                    route.provider.stream(request.copy(model = route.model, thinking = route.thinking)).collect { delta ->
                        when (delta) {
                            is AiDelta.Text -> if (delta.text.length <= MAX_REPLY - text.length) text.append(delta.text) else oversized = true
                            is AiDelta.Error -> error = delta
                            is AiDelta.Done -> done = true
                            else -> Unit
                        }
                    }
                    true
                } == true
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = AiErrors.network(provider); true }
            val failure = error
            if (failure?.kind == AiErrorKind.BLOCKED) return Result.Failed("Cloud AI stopped the request. Home kept its current view.", true)
            val issue = when {
                !completed -> "didn’t finish in time"
                failure != null -> reason(failure)
                !done -> "ended the response early"
                oversized -> "returned a view that was too large"
                else -> null
            }
            if (issue != null) {
                failures += "${provider.label} $issue."
                continue
            }
            val output = BrainResponseParser.parse(text.toString())
            if (output == null) {
                failures += provider.label + " returned skill JSON Lumo couldn’t use."
                continue
            }
            val detail = (failures + ("Home used "+provider.label+".")).joinToString(" ")
            return if (output.skills.isEmpty() && output.memories.isEmpty() && output.collections.isEmpty() && output.context.isBlank())
                Result.NoChanges(detail) else Result.Output(output, detail)
        }
        return Result.Failed((failures + "Home kept its current view.").joinToString(" "), false)
    }

    private fun reason(error: AiDelta.Error): String = when (error.kind) {
        AiErrorKind.AUTH -> "denied access; check its key and model in Settings → AI"
        AiErrorKind.QUOTA -> if (error.message == AiErrors.OPENAI_NO_CREDIT) "has no API credit left" else "reached its request or usage limit"
        AiErrorKind.BAD_REQUEST -> "couldn’t use the selected model or request"
        AiErrorKind.SERVER -> "was unavailable"
        AiErrorKind.NETWORK -> "couldn’t be reached or disconnected"
        AiErrorKind.MALFORMED -> "returned a reply Lumo couldn’t read"
        AiErrorKind.BLOCKED, AiErrorKind.PROVIDER_BLOCKED -> "isn’t allowed in Cloud AI"
    }
}
