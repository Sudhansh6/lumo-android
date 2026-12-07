package com.sudhansh6.lumo

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LumoDotTest {
    @Test fun theDotShowsOnlyWhenItMeansSomethingAndNeverRepeatsAsk() {
        assertEquals(LumoDot.HIDDEN, LumoDot.of(askBusy = false, askNeedsReview = false, backgroundRun = false, onAsk = false))
        assertEquals(LumoDot.REVIEW, LumoDot.of(askBusy = true, askNeedsReview = true, backgroundRun = true, onAsk = false))
        assertEquals(LumoDot.ANSWERING, LumoDot.of(askBusy = true, askNeedsReview = false, backgroundRun = true, onAsk = false))
        assertEquals(LumoDot.WORKING, LumoDot.of(askBusy = false, askNeedsReview = false, backgroundRun = true, onAsk = false))
        // On Ask, its own thinking line and review already say it.
        assertEquals(LumoDot.HIDDEN, LumoDot.of(askBusy = true, askNeedsReview = true, backgroundRun = false, onAsk = true))
        assertEquals(LumoDot.WORKING, LumoDot.of(askBusy = true, askNeedsReview = false, backgroundRun = true, onAsk = true))
    }

}
