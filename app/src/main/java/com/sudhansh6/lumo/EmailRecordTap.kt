package com.sudhansh6.lumo

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** An exact synced record, not a guessed mail-provider URL or an app inbox. */
internal object EmailRecordTap {
    enum class ViewKind { HOME, SEARCH }
    data class Target(val id: String, val revision: String, val view: ViewKind)

    private val recordId = Regex("email:(m-[0-9a-f]{24}):[0-9a-f]{24}:-?[0-9]{1,19}")
    private val digest = Regex("[0-9a-f]{24}")
    private fun revision(vararg fields: String) = WebHash.short(fields.joinToString("") { "${it.length}:$it" })
    fun target(item: Item): Target? = Target(item.id, revision(item.at.toString(), item.from, item.title, item.text), ViewKind.HOME)
        .takeIf { item.source == "mail" && accountId(it) != null }
    fun target(hit: SearchHit): Target? = Target(hit.id, revision(hit.title, hit.body), ViewKind.SEARCH)
        .takeIf { hit.source == EmailRules.SOURCE && accountId(it)?.let { id -> hit.path == "email:$id" } == true }
    internal fun accountId(target: Target): String? =
        recordId.matchEntire(target.id)?.groupValues?.get(1)?.takeIf { digest.matches(target.revision) }

    /** ID alone is insufficient: an IMAP UID can be reused after the provider resets a folder. */
    internal fun resolve(target: Target, account: EmailAccount, messages: List<EmailMessage>): EmailMessage? {
        if (accountId(target) != account.id || AskEvidenceScope.mail(account)?.owns(target.id) != true) return null
        return messages.singleOrNull {
            EmailRules.indexId(account.id, it) == target.id && !FocusEvidence.blockedMail(it) &&
                PrivacyPatterns.find(it.subject + "\n" + it.text) != null &&
                when (target.view) {
                    ViewKind.HOME -> revision(it.date.toString(), it.from, it.subject, it.text) == target.revision
                    ViewKind.SEARCH -> EmailRules.hit(account.id, it).let { hit -> revision(hit.title, hit.body) == target.revision }
                }
        }
    }

    fun open(context: Context, target: Target?): Boolean {
        if (target == null || accountId(target) == null || context.phoneLocked() || TestData.shown(context)) return false
        return runCatching {
            context.startActivity(Intent(context, FocusedEmailActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("mail.id", target.id).putExtra("mail.revision", target.revision).putExtra("mail.view", target.view.name))
        }.isSuccess
    }
}

/** Keep the message local, out of snapshots, out of screenshots, and out of activity arguments. */
class FocusedEmailActivity : ComponentActivity() {
    private var preview by mutableStateOf<AttributedPreview?>(null)
    private var notice by mutableStateOf<String?>(null)
    private var ended = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            window.decorView.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        if (savedInstanceState != null || phoneLocked() || TestData.shown(this)) { finish(); return }
        val id = intent.getStringExtra("mail.id") ?: run { finish(); return }
        val revision = intent.getStringExtra("mail.revision") ?: run { finish(); return }
        val view = EmailRecordTap.ViewKind.entries.firstOrNull { it.name == intent.getStringExtra("mail.view") }
            ?: run { finish(); return }
        val target = EmailRecordTap.Target(id, revision, view)
        val accountId = EmailRecordTap.accountId(target) ?: run { finish(); return }
        setContent {
            LumoTheme {
                FocusedItem("Email", preview, notice) {
                    FocusedItemActions(null, null, null, ::finish, enabled = true)
                }
            }
        }
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val account = EmailAccounts.all(this@FocusedEmailActivity).singleOrNull { it.id == accountId } ?: return@runCatching null
                    if (AskEvidenceScope.mail(account)?.owns(id) != true) return@runCatching null
                    EmailRecordTap.resolve(target, account, EmailAccounts.messages(this@FocusedEmailActivity, accountId))
                }.getOrNull()
            }
            if (ended || isFinishing || phoneLocked() || TestData.shown(this@FocusedEmailActivity)) { finish(); return@launch }
            preview = loaded?.let { mail ->
                val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(mail.date))
                AttributedPreview(mail.subject, "Synced email · $date", mail.from.takeIf(String::isNotBlank), mail.text)
            }
            notice = if (loaded == null) "This email changed or is no longer available."
                else "Read-only copy. This account hasn’t supplied an exact reply link."
        }
        lifecycleScope.launch {
            LumoBus.events.collect { event ->
                if (event.type == "screen.off" || event.type == "context.email" || event.type == WEB_SOURCES_EVENT) finish()
            }
        }
    }

    override fun onPause() { ended = true; preview = null; finish(); super.onPause() }
}
