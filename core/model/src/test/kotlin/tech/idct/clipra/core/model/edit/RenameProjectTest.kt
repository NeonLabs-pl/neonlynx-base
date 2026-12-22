package tech.idct.clipra.core.model.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import tech.idct.clipra.core.model.Layer
import tech.idct.clipra.core.model.Project

/** The project's name as an edit (#421), as Clipra Desktop makes it. */
class RenameProjectTest {
    private val project = Project(
        id = "p",
        name = "Untitled project",
        layers = listOf(Layer("L1", locked = true), Layer("L2")),
    )

    @Test
    fun onlyTheNameChangesOnLockedLayersToo() {
        val renamed = RenameProject("Lisbon weekend").apply(project)

        assertEquals(project.copy(name = "Lisbon weekend"), renamed)
    }

    @Test
    fun undoBringsTheOldNameBackAndRedoTheNewOne() {
        val history = EditHistory(project)
        history.apply(RenameProject("Lisbon weekend"))

        assertEquals("Lisbon weekend", history.project.name)
        assertEquals("Untitled project", history.undo().name)
        assertEquals("Lisbon weekend", history.redo().name)
    }

    @Test
    fun theSameNameAddsNoUndoStep() {
        val history = EditHistory(project)
        history.apply(RenameProject("Untitled project"))

        assertFalse(history.canUndo)
    }
}
