package com.sudhansh6.lumo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** The preview itself is ordinary reading text in the turn; only the live proposal exposes a button. */
@Composable
internal fun AskNoteReviewBar(review: NoteWriteReview, apply: () -> Unit, cancel: () -> Unit) {
    Column(Modifier.padding(horizontal = LumoSpace.inset)) {
        when (review.state) {
            NoteWriteState.REVIEW, NoteWriteState.FAILED, NoteWriteState.LOCKED -> {
                val hint = when (review.state) {
                    NoteWriteState.FAILED -> "Couldn’t verify the save. Check Notes or try again."
                    NoteWriteState.LOCKED -> NoteWriteTool.LOCKED
                    else -> null
                }
                hint?.let { Text(it, style = LumoType.subhead, color = LumoPalette.Label2) }
                Row(horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
                    LumoComponents.PillButton(if (review.state == NoteWriteState.FAILED) "Try again" else "Apply", LumoComponents.PillVariant.Primary, apply)
                    LumoComponents.PillButton("Cancel", LumoComponents.PillVariant.Quiet, cancel)
                }
            }
            NoteWriteState.APPLYING -> Text("Saving…", style = LumoType.subhead, color = LumoPalette.Label2)
            else -> Unit
        }
    }
}
