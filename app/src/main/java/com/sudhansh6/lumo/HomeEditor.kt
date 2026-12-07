package com.sudhansh6.lumo

import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One field Home asks for: add a focus, edit a focus's name or what it includes, or edit the steering line. */
internal sealed interface HomeEdit {
    val initial: String
    val placeholder: String
    val max: Int

    object AddFocus : HomeEdit {
        override val initial = ""
        override val placeholder = "A trip, a project, a person"
        override val max = FocusRules.MAX_TITLE
    }

    data class HomePlace(override val initial: String) : HomeEdit {
        override val placeholder = "Home address · review, then Save"
        override val max = 240
    }

    data class FocusDetail(val focus: Focus, val field: FocusField, override val initial: String) : HomeEdit {
        override val placeholder = if (field == FocusField.NAME) "Name" else "Topics, people and places it gathers from"
        override val max = field.limit
    }

    data class Steering(override val initial: String) : HomeEdit {
        override val placeholder = "How Home should choose and order things"
        override val max = HomeSteering.MAX
    }
}

/** The open Home edit; the page bridge opens it (any thread), HomeEditorDock shows it over the keyboard. */
internal object HomeEditor {
    var edit by mutableStateOf<HomeEdit?>(null)
        private set
    private val main = Handler(Looper.getMainLooper())

    fun open(next: HomeEdit) { main.post { edit = next } }
    fun close() { main.post { edit = null } }
}

/**
 * Brain.ai "Add a new focus": one field docked over the keyboard (K's DockedInput), over a dimmed Home.
 * Tap outside or Back cancels; Save (or the keyboard's Done) writes on IO and Home rebuilds from view.updated.
 */
@Composable
internal fun HomeEditorDock(modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    // Keep the save scope alive when closing the editor removes its field from composition.
    val scope = rememberCoroutineScope()
    val edit = HomeEditor.edit ?: return
    var value by remember(edit) { mutableStateOf(edit.initial) }
    val input = rememberDockedInputState()
    val focus = remember(edit) { FocusRequester() }
    LaunchedEffect(edit) {
        delay(50)
        runCatching { focus.requestFocus() }
    }
    BackHandler { HomeEditor.close() }
    val submit: () -> Unit = {
        val text = value
        input.dismiss()
        HomeEditor.close()
        scope.launch(Dispatchers.IO) {
            when (edit) {
                HomeEdit.AddFocus -> BrainRunner.applySkills(context, SkillAgentOutput(collections = listOf(text)))
                is HomeEdit.Steering -> HomeSteering.write(context, text)
                is HomeEdit.FocusDetail -> FocusRuntime.saveDetails(context, edit.focus, FocusDetailEdit(edit.field, edit.initial, text)).await()
                is HomeEdit.HomePlace -> {
                    UiConfigStore.shared(context.filesDir).update { it.copy(homePlace = text.trim()) }
                    LumoBus.publish("view.updated", "source" to "home-place")
                }
            }
        }
    }
    Box(modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().background(LumoPalette.Canvas.copy(alpha = 0.72f)).pointerInput(edit) {
            detectTapGestures { input.dismiss(); HomeEditor.close() }
        })
        DockedInput(
            value = value,
            onValueChange = { value = it.take(edit.max) },
            onSubmit = submit,
            placeholder = edit.placeholder,
            modifier = Modifier.align(Alignment.BottomCenter),
            state = input,
            trailing = {
                if (value.isNotBlank()) DockedInputButton(LumoIcons.check, "Save", LumoPalette.Tint, LumoPalette.Canvas, submit)
            },
            imeAction = ImeAction.Done,
            focusRequester = focus,
            maxLines = if (edit is HomeEdit.Steering || edit is HomeEdit.FocusDetail && edit.field == FocusField.INCLUDES) 4 else 2
        )
    }
}
