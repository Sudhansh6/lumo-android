package com.sudhansh6.lumo

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Date
import java.util.Properties
import java.util.concurrent.atomic.AtomicBoolean
import javax.mail.AuthenticationFailedException
import javax.mail.FetchProfile
import javax.mail.Flags
import javax.mail.Folder
import javax.mail.Message
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.Store
import javax.mail.UIDFolder
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeUtility
import javax.mail.search.ComparisonTerm
import javax.mail.search.ReceivedDateTerm

/**
 * Email account (IMAP): one generic, read-only connector for any provider (Gmail, Outlook, Yahoo, iCloud presets, or
 * any host). App password, INBOX plus chosen folders, full plain-text bodies and attachment names, incremental by
 * UID, the last 30 days at first sync. Messages are encrypted per account and indexed as source "email".
 */
object ConnectorIds {
    /** The Gmail connector before 19 Nov; its credentials migrate to an Email account (EmailAccounts.migrateOnce). */
    const val GMAIL = "gmail"
    /** The per-app WhatsApp connector before 19 Nov; its data migrates to the web.whatsapp.com Web source. */
    const val WHATSAPP = "whatsapp"
    val all = listOf(GMAIL, WHATSAPP)
    fun isSafe(id: String): Boolean = id in all
}

enum class EmailState { NEW, SYNCING, SYNCED, NEEDS_PASSWORD, FAILED }

/** IMAP: a folder name. Gmail API: a label id ([title] its display name). */
@Serializable
data class EmailFolder(val name: String, val uidValidity: Long = 0L, val lastUid: Long = 0L, val title: String = "")

@Serializable
data class EmailAccount(
    val id: String,
    val email: String,
    val host: String,
    val port: Int = 993,
    val folders: List<EmailFolder> = listOf(EmailFolder("INBOX")),
    val state: EmailState = EmailState.NEW,
    val addedAt: Long = 0L,
    val lastSyncAt: Long = 0L,
    val lastTriedAt: Long = 0L,
    val messages: Int = 0,
    /** Why the last sync didn't succeed, in plain words (server's words when it gave any); empty after a good sync. */
    val error: String = "",
    /** "imap" (app password) or "gmail" (this phone's Google account, Gmail API). */
    val provider: String = EmailAccount.IMAP,
    /** Gmail API: the history id synced through (0 = read the last 30 days). */
    val historyId: Long = 0L,
) {
    val google get() = provider == GMAIL
    companion object {
        const val IMAP = "imap"
        const val GMAIL = "gmail"
    }
}

@Serializable
data class EmailMessage(
    val folder: String,
    val uid: Long,
    val from: String,
    val to: String = "",
    val subject: String,
    val date: Long,
    val text: String,
    val attachments: List<String> = emptyList(),
    val unread: Boolean = false,
)

internal object EmailIds {
    private val pattern = Regex("^m-[0-9a-f]{24}$")
    fun forEmail(email: String) = "m-" + WebHash.short(email.trim().lowercase())
    fun isSafe(id: String?) = id != null && pattern.matches(id)
}

/** Known providers' IMAP servers; any other domain needs its host typed in. */
internal object EmailPresets {
    data class Preset(val name: String, val host: String, val port: Int, val passwordHelp: String)

    private val gmail = Preset("Gmail", "imap.gmail.com", 993, "Google Account › Security › 2-Step Verification › App passwords")
    private val outlook = Preset("Outlook", "outlook.office365.com", 993, "Microsoft account › Security › Advanced security options › App passwords")
    private val yahoo = Preset("Yahoo", "imap.mail.yahoo.com", 993, "Yahoo Account security › Generate app password")
    private val icloud = Preset("iCloud", "imap.mail.me.com", 993, "account.apple.com › Sign-In and Security › App-Specific Passwords")
    val all = listOf(gmail, outlook, yahoo, icloud)

    fun forEmail(email: String): Preset? {
        val domain = email.substringAfterLast('@', "").lowercase()
        return when {
            domain in setOf("gmail.com", "googlemail.com") -> gmail
            domain in setOf("outlook.com", "hotmail.com", "live.com", "msn.com") || domain.startsWith("outlook.") || domain.startsWith("hotmail.") -> outlook
            domain in setOf("yahoo.com", "ymail.com", "rocketmail.com") || domain.startsWith("yahoo.") -> yahoo
            domain in setOf("icloud.com", "me.com", "mac.com") -> icloud
            else -> null
        }
    }
}

/** Pure email rules: body text, store merge, index rows, what to fetch. JVM-testable. */
internal object EmailRules {
    const val SOURCE = "email"
    const val FIRST_SYNC_DAYS = 30L
    const val MAX_MESSAGES = 1000
    const val MAX_TEXT = 8000
    const val MAX_FETCH = 300
    private const val INDEX_TEXT = 4000

    /** Plain text preferred; HTML reduced to text (block tags become line breaks, scripts and styles dropped). */
    fun bodyText(plain: String?, html: String?): String {
        val text = plain?.takeIf { it.isNotBlank() } ?: html?.let(::htmlToText).orEmpty()
        return text.replace("\r\n", "\n").replace(Regex("[ \\t\\u00a0]+"), " ").replace(Regex("\\n\\s*\\n\\s*\\n+"), "\n\n").trim().take(MAX_TEXT)
    }

    fun htmlToText(html: String): String = html
        .replace(Regex("(?is)<(script|style|head)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?i)<br\\s*/?>"), "\n")
        .replace(Regex("(?i)</(p|div|tr|li|h[1-6]|table|blockquote)>"), "\n")
        .replace(Regex("(?i)<li[^>]*>"), "• ")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
        .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: " " }

    /** Newest first, one per folder+uid, at most [cap]. Returns (kept, dropped). */
    fun merge(existing: List<EmailMessage>, incoming: List<EmailMessage>, cap: Int = MAX_MESSAGES): Pair<List<EmailMessage>, List<EmailMessage>> {
        val all = (incoming + existing).distinctBy { it.folder to it.uid }.sortedByDescending { it.date }
        return all.take(cap) to all.drop(cap)
    }

    fun indexId(accountId: String, message: EmailMessage) = "email:$accountId:${WebHash.short(message.folder)}:${message.uid}"

    fun hit(accountId: String, message: EmailMessage): SearchHit {
        val meta = listOfNotNull(
            message.from.takeIf(String::isNotBlank),
            message.folder.takeIf { !it.equals("INBOX", true) },
            message.attachments.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "Attachments: ")
        ).joinToString(" · ")
        return SearchHit(indexId(accountId, message), message.subject.ifBlank { "(no subject)" },
            listOf(meta, message.text.take(INDEX_TEXT)).filter(String::isNotBlank).joinToString("\n"), SOURCE, "email:$accountId")
    }

    /** First sync (or the folder was renumbered): the last 30 days. Otherwise only UIDs above the last seen. */
    fun firstSync(folder: EmailFolder, uidValidity: Long) = folder.lastUid == 0L || folder.uidValidity != uidValidity

    fun since(now: Long) = now - FIRST_SYNC_DAYS * 24 * 60 * 60 * 1000

    const val INTERVAL_MS = 15 * 60_000L
    const val EVENT_INTERVAL_MS = 2 * 60_000L

    fun due(account: EmailAccount, now: Long, intervalMs: Long = INTERVAL_MS) =
        account.state != EmailState.NEEDS_PASSWORD && now - maxOf(account.lastTriedAt, account.lastSyncAt) >= intervalMs - 60_000L

    fun parseFolders(text: String): List<String> = text.split(',', '\n').map(String::trim).filter(String::isNotEmpty).distinct().ifEmpty { listOf("INBOX") }
}

/** Accounts, keys and messages on disk (context/mail): every file encrypted (SettingsStore context-record key). */
object EmailAccounts {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val migrating = AtomicBoolean(false)
    private const val PREFS = "email_accounts"
    private const val KEY_MIGRATED = "migrated_gmail_v1"

    private fun dir(context: Context) = File(context.filesDir, "context/mail").apply { mkdirs() }
    private fun enc(text: String) = SettingsStore.encryptContextRecord(text)
    private fun dec(text: String) = SettingsStore.decryptContextRecord(text)

    @Synchronized
    fun all(context: Context): List<EmailAccount> = readLines(File(dir(context), "accounts.jsonl")).mapNotNull {
        runCatching { json.decodeFromString(EmailAccount.serializer(), it) }.getOrNull()
    }.filter { EmailIds.isSafe(it.id) }

    fun get(context: Context, id: String) = all(context).firstOrNull { it.id == id }

    /** Repair missing rows for mail already synced locally. Never contacts providers or changes their credentials. */
    @Synchronized
    internal fun backfillSearch(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean("mail_search_backfilled_v1", false)) return
        all(context).forEach { account ->
            messages(context, account.id).forEach { message ->
                SearchIndex.upsert(context, EmailRules.hit(account.id, message), message.date)
            }
        }
        prefs.edit().putBoolean("mail_search_backfilled_v1", true).apply()
    }

    /** Adds (or replaces the password and server of) an account. Returns null for an invalid address or host. */
    @Synchronized
    fun add(context: Context, email: String, host: String, port: Int, password: String, folders: List<String>): EmailAccount? {
        val address = email.trim()
        val server = host.trim().lowercase()
        if (!Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$").matches(address) || !Regex("^[a-z0-9.-]+\\.[a-z]{2,}$").matches(server) || password.isBlank() || port !in 1..65535) return null
        val id = EmailIds.forEmail(address)
        val previous = get(context, id)
        val account = (previous ?: EmailAccount(id, address, server, port, addedAt = System.currentTimeMillis()))
            .copy(host = server, port = port, state = EmailState.NEW, folders = folders.map { name -> previous?.folders?.firstOrNull { it.name == name } ?: EmailFolder(name) })
        writeAtomic(File(dir(context), "$id.key"), listOf(enc(password.replace(" ", ""))))
        save(context, all(context).filterNot { it.id == id } + account)
        return account
    }

    @Synchronized
    fun update(context: Context, id: String, change: (EmailAccount) -> EmailAccount): EmailAccount? {
        val accounts = all(context)
        val previous = accounts.firstOrNull { it.id == id } ?: return null
        val next = change(previous)
        if (next != previous) save(context, accounts.map { if (it.id == id) next else it })
        return next
    }

    fun finishRefresh(context: Context, before: EmailAccount, changedRows: Int = 0, change: (EmailAccount) -> EmailAccount) {
        var applied = false
        val after = update(context, before.id) {
            if (!MindSourceEvidence.mailCaptureMatches(before, it)) it
            else change(it).also { applied = true }
        } ?: return
        if (!applied) return
        MindSourceEvidence.mail(before, after, changedRows)?.let {
            MindSourceEvidence.committed(context, MindSourceEvidence.Kind.MAIL, before.id, it)
        }
    }

    /** This phone's Google account (Gmail API). Never replace an IMAP account or discard its mail. */
    @Synchronized
    fun addGoogle(context: Context, email: String): EmailAccount? {
        val address = email.trim()
        if (!address.contains('@')) return null
        val id = EmailIds.forEmail(address)
        val existing = all(context)
        val account = googleAccount(address, existing.firstOrNull { it.id == id }, System.currentTimeMillis()) ?: return null
        save(context, existing.filterNot { it.id == id } + account)
        return account
    }

    internal fun googleAccount(address: String, previous: EmailAccount?, now: Long): EmailAccount? {
        if (previous != null && !previous.google) return null
        return (previous ?: EmailAccount(EmailIds.forEmail(address), address, "gmail.googleapis.com", 443,
            addedAt = now, provider = EmailAccount.GMAIL)).copy(state = EmailState.NEW, error = "")
    }

    /** Folders (IMAP) or labels (Gmail: id to name); a changed Gmail label set reads the last 30 days for it. */
    fun setFolders(context: Context, id: String, chosen: List<Pair<String, String>>) {
        val before = get(context, id) ?: return
        val after = update(context, id) { account ->
            if (account.addedAt != before.addedAt) return@update account
            val folders = chosen.map { (name, title) -> account.folders.firstOrNull { it.name == name } ?: EmailFolder(name, title = title) }
            account.copy(folders = folders, historyId = if (account.google && folders.any { f -> account.folders.none { it.name == f.name } }) 0L else account.historyId)
        } ?: return
        MindSourceEvidence.mail(before, after, 0)?.let {
            MindSourceEvidence.committed(context, MindSourceEvidence.Kind.MAIL, id, it)
        }
    }

    /** Deletes the account, its key, its messages and its search rows. */
    @Synchronized
    fun remove(context: Context, id: String) {
        if (!EmailIds.isSafe(id) || get(context, id) == null) return
        messages(context, id).forEach { SearchIndex.delete(context, EmailRules.indexId(id, it)) }
        File(dir(context), "$id.jsonl").delete()
        File(dir(context), "$id.key").delete()
        save(context, all(context).filterNot { it.id == id })
        MindSourceEvidence.committed(context, MindSourceEvidence.Kind.MAIL, id, 0, removed = true)
    }

    fun password(context: Context, id: String): String? = readLines(File(dir(context), "$id.key")).firstOrNull()

    fun messages(context: Context, id: String): List<EmailMessage> = readLines(File(dir(context), "$id.jsonl")).mapNotNull {
        runCatching { json.decodeFromString(EmailMessage.serializer(), it) }.getOrNull()
    }

    fun writeMessages(context: Context, id: String, messages: List<EmailMessage>) {
        if (!EmailIds.isSafe(id)) return
        writeAtomic(File(dir(context), "$id.jsonl"), messages.map { json.encodeToString(EmailMessage.serializer(), it) })
    }

    /** The Gmail connector's address and app password become an Email account (once); its old items are re-read. */
    fun migrateOnce(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_MIGRATED, false) || !migrating.compareAndSet(false, true)) return
        try {
            val settings = SettingsStore.readOrNull(context) ?: return
            if (settings.gmailEmail.isNotBlank() && settings.gmailAppPassword.isNotBlank()) {
                val preset = EmailPresets.forEmail(settings.gmailEmail) ?: EmailPresets.all.first()
                add(context, settings.gmailEmail, preset.host, preset.port, settings.gmailAppPassword, listOf("INBOX")) ?: return
            }
            if (settings.gmailEmail.isNotBlank() || settings.gmailAppPassword.isNotBlank()) SettingsStore.write(context, settings.copy(gmailEmail = "", gmailAppPassword = ""))
            File(context.filesDir, "context/web/${ConnectorIds.GMAIL}.jsonl").delete()
            prefs.edit().putBoolean(KEY_MIGRATED, true).commit()
        } finally {
            migrating.set(false)
        }
    }

    private fun save(context: Context, accounts: List<EmailAccount>) {
        writeAtomic(File(dir(context), "accounts.jsonl"), accounts.sortedBy { it.addedAt }.map { json.encodeToString(EmailAccount.serializer(), it) })
        // A folder change, unlink or lost grant may have no new-message event.
        FocusRuntime.invalidateEvidence("email")
    }

    private fun readLines(file: File): List<String> = if (!file.isFile) emptyList() else file.readLines().mapNotNull { line -> line.takeIf(String::isNotBlank)?.let(::dec) }

    private fun writeAtomic(file: File, lines: List<String>) {
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.bufferedWriter().use { w -> lines.forEach { w.append(if (file.extension == "key") it else enc(it)).append('\n') } }
        try {
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) {
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

/** Read-only IMAP for any account. The worker calls [run]; the UI calls [listFolders] (off the main thread). */
object EmailSync {
    /** Due accounts (or only [onlyId]); returns true when every attempted account finished (no transient failure). */
    fun run(context: Context, onlyId: String?, now: Long, intervalMs: Long = EmailRules.INTERVAL_MS): Boolean {
        EmailAccounts.migrateOnce(context)
        val targets = EmailAccounts.all(context).filter { if (onlyId != null) it.id == onlyId else EmailRules.due(it, now, intervalMs) }
        var ok = true
        targets.forEach { account ->
            val done = if (account.google) {
                val started = System.currentTimeMillis()
                EmailAccounts.update(context, account.id) { it.copy(state = EmailState.SYNCING, lastTriedAt = started) }
                GmailApiSync.sync(context, account, started)
            } else sync(context, account)
            if (!done) ok = false
        }
        return ok
    }

    /** Both providers: merge into the account's store (newest 1,000), index the new, drop what fell out. */
    data class Stored(val total: Int, val changed: Int)

    fun store(context: Context, account: EmailAccount, fresh: List<EmailMessage>, renumbered: Set<String>): Stored? =
        synchronized(EmailAccounts) {
            if (EmailAccounts.get(context, account.id)?.let { MindSourceEvidence.mailCaptureMatches(account, it) } != true) return@synchronized null
            val existing = EmailAccounts.messages(context, account.id)
            val (kept, dropped) = EmailRules.merge(existing.filterNot { it.folder in renumbered }, fresh)
            EmailAccounts.writeMessages(context, account.id, kept)
            val keptIds = kept.map { it.folder to it.uid }.toSet()
            (dropped + existing.filter { it.folder in renumbered && (it.folder to it.uid) !in keptIds }).forEach { SearchIndex.delete(context, EmailRules.indexId(account.id, it)) }
            fresh.filter { (it.folder to it.uid) in keptIds }.forEach { SearchIndex.upsert(context, EmailRules.hit(account.id, it), it.date) }
            Stored(kept.size, MindSourceEvidence.mail(existing, kept))
        }

    private fun sync(context: Context, account: EmailAccount): Boolean {
        val password = EmailAccounts.password(context, account.id) ?: run {
            EmailAccounts.finishRefresh(context, account) { it.copy(state = EmailState.NEEDS_PASSWORD, error = "No app password is saved for this account.") }
            return true
        }
        val started = System.currentTimeMillis()
        EmailAccounts.update(context, account.id) { it.copy(state = EmailState.SYNCING, lastTriedAt = started) }
        return try {
            val fresh = ArrayList<EmailMessage>()
            val renumbered = HashSet<String>()
            val folders = connect(account.host, account.port, account.email, password).use { store ->
                account.folders.map { state -> readFolder(store.store, state, started, fresh, renumbered) }
            }
            val stored = store(context, account, fresh, renumbered) ?: return true
            EmailAccounts.finishRefresh(context, account, stored.changed) {
                it.copy(state = EmailState.SYNCED, folders = folders, lastSyncAt = System.currentTimeMillis(), messages = stored.total, error = "")
            }
            LumoLog.record(LogEvent.WEB_SYNC, count = fresh.size, code = 0, durationMs = System.currentTimeMillis() - started)
            true
        } catch (error: AuthenticationFailedException) {
            EmailAccounts.finishRefresh(context, account) { it.copy(state = EmailState.NEEDS_PASSWORD, error = EmailFailure.reason(error, account.host, account.port)) }
            true
        } catch (error: Exception) {
            LumoLog.record(LogEvent.WEB_SYNC_FAILED, failure = error)
            EmailAccounts.finishRefresh(context, account) { it.copy(state = EmailState.FAILED, error = EmailFailure.reason(error, account.host, account.port)) }
            false
        }
    }

    private fun readFolder(store: Store, state: EmailFolder, now: Long, out: MutableList<EmailMessage>, renumbered: MutableSet<String>): EmailFolder {
        val folder = runCatching { store.getFolder(state.name) }.getOrNull()?.takeIf { it.exists() } ?: return state
        folder.open(Folder.READ_ONLY)
        try {
            val uids = folder as UIDFolder
            val validity = uids.uidValidity
            val first = EmailRules.firstSync(state, validity)
            if (first && state.lastUid != 0L) renumbered += state.name
            val messages: Array<Message> = if (first) folder.search(ReceivedDateTerm(ComparisonTerm.GE, Date(EmailRules.since(now))))
            else uids.getMessagesByUID(state.lastUid + 1, UIDFolder.LASTUID)
            val recent = messages.takeLast(EmailRules.MAX_FETCH).toTypedArray()
            folder.fetch(recent, FetchProfile().apply { add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.FLAGS); add(UIDFolder.FetchProfileItem.UID) })
            var last = if (first) 0L else state.lastUid
            recent.forEach { message ->
                val uid = uids.getUID(message)
                if (uid <= state.lastUid && !first) return@forEach
                last = maxOf(last, uid)
                toMessage(state.name, uid, message, now)?.let(out::add)
            }
            // An empty first sync still records where the folder is, so the next sync is incremental.
            if (first && last == 0L) last = (uids.uidNext - 1).coerceAtLeast(0L)
            return state.copy(uidValidity = validity, lastUid = last)
        } finally {
            if (folder.isOpen) folder.close(false)
        }
    }

    private fun toMessage(folder: String, uid: Long, message: Message, now: Long): EmailMessage? = runCatching {
        val parts = Parts()
        collect(message, parts)
        EmailMessage(
            folder = folder, uid = uid,
            from = message.from?.firstOrNull()?.toString().orEmpty().let(::decode).take(180),
            to = message.getRecipients(Message.RecipientType.TO)?.take(5)?.joinToString(", ") { decode(it.toString()) }.orEmpty().take(300),
            subject = decode(message.subject.orEmpty()).replace(Regex("\\s+"), " ").trim().take(300),
            date = ((message as? MimeMessage)?.receivedDate ?: message.sentDate)?.time ?: now,
            text = EmailRules.bodyText(parts.plain, parts.html),
            attachments = parts.attachments.take(20),
            unread = !message.flags.contains(Flags.Flag.SEEN),
        )
    }.getOrNull()

    private class Parts(var plain: String? = null, var html: String? = null, val attachments: MutableList<String> = mutableListOf())

    private fun collect(part: Part, out: Parts) {
        val name = runCatching { part.fileName }.getOrNull()?.let(::decode)
        val attachment = Part.ATTACHMENT.equals(runCatching { part.disposition }.getOrNull(), true) || (name != null && !part.isMimeType("text/*"))
        when {
            attachment -> name?.takeIf(String::isNotBlank)?.let { out.attachments += it.take(120) }
            part.isMimeType("text/plain") && out.plain == null -> out.plain = (part.content as? String)?.take(EmailRules.MAX_TEXT * 2)
            part.isMimeType("text/html") && out.html == null -> out.html = (part.content as? String)?.take(EmailRules.MAX_TEXT * 6)
            part.isMimeType("multipart/*") -> (part.content as? Multipart)?.let { mp -> (0 until mp.count).forEach { collect(mp.getBodyPart(it), out) } }
            part.isMimeType("message/rfc822") -> (part.content as? Part)?.let { collect(it, out) }
        }
    }

    /** Folder names that hold messages (for the folder picker). Throws on bad credentials. */
    fun listFolders(host: String, port: Int, email: String, password: String): List<String> =
        connect(host, port, email, password).use { c ->
            c.store.defaultFolder.list("*").filter { (it.type and Folder.HOLDS_MESSAGES) != 0 }.map { it.fullName }.sortedWith(compareBy({ !it.equals("INBOX", true) }, { it.lowercase() }))
        }

    private class Connection(val store: Store) : AutoCloseable {
        override fun close() { if (store.isConnected) runCatching { store.close() } }
    }

    private fun connect(host: String, port: Int, email: String, password: String): Connection {
        val props = Properties().apply {
            setProperty("mail.store.protocol", "imaps")
            setProperty("mail.imaps.host", host)
            setProperty("mail.imaps.port", port.toString())
            setProperty("mail.imaps.ssl.enable", "true")
            setProperty("mail.imaps.ssl.checkserveridentity", "true")
            setProperty("mail.imaps.connectiontimeout", "20000")
            setProperty("mail.imaps.timeout", "30000")
            setProperty("mail.imaps.writetimeout", "20000")
            // Read-only: PEEK never marks a message read.
            setProperty("mail.imaps.peek", "true")
            setProperty("mail.debug", "false")
        }
        val store = Session.getInstance(props).apply { debug = false }.getStore("imaps")
        store.connect(host, port, email.trim(), password.replace(" ", ""))
        return Connection(store)
    }

    private fun decode(value: String): String = runCatching { MimeUtility.decodeText(value) }.getOrDefault(value)


}

/** Plain-words causes for an Email account that didn't sync. The server's own words are kept (they say what to do). Pure. */
internal object EmailFailure {
    fun reason(error: Throwable, host: String, port: Int): String {
        val chain = generateSequence(error) { it.cause?.takeIf { cause -> cause !== it } }.take(6).toList()
        fun server(e: Throwable) = e.message.orEmpty().replace(Regex("\\s+"), " ").trim().take(140)
        chain.firstOrNull { it is AuthenticationFailedException }?.let { e ->
            return "The server refused the app password" + server(e).takeIf(String::isNotBlank)?.let { ": $it" }.orEmpty()
        }
        return when {
            chain.any { it is java.net.UnknownHostException } -> "Can't find $host (no internet, or the server name is wrong)."
            chain.any { it is java.net.SocketTimeoutException } -> "$host didn't answer in time."
            chain.any { it is java.net.ConnectException } -> "Couldn't connect to $host:$port (wrong port, or the server is down)."
            chain.any { it is javax.net.ssl.SSLException } -> "The secure connection to $host failed."
            else -> chain.firstOrNull { it is javax.mail.MessagingException && server(it).isNotBlank() }?.let { "The mail server said: ${server(it)}" }
                ?: "Couldn't sync (${error.javaClass.simpleName})."
        }
    }
}
