package app.salep.editor.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.salep.editor.R
import app.salep.editor.core.FrameRate
import app.salep.editor.core.ProjectView
import app.salep.editor.ui.theme.Palette
import app.salep.editor.ui.theme.Timecode

/** `HH:MM:SS:FF` */
private const val MAX_FIGURES = 8

/** Where the playhead is, over the length of the film. A tap lets another time be typed. */
@Composable
fun PlayheadTime(vm: EditorViewModel, view: ProjectView, modifier: Modifier = Modifier) {
    val shape = MaterialTheme.shapes.small
    val tap = if (vm.typingTime) Modifier else Modifier.clickable(
        enabled = view.durationFrames > 0, onClickLabel = stringResource(R.string.go_to_time), role = Role.Button, onClick = vm::typeTime,
    )
    Column(
        modifier.testTag("timecode").clip(shape).then(tap).heightIn(min = 48.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically),
    ) {
        val box = Modifier.background(Palette.Raised, shape)
        val room = Modifier.padding(start = 10.dp, end = 6.dp, top = 2.dp, bottom = 2.dp)
        if (vm.typingTime) {
            TimeField(vm, view, box.border(1.dp, Palette.Ink, shape).then(room))
        } else {
            Now(vm, view.rate, box.then(room))
        }
        Text(
            view.rate.timecode(view.durationFrames), Modifier.padding(start = 10.dp),
            color = Palette.Dim, style = MaterialTheme.typography.labelSmall, softWrap = false,
        )
    }
}

/** The time by itself, for nothing around it changes with every frame. */
@Composable
private fun Now(vm: EditorViewModel, rate: FrameRate, modifier: Modifier) =
    Text(rate.timecode(vm.playhead), modifier, style = Timecode, softWrap = false)

@Composable
private fun TimeField(vm: EditorViewModel, view: ProjectView, modifier: Modifier) {
    var figures by remember { mutableStateOf("") }
    var focused by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val name = stringResource(R.string.time_to_go_to)
    val now = view.rate.timecode(vm.playhead)

    BasicTextField(
        figures,
        { text ->
            val typed = text.mapNotNull { it.digitToIntOrNull() }.joinToString("")
            if (typed.length <= MAX_FIGURES) figures = typed
        },
        modifier.focusRequester(focus).testTag("time field").semantics { contentDescription = name }
            .onFocusChanged {
                if (focused && !it.isFocused) vm.stopTypingTime()
                focused = it.isFocused
            },
        textStyle = Timecode.copy(color = Palette.Ink),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { vm.goToTime(figures) }),
        singleLine = true,
        visualTransformation = remember(now) { AsTimecode(now) },
        cursorBrush = SolidColor(Palette.Ink),
    )
    LaunchedEffect(Unit) { focus.requestFocus() }

    // Without the keyboard there is no way to finish, so putting it away gives up.
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var hadKeyboard by remember { mutableStateOf(false) }
    LaunchedEffect(keyboard) {
        if (hadKeyboard && !keyboard) vm.stopTypingTime()
        hadKeyboard = keyboard
    }
}

/** Shows figures as the timecode they fill from the right, or [now] as long as there are none. */
private class AsTimecode(private val now: String) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val digits = text.text.padStart(6, '0')
        val shown = if (text.isEmpty()) now else digits.reversed().chunked(2).joinToString(":").reversed()

        /** Where the figure at [index] ended up. */
        fun place(index: Int): Int {
            val digit = digits.length - text.length + index
            return if (index == text.length) shown.length else digit + (digit + digits.length % 2) / 2
        }
        return TransformedText(
            buildAnnotatedString {
                withStyle(SpanStyle(color = Palette.Dim)) { append(shown.substring(0, place(0))) }
                append(shown.substring(place(0)))
            },
            object : OffsetMapping {
                override fun originalToTransformed(offset: Int) = place(offset)

                /** A tap anywhere goes on where typing left off. */
                override fun transformedToOriginal(offset: Int) = text.length
            },
        )
    }
}
