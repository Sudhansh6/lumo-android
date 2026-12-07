package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Test

/** Old voice notes saved Whisper's sound tags ("[Motor]"); they are cleaned when the journal reads the transcript. */
class SoundTagsTest {
    @Test fun soundTagsAreNotWords() {
        assertEquals("Return the lamp\nbefore Monday", SpeechLanguages.withoutSoundTags("[Motor] Return the lamp *mumbles*\n (music) before  Monday ♪"))
    }
}
