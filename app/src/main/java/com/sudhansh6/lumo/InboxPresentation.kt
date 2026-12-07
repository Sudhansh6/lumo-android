package com.sudhansh6.lumo

/** Readiness of the *native* source. A granted but disconnected listener cannot attest to zero posts. */
internal enum class PhoneInboxSource { LOADING, ACCESS_OFF, UNAVAILABLE, READY;
    companion object {
        fun afterRead(granted: Boolean?, nativeReadSucceeded: Boolean): PhoneInboxSource = when {
            granted == false -> ACCESS_OFF
            granted == true && nativeReadSucceeded -> READY
            else -> UNAVAILABLE
        }
    }
}

/** Publish reachability and the grouped result together, after the user's presentation rules have loaded. */
internal data class InboxFrame(val phone: PhoneInboxSource = PhoneInboxSource.LOADING, val inbox: Inbox = Inbox()) {
    fun page(): InboxPage = when {
        phone == PhoneInboxSource.LOADING -> InboxPage.LOADING
        phone != PhoneInboxSource.READY && !inbox.isEmpty -> InboxPage.WEB_ONLY // no native items in this read
        phone == PhoneInboxSource.ACCESS_OFF -> InboxPage.ACCESS_OFF
        phone == PhoneInboxSource.UNAVAILABLE -> InboxPage.UNAVAILABLE
        inbox.isEmpty -> InboxPage.EMPTY
        inbox.caughtUp -> InboxPage.HELD_ONLY
        else -> InboxPage.GROUPED
    }
}

internal enum class InboxPage { LOADING, ACCESS_OFF, UNAVAILABLE, WEB_ONLY, EMPTY, HELD_ONLY, GROUPED;
    val quietCanvas: Boolean get() = this == LOADING || this == ACCESS_OFF || this == UNAVAILABLE || this == EMPTY
}
