package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.NbtIo
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.nbt.save
import ru.hollowhorizon.hollowengine.common.utils.serialization.serialize
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File

object CutsceneStorage {
    const val ROOT_READABLE_PATH = "cutscenes"
    const val EXTENSION = "dat"
    const val VERSION = 5

    private val root: File
        get() = DirectoryManager.HOLLOW_ENGINE.resolve(ROOT_READABLE_PATH).toFile().apply {
            if (!exists()) mkdirs()
        }

    fun save(path: String, name: String, data: CutsceneResource): File {
        val file = resolve(path, name)
        file.parentFile?.mkdirs()

        val cutscene = if (data is CutsceneData) data.copy(name = normalizeName(name)) else data
        file.writeBytes(encode(cutscene))
        return file
    }

    fun encode(cutscene: CutsceneResource): ByteArray {
        val tag = CompoundTag()
        when (cutscene) {
            is CutsceneData -> {
                tag.putInt("version", CutsceneMigrations.CURRENT_VERSION)
                tag.putString("name", cutscene.name)
                tag.put("data", NBTFormat.serialize(cutscene))
            }
            is CutsceneAsset -> {
                tag.putInt("version", VERSION)
                tag.put("data", NBTFormat.serialize(cutscene))
            }
        }
        return ByteArrayOutputStream().also { tag.save(it) }.toByteArray()
    }

    fun load(readablePath: String): CutsceneResource {
        val file = resolveReadablePath(withExtension(readablePath))
        return file.inputStream().buffered().let(::DataInputStream).use { read(NbtIo.read(it), readablePath) }
    }

    fun read(bytes: ByteArray, readablePath: String): CutsceneResource =
        DataInputStream(ByteArrayInputStream(bytes)).use { read(NbtIo.read(it), readablePath) }

    /** Legacy camera documents stay editable in their own format until their channels can be migrated. */
    fun decode(bytes: ByteArray, readablePath: String): CutsceneData =
        read(bytes, readablePath) as? CutsceneData ?: error("Expected a camera cutscene: $readablePath")

    private fun read(tag: CompoundTag, readablePath: String): CutsceneResource {
        val payload = tag.get("data") ?: error("Missing cutscene data: $readablePath")
        val version = tag.getInt("version")
        return when (version) {
            VERSION -> {
                val asset = NBTFormat.deserialize(CutsceneAsset.serializer(), payload)
                val path = withExtension(readablePath).removePrefix("$ROOT_READABLE_PATH/")
                val owner = ResourceLocation.tryBuild(ScenePrefabs.sandboxNamespace, "$ROOT_READABLE_PATH/$path")
                if (owner == null || asset.animation.companionOwner.isEmpty()) asset
                else asset.copy(animation = asset.animation.relativeToOwner(owner.toString()))
            }
            in 1..CutsceneMigrations.CURRENT_VERSION -> CutsceneMigrations.read(payload, version)
            else -> error("Unsupported cutscene version $version: $readablePath")
        }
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
