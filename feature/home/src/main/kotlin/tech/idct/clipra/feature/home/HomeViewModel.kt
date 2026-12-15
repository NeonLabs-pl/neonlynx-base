package tech.idct.clipra.feature.home

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import tech.idct.clipra.core.data.project.OpenProjects
import tech.idct.clipra.core.data.project.ProjectRepository
import tech.idct.clipra.core.data.project.ProjectSummary
import tech.idct.clipra.core.data.project.WallClock
import tech.idct.clipra.core.engine.export.ProjectFileTransfer
import tech.idct.clipra.core.model.ProjectJson
import tech.idct.clipra.core.models.AiModel
import tech.idct.clipra.core.models.ModelManager
import tech.idct.clipra.core.models.ModelStatus
import java.io.FileNotFoundException
import javax.inject.Inject

/** What Home says once a project file is saved or imported (#339). */
sealed interface HomeMessage {
    /** Saved to Download/Clipra as [fileName]. */
    data class Saved(val fileName: String) : HomeMessage

    data object SaveFailed : HomeMessage

    /** The picked file isn't a project Clipra can read. */
    data object ImportFailed : HomeMessage

    /** The picked project is from a newer Clipra. */
    data object ImportNewer : HomeMessage
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val projects: ProjectRepository,
    /**
     * Renames and deletes through the open projects, so a project kept open can't be written
     * back with its old name or after its delete (#402, #407).
     */
    private val open: OpenProjects,
    private val transfer: ProjectFileTransfer,
    private val clock: WallClock,
    /** The pictures in the project frames. */
    val pictures: CachedProjectPictures,
    models: ModelManager,
) : ViewModel() {
    /** The downloaded models on the phone, for the AI card; null until they are known. */
    val installedModels: StateFlow<List<AiModel>?> = models.models
        .map { states ->
            states.filter { !it.model.builtIn && it.status is ModelStatus.Installed }
                .map { it.model }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Recent projects, last edited first; null until the index has loaded. */
    val recent: StateFlow<List<ProjectSummary>?> = projects.observeRecent()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The time "Edited … ago" is measured from, refreshed every minute. */
    val now: StateFlow<Long> = flow {
        while (true) {
            emit(clock.nowMillis())
            delay(60_000)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), clock.nowMillis())

    // A phone too full to write can fail any of these; the list then stays as it was.

    fun rename(id: String, name: String) {
        viewModelScope.launch { runCatching { open.rename(id, name.trim()) } }
    }

    fun duplicate(id: String, name: String) {
        viewModelScope.launch { runCatching { projects.duplicate(id, name) } }
    }

    fun delete(id: String) {
        viewModelScope.launch { runCatching { open.delete(id) } }
    }

    private val mutableMessage = MutableStateFlow<HomeMessage?>(null)

    /** What Home says about the last project file saved or imported, until it is shown. */
    val message: StateFlow<HomeMessage?> = mutableMessage.asStateFlow()

    fun dismissMessage() {
        mutableMessage.value = null
    }

    /** Saves the project's file to Download/Clipra (#339), to take it to Clipra Desktop. */
    fun saveFile(id: String) {
        viewModelScope.launch {
            mutableMessage.value = try {
                val project = projects.load(id) ?: throw FileNotFoundException(id)
                HomeMessage.Saved(transfer.save(project))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                HomeMessage.SaveFailed
            }
        }
    }

    /**
     * Imports the project file at [uri] (#339) and hands the new project's id to [onImported];
     * a file Clipra can't read leaves the projects as they are and says so.
     */
    fun import(uri: Uri, onImported: (String) -> Unit) {
        viewModelScope.launch {
            val project = try {
                projects.import(transfer.read(uri))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: ProjectJson.NewerVersionException) {
                mutableMessage.value = HomeMessage.ImportNewer
                return@launch
            } catch (_: Exception) {
                mutableMessage.value = HomeMessage.ImportFailed
                return@launch
            }
            onImported(project.id)
        }
    }
}
