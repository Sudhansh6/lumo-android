package com.sudhansh6.lumo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeTouchRetentionTest {
    @Test fun snapshotsOfADeclinedBlankHomeStreamStayOwnedUntilRelease() {
        val contact = HomeTouchRetention()
        assertTrue(contact.dispatch(down = true, terminal = false, allowBlankContact = true, chromeHandled = false))
        assertTrue(contact.dispatch(down = false, terminal = false, allowBlankContact = false, chromeHandled = false))
        assertTrue(contact.dispatch(down = false, terminal = true, allowBlankContact = false, chromeHandled = false))
        assertFalse(contact.dispatch(down = false, terminal = false, allowBlankContact = false, chromeHandled = false))
    }

    @Test fun chromeOwnedAndExcludedContactsKeepTheirOriginalResult() {
        val contact = HomeTouchRetention()
        assertTrue(contact.dispatch(true, false, true, true))
        assertFalse(contact.dispatch(false, false, false, false))
        assertFalse(contact.dispatch(true, false, false, false))
        assertFalse(contact.dispatch(false, true, false, false))
    }

    @Test fun detachOrAReplacementDownCannotInheritBlankOwnership() {
        val contact = HomeTouchRetention()
        assertTrue(contact.dispatch(true, false, true, false))
        contact.reset()
        assertFalse(contact.dispatch(false, false, false, false))
        assertTrue(contact.dispatch(true, false, true, false))
        assertFalse(contact.dispatch(true, false, false, false))
        assertFalse(contact.dispatch(false, true, false, false))
    }
}
