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
 * current project and every project kept for undo and redo, and adds or drops no step.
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
}
