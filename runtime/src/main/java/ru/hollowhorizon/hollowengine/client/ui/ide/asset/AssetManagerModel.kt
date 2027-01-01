package ru.hollowhorizon.hollowengine.client.ui.ide.asset

import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.resources.ResourceManager
import ru.hollowhorizon.hollowengine.common.data.HOLLOW_ENGINE_FOLDER_PACK_ID
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.utils.PackResourceEntry
import ru.hollowhorizon.hollowengine.common.utils.listPackResources
import java.nio.file.Files
import java.nio.file.Path

internal enum class AssetResourceScope(
    val packType: PackType,
    val directory: String,
    val labelKey: String,
) {
    CLIENT(PackType.CLIENT_RESOURCES, "assets", AssetManagerLang.CLIENT_RESOURCES),
    SERVER(PackType.SERVER_DATA, "data", AssetManagerLang.SERVER_RESOURCES),
}

internal enum class AssetResourceState {
    UNTOUCHED,
    PROJECT,
    OVERRIDDEN,
    HIDDEN,
}

internal data class AssetFile(
    val location: ResourceLocation,
    val sourcePackId: String,
    val state: AssetResourceState = AssetResourceState.UNTOUCHED,
    val lowerPackIds: List<String> = emptyList(),
) {
    val name: String get() = location.path.substringAfterLast('/')
    val directoryPath: String get() = location.path.substringBeforeLast('/', "")

    fun projectPath(scope: AssetResourceScope): String =
        "${scope.directory}/${location.namespace}/${location.path}"
}

internal data class AssetDirectory(
    val namespace: String,
    val path: String,
) {
    val key: String get() = "$namespace:$path"
    val name: String get() = path.substringAfterLast('/').ifEmpty { namespace }
}

internal sealed interface AssetEntry {
    val name: String

    data class Directory(val directory: AssetDirectory) : AssetEntry {
        override val name: String get() = directory.name
    }

    data class File(val file: AssetFile) : AssetEntry {
        override val name: String get() = file.name
    }
}

internal class AssetIndex(
    files: Collection<AssetFile>,
    explicitDirectories: Collection<AssetDirectory> = emptyList(),
) {
    private val childDirectories: Map<String, List<AssetDirectory>>
    private val filesByDirectory: Map<String, List<AssetFile>>

    val files: List<AssetFile> = files.sortedWith(
        compareBy<AssetFile>({ it.location.namespace }, { it.location.path }),
    )
    val rootDirectories: List<AssetDirectory>

    init {
        val directories = linkedSetOf<AssetDirectory>()
        explicitDirectories.forEach { directory ->
            directory.ancestors().forEach(directories::add)
        }
        this.files.forEach { file ->
            AssetDirectory(file.location.namespace, file.directoryPath).ancestors().forEach(directories::add)
        }

        rootDirectories = directories.filter { it.path.isEmpty() }.sortedBy { it.namespace }
        childDirectories = directories.filter { it.path.isNotEmpty() }
            .groupBy { directory -> AssetDirectory(directory.namespace, directory.path.substringBeforeLast('/', "")).key }
            .mapValues { (_, children) -> children.sortedBy { it.name.lowercase() } }
        filesByDirectory = this.files.groupBy { file -> AssetDirectory(file.location.namespace, file.directoryPath).key }
            .mapValues { (_, children) -> children.sortedBy { it.name.lowercase() } }
    }

    fun hasSubfolders(directory: AssetDirectory) = directory.key in childDirectories

    fun children(directory: AssetDirectory): List<AssetEntry> = buildList {
        childDirectories[directory.key].orEmpty().forEach { add(AssetEntry.Directory(it)) }
        filesByDirectory[directory.key].orEmpty().forEach { add(AssetEntry.File(it)) }
    }

    companion object {
        val Empty = AssetIndex(emptyList())

        fun load(resourceManager: ResourceManager, scope: AssetResourceScope): AssetIndex = AssetIndex(
            resourceManager.listPackResources(scope.packType).map { resource ->
                AssetFile(
                    location = resource.location,
                    sourcePackId = resource.sourcePackId,
                    state = resource.localState(scope),
                    lowerPackIds = resource.lowerPackIds,
                )
            },
        )
    }
}

internal fun PackResourceEntry.localState(
    scope: AssetResourceScope,
    root: Path = DirectoryManager.HOLLOW_ENGINE,
): AssetResourceState {
    if (sourcePackId != HOLLOW_ENGINE_FOLDER_PACK_ID) return AssetResourceState.UNTOUCHED
    val path = root.resolve(scope.directory)
        .resolve(location.namespace)
        .resolve(location.path)
    val size = runCatching { Files.size(path) }.getOrNull() ?: return AssetResourceState.UNTOUCHED
    return when {
        lowerPackIds.isEmpty() -> AssetResourceState.PROJECT
        size == 0L -> AssetResourceState.HIDDEN
        else -> AssetResourceState.OVERRIDDEN
    }
}

internal fun AssetDirectory.ancestors(): Sequence<AssetDirectory> = sequence {
    var current = path
    while (true) {
        yield(AssetDirectory(namespace, current))
        if (current.isEmpty()) break
        current = current.substringBeforeLast('/', "")
    }
}
