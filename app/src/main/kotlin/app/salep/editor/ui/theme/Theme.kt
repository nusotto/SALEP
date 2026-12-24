package app.salep.editor.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.salep.editor.core.Kind

/**
 * A neutral grey surround, so that nothing around the picture changes how its colours look. The
 * only hues belong to the material on the timeline.
 */
object Palette {
    val Ground = Color(0xFF242524)
    val Well = Color(0xFF181918)
    val Raised = Color(0xFF323432)
    val Line = Color(0xFF454845)
    val Ink = Color(0xFFF1F0EC)
    val Dim = Color(0xFFABAEA7)
    val OnClip = Color(0xFF191A19)
    val Warning = Color(0xFFE99C86)

    fun of(kind: Kind) = when (kind) {
        Kind.Video -> Color(0xFF7FA3BF)
        Kind.Image -> Color(0xFF93AD7B)
        Kind.Text -> Color(0xFFDCC27A)
        Kind.Audio -> Color(0xFFC98A94)
    }
}

/** Figures of equal width, so that a running timecode stands still. */
private const val TABULAR = "tnum"

val Timecode = TextStyle(
    fontSize = 15.sp,
    fontWeight = FontWeight.Medium,
    fontFeatureSettings = TABULAR,
    letterSpacing = 0.01.em,
)

private val scheme = darkColorScheme(
    primary = Palette.Ink,
    onPrimary = Palette.OnClip,
    secondaryContainer = Palette.Ink,
    onSecondaryContainer = Palette.OnClip,
    background = Palette.Ground,
    onBackground = Palette.Ink,
    surface = Palette.Ground,
    onSurface = Palette.Ink,
    onSurfaceVariant = Palette.Dim,
    surfaceContainerLowest = Palette.Well,
    surfaceContainerLow = Palette.Raised,
    surfaceContainer = Palette.Raised,
    surfaceContainerHigh = Palette.Raised,
    surfaceContainerHighest = Palette.Raised,
    outline = Palette.Dim,
    outlineVariant = Palette.Line,
    error = Palette.Warning,
)

private val type = Typography().run {
    copy(
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 26.sp, letterSpacing = (-0.01).em),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        bodyMedium = bodyMedium.copy(letterSpacing = 0.sp, fontFeatureSettings = TABULAR),
        labelLarge = labelLarge.copy(letterSpacing = 0.sp),
        labelMedium = labelMedium.copy(letterSpacing = 0.sp),
        labelSmall = labelSmall.copy(letterSpacing = 0.sp, fontFeatureSettings = TABULAR),
    )
}

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(3.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
)

@Composable
fun SalepTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = scheme, typography = type, shapes = shapes) { Surface(content = content) }
