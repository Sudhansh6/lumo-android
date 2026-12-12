package com.sudhansh6.lumo

import android.util.Log

/** Only fixed event names and typed metadata cross the Android logging boundary. */
internal object LumoLog {
    val diagnostics = DiagnosticHistory()

    fun focusFailure(reason: FocusFailureReason) = record(LogEvent.FOCUS_REFRESH_FAILED, state = reason)

    /** Separate metadata tag for publisher diagnostics. The type contains no text, title, identifiers or extra values. */
    fun notificationCapture(metadata: NotificationCaptureMetadata) {
        Log.println(Log.INFO, "LumoNotifCapture", metadata.format())
    }

    fun record(
        event: LogEvent,
        count: Int? = null,
        code: Int? = null,
        durationMs: Long? = null,
        promptTokens: Int? = null,
        completionTokens: Int? = null,
        thoughtTokens: Int? = null,
        cachedTokens: Int? = null,
        cacheWriteTokens: Int? = null,
        cost: Double? = null,
        model: String? = null,
        inputBytes: Long? = null,
        outputBytes: Long? = null,
        flag: Boolean? = null,
        state: Enum<*>? = null,
        failure: Throwable? = null,
        liveReason: LiveFailure? = null,
        sampleRateHz: Int? = null,
        allowed: Int? = null,
        privacyReasons: Map<PrivacyReason, Int>? = null,
    ) {
        diagnostics.record(event, code, state, failure)
        val metadata = buildString {
            append(event.name)
            count?.let { append(" count=").append(it) }
            privacyReasons?.let { reasons ->
                append(" candidates=").append(count ?: 0).append(" allowed=").append(allowed ?: 0)
                append(" denied=").append((count ?: 0) - (allowed ?: 0))
                reasons.toSortedMap(compareBy { it.ordinal }).forEach { (reason, n) -> append(" denied_").append(reason.name).append('=').append(n) }
            }
            code?.let { append(" code=").append(it) }
            durationMs?.let { append(" latency_ms=").append(it) }
            promptTokens?.let { append(" tokens_prompt=").append(it) }
            completionTokens?.let { append(" tokens_completion=").append(it) }
            thoughtTokens?.let { append(" tokens_thoughts=").append(it) }
            cachedTokens?.let { append(" tokens_cached=").append(it) }
            cacheWriteTokens?.let { append(" tokens_cache_write=").append(it) }
            cost?.takeIf { it.isFinite() && it >= 0 }?.let { append(" cost_usd=").append(it) }
            model?.let(CallBook::safeModel)?.takeUnless { it == CallBook.UNKNOWN_MODEL }?.let { append(" model=").append(it) }
            inputBytes?.let { append(" input_bytes=").append(it) }
            outputBytes?.let { append(" output_bytes=").append(it) }
            flag?.let { append(" flag=").append(it) }
            state?.let { append(" state=").append(it.name) }
            liveReason?.let { append(" reason=").append(it.name) }
            sampleRateHz?.let { append(" sample_rate_hz=").append(it) }
            failure?.let { append(" exception=").append(it.javaClass.name) }
        }
        // Log.println is intentionally retained by R8. Never use a Throwable overload.
        Log.println(event.priority, "LumoLog", metadata)
    }
}

internal enum class LogEvent(val priority: Int = Log.INFO, val component: String? = null, val problem: String? = null) {
    DEBUG_REPLY, DEBUG_NOTIFICATIONS_POSTED, DEBUG_NOTIFICATIONS_CLEARED,
    ACCESSIBILITY_PERMISSION_MISSING(Log.WARN, "Accessibility", "Accessibility access is missing."), ACCESSIBILITY_REBIND,
    ACCESSIBILITY_REBIND_FAILED(Log.WARN, "Accessibility", "Could not reconnect the service."),
    APPS_LOAD_FAILED(Log.WARN, "Apps", "Could not load installed apps."), APP_LAUNCH_FAILED(Log.WARN, "Apps", "Could not open the app."),
    BANNER_EXPAND_FAILED(Log.WARN, "Banners", "Could not expand the banner."), BANNER_SHOWN,
    BANNER_REFUSED(Log.WARN, "Banners", "Could not show the banner."),
    NATIVE_BANNER_POST,
    FINGERPRINT_AVAILABLE, FINGERPRINT_CAPTURE, FINGERPRINT_GESTURE,
    OPENAI_LIVE_STATUS,
    OPENAI_LIVE_FAILED(Log.WARN, "OpenAI Live", "OpenAI voice failed."),
    HEADS_UP_DISABLE_FAILED(Log.WARN, "Notifications", "Could not disable system banners."),
    HEADS_UP_RESTORE_FAILED(Log.WARN, "Notifications", "Could not restore system banners."),
    KEY_WATCHER_BOOT, KEY_GESTURE, KEY_ACTIVITY_FAILED(Log.ERROR, "Side key", "Could not open the shortcut."), KEY_READER_STARTED,
    KEY_READER_EXITED(Log.WARN, "Side key", "The key reader stopped unexpectedly."),
    KEY_READER_FAILED(Log.ERROR, "Side key", "Could not read the key."), KEY_WATCHER_START_FAILED(Log.ERROR, "Side key", "Could not start the key watcher."),
    BRAIN_SKIPPED, BRAIN_REJECTED(Log.INFO, "Home", "Could not use the generated view."),
    BRAIN_FINGERPRINT_FAILED(Log.INFO, "Home", "Could not save refresh state."), BRAIN_REQUEST_FAILED(Log.WARN, "Home", "The refresh request failed."),
    FOCUS_REFRESH_FAILED(Log.WARN, "Focus", "Could not finish refreshing Focus."),
    ANSWER_RATES_FAILED(Log.WARN, "Exchange rates", "Could not refresh exchange rates."),
    SOURCE_PROFILE_TEST_FAILED(Log.WARN, "Sources", "The local browser isolation check failed."),
    WEB_READER_AUTHOR_FAILED(Log.WARN, "Sources", "Could not verify a public reader."),
    ASK_FAILED(Log.WARN, "Agent", "Could not complete the request."), INTERFACE_APPLY_FAILED(Log.WARN, "Interface", "Could not apply the change."),
    INTERFACE_UNDO_FAILED(Log.WARN, "Interface", "Could not undo the change."), ASK_ROUTED,
    ASK_PREVIEW_REJECTED(Log.INFO, "Agent", "A proposed change could not be previewed."), ASK_PREVIEW_REPAIR,
    CLOUD_CONSENT_OFF, CLOUD_SOURCE_OFF, CLOUD_UNAPPROVED_CONTENT, CLOUD_BLOCKED,
    MOMENT_WATCH_FAILED(Log.WARN, "Activity", "Could not watch for changes."), NOTES_WRITE_REFUSED(Log.WARN, "Notes", "Could not save the change."), NOTES_JOURNAL,
    WEB_SYNC, WEB_PAGE, WEB_SYNC_FAILED(Log.WARN, "Sources", "Could not finish syncing a source."), WEB_LINK_STAGE,
    LOCK_ARM_FAILED(Log.WARN, "Lock screen", "Could not prepare the lock screen."), LOCK_LOAD_FAILED(Log.WARN, "Lock screen", "Could not load the lock screen."),
    LOCK_CAPTURE_FAILED(Log.WARN, "Lock screen", "Could not capture the lock screen."), LOCK_SETTINGS_FAILED(Log.WARN, "Lock screen", "Could not apply settings."),
    HOME_VIEW_REJECTED(Log.INFO, "Home", "The new view was invalid."), HOME_VIEW_COMMITTED, HOME_REFRESH_RESULT, HOME_PRIVACY_REVIEW,
    HOME_BUILD, GENUI_PAINT,
    HOME_CACHE_FAILED(Log.INFO, "Home", "Could not save or restore the view."),
    MIND_DEVICE_RUNTIME_FAILED(Log.WARN, "Mind", "The on-device runtime did not complete."),
    MIND_OP_FAILED(Log.WARN, "Memory", "Could not complete the memory operation."), DIAL_PERMISSION_CHANGED(Log.WARN, "Phone", "Phone access changed."),
    CAMERA_UNAVAILABLE(Log.WARN, "Camera", "The camera was unavailable."), CAMERA_RECORD_FAILED(Log.WARN, "Camera", "Could not record video."),
    CAMERA_BIND_FAILED(Log.WARN, "Camera", "Could not start the camera."), CAMERA_FINALIZED_WITH_ERROR(Log.INFO, "Camera", "Could not finish recording."),
    CAMERA_SAVE_FAILED(Log.ERROR, "Camera", "Could not save the capture."), VOICE_SAVE_FAILED(Log.ERROR, "Voice", "Could not save the recording."),
    CONTROL_TORCH_FAILED(Log.WARN, "Controls", "Could not change the flashlight."), CONTROL_WRITE_FAILED(Log.WARN, "Controls", "Could not apply the setting."),
    CONTROL_PANEL_FAILED(Log.WARN, "Controls", "Could not open the panel."),
    GEMINI_REQUEST, GEMINI_REQUEST_FAILED(Log.WARN, "Gemini", "The request failed."),
    CLOUD_REQUEST, CLOUD_REQUEST_FAILED(Log.WARN, "Cloud AI", "The request failed."),
    OPENROUTER_ZDR_UNAVAILABLE(Log.WARN, "OpenRouter", "No zero-retention endpoint is available for this model. Choose another model in Settings → AI; zero data retention stays on."),
    OPENROUTER_NO_CREDIT(Log.WARN, "OpenRouter", "Add OpenRouter credits. The API account has no credit left (HTTP 402)."),
    LIVE_EVENT, LIVE_SERVER_ERROR(Log.WARN, "Live", "The session failed."), LIVE_STATUS, LIVE_INPUT_TRANSCRIPTION, LIVE_OUTPUT_TRANSCRIPTION,
    LIVE_FIRST_AUDIO, LIVE_TOOL_CALLS, LIVE_TOOL_RESPONSE, LIVE_TURN_COMPLETE, LIVE_SYNTHETIC_INPUT, LIVE_FALLBACK,
    GENUI_OPEN_FAILED(Log.WARN, "Interface", "Could not open the view."), TILE_TORCH_UNAVAILABLE(Log.WARN, "Controls", "The flashlight was unavailable."),
    TILE_OPERATION_UNAVAILABLE(Log.WARN, "Controls", "The control was unavailable."),
    NOTIFICATION_SAVE_FAILED(Log.ERROR, "Notifications", "Could not save the notification."), NOTIFICATION_OPEN_FAILED(Log.WARN, "Notifications", "Could not open the notification."), OFFER_UPDATE,
    VOICE_MIC_UNAVAILABLE(Log.WARN, "Voice", "The microphone was unavailable."), VOICE_RECORD_FAILED(Log.WARN, "Voice", "Could not record audio."),
    VOICE_TRANSCRIPTION_STOPPED(Log.INFO, "Voice", "Transcription stopped unexpectedly."),
    /** The visible surface settled; state = [Surface] (fixed enum, no content). Read by docs/gesture-check.sh. */
    SURFACE_SHOWN,
    STOCK_SHADE_CAUGHT,
    /** A LumoBus milestone (Milestone enum name only) for docs/e2e.sh. */
    MILESTONE,
}
