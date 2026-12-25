package app.salep.editor.media

import android.content.Context
import android.net.Uri
import app.salep.editor.core.CoreJson
import app.salep.editor.core.TextStyle

/** What the engine asks of the app, from its own threads. */
internal class EngineHost(context: Context) {
    private val resolver = context.applicationContext.contentResolver

    init {
        Fonts.open(context)
    }

    /** A new descriptor that the caller closes, or -1. Providers fail in many ways; all mean the same here. */
    fun openFd(uri: String): Int =
        runCatching { resolver.openFileDescriptor(Uri.parse(uri), "r")?.detachFd() }.getOrNull() ?: -1

    /** All of the text, or only its first [letters] characters if that is not negative. */
    fun rasterizeText(style: String, width: Int, height: Int, scale: Int, letters: Int): DrawnText? =
        paintText(CoreJson.decodeFromString<TextStyle>(style), width, height, scale, letters)
}
