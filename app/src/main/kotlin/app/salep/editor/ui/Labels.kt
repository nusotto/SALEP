package app.salep.editor.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.salep.editor.R
import app.salep.editor.core.FrameRate
import app.salep.editor.core.Kind
import app.salep.editor.core.TrackView
import java.text.DecimalFormatSymbols
import java.util.Locale

/** 30000/1001 reads "29.97", 24000/1001 reads "23.976". */
fun FrameRate.label(locale: Locale = Locale.getDefault()): String {
    val thousandths = (num * 1000L + den / 2) / den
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

@Composable
fun TrackView.label(): String = stringResource(
    when (kind) {
        Kind.Video -> R.string.track_video
        Kind.Image -> R.string.track_image
        Kind.Text -> R.string.track_text
        Kind.Audio -> R.string.track_audio
    },
    number,
)
