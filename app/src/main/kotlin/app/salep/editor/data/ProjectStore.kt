package app.salep.editor.data

import android.util.AtomicFile
import app.salep.editor.core.FrameRate
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** One line of the project list. */
sealed interface ProjectEntry {
    val id: String
}

/** What a project list shows, read without opening the project. */
data class ProjectSummary(
    override val id: String,
    val name: String,
    val width: Int,
    val height: Int,
    val rate: FrameRate,
    val durationFrames: Long,
) : ProjectEntry

/** A project whose file does not even tell its name. */
data class DamagedProject(override val id: String) : ProjectEntry

/**
 * Project files, one per project, replaced atomically so that a crash never leaves half of one.
 * Used from several threads, but one at a time: an [AtomicFile] that is read while it is being
 * written throws the new version away.
 */
class ProjectStore(private val directory: File) {
    @Serializable
    private data class Header(val durationFrames: Long = 0, val project: Body) {
        @Serializable
        data class Body(val name: String, val composition: Canvas)

        @Serializable
        data class Canvas(val width: Int, val height: Int, val rate: FrameRate)
    }

    private val json = Json { ignoreUnknownKeys = true }

    /** Newest first, with the damaged ones among them. */
    fun list(): List<ProjectEntry> =
        directory.listFiles { f -> f.extension == EXTENSION }.orEmpty()
            .sortedByDescending { it.lastModified() }
            .mapNotNull { entry(it.nameWithoutExtension) }

    /** Null when the project has been deleted in the meantime. */
    private fun entry(id: String): ProjectEntry? = try {
        val (frames, project) = json.decodeFromString<Header>(read(id))
        val canvas = project.composition
        ProjectSummary(id, project.name, canvas.width, canvas.height, canvas.rate, frames)
    } catch (_: FileNotFoundException) {
        null
    } catch (_: IOException) {
        DamagedProject(id)
    } catch (_: IllegalArgumentException) {
        // Not JSON, or not of a project.
        DamagedProject(id)
    }

    /** Every project as it is saved. Throws when one cannot be read, rather than leaving it out. */
    fun readAll(): List<String> {
        if (!directory.exists()) return emptyList()
        val files = directory.listFiles { f -> f.extension == EXTENSION } ?: throw IOException("Cannot list $directory")
        return files.map { read(it.nameWithoutExtension) }
    }

    fun newId(): String = UUID.randomUUID().toString()

    @Synchronized
    fun read(id: String): String = AtomicFile(file(id)).readFully().decodeToString()

    @Synchronized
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

    /** Gives a project another name and leaves everything else as it is, its place in the list included. */
    fun rename(id: String, name: String) {
        val changed = file(id).lastModified()
        write(id, named(read(id), name))
        file(id).setLastModified(changed)
    }

    /** Returns the id of the copy. */
    fun copy(id: String, name: String): String = newId().also { write(it, named(read(id), name)) }

    /** A saved project under another name. What this version does not know of stays in it. */
    private fun named(text: String, name: String): String = try {
        val root = json.parseToJsonElement(text).jsonObject
        val project = root.getValue("project").jsonObject
        JsonObject(root + ("project" to JsonObject(project + ("name" to JsonPrimitive(name))))).toString()
    } catch (e: RuntimeException) {
        throw IOException("Not a project", e)
    }

    @Synchronized
    fun delete(id: String) = AtomicFile(file(id)).delete()

    private fun file(id: String) = File(directory, "$id.$EXTENSION")

    private companion object {
        const val EXTENSION = "salep"
    }
}
