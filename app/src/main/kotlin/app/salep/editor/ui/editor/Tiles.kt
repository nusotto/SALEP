package app.salep.editor.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.salep.editor.R
import app.salep.editor.core.FrameRate
import app.salep.editor.core.SAMPLE_RATE
import app.salep.editor.ui.theme.Palette
import app.salep.editor.ui.theme.Timecode
import kotlin.math.roundToLong

private val Gap = 8.dp
private val TileWidth = 104.dp

/** Room for four tiles that are easy to hit and to tell apart. */
private val WideEnough = 328.dp

/** Rows of little pictures to pick from, in fours or eights. */
@Composable
internal fun TileGrid(modifier: Modifier, content: @Composable (columns: Int, tile: Modifier) -> Unit) {
    BoxWithConstraints(modifier.padding(horizontal = 16.dp)) {
        val columns = if (maxWidth < WideEnough * 2) 4 else 8
        val tile = Modifier.width(((maxWidth - Gap * (columns - 1)) / columns).coerceAtMost(TileWidth))
        Column(
            Modifier.verticalScroll(rememberScrollState()).selectableGroup().padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(Gap),
        ) { content(columns, tile) }
    }
}

@Composable
internal fun <T> TileRows(all: List<T>, columns: Int, tile: @Composable (T) -> Unit) {
    for (row in all.chunked(columns)) Row(horizontalArrangement = Arrangement.spacedBy(Gap)) { for (it in row) tile(it) }
}

@Composable
internal fun Tile(name: String, on: Boolean, modifier: Modifier, onPick: () -> Unit, picture: DrawScope.() -> Unit) {
    val shape = MaterialTheme.shapes.small
    // The one in use may be further down when the panel opens.
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(Unit) { if (on) view.bringIntoView() }
    Column(
        modifier.bringIntoViewRequester(view).selectable(on, role = Role.RadioButton, onClick = onPick)
            .semantics(mergeDescendants = true) { contentDescription = name },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Canvas(
            Modifier.fillMaxWidth().height(44.dp)
                .then(if (on) Modifier.border(2.dp, Palette.Ink, shape).padding(4.dp) else Modifier)
                .clip(if (on) MaterialTheme.shapes.extraSmall else shape),
            picture,
        )
        Text(
            name, Modifier.clearAndSetSemantics { }, color = if (on) Palette.Ink else Palette.Dim,
            style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** How many frames something lasts, up to [longest]; nothing to set without a [len]. */
@Composable
internal fun LengthRow(name: Int, len: Long?, longest: Long, rate: FrameRate, onChange: (Long) -> Unit, onDone: () -> Unit) {
    val spoken = stringResource(name)
    val locale = LocalConfiguration.current.locales[0]
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.duration), Modifier.clearAndSetSemantics { }, color = Palette.Dim, style = MaterialTheme.typography.labelLarge)
        Slider(
            value = (len ?: 1).toFloat(),
            onValueChange = { onChange(it.roundToLong()) },
            modifier = Modifier.weight(1f).widthIn(max = PanelWidth).semantics { contentDescription = spoken },
            enabled = len != null && longest > 1,
            valueRange = 1f..longest.coerceAtLeast(2).toFloat(),
            onValueChangeFinished = onDone,
            colors = SliderDefaults.colors(inactiveTrackColor = Palette.Line),
        )
        val seconds = rate.frameToSample(len ?: 0) / SAMPLE_RATE.toFloat()
        Text(
            if (len == null) "" else String.format(locale, "%.2f s", seconds),
            Modifier.width(52.dp), style = Timecode, textAlign = TextAlign.End, softWrap = false,
        )
    }
}
