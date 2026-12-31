package ru.hollowhorizon.hollowengine.client.ui.ide

import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import java.io.File
import java.nio.file.Files

internal fun projectFiles(root: File = DirectoryManager.HOLLOW_ENGINE.toFile()): Sequence<File> =
    root.walkTopDown()
        .onEnter { it.name != ".git" && it.name != "cache" && !Files.isSymbolicLink(it.toPath()) }
        .filter { it.isFile }
