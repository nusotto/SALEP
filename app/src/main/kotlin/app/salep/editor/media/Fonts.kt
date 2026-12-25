package app.salep.editor.media

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Typeface
import java.util.concurrent.ConcurrentHashMap

/** A font as projects refer to it, and as people know it. */
data class Font(val id: String, val name: String)

/** The fonts that come with the app. Each has every Turkish letter. */
object Fonts {
    val names = listOf(
        Font("montserrat", "Montserrat"),
        Font("oswald", "Oswald"),
        Font("bebas", "Bebas Neue"),
        Font("anton", "Anton"),
        Font("playfair", "Playfair Display"),
        Font("comfortaa", "Comfortaa"),
        Font("lobster", "Lobster"),
        Font("pacifico", "Pacifico"),
        Font("dancing", "Dancing Script"),
        Font("caveat", "Caveat"),
        Font("pressstart", "Press Start 2P"),
    )

    @Volatile private var assets: AssetManager? = null
    private val faces = ConcurrentHashMap<String, Typeface>()

    /** Says where they are, before anything is drawn. */
    fun open(context: Context) {
        assets = context.applicationContext.assets
    }

    /** The device's own for every name that is none of ours. */
    fun find(id: String): Typeface {
        val assets = assets
        if (assets == null || names.none { it.id == id }) return Typeface.DEFAULT
        return faces.getOrPut(id) { Typeface.createFromAsset(assets, "fonts/$id.ttf") }
    }
}
