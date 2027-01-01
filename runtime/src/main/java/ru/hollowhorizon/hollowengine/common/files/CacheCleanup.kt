package ru.hollowhorizon.hollowengine.common.files

import ru.hollowhorizon.hollowengine.HollowEngine
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.FileVisitResult.CONTINUE
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Removes cache, that no longer needs.
 */
object CacheCleanup {
    /** Deletes every child of [directory] whose name is not in [live]. */
    fun retain(directory: File, live: Set<String>) {
        if (!directory.isDirectoryWithoutLinks()) return
        report(directory, directory.listFiles().orEmpty().filter { it.name !in live }.total(::delete))
    }

    fun retainNested(directory: File, live: Set<String>) {
        if (!directory.isDirectoryWithoutLinks()) return
        val freed = directory.listFiles { child -> child.isDirectoryWithoutLinks() }.orEmpty().toList().total { child ->
            child.listFiles().orEmpty().filter { it.name !in live }.total(::delete)
                .also { if (child.list()?.isEmpty() == true) child.delete() }
        }
        report(directory, freed)
    }

    /** Deletes [file] with everything inside, without descending into symbolic links. */
    fun delete(file: File): Freed {
        val freed = sweep(file, deleteRoot = true) { true }
        if (Files.exists(file.toPath(), NOFOLLOW_LINKS)) HollowEngine.LOGGER.debug(
            "Could not remove the stale cache entry '{}'; it is still in use",
            file
        )
        return freed
    }

    /** Removes selected regular files and empty subdirectories, leaving linked entries untouched. */
    internal fun prune(directory: File, remove: (File) -> Boolean): Freed =
        if (directory.isDirectoryWithoutLinks()) sweep(directory, deleteRoot = false, remove = remove) else Freed()

    private fun File.isDirectoryWithoutLinks() = Files.isDirectory(toPath(), NOFOLLOW_LINKS)

    private fun sweep(root: File, deleteRoot: Boolean, remove: (File) -> Boolean): Freed {
        val path = root.toPath()
        var files = 0
        var bytes = 0L
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                val entry = file.toFile()
                if (attrs.isRegularFile) {
                    if (remove(entry) && entry.delete()) {
                        files++
                        bytes += attrs.size()
                    }
                } else if (deleteRoot) entry.delete()
                return CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException) = CONTINUE

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (deleteRoot || dir != path) dir.toFile().delete()
                return CONTINUE
            }
        })
        return Freed(files, bytes)
    }

    /** Logs what a sweep of [directory] freed, if anything. */
    fun report(directory: File, freed: Freed) {
        if (freed.files == 0) return
        HollowEngine.LOGGER.info(
            "Removed {} stale files ({} MB) from {}",
            freed.files,
            "%.1f".format(freed.bytes / (1024.0 * 1024.0)),
            directory,
        )
    }

    data class Freed(val files: Int = 0, val bytes: Long = 0) {
        operator fun plus(other: Freed) = Freed(files + other.files, bytes + other.bytes)
    }

    private inline fun <T> List<T>.total(selector: (T) -> Freed): Freed =
        fold(Freed()) { sum, item -> sum + selector(item) }
}
