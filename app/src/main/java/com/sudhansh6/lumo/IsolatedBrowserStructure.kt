package com.sudhansh6.lumo

import android.content.Context
import android.webkit.WebView
import java.util.UUID
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.resume

/** Foreground, explicitly approved shape-only probe. No record values or selectors cross into Pi. */
internal object IsolatedBrowserStructure {
    private val wire = Regex("^\"ROWS:([1-9][0-9]?)\"$")

    fun rows(raw: String?): Int? = raw?.let(wire::matchEntire)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..50 }

    suspend fun check(
        context: Context, view: WebView, link: IsolatedBrowserLink, label: String, allowed: suspend () -> Boolean,
    ): String {
        if (label.isBlank() || label.length > 80 || label.any(Char::isISOControl) || !allowed() || view.url != link.page)
            return "The current page isn’t available for a local layout check."
        val now = System.currentTimeMillis()
        val job = MindSourceJobs.Job(UUID.randomUUID(), now, link.generation)
        return MindDeviceRuntime.withLocalLease(context) {
            if (MindDeviceRuntime.localJobStep(context, job.frame(MindCompanionWire.Kind.SOURCE_BEGIN, now)) !=
                MindCompanionWire.Outcome.RUN_LOCAL) return@withLocalLease "The Mind couldn’t start the local check."
            val verified = if (!allowed() || view.url != link.page) null else {
                val raw = withTimeoutOrNull(5_000) { inspect(view, link.page, label) }
                if (!allowed() || view.url != link.page) null else rows(raw)
            }
            val done = if (verified == null) MindCompanionWire.Kind.SOURCE_FAILED else MindCompanionWire.Kind.SOURCE_SYNCED
            if (MindDeviceRuntime.localJobStep(context, job.frame(done, System.currentTimeMillis()))?.name != done.name)
                return@withLocalLease "The Mind couldn’t record the local check."
            if (verified == null) "No readable list was verified. Open the signed-in list and try again. No message content was read."
            else "The Mind verified a list layout with $verified visible rows. No message content was read, saved, or sent."
        }
    }

    private suspend fun inspect(view: WebView, page: String, label: String): String? = suspendCancellableCoroutine { call ->
        // Attribute/role checks only. No innerText, innerHTML, links, session data, events or network.
        val script = """(() => {
          if (!isSecureContext || location.href !== ${JSONObject.quote(page)} || document.readyState === 'loading') return null;
          const label = ${JSONObject.quote(label)};
          const visible = el => el.getClientRects().length > 0 && getComputedStyle(el).visibility === 'visible';
          const matches = Array.from(document.querySelectorAll('[aria-label]')).slice(0,2000)
            .filter(el => el.getAttribute('aria-label') === label && visible(el));
          if (matches.length !== 1) return null;
          const list = matches[0];
          if (!['grid','list','tree','listbox'].includes(list.getAttribute('role'))) return null;
          const rows = Array.from(list.querySelectorAll('[role="row"],[role="listitem"],[role="treeitem"],[role="option"]')).slice(0,51)
            .filter(visible);
          return rows.length > 0 && rows.length <= 50 ? 'ROWS:' + rows.length : null;
        })()"""
        view.evaluateJavascript(script) { if (call.isActive) call.resume(it) }
    }
}
