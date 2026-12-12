package com.sudhansh6.lumo

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneId

/** One browser lane for public website evidence; nobody can pass in markup from a signed-in WebView. */
internal object ReaderBrowser {
    private val lane = Mutex()

    fun eligible(context: Context, source: WebSource): Boolean =
        source.addedAt > 0 && source.id == WebSourceIds.forUrl(source.url) &&
            source.state != WebSourceState.NEEDS_SIGN_IN && !source.signInAvailable &&
            AuthoredConnectors.eligible(source.url, WebSites.forUrl(context, source.url)) &&
            PublicReaderSnapshot.target(source.url) != null

    private fun current(context: Context, source: WebSource): Boolean =
        !context.phoneLocked() && !TestData.shown(context) &&
            WebSources.get(context, source.id)?.let {
                it.url == source.url && it.addedAt == source.addedAt && eligible(context, it)
            } == true

    suspend fun discover(context: Context, source: WebSource): ReaderBrowserProof? =
        withSnapshot(context, source) { app, html -> ReaderBrowserProof.decode(inspect(app, source.url, html, null)) }

    data class Refresh(val records: List<WebContextItem>? = null, val repair: AuthoredReaderRepair? = null)

    suspend fun refresh(context: Context, source: WebSource, reader: AuthoredConnector, canPrepareRepair: Boolean): Refresh {
        if (reader.publicLinkedAt != source.addedAt) return Refresh()
        return withSnapshot(context, source) { app, html ->
            val extracted = ReaderBrowserRows.decode(inspect(app, source.url, html, reader))
            val records = extracted?.let {
                AuthoredConnectors.items(source.id, source.url, it.rows.map { row ->
                    WebRow(row.title, "", "", 0, row.href)
                }, System.currentTimeMillis(), ZoneId.systemDefault(), monthFirst = false)
            }
            if (records != null || !canPrepareRepair || !current(app, source)) Refresh(records)
            else {
                // Same anonymous snapshot; no second network request, provider or legacy browser.
                val proof = ReaderBrowserProof.decode(inspect(app, source.url, html, null))
                val draft = proof?.let { AuthoredReaderRepair.from(source, reader, it, System.currentTimeMillis()) }
                Refresh(repair = draft)
            }
        } ?: Refresh()
    }

    private suspend fun <T> withSnapshot(context: Context, source: WebSource, read: suspend (Context, String) -> T): T? =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            withTimeoutOrNull(34_000) {
                lane.withLock {
                    if (!current(app, source)) return@withLock null
                    val html = PublicReaderSnapshot.fetch(source.url) ?: return@withLock null
                    if (!current(app, source)) return@withLock null
                    read(app, html).takeIf { current(app, source) }
                }
            }
        }

    private suspend fun inspect(app: Context, url: String, html: String, reader: AuthoredConnector?): String? =
        withContext(Dispatchers.Main.immediate) {
            val response = CompletableDeferred<String?>()
            val incoming = Messenger(Handler(Looper.getMainLooper()) { msg ->
                if (msg.what != ReaderBrowserService.RESULT || msg.sendingUid != app.applicationInfo.uid) return@Handler false
                response.complete(msg.data.getString(ReaderBrowserService.PROOF))
                true
            })
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                    if (response.isCompleted) return
                    val request = Message.obtain(null, ReaderBrowserService.INSPECT).apply {
                        replyTo = incoming
                        data = Bundle().apply {
                            putString(ReaderBrowserService.URL, url)
                            putString(ReaderBrowserService.HTML, html)
                            if (reader != null) putString(ReaderBrowserService.READER, AuthoredConnectors.encode(reader))
                        }
                    }
                    if (runCatching { Messenger(binder).send(request) }.isFailure) response.complete(null)
                }
                override fun onServiceDisconnected(name: ComponentName) { response.complete(null) }
                override fun onBindingDied(name: ComponentName) { response.complete(null) }
                override fun onNullBinding(name: ComponentName) { response.complete(null) }
            }
            val bound = runCatching {
                app.bindService(Intent(app, ReaderBrowserService::class.java), connection, Context.BIND_AUTO_CREATE)
            }.getOrDefault(false)
            if (!bound) return@withContext null
            try { response.await() }
            finally { runCatching { app.unbindService(connection) } }
        }
}
