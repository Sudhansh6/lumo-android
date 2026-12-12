package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

class IsolatedBrowserStructureTest {
    @Test fun bridgeAcceptsOnlyABoundedAggregate() {
        assertEquals(4, IsolatedBrowserStructure.rows("\"ROWS:4\""))
        assertEquals(50, IsolatedBrowserStructure.rows("\"ROWS:50\""))
        listOf(null, "null", "\"ROWS:0\"", "\"ROWS:51\"", "ROWS:4", "\"ROWS:4 extra\"", "{}", "\"record title\"")
            .forEach { assertNull(IsolatedBrowserStructure.rows(it)) }
    }
}
