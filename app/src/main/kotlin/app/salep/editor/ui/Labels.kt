package app.salep.editor.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.salep.editor.R
import app.salep.editor.core.CycleKind
import app.salep.editor.core.FrameRate
import app.salep.editor.core.Kind
import app.salep.editor.core.MoveKind
import app.salep.editor.core.TrackView
import app.salep.editor.core.TransitionKind
import java.text.DecimalFormatSymbols
import java.util.Locale

/** 30000/1001 reads "29.97", 24000/1001 reads "23.976". */
fun FrameRate.label(locale: Locale = Locale.getDefault()): String = decimal((num * 1000L + den / 2) / den, locale)

/** Thousandths as they are written here, with no more figures than it takes. */
fun decimal(thousandths: Long, locale: Locale = Locale.getDefault()): String {
    if (thousandths < 0) return "−" + decimal(-thousandths, locale)
    val fraction = (thousandths % 1000).toString().padStart(3, '0').trimEnd('0')
    val whole = (thousandths / 1000).toString()
    return if (fraction.isEmpty()) whole else whole + DecimalFormatSymbols.getInstance(locale).decimalSeparator + fraction
}

@get:StringRes
val Kind.label: Int
    get() = when (this) {
        Kind.Video -> R.string.kind_video
        Kind.Image -> R.string.kind_image
        Kind.Text -> R.string.kind_text
        Kind.Audio -> R.string.kind_audio
    }

/** Its name, or something like "V2" for a track without one. */
@Composable
fun TrackView.label(): String = name.ifEmpty { shortLabel() }

@Composable
private fun TrackView.shortLabel(): String = stringResource(
    when (kind) {
        Kind.Video -> R.string.track_video
        Kind.Image -> R.string.track_image
        Kind.Text -> R.string.track_text
        Kind.Audio -> R.string.track_audio
    },
    number,
)

/** Going, some have another name than coming. */
@StringRes
fun MoveKind.label(leaving: Boolean): Int = when (this) {
    MoveKind.Fade -> if (leaving) R.string.motion_fade_out else R.string.motion_fade_in
    MoveKind.Rise -> R.string.motion_rise
    MoveKind.Drop -> R.string.motion_drop
    MoveKind.SlideLeft -> if (leaving) R.string.motion_to_left else R.string.motion_from_right
    MoveKind.SlideRight -> if (leaving) R.string.motion_to_right else R.string.motion_from_left
    MoveKind.Grow -> R.string.motion_grow
    MoveKind.Shrink -> R.string.motion_shrink
    MoveKind.Spin -> R.string.motion_spin
    MoveKind.Pop -> R.string.motion_pop
    MoveKind.Type -> R.string.motion_type
}

@get:StringRes
val CycleKind.label: Int
    get() = when (this) {
        CycleKind.Pulse -> R.string.motion_pulse
        CycleKind.Swing -> R.string.motion_swing
        CycleKind.Shake -> R.string.motion_shake
        CycleKind.Float -> R.string.motion_float
        CycleKind.Blink -> R.string.motion_blink
        CycleKind.Turn -> R.string.motion_turn
    }

@get:StringRes
val TransitionKind.label: Int
    get() = when (this) {
        TransitionKind.Crossfade -> R.string.transition_crossfade
        TransitionKind.FadeBlack -> R.string.transition_fade_black
        TransitionKind.FadeWhite -> R.string.transition_fade_white
        TransitionKind.Blur -> R.string.transition_blur
        TransitionKind.PushLeft -> R.string.transition_push_left
        TransitionKind.PushRight -> R.string.transition_push_right
        TransitionKind.PushUp -> R.string.transition_push_up
        TransitionKind.PushDown -> R.string.transition_push_down
        TransitionKind.WipeLeft -> R.string.transition_wipe_left
        TransitionKind.WipeRight -> R.string.transition_wipe_right
        TransitionKind.WipeUp -> R.string.transition_wipe_up
        TransitionKind.WipeDown -> R.string.transition_wipe_down
        TransitionKind.Circle -> R.string.transition_circle
        TransitionKind.Clock -> R.string.transition_clock
        TransitionKind.Door -> R.string.transition_door
        TransitionKind.Blinds -> R.string.transition_blinds
        TransitionKind.Zoom -> R.string.transition_zoom
        TransitionKind.Spin -> R.string.transition_spin
        TransitionKind.Pixelate -> R.string.transition_pixelate
        TransitionKind.Dissolve -> R.string.transition_dissolve
        TransitionKind.Bounce -> R.string.transition_bounce
        TransitionKind.Jelly -> R.string.transition_jelly
        TransitionKind.Melt -> R.string.transition_melt
        TransitionKind.Blink -> R.string.transition_blink
        TransitionKind.Tumble -> R.string.transition_tumble
        TransitionKind.Fling -> R.string.transition_fling
        TransitionKind.Leaf -> R.string.transition_leaf
        TransitionKind.Twirl -> R.string.transition_twirl
        TransitionKind.Nail -> R.string.transition_nail
        TransitionKind.Page -> R.string.transition_page
        TransitionKind.Fold -> R.string.transition_fold
        TransitionKind.Shatter -> R.string.transition_shatter
    }
