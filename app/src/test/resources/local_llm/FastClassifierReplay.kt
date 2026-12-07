package com.sudhansh6.lumo

import java.io.File

/** Apply the exact exported Kotlin head to complete, previously recorded synthetic encoder vectors. */
object FastClassifierReplay {
    @JvmStatic fun main(args: Array<String>) {
        val head = File(args[0]).bufferedReader().use(NotificationClassifierHead::read)
        File(args[1]).forEachLine { line ->
            val (id, split, kind, encoderMs, vector) = line.split('\t', limit = 5)
            val result = head.predict(vector.split(',').map(String::toFloat).toFloatArray())
            println("$id\t$split\t$kind\t$encoderMs\t${result.kind}\t${result.confidence}")
        }
    }
}
