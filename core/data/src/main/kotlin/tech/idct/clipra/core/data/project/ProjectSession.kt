package tech.idct.clipra.core.data.project

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.edit.EditCommand
import tech.idct.clipra.core.model.edit.EditHistory
import tech.idct.clipra.core.model.edit.EditRejected

/** The open project and whether undo and redo are available, for the editor's buttons. */
data class SessionState(val project: Project, val canUndo: Boolean, val canRedo: Boolean)

/**
 * An open project. Every edit is a command applied through the undo history (#15), and every
 * change, undo and redo included, is autosaved.
 */
class ProjectSession(
    initial: Project,
    scope: CoroutineScope,
    save: suspend (Project) -> Unit,
    nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val history = EditHistory(initial)
    private val autosaver = ProjectAutosaver(scope, save, nowMs)
    private val mutableState =
        MutableStateFlow(SessionState(initial, canUndo = false, canRedo = false))

    val state: StateFlow<SessionState> = mutableState.asStateFlow()

    val project: Project get() = state.value.project

    /**
     * Work that belongs to the open project, such as Follow face's search (#336): a child of the
     * scope the session was given, where one job's failure leaves the others alone. [close]
     * cancels its jobs and waits for them before its last save, so an edit such work makes lands
     * before that save or not at all. The scope itself ends only once that save worked: a
     * session kept open because it couldn't be saved (#402) still takes new work.
     */
    val work: CoroutineScope =
        CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))

    /** Whether edits can't be saved now, as when the phone's storage is full. */
    val saveFailing: StateFlow<Boolean> get() = autosaver.failing

    /** Applies [command]; returns why it was refused, or null when it was applied. */
    fun edit(command: EditCommand): EditRejected? = synchronized(history) {
        try {
            history.apply(command)
        } catch (rejected: EditRejected) {
            return rejected
        }
        publish()
        null
    }

    fun undo() = synchronized(history) {
        history.undo()
        publish()
    }

    fun redo() = synchronized(history) {
        history.redo()
        publish()
    }

    /**
     * Applies [change] to the project and to every state of its undo history, with no undo step
     * ([EditHistory.changeAll]), and autosaves the result. For changes from outside the editor,
     * such as the name Home's Rename sets ([OpenProjects.rename], #407).
     */
    fun changeAll(change: (Project) -> Project) = synchronized(history) {
        history.changeAll(change)
        publish()
    }

    /**
     * Saves any unsaved change now, for example when the app goes to the background. Returns
     * whether everything is saved: false while saves fail, as when the phone's storage is full.
     */
    suspend fun flush(): Boolean = autosaver.flush()

    /**
     * Stops the jobs of the session's [work] and waits for them, then saves what is left and
     * stops autosaving; [OpenProjects] calls it when the last user lets go of the project. In
     * that order an edit the work makes while it ends is in the last save, and none can come
     * after it (#336). Returns whether that save worked. When it didn't, nothing is stopped but
     * those jobs: the session keeps its edits and undo history, autosave tries again every 5 s,
     * and [work] takes new jobs, so the session can be used again or closed later (#402).
     */
    suspend fun close(): Boolean {
        val running = work.coroutineContext.job
        running.children.toList().forEach { it.cancelAndJoin() }
        if (!autosaver.close()) return false
        running.cancelAndJoin()
        return true
    }

    /**
     * Stops the session without saving, for a project that was deleted (#402): nothing of it is
     * written again, whoever still holds the session.
     */
    suspend fun discard() {
        work.coroutineContext.job.cancel()
        autosaver.discard()
    }

    private fun publish() {
        val next = SessionState(history.project, history.canUndo, history.canRedo)
        if (next.project != mutableState.value.project) autosaver.submit(next.project)
        mutableState.value = next
    }
}
