package app.salep.editor.data

import android.util.AtomicFile
import app.salep.editor.core.FrameRate
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What a project list shows, read without opening the project. */
data class ProjectSummary(
    val id: String,
    val name: String,
    val width: Int,
    val height: Int,
    val rate: FrameRate,
    val durationFrames: Long,
)

/** Project files, one per project, replaced atomically so that a crash never leaves half of one. */
class ProjectStore(private val directory: File) {
    @Serializable
    private data class Header(val durationFrames: Long = 0, val project: Body) {
        @Serializable
        data class Body(val name: String, val composition: Canvas)

        @Serializable
        data class Canvas(val width: Int, val height: Int, val rate: FrameRate)
    }

    private val json = Json { ignoreUnknownKeys = true }

    /** Newest first. Files that cannot be read are left out, not deleted. */
    fun list(): List<ProjectSummary> =
        directory.listFiles { f -> f.extension == EXTENSION }.orEmpty()
            .sortedByDescending { it.lastModified() }
            .mapNotNull { file ->
                runCatching {
                    val (frames, project) = json.decodeFromString<Header>(AtomicFile(file).readFully().decodeToString())
                    val canvas = project.composition
                    ProjectSummary(file.nameWithoutExtension, project.name, canvas.width, canvas.height, canvas.rate, frames)
                }.getOrNull()
            }

    /** Every project as it is saved. Throws when one cannot be read, rather than leaving it out. */
    fun readAll(): List<String> {
        if (!directory.exists()) return emptyList()
        val files = directory.listFiles { f -> f.extension == EXTENSION } ?: throw IOException("Cannot list $directory")
        return files.map { read(it.nameWithoutExtension) }
    }

    fun newId(): String = UUID.randomUUID().toString()

    fun read(id: String): String = AtomicFile(file(id)).readFully().decodeToString()

    fun write(id: String, text: String) {
        directory.mkdirs()
        val file = AtomicFile(file(id))
        val stream = file.startWrite()
        try {
            stream.write(text.encodeToByteArray())
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    fun delete(id: String) = AtomicFile(file(id)).delete()

    private fun file(id: String) = File(directory, "$id.$EXTENSION")

    private companion object {
        const val EXTENSION = "salep"
    }
}
