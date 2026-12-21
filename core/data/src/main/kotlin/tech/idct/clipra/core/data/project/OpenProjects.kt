package tech.idct.clipra.core.data.project

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tech.idct.clipra.core.data.di.ApplicationScope
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The projects open for editing. The editor and the tool screens it opens (Filters,
 * Transitions, Text and the others, each in its own feature module) share one [ProjectSession]
 * per project, so their edits land in the same undo history and every screen sees them. A
 * session closes, saving what is left, when its last user releases it.
 *
 * When that last save fails, as on a full phone, the session stays open with no users (#402):
 * it keeps its edits and undo history, its autosave tries again every 5 s, and the next
 * [acquire] of the project gets it back. Every later last release closes such a session once
 * it saves, [delete] drops it without saving, and [rename] renames it in place (#407).
 */
@Singleton
class OpenProjects @Inject constructor(
    private val repository: ProjectRepository,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    private val mutex = Mutex()
    private val open = HashMap<String, Entry>()

    private class Entry(val session: ProjectSession, var users: Int)

    /** The session of project [id], opening it if no one has; null if the project is gone. */
    suspend fun acquire(id: String): ProjectSession? = mutex.withLock {
        open[id]?.let { entry ->
            entry.users++
            return entry.session
        }
        val session = repository.open(id, scope) ?: return null
        open[id] = Entry(session, 1)
        session
    }

    /**
     * Hands back a session from [acquire]; the last release saves and closes it, and with it
     * every session kept open because it couldn't be saved that saves now. A session whose save
     * still fails stays open (#402). Once no project is open, the copies and voiceovers no
     * project links are deleted ([ProjectRepository.deleteUnlinkedFiles], #361): only then can
     * no undo history bring a link back, and no import be about to place one. A session kept
     * open counts as open, since its unsaved edits may link them. Both happen under the lock
     * [acquire] takes, so a project opened meanwhile waits, and a project closing at the same
     * time can't save its last edits after the links were read. Runs to the end even when its
     * caller's coroutine is cancelled, as a stopped transcription's `finally` is (#416).
     */
    suspend fun release(id: String) {
        withContext(NonCancellable) { releaseNow(id) }
    }

    private suspend fun releaseNow(id: String) {
        mutex.withLock {
            val entry = open[id] ?: return
            entry.users--
            if (entry.users > 0) return
            for ((key, unused) in open.entries.toList()) {
                if (unused.users == 0 && unused.session.close()) open.remove(key)
            }
            if (open.isEmpty()) repository.deleteUnlinkedFiles()
        }
    }

    /**
     * Deletes project [id] ([ProjectRepository.delete]), as Home's Delete does. Its session, if
     * it is open, is dropped first without saving (#402): a session kept open because it couldn't
     * be saved, or one a transcription still holds, would otherwise write the project back.
     */
    suspend fun delete(id: String) {
        mutex.withLock {
            open.remove(id)?.session?.discard()
            repository.delete(id)
        }
    }

    /**
     * Renames project [id], as Home's Rename does. A session kept open because it couldn't be
     * saved, or one a transcription still holds, would otherwise hand back or write back the old
     * name (#407), so an open session gets the new name itself: in its project and in every
     * state of its undo history, with no undo step ([ProjectSession.changeAll]), so neither Undo
     * nor Redo in the editor brings the old name back. Its autosave writes the name, within about
     * a second. On a full phone the new name waits with the session's unsaved edits and is saved
     * with them once there is room. With no session open, the file is renamed
     * ([ProjectRepository.rename]).
     */
    suspend fun rename(id: String, name: String) {
        mutex.withLock {
            val session = open[id]?.session
            if (session != null) {
                session.changeAll { it.copy(name = name) }
            } else {
                repository.rename(id, name)
            }
        }
    }
}
