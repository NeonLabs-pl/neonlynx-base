package tech.idct.clipra.core.model.edit

import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.keepTransitionsOnTheirCuts

/**
 * Undo and redo with unlimited steps per session. Projects are immutable, so each step keeps the
 * project before and after a command: undoing restores the one before (the command's inverse)
 * and redoing the one after.
 */
class EditHistory(initial: Project) {
    var project: Project = initial
        private set

    private val undoStack = ArrayDeque<Project>()
    private val redoStack = ArrayDeque<Project>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    /**
     * Applies [command]; throws [EditRejected] and leaves everything as it was when refused. The
     * transitions then stay on their cuts: they follow their clips or go (#218).
     */
    fun apply(command: EditCommand): Project {
        val next = command.apply(project).keepTransitionsOnTheirCuts(before = project)
        if (next != project) {
            undoStack.addLast(project)
            redoStack.clear()
            project = next
        }
        return project
    }

    fun undo(): Project {
        if (canUndo) {
            redoStack.addLast(project)
            project = undoStack.removeLast()
        }
        return project
    }

    fun redo(): Project {
        if (canRedo) {
            undoStack.addLast(project)
            project = redoStack.removeLast()
        }
        return project
    }

    /**
     * Applies [change] to the current project and to every project kept for undo and redo, as
     * one change from outside the editor, such as the name Home's Rename sets (#407): it adds no
     * step, and no undo or redo can bring the old value back. A step that changed nothing but
     * what [change] sets, such as a [RenameProject] before Home's Rename (#421), has nothing
     * left to undo or redo, so it goes; every other step stays.
     */
    fun changeAll(change: (Project) -> Project): Project {
        project = change(project)
        undoStack.replaceAll { change(it) }
        redoStack.replaceAll { change(it) }
        undoStack.dropStepsToTheSame()
        redoStack.dropStepsToTheSame()
        return project
    }

    /** Each entry is a step to the next one, and the last a step to the current [project]. */
    private fun ArrayDeque<Project>.dropStepsToTheSame() {
        for (i in indices.reversed()) {
            if (this[i] == (getOrNull(i + 1) ?: project)) removeAt(i)
        }
    }
}
