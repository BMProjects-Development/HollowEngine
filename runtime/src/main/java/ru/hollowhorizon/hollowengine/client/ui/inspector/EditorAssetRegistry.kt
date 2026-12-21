package ru.hollowhorizon.hollowengine.client.ui.inspector

import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import java.nio.file.Files
import java.nio.file.Path

/**
 * Default project folder where new assets of an [EditorAssetType] are created when no owning companion asset is active.
 */
sealed interface AssetCreationLocation {
    data class SandboxAssets(val folder: String) : AssetCreationLocation
    data class ProjectFolder(val prefix: String) : AssetCreationLocation
}

/**
 * Context passed to [EditorAssetType.createBytes] and [EditorAssetType.onCreated] when creating an asset from the inspector.
 */
data class AssetCreateContext(
    val ownerAssetPath: String?,
    val ownerReference: String?,
    val targetPath: String,
    val reference: String,
)

/**
 * Read-only virtual IDE document payload resolved from an in-memory or resource-pack asset reference.
 */
class VirtualAssetContent(
    val virtualPath: String,
    val fileTypeId: String,
    val bytes: ByteArray,
)

internal fun normalizeAssetExtension(extension: String): String = extension.trim().trimStart('.').lowercase()

/**
 * Declarative descriptor for an asset kind handled by the IDE inspector, quick-open/create actions,
 * completion/picker discovery, companion folders, and save-time cache reloads.
 */
interface EditorAssetType {
    val id: String
    val extensions: List<String>

    val supportsCompanionDir: Boolean get() = false
    val preferCompanionOfOwner: Boolean get() = false
    val supportsVirtualResourceOpen: Boolean get() = false
    val implicitSuffix: String? get() = null
    val resourceRoots: List<String> get() = emptyList()
    val scanLocalProject: Boolean get() = false
    val defaultFileName: String? get() = null
    val creationLocation: AssetCreationLocation? get() = null

    val primaryExtension: String get() = normalizeAssetExtension(extensions.first())
    val canCreate: Boolean get() = defaultFileName != null && creationLocation != null

    fun matchesExtension(extension: String): Boolean {
        val clean = normalizeAssetExtension(extension)
        return clean.isNotEmpty() && extensions.any { normalizeAssetExtension(it) == clean }
    }

    fun matchesPath(path: String): Boolean {
        val clean = path.trim().lowercase()
        return extensions.any { ext -> clean.endsWith(".${normalizeAssetExtension(ext)}") }
    }

    fun listCandidates(): Collection<String> = emptyList()

    fun createBytes(context: AssetCreateContext): ByteArray? = null

    fun onCreated(context: AssetCreateContext, bytes: ByteArray) = Unit

    fun onLocalSaved(projectPath: String, reference: String?) = Unit

    fun onLocalRemoved(projectPath: String, reference: String?) = Unit

    fun resolveVirtual(location: ResourceLocation): VirtualAssetContent? = null

    fun toReference(projectPath: String): String? = null

    fun toLocalPaths(location: ResourceLocation): List<String> = emptyList()
}

/**
 * Convenience [EditorAssetType] for read-only pack assets (textures, sounds, videos, etc.).
 */
open class SimpleEditorAssetType(
    override val id: String,
    extensions: Collection<String>,
    override val resourceRoots: List<String> = emptyList(),
    override val supportsVirtualResourceOpen: Boolean = false,
) : EditorAssetType {
    override val extensions: List<String> = extensions
        .map(::normalizeAssetExtension)
        .filter(String::isNotEmpty)
        .distinct()
        .sortedByDescending(String::length)
}

/**
 * Central client-side registry of [EditorAssetType] descriptors. Registering a new asset type here automatically enables
 * candidate listing, `@EditorAsset` creation/opening, companion resolution, and save-time cache invalidation.
 */
object EditorAssetRegistry {
    private val entries = LinkedHashMap<String, EditorAssetType>()

    init {
        registerBuiltinEditorAssetTypes()
    }

    fun register(type: EditorAssetType) = register(type.id, type)

    fun register(registrationId: String, type: EditorAssetType) {
        require(registrationId.isNotBlank()) { "Editor asset registration ID cannot be blank" }
        require(type.id.isNotBlank()) { "Editor asset type ID cannot be blank" }
        require(type.extensions.any { normalizeAssetExtension(it).isNotEmpty() }) {
            "Editor asset type '${type.id}' must declare at least one extension"
        }
        require(registrationId !in entries) { "Editor asset type '$registrationId' is already registered" }
        entries[registrationId] = type
    }

    fun unregister(registrationId: String): EditorAssetType? = entries.remove(registrationId)

    fun find(registrationId: String): EditorAssetType? = entries[registrationId]

    fun extensionsOf(registrationId: String): List<String> = find(registrationId)?.extensions.orEmpty()

    fun dotExtensionsOf(registrationId: String): List<String> = extensionsOf(registrationId).map { ".$it" }

    fun matchesType(registrationId: String, path: String): Boolean = find(registrationId)?.matchesPath(path) == true

    fun findByExtension(extension: String): EditorAssetType? =
        entries.values.firstOrNull { it.matchesExtension(extension) }

    fun findByPath(path: String): EditorAssetType? {
        val normalized = path.replace('\\', '/').trimStart('/').lowercase()
        return entries.values
            .filter { it.matchesPath(normalized) }
            .maxByOrNull { type ->
                type.extensions
                    .map(::normalizeAssetExtension)
                    .filter { normalized.endsWith(".$it") }
                    .maxOfOrNull(String::length) ?: 0
            }
    }

    fun findCreatable(extensions: Collection<String>): EditorAssetType? {
        for (raw in extensions) {
            val type = entries.values.firstOrNull { it.canCreate && it.matchesExtension(raw) }
            if (type != null) return type
        }
        return null
    }

    fun supportsCompanionDir(path: String): Boolean = findByPath(path)?.supportsCompanionDir == true

    fun supportsVirtualResourceOpen(path: String): Boolean = findByPath(path)?.supportsVirtualResourceOpen == true

    fun pathToReference(projectPath: String): String? {
        val normalized = projectPath.replace('\\', '/').trimStart('/')
        if (normalized.isEmpty()) return null
        findByPath(normalized)?.toReference(normalized)?.let { return it }
        return when {
            normalized.startsWith("assets/") -> {
                val withoutAssets = normalized.removePrefix("assets/")
                val namespace = withoutAssets.substringBefore('/', "")
                val path = withoutAssets.substringAfter('/', "")
                if (namespace.isNotEmpty() && path.isNotEmpty()) "$namespace:$path" else null
            }

            normalized.startsWith(ScenePrefabs.PREFIX) -> ResourceLocation.tryBuild(
                ScenePrefabs.sandboxNamespace,
                normalized,
            )?.toString()

            else -> null
        }
    }

    fun nextAvailablePath(
        type: EditorAssetType,
        ownerAssetPath: String?,
        rootDir: Path = DirectoryManager.HOLLOW_ENGINE,
    ): String {
        val baseName = requireNotNull(type.defaultFileName) { "Asset type '${type.id}' has no defaultFileName" }
        val ext = type.primaryExtension
        val owner = ownerAssetPath?.takeIf(::supportsCompanionDir)
        var index = 1
        while (true) {
            val stem = if (index == 1) baseName else "${baseName}_$index"
            val candidate = when {
                type.preferCompanionOfOwner && owner != null -> CompanionMeta.subfilePath(owner, "$stem.$ext")
                else -> when (val loc = requireNotNull(type.creationLocation)) {
                    is AssetCreationLocation.ProjectFolder -> "${loc.prefix}$stem.$ext"
                    is AssetCreationLocation.SandboxAssets -> "assets/${ScenePrefabs.sandboxNamespace}/${loc.folder}/$stem.$ext"
                }
            }
            if (!Files.exists(rootDir.resolve(candidate))) return candidate
            index++
        }
    }

    fun resourceLocationCandidates(location: ResourceLocation): List<ResourceLocation> =
        if ('.' in location.path) listOf(location) else listOf(location) + implicitSuffixes().map { location.withSuffix(it) }

    fun expandCompanionReference(raw: String): String? {
        val hash = raw.indexOf('#')
        if (hash <= 0 || hash >= raw.lastIndex) return null
        val sub = raw.substring(hash + 1)
        if (findByPath(sub) == null) return null
        return CompanionMeta.expandHashReference(raw)
    }

    fun resolveLocalProjectFile(raw: String, rootDir: Path = DirectoryManager.HOLLOW_ENGINE): String? {
        val expanded = expandCompanionReference(raw) ?: raw
        val direct = expanded.replace('\\', '/').trimStart('/')
        if (direct.isNotEmpty() && ':' !in direct) {
            val resolved = runCatching { rootDir.resolve(direct) }.getOrNull()
            if (resolved != null && Files.isRegularFile(resolved)) return direct
        }

        val location = ResourceLocation.tryParse(expanded) ?: return null
        val candidates = ArrayList<String>(8)
        for (type in entries.values) {
            candidates.addAll(type.toLocalPaths(location))
        }
        val suffixes = if ('.' in location.path) listOf("") else listOf("") + implicitSuffixes()
        if (location.path.startsWith(ScenePrefabs.PREFIX)) {
            suffixes.forEach { candidates += "${location.path}$it" }
        }
        suffixes.forEach { candidates += "assets/${location.namespace}/${location.path}$it" }
        return candidates.firstOrNull { candidate ->
            runCatching { Files.isRegularFile(rootDir.resolve(candidate)) }.getOrDefault(false)
        }
    }

    /**
     * Resolves any asset reference (local project file, `#` companion sub-asset, or `<owner>#<virtualSubfile>`)
     * into a project-relative path that [ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOverlay.openPath] can open.
     */
    fun resolveIdePath(
        reference: String,
        ownerReference: String = "",
        virtualSuffix: String = "",
        rootDir: Path = DirectoryManager.HOLLOW_ENGINE,
    ): String? {
        val trimmed = reference.trim()
        if (trimmed.isEmpty()) return null
        resolveLocalProjectFile(trimmed, rootDir)?.let { return it }
        if ('#' in trimmed && expandCompanionReference(trimmed) == null) {
            val ownerId = trimmed.substringBefore('#')
            val sub = trimmed.substringAfter('#')
            val ownerPath = resolveLocalProjectFile(ownerId, rootDir) ?: return null
            val normalizedSub = if (virtualSuffix.isNotEmpty() && !sub.endsWith(virtualSuffix, ignoreCase = true)) {
                "$sub$virtualSuffix"
            } else sub
            return "$ownerPath#$normalizedSub"
        }
        if (':' !in trimmed && '/' !in trimmed && ownerReference.isNotBlank()) {
            val ownerPath = resolveLocalProjectFile(ownerReference, rootDir) ?: return null
            val normalizedSub = if (virtualSuffix.isNotEmpty() && !trimmed.endsWith(virtualSuffix, ignoreCase = true)) {
                "$trimmed$virtualSuffix"
            } else trimmed
            return "$ownerPath#$normalizedSub"
        }
        return null
    }

    fun resolveVirtual(location: ResourceLocation): VirtualAssetContent? {
        for (candidate in resourceLocationCandidates(location)) {
            for (type in entries.values) {
                type.resolveVirtual(candidate)?.let { return it }
            }
        }
        return null
    }

    fun listCandidates(extension: String, rootDir: Path = DirectoryManager.HOLLOW_ENGINE): List<String> {
        val clean = normalizeAssetExtension(extension)
        if (clean.isEmpty()) return emptyList()
        val type = findByExtension(clean)
        val out = LinkedHashSet<String>()
        type?.listCandidates()?.let(out::addAll)

        val roots = if (type != null) type.resourceRoots else listOf("models")
        if (roots.isNotEmpty()) {
            val manager = runCatching { Minecraft.getInstance()?.resourceManager }.getOrNull()
            if (manager != null) {
                roots.forEach { root ->
                    runCatching {
                        manager.listResources(root) { it.path.lowercase().endsWith(".$clean") }.keys
                    }.getOrDefault(emptySet()).forEach { out.add(it.toString()) }
                }
            }
        }

        if (type?.scanLocalProject == true) {
            collectLocalFiles(rootDir, rootDir.resolve("assets"), clean, out)
            collectLocalFiles(rootDir, rootDir.resolve("prefabs"), clean, out)
        }

        return out.sorted()
    }

    fun onLocalFileSaved(path: String): Boolean {
        val type = findByPath(path) ?: return false
        type.onLocalSaved(path, pathToReference(path))
        return true
    }

    fun onLocalFileRemoved(path: String) {
        findByPath(path)?.onLocalRemoved(path, pathToReference(path))
    }

    private fun implicitSuffixes(): List<String> =
        entries.values.mapNotNull { it.implicitSuffix?.takeIf(String::isNotBlank) }.distinct()

    private fun collectLocalFiles(
        rootDir: Path,
        dir: Path,
        extension: String,
        out: MutableSet<String>,
    ) {
        if (!Files.isDirectory(dir)) return
        val suffix = ".$extension"
        runCatching {
            Files.walk(dir).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().lowercase().endsWith(suffix) }
                    .forEach { file ->
                        val rel = rootDir.relativize(file).toString().replace('\\', '/')
                        val ref = pathToReference(rel)
                        if (ref != null && (ResourceLocation.tryParse(ref) != null ||
                                CompanionMeta.expandHashReference(ref)?.let(ResourceLocation::tryParse) != null)
                        ) out.add(ref)
                    }
            }
        }
    }
}
