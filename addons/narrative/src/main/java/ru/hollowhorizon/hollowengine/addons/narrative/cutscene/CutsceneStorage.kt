package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.NbtIo
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.migration.CutsceneMigrations
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import ru.hollowhorizon.hollowengine.common.files.ProjectFileReplacement
import ru.hollowhorizon.hollowengine.common.files.writeProjectFile
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.nbt.save
import ru.hollowhorizon.hollowengine.common.utils.serialization.serialize
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW

internal data class CutsceneResource(
    val location: ResourceLocation,
    val asset: CutsceneAsset,
    val revision: String,
)

object CutsceneStorage {
    const val DEFAULT_FOLDER = "cutscenes"
    const val EXTENSION = "cut"
    const val DOT_EXTENSION = ".$EXTENSION"
    const val VERSION = 5

    fun defaultDirectory(): String =
        "assets/${ScriptRegistry.projectNamespace ?: ScriptRegistry.ENGINE_NAMESPACE}/$DEFAULT_FOLDER"

    fun isCutsceneLocation(location: ResourceLocation): Boolean =
        location.path.endsWith(DOT_EXTENSION, ignoreCase = true) &&
            !CompanionMeta.isInsideCompanionFolder(location.path)

    /** Parses a canonical cutscene [ResourceLocation] such as `mymod:cutscenes/intro.cut`. */
    fun parse(raw: String): ResourceLocation? {
        val trimmed = raw.trim().replace('\\', '/').trimStart('/')
        if (trimmed.isEmpty() || ':' !in trimmed) return null
        val location = ResourceLocation.tryParse(trimmed) ?: return null
        return location.takeIf(::isCutsceneLocation)
    }

    /** Converts a project path such as `assets/mymod/cutscenes/intro.cut` into its [ResourceLocation]. */
    fun locationOfProjectPath(projectPath: String): ResourceLocation? =
        EngineAssets.locationOfProjectPath(projectPath)?.takeIf(::isCutsceneLocation)

    fun save(id: String, data: CutsceneAsset): File =
        save(requireNotNull(parse(id)) { "Invalid cutscene location: $id" }, data)

    fun save(location: ResourceLocation, data: CutsceneAsset): File {
        require(isCutsceneLocation(location)) { "Invalid cutscene location: $location" }
        val target = requireNotNull(EngineAssets.localFile(location)) { "Cutscene path escapes assets/: $location" }
        val file = target.toFile()
        file.parentFile?.mkdirs()

        val bytes = encode(data)
        if (file.exists()) preserveOriginal(target, file.readBytes())
        writeProjectFile(target, bytes)
        return file
    }

    @SubscribeEvent
    fun beforeSave(event: ProjectFileReplacement) {
        val target = event.target
        if (!target.fileName.toString().endsWith(DOT_EXTENSION, ignoreCase = true)) return
        if (target.startsWith(EngineAssets.projectAssetsRoot)) preserveOriginal(target, event.previous)
    }

    internal fun preserveOriginal(target: Path, previous: ByteArray) {
        if (previous.isEmpty()) return
        val version = DataInputStream(previous.inputStream()).use { NbtIo.read(it).getInt("version") }
        if (version == VERSION) return
        check(version in 1..CutsceneMigrations.LEGACY_VERSION) { "Unsupported cutscene version $version: $target" }
        val base = "${target.fileName}.v$version"
        var backup = target.resolveSibling("$base.bak")
        var suffix = 1
        while (Files.exists(backup)) {
            if (Files.readAllBytes(backup).contentEquals(previous)) return
            backup = target.resolveSibling("$base.${suffix++}.bak")
        }
        Files.write(backup, previous, CREATE_NEW)
    }

    fun encode(cutscene: CutsceneAsset): ByteArray {
        val tag = CompoundTag()
        tag.putInt("version", VERSION)
        tag.put("data", NBTFormat.serialize(cutscene))
        return ByteArrayOutputStream().also { tag.save(it) }.toByteArray()
    }

    fun load(id: String, side: LogicalSide = LogicalSide.SERVER): CutsceneAsset {
        val location = requireNotNull(parse(id)) { "Invalid cutscene location: $id" }
        return load(location, side)
    }

    fun load(location: ResourceLocation, side: LogicalSide = LogicalSide.SERVER): CutsceneAsset {
        require(isCutsceneLocation(location)) { "Invalid cutscene location: $location" }
        val bytes = requireNotNull(EngineAssets.readBytes(location, side)) { "Cutscene not found: $location" }
        return read(bytes, location)
    }

    fun list(side: LogicalSide = LogicalSide.SERVER, namespace: String? = null): List<ResourceLocation> =
        EngineAssets.list(side, namespace = namespace, filter = ::isCutsceneLocation)
            .sortedWith(compareBy<ResourceLocation>({ it.namespace }, { it.path }))

    fun names(side: LogicalSide = LogicalSide.SERVER): List<String> =
        list(side).map(ResourceLocation::toString)

    /** Reads the cutscene and hashes its bytes plus all companion files under `<cutscene>.hemeta/`. */
    internal fun resource(
        id: String,
        side: LogicalSide = LogicalSide.SERVER,
        expected: String? = null,
    ): CutsceneResource {
        val location = requireNotNull(parse(id)) { "Invalid cutscene location: $id" }
        val (bytes, revision) = requireNotNull(EngineAssets.revisionOf(location, side)) {
            "Cutscene not found: $location"
        }
        require(expected == null || revision == expected) { "Cutscene revision mismatch: $location" }
        return CutsceneResource(location, read(bytes, location), revision)
    }

    fun read(bytes: ByteArray, location: ResourceLocation): CutsceneAsset =
        DataInputStream(bytes.inputStream()).use { read(NbtIo.read(it), location.toString(), location) }

    fun read(bytes: ByteArray, path: String): CutsceneAsset {
        val location = parse(path) ?: locationOfProjectPath(path)
        return DataInputStream(bytes.inputStream()).use { read(NbtIo.read(it), path, location) }
    }

    private fun read(tag: CompoundTag, label: String, owner: ResourceLocation?): CutsceneAsset {
        val version = tag.getInt("version")
        check(version in 1..VERSION) { "Unsupported cutscene version $version: $label" }
        val payload = tag.get("data") ?: error("Missing cutscene data: $label")
        if (version != VERSION) {
            return CutsceneMigrations.read(payload, version, normalizeName(label))
        }
        val asset = NBTFormat.deserialize(CutsceneAsset.serializer(), payload)
        if (asset.animation.companionOwner.isEmpty() || owner == null) return asset
        return asset.copy(animation = asset.animation.relativeToOwner(owner.toString()))
    }

    fun normalizeFileName(name: String): String {
        val trimmed = normalizeName(name)
        require(trimmed.isNotBlank()) { "Cutscene name must not be empty" }
        require(trimmed.none { it == '/' || it == '\\' }) { "Cutscene name must not contain path separators" }
        require(trimmed != "." && trimmed != "..") { "Cutscene name must not be a relative path marker" }
        return "$trimmed$DOT_EXTENSION"
    }

    private fun normalizeName(name: String): String {
        val base = name.trim().replace('\\', '/').substringAfterLast('/').substringAfterLast(':')
        return if (base.endsWith(DOT_EXTENSION, ignoreCase = true)) base.dropLast(DOT_EXTENSION.length) else base
    }
}
