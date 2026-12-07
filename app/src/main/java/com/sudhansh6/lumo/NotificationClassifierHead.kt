package com.sudhansh6.lumo

import java.io.BufferedReader
import kotlin.math.exp

enum class NotificationMeaningKind {
    OTHER, TRANSACTION, SHIPMENT, TRAVEL, BILL, RIDE, FOOD, PERSON, OTP, NEWSLETTER, PROMO
}

data class NotificationClassification(val kind: NotificationMeaningKind, val confidence: Float) {
    val acceptedKind: NotificationMeaningKind?
        get() = kind.takeIf { it != NotificationMeaningKind.OTHER && confidence in MIN_CONFIDENCE..1f }

    companion object {
        const val MIN_CONFIDENCE = 0.70f
        val Unknown = NotificationClassification(NotificationMeaningKind.OTHER, 0f)
    }
}

internal const val CLASSIFIER_TITLE_LIMIT = 100
internal const val CLASSIFIER_BODY_LIMIT = 320

internal fun notificationClassifierInput(title: String, text: String): String =
    listOf(title.take(CLASSIFIER_TITLE_LIMIT).trim(), text.take(CLASSIFIER_BODY_LIMIT).trim())
        .filter { it.isNotEmpty() }.joinToString("\n")

/** Multinomial logistic regression with a held-out temperature; no user- or package-specific priors. */
internal class NotificationClassifierHead private constructor(
    private val dimension: Int,
    private val temperature: Double,
    private val weights: Array<FloatArray>
) {
    fun predict(embedding: FloatArray): NotificationClassification {
        if (embedding.size != dimension || embedding.any { !it.isFinite() }) return NotificationClassification.Unknown
        val logits = weights.map { row ->
            var sum = row[dimension].toDouble()
            for (i in embedding.indices) sum += row[i] * embedding[i]
            sum / temperature
        }
        val best = logits.indices.maxByOrNull { logits[it] } ?: return NotificationClassification.Unknown
        val probability = 1 / logits.sumOf { exp(it - logits[best]) }
        return NotificationClassification(NotificationMeaningKind.entries[best], probability.toFloat())
    }

    companion object {
        fun read(reader: BufferedReader): NotificationClassifierHead {
            val (version, size, scale) = requireNotNull(reader.readLine()).split('\t').also { require(it.size == 3) }
            val dimension = size.toInt()
            val temperature = scale.toDouble()
            require(version == "notification-head-v1" && dimension in 1..1024 && temperature in 0.05..20.0)
            val weights = NotificationMeaningKind.entries.map { kind ->
                val parts = requireNotNull(reader.readLine()).split('\t')
                require(parts.size == dimension + 2 && parts.first() == kind.name)
                FloatArray(dimension + 1) { i -> parts[i + 1].toFloat().also { require(it.isFinite()) } }
            }.toTypedArray()
            require(reader.readLine() == null)
            return NotificationClassifierHead(dimension, temperature, weights)
        }
    }
}
