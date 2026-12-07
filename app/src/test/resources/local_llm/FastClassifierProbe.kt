package com.sudhansh6.lumo

import android.content.Context
import android.content.ContextWrapper
import android.content.res.AssetManager
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import kotlinx.coroutines.runBlocking
import java.io.File

/** Standalone app_process harness; the supplied asset archive is opened, never installed. */
object FastClassifierProbe {
    @JvmStatic fun main(args: Array<String>) {
        try {
            if (Looper.myLooper() == null) Looper.prepareMainLooper()
            val thread = Class.forName("android.app.ActivityThread")
            val base = thread.getDeclaredMethod("systemMain").invoke(null)
            val sys = thread.getDeclaredMethod("getSystemContext").invoke(base) as Context
            val shell = sys.createPackageContext("com.android.shell", 0)
            val assets = AssetManager::class.java.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            check((AssetManager::class.java.getMethod("addAssetPath", String::class.java).invoke(assets, args[0]) as Int) != 0)
            val context = object : ContextWrapper(shell) {
                override fun getAssets() = assets
                override fun getApplicationContext(): Context = this
            }
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            val fixtures = File(args[1]).readLines().map { it.split('\t', limit = 5) }
            val started = System.nanoTime()
            val encoder = OnDeviceEmbedder(context)
            System.err.println("encoder_open_ms=${(System.nanoTime() - started) / 1e6}")
            val head = args.getOrNull(2)?.let { File(it).bufferedReader().use(NotificationClassifierHead::read) }
            runBlocking {
                val power = checkNotNull(context.getSystemService(PowerManager::class.java))
                for ((index, fixture) in fixtures.withIndex()) {
                    if (index % 16 == 0) check(power.currentThermalStatus < PowerManager.THERMAL_STATUS_MODERATE) { "Thermal hold" }
                    val (id, split, kind, title, body) = fixture
                    val start = System.nanoTime()
                    val embedding = encoder.embed(notificationClassifierInput(title, body))
                    val prediction = head?.predict(embedding)
                    val ms = (System.nanoTime() - start) / 1e6
                    if (prediction == null) println("${id}\t${split}\t${kind}\t${ms}\t${embedding.joinToString(",")}")
                    else println("${id}\t${split}\t${kind}\t${ms}\t${prediction.kind}\t${prediction.confidence}")
                }
            }
            encoder.close()
            kotlin.system.exitProcess(0)
        } catch (error: Throwable) {
            error.printStackTrace()
            kotlin.system.exitProcess(1)
        }
    }
}
