package ru.hollowhorizon.hollowengine.common.files

import net.minecraft.resources.ResourceLocation
import java.io.File
import java.nio.file.Path

/**
 * Naming and path rules for `<asset>.hemeta/` companion directories.
 *
 * A companion folder sits beside its owning asset file on disk (e.g. `door.prefab.hemeta/` beside
 * `door.prefab`, or `hero.gltf.hemeta/` beside `hero.gltf`) and holds metadata (`index.toml`) and
 * companion sub-assets (`.anim`, `.material`, `.pbr`, etc.) displayed nested under the parent file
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

    fun companionFolder(file: File): File = File(file.parentFile, companionFolderName(file.name))

    fun companionFolder(path: Path): Path = path.resolveSibling(companionFolderName(path.fileName.toString()))
}
