package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.NbtIo
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.migration.CutsceneMigrations
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.ProjectFileReplacement
import ru.hollowhorizon.hollowengine.common.files.writeProjectFile
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.nbt.save
import ru.hollowhorizon.hollowengine.common.utils.serialization.serialize
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.DataOutputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW

internal data class CutsceneResource(val asset: CutsceneAsset, val revision: String)

object CutsceneStorage {
    const val ROOT_READABLE_PATH = "cutscenes"
    const val EXTENSION = "dat"
    const val VERSION = 5

    private val root: File
        get() = DirectoryManager.HOLLOW_ENGINE.resolve(ROOT_READABLE_PATH).toFile().apply {
            if (!exists()) mkdirs()
        }

    fun save(path: String, name: String, data: CutsceneAsset): File {
        val file = resolve(path, name)
        file.parentFile?.mkdirs()

        val bytes = encode(data)
        if (file.exists()) preserveOriginal(file.toPath(), file.readBytes())
        writeProjectFile(file.toPath(), bytes)
        return file
    }

    @SubscribeEvent
    fun beforeSave(event: ProjectFileReplacement) {
        val target = event.target
        if (!target.fileName.toString().endsWith(".$EXTENSION", ignoreCase = true)) return
        val directory = DirectoryManager.HOLLOW_ENGINE.resolve(ROOT_READABLE_PATH).toAbsolutePath().normalize()
        if (target.startsWith(directory)) preserveOriginal(target, event.previous)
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

    fun load(readablePath: String): CutsceneAsset {
        val file = resolveReadablePath(withExtension(readablePath))
        return file.inputStream().buffered().let(::DataInputStream).use { read(NbtIo.read(it), readablePath) }
    }

    internal fun names(): List<String> = root.walkTopDown()
        .onEnter { !Files.isSymbolicLink(it.toPath()) && !CompanionMeta.isCompanionFolderName(it.name) }
        .filter { it.extension == EXTENSION && Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS) }
        .map { it.relativeTo(root).invariantSeparatorsPath.removeSuffix(".$EXTENSION") }.sorted().toList()

    internal fun resource(path: String, expected: String? = null): CutsceneResource {
        val file = resolveReadablePath(withExtension(path))
        require(file.toPath().toRealPath().startsWith(root.toPath().toRealPath())) { "Invalid cutscene path: $path" }
        return resource(file, path, expected)
    }

    /** Hash the bytes being decoded and the owner's companion files in a stable order. */
    internal fun resource(file: File, path: String, expected: String? = null): CutsceneResource {
        val bytes = file.readBytes()
        val digest = MessageDigest.getInstance("SHA-256")
        DataOutputStream(DigestOutputStream(OutputStream.nullOutputStream(), digest)).use { output ->
            output.writeLong(bytes.size.toLong())
            output.write(bytes)
            val folder = file.resolveSibling(CompanionMeta.companionFolderName(file.name))
            val files = folder.walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) }
                .filter { Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS) }
                .sortedBy { it.relativeTo(folder).invariantSeparatorsPath }
            for (child in files) {
                output.writeUTF(child.relativeTo(folder).invariantSeparatorsPath)
                output.writeLong(child.length())
                child.inputStream().use { it.copyTo(output) }
            }
        }
        val revision = HexFormat.of().formatHex(digest.digest())
        require(expected == null || revision == expected) { "Cutscene revision mismatch: $path" }
        return CutsceneResource(read(bytes, path), revision)
    }

    fun read(bytes: ByteArray, readablePath: String): CutsceneAsset =
        DataInputStream(bytes.inputStream()).use { read(NbtIo.read(it), readablePath) }

    private fun read(tag: CompoundTag, readablePath: String): CutsceneAsset {
        val version = tag.getInt("version")
        check(version in 1..VERSION) { "Unsupported cutscene version $version: $readablePath" }
        val payload = tag.get("data") ?: error("Missing cutscene data: $readablePath")
        if (version != VERSION) {
            return CutsceneMigrations.read(payload, version, normalizeName(readablePath))
        }
        val asset = NBTFormat.deserialize(CutsceneAsset.serializer(), payload)
        if (asset.animation.companionOwner.isEmpty()) return asset
        val path = withExtension(readablePath).removePrefix("$ROOT_READABLE_PATH/")
        val owner = ResourceLocation.tryBuild(ScenePrefabs.sandboxNamespace, "$ROOT_READABLE_PATH/$path") ?: return asset
        return asset.copy(animation = asset.animation.relativeToOwner(owner.toString()))
    }

    fun normalizeFileName(name: String): String {
        val trimmed = normalizeName(name)
        require(trimmed.isNotBlank()) { "Cutscene name must not be empty" }
        require(trimmed.none { it == '/' || it == '\\' }) { "Cutscene name must not contain path separators" }
        require(trimmed != "." && trimmed != "..") { "Cutscene name must not be a relative path marker" }
        return "$trimmed.$EXTENSION"
    }

    private fun normalizeName(name: String): String {
        val base = name.trim().replace('\\', '/').substringAfterLast('/')
        return if (base.endsWith(".$EXTENSION", ignoreCase = true)) base.dropLast(EXTENSION.length + 1) else base
    }

    private fun resolve(path: String, name: String): File {
        val folder = normalizeFolder(path)
        val fileName = normalizeFileName(name)
        val relative = if (folder.isBlank()) fileName else "$folder/$fileName"
        return resolveReadablePath(relative)
    }

    private fun resolveReadablePath(readablePath: String): File {
        val normalized = readablePath.trim().replace('\\', '/').removePrefix("$ROOT_READABLE_PATH/")
        require(normalized.isNotBlank()) { "Cutscene path must not be empty" }
        require(!File(normalized).isAbsolute) { "Cutscene path must be relative to hollowengine/$ROOT_READABLE_PATH" }

        val base = root.toPath().toAbsolutePath().normalize()
        val resolved = base.resolve(normalized).normalize()
        require(resolved.startsWith(base)) { "Cutscene path escapes hollowengine/$ROOT_READABLE_PATH: $readablePath" }
        return resolved.toFile()
    }

    private fun normalizeFolder(path: String): String {
        val normalized = path.trim().replace('\\', '/').removePrefix("$ROOT_READABLE_PATH/").trim('/')
        if (normalized.isBlank()) return ""
        require(!File(normalized).isAbsolute) { "Cutscene folder must be relative" }
        normalized.split('/').forEach { segment ->
            require(segment.isNotBlank() && segment != "." && segment != "..") {
                "Cutscene folder contains an invalid segment: $path"
            }
        }
        return normalized
    }

    private fun withExtension(path: String): String {
        val normalized = path.trim().replace('\\', '/')
        return if (normalized.endsWith(".$EXTENSION", ignoreCase = true)) normalized else "$normalized.$EXTENSION"
    }
}
