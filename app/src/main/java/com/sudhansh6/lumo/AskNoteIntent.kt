package com.sudhansh6.lumo

/** A local, non-executable intent. Destination grammar is separate from the text being saved. */
internal data class AskNoteIntent(val destination: Destination, val body: String) {
    sealed interface Destination {
        data object Today : Destination
        data class Named(val name: String) : Destination
        data class Fresh(val name: String) : Destination
        data object Unsupported : Destination
        data object Cancel : Destination
    }
}

