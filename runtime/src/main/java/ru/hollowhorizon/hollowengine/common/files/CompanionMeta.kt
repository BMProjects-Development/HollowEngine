package ru.hollowhorizon.hollowengine.common.files

import net.minecraft.resources.ResourceLocation
import java.io.File
import java.nio.file.Path

/**
 * Naming and path rules for `<asset>.hemeta/` companion directories.
 *
 * A companion folder sits beside its owning asset file on disk (e.g. `door.prefab.hemeta/` beside
 * `door.prefab`, or `hero.gltf.hemeta/` beside `hero.gltf`) and holds metadata (`index.toml`) and
 * companion sub-assets (`.anim`, `.material`, `.post`, etc.) displayed nested under the parent file
 * in the IDE project tree.
 */
object CompanionMeta {
    const val FOLDER_SUFFIX = ".hemeta"
    const val INDEX_FILE = "index.toml"

    fun isCompanionFolderName(name: String): Boolean =
        name.endsWith(FOLDER_SUFFIX, ignoreCase = true) && name.length > FOLDER_SUFFIX.length

    fun parentFileName(companionFolderName: String): String =
        companionFolderName.dropLast(FOLDER_SUFFIX.length)

    fun companionFolderName(fileName: String): String = "$fileName$FOLDER_SUFFIX"

    fun companionFolderPath(assetPath: String): String = "$assetPath$FOLDER_SUFFIX"

    fun indexPath(assetPath: String): String = "$assetPath$FOLDER_SUFFIX/$INDEX_FILE"

    fun subfilePath(assetPath: String, subName: String): String = "$assetPath$FOLDER_SUFFIX/$subName"

    fun indexLocation(assetLocation: ResourceLocation): ResourceLocation =
        assetLocation.withSuffix("$FOLDER_SUFFIX/$INDEX_FILE")

    fun legacyMetadataLocation(assetLocation: ResourceLocation): ResourceLocation =
        assetLocation.withSuffix(FOLDER_SUFFIX)

    fun isCompanionIndexPath(path: String): Boolean =
        path.endsWith("$FOLDER_SUFFIX/$INDEX_FILE", ignoreCase = true)

    fun isInsideCompanionFolder(path: String): Boolean =
        path.contains("$FOLDER_SUFFIX/", ignoreCase = true)

    fun ownerAssetPathOf(path: String): String? {
        val marker = "$FOLDER_SUFFIX/"
        val idx = path.indexOf(marker, ignoreCase = true)
        if (idx <= 0) return null
        return path.substring(0, idx)
    }

    /**
     * Converts a companion reference using `.hemeta/` (e.g. `mod:path/file.ext.hemeta/sub.anim`)
     * to the canonical `#` companion syntax (`mod:path/file.ext#sub.anim`).
     */
    fun toHashReference(reference: String): String {
        val marker = "$FOLDER_SUFFIX/"
        val idx = reference.indexOf(marker, ignoreCase = true)
        if (idx <= 0) return reference
        val owner = reference.substring(0, idx)
        val sub = reference.substring(idx + marker.length)
        if (sub.isEmpty()) return reference
        return "$owner#$sub"
    }

    /**
     * Expands a `#` companion file reference (e.g. `mod:path/file.ext#sub.anim`) into its `.hemeta/`
     * path (`mod:path/file.ext.hemeta/sub.anim`). When [subExtensions] are provided, only fragments
     * ending with one of those extensions match (leaving embedded model clips like `model.gltf#walk`
     * untouched by returning null).
     */
    fun expandHashReference(reference: String, vararg subExtensions: String): String? {
        val hash = reference.indexOf('#')
        if (hash <= 0 || hash >= reference.lastIndex) return null
        val owner = reference.substring(0, hash)
        val sub = reference.substring(hash + 1)
        if (sub.isBlank()) return null
        if (subExtensions.isNotEmpty() && subExtensions.none { sub.endsWith(it, ignoreCase = true) }) {
            return null
        }
        return "$owner$FOLDER_SUFFIX/$sub"
    }

    fun companionFolder(file: File): File = File(file.parentFile, companionFolderName(file.name))

    fun companionFolder(path: Path): Path = path.resolveSibling(companionFolderName(path.fileName.toString()))
}
