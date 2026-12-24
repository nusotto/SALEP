package app.salep.editor.media

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import app.salep.editor.core.CoreJson

/** Files that stay within reach after a restart. The system remembers only so many of them. */
class FileGrants(private val resolver: ContentResolver) {
    /** Whether the next new file makes the system forget the oldest one. */
    val full: Boolean get() = resolver.persistedUriPermissions.size >= LIMIT

    /** Not every app that offers files allows this, and then the file is still good for now. */
    fun keep(uri: Uri) {
        runCatching { resolver.takePersistableUriPermission(uri, READ) }
    }

    /** Files that none of the [projects] mentions, given as they are saved. */
    fun unused(projects: () -> List<String>): List<Uri> {
        // In this order, so that a file added in the meantime is not among them.
        val held = resolver.persistedUriPermissions.map { it.uri }
        val saved = projects()
        // The text says enough, and unlike the project it can be read whatever version wrote it.
        return held.filter { uri ->
            val written = CoreJson.encodeToString(uri.toString())
            saved.none { written in it }
        }
    }

    fun release(uris: List<Uri>) = uris.forEach { uri ->
        runCatching { resolver.releasePersistableUriPermission(uri, READ) }
    }

    private companion object {
        /** Not in the public API; the same since Android 11. */
        const val LIMIT = 512
        const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION
    }
}
