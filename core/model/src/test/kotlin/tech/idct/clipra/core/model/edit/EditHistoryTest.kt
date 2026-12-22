package tech.idct.clipra.core.model.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.idct.clipra.core.model.Layer
import tech.idct.clipra.core.model.Project

/**
 * A change from outside the editor, as Home's Rename of an open project (#407): it reaches the
 * current project and every project kept for undo and redo, and adds no step. It drops only the
 * steps it leaves with nothing to undo or redo (#421).
 */
class EditHistoryTest {
    private val start = Project(id = "p", name = "Lisbon weekend")

    private fun addLayer(id: String) = EditCommand { it.copy(layers = it.layers + Layer(id)) }

    private fun Project.layerIds() = layers.map { it.id }

    @Test
    fun aChangeToAllReachesTheCurrentUndoAndRedoStatesAndAddsNoStep() {
        val history = EditHistory(start)
        history.apply(addLayer("L2"))
        history.apply(addLayer("L3"))
        history.apply(addLayer("L4"))
        history.undo()

        val changed = history.changeAll { it.copy(name = "Porto trip") }

        assertSame(history.project, changed)
        assertEquals("Porto trip", changed.name)
        assertEquals(listOf("L1", "L2", "L3"), changed.layerIds())
        assertTrue(history.canUndo)
        assertTrue(history.canRedo)

        // One step to redo, three to undo, each with the new name.
        val redone = history.redo()
        assertEquals("Porto trip", redone.name)
        assertEquals(listOf("L1", "L2", "L3", "L4"), redone.layerIds())
        assertFalse(history.canRedo)
        val undone = List(3) { history.undo() }
        assertEquals(List(3) { "Porto trip" }, undone.map { it.name })
        assertEquals(
            listOf(listOf("L1", "L2", "L3"), listOf("L1", "L2"), listOf("L1")),
            undone.map { it.layerIds() },
        )
        assertFalse(history.canUndo)
        assertEquals(start.copy(name = "Porto trip"), history.project)
    }

    @Test
    fun aChangeToAllOfAFreshHistoryLeavesNothingToUndo() {
        val history = EditHistory(start)

        history.changeAll { it.copy(name = "Porto trip") }

        assertEquals("Porto trip", history.project.name)
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)
    }

    /** Home's Rename after renames in the editor: Undo and Redo never stop at a step that does
     * nothing, and every other edit is still there. */
    @Test
    fun stepsThatOnlyRenamedGoWithAChangeOfTheName() {
        val history = EditHistory(start)
        history.apply(RenameProject("Lisbon"))
        history.apply(addLayer("L2"))
        history.apply(RenameProject("Lisbon, day one"))
        history.apply(RenameProject("Lisbon, day two"))
        history.apply(addLayer("L3"))
        history.apply(RenameProject("Lisbon, day three"))
        // Two steps to redo: L3, and the last rename.
        history.undo()
        history.undo()

        history.changeAll { it.copy(name = "Porto trip") }

        assertEquals(listOf("L1", "L2"), history.project.layerIds())
        assertEquals(listOf("L1", "L2", "L3"), history.redo().layerIds())
        assertFalse(history.canRedo)
        assertEquals(listOf("L1", "L2"), history.undo().layerIds())
        assertEquals(listOf("L1"), history.undo().layerIds())
        assertFalse(history.canUndo)
        assertEquals("Porto trip", history.project.name)
    }
}
