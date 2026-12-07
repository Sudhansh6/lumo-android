package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Test

/** Search shows an app once: its usage row is dropped when the app row is already there. */
class SearchAppUseTest {
    @Test fun appUseDoesNotRepeatTheAppRow() {
        val hits = listOf(SearchHit("app:maps", "Maps", "", "apps"), SearchHit("app_session:maps", "Maps", "Last active today", "app_session"),
            SearchHit("app_session:uber", "Uber", "Last active today", "app_session"))
        assertEquals(listOf("app:maps", "app_session:uber"), PhoneSearch.finish("maps", null, hits, 8).map { it.id })
    }
}
