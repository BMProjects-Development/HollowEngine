package ru.hollowhorizon.hollowengine.common.files

import ru.hollowhorizon.hollowengine.common.events.Event
import ru.hollowhorizon.hollowengine.common.events.factory.EventHandler
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Fires on the writing thread after the editor has checked the previous revision. */
class ProjectFileReplacement(val target: Path, val previous: ByteArray) : Event {
    companion object : EventHandler<ProjectFileReplacement>()
}

/** Write beside the destination so readers see a complete version of the file. */
fun writeProjectFile(target: Path, bytes: ByteArray, previous: ByteArray? = null) {
    val temporary = Files.createTempFile(target.parent, ".hollowengine-", ".tmp")
    try {
        Files.write(temporary, bytes)
        if (previous != null) ProjectFileReplacement.post(ProjectFileReplacement(target, previous))
        try {
            Files.move(temporary, target, ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary, target, REPLACE_EXISTING)
        }
    } finally {
        Files.deleteIfExists(temporary)
    }
}
