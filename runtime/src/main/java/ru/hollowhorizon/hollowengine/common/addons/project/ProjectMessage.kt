package ru.hollowhorizon.hollowengine.common.addons.project

import ru.hollowhorizon.hollowengine.generated.Lang

/** Something to tell the user about a project operation: a translation key and what to format it with. */
data class ProjectMessage(val key: String, val args: List<Any> = emptyList()) {
    constructor(key: String, vararg args: Any) : this(key, args.toList())
}

/** Thrown by project operations with a message meant for the user. */
class ProjectException(val messages: List<ProjectMessage>) : RuntimeException(messages.joinToString { it.key }) {
    constructor(message: ProjectMessage) : this(listOf(message))
}

internal object ProjectLang {


    const val EXPORT_NO_COMPILER = Lang.Hollowengine.Gui.Ide.Project.Export.NO_COMPILER
    const val EXPORT_COMPILE_FAILED = Lang.Hollowengine.Gui.Ide.Project.Export.COMPILE_FAILED
    const val EXPORT_ICON_MISSING = Lang.Hollowengine.Gui.Ide.Project.Export.ICON_MISSING
    const val EXPORT_SCENE_FAILED = Lang.Hollowengine.Gui.Ide.Project.Export.SCENE_FAILED
    const val EXPORT_LOADER_API = Lang.Hollowengine.Gui.Ide.Project.Export.LOADER_API
    const val EXPORT_COMPILING = Lang.Hollowengine.Gui.Ide.Project.Export.COMPILING
    const val EXPORT_REMAPPING = Lang.Hollowengine.Gui.Ide.Project.Export.REMAPPING
    const val EXPORT_PACKING = Lang.Hollowengine.Gui.Ide.Project.Export.PACKING

    const val IMPORT_NOT_ADDON = Lang.Hollowengine.Gui.Ide.Project.Import.NOT_ADDON
    const val IMPORT_HAS_CLASSES = Lang.Hollowengine.Gui.Ide.Project.Import.HAS_CLASSES
    const val IMPORT_NO_SOURCES = Lang.Hollowengine.Gui.Ide.Project.Import.NO_SOURCES
    const val IMPORT_UNSAFE_PATH = Lang.Hollowengine.Gui.Ide.Project.Import.UNSAFE_PATH
    const val IMPORT_SCENE_FAILED = Lang.Hollowengine.Gui.Ide.Project.Import.SCENE_FAILED
}
