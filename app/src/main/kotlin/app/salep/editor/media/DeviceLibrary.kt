package app.salep.editor.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import app.salep.editor.core.Asset
import app.salep.editor.core.CoreJson
import app.salep.editor.core.Kind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Files on this device, which stay where they are; the project only remembers them. */
class DeviceLibrary(context: Context) : MediaLibrary {
    private val context = context.applicationContext
    private val resolver = this.context.contentResolver
    private val host = EngineHost(context)
    private val grants = FileGrants(resolver)

    override suspend fun open(uri: Uri): Asset? = withContext(Dispatchers.IO) {
        grants.keep(uri)
        runCatching {
            val picture = resolver.getType(uri).orEmpty().startsWith("image/")
            fun look(picture: Boolean) = NativeMedia.probe(host.openFd(uri.toString()), picture)
            // Not every app knows what it hands over, so the type only decides what to try first.
            val found = runCatching { look(picture) }.getOrElse { look(!picture) }
            CoreJson.decodeFromString<Asset>(found).copy(uri = uri.toString(), name = nameOf(uri))
        }.getOrNull()
    }

    override suspend fun isFull() = withContext(Dispatchers.IO) { grants.full }

    override suspend fun isMissing(asset: Asset): Boolean = withContext(Dispatchers.IO) {
        runCatching { resolver.openFileDescriptor(Uri.parse(asset.uri), "r")!!.close() }.isFailure
    }

    override suspend fun still(asset: Asset, us: Long, height: Int, exact: Boolean): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val uri = Uri.parse(asset.uri)
            if (asset.kind == Kind.Image) return@runCatching pictureOf(uri, height)
            val look = if (exact) MediaMetadataRetriever.OPTION_CLOSEST else MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            val (wide, high) = asset.upright
            MediaMetadataRetriever().use {
                it.setDataSource(context, uri)
                it.getScaledFrameAtTime(us, look, (height * wide / high).coerceAtLeast(1), height)
            }
        }.getOrNull()
    }

    override suspend fun loudness(asset: Asset, from: Long, steps: Int): ByteArray? = withContext(Dispatchers.IO) {
        runCatching { NativeMedia.loudness(host.openFd(asset.uri), from, steps) }.getOrNull()
    }

    private fun pictureOf(uri: Uri, height: Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            if (info.size.height > height) decoder.setTargetSize((info.size.width * height / info.size.height).coerceAtLeast(1), height)
        }

    override suspend fun nameOf(uri: Uri): String = withContext(Dispatchers.IO) {
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/').orEmpty()
    }
}
