package com.sudhansh6.lumo

import android.os.Process
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

internal object LumoCrashHandler {
    private val handling = AtomicBoolean()

    fun install(privateDir: File) {
        val report = File(privateDir, "last-crash.txt")
        Thread.setDefaultUncaughtExceptionHandler { _, failure ->
            if (!handling.compareAndSet(false, true)) return@setDefaultUncaughtExceptionHandler
            runCatching { report.writeText(metadata(failure)) }
            // Do not delegate to Android's default handler or stringify the exception/cause.
            Process.killProcess(Process.myPid())
            exitProcess(10)
        }
    }

    internal fun metadata(failure: Throwable): String = buildString {
        appendLine(failure.javaClass.name)
        failure.stackTrace.asSequence()
            .filter { it.className.startsWith("com.sudhansh6.lumo.") }
            .take(24)
            .forEach { frame ->
                // Deliberately omit fileName, thread name, message, causes and suppressed errors.
                append(frame.className).append('.').append(frame.methodName).append(':').appendLine(frame.lineNumber)
            }
    }
}
