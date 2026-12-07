package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationClassifierHeadTest {
    private fun head(temperature: String = "1.0", weight: String = "5.0") = buildString {
        append("notification-head-v1\t1\t$temperature\n")
        for (kind in NotificationMeaningKind.entries) {
            val coefficient = if (kind == NotificationMeaningKind.SHIPMENT) weight else "0"
            append("$kind\t$coefficient\t0\n")
        }
    }.reader().buffered().use(NotificationClassifierHead::read)

    @Test fun calibratedSoftmaxChoosesBestKindAndAbstainsOnLowConfidence() {
        val model = head()
        val prediction = model.predict(floatArrayOf(1f))
        assertEquals(NotificationMeaningKind.SHIPMENT, prediction.acceptedKind)
        assertEquals((1 / (1 + 10 * kotlin.math.exp(-5.0))).toFloat(), prediction.confidence, 1e-6f)
        assertNull(model.predict(floatArrayOf(0.1f)).acceptedKind)
        assertTrue(head(temperature = "2.0").predict(floatArrayOf(1f)).confidence < prediction.confidence)
    }

    @Test fun incompatibleAssetsAndNonfiniteScoresFailClosed() {
        assertThrows(IllegalArgumentException::class.java) { head(temperature = "NaN") }
        assertThrows(IllegalArgumentException::class.java) { head(weight = "Infinity") }
        assertEquals(NotificationClassification.Unknown, head().predict(floatArrayOf(Float.NaN)))
        assertEquals(NotificationClassification.Unknown, head().predict(floatArrayOf(1f, 2f)))
        assertNull(NotificationClassification(NotificationMeaningKind.OTHER, 1f).acceptedKind)
        assertNull(NotificationClassification(NotificationMeaningKind.SHIPMENT, Float.NaN).acceptedKind)
    }

    @Test fun inputIsBoundedAndBlankInputIsEmpty() {
        assertEquals("", notificationClassifierInput("\n", "  "))
        assertEquals(421, notificationClassifierInput("a".repeat(10_000), "b".repeat(10_000)).length)
    }
}
