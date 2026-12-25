package app.salep.editor

import android.app.Application
import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.salep.editor.core.EditorSession
import app.salep.editor.core.ProjectLoadException
import app.salep.editor.data.ProjectEntry
import app.salep.editor.data.ProjectStore
import app.salep.editor.data.ProjectSummary
import app.salep.editor.media.DeviceLibrary
import app.salep.editor.media.ExportState
import app.salep.editor.media.Exporter
import app.salep.editor.media.FileGrants
import app.salep.editor.media.NativeEngine
import app.salep.editor.media.PreviewEngine
import app.salep.editor.ui.editor.EditorViewModel
import app.salep.editor.ui.home.NewProject
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Which screen is open, and the project on it. */
class AppModel @JvmOverloads constructor(
    app: Application,
    private val saved: SavedStateHandle,
    private val newEngine: (Context) -> PreviewEngine = ::NativeEngine,
) : AndroidViewModel(app) {
    private val store = ProjectStore(File(app.filesDir, "projects"))

    private val grants = FileGrants(app.contentResolver)

    /** Holds the open editor, so that closing it frees its decoders right away. */
    private val open = ViewModelStore()

    var projects by mutableStateOf<List<ProjectEntry>?>(null)
        private set
    var creating by mutableStateOf(false)
    var editor by mutableStateOf<EditorViewModel?>(null)
        private set

    /** Why a project did not open, or was not made. */
    @get:StringRes
    var problem by mutableStateOf<Int?>(null)

    /** Whether the open project is about to be closed with changes that could not be saved. */
    var leaving by mutableStateOf(false)

    init {
        refresh()
        // Back where the person was when the system closed the app.
        saved.get<String>(OPEN)?.let(::edit)
        releaseFiles()
    }

    fun create(new: NewProject) {
        val id = store.newId()
        val session = EditorSession.create(new.name, new.width, new.height, new.rate)
        try {
            store.write(id, session.save())
        } catch (_: IOException) {
            session.close()
            problem = R.string.save_failed
            return
        }
        creating = false
        show(id, session)
    }

    fun edit(id: String) {
        val session = try {
            EditorSession.load(store.read(id))
        } catch (e: ProjectLoadException) {
            problem = if (e.message == "tooNew") R.string.open_too_new else R.string.open_damaged
            return
        } catch (_: IOException) {
            problem = R.string.open_damaged
            return
        }
        show(id, session)
    }

    /** Closes the project, unless changes would be lost that way. */
    fun close() {
        if (editor?.pauseAndSave() == false) leaving = true else leave()
    }

    /** Closes the project, whatever becomes of its last changes. */
    fun leave() {
        leaving = false
        editor = null
        saved.remove<String>(OPEN)
        refresh()
    }

    /** Lets go of a closed project, once nothing on the screen uses it any more. */
    fun release() {
        if (editor != null) return
        open.clear()
        releaseFiles()
    }

    fun rename(project: ProjectSummary, name: String) = keep { store.rename(project.id, name) }

    fun copy(project: ProjectSummary) = keep {
        store.copy(project.id, getApplication<Application>().getString(R.string.copy_of, project.name))
    }

    private fun keep(change: () -> Unit) {
        try {
            change()
        } catch (_: IOException) {
            problem = R.string.save_failed
        }
        refresh()
    }

    fun delete(project: ProjectEntry) {
        store.delete(project.id)
        refresh()
        releaseFiles()
    }

    /** Lets go of files that no project uses any more, to make room for others. */
    private fun releaseFiles() {
        viewModelScope.launch {
            val unused = withContext(Dispatchers.IO) { runCatching { grants.unused(store::readAll) } }
            // An open project may have files that are not saved yet, and a film may still be made
            // of a deleted one. There will be another chance.
            val busy = editor != null || Exporter.state.value is ExportState.Running
            if (!busy) unused.onSuccess(grants::release)
        }
    }

    private fun show(id: String, session: EditorSession) {
        val app = getApplication<Application>()
        val factory = viewModelFactory {
            initializer {
                EditorViewModel(session, newEngine(app), DeviceLibrary(app)) { text -> store.write(id, text) }
            }
        }
        open.clear()
        saved[OPEN] = id
        editor = ViewModelProvider.create(open, factory)[EditorViewModel::class]
    }

    private var listing: Job? = null

    private fun refresh() {
        // An older look at the files may take longer than this one.
        listing?.cancel()
        listing = viewModelScope.launch { projects = withContext(Dispatchers.IO) { store.list() } }
    }

    override fun onCleared() = open.clear()

    private companion object {
        const val OPEN = "open"
    }
}
