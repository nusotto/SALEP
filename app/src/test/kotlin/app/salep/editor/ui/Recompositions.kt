package app.salep.editor.ui

import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi

/** Counts how often the composables of the app run. One that is skipped does not count. */
@OptIn(InternalComposeTracingApi::class)
internal object Recompositions {
    private const val OURS = "app.salep.editor."

    /** Runs [body], which has to wait until the screen is at rest. What did not run at all counts 0. */
    fun during(body: () -> Unit): Map<String, Int> {
        val ran = mutableMapOf<String, Int>()
        Composer.setTracer(object : CompositionTracer {
            /** [info] is like `app.salep.editor.ui.editor.Clip (Timeline.kt:388)`. */
            override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
                if (info.startsWith(OURS)) ran.merge(info.substringBefore(" (").substringAfterLast('.'), 1, Int::plus)
            }

            override fun traceEventEnd() = Unit

            override fun isTraceInProgress() = true
        })
        try {
            body()
        } finally {
            Composer.setTracer(null)
        }
        return ran.withDefault { 0 }
    }
}
