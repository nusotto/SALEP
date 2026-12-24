package app.salep.editor.media

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import app.salep.editor.core.Asset
import app.salep.editor.core.CoreJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Files on this device, which stay where they are; the project only remembers them. */
class DeviceLibrary(context: Context) : MediaLibrary {
    private val resolver = context.applicationContext.contentResolver
    private val host = EngineHost(context)

    override suspend fun open(uri: Uri): Asset? = withContext(Dispatchers.IO) {
        // Without this the file is out of reach after a restart. Not every app that offers files
        // allows it, and then it is still good for now.
        runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        runCatching {
            val picture = resolver.getType(uri).orEmpty().startsWith("image/")
            fun look(picture: Boolean) = NativeMedia.probe(host.openFd(uri.toString()), picture)
            // Not every app knows what it hands over, so the type only decides what to try first.
            val found = runCatching { look(picture) }.getOrElse { look(!picture) }
            CoreJson.decodeFromString<Asset>(found).copy(uri = uri.toString(), name = nameOf(uri))
        }.getOrNull()
    }

    override suspend fun isMissing(asset: Asset): Boolean = withContext(Dispatchers.IO) {
        runCatching { resolver.openFileDescriptor(Uri.parse(asset.uri), "r")!!.close() }.isFailure
    }

    override suspend fun nameOf(uri: Uri): String = withContext(Dispatchers.IO) {
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/').orEmpty()
    }
}
