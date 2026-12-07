package com.sudhansh6.lumo

import android.os.FileObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import java.io.File

/** Observe the directory, not the replaced inode. Install before the initial read to close the subscribe/read race. */
internal fun watchDiagnosticFile(file: File) = callbackFlow {
    val observer = object : FileObserver(requireNotNull(file.parentFile), MOVED_TO or CLOSE_WRITE or DELETE) {
        override fun onEvent(event: Int, path: String?) { if (path == file.name) trySend(Unit) }
    }
    try {
        observer.startWatching()
        trySend(Unit)
        awaitClose()
    } finally {
        observer.stopWatching()
    }
}.catch { if (it !is SecurityException) throw it } // Restricted watch: the visible reconciliation still runs.
    .conflate().flowOn(Dispatchers.IO)
