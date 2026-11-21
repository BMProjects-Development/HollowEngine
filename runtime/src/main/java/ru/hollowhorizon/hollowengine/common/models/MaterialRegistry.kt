package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.Serializable
import net.minecraft.nbt.SnbtPrinterTagVisitor
import net.minecraft.nbt.TagParser
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.scripting.source.SandboxScriptSource
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.jar.JarFile

/**
 * Reusable material definition stored in a `.material` asset or registered programmatically.
 *
 * Referenced by [ResourceLocation] (or name) from [Mesh.material] so multiple meshes and models
 * can share and swap materials without duplicating texture or shader settings.
 */
@Serializable
data class MaterialAsset(
    val source: MaterialSource? = null,
    val texture: String? = null,
    val normal: String? = null,
    val specular: String? = null,
    /** `#rrggbb` or `#aarrggbb` tint color. */
    val color: String? = null,
    val doubleSided: Boolean = false,
    val emissive: Boolean = false,
) {
    fun toMaterialSource(): MaterialSource? {
        if (source != null) return source
        val textureLocation = texture?.let(ResourceLocation::tryParse) ?: return null
        return MaterialSource.Texture(
            texture = textureLocation,
            normal = normal?.let(ResourceLocation::tryParse),
            specular = specular?.let(ResourceLocation::tryParse),
            color = color,
        )
    }

    fun write(output: OutputStream) {
        val tag = NBTFormat.serialize(serializer(), this)
        val text = SnbtPrinterTagVisitor("  ", 0, ArrayList()).visit(tag) + "\n"
        output.write(text.toByteArray(Charsets.UTF_8))
    }

    companion object {
        fun read(input: InputStream): MaterialAsset {
            val text = input.readBytes().decodeToString().removePrefix("\uFEFF")
            if (text.isBlank()) return MaterialAsset()
            val tag = TagParser.parseTag(text)
            return NBTFormat.deserialize(serializer(), tag)
        }
    }
}

/** Provides `.material` assets for a single namespace. */
interface MaterialAssetSource {
    val namespace: String
    fun list(): List<ResourceLocation>
    fun read(id: ResourceLocation): MaterialAsset?
}

/** Reads `*.material` files recursively from a directory on disk. */
open class DirectoryMaterialSource(
    override val namespace: String,
    val directory: File,
) : MaterialAssetSource {
    override fun list(): List<ResourceLocation> {
        if (!directory.isDirectory) return emptyList()
        return directory.walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) }
            .filter { it.isFile && it.name.endsWith(MaterialRegistry.EXTENSION, ignoreCase = true) }
            .mapNotNull { file ->
                val relative = file.relativeTo(directory).invariantSeparatorsPath
                val path = relative.dropLast(MaterialRegistry.EXTENSION.length)
                ResourceLocation.tryBuild(namespace, path)
            }.sortedBy(ResourceLocation::getPath).toList()
    }

    override fun read(id: ResourceLocation): MaterialAsset? {
        if (id.namespace != namespace) return null
        val file = resolveFile(id.path) ?: return null
        if (!file.isFile) return null
        return if (file.length() == 0L) MaterialAsset() else file.inputStream().use(MaterialAsset::read)
    }

    private fun resolveFile(path: String): File? {
        val base = directory.toPath().toAbsolutePath().normalize()
        val resolved = base.resolve("$path${MaterialRegistry.EXTENSION}").normalize()
        if (!resolved.startsWith(base) || resolved == base) return null
        return resolved.toFile()
    }
}

/** The sandbox project's `hollowengine/materials` directory, published under the project's namespace. */
class SandboxMaterialSource(
    root: File = DirectoryManager.HOLLOW_ENGINE.toFile(),
    namespace: String = SandboxScriptSource.readDescriptor(root.resolve(SandboxScriptSource.DESCRIPTOR_PATH)).id,
) : DirectoryMaterialSource(namespace, root.resolve(MaterialRegistry.DIRECTORY))

/** Materials shipped inside an addon jar under `materials/`. */
class AddonMaterialSource(
    override val namespace: String,
    private val archive: File,
) : MaterialAssetSource {
    private val entries: Map<String, String> = readEntries()

    override fun list(): List<ResourceLocation> = entries.keys.sorted().mapNotNull { path ->
        ResourceLocation.tryBuild(namespace, path)
    }

    override fun read(id: ResourceLocation): MaterialAsset? {
        if (id.namespace != namespace) return null
        val entryName = entries[id.path] ?: return null
        return JarFile(archive).use { jar ->
            val entry = jar.getJarEntry(entryName) ?: return@use null
            if (entry.size == 0L) MaterialAsset() else jar.getInputStream(entry).use(MaterialAsset::read)
        }
    }

    private fun readEntries(): Map<String, String> = JarFile(archive).use { jar ->
        val collected = LinkedHashMap<String, String>()
        jar.entries().asSequence().filterNot { it.isDirectory }.forEach { entry ->
            val name = entry.name
            if (!name.startsWith(MaterialRegistry.PREFIX) || !name.endsWith(
                    MaterialRegistry.EXTENSION,
                    ignoreCase = true
                )
            ) {
                return@forEach
            }
            val path = name.removePrefix(MaterialRegistry.PREFIX).dropLast(MaterialRegistry.EXTENSION.length)
            if (ResourceLocation.tryBuild(namespace, path) != null) collected[path] = name
        }
        collected
    }
}

/**
 * Central registry for reusable [MaterialAsset]s loaded from `.material` files or registered by code/addons.
 */
object MaterialRegistry {
    const val DIRECTORY = "materials"
    const val PREFIX = "$DIRECTORY/"
    const val EXTENSION = ".material"

    private val sources = LinkedHashMap<String, MaterialAssetSource>()
    private val registered = LinkedHashMap<ResourceLocation, MaterialAsset>()
    private var sandboxSource: SandboxMaterialSource = SandboxMaterialSource()

    init {
        sources[sandboxSource.namespace] = sandboxSource
    }

    val sandboxNamespace: String get() = sandboxSource.namespace

    fun register(source: MaterialAssetSource) {
        require(source.namespace !in sources) { "Material namespace '${source.namespace}' is already registered" }
        sources[source.namespace] = source
    }

    fun unregister(namespace: String) {
        if (namespace != sandboxSource.namespace) sources.remove(namespace)
    }

    fun register(id: ResourceLocation, asset: MaterialAsset) {
        registered[id] = asset
    }

    fun unregister(id: ResourceLocation) {
        registered.remove(id)
    }

    fun reloadSandbox(source: SandboxMaterialSource = SandboxMaterialSource()) {
        val previous = sandboxSource
        if (sources[previous.namespace] === previous) sources.remove(previous.namespace)
        sandboxSource = source
        sources[source.namespace] = source
    }

    fun parse(raw: String): ResourceLocation? {
        val trimmed = raw.trim().replace('\\', '/').trimStart('/')
        if (trimmed.isEmpty()) return null
        val withoutExtension = if (trimmed.endsWith(EXTENSION, ignoreCase = true)) {
            trimmed.dropLast(EXTENSION.length)
        } else {
            trimmed
        }
        val colon = withoutExtension.indexOf(':')
        if (colon >= 0) {
            val namespace = withoutExtension.substring(0, colon)
            val path = withoutExtension.substring(colon + 1).removePrefix(PREFIX)
            return ResourceLocation.tryBuild(namespace, path)
        }
        return ResourceLocation.tryBuild(sandboxNamespace, withoutExtension.removePrefix(PREFIX))
    }

    fun list(namespace: String? = null): List<ResourceLocation> {
        val activeSources = if (namespace == null) sources.values.toList() else listOfNotNull(sources[namespace])
        val codeIds =
            if (namespace == null) registered.keys.toList() else registered.keys.filter { it.namespace == namespace }
        val fromSources = activeSources.flatMap { source ->
            runCatching { source.list() }.onFailure {
                HollowEngine.LOGGER.error("Failed to list materials of '{}'", source.namespace, it)
            }.getOrDefault(emptyList())
        }
        return (codeIds + fromSources).distinct().sorted()
    }

    fun get(id: ResourceLocation): MaterialAsset? {
        registered[id]?.let { return it }
        return sources[id.namespace]?.let { source ->
            runCatching { source.read(id) }.onFailure { err ->
                HollowEngine.LOGGER.error("Failed to read material '{}'", id, err)
            }.getOrNull()
        }
    }

    fun get(raw: String): MaterialAsset? = parse(raw)?.let(::get)
}
