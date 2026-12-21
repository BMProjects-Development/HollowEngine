package ru.hollowhorizon.hollowengine.client.ui.ide

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockAnimationFile
import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockExpressions
import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockInterpolator
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClipConverter
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationData
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AnimationAssets
import ru.hollowhorizon.hollowengine.common.animation.AnimationFormat
import ru.hollowhorizon.hollowengine.common.animation.ModelAnimations
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.fromReadablePath
import ru.hollowhorizon.hollowengine.common.files.writeProjectFile
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.utils.json.JsonFormat
import java.nio.file.Files
import java.nio.file.Path

/**
 * Discovers and opens read-only virtual sub-files nested inside container assets in the IDE
 * project tree: embedded animations inside 3D models (`.gltf`, `.glb`, `.fbx`, `.bbmodel`,
 * `.geo.json`) and Bedrock `.animation.json` bundles.
 *
 * Virtual paths use the form `<projectRelativeAssetPath>#<clipName>.anim`.
 */
internal object HollowIdeVirtualSubfiles {
    private const val BEDROCK_ANIMATION_SUFFIX = ".animation.json"
    private const val VIRTUAL_CLIP_SUFFIX = ".anim"
    private val looseJson = Json { ignoreUnknownKeys = true; isLenient = true }

    data class VirtualEntry(
        val name: String,
        val path: String,
    )

    fun supportsVirtualChildren(projectPath: String): Boolean =
        isBedrockAnimationFile(projectPath) || isAssetModelFile(projectPath)

    fun isVirtualSubfilePath(path: String): Boolean =
        '#' in path && !path.startsWith("resource://") && !path.startsWith("remote-project://")

    /** Returns just the user-facing filename (e.g. `dance1.anim` instead of `model.gltf#dance1.anim`). */
    fun displayName(path: String): String =
        if (isVirtualSubfilePath(path)) path.substringAfter('#') else path.substringAfterLast('/')

    fun parseVirtualPath(path: String): Pair<String, String>? {
        val hash = path.indexOf('#')
        if (hash <= 0 || hash >= path.lastIndex) return null
        val owner = path.substring(0, hash)
        val rawClip = path.substring(hash + 1)
        val clipName = rawClip.removeSuffix(VIRTUAL_CLIP_SUFFIX)
        if (clipName.isBlank()) return null
        return owner to clipName
    }

    fun listChildren(projectPath: String): List<VirtualEntry> = when {
        isBedrockAnimationFile(projectPath) -> listBedrockAnimations(projectPath)
        isAssetModelFile(projectPath) -> listModelAnimations(projectPath)
        else -> emptyList()
    }

    /** Materializes a read-only `.anim` NBT payload for a virtual sub-file, or null if unavailable. */
    fun readVirtualAnimationBytes(virtualPath: String): ByteArray? {
        val (ownerPath, clipName) = parseVirtualPath(virtualPath) ?: return null
        val asset = resolveVirtualAnimationAsset(ownerPath, clipName) ?: return null
        return AnimationFormat.write(asset)
    }

    /**
     * Copies a read-only embedded clip into `<owner>.hemeta/<clip>.anim` (picking `<clip>_2.anim` etc.
     * on collision) so it can be edited as a standalone companion animation file.
     */
    fun extractEditableCopy(
        virtualPath: String,
        rootDir: Path = DirectoryManager.HOLLOW_ENGINE,
    ): String? {
        val (ownerPath, clipName) = parseVirtualPath(virtualPath) ?: return null
        val asset = resolveVirtualAnimationAsset(ownerPath, clipName) ?: return null
        val safeClip = ModelAnimations.fileStem(clipName).ifEmpty { "animation" }
        var suffix = 1
        var subPath = CompanionMeta.subfilePath(ownerPath, "$safeClip$VIRTUAL_CLIP_SUFFIX")
        while (Files.exists(rootDir.resolve(subPath))) {
            suffix++
            subPath = CompanionMeta.subfilePath(ownerPath, "${safeClip}_$suffix$VIRTUAL_CLIP_SUFFIX")
        }
        val targetFile = rootDir.resolve(subPath)
        targetFile.parent?.let { Files.createDirectories(it) }
        writeProjectFile(targetFile, AnimationFormat.write(asset))
        SceneAssetDrop.animationReference(subPath)?.let { animId ->
            AnimationAssets.put(animId, asset)
        }
        return subPath
    }

    /** Resolves a virtual sub-file into an [AnimationAsset] (used both for previewing and track import). */
    fun resolveVirtualAnimationAsset(ownerPath: String, clipName: String): AnimationAsset? {
        if (isAssetModelFile(ownerPath)) {
            val modelId = assetModelId(ownerPath) ?: return null
            val model = HollowModelManager.getOrCreate(modelId).value
            val clip = ModelAnimations.resolve(clipName, modelId.toString(), true, model.animationsByName) ?: return null
            return AnimationClipConverter.toAnimationAsset(clip, model, previewTarget = modelId.toString())
        }
        if (isBedrockAnimationFile(ownerPath)) {
            val file = ownerPath.fromReadablePath()
            if (!file.isFile) return null
            val animFile = runCatching {
                BedrockExpressions.batch {
                    file.inputStream().use { JsonFormat.decodeFromStream<BedrockAnimationFile>(it) }
                }
            }.getOrNull() ?: return null
            val anim = animFile.animations[clipName] ?: return null
            val nodeAnimations = LinkedHashMap<Int, AnimationData>()
            val boneNames = LinkedHashMap<Int, String>()
            var nextIndex = 0
            anim.bones.forEach { (boneName, channels) ->
                val translation = channels.position?.let {
                    BedrockInterpolator(it.frames, BedrockInterpolator.PositionConverter)
                }
                val rotation = channels.rotation?.let {
                    BedrockInterpolator(it.frames, BedrockInterpolator.QuatConverter)
                }
                val scale = channels.scale?.let {
                    BedrockInterpolator(it.frames, BedrockInterpolator.Vec3Converter)
                }
                if (translation != null || rotation != null || scale != null) {
                    val idx = nextIndex++
                    boneNames[idx] = boneName
                    nodeAnimations[idx] = AnimationData(translation, rotation, scale, null)
                }
            }
            val length =
                anim.animationLength?.takeIf { it > 0f } ?: nodeAnimations.values.maxOfOrNull { it.duration } ?: 1f
            val clip = AnimationClip(clipName, nodeAnimations, length)
            return AnimationClipConverter.toAnimationAsset(clip, nodeNames = boneNames)
        }
        return null
    }

    private fun listModelAnimations(projectPath: String): List<VirtualEntry> {
        val modelId = assetModelId(projectPath) ?: return emptyList()
        val model = runCatching { HollowModelManager.getOrCreate(modelId).value }.getOrNull() ?: return emptyList()
        if (model.animations.isEmpty()) return emptyList()
        return model.animations.map { it.name }.distinct().sortedBy(String::lowercase).map { clipName ->
            VirtualEntry(
                name = "$clipName$VIRTUAL_CLIP_SUFFIX",
                path = "$projectPath#$clipName$VIRTUAL_CLIP_SUFFIX",
            )
        }
    }

    private fun listBedrockAnimations(projectPath: String): List<VirtualEntry> {
        val file = projectPath.fromReadablePath()
        if (!file.isFile) return emptyList()
        val root = runCatching { looseJson.parseToJsonElement(file.readText()) as? JsonObject }.getOrNull()
            ?: return emptyList()
        val animations = root["animations"] as? JsonObject ?: return emptyList()
        return animations.keys.sortedBy(String::lowercase).map { clipName ->
            VirtualEntry(
                name = "$clipName$VIRTUAL_CLIP_SUFFIX",
                path = "$projectPath#$clipName$VIRTUAL_CLIP_SUFFIX",
            )
        }
    }

    private fun isBedrockAnimationFile(projectPath: String): Boolean =
        projectPath.endsWith(BEDROCK_ANIMATION_SUFFIX, ignoreCase = true)

    private fun isAssetModelFile(projectPath: String): Boolean =
        projectPath.startsWith("assets/", ignoreCase = true) && ModelPrefabImporter.isModelPath(projectPath)

    private fun assetModelId(projectPath: String): ResourceLocation? {
        if (!projectPath.startsWith("assets/", ignoreCase = true)) return null
        val rest = projectPath.substring("assets/".length)
        val slash = rest.indexOf('/')
        if (slash <= 0 || slash >= rest.lastIndex) return null
        return ResourceLocation.tryBuild(rest.substring(0, slash), rest.substring(slash + 1))
    }
}
