package app.salep.editor.ui

import app.salep.editor.core.ProjectView
import app.salep.editor.core.canvasSize

/** The shapes to pick from, width to height. */
internal val aspects = listOf(16 to 9, 9 to 16, 1 to 1, 4 to 5, 4 to 3, 21 to 9)

/** The resolutions to pick from, by their short edge. */
internal val edges = listOf(480, 720, 1080, 1440, 2160)

/** As much as the core takes. */
internal const val MAX_EDGE = 4096

internal fun edgeLabel(edge: Int) = if (edge == 2160) "4K" else "${edge}p"

internal val ProjectView.edge get() = minOf(width, height)

/** What was once picked for the canvas, or its own proportions if that is none of the usual. */
internal val ProjectView.aspect: Pair<Int, Int>
    get() = aspects.find { (w, h) -> canvasSize(edge, w, h) == width to height } ?: (width to height)

/** The canvas in another resolution, or null if that is more than a film can have. */
internal fun ProjectView.sizeAt(edge: Int): Pair<Int, Int>? =
    if (edge == this.edge) width to height
    else aspect.let { (w, h) -> canvasSize(edge, w, h) }.takeIf { maxOf(it.first, it.second) <= MAX_EDGE }
