package tech.idct.clipra.core.model.edit

import tech.idct.clipra.core.model.Project

/**
 * Names the project [name], as the editor's header does (#421) and Clipra Desktop's too. The
 * caller trims the name and refuses an empty one. Locked layers don't matter: no clip changes.
 */
data class RenameProject(val name: String) : EditCommand {
    override fun apply(project: Project): Project = project.copy(name = name)
}
