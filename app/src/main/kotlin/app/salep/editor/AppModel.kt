package app.salep.editor

import android.app.Application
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
import app.salep.editor.data.ProjectStore
import app.salep.editor.data.ProjectSummary
import app.salep.editor.media.DeviceLibrary
import app.salep.editor.media.ExportState
import app.salep.editor.media.Exporter
import app.salep.editor.media.FileGrants
import app.salep.editor.media.NativeEngine
import app.salep.editor.ui.editor.EditorViewModel
import app.salep.editor.ui.home.NewProject
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Which screen is open, and the project on it. */
class AppModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val store = ProjectStore(File(app.filesDir, "projects"))

    private val grants = FileGrants(app.contentResolver)

    /** Holds the open editor, so that closing it frees its decoders right away. */
    private val open = ViewModelStore()

    var projects by mutableStateOf<List<ProjectSummary>?>(null)
        private set
    var creating by mutableStateOf(false)
    var editor by mutableStateOf<EditorViewModel?>(null)
        private set

    /** Why a project did not open. */
    @get:StringRes
    var problem by mutableStateOf<Int?>(null)

    init {
        refresh()
        // Back where the person was when the system closed the app.
        saved.get<String>(OPEN)?.let(::edit)
        releaseFiles()
    }

    fun create(new: NewProject) {
        creating = false
        val id = store.newId()
        val session = EditorSession.create(new.name, new.width, new.height, new.rate)
        store.write(id, session.save())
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

    fun close() {
        editor?.pauseAndSave()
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

    fun delete(project: ProjectSummary) {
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
                EditorViewModel(session, NativeEngine(app), DeviceLibrary(app)) { text -> store.write(id, text) }
            }
        }
        open.clear()
        saved[OPEN] = id
        editor = ViewModelProvider.create(open, factory)[EditorViewModel::class]
    }

    private fun refresh() {
        viewModelScope.launch { projects = withContext(Dispatchers.IO) { store.list() } }
    }

    override fun onCleared() = open.clear()

    private companion object {
        const val OPEN = "open"
    }
}
