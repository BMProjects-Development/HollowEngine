package ru.hollowhorizon.hollowengine.client.ui.ide

import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.fromReadablePath
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.toReadablePath
import java.io.File
import java.io.IOException
import java.nio.file.*
import java.nio.file.attribute.BasicFileAttributes

internal fun targetDirectory(path: String): File {
    val file = path.fromReadablePath()
    return if (file.isDirectory || path.isBlank()) file else file.parentFile
}

/** Whether a file is a copy the engine unpacked out of an addon rather than something authored here. */
internal fun File.isExtractedScript(): Boolean {
    val path = toPath().toAbsolutePath().normalize()
    return sequenceOf(
        DirectoryManager.SCRIPT_SOURCE_CACHE,
        DirectoryManager.SCRIPT_BUNDLE_CACHE,
    ).any { root -> path.startsWith(root.toPath().toAbsolutePath().normalize()) }
}

internal fun String.toPathInsideRoot(): Path? =
    fromReadablePath().toPath().normalizeInsideRoot()

internal fun Path.normalizeInsideRoot(): Path? {
    val root = DirectoryManager.HOLLOW_ENGINE.toAbsolutePath().normalize()
    val normalized = toAbsolutePath().normalize()
    return normalized.takeIf { it.isSameOrNestedIn(root) }
}

internal fun List<Path>.withoutNestedChildren(): List<Path> {
    val sorted = map { it.toAbsolutePath().normalize() }.distinct().sortedBy { it.nameCount }
    val result = mutableListOf<Path>()
    for (path in sorted) {
        if (result.none { parent -> path != parent && path.isSameOrNestedIn(parent) }) result.add(path)
    }
    return result
}

internal fun Path.deleteTree() {
    if (!Files.exists(this, LinkOption.NOFOLLOW_LINKS)) return
    Files.walkFileTree(this, object : SimpleFileVisitor<Path>() {
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            runCatching { Files.deleteIfExists(file) }.onFailure { error ->
                HollowEngine.LOGGER.info("Error while deleting {}: ", file.toReadablePath(), error)
            }
            return FileVisitResult.CONTINUE
        }

        override fun postVisitDirectory(dir: Path, exception: IOException?): FileVisitResult {
            runCatching { Files.deleteIfExists(dir) }.onFailure { error ->
                HollowEngine.LOGGER.info("Error while deleting {}: ", dir.toReadablePath(), error)
            }
            return FileVisitResult.CONTINUE
        }
    })
}

internal fun Path.swallowedBy(source: Path): Boolean =
    toAbsolutePath().normalize().isSameOrNestedIn(source.toAbsolutePath().normalize())

private fun Path.isSameOrNestedIn(parent: Path): Boolean =
    toAbsolutePath().normalize().startsWith(parent.toAbsolutePath().normalize())

internal fun Path.toReadablePathInsideRoot(): String {
    val root = DirectoryManager.HOLLOW_ENGINE.toAbsolutePath().normalize()
    val normalized = toAbsolutePath().normalize()
    return root.relativize(normalized).toString().replace('\\', '/')
}

internal fun uniqueDestination(
    targetDir: Path,
    fileName: String,
    isReserved: (Path) -> Boolean = { false },
): Path {
    var candidate = targetDir.resolve(fileName)
    if (!Files.exists(candidate) && !isReserved(candidate)) return candidate
    val extensionStart = fileName.lastIndexOf('.').takeIf { it > 0 }
    val baseName = extensionStart?.let { fileName.substring(0, it) } ?: fileName
    val extension = extensionStart?.let { fileName.substring(it) }.orEmpty()
    var index = 1
    while (Files.exists(candidate) || isReserved(candidate)) {
        candidate = targetDir.resolve("$baseName copy${if (index == 1) "" else " $index"}$extension")
        index++
    }
    return candidate
}

internal fun Path.copyDirectory(target: Path) {
    Files.walk(this).use { stream ->
        stream.forEach { source ->
            val destination = target.resolve(relativize(source).toString())
            if (Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectories(destination)
            } else {
                Files.createDirectories(destination.parent)
                Files.copy(source, destination, StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS)
            }
        }
    }
}
